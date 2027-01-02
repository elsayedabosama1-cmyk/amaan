/**
 * Amaan backend: Cloudflare Worker + D1.
 *
 * It implements the child protocol exactly as documented in docs/protocol.md: the same signed
 * string, the same success codes (201 for /v1/event and /v1/photo, 201/409 for /v1/register,
 * 200/204 for /v1/command/next), the same error words for pairing.
 *
 * Nothing here invents data: a route either does what it says or answers with a code and a reason.
 */

const TS_WINDOW_SECONDS = 120;
const CODE_TTL_MS = 10 * 60 * 1000;
// Commands are actions, not durable policy state. Never deliver an action after it has gone stale.
const COMMAND_TTL_MS = 24 * 60 * 60 * 1000;
// A command's own signature is short-lived: the parent signs it for a few minutes, the child
// refuses anything older, and the relay refuses to forward a signature that outlives that window.
const COMMAND_MAX_TTL_MS = 10 * 60 * 1000;
const CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; // no 0/O/1/I: read out loud without mistakes
const MAX_PHOTO_BYTES = 400 * 1024;
const MAX_JSON_BYTES = 32 * 1024;
const MAX_QUERY_BYTES = 512;
const MAX_QUERY_PAIRS = 10;
const MAX_QUERY_KEY = 64;
const PHOTO_TTL_DAYS = 7;
// D1 holds the photo bytes, so a household cannot be allowed to fill the database. These two numbers
// are the whole safety margin; raise them only after checking the free-plan storage (500 MB).
const MAX_PHOTOS_PER_HOUSEHOLD = 60;
// An avatar is downscaled to 512x512 JPEG on the phone before it is sent; this is the hard ceiling
// the relay enforces regardless of what the phone claims to have done.
const MAX_AVATAR_BYTES = 150 * 1024;
// The app list is one row per package, and the whole list is replaced on every upload. A phone with
// more launcher apps than this is not what this product was built for.
const MAX_APPS = 500;

/* ---------------------------------------------------------------- protection state */
/**
 * How long a child may stay silent before the parent stops being told the device is protected.
 *
 * The child sends a status/location event every 30 minutes by default (15, 30 or 60 are the options
 * its settings offer, and the whole thing can be switched off on the child side). 90 minutes is
 * therefore one missed beat at the slowest setting plus a margin: silence inside that window is a
 * normal gap, not a problem. Past it the device is not reaching the relay, and past a day of silence
 * the protection component itself is gone or permanently off.
 *
 * These two numbers are the only place the thresholds live. The parent app never computes the state
 * itself: it draws what the relay reports, so the screen cannot disagree with the server.
 */
const PROTECTED_WINDOW_MS = 90 * 60 * 1000;
const STOPPED_WINDOW_MS = 24 * 60 * 60 * 1000;

/**
 * The state of one device, from the last moment it was heard and the current time.
 *
 * "paused" is deliberately not called "deleted": a phone with no internet, a child who switched the
 * device off, and a removed app all look the same from here, and claiming the worst one would be a
 * lie the parent might act on.
 */
function protectionOf(lastSeenMs, nowMs) {
  const seen = Number(lastSeenMs || 0);
  if (!seen) return { state: "stopped", reason: "never_seen" };
  const age = Math.max(0, nowMs - seen);
  if (age <= PROTECTED_WINDOW_MS) return { state: "protected", reason: "recent" };
  if (age <= STOPPED_WINDOW_MS) return { state: "paused", reason: "silent" };
  return { state: "stopped", reason: "long_silence" };
}
const MAX_PHOTO_BYTES_PER_HOUSEHOLD = 16 * 1024 * 1024;
const RATE_LIMIT_PER_MINUTE = 120;

/* ------------------------------------------------------------------ small helpers */

const enc = new TextEncoder();

function json(body, status = 200, extra = {}) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", ...extra },
  });
}

/** Read at most the route's declared limit, including chunked bodies without Content-Length. */
async function readBodyLimited(request, limit) {
  const declared = Number(request.headers.get("content-length") || 0);
  if (declared > limit) return { tooLarge: true };
  if (!request.body) return { bytes: new Uint8Array(0), tooLarge: false };
  const reader = request.body.getReader();
  const chunks = [];
  let total = 0;
  try {
    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > limit) {
        await reader.cancel();
        return { tooLarge: true };
      }
      chunks.push(value);
    }
  } finally {
    reader.releaseLock();
  }
  const bytes = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return { bytes, tooLarge: false };
}

