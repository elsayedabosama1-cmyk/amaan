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
const CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; // no 0/O/1/I: read out loud without mistakes
const MAX_PHOTO_BYTES = 400 * 1024;
const RATE_LIMIT_PER_MINUTE = 120;

/* ------------------------------------------------------------------ small helpers */

const enc = new TextEncoder();

function json(body, status = 200, extra = {}) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", ...extra },
  });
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

async function sha256Hex(bytes) {
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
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
  if (!keyRow) return { error: "unknown_device", status: 401 };

  const url = new URL(request.url);
  const bodyHash = await sha256Hex(bodyBytes);
  const jwk = JSON.parse(keyRow.pubkey);
  // The protocol signs the path only, with no query string. A caller that signs the path plus its
  // query is accepted too, because both strings are bound to the same request; nothing else is.
  const candidates = [
    `${request.method}\n${url.pathname}\n${bodyHash}\n${ts}\n${nonce}`,
    `${request.method}\n${url.pathname}${url.search}\n${bodyHash}\n${ts}\n${nonce}`,
  ];
  let ok = false;
  for (const message of candidates) {
    if (await verifyWithJwk(jwk, sig, message)) { ok = true; break; }
  }
  if (!ok) return { error: "bad_signature", status: 401 };

  // Replay protection: one nonce, once. The primary key does the work.
  try {
    await env.DB.prepare("INSERT INTO nonces (device_id, nonce, ts) VALUES (?, ?, ?)").bind(deviceId, nonce, ts).run();
  } catch (e) {
    return { error: "replayed_nonce", status: 409 };
  }

  const limited = await rateLimited(env, deviceId, nowSec);
  if (limited) return { error: "rate_limited", status: 429 };

  return { deviceId, ts, nonce };
}

async function verifyWithJwk(jwk, sigB64u, message) {
  try {
    const key = await crypto.subtle.importKey(
      "jwk",
      { kty: "EC", crv: "P-256", x: jwk.x, y: jwk.y, ext: true },
      { name: "ECDSA", namedCurve: "P-256" },
      false,
      ["verify"],
    );
    return await crypto.subtle.verify(
      { name: "ECDSA", hash: "SHA-256" },
      key,
      b64uToBytes(sigB64u),
      enc.encode(message),
    );
  } catch (e) {
    return false;
  }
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
  async fetch(request, env, ctx) {
    const url = new URL(request.url);
    const path = url.pathname;

    try {
      if (path === "/health") return json({ ok: true, service: "amaan-backend", time: nowMs() });

      if (path === "/v1/ws/child") return childSocket(request);

      const isWrite = request.method !== "GET";
      const bodyBytes = isWrite ? new Uint8Array(await request.arrayBuffer()) : new Uint8Array(0);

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
        case "/v1/command":
          return await queueCommand(env, device, bodyBytes);
        case "/v1/event":
          return await recordEvent(env, device, bodyBytes);
        case "/v1/photo":
          return request.method === "PUT"
            ? await storePhoto(env, device, bodyBytes, request)
            : await sendPhoto(env, device, url);
        case "/v1/children":
          return await listChildren(env, device);
        case "/v1/events":
          return await listEvents(env, device, url);
        case "/v1/household":
          return await householdInfo(env, device);
        case "/v1/account":
          return request.method === "DELETE"
            ? await deleteAccount(env, device)
            : json({ error: "method_not_allowed" }, 405);
        default:
          return json({ error: "not_found" }, 404);
      }
    } catch (e) {
      return json({ error: "server_error", detail: String(e && e.message ? e.message : e) }, 500);
    }
  },
};

/* ------------------------------------------------------------------ register + pairing */