function b64uToBytes(s) {
  const pad = s.length % 4 === 0 ? "" : "=".repeat(4 - (s.length % 4));
  const b64 = (s + pad).replace(/-/g, "+").replace(/_/g, "/");
  const bin = atob(b64);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

function bytesToB64(bytes) {
  let bin = "";
  const chunk = 0x8000;
  for (let i = 0; i < bytes.length; i += chunk) {
    bin += String.fromCharCode.apply(null, bytes.subarray(i, i + chunk));
  }
  return btoa(bin);
}

/** Plain base64 in, bytes out: the same alphabet bytesToB64 writes. */
function b64ToBytes(s) {
  const bin = atob(String(s));
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

async function sha256Hex(bytes) {
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

/**
 * The one query form a signature may cover: keys sorted byte-wise, RFC 3986 encoding (space is %20,
 * never +), no empty key, no empty value, no repeated key. The client builds it and signs it; the
 * server rebuilds it from the request and compares. Anything else is a 400, never a silent accept.
 */
function canonicalQuery(searchParams) {
  const pairs = [];
  let rawLength = 0;
  for (const [k, v] of searchParams) {
    rawLength += k.length + v.length + 2;
    if (!k) return { error: "empty_query_key" };
    if (v === "") return { error: "empty_query_value" };
    if (k.length > MAX_QUERY_KEY) return { error: "query_key_too_long" };
    pairs.push([k, v]);
  }
  if (rawLength > MAX_QUERY_BYTES) return { error: "query_too_long" };
  if (pairs.length > MAX_QUERY_PAIRS) return { error: "too_many_query_pairs" };
  pairs.sort((a, b) => (a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : a[1] < b[1] ? -1 : a[1] > b[1] ? 1 : 0));
  for (let i = 1; i < pairs.length; i++) {
    if (pairs[i][0] === pairs[i - 1][0]) return { error: "duplicate_query_key" };
  }
  return { value: pairs.map(([k, v]) => rfc3986(k) + "=" + rfc3986(v)).join("&") };
}

function rfc3986(s) {
  let out = "";
  for (const byte of enc.encode(s)) {
    const c = String.fromCharCode(byte);
    out += /[A-Za-z0-9\-._~]/.test(c) ? c : "%" + byte.toString(16).toUpperCase().padStart(2, "0");
  }
  return out;
}

/** The exact string every request signs. One form, no alternatives. */
function signedString(method, url, bodyHash, ts, nonce, canon) {
  const query = canon ? "?" + canon : "";
  return `${method}\n${url.pathname}${query}\n${bodyHash}\n${ts}\n${nonce}`;
}

function newId(prefix) {
  return prefix + "-" + crypto.randomUUID();
}

function nowMs() {
  return Date.now();
}

function newPairCode() {
  const bytes = new Uint8Array(8);
  crypto.getRandomValues(bytes);
  let out = "";
  for (const b of bytes) out += CODE_ALPHABET[b % CODE_ALPHABET.length];
  return out;
}

/* ------------------------------------------------------------------ device auth */

/**
 * Verifies one request against the device key stored for x-amaan-device.
 *
 * The signed string is fixed by the protocol: METHOD \n path \n sha256hex(body) \n ts \n nonce.
 * The path is the request path only, with no query string, exactly as the child app builds it.
 */
async function authenticate(request, env, bodyBytes, { allowUnregistered = false } = {}) {
  const deviceId = request.headers.get("x-amaan-device") || "";
  const ts = Number(request.headers.get("x-amaan-ts") || "0");
  const nonce = request.headers.get("x-amaan-nonce") || "";
  const sig = request.headers.get("x-amaan-sig") || "";
  if (!deviceId || !ts || !nonce || !sig) return { error: "missing_headers", status: 401 };

  const nowSec = Math.floor(nowMs() / 1000);
  if (Math.abs(nowSec - ts) > TS_WINDOW_SECONDS) return { error: "stale_timestamp", status: 401 };

  let keyRow = await env.DB.prepare("SELECT pubkey FROM device_keys WHERE device_id = ?").bind(deviceId).first();
  if (!keyRow && allowUnregistered) {
    // On first registration the key arrives inside the signed body, so the signature itself proves
    // the caller holds the private half. Anything else must already be registered.
    return { deviceId, ts, nonce, sig, pendingKey: true };
  }
  if (!keyRow) {
    // A rotation deletes the old key and revokes the old device in one step. The app reads the
    // answer to that follow-up call as proof that the old identity is gone and finishes its reset,
    // so a device that still exists and is revoked has to say so instead of looking unknown.
    const gone = await env.DB.prepare("SELECT revoked_at FROM devices WHERE id = ?").bind(deviceId).first();
    if (gone && gone.revoked_at) return { error: "device_revoked", status: 403 };
    return { error: "unknown_device", status: 401 };
  }

  const url = new URL(request.url);
  const bodyHash = await sha256Hex(bodyBytes);
  let jwk;
  try {
    jwk = JSON.parse(keyRow.pubkey);
  } catch (e) {
    // A stored key that is not JSON can never verify anything: say so instead of a 500.
    return { error: "bad_stored_key", status: 500 };
  }
  // One signed string and one only, built from the canonical query form (see canonicalQuery). The
  // child app sends no query string at all, so for it this is the path alone, unchanged.
  const canon = canonicalQuery(url.searchParams);
  if (canon.error) return { error: canon.error, status: 400 };
  const message = signedString(request.method, url, bodyHash, ts, nonce, canon.value);
  if (!(await verifyWithJwk(jwk, sig, message))) return { error: "bad_signature", status: 401 };

  // Replay protection: one nonce, once. The primary key does the work, so two simultaneous copies of
  // the same request cannot both get through: the loser hits the constraint.
  try {
    await env.DB.prepare("INSERT INTO nonces (device_id, nonce, ts) VALUES (?, ?, ?)").bind(deviceId, nonce, ts).run();
  } catch (e) {
    const seen = await env.DB.prepare("SELECT 1 AS seen FROM nonces WHERE device_id = ? AND nonce = ?")
      .bind(deviceId, nonce)
      .first();
    if (seen) return { error: "replayed_nonce", status: 409 };
    throw e; // a real database error must not be reported as a replay
  }

  const limited = await rateLimited(env, deviceId, nowSec);
  if (limited) return { error: "rate_limited", status: 429 };
  await pruneOld(env, deviceId, nowSec);

  return { deviceId, ts, nonce };
}

async function verifyWithJwk(jwk, sigB64u, message) {
  let key;
  try {
    key = await crypto.subtle.importKey(
      "jwk",
      { kty: "EC", crv: "P-256", x: jwk.x, y: jwk.y, ext: true },
      { name: "ECDSA", namedCurve: "P-256" },
      false,
      ["verify"],
    );
  } catch (e) {
    return false;
  }
  const raw = b64uToBytes(sigB64u);
  const data = enc.encode(message);
  try {
    if (await crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, key, raw, data)) return true;
    // The child app converts Java's DER signature to raw r||s before sending (DeviceKey.kt). A client
    // that skips that step sends DER, which WebCrypto rejects. Accepting both costs nothing: the
    // signature still has to verify against the stored key either way, and a mismatch in encoding can
    // never be mistaken for a valid signature.
    const converted = derToRaw(raw);
    if (converted && (await crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, key, converted, data))) return true;
    return false;
  } catch (e) {
    return false;
  }
}

/** DER SEQUENCE { INTEGER r, INTEGER s } -> 64-byte r||s. Returns null when the bytes are not DER. */
function derToRaw(der) {
  let i = 0;
  if (der.length < 8 || der[i++] !== 0x30) return null;
  if (der[i] & 0x80) i += 1 + (der[i] & 0x7f);
  else i += 1;
  const out = new Uint8Array(64);
  for (let slot = 0; slot < 2; slot++) {
    if (der[i++] !== 0x02) return null;
    let len = der[i++];
    if (len & 0x80) {
      const n = len & 0x7f;
      if (n > 3) return null;
      len = 0;
      for (let k = 0; k < n; k++) len = (len << 8) | der[i++];
    }
    let start = i;
    const end = i + len;
    if (end > der.length) return null;
    while (start < end - 1 && der[start] === 0) start++;
    const size = end - start;
    if (size > 32) return null;
    out.set(der.subarray(start, end), slot * 32 + (32 - size));
    i = end;
  }
  return out;
}

/**
 * Keeps nonces and rate-limit buckets bounded. A nonce is only meaningful inside the timestamp
 * window and a bucket older than an hour can never be read again, so both are pruned on the way
 * through. One batch = one query against D1's per-invocation limit.
 */
async function pruneOld(env, deviceId, nowSec) {
  await env.DB.batch([
    env.DB.prepare("DELETE FROM nonces WHERE device_id = ? AND ts < ?").bind(deviceId, nowSec - 600),
    env.DB.prepare("DELETE FROM rate_limits WHERE device_id = ? AND window_start < ?").bind(deviceId, nowSec - 3600),
  ]);
}

async function rateLimited(env, deviceId, nowSec) {
  const windowStart = nowSec - (nowSec % 60);
  await env.DB.prepare(
    "INSERT INTO rate_limits (device_id, window_start, count) VALUES (?, ?, 1) " +
      "ON CONFLICT(device_id, window_start) DO UPDATE SET count = count + 1",
  ).bind(deviceId, windowStart).run();
  const row = await env.DB.prepare(
    "SELECT count FROM rate_limits WHERE device_id = ? AND window_start = ?",
  ).bind(deviceId, windowStart).first();
  return (row?.count || 0) > RATE_LIMIT_PER_MINUTE;
}

async function deviceRow(env, deviceId) {
  return env.DB.prepare("SELECT id, household_id, role, name, revoked_at FROM devices WHERE id = ?")
    .bind(deviceId)
    .first();
}

/* ------------------------------------------------------------------ routes */

export default {
  /**
   * Kept for a manual trigger, and for anyone who points a cron at this Worker later. Nothing depends
   * on it any more: the free plan allows five cron triggers per account, and the sweep now rides the
   * first request after its window instead of a schedule. See maybeRunRetention.
   */
  async scheduled(event, env, ctx) {
    ctx.waitUntil(runRetention(env));
  },

  async fetch(request, env, ctx) {
    const response = await handleRequest(request, env, ctx);
    // Scheduled after the response exists, so the sweep can never delay this reply. It claims its 24h
    // slot with an atomic insert, so a burst of requests runs it once and the rest skip.
    if (ctx && typeof ctx.waitUntil === "function") ctx.waitUntil(maybeRunRetention(env));
    return response;
  },
};

/** The request path itself. Split out so fetch can schedule the sweep after the response is built. */
async function handleRequest(request, env, ctx) {
  const url = new URL(request.url);
  const path = url.pathname;

  try {
    if (path === "/health") {
      // A 200 that only says "the script is running" proves nothing about the database. This one
      // touches D1, so a broken binding or a missing table shows up here and not in the app.
      try {
        const row = await env.DB.prepare("SELECT 1 AS ok").first();
        return json({ ok: !!(row && row.ok === 1), service: "amaan-backend", db: "ok", time: nowMs() });
      } catch (e) {
        console.error("amaan_health_database_error", e);
        return json({ ok: false, service: "amaan-backend", db: "error" }, 503);
      }
    }

    if (path === "/v1/ws/child") return await childSocket(request, env);
    if (path === "/v1/ws/parent") return await parentSocket(request, env);
    if (path.startsWith("/v1/photo/") && request.method === "GET") {
      // Old relay contract: photos are live-only there, so this path always said 410.
      return json({ error: "photos_are_live_only", message: "photos are delivered live and never stored" }, 410);
    }

    // A photo is the only route allowed a large body. Enforce the limit while streaming, not
    // after arrayBuffer() has already allocated an attacker-controlled amount of memory.
    const bodyLimit = path === "/v1/photo" ? MAX_PHOTO_BYTES : path === "/v1/avatar" ? MAX_AVATAR_BYTES : MAX_JSON_BYTES;
    const read = request.method === "GET"
      ? { bytes: new Uint8Array(0), tooLarge: false }
      : await readBodyLimited(request, bodyLimit);
    if (read.tooLarge) {
      const tooLarge = path === "/v1/photo" ? "photo_too_large" : path === "/v1/avatar" ? "avatar_too_large" : "payload_too_large";
      return json({ error: tooLarge, max: bodyLimit }, 413);
    }
    const bodyBytes = read.bytes;

    if (path === "/v1/register") return await register(request, env, bodyBytes);
    if (path === "/v1/pair/claim") return await claimPairing(request, env, bodyBytes);

    // Everything below needs a known device with a valid signature.
    const auth = await authenticate(request, env, bodyBytes);
    if (auth.error) return json({ error: auth.error }, auth.status);

    const device = await deviceRow(env, auth.deviceId);
    if (!device || device.revoked_at) return json({ error: "device_revoked" }, 403);

    switch (path) {
      case "/v1/pair/code":
        return await createPairCode(request, env, device);
      case "/v1/command/next":
        return await nextCommand(env, device);
      case "/v1/command/ack":
        return await ackCommand(env, device, bodyBytes);
      case "/v1/command/state":
        return await reportCommandState(request, env, device, bodyBytes);
      case "/v1/commands":
        return await listCommands(env, device, url);
      case "/v1/apps":
        return request.method === "POST"
          ? await replaceApps(env, device, bodyBytes)
          : await listApps(env, device, url);
      case "/v1/event":
        return await recordEvent(env, device, bodyBytes);
      case "/v1/protection":
        return await protectionStatus(env, device, url);
      case "/v1/avatar":
        return request.method === "PUT"
          ? await storeAvatar(env, device, bodyBytes, request)
          : await sendAvatar(env, device, url);
      case "/v1/photo":
        return request.method === "PUT"
          ? await storePhoto(env, device, bodyBytes, request)
          : await sendPhoto(env, device, url);
      // The old relay never stored photos: it answered /v1/photo/<id> with 410 and delivered the
      // bytes live over the parent socket. The parent app still asks this way, so the path keeps
      // answering the way that app expects. /v1/photo?id= is the new route and is untouched.
      case "/v1/pair/start":
        return await pairStartCompat(env, device);
      case "/v1/revoke":
        return await revokeCompat(env, device, bodyBytes);
      case "/v1/command": {
        // Two clients, two shapes. The new one names its target; the old parent app never did,
        // because the old relay assumed one child per household. A body without device_id is the
        // old shape, and it keeps the old answer.
        const parsed = parseJson(bodyBytes);
        if (parsed && !parsed.device_id) return await commandCompat(env, device, parsed);
        return await queueCommand(env, device, bodyBytes, request);
      }
      case "/v1/children":
        return await listChildren(env, device);
      case "/v1/events":
        return await listEvents(env, device, url);
      case "/v1/storage":
        return await storageStats(env, device);
      case "/v1/household":
        return await householdBoth(env, device);
      case "/v1/relink":
        return await relinkStatus(request, env, device, url);
      case "/v1/relink/request":
        return await relinkRequest(request, env, device, bodyBytes);
      case "/v1/relink/cancel":
        return await relinkCancel(request, env, device, bodyBytes);
      case "/v1/relink/approve":
        return await relinkDecide(request, env, device, bodyBytes, true);
      case "/v1/relink/reject":
        return await relinkDecide(request, env, device, bodyBytes, false);
      case "/v1/device/rotate":
        return await rotateDevice(request, env, device, bodyBytes);
      case "/v1/device/revoke":
        return await revokeDevice(request, env, device, bodyBytes);
      case "/v1/device":
        return await deleteDevice(request, env, device, bodyBytes);
      case "/v1/account":
        return request.method === "DELETE"
          ? await deleteAccount(env, device)
          : json({ error: "method_not_allowed" }, 405);
      default:
        return json({ error: "not_found" }, 404);
    }
  } catch (e) {
    console.error("amaan_request_failed", { path, error: String(e && e.message ? e.message : e) });
    return json({ error: "server_error" }, 500);
  }
}

/* ------------------------------------------------------------------ register + pairing */

async function register(request, env, bodyBytes) {
  if (request.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  const body = parseJson(bodyBytes);
  if (!body) return json({ error: "bad_json" }, 400);
  const role = body.role === "parent" ? "parent" : body.role === "child" ? "child" : null;
  if (!role) return json({ error: "bad_role" }, 400);
  const pubkey = body.pubkey;
  if (!pubkey || !pubkey.x || !pubkey.y) return json({ error: "bad_pubkey" }, 400);
  // Only a key that can actually verify signatures is worth storing: a typo here would lock the
  // device out of every later request with no way to tell why.
  try {
    await crypto.subtle.importKey(
      "jwk",
      { kty: "EC", crv: "P-256", x: pubkey.x, y: pubkey.y, ext: true },
      { name: "ECDSA", namedCurve: "P-256" },
      false,
      ["verify"],
    );
  } catch (e) {
    return json({ error: "bad_pubkey" }, 400);
  }

  const deviceId = request.headers.get("x-amaan-device") || "";
  const ts = Number(request.headers.get("x-amaan-ts") || "0");
  const nonce = request.headers.get("x-amaan-nonce") || "";
  const sig = request.headers.get("x-amaan-sig") || "";
  if (!deviceId || !ts || !nonce || !sig) return json({ error: "missing_headers" }, 401);
  const nowSec = Math.floor(nowMs() / 1000);
  if (Math.abs(nowSec - ts) > TS_WINDOW_SECONDS) return json({ error: "stale_timestamp" }, 401);

  const url = new URL(request.url);
  const canon = canonicalQuery(url.searchParams);
  if (canon.error) return json({ error: canon.error }, 400);
  const message = signedString(request.method, url, await sha256Hex(bodyBytes), ts, nonce, canon.value);
  if (!(await verifyWithJwk(pubkey, sig, message))) return json({ error: "bad_signature" }, 401);

  const existingKey = await env.DB.prepare("SELECT pubkey FROM device_keys WHERE device_id = ?").bind(deviceId).first();
  if (existingKey) {
    const same = JSON.parse(existingKey.pubkey).x === pubkey.x && JSON.parse(existingKey.pubkey).y === pubkey.y;
    return same ? json({ status: "exists" }, 409) : json({ error: "device_key_conflict" }, 403);
  }

  const now = nowMs();
  let householdId = null;
  if (role === "parent") {
    householdId = newId("hh");
    await env.DB.prepare("INSERT INTO households (id, created_at) VALUES (?, ?)").bind(householdId, now).run();
  }
  await env.DB.prepare(
    "INSERT INTO devices (id, household_id, role, name, created_at) VALUES (?, ?, ?, ?, ?)",
  ).bind(deviceId, householdId, role, String(body.name || "").slice(0, 80), now).run();
  await env.DB.prepare("INSERT INTO device_keys (device_id, pubkey, created_at) VALUES (?, ?, ?)")
    .bind(deviceId, JSON.stringify(pubkey), now)
    .run();
  if (householdId) {
    await env.DB.prepare("INSERT INTO device_bindings (id, household_id, device_id, bound_at) VALUES (?, ?, ?, ?)")
      .bind(newId("bind"), householdId, deviceId, now)
      .run();
  }
  return json({ status: "created", role, household_id: householdId }, 201);
}

async function createPairCode(request, env, device) {
  if (request.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  if (!device.household_id) return json({ error: "no_household" }, 409);
  const now = nowMs();
  const code = newPairCode();
  await env.DB.prepare(
    "INSERT INTO pair_codes (code, household_id, created_at, expires_at) VALUES (?, ?, ?, ?)",
  ).bind(code, device.household_id, now, now + CODE_TTL_MS).run();
  return json({ code, expires_in: CODE_TTL_MS / 1000 }, 200);
}

async function claimPairing(request, env, bodyBytes) {
  if (request.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  const body = parseJson(bodyBytes);
  if (!body) return json({ error: "bad_json" }, 400);
  const code = String(body.code || "").toUpperCase().replace(/[^A-Z0-9]/g, "");
  if (code.length !== 8) return json({ error: "bad_code" }, 400);

  // A child claims a code before it has a household, but it is already registered, so the request
  // still has to carry a valid signature.
  const auth = await authenticate(request, env, bodyBytes);
  if (auth.error) return json({ error: auth.error }, auth.status);
  const device = await deviceRow(env, auth.deviceId);
  if (!device) return json({ error: "unknown_device" }, 401);
  if (device.role !== "child") return json({ error: "child_only" }, 403);

  // A relink code is its own kind, and it is checked before any pair code: presenting one here puts
  // the new phone in front of a parent for approval, and never pairs it into the household. The
  // code is not in pair_codes at all, so it can never be spent as a pairing code either.
  const relink = await env.DB.prepare(
    "SELECT id, household_id, old_device_id, requested_by, code, status, expires_at FROM relink_requests WHERE code = ?",
  ).bind(code).first();
  if (relink) return await claimRelink(env, relink, device);

  const row = await env.DB.prepare("SELECT household_id, used_at, expires_at FROM pair_codes WHERE code = ?").bind(code).first();
  if (!row) return json({ error: "bad_code" }, 404);
  if (row.used_at) return json({ error: "code_used" }, 409);
  if (row.expires_at < nowMs()) return json({ error: "code_expired" }, 410);
  if (device.household_id) return json({ error: "already_paired" }, 409);

  // A household holds as many children as the parent pairs: the relay used to answer
  // household_full here, which made a second child impossible. Nothing else in the relay assumed a
  // single child — children/household list them all, and commands, events and photos carry the
  // device id — so the check is gone and a second claim is simply another paired device.

  const now = nowMs();
  // One statement does the claim, so two simultaneous claims of the same code cannot both win: the
  // second update matches no row because used_at is no longer NULL. Read-then-write would let both
  // callers pass the check above before either wrote.
  const claimed = await env.DB.prepare(
    "UPDATE pair_codes SET used_at = ? WHERE code = ? AND used_at IS NULL AND expires_at >= ?",
  ).bind(now, code, now).run();
  if (!claimed.meta || claimed.meta.changes !== 1) {
    const after = await env.DB.prepare("SELECT used_at, expires_at FROM pair_codes WHERE code = ?").bind(code).first();
    if (!after) return json({ error: "bad_code" }, 404);
    if (after.used_at) return json({ error: "code_used" }, 409);
    return json({ error: "code_expired" }, 410);
  }

  const bound = await env.DB.prepare("UPDATE devices SET household_id = ? WHERE id = ? AND household_id IS NULL AND revoked_at IS NULL")
    .bind(row.household_id, device.id)
    .run();
  if (!bound.meta || bound.meta.changes !== 1) {
    // The code was reserved above, but this device lost a concurrent pairing race. Release only
    // the reservation made by this request; never reset a code another request has since changed.
    await env.DB.prepare("UPDATE pair_codes SET used_at = NULL WHERE code = ? AND used_at = ? AND household_id = ?")
      .bind(code, now, row.household_id)
      .run();
    const current = await deviceRow(env, device.id);
    if (current && current.household_id) return json({ error: "already_paired" }, 409);
    return json({ error: "pairing_conflict" }, 409);
  }
  await env.DB.prepare("INSERT INTO device_bindings (id, household_id, device_id, bound_at) VALUES (?, ?, ?, ?)")
    .bind(newId("bind"), row.household_id, device.id, now)
    .run();
  return json({ household_id: row.household_id }, 200);
}

function parseJson(bytes) {
  try {
    return JSON.parse(new TextDecoder().decode(bytes));
  } catch (e) {
    return null;
  }
}

/* ------------------------------------------------------------------ commands */

async function nextCommand(env, device) {
  if (device.role !== "child") return json({ error: "child_only" }, 403);
  if (!device.household_id) return json({ error: "not_paired" }, 409);
  const cutoff = nowMs() - COMMAND_TTL_MS;
  // Expire stale, unacknowledged actions before selecting the next one. This prevents an old
  // location/photo/guard request from unexpectedly running after a child reconnects much later.
  await env.DB.prepare(
    "UPDATE commands SET acked_at = ?, status = 'expired' WHERE device_id = ? AND acked_at IS NULL AND created_at < ?",
  ).bind(nowMs(), device.id, cutoff).run();
  const row = await env.DB.prepare(
    "SELECT id, type, payload, client_id, exp, aud, sig FROM commands WHERE device_id = ? AND acked_at IS NULL AND created_at >= ? ORDER BY created_at LIMIT 1",
  ).bind(device.id, cutoff).first();
  if (!row) return new Response(null, { status: 204 });
  await env.DB.prepare("UPDATE commands SET attempts = attempts + 1 WHERE id = ?").bind(row.id).run();
  // The signature travels with the command: without it the child refuses the command outright.
  const command = {
    id: row.id,
    type: row.type,
    client_id: row.client_id,
    exp: row.exp,
    aud: row.aud,
    sig: row.sig,
  };
  if (row.payload) command.payload = JSON.parse(row.payload);
  return json({ command }, 200);
}

async function ackCommand(env, device, bodyBytes) {
  const body = parseJson(bodyBytes);
  if (!body || !body.id) return json({ error: "bad_request" }, 400);
  const status = body.status === "failed" ? "failed" : "executed";
  const result = await env.DB.prepare(
    "UPDATE commands SET acked_at = ?, status = ? WHERE id = ? AND device_id = ? AND acked_at IS NULL",
  ).bind(nowMs(), status, String(body.id), device.id).run();
  // Acking is idempotent: a repeat ack for the same command is not an error, it just changes nothing.
  return json({ ok: true, changed: result.meta ? result.meta.changes : 0 }, 200);
}

/* --------------------------------------------------------------- installed apps */

/**
 * The child replaces its whole app list. One batch: the old rows go and the new ones arrive
 * together, so a parent never reads half a list. Duplicates and empty packages are dropped here
 * rather than stored, and the label falls back to the package name when the phone sends none.
 */
async function replaceApps(env, device, bodyBytes) {
  if (device.role !== "child") return json({ error: "child_only" }, 403);
  if (!device.household_id) return json({ error: "not_paired" }, 409);
  const body = parseJson(bodyBytes);
  if (!body || !Array.isArray(body.apps)) return json({ error: "bad_request" }, 400);
  if (body.apps.length > MAX_APPS) return json({ error: "too_many_apps", max: MAX_APPS }, 413);
  const now = nowMs();
  const rows = [];
  const seen = new Set();
  for (const raw of body.apps) {
    const pkg = String((raw && raw.package) || "").trim().slice(0, 200);
    if (!pkg || seen.has(pkg)) continue;
    const label = String((raw && raw.label) || "").trim().slice(0, 120) || pkg;
    seen.add(pkg);
    rows.push({ pkg, label });
  }
  const stmts = [env.DB.prepare("DELETE FROM device_apps WHERE device_id = ?").bind(device.id)];
  for (const r of rows) {
    stmts.push(
      env.DB.prepare(
        "INSERT INTO device_apps (device_id, household_id, package, label, updated_at) VALUES (?, ?, ?, ?, ?)",
      ).bind(device.id, device.household_id, r.pkg, r.label, now),
    );
  }
  await env.DB.batch(stmts);
  return json({ ok: true, count: rows.length }, 200);
}

/** The parent reads one child's app list, sorted the way a person reads it. */
async function listApps(env, device, url) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  if (!device.household_id) return json({ apps: [] }, 200);
  const wanted = url.searchParams.get("device_id") || "";
  if (!wanted) return json({ error: "bad_request" }, 400);
  const target = await deviceRow(env, wanted);
  if (!target || target.household_id !== device.household_id) return json({ error: "not_your_device" }, 403);
  const rows = await env.DB.prepare(
    "SELECT package, label, updated_at FROM device_apps WHERE device_id = ? ORDER BY label COLLATE NOCASE",
  ).bind(target.id).all();
  return json({
    apps: (rows.results || []).map((r) => ({
      package: r.package,
      label: r.label,
      updated_at: Number(r.updated_at),
    })),
  }, 200);
}

/* --------------------------------------------------------- block command state */

/** The states a block command may be in, exactly as the child reports them. */
const COMMAND_STATES = ["pending", "received", "active", "expired", "cancelled", "failed"];

/**
 * The child reports where one of its block commands stands. Only the device the command was
 * addressed to may move it, and only to a state on the list.
 */
async function reportCommandState(request, env, device, bodyBytes) {
  if (request.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  if (device.role !== "child") return json({ error: "child_only" }, 403);
  if (!device.household_id) return json({ error: "not_paired" }, 409);
  const body = parseJson(bodyBytes);
  if (!body || !body.id) return json({ error: "bad_request" }, 400);
  const state = String(body.state || "").toLowerCase();
  if (!COMMAND_STATES.includes(state)) return json({ error: "bad_state" }, 400);
  const now = nowMs();
  const reason = body.reason ? String(body.reason).slice(0, 120) : null;
  // "active" is the moment the block really took effect, so it is stamped once, here.
  const args = state === "active"
    ? [state, reason, now, now, String(body.id), device.id]
    : [state, reason, now, String(body.id), device.id];
  const sql = "UPDATE command_states SET state = ?, reason = ?, updated_at = ?" +
    (state === "active" ? ", applied_at = ?" : "") +
    " WHERE command_id = ? AND device_id = ?";
  const result = await env.DB.prepare(sql).bind(...args).run();
  return json({ ok: true, changed: result.meta ? result.meta.changes : 0 }, 200);
}

/** The parent reads the block history of one of its children, newest first. */
async function listCommands(env, device, url) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  if (!device.household_id) return json({ commands: [] }, 200);
  const wanted = url.searchParams.get("device_id") || "";
  if (!wanted) return json({ error: "bad_request" }, 400);
  const target = await deviceRow(env, wanted);
  if (!target || target.household_id !== device.household_id) return json({ error: "not_your_device" }, 403);
  const wantedState = (url.searchParams.get("state") || "").toLowerCase();
  const columns = "command_id, type, package, label, until, state, reason, created_at, updated_at, applied_at";
  const rows = wantedState
    ? await env.DB.prepare(
      `SELECT ${columns} FROM command_states WHERE device_id = ? AND household_id = ? AND state = ? ORDER BY created_at DESC LIMIT 200`,
    ).bind(target.id, device.household_id, wantedState).all()
    : await env.DB.prepare(
      `SELECT ${columns} FROM command_states WHERE device_id = ? AND household_id = ? ORDER BY created_at DESC LIMIT 200`,
    ).bind(target.id, device.household_id).all();
  const commands = (rows.results || []).map((r) => ({
    id: r.command_id,
    type: r.type,
    package: r.package,
    label: r.label === undefined ? null : r.label,
    until: r.until === null || r.until === undefined ? null : Number(r.until),
    state: r.state,
    reason: r.reason === undefined ? null : r.reason,
    created_at: Number(r.created_at),
    updated_at: Number(r.updated_at),
    applied_at: r.applied_at === null || r.applied_at === undefined ? null : Number(r.applied_at),
  }));
  return json({ commands }, 200);
}

async function audit(env, householdId, actorDeviceId, action, target, meta) {
  await env.DB.prepare(
    "INSERT INTO audit_log (id, household_id, actor_device_id, action, target, meta, ts) VALUES (?, ?, ?, ?, ?, ?, ?)",
  ).bind(newId("aud"), householdId, actorDeviceId, action, target, meta ? JSON.stringify(meta) : null, nowMs()).run();
}

async function householdEvent(env, householdId, deviceId, type, message) {
  await env.DB.prepare(
    "INSERT INTO events (id, household_id, device_id, type, kind, message, payload, ts) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
  ).bind(newId("ev"), householdId, deviceId, type, type, message || type, null, nowMs()).run();
}

/**
 * Unbinding: the device leaves the household and stops working, but everything it produced stays.
 * This is deliberately not a delete; deleteDevice is the other, separate operation.
 */
async function unbindDevice(env, householdId, device, actorId) {
  const now = nowMs();
  await env.DB.batch([
    env.DB.prepare("UPDATE devices SET revoked_at = ? WHERE id = ? AND revoked_at IS NULL").bind(now, device.id),
    env.DB.prepare("UPDATE device_bindings SET revoked_at = ? WHERE device_id = ? AND household_id = ? AND revoked_at IS NULL")
      .bind(now, device.id, householdId),
  ]);
  await audit(env, householdId, actorId, "device_revoked", device.id, null);
  await householdEvent(env, householdId, device.id, "device_revoked", "تم إلغاء ربط الجهاز");
}

async function revokeDevice(request, env, device, bodyBytes) {
  if (request.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  const body = parseJson(bodyBytes);
  const targetId = body && body.device_id ? String(body.device_id) : "";
  if (!targetId) return json({ error: "bad_request" }, 400);
  const target = await deviceRow(env, targetId);
  if (!target) return json({ error: "unknown_device" }, 404);
  if (!device.household_id || target.household_id !== device.household_id) {
    return json({ error: "not_your_device" }, 403);
  }
  if (target.role !== "child") return json({ error: "not_a_child_device" }, 400);
  if (target.revoked_at) return json({ ok: true, revoked: true, already: true }, 200);
  await unbindDevice(env, device.household_id, target, device.id);
  return json({ ok: true, revoked: true }, 200);
}

/* ------------------------------------------------------------------ rotate */

/**
 * POST /v1/device/rotate — the parent replaces its own identity without losing the household.
 *
 * A new signing key and a new device id in one step, because two steps would leave a window with a
 * revoked parent and children still in its household. The old key stops working at the same moment:
 * no grace period, since a grace period is exactly the window the app is trying to close. Children,
 * their bindings and their history are untouched; the household is the same one.
 *
 * Only the device itself can rotate itself: the target is the caller's own signed identity, and
 * there is no device id in the body to point at someone else.
 */
const ROTATE_PER_HOUR = 3;

async function rotateDevice(request, env, device, bodyBytes) {
  if (request.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  const body = parseJson(bodyBytes);
  if (!body || typeof body !== "object" || Array.isArray(body)) return json({ error: "bad_json" }, 400);
  if (device.role !== "parent") return json({ error: "not_parent" }, 403);
  if (!device.household_id) return json({ error: "no_household" }, 409);

  // At most three calls an hour from one device. This route destroys an identity, and a client that
  // keeps retrying a failure would otherwise burn through device ids.
  const since = nowMs() - 60 * 60 * 1000;
  const attempts = await env.DB.prepare(
    "SELECT COUNT(*) AS n FROM audit_log WHERE actor_device_id = ? AND action = 'device_rotate_attempt' AND ts >= ?",
  ).bind(device.id, since).first();
  if ((attempts ? attempts.n : 0) >= ROTATE_PER_HOUR) return json({ error: "rate_limited" }, 429);
  await audit(env, device.household_id, device.id, "device_rotate_attempt", null, null);

  // The body carries only these three fields; anything else is a client that misunderstood the
  // route, and answering it would rotate an identity on a guess.
  const allowed = new Set(["new_device_id", "new_pubkey", "reason"]);
  if (Object.keys(body).some((k) => !allowed.has(k))) return json({ error: "bad_request" }, 400);

  const pubkey = body.new_pubkey;
  if (!pubkey || typeof pubkey !== "object" || !pubkey.x || !pubkey.y) return json({ error: "bad_pubkey" }, 400);
  const jwk = { kty: "EC", crv: "P-256", x: String(pubkey.x), y: String(pubkey.y) };
  try {
    await crypto.subtle.importKey("jwk", Object.assign({ ext: true }, jwk), { name: "ECDSA", namedCurve: "P-256" }, false, ["verify"]);
  } catch (e) {
    return json({ error: "bad_pubkey" }, 400);
  }

  const wanted = body.new_device_id === undefined || body.new_device_id === null ? "" : String(body.new_device_id);
  if (wanted && !/^[A-Za-z0-9._:-]{8,120}$/.test(wanted)) return json({ error: "bad_request" }, 400);
  const newDeviceId = wanted || newId("dev");
  if (wanted) {
    const taken = await env.DB.prepare("SELECT id FROM devices WHERE id = ?").bind(wanted).first();
    if (taken) return json({ error: "device_id_taken" }, 409);
  }

  // A key belongs to one device. The caller's own key is being replaced in this same step, so it is
  // not a conflict with itself.
  const pattern = `%"x":"${jwk.x.replace(/[\\%_]/g, (c) => "\\" + c)}"%`;
  const holders = await env.DB.prepare("SELECT device_id, pubkey FROM device_keys WHERE pubkey LIKE ? ESCAPE '\\'")
    .bind(pattern)
    .all();
  const clash = (holders.results || []).some((r) => {
    if (r.device_id === device.id) return false;
    try {
      const other = JSON.parse(r.pubkey);
      return other.x === jwk.x && other.y === jwk.y;
    } catch (e) {
      return false;
    }
  });
  if (clash) return json({ error: "device_key_conflict" }, 403);

  const now = nowMs();
  const reason = body.reason ? String(body.reason).slice(0, 80) : "user_reset";
  const children = await env.DB.prepare(
    "SELECT id FROM devices WHERE household_id = ? AND role = 'child' AND revoked_at IS NULL",
  ).bind(device.household_id).all();

  // One batch, so the old identity cannot be revoked without the new one existing.
  await env.DB.batch([
    env.DB.prepare("UPDATE devices SET revoked_at = ? WHERE id = ? AND revoked_at IS NULL").bind(now, device.id),
    env.DB.prepare("UPDATE device_bindings SET revoked_at = ? WHERE device_id = ? AND household_id = ? AND revoked_at IS NULL")
      .bind(now, device.id, device.household_id),
    env.DB.prepare("DELETE FROM device_keys WHERE device_id = ?").bind(device.id),
    env.DB.prepare("DELETE FROM nonces WHERE device_id = ?").bind(device.id),
    env.DB.prepare("UPDATE commands SET acked_at = ?, status = 'cancelled' WHERE device_id = ? AND acked_at IS NULL")
      .bind(now, device.id),
    env.DB.prepare("INSERT INTO devices (id, household_id, role, name, created_at) VALUES (?, ?, 'parent', ?, ?)")
      .bind(newDeviceId, device.household_id, device.name || null, now),
    env.DB.prepare("INSERT INTO device_keys (device_id, pubkey, created_at) VALUES (?, ?, ?)")
      .bind(newDeviceId, JSON.stringify(jwk), now),
    env.DB.prepare("INSERT INTO device_bindings (id, household_id, device_id, bound_at) VALUES (?, ?, ?, ?)")
      .bind(newId("bind"), device.household_id, newDeviceId, now),
  ]);
  await audit(env, device.household_id, device.id, "device_rotated", newDeviceId, { reason });

  return json({
    ok: true,
    device_id: newDeviceId,
    household_id: device.household_id,
    rotated_at: now,
    children: (children.results || []).map((r) => r.id),
    old_key_revoked_at: now,
  }, 200);
}

/* ------------------------------------------------------------------ relink */

/**
 * Replacing a child's phone without losing the household.
 *
 * The parent asks for a code, the new phone presents it, and from that moment the new phone is
 * revoked: until a parent approves, it can read nothing and send nothing. Approval moves the
 * history that belongs to the child — protection state, pictures, the app list, block state — onto
 * the new device, revokes the old one, and leaves every other device of the household untouched.
 *
 * Two deliberate differences from the deployed bundle, both from the review of this route:
 *  - the code lives in relink_requests only, never in pair_codes, is single use, and lasts an hour.
 *    The bundle wrote it into pair_codes with a 24-hour life, which made one code serve as both a
 *    relink and a pairing code, and let the same code be presented again after a claim.
 *  - the claim does not bind the device into the household. The bundle bound it first and revoked
 *    it after, which left a revoked member behind whenever approval never came.
 */
const RELINK_WINDOW_MS = 60 * 60 * 1000;

/** The new phone presents the relink code. It leaves revoked, waiting for a parent. */
async function claimRelink(env, relink, device) {
  if (device.household_id) return json({ error: "already_paired" }, 409);
  const now = nowMs();
  if (Number(relink.expires_at) <= now) return json({ error: "code_expired" }, 410);
  if (relink.status !== "waiting") return json({ error: "code_used" }, 409);

  // One statement reserves the code, so two phones presenting it at once cannot both win.
  const reserved = await env.DB.prepare(
    "UPDATE relink_requests SET status = 'claimed', new_device_id = ?, same_key = 0, claimed_at = ? " +
      "WHERE id = ? AND status = 'waiting' AND expires_at >= ?",
  ).bind(device.id, now, relink.id, now).run();
  if (!reserved.meta || reserved.meta.changes !== 1) return json({ error: "code_used" }, 409);

  // A reinstall on the same handset keeps the same key. Nobody needs to approve a phone that is
  // already this child's phone, so that case finishes here.
  const oldKey = await env.DB.prepare("SELECT pubkey FROM device_keys WHERE device_id = ?").bind(relink.old_device_id).first();
  const newKey = await env.DB.prepare("SELECT pubkey FROM device_keys WHERE device_id = ?").bind(device.id).first();
  if (oldKey && newKey && oldKey.pubkey === newKey.pubkey) {
    await finishRelink(env, relink, device.id, true, now);
    return json({ household_id: relink.household_id, relink: "done" }, 200);
  }

  await env.DB.prepare("UPDATE devices SET revoked_at = ? WHERE id = ?").bind(now, device.id).run();
  await audit(env, relink.household_id, device.id, "relink_claimed", relink.old_device_id, { request: relink.id });
  return json({ household_id: relink.household_id, relink: "awaiting_approval" }, 200);
}

/**
 * The handover itself. History that belongs to the child follows the child's new phone; rows that
 * are the old handset's own (its locations, its queued commands) are left behind and die with it.
 */
async function finishRelink(env, relink, newDeviceId, sameKey, now) {
  const old = await env.DB.prepare("SELECT id, name, role FROM devices WHERE id = ?").bind(relink.old_device_id).first();
  const stmts = [
    // The new phone becomes this child: same household, same role, same name, working again.
    env.DB.prepare("UPDATE devices SET household_id = ?, role = ?, name = ?, revoked_at = NULL WHERE id = ?")
      .bind(relink.household_id, old ? old.role : "child", old ? old.name : null, newDeviceId),
    env.DB.prepare("UPDATE devices SET revoked_at = ? WHERE id = ?").bind(now, relink.old_device_id),
    env.DB.prepare("UPDATE device_bindings SET revoked_at = ? WHERE device_id = ? AND household_id = ? AND revoked_at IS NULL")
      .bind(now, relink.old_device_id, relink.household_id),
    env.DB.prepare("INSERT INTO device_bindings (id, household_id, device_id, bound_at) VALUES (?, ?, ?, ?)")
      .bind(newId("bind"), relink.household_id, newDeviceId, now),
    env.DB.prepare("UPDATE relink_requests SET status = 'done', new_device_id = ?, same_key = ?, decided_at = ? WHERE id = ?")
      .bind(newDeviceId, sameKey ? 1 : 0, now, relink.id),
    // The child's history, not the handset's.
    env.DB.prepare("UPDATE protection_events SET device_id = ? WHERE device_id = ?").bind(newDeviceId, relink.old_device_id),
    env.DB.prepare("UPDATE command_states SET device_id = ? WHERE device_id = ?").bind(newDeviceId, relink.old_device_id),
    // Primary keys are (device_id, package) and device_id, so clear the new phone's own rows first.
    env.DB.prepare("DELETE FROM device_apps WHERE device_id = ?").bind(newDeviceId),
    env.DB.prepare("UPDATE device_apps SET device_id = ? WHERE device_id = ?").bind(newDeviceId, relink.old_device_id),
    env.DB.prepare("DELETE FROM avatars WHERE device_id = ?").bind(newDeviceId),
    env.DB.prepare("UPDATE avatars SET device_id = ? WHERE device_id = ?").bind(newDeviceId, relink.old_device_id),
    // The old handset's queued actions would run on a phone that is no longer this child.
    env.DB.prepare("UPDATE commands SET acked_at = ?, status = 'cancelled' WHERE device_id = ? AND acked_at IS NULL")
      .bind(now, relink.old_device_id),
  ];
  await env.DB.batch(stmts);
  await audit(env, relink.household_id, relink.requested_by, "relink_done", relink.old_device_id, {
    new_device: newDeviceId,
    same_key: !!sameKey,
  });
  await householdEvent(env, relink.household_id, newDeviceId, "relink_done", "تم ربط الجهاز من جديد");
}

/** POST /v1/relink/request — the parent asks for a code for one of its children's devices. */
async function relinkRequest(request, env, device, bodyBytes) {
  if (request.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  if (!device.household_id) return json({ error: "not_paired" }, 409);
  const body = parseJson(bodyBytes) || {};
  const targetId = String(body.device_id || "");
  if (!targetId) return json({ error: "bad_request" }, 400);
  const target = await deviceRow(env, targetId);
  if (!target) return json({ error: "unknown_device" }, 404);
  if (!target.household_id || target.household_id !== device.household_id) return json({ error: "not_your_device" }, 403);
  if (target.role !== "child") return json({ error: "bad_target" }, 400);
  if (target.revoked_at) return json({ error: "device_revoked" }, 409);

  const now = nowMs();
  const open = await env.DB.prepare(
    "SELECT id, code, expires_at FROM relink_requests WHERE household_id = ? AND old_device_id = ? " +
      "AND status IN ('waiting','claimed') AND expires_at > ?",
  ).bind(device.household_id, targetId, now).first();
  if (open) {
    return json({ error: "already_relinking", id: open.id, code: open.code, expires_at: Number(open.expires_at) }, 409);
  }

  const code = newPairCode();
  const id = newId("relink");
  const expiresAt = now + RELINK_WINDOW_MS;
  await env.DB.prepare(
    "INSERT INTO relink_requests (id, household_id, old_device_id, requested_by, code, status, created_at, expires_at) " +
      "VALUES (?, ?, ?, ?, ?, 'waiting', ?, ?)",
  ).bind(id, device.household_id, targetId, device.id, code, now, expiresAt).run();
  await audit(env, device.household_id, device.id, "relink_requested", targetId, { request: id });
  await householdEvent(env, device.household_id, targetId, "relink_requested", "ولي الأمر طلب إعادة ربط الجهاز");
  return json({ id, code, expires_at: expiresAt }, 201);
}

/** POST /v1/relink/cancel — the parent withdraws a request, before or after the new phone claimed it. */
async function relinkCancel(request, env, device, bodyBytes) {
  if (request.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  if (!device.household_id) return json({ error: "not_paired" }, 409);
  const body = parseJson(bodyBytes) || {};
  const targetId = String(body.device_id || "");
  if (!targetId) return json({ error: "bad_request" }, 400);
  const open = await env.DB.prepare(
    "SELECT id, household_id, old_device_id, new_device_id, code FROM relink_requests " +
      "WHERE household_id = ? AND old_device_id = ? AND status IN ('waiting','claimed')",
  ).bind(device.household_id, targetId).first();
  if (!open) return json({ error: "no_relink" }, 404);
  await cancelRelink(env, open, device.id, "relink_cancelled");
  return json({ ok: true }, 200);
}

/**
 * A cancelled or rejected claim leaves no trace of the phone that was waiting: its rows go through
 * the same purge a deleted device goes through. The audit row is the household's record of it.
 */
async function cancelRelink(env, relink, actorDeviceId, action) {
  await audit(env, relink.household_id, actorDeviceId, action, relink.old_device_id, { request: relink.id });
  // Closed first, so a second cancel or a second claim finds nothing open even before the purge.
  await env.DB.prepare("UPDATE relink_requests SET status = 'cancelled', decided_at = ? WHERE id = ?")
    .bind(nowMs(), relink.id)
    .run();
  await purgePendingDevice(env, relink);
}

async function purgePendingDevice(env, relink) {
  if (!relink.new_device_id) return;
  await env.DB.batch(purgeDevice(env, { id: relink.new_device_id, household_id: relink.household_id }, "device"));
}

/** GET /v1/relink[?device_id=] — what is waiting for a parent's decision. */
async function relinkStatus(request, env, device, url) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  if (!device.household_id) return json({ relinks: [] }, 200);
  const targetId = url.searchParams.get("device_id") || "";
  const rows = await env.DB.prepare(
    "SELECT r.id, r.old_device_id, r.status, r.created_at, r.expires_at, r.claimed_at, r.new_device_id, r.same_key, " +
      "d.name AS new_name FROM relink_requests r LEFT JOIN devices d ON d.id = r.new_device_id " +
      "WHERE r.household_id = ? AND r.status IN ('waiting','claimed')" + (targetId ? " AND r.old_device_id = ?" : ""),
  ).bind(...(targetId ? [device.household_id, targetId] : [device.household_id])).all();
  return json({
    relinks: (rows.results || []).map((r) => ({
      id: r.id,
      device_id: r.old_device_id,
      status: r.status,
      since: Number(r.created_at),
      expires_at: Number(r.expires_at),
      claimed_at: r.claimed_at === null || r.claimed_at === undefined ? null : Number(r.claimed_at),
      new_device_name: r.new_name || null,
      same_key: r.same_key === null || r.same_key === undefined ? null : !!r.same_key,
    })),
  }, 200);
}

/**
 * POST /v1/relink/approve | /v1/relink/reject — any parent of the household decides, not only the
 * one that asked: the other parent may be the one holding the phone when the code arrives.
 */
async function relinkDecide(request, env, device, bodyBytes, approve) {
  if (request.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  if (!device.household_id) return json({ error: "not_paired" }, 409);
  const body = parseJson(bodyBytes) || {};
  const id = String(body.id || "");
  if (!id) return json({ error: "bad_request" }, 400);
  const relink = await env.DB.prepare(
    "SELECT id, household_id, old_device_id, requested_by, code, status, new_device_id FROM relink_requests WHERE id = ?",
  ).bind(id).first();
  if (!relink) return json({ error: "unknown_relink" }, 404);
  if (relink.household_id !== device.household_id) return json({ error: "not_your_device" }, 403);
  if (relink.status !== "claimed" || !relink.new_device_id) return json({ error: "nothing_to_decide" }, 409);
  const now = nowMs();
  if (approve) {
    await finishRelink(env, relink, relink.new_device_id, false, now);
    return json({ ok: true, status: "done" }, 200);
  }
  await cancelRelink(env, relink, device.id, "relink_rejected");
  return json({ ok: true, status: "cancelled" }, 200);
}

/**
 * The one place that knows what deleting a device erases. Both delete paths go through it, so a
 * table added later is covered in both by being listed here once.
 *
 * mode "device"    one device's rows, and the relink rows that name it. The household, its other
 *                  devices and their data stay.
 * mode "household" every device of the household plus the rows that belong to the household itself:
 *                  pictures the parent set for the child, pair codes, relink rows, the audit trail.
 *                  Nothing of this household survives.
 *
 * Household mode deletes by household instead of looping over devices, so the statement count does
 * not grow with the number of children and stays well inside the per-invocation limit.
 */
const DEVICE_SCOPED_TABLES = [
  "device_keys",
  "device_bindings",
  "locations",
  "device_status",
  "safe_zones",
  "events",
  "commands",
  "photos",
  "nonces",
  "rate_limits",
  "protection_events",
  "device_apps",
  "command_states",
  "avatars",
];

// The subset of the tables above that also carries household_id.
const HOUSEHOLD_SCOPED_TABLES = [
  "device_bindings",
  "locations",
  "device_status",
  "safe_zones",
  "events",
  "commands",
  "photos",
  "protection_events",
  "device_apps",
  "command_states",
  "avatars",
];

function purgeDevice(env, device, mode) {
  const stmts = [];
  if (mode === "household") {
    const householdId = device.household_id;
    const devicesOfHousehold = "(SELECT id FROM devices WHERE household_id = ?)";
    for (const table of DEVICE_SCOPED_TABLES) {
      stmts.push(
        env.DB.prepare(`DELETE FROM ${table} WHERE device_id IN ${devicesOfHousehold}`).bind(householdId),
      );
    }
    // Deleting by household as well catches the rows the device scan cannot see: a row whose
    // device_id is empty or names a device already removed.
    for (const table of HOUSEHOLD_SCOPED_TABLES) {
      stmts.push(env.DB.prepare(`DELETE FROM ${table} WHERE household_id = ?`).bind(householdId));
    }
    // Rows that belong to the household and name no device at all.
    stmts.push(env.DB.prepare("DELETE FROM pair_codes WHERE household_id = ?").bind(householdId));
    stmts.push(env.DB.prepare("DELETE FROM relink_requests WHERE household_id = ?").bind(householdId));
    stmts.push(env.DB.prepare("DELETE FROM devices WHERE household_id = ?").bind(householdId));
    stmts.push(env.DB.prepare("DELETE FROM audit_log WHERE household_id = ?").bind(householdId));
    stmts.push(env.DB.prepare("DELETE FROM households WHERE id = ?").bind(householdId));
    return stmts;
  }
  for (const table of DEVICE_SCOPED_TABLES) {
    stmts.push(env.DB.prepare(`DELETE FROM ${table} WHERE device_id = ?`).bind(device.id));
  }
  // A relink row names two devices and dies with either of them.
  stmts.push(
    env.DB.prepare("DELETE FROM relink_requests WHERE old_device_id = ? OR new_device_id = ?")
      .bind(device.id, device.id),
  );
  stmts.push(env.DB.prepare("DELETE FROM devices WHERE id = ?").bind(device.id));
  return stmts;
}

/**
 * Deleting one device's data: unbind first, then erase everything that device produced. The
 * household, the other devices and their data are not touched.
 */
async function deleteDevice(request, env, device, bodyBytes) {
  if (request.method !== "DELETE") return json({ error: "method_not_allowed" }, 405);
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  const body = parseJson(bodyBytes);
  const targetId = body && body.device_id ? String(body.device_id) : "";
  if (!targetId) return json({ error: "bad_request" }, 400);
  const target = await deviceRow(env, targetId);
  if (!target) return json({ error: "unknown_device" }, 404);
  if (!device.household_id || target.household_id !== device.household_id) {
    return json({ error: "not_your_device" }, 403);
  }
  if (target.role !== "child") return json({ error: "not_a_child_device" }, 400);
  if (!target.revoked_at) await unbindDevice(env, device.household_id, target, device.id);

  const stmts = purgeDevice(env, target, "device");
  await env.DB.batch(stmts);
  await audit(env, device.household_id, device.id, "device_deleted", target.id, null);
  return json({ deleted: true, device_id: target.id }, 200);
}

/**
 * Queueing a command, as the relay in production does it.
 *
 * The command is signed by the parent's phone and the relay only carries the signature through:
 * it checks that the signature is present, names this relay and has not expired, and it refuses a
 * repeat of a client id it already stored. Whether the signature is genuine is decided by the
 * child, which holds the parent's key — the relay cannot decide that for it.
 */
async function queueCommand(env, device, bodyBytes, request) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  const body = parseJson(bodyBytes);
  if (!body || !body.device_id || !body.type) return json({ error: "bad_request" }, 400);
  const target = await env.DB.prepare("SELECT id, household_id, role FROM devices WHERE id = ?")
    .bind(String(body.device_id))
    .first();
  if (!target) return json({ error: "unknown_device" }, 404);
  if (!device.household_id || target.household_id !== device.household_id) {
    return json({ error: "not_your_device" }, 403);
  }
  if (target.role !== "child") return json({ error: "not_a_child_device" }, 400);
  const revoked = await env.DB.prepare("SELECT revoked_at FROM devices WHERE id = ?").bind(target.id).first();
  if (revoked && revoked.revoked_at) return json({ error: "device_revoked" }, 409);

  const clientId = String(body.client_id || "").trim();
  const sig = String(body.sig || "").trim();
  const aud = String(body.aud || "").trim().toLowerCase();
  const exp = Number(body.exp || 0);
  if (!clientId || !sig || !aud || !exp) return json({ error: "unsigned_command" }, 400);
  if (clientId.length > 80 || sig.length > 200 || aud.length > 200) {
    return json({ error: "bad_command_signature" }, 400);
  }
  if (!Number.isFinite(exp)) return json({ error: "bad_expiry" }, 400);
  const host = new URL(request.url).host.toLowerCase();
  if (aud !== host) return json({ error: "wrong_audience" }, 400);
  const now = nowMs();
  if (exp <= now) return json({ error: "expired_command" }, 409);
  if (exp - now > COMMAND_MAX_TTL_MS) return json({ error: "ttl_too_long" }, 400);
  const seen = await env.DB.prepare(
    "SELECT id FROM commands WHERE household_id = ? AND client_id = ?",
  ).bind(device.household_id, clientId).first();
  if (seen) return json({ error: "duplicate_command", id: seen.id }, 409);

  const id = newId("cmd");
  const type = String(body.type).slice(0, 40);
  const payload = body.payload && typeof body.payload === "object" ? body.payload : null;
  // A block may only name an app this phone actually listed, and only when the list is not empty:
  // a household that never turned app sharing on can still block by package.
  if (type === "block" && payload && payload.package) {
    const listed = await env.DB.prepare("SELECT COUNT(*) AS n FROM device_apps WHERE device_id = ?")
      .bind(target.id)
      .first();
    if (listed && Number(listed.n) > 0) {
      const hit = await env.DB.prepare("SELECT package FROM device_apps WHERE device_id = ? AND package = ?")
        .bind(target.id, String(payload.package))
        .first();
      if (!hit) return json({ error: "unknown_package" }, 409);
    }
  }
  await env.DB.prepare(
    "INSERT INTO commands (id, household_id, device_id, type, payload, client_id, exp, aud, sig, created_at) " +
      "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
  ).bind(
    id,
    device.household_id,
    target.id,
    type,
    payload ? JSON.stringify(payload) : null,
    clientId,
    exp,
    aud,
    sig,
    now,
  ).run();
  // The block has a state of its own that the parent reads back: pending until the phone reports
  // otherwise. One row per command id, written here and moved forward by /v1/command/state.
  if ((type === "block" || type === "unblock") && payload && payload.package) {
    await env.DB.prepare(
      "INSERT INTO command_states (command_id, household_id, device_id, issued_by, type, package, label, until, state, created_at, updated_at) " +
        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'pending', ?, ?)",
    ).bind(
      id,
      device.household_id,
      target.id,
      device.id,
      type,
      String(payload.package).slice(0, 200),
      payload.label ? String(payload.label).slice(0, 120) : null,
      Number.isFinite(Number(payload.until)) ? Number(payload.until) : null,
      now,
      now,
    ).run();
  }
  return json({ id }, 201);
}

/* ------------------------------------------------------------------ events + photos */

async function recordEvent(env, device, bodyBytes) {
  if (device.role !== "child") return json({ error: "child_only" }, 403);
  const body = parseJson(bodyBytes);
  if (!body || !body.type) return json({ error: "bad_request" }, 400);
  if (!device.household_id) return json({ error: "not_paired" }, 409);
  const now = nowMs();
  // A device clock can be wrong, or a caller can send any number it likes. Keep the stored time in a
  // range that cannot poison `since` reads or the retention sweep, instead of trusting it blindly.
  const MAX_AGE_MS = 7 * 24 * 60 * 60 * 1000;
  const MAX_FUTURE_MS = 5 * 60 * 1000;
  let ts = Number(body.ts);
  if (!Number.isFinite(ts)) ts = now;
  if (ts > now + MAX_FUTURE_MS) ts = now + MAX_FUTURE_MS;
  if (ts < now - MAX_AGE_MS) ts = now - MAX_AGE_MS;
  const type = String(body.type).slice(0, 30);
  await env.DB.prepare(
    "INSERT INTO events (id, household_id, device_id, type, kind, message, payload, ts) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
  ).bind(
    newId("ev"),
    device.household_id,
    device.id,
    type,
    body.kind ? String(body.kind).slice(0, 40) : null,
    body.message ? String(body.message).slice(0, 200) : null,
    JSON.stringify(body),
    ts,
  ).run();

  if (type === "status") {
    await env.DB.prepare(
      "INSERT INTO device_status (device_id, household_id, battery, locked, ts) VALUES (?, ?, ?, ?, ?) " +
        "ON CONFLICT(device_id) DO UPDATE SET battery = excluded.battery, locked = excluded.locked, ts = excluded.ts",
    ).bind(device.id, device.household_id, body.battery ?? null, body.locked ? 1 : 0, ts).run();
  }
  if (type === "location" && typeof body.lat === "number" && typeof body.lon === "number") {
    await env.DB.prepare(
      "INSERT INTO locations (id, device_id, household_id, lat, lon, accuracy, ts) VALUES (?, ?, ?, ?, ?, ?, ?)",
    ).bind(newId("loc"), device.id, device.household_id, body.lat, body.lon, body.accuracy ?? null, ts).run();
  }
  // The child app treats anything but 201 as a failed send.
  return json({ ok: true }, 201);
}

async function storePhoto(env, device, bodyBytes, request) {
  if (!device.household_id) return json({ error: "not_paired" }, 409);
  if (!bodyBytes || bodyBytes.length === 0) return json({ error: "empty_photo" }, 400);
  if (bodyBytes.length > MAX_PHOTO_BYTES) return json({ error: "photo_too_large", max: MAX_PHOTO_BYTES }, 413);
  const kind = (request.headers.get("x-amaan-kind") || "back").toLowerCase().replace(/[^a-z0-9_-]/g, "").slice(0, 20) || "back";
  const id = newId("ph");
  const now = nowMs();

  // The quota check and the write are ONE statement. Reading the usage first and inserting after
  // would let two phones uploading at the same moment both see room and both take it; here the
  // condition and the insert are evaluated together, so the ceiling cannot be crossed.
  const inserted = await env.DB.prepare(
    "INSERT INTO photos (id, household_id, device_id, kind, bytes_b64, size, created_at) " +
      "SELECT ?, ?, ?, ?, ?, ?, ? " +
      "WHERE (SELECT COUNT(*) FROM photos WHERE household_id = ?) < ? " +
      "AND (SELECT COALESCE(SUM(size), 0) FROM photos WHERE household_id = ?) + ? <= ?",
  ).bind(
    id, device.household_id, device.id, kind, bytesToB64(bodyBytes), bodyBytes.length, now,
    device.household_id, MAX_PHOTOS_PER_HOUSEHOLD,
    device.household_id, bodyBytes.length, MAX_PHOTO_BYTES_PER_HOUSEHOLD,
  ).run();

  if (!inserted.meta || inserted.meta.changes !== 1) {
    const used = await env.DB.prepare(
      "SELECT COUNT(*) AS photos, COALESCE(SUM(size), 0) AS bytes FROM photos WHERE household_id = ?",
    ).bind(device.household_id).first();
    const count = used ? used.photos : 0;
    const bytes = used ? used.bytes : 0;
    const reason = count >= MAX_PHOTOS_PER_HOUSEHOLD ? "count" : "bytes";
    return json({
      error: "photo_quota_exceeded",
      reason,
      limit: reason === "count" ? MAX_PHOTOS_PER_HOUSEHOLD : MAX_PHOTO_BYTES_PER_HOUSEHOLD,
      used: reason === "count" ? count : bytes,
    }, 413);
  }

  // The bytes stay here until the parent fetches them: a photo must not be lost because the parent
  // phone happened to be asleep at the moment it was taken.
  const used = await env.DB.prepare(
    "SELECT COUNT(*) AS photos, COALESCE(SUM(size), 0) AS bytes FROM photos WHERE household_id = ?",
  ).bind(device.household_id).first();
  return json({
    ok: true,
    id,
    quota: {
      photos_left: MAX_PHOTOS_PER_HOUSEHOLD - (used ? used.photos : 0),
      bytes_left: MAX_PHOTO_BYTES_PER_HOUSEHOLD - (used ? used.bytes : 0),
    },
  }, 201);
}

async function sendPhoto(env, device, url) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  const id = url.searchParams.get("id") || "";
  const row = await env.DB.prepare("SELECT * FROM photos WHERE id = ?").bind(id).first();
  if (!row) return json({ error: "not_found" }, 404);
  if (row.household_id !== device.household_id) return json({ error: "not_your_device" }, 403);
  await env.DB.prepare("UPDATE photos SET fetched_at = ? WHERE id = ?").bind(nowMs(), id).run();
  const bytes = b64ToBytes(row.bytes_b64);
  return new Response(bytes, {
    status: 200,
    headers: { "content-type": "image/jpeg", "x-amaan-kind": row.kind || "back", "x-amaan-ts": String(row.created_at) },
  });
}


/* -------------------------------------------------------------- protection status */

/**
 * The protection state of every child in the household, plus the transitions that actually happened.
 *
 * Transitions are written here, lazily, because the free plan has no cron: each time a parent asks,
 * the state is recomputed and a row is added only when it differs from the last one recorded. That
 * one rule is what makes an alert fire once per real change instead of on every poll.
 */
async function protectionStatus(env, device, url) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  if (!device.household_id) return json({ now: nowMs(), children: [], alerts: [] }, 200);
  const now = nowMs();
  const rows = await env.DB.prepare(
    "SELECT d.id, d.name, s.ts AS status_ts, " +
      "(SELECT MAX(ts) FROM events e WHERE e.device_id = d.id) AS last_event_ts, " +
      "(SELECT ts FROM locations l WHERE l.device_id = d.id ORDER BY l.ts DESC LIMIT 1) AS loc_ts, " +
      "(SELECT lat FROM locations l WHERE l.device_id = d.id ORDER BY l.ts DESC LIMIT 1) AS lat, " +
      "(SELECT lon FROM locations l WHERE l.device_id = d.id ORDER BY l.ts DESC LIMIT 1) AS lon " +
      "FROM devices d LEFT JOIN device_status s ON s.device_id = d.id " +
      "WHERE d.household_id = ? AND d.role = 'child' AND d.revoked_at IS NULL",
  ).bind(device.household_id).all();

  const children = [];
  for (const r of rows.results || []) {
    const lastSeen = Number(r.status_ts || r.last_event_ts || 0) || null;
    const info = protectionOf(lastSeen, now);
    const last = await env.DB.prepare(
      "SELECT state FROM protection_events WHERE device_id = ? ORDER BY ts DESC LIMIT 1",
    ).bind(r.id).first();
    const prevState = last ? last.state : null;
    if (prevState !== info.state) {
      await env.DB.prepare(
        "INSERT INTO protection_events (id, household_id, device_id, state, prev_state, ts) VALUES (?, ?, ?, ?, ?, ?)",
      ).bind(newId("prot"), device.household_id, r.id, info.state, prevState, now).run();
    }
    children.push({
      device_id: r.id,
      name: r.name || "جهاز",
      state: info.state,
      reason: info.reason,
      last_seen: lastSeen,
      last_location: r.lat === null || r.lon === null ? null : { lat: r.lat, lon: r.lon, ts: Number(r.loc_ts) },
    });
  }

  const alerts = await env.DB.prepare(
    "SELECT id, device_id, state, prev_state, ts FROM protection_events " +
      "WHERE household_id = ? ORDER BY ts DESC LIMIT 50",
  ).bind(device.household_id).all();

  return json({
    now,
    children,
    alerts: (alerts.results || []).map((a) => ({
      id: a.id,
      device_id: a.device_id,
      state: a.state,
      from: a.prev_state || null,
      ts: Number(a.ts),
    })),
  }, 200);
}

/* ------------------------------------------------------------------ avatars */

/**
 * The device an avatar request is about. A parent may change its own picture or any child's in its
 * household; a child may change its own and nothing else. Anything else is refused before a byte is
 * stored, so one household can never touch another's pictures.
 */
async function avatarTarget(env, device, wanted) {
  const targetId = wanted || device.id;
  const target = await deviceRow(env, targetId);
  if (!target) return { error: "unknown_device", status: 404 };
  if (target.id === device.id) return { target };
  if (device.role !== "parent") return { error: "parent_only", status: 403 };
  if (!device.household_id || target.household_id !== device.household_id) {
    return { error: "not_your_device", status: 403 };
  }
  return { target };
}

async function storeAvatar(env, device, bodyBytes, request) {
  if (!device.household_id) return json({ error: "not_paired" }, 409);
  const wanted = request.headers.get("x-amaan-target") || "";
  const found = await avatarTarget(env, device, wanted);
  if (found.error) return json({ error: found.error }, found.status);
  if (!bodyBytes || bodyBytes.length === 0) return json({ error: "empty_avatar" }, 400);
  if (bodyBytes.length > MAX_AVATAR_BYTES) {
    return json({ error: "avatar_too_large", max: MAX_AVATAR_BYTES }, 413);
  }
  // Only a real JPEG is accepted: a wrong file type here would show up as a broken picture later.
  if (bodyBytes[0] !== 0xff || bodyBytes[1] !== 0xd8) return json({ error: "bad_image" }, 400);
  const hash = (await sha256Hex(bodyBytes)).slice(0, 32);
  const now = nowMs();
  // One row per device: the previous picture's bytes are gone with the update, which is what keeps
  // the free D1 quota flat no matter how often a picture is replaced.
  await env.DB.prepare(
    "INSERT INTO avatars (device_id, household_id, bytes_b64, size, hash, updated_at) VALUES (?, ?, ?, ?, ?, ?) " +
      "ON CONFLICT(device_id) DO UPDATE SET bytes_b64 = excluded.bytes_b64, size = excluded.size, " +
      "hash = excluded.hash, updated_at = excluded.updated_at",
  ).bind(found.target.id, device.household_id, bytesToB64(bodyBytes), bodyBytes.length, hash, now).run();
  return json({ ok: true, device_id: found.target.id, hash, size: bodyBytes.length, updated_at: now }, 200);
}

async function sendAvatar(env, device, url) {
  if (!device.household_id) return json({ error: "not_paired" }, 409);
  const wanted = url.searchParams.get("device") || "";
  const found = await avatarTarget(env, device, wanted);
  if (found.error) return json({ error: found.error }, found.status);
  const row = await env.DB.prepare("SELECT bytes_b64, hash, updated_at FROM avatars WHERE device_id = ?")
    .bind(found.target.id)
    .first();
  if (!row) return json({ error: "no_avatar" }, 404);
  // The app keeps the last picture on the phone; an unchanged hash means no bytes on the wire.
  const etag = `"${row.hash}"`;
  if ((url.searchParams.get("hash") || "") === row.hash) {
    return new Response(null, { status: 304, headers: { etag, "x-amaan-hash": row.hash } });
  }
  return new Response(b64ToBytes(row.bytes_b64), {
    status: 200,
    headers: {
      "content-type": "image/jpeg",
      etag,
      "x-amaan-hash": row.hash,
      "x-amaan-updated-at": String(row.updated_at),
    },
  });
}

/* ------------------------------------------------------------------ parent reads */

async function listChildren(env, device) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  if (!device.household_id) return json({ children: [] }, 200);
  const rows = await env.DB.prepare(
    "SELECT d.id, d.name, d.created_at, s.battery, s.locked, s.ts AS status_ts, " +
      "(SELECT MAX(ts) FROM events e WHERE e.device_id = d.id) AS last_event_ts, " +
      "(SELECT hash FROM avatars a WHERE a.device_id = d.id) AS avatar_hash, " +
      "(SELECT updated_at FROM avatars a WHERE a.device_id = d.id) AS avatar_updated_at " +
      "FROM devices d LEFT JOIN device_status s ON s.device_id = d.id " +
      "WHERE d.household_id = ? AND d.role = 'child' AND d.revoked_at IS NULL",
  ).bind(device.household_id).all();
  const children = (rows.results || []).map((r) => ({
    id: r.id,
    name: r.name || "جهاز",
    battery: r.battery === null ? null : r.battery,
    locked: r.locked === null ? null : !!r.locked,
    last_seen: r.status_ts || r.last_event_ts || null,
    online: false,
    avatar_hash: r.avatar_hash || null,
    avatar_updated_at: r.avatar_updated_at || null,
  }));
  return json({ children }, 200);
}

/**
 * The payload keys the parent app reads straight off the event object (Models.kt: battery, locked,
 * lat, lon, accuracy, kind, message, ts, bytes, sha256, live, online). Without them the map and the
 * status card have nothing to draw, which is exactly what happened while this route returned the
 * row columns only.
 */
const EVENT_PAYLOAD_KEYS = [
  "battery", "locked", "lat", "lon", "accuracy", "kind", "message",
  "ts", "bytes", "sha256", "live", "online",
];

/** One page of the event feed unless the caller asks for another size. */
const EVENTS_PAGE_DEFAULT = 200;
const EVENTS_PAGE_MAX = 500;

/**
 * GET /v1/events?since=<ms>&after=<event id>&limit=<n>
 *
 * Oldest first, one page at a time, with a cursor the caller moves forward itself.
 *
 * This used to be "the newest 200, newest first", and the parent app moved its cursor to the newest
 * timestamp it saw. A phone that was off for a day, or a child that queued a burst, could leave more
 * than 200 events waiting — and everything older than the newest 200 was then unreachable for ever:
 * the cursor had already passed it. Ascending order plus `has_more` and a `(ts, id)` cursor means a
 * client pages through the whole backlog and cannot step over a row.
 *
 * `after` breaks ties inside the same millisecond, so an event written in the same ms as the cursor
 * is neither skipped nor sent for ever. An older client that sends only `since` still works: it gets
 * the oldest page instead of the newest, and its own cursor moves forward the same way.
 */
async function listEvents(env, device, url) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  const since = Math.max(0, Number(url.searchParams.get("since") || "0") || 0);
  const after = String(url.searchParams.get("after") || "").slice(0, 120);
  const asked = Number(url.searchParams.get("limit") || "");
  const limit = Number.isFinite(asked) && asked > 0
    ? Math.min(Math.floor(asked), EVENTS_PAGE_MAX)
    : EVENTS_PAGE_DEFAULT;
  const rows = await env.DB.prepare(
    "SELECT id, device_id, type, kind, message, payload, ts FROM events " +
      "WHERE household_id = ? AND (ts > ? OR (ts = ? AND id > ?)) " +
      "ORDER BY ts ASC, id ASC LIMIT ?",
  ).bind(device.household_id, since, since, after, limit + 1).all();
  const all = rows.results || [];
  const page = all.slice(0, limit);
  const hasMore = all.length > limit;
  const last = page.length ? page[page.length - 1] : null;
  const events = page.map((r) => {
    const out = {
      id: r.id,
      device_id: r.device_id,
      type: r.type,
      kind: r.kind || r.type,
      message: r.message || r.kind || r.type,
      ts: r.ts,
    };
    // The event body the child posted is kept as posted (row column `payload`) and also flattened
    // onto the event, because that is the shape the parent app reads. A key already set from a real
    // column (kind, message, ts) is never overwritten by the device's copy.
    let payload = null;
    try {
      payload = r.payload ? JSON.parse(r.payload) : null;
    } catch (e) {
      payload = null; // a row written by an older build can hold something that is not JSON
    }
    if (payload && typeof payload === "object" && !Array.isArray(payload)) {
      for (const key of EVENT_PAYLOAD_KEYS) {
        if (key in payload && payload[key] !== undefined && payload[key] !== null && !(key in out)) {
          out[key] = payload[key];
        }
      }
      out.payload = payload;
    }
    return out;
  });
  return json({
    events,
    has_more: hasMore,
    next_since: last ? last.ts : since,
    next_after: last ? last.id : after,
    limit,
  }, 200);
}

/**
 * A plain counter for the operator: how many rows each table holds, and how much of its photo quota a
 * household has used. Row counts, not bytes on disk — a Worker cannot ask D1 for page sizes.
 */
async function storageStats(env, device) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  if (!device.household_id) return json({ error: "no_household" }, 409);
  const hh = device.household_id;

  // Only this household's rows. A counter that returned account-wide totals would tell one parent
  // how much data another family has, which is exactly what this backend must never do.
  const perDevice = ["device_status", "safe_zones", "device_keys", "nonces", "rate_limits"];
  const perHousehold = ["locations", "events", "commands", "photos", "pair_codes", "device_bindings", "audit_log"];
  const counts = {};
  for (const table of perHousehold) {
    const row = await env.DB.prepare(`SELECT COUNT(*) AS n FROM ${table} WHERE household_id = ?`).bind(hh).first();
    counts[table] = row ? row.n : 0;
  }
  for (const table of perDevice) {
    const row = await env.DB.prepare(
      `SELECT COUNT(*) AS n FROM ${table} WHERE device_id IN (SELECT id FROM devices WHERE household_id = ?)`,
    ).bind(hh).first();
    counts[table] = row ? row.n : 0;
  }
  const devices = await env.DB.prepare("SELECT COUNT(*) AS n FROM devices WHERE household_id = ?").bind(hh).first();
  counts.devices = devices ? devices.n : 0;

  const mine = await env.DB.prepare(
    "SELECT COUNT(*) AS photos, COALESCE(SUM(size), 0) AS bytes, COALESCE(SUM(LENGTH(bytes_b64)), 0) AS stored " +
      "FROM photos WHERE household_id = ?",
  ).bind(hh).first();
  return json({
    household_id: hh,
    tables: counts,
    photos: {
      count: mine ? mine.photos : 0,
      bytes: mine ? mine.bytes : 0,
      stored_bytes: mine ? mine.stored : 0,
      max_count: MAX_PHOTOS_PER_HOUSEHOLD,
      max_bytes: MAX_PHOTO_BYTES_PER_HOUSEHOLD,
    },
    note: "row counts for your household only; D1 does not expose a page-level size from a Worker",
  }, 200);
}