async function register(request, env, bodyBytes) {
  if (request.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  const body = parseJson(bodyBytes);
  if (!body) return json({ error: "bad_json" }, 400);
  const role = body.role === "parent" ? "parent" : body.role === "child" ? "child" : null;
  if (!role) return json({ error: "bad_role" }, 400);
  const pubkey = body.pubkey;
  if (!pubkey || !pubkey.x || !pubkey.y) return json({ error: "bad_pubkey" }, 400);

  const deviceId = request.headers.get("x-amaan-device") || "";
  const ts = Number(request.headers.get("x-amaan-ts") || "0");
  const nonce = request.headers.get("x-amaan-nonce") || "";
  const sig = request.headers.get("x-amaan-sig") || "";
  if (!deviceId || !ts || !nonce || !sig) return json({ error: "missing_headers" }, 401);
  const nowSec = Math.floor(nowMs() / 1000);
  if (Math.abs(nowSec - ts) > TS_WINDOW_SECONDS) return json({ error: "stale_timestamp" }, 401);

  const url = new URL(request.url);
  const message = `${request.method}\n${url.pathname}\n${await sha256Hex(bodyBytes)}\n${ts}\n${nonce}`;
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

  const row = await env.DB.prepare("SELECT * FROM pair_codes WHERE code = ?").bind(code).first();
  if (!row) return json({ error: "bad_code" }, 404);
  if (row.used_at) return json({ error: "code_used" }, 409);
  if (row.expires_at < nowMs()) return json({ error: "code_expired" }, 410);

  const other = await env.DB.prepare(
    "SELECT id FROM devices WHERE household_id = ? AND role = 'child' AND id <> ?",
  ).bind(row.household_id, device.id).first();
  if (other) return json({ error: "household_full" }, 409);

  const now = nowMs();
  await env.DB.prepare("UPDATE pair_codes SET used_at = ? WHERE code = ?").bind(now, code).run();
  await env.DB.prepare("UPDATE devices SET household_id = ? WHERE id = ?").bind(row.household_id, device.id).run();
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
  const row = await env.DB.prepare(
    "SELECT id, type, payload FROM commands WHERE device_id = ? AND acked_at IS NULL ORDER BY created_at LIMIT 1",
  ).bind(device.id).first();
  if (!row) return new Response(null, { status: 204 });
  await env.DB.prepare("UPDATE commands SET attempts = attempts + 1 WHERE id = ?").bind(row.id).run();
  const command = { id: row.id, type: row.type };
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

async function queueCommand(env, device, bodyBytes) {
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
  const id = newId("cmd");
  await env.DB.prepare(
    "INSERT INTO commands (id, household_id, device_id, type, payload, created_at) VALUES (?, ?, ?, ?, ?, ?)",
  ).bind(id, device.household_id, target.id, String(body.type).slice(0, 40), body.payload ? JSON.stringify(body.payload) : null, nowMs()).run();
  return json({ id }, 201);
}

/* ------------------------------------------------------------------ events + photos */

async function recordEvent(env, device, bodyBytes) {
  const body = parseJson(bodyBytes);
  if (!body || !body.type) return json({ error: "bad_request" }, 400);
  if (!device.household_id) return json({ error: "not_paired" }, 409);
  const now = nowMs();
  const ts = Number(body.ts) || now;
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
  const kind = (request.headers.get("x-amaan-kind") || "back").slice(0, 20);
  const id = newId("ph");
  await env.DB.prepare(
    "INSERT INTO photos (id, household_id, device_id, kind, bytes_b64, size, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
  ).bind(id, device.household_id, device.id, kind, bytesToB64(bodyBytes), bodyBytes.length, nowMs()).run();
  // The bytes stay here until the parent fetches them: a photo must not be lost because the parent
  // phone happened to be asleep at the moment it was taken.
  return json({ ok: true, id }, 201);
}

async function sendPhoto(env, device, url) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  const id = url.searchParams.get("id") || "";
  const row = await env.DB.prepare("SELECT * FROM photos WHERE id = ?").bind(id).first();
  if (!row) return json({ error: "not_found" }, 404);
  if (row.household_id !== device.household_id) return json({ error: "not_your_device" }, 403);
  await env.DB.prepare("UPDATE photos SET fetched_at = ? WHERE id = ?").bind(nowMs(), id).run();
  const bytes = b64uToBytes(row.bytes_b64.replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, ""));
  return new Response(bytes, {
    status: 200,
    headers: { "content-type": "image/jpeg", "x-amaan-kind": row.kind || "back", "x-amaan-ts": String(row.created_at) },
  });
}

/* ------------------------------------------------------------------ parent reads */

async function listChildren(env, device) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  if (!device.household_id) return json({ children: [] }, 200);
  const rows = await env.DB.prepare(
    "SELECT d.id, d.name, d.created_at, s.battery, s.locked, s.ts AS status_ts, " +
      "(SELECT MAX(ts) FROM events e WHERE e.device_id = d.id) AS last_event_ts " +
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
  }));
  return json({ children }, 200);
}

async function listEvents(env, device, url) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  const since = Number(url.searchParams.get("since") || "0") || 0;
  const rows = await env.DB.prepare(
    "SELECT id, device_id, type, kind, message, ts FROM events WHERE household_id = ? AND ts >= ? ORDER BY ts DESC LIMIT 200",
  ).bind(device.household_id, since).all();
  const events = (rows.results || []).map((r) => ({
    id: r.id,
    device_id: r.device_id,
    type: r.type,
    kind: r.kind || r.type,
    message: r.message || r.kind || r.type,
    ts: r.ts,
  }));
  return json({ events }, 200);
}

async function householdInfo(env, device) {
  if (!device.household_id) return json({ household_id: null }, 200);
  const kids = await env.DB.prepare(
    "SELECT id, name FROM devices WHERE household_id = ? AND role = 'child'",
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
  for (const id of ids) {
    await env.DB.prepare("DELETE FROM device_keys WHERE device_id = ?").bind(id).run();
    await env.DB.prepare("DELETE FROM device_status WHERE device_id = ?").bind(id).run();
    await env.DB.prepare("DELETE FROM locations WHERE device_id = ?").bind(id).run();
    await env.DB.prepare("DELETE FROM safe_zones WHERE device_id = ?").bind(id).run();
    await env.DB.prepare("DELETE FROM commands WHERE device_id = ?").bind(id).run();
    await env.DB.prepare("DELETE FROM photos WHERE device_id = ?").bind(id).run();
    await env.DB.prepare("DELETE FROM nonces WHERE device_id = ?").bind(id).run();
    await env.DB.prepare("DELETE FROM rate_limits WHERE device_id = ?").bind(id).run();
  }
  await env.DB.prepare("DELETE FROM events WHERE household_id = ?").bind(householdId).run();
  await env.DB.prepare("DELETE FROM pair_codes WHERE household_id = ?").bind(householdId).run();
  await env.DB.prepare("DELETE FROM device_bindings WHERE household_id = ?").bind(householdId).run();
  await env.DB.prepare("DELETE FROM devices WHERE household_id = ?").bind(householdId).run();
  await env.DB.prepare("DELETE FROM households WHERE id = ?").bind(householdId).run();
  return json({ deleted: true, devices: ids.length }, 200);
}

/* ------------------------------------------------------------------ socket */

/**
 * The child app opens /v1/ws/child and treats it as a fast path; polling is the delivery guarantee.
 * Without a Durable Object a Worker cannot push from another request, so this socket answers pings
 * and otherwise stays quiet. Commands still arrive, on the next poll (12 seconds).
 */
function childSocket(request) {
  const upgrade = request.headers.get("Upgrade") || "";
  if (upgrade.toLowerCase() !== "websocket") return json({ error: "expected_websocket" }, 426);
  const pair = new WebSocketPair();
  const [client, server] = Object.values(pair);
  server.accept();
  server.addEventListener("message", (event) => {
    let type = "";
    try {
      type = JSON.parse(event.data).type || "";
    } catch (e) {
      type = "";
    }
    if (type === "ping") server.send(JSON.stringify({ type: "pong", ts: nowMs() }));
  });
  return new Response(null, { status: 101, webSocket: client });
}