async function householdInfo(env, device) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  if (!device.household_id) return json({ household_id: null }, 200);
  // Revoked children are not part of the household any more: listing them here made the parent
  // app show a device it can no longer command.
  const kids = await env.DB.prepare(
    "SELECT id, name FROM devices WHERE household_id = ? AND role = 'child' AND revoked_at IS NULL",
  ).bind(device.household_id).all();
  return json({ household_id: device.household_id, children: kids.results || [] }, 200);
}

/**
 * Account deletion, required by the published policy. It removes everything that belongs to this
 * household: devices, keys, bindings, locations, status, zones, events, commands, photos, codes.
 */
async function deleteAccount(env, device) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  const householdId = device.household_id;
  if (!householdId) return json({ error: "no_household" }, 409);
  const devices = await env.DB.prepare("SELECT id FROM devices WHERE household_id = ?").bind(householdId).all();
  const ids = (devices.results || []).map((d) => d.id);

  // One batch, not a loop of awaits. D1 runs a batch as a single transaction, so a half-deleted
  // household cannot be left behind.
  const stmts = [];
  // Revoke first, through the same rule the revoke route uses: anything holding a live socket for
  // this household sees a revoked device before its rows disappear.
  stmts.push(env.DB.prepare("UPDATE devices SET revoked_at = ? WHERE household_id = ? AND revoked_at IS NULL")
    .bind(nowMs(), householdId));
  // purgeDevice owns the list of tables; there is no second copy of it here.
  stmts.push(...purgeDevice(env, { household_id: householdId }, "household"));
  await env.DB.batch(stmts);
  return json({ deleted: true, devices: ids.length }, 200);
}

/* ------------------------------------------------------------------ socket */

/**
 * The child app opens /v1/ws/child and treats it as a fast path; polling is the delivery guarantee.
 * Without a Durable Object a Worker cannot push from another request, so this socket answers pings
 * and otherwise stays quiet. Commands still arrive, on the next poll (12 seconds).
 */
async function childSocket(request, env) {
  const upgrade = request.headers.get("Upgrade") || "";
  if (upgrade.toLowerCase() !== "websocket") return json({ error: "expected_websocket" }, 426);

  // The child signs the handshake exactly like any other request (GET, path, empty-body hash, ts,
  // nonce), so a socket that does not carry a valid signature is refused here rather than accepted
  // and left silent. Nothing is delivered over the socket, but an unauthenticated connection still
  // holds resources and looks to a user like the channel is live.
  const auth = await authenticate(request, env, new Uint8Array(0));
  if (auth.error) return json({ error: auth.error }, auth.status);
  const device = await deviceRow(env, auth.deviceId);
  if (!device || device.revoked_at) return json({ error: "device_revoked" }, 403);
  if (device.role !== "child") return json({ error: "child_only" }, 403);

  const pair = new WebSocketPair();
  const [client, server] = Object.values(pair);
  server.accept();
  server.addEventListener("message", async (event) => {
    let type = "";
    try {
      type = JSON.parse(event.data).type || "";
    } catch (e) {
      type = "";
    }
    // A Worker cannot close a socket held by another isolate, so revocation is noticed here: the
    // child pings every 25 seconds, and the first ping after the parent unbinds ends the connection.
    // Worst case the session stays open 25 seconds; no Durable Object needed for that.
    const still = await env.DB.prepare("SELECT revoked_at FROM devices WHERE id = ?").bind(device.id).first();
    if (!still || still.revoked_at) {
      try {
        server.send(JSON.stringify({ type: "revoked" }));
      } catch (e) {
        // the socket may already be gone
      }
      try {
        server.close(1008, "revoked");
      } catch (e) {
        // same
      }
      return;
    }
    if (type === "ping") server.send(JSON.stringify({ type: "pong", ts: nowMs() }));
  });
  return new Response(null, { status: 101, webSocket: client });
}

/* ------------------------------------------------------------------ retention */

const DAY_MS = 24 * 60 * 60 * 1000;
const RETENTION_DAYS = {
  locations: 30,
  events: 90,
  protection_events: 90,
  photos: 7,
  commands: 30,
};

/**
 * Deletes rows past their retention window, in batches small enough for D1 (a statement has 30
 * seconds and the request has a query budget). Returns how many rows each table lost.
 */
async function purge(env, table, keyColumn, column, cutoff, extra = "", limit = 500) {
  let total = 0;
  for (let round = 0; round < 5; round++) {
    const res = await env.DB.prepare(
      `DELETE FROM ${table} WHERE ${keyColumn} IN ` +
        `(SELECT ${keyColumn} FROM ${table} WHERE ${column} < ? ${extra} LIMIT ${limit})`,
    ).bind(cutoff).run();
    const n = res.meta ? res.meta.changes : 0;
    total += n;
    if (n < limit) break;
  }
  return total;
}

/** Delete photos after retrieval or after seven days, whichever comes first. */
async function purgePhotos(env, cutoff) {
  let total = 0;
  for (let round = 0; round < 5; round++) {
    const res = await env.DB.prepare(
      "DELETE FROM photos WHERE id IN (SELECT id FROM photos WHERE fetched_at IS NOT NULL OR created_at < ? LIMIT 500)",
    ).bind(cutoff).run();
    const n = res.meta ? res.meta.changes : 0;
    total += n;
    if (n < 500) break;
  }
  return total;
}

async function runRetention(env) {
  const now = nowMs();
  const results = [];
  results.push(["locations", await purge(env, "locations", "id", "ts", now - RETENTION_DAYS.locations * DAY_MS)]);
  results.push(["events", await purge(env, "events", "id", "ts", now - RETENTION_DAYS.events * DAY_MS)]);
  results.push([
    "protection_events",
    await purge(env, "protection_events", "id", "ts", now - RETENTION_DAYS.protection_events * DAY_MS),
  ]);
  results.push([
    "commands",
    await purge(env, "commands", "id", "acked_at", now - RETENTION_DAYS.commands * DAY_MS, "AND acked_at IS NOT NULL"),
  ]);
  // A pairing code is dead the moment it expires; there is no reason to keep it a second longer.
  results.push(["pair_codes", await purge(env, "pair_codes", "code", "expires_at", now)]);
  results.push(["photos", await purgePhotos(env, now - RETENTION_DAYS.photos * DAY_MS)]);

  for (const [table, deleted] of results) {
    await env.DB.prepare("INSERT INTO retention_runs (id, table_name, deleted, ran_at, note) VALUES (?, ?, ?, ?, ?)")
      .bind(newId("run"), table, deleted, now, null)
      .run();
  }
  return results;
}

/* ------------------------------------------------------- lazy retention (no cron) */

const RETENTION_INTERVAL_MS = DAY_MS;
/** Marker row in retention_runs that records who claimed the current sweep slot. */
const SWEEP_MARKER = "__sweep__";

/**
 * Runs the retention sweep at most once per 24 hours, on the first request after the window instead
 * of a cron trigger: the free plan allows five cron triggers per account, and a daily delete is not
 * worth a paid plan.
 *
 * Two guards, in this order:
 *   1. the last completed sweep, read from retention_runs, must be at least 24h old;
 *   2. the claim for the current 24h window is an INSERT whose primary key is the window itself, so
 *      two requests that pass step 1 together race on that key and exactly one of them sweeps.
 *
 * A claim that never finishes (the isolate died mid-sweep) is not retried in the same window; the
 * next window picks it up. That is the price of not running the sweep twice on a free-tier account.
 *
 * Never throws: the caller is a waitUntil on a live request, and a database that has no
 * retention_runs table (a pre-v2 schema) or a busy one must not turn a good response into a bad one.
 */
async function maybeRunRetention(env) {
  try {
    const row = await env.DB.prepare(
      "SELECT MAX(ran_at) AS last FROM retention_runs WHERE table_name <> ?",
    ).bind(SWEEP_MARKER).first();
    const last = row && row.last != null ? Number(row.last) : 0;
    const now = nowMs();
    if (last && now - last < RETENTION_INTERVAL_MS) return null;

    const slot = "sweep:" + Math.floor(now / RETENTION_INTERVAL_MS);
    try {
      await env.DB.prepare(
        "INSERT INTO retention_runs (id, table_name, deleted, ran_at, note) VALUES (?, ?, 0, ?, ?)",
      ).bind(slot, SWEEP_MARKER, now, "lazy claim").run();
    } catch (e) {
      // Somebody else holds this window: they are sweeping, or they just did.
      return null;
    }
    return await runRetention(env);
  } catch (e) {
    return null;
  }
}

/* ------------------------------------------------ compat: the old relay's contract */
/*
 * The parent app (com.amaan.parent 1.1.x) was built against the previous relay, and its source is
 * not available to rebuild it. So the old contract lives here, next to the new routes rather than
 * replacing them: same authentication, same signature, old paths and old response shapes.
 *
 * Only the shapes the old app reads are reproduced. Anything it does not call keeps the new shape.
 */

/** The old relay answered errors as { error, message }; the new routes keep { error }. */
function oldError(status, error, message) {
  const body = { error };
  if (message) body.message = message;
  return json(body, status);
}

/** The old relay counted time in seconds; the new one counts milliseconds. */
function toSeconds(ms) {
  return Math.floor(ms / 1000);
}

/** The command types the old relay accepted, in its order, for its bad_type message. */
const OLD_COMMAND_TYPES = [
  "status",
  "location",
  "photo_front",
  "photo_back",
  "set_zone",
  "clear_zone",
  "help",
  "stop_guard",
  "unpair_rejected",
  "protection_off_rejected",
];

/** POST /v1/pair/start — old: 201 { code, expires_at (seconds), ttl_seconds }. */
async function pairStartCompat(env, device) {
  if (device.role !== "parent") return oldError(403, "not_parent", "only a parent device can start pairing");
  if (!device.household_id) return oldError(409, "not_paired", "register the parent first");
  const now = nowMs();
  const code = newPairCode();
  const expiresAt = now + CODE_TTL_MS;
  await env.DB.prepare("INSERT INTO pair_codes (code, household_id, created_at, expires_at) VALUES (?, ?, ?, ?)")
    .bind(code, device.household_id, now, expiresAt)
    .run();
  await audit(env, device.household_id, device.id, "pair.code_created", null, null);
  return json({ code, expires_at: toSeconds(expiresAt), ttl_seconds: Math.round(CODE_TTL_MS / 1000) }, 201);
}

/** POST /v1/revoke — old: 200 { revoked: <device id> }, and pending commands are cancelled. */
async function revokeCompat(env, device, bodyBytes) {
  const body = parseJson(bodyBytes);
  if (!body) return oldError(400, "bad_json");
  const targetId = String(body.device_id || device.id);
  const target = await env.DB.prepare("SELECT id, household_id, role, revoked_at FROM devices WHERE id = ?")
    .bind(targetId)
    .first();
  if (!target) return oldError(404, "unknown_device");
  if (target.id !== device.id && (!device.household_id || target.household_id !== device.household_id)) {
    return oldError(403, "not_same_household");
  }
  // Same household is not enough: only a parent may revoke a device other than itself, and only a
  // child device. Without this a paired child could revoke the parent's device, and the parent's
  // device id cannot register again (its key is already stored), so the whole household would be
  // locked out of the relay by the monitored phone.
  if (target.id !== device.id && (device.role !== "parent" || target.role !== "child")) {
    return oldError(403, "not_allowed");
  }
  const now = nowMs();
  await env.DB.batch([
    env.DB.prepare("UPDATE devices SET revoked_at = ? WHERE id = ? AND revoked_at IS NULL").bind(now, targetId),
    // The old relay marked queued commands cancelled so the child stopped seeing them.
    env.DB.prepare("UPDATE commands SET acked_at = ?, status = 'cancelled' WHERE device_id = ? AND acked_at IS NULL")
      .bind(now, targetId),
    env.DB.prepare("DELETE FROM nonces WHERE device_id = ?").bind(targetId),
  ]);
  await audit(env, device.household_id, device.id, "device_revoked", targetId, null);
  return json({ revoked: targetId }, 200);
}

/** POST /v1/command, old shape: { type, payload } with no device id. 201 { id, status, type, payload, expires_at, pushed }. */
async function commandCompat(env, device, body) {
  if (device.role !== "parent") return oldError(403, "not_parent");
  if (!device.household_id) return oldError(409, "not_paired", "start a pairing code first");
  if (!body.type) return oldError(400, "bad_type", OLD_COMMAND_TYPES.join(", "));
  if (!OLD_COMMAND_TYPES.includes(body.type)) return oldError(400, "bad_type", OLD_COMMAND_TYPES.join(", "));
  const child = await env.DB.prepare(
    "SELECT id FROM devices WHERE household_id = ? AND role = 'child' AND revoked_at IS NULL ORDER BY created_at LIMIT 1",
  )
    .bind(device.household_id)
    .first();
  if (!child) return oldError(409, "no_child", "no paired child device");
  const payload = body.payload && typeof body.payload === "object" ? body.payload : {};
  const now = nowMs();
  const id = newId("cmd");
  await env.DB.prepare(
    "INSERT INTO commands (id, household_id, device_id, type, payload, created_at) VALUES (?, ?, ?, ?, ?, ?)",
  )
    .bind(id, device.household_id, child.id, String(body.type).slice(0, 40), JSON.stringify(payload), now)
    .run();
  await audit(env, device.household_id, device.id, "command.queued", body.type, null);
  // The old relay pushed to a connected child and said whether the push landed. This backend has no
  // cross-isolate push, so the child picks it up on its next poll (12 s) and pushed is always false.
  return json({ id, status: "queued", type: body.type, payload, expires_at: toSeconds(now + 60 * 1000), pushed: false }, 201);
}

/** GET /v1/household — the new shape (children[]) plus the old one (devices[]) in the same answer. */
async function householdBoth(env, device) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  if (!device.household_id) return json({ household_id: null, children: [], devices: [] }, 200);
  const rows = await env.DB.prepare(
    "SELECT d.id, d.role, d.name, d.created_at, d.revoked_at, s.ts AS status_ts " +
      "FROM devices d LEFT JOIN device_status s ON s.device_id = d.id WHERE d.household_id = ? ORDER BY d.created_at",
  )
    .bind(device.household_id)
    .all();
  const all = rows.results || [];
  const children = all
    .filter((d) => d.role === "child" && !d.revoked_at)
    .map((d) => ({ id: d.id, name: d.name || "جهاز" }));
  const devices = all.map((d) => ({
    id: d.id,
    role: d.role,
    name: d.name || "",
    last_seen: d.status_ts ? Number(d.status_ts) : null,
    paired_at: Number(d.created_at) || null,
    revoked: Boolean(d.revoked_at),
  }));
  return json({ household_id: device.household_id, children, devices }, 200);
}

/**
 * /v1/ws/parent — the old relay's parent channel, without a Durable Object.
 *
 * The old relay held the socket in a Durable Object and pushed events and photos the moment they
 * were written. A Worker cannot reach a socket held by another isolate, so this channel uses the
 * app's own ping as its clock: it flushes once on connect and again on every inbound frame. The
 * app pings every ~25 s, so the worst case is a 25 s delay — the frames it receives are the old
 * ones, byte for byte: {type:"event"}, {type:"photo"} followed by the JPEG as a binary frame,
 * {type:"revoked"}, {type:"pong", at}.
 *
 * A photo delivered here counts as fetched: it is stamped and freed, exactly like a GET /v1/photo.
 */
async function parentSocket(request, env) {
  const upgrade = request.headers.get("Upgrade") || "";
  if (upgrade.toLowerCase() !== "websocket") return json({ error: "expected_websocket" }, 426);

  const auth = await authenticate(request, env, new Uint8Array(0));
  if (auth.error) return oldError(auth.status, auth.error);
  const device = await deviceRow(env, auth.deviceId);
  if (!device || device.revoked_at) return oldError(403, "device_revoked");
  if (device.role !== "parent") return oldError(403, "not_parent");

  const pair = new WebSocketPair();
  const [client, server] = Object.values(pair);
  server.accept();

  const householdId = device.household_id;
  let eventCursor = 0;
  let photoCursor = 0;
  let closed = false;

  const send = (obj) => {
    if (closed) return;
    try {
      server.send(JSON.stringify(obj));
    } catch (e) {
      closed = true;
    }
  };

  const flush = async () => {
    if (closed || !householdId) return;
    // Oldest first, bounded: a reconnect must not dump the whole history in one go.
    const events = await env.DB.prepare(
      "SELECT id, device_id, type, kind, message, payload, ts FROM events WHERE household_id = ? AND ts > ? ORDER BY ts ASC LIMIT 50",
    )
      .bind(householdId, eventCursor)
      .all();
    for (const r of events.results || []) {
      let extra = {};
      if (r.payload) {
        try {
          extra = JSON.parse(r.payload) || {};
        } catch (e) {
          extra = {};
        }
      }
      send({
        type: "event",
        event: {
          id: r.id,
          device_id: r.device_id,
          created_at: toSeconds(Number(r.ts)),
          type: r.type,
          kind: r.kind || r.type,
          message: r.message || r.kind || r.type,
          ...extra,
        },
      });
      if (Number(r.ts) > eventCursor) eventCursor = Number(r.ts);
    }

    const photos = await env.DB.prepare(
      "SELECT id, kind, bytes_b64, size, created_at FROM photos WHERE household_id = ? AND created_at > ? AND fetched_at IS NULL ORDER BY created_at ASC LIMIT 10",
    )
      .bind(householdId, photoCursor)
      .all();
    for (const p of photos.results || []) {
      const bytes = b64ToBytes(p.bytes_b64);
      send({
        type: "photo",
        id: p.id,
        kind: p.kind || "back",
        bytes: Number(p.size),
        sha256: await sha256Hex(bytes),
        created_at: toSeconds(Number(p.created_at)),
      });
      try {
        server.send(bytes.buffer);
      } catch (e) {
        closed = true;
      }
      // Delivered is fetched: the quota frees up and the row is cleaned on the next sweep.
      await env.DB.prepare("UPDATE photos SET fetched_at = ? WHERE id = ?").bind(nowMs(), p.id).run();
      if (Number(p.created_at) > photoCursor) photoCursor = Number(p.created_at);
    }
  };

  server.addEventListener("message", async (event) => {
    let type = "";
    try {
      type = JSON.parse(event.data).type || "";
    } catch (e) {
      type = "";
    }
    if (type === "ping") send({ type: "pong", at: toSeconds(nowMs()) });
    try {
      await flush();
    } catch (e) {
      // A failed flush must not kill the socket; the next frame tries again.
    }
  });

  try {
    await flush();
  } catch (e) {
    // same: the socket stays open
  }
  return new Response(null, { status: 101, webSocket: client });
}
