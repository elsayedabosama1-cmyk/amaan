var __defProp = Object.defineProperty;
var __name = (target, value) => __defProp(target, "name", { value, configurable: true });

// worker.js
var TS_WINDOW_SECONDS = 120;
var CODE_TTL_MS = 10 * 60 * 1e3;
var CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
var MAX_PHOTO_BYTES = 400 * 1024;
var MAX_JSON_BYTES = 32 * 1024;
var MAX_QUERY_BYTES = 512;
var MAX_QUERY_PAIRS = 10;
var MAX_QUERY_KEY = 64;
var MAX_PHOTOS_PER_HOUSEHOLD = 60;
var MAX_AVATAR_BYTES = 150 * 1024;
var MAX_PHOTO_BYTES_PER_HOUSEHOLD = 16 * 1024 * 1024;
var RATE_LIMIT_PER_MINUTE = 120;
var COMMAND_MAX_TTL_MS = 10 * 60 * 1e3;
var enc = new TextEncoder();
function json(body, status = 200, extra = {}) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", ...extra }
  });
}
__name(json, "json");
function b64uToBytes(s) {
  const pad = s.length % 4 === 0 ? "" : "=".repeat(4 - s.length % 4);
  const b64 = (s + pad).replace(/-/g, "+").replace(/_/g, "/");
  const bin = atob(b64);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}
__name(b64uToBytes, "b64uToBytes");
function bytesToB64(bytes) {
  let bin = "";
  const chunk = 32768;
  for (let i = 0; i < bytes.length; i += chunk) {
    bin += String.fromCharCode.apply(null, bytes.subarray(i, i + chunk));
  }
  return btoa(bin);
}
__name(bytesToB64, "bytesToB64");
function b64ToBytes(s) {
  const bin = atob(String(s));
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}
__name(b64ToBytes, "b64ToBytes");
async function sha256Hex(bytes) {
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
}
__name(sha256Hex, "sha256Hex");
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
  pairs.sort((a, b) => a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : a[1] < b[1] ? -1 : a[1] > b[1] ? 1 : 0);
  for (let i = 1; i < pairs.length; i++) {
    if (pairs[i][0] === pairs[i - 1][0]) return { error: "duplicate_query_key" };
  }
  return { value: pairs.map(([k, v]) => rfc3986(k) + "=" + rfc3986(v)).join("&") };
}
__name(canonicalQuery, "canonicalQuery");
function rfc3986(s) {
  let out = "";
  for (const byte of enc.encode(s)) {
    const c = String.fromCharCode(byte);
    out += /[A-Za-z0-9\-._~]/.test(c) ? c : "%" + byte.toString(16).toUpperCase().padStart(2, "0");
  }
  return out;
}
__name(rfc3986, "rfc3986");
function signedString(method, url, bodyHash, ts, nonce, canon) {
  const query = canon ? "?" + canon : "";
  return `${method}
${url.pathname}${query}
${bodyHash}
${ts}
${nonce}`;
}
__name(signedString, "signedString");
function newId(prefix) {
  return prefix + "-" + crypto.randomUUID();
}
__name(newId, "newId");
function nowMs() {
  return Date.now();
}
__name(nowMs, "nowMs");
function newPairCode() {
  const bytes = new Uint8Array(8);
  crypto.getRandomValues(bytes);
  let out = "";
  for (const b of bytes) out += CODE_ALPHABET[b % CODE_ALPHABET.length];
  return out;
}
__name(newPairCode, "newPairCode");
async function authenticate(request, env, bodyBytes, { allowUnregistered = false } = {}) {
  const deviceId = request.headers.get("x-amaan-device") || "";
  const ts = Number(request.headers.get("x-amaan-ts") || "0");
  const nonce = request.headers.get("x-amaan-nonce") || "";
  const sig = request.headers.get("x-amaan-sig") || "";
  if (!deviceId || !ts || !nonce || !sig) return { error: "missing_headers", status: 401 };
  const nowSec = Math.floor(nowMs() / 1e3);
  if (Math.abs(nowSec - ts) > TS_WINDOW_SECONDS) return { error: "stale_timestamp", status: 401 };
  let keyRow = await env.DB.prepare("SELECT pubkey FROM device_keys WHERE device_id = ?").bind(deviceId).first();
  if (!keyRow && allowUnregistered) {
    return { deviceId, ts, nonce, sig, pendingKey: true };
  }
  if (!keyRow) return { error: "unknown_device", status: 401 };
  const url = new URL(request.url);
  const bodyHash = await sha256Hex(bodyBytes);
  let jwk;
  try {
    jwk = JSON.parse(keyRow.pubkey);
  } catch (e) {
    return { error: "bad_stored_key", status: 500 };
  }
  const canon = canonicalQuery(url.searchParams);
  if (canon.error) return { error: canon.error, status: 400 };
  const message = signedString(request.method, url, bodyHash, ts, nonce, canon.value);
  if (!await verifyWithJwk(jwk, sig, message)) return { error: "bad_signature", status: 401 };
  try {
    await env.DB.prepare("INSERT INTO nonces (device_id, nonce, ts) VALUES (?, ?, ?)").bind(deviceId, nonce, ts).run();
  } catch (e) {
    const seen = await env.DB.prepare("SELECT 1 AS seen FROM nonces WHERE device_id = ? AND nonce = ?").bind(deviceId, nonce).first();
    if (seen) return { error: "replayed_nonce", status: 409 };
    throw e;
  }
  const limited = await rateLimited(env, deviceId, nowSec);
  if (limited) return { error: "rate_limited", status: 429 };
  await pruneOld(env, deviceId, nowSec);
  return { deviceId, ts, nonce };
}
__name(authenticate, "authenticate");
async function verifyWithJwk(jwk, sigB64u, message) {
  let key;
  try {
    key = await crypto.subtle.importKey(
      "jwk",
      { kty: "EC", crv: "P-256", x: jwk.x, y: jwk.y, ext: true },
      { name: "ECDSA", namedCurve: "P-256" },
      false,
      ["verify"]
    );
  } catch (e) {
    return false;
  }
  const raw = b64uToBytes(sigB64u);
  const data = enc.encode(message);
  try {
    if (await crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, key, raw, data)) return true;
    const converted = derToRaw(raw);
    if (converted && await crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, key, converted, data)) return true;
    return false;
  } catch (e) {
    return false;
  }
}
__name(verifyWithJwk, "verifyWithJwk");
function derToRaw(der) {
  let i = 0;
  if (der.length < 8 || der[i++] !== 48) return null;
  if (der[i] & 128) i += 1 + (der[i] & 127);
  else i += 1;
  const out = new Uint8Array(64);
  for (let slot = 0; slot < 2; slot++) {
    if (der[i++] !== 2) return null;
    let len = der[i++];
    if (len & 128) {
      const n = len & 127;
      if (n > 3) return null;
      len = 0;
      for (let k = 0; k < n; k++) len = len << 8 | der[i++];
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
__name(derToRaw, "derToRaw");
async function pruneOld(env, deviceId, nowSec) {
  await env.DB.batch([
    env.DB.prepare("DELETE FROM nonces WHERE device_id = ? AND ts < ?").bind(deviceId, nowSec - 600),
    env.DB.prepare("DELETE FROM rate_limits WHERE device_id = ? AND window_start < ?").bind(deviceId, nowSec - 3600)
  ]);
}
__name(pruneOld, "pruneOld");
async function rateLimited(env, deviceId, nowSec) {
  const windowStart = nowSec - nowSec % 60;
  await env.DB.prepare(
    "INSERT INTO rate_limits (device_id, window_start, count) VALUES (?, ?, 1) ON CONFLICT(device_id, window_start) DO UPDATE SET count = count + 1"
  ).bind(deviceId, windowStart).run();
  const row = await env.DB.prepare(
    "SELECT count FROM rate_limits WHERE device_id = ? AND window_start = ?"
  ).bind(deviceId, windowStart).first();
  return (row?.count || 0) > RATE_LIMIT_PER_MINUTE;
}
__name(rateLimited, "rateLimited");
async function deviceRow(env, deviceId) {
  return env.DB.prepare("SELECT id, household_id, role, name, revoked_at FROM devices WHERE id = ?").bind(deviceId).first();
}
__name(deviceRow, "deviceRow");
var worker_default = {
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
    if (ctx && typeof ctx.waitUntil === "function") ctx.waitUntil(maybeRunRetention(env));
    return response;
  }
};
async function handleRequest(request, env, ctx) {
  const url = new URL(request.url);
  const path = url.pathname;
  try {
    if (path === "/health") {
      try {
        const row = await env.DB.prepare("SELECT 1 AS ok").first();
        return json({ ok: !!(row && row.ok === 1), service: "amaan-backend", db: "ok", time: nowMs() });
      } catch (e) {
        return json({ ok: false, service: "amaan-backend", db: "error", detail: String(e && e.message ? e.message : e) }, 503);
      }
    }
    if (path === "/v1/ws/child") return await childSocket(request, env);
    if (path === "/v1/ws/parent") return await parentSocket(request, env);
    if (path.startsWith("/v1/photo/") && request.method === "GET") {
      return json({ error: "photos_are_live_only", message: "photos are delivered live and never stored" }, 410);
    }
    const isWrite = request.method !== "GET";
    const bodyBytes = isWrite ? new Uint8Array(await request.arrayBuffer()) : new Uint8Array(0);
    const bodyLimit = path === "/v1/photo" ? MAX_PHOTO_BYTES : path === "/v1/avatar" ? MAX_AVATAR_BYTES : MAX_JSON_BYTES;
    if (bodyBytes.length > bodyLimit) {
      const tooLarge = path === "/v1/photo" ? "photo_too_large" : path === "/v1/avatar" ? "avatar_too_large" : "payload_too_large";
      return json({ error: tooLarge, max: bodyLimit }, 413);
    }
    if (path === "/v1/register") return await register(request, env, bodyBytes);
    if (path === "/v1/pair/claim") return await claimPairing(request, env, bodyBytes);
    const auth = await authenticate(request, env, bodyBytes);
    if (auth.error) return json({ error: auth.error }, auth.status);
    const device = await deviceRow(env, auth.deviceId);
    if (!device || device.revoked_at) return json({ error: "device_revoked" }, 403);
    switch (path) {
      case "/v1/pair/code":
        return await createPairCode(request, env, device);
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
      case "/v1/apps":
        return request.method === "POST" ? await replaceApps(env, device, bodyBytes) : await listApps(env, device, url);
      case "/v1/protection":
        return await protectionStatus(env, device);
      case "/v1/commands":
        return await listCommands(env, device, url);
      case "/v1/command/state":
        return await reportCommandState(request, env, device, bodyBytes);
      case "/v1/command/next":
        return await nextCommand(env, device);
      case "/v1/command/ack":
        return await ackCommand(env, device, bodyBytes);
      case "/v1/event":
        return await recordEvent(env, device, bodyBytes);
      case "/v1/avatar":
        return request.method === "PUT" ? await storeAvatar(env, device, bodyBytes, request) : await sendAvatar(env, device, url);
      case "/v1/photo":
        return request.method === "PUT" ? await storePhoto(env, device, bodyBytes, request) : await sendPhoto(env, device, url);
      // The old relay never stored photos: it answered /v1/photo/<id> with 410 and delivered the
      // bytes live over the parent socket. The parent app still asks this way, so the path keeps
      // answering the way that app expects. /v1/photo?id= is the new route and is untouched.
      case "/v1/pair/start":
        return await pairStartCompat(env, device);
      case "/v1/revoke":
        return await revokeCompat(env, device, bodyBytes);
      case "/v1/command": {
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
      case "/v1/device/revoke":
        return await revokeDevice(request, env, device, bodyBytes);
      case "/v1/device":
        return await deleteDevice(request, env, device, bodyBytes);
      case "/v1/account":
        return request.method === "DELETE" ? await deleteAccount(env, device) : json({ error: "method_not_allowed" }, 405);
      default:
        return json({ error: "not_found" }, 404);
    }
  } catch (e) {
    return json({ error: "server_error", detail: String(e && e.message ? e.message : e) }, 500);
  }
}
__name(handleRequest, "handleRequest");
async function register(request, env, bodyBytes) {
  if (request.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  const body = parseJson(bodyBytes);
  if (!body) return json({ error: "bad_json" }, 400);
  const role = body.role === "parent" ? "parent" : body.role === "child" ? "child" : null;
  if (!role) return json({ error: "bad_role" }, 400);
  const pubkey = body.pubkey;
  if (!pubkey || !pubkey.x || !pubkey.y) return json({ error: "bad_pubkey" }, 400);
  try {
    await crypto.subtle.importKey(
      "jwk",
      { kty: "EC", crv: "P-256", x: pubkey.x, y: pubkey.y, ext: true },
      { name: "ECDSA", namedCurve: "P-256" },
      false,
      ["verify"]
    );
  } catch (e) {
    return json({ error: "bad_pubkey" }, 400);
  }
  const deviceId = request.headers.get("x-amaan-device") || "";
  const ts = Number(request.headers.get("x-amaan-ts") || "0");
  const nonce = request.headers.get("x-amaan-nonce") || "";
  const sig = request.headers.get("x-amaan-sig") || "";
  if (!deviceId || !ts || !nonce || !sig) return json({ error: "missing_headers" }, 401);
  const nowSec = Math.floor(nowMs() / 1e3);
  if (Math.abs(nowSec - ts) > TS_WINDOW_SECONDS) return json({ error: "stale_timestamp" }, 401);
  const url = new URL(request.url);
  const canon = canonicalQuery(url.searchParams);
  if (canon.error) return json({ error: canon.error }, 400);
  const message = signedString(request.method, url, await sha256Hex(bodyBytes), ts, nonce, canon.value);
  if (!await verifyWithJwk(pubkey, sig, message)) return json({ error: "bad_signature" }, 401);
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
    "INSERT INTO devices (id, household_id, role, name, created_at) VALUES (?, ?, ?, ?, ?)"
  ).bind(deviceId, householdId, role, String(body.name || "").slice(0, 80), now).run();
  await env.DB.prepare("INSERT INTO device_keys (device_id, pubkey, created_at) VALUES (?, ?, ?)").bind(deviceId, JSON.stringify(pubkey), now).run();
  if (householdId) {
    await env.DB.prepare("INSERT INTO device_bindings (id, household_id, device_id, bound_at) VALUES (?, ?, ?, ?)").bind(newId("bind"), householdId, deviceId, now).run();
  }
  return json({ status: "created", role, household_id: householdId }, 201);
}
__name(register, "register");
async function createPairCode(request, env, device) {
  if (request.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  if (!device.household_id) return json({ error: "no_household" }, 409);
  const now = nowMs();
  const code = newPairCode();
  await env.DB.prepare(
    "INSERT INTO pair_codes (code, household_id, created_at, expires_at) VALUES (?, ?, ?, ?)"
  ).bind(code, device.household_id, now, now + CODE_TTL_MS).run();
  return json({ code, expires_in: CODE_TTL_MS / 1e3 }, 200);
}
__name(createPairCode, "createPairCode");
async function claimPairing(request, env, bodyBytes) {
  if (request.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  const body = parseJson(bodyBytes);
  if (!body) return json({ error: "bad_json" }, 400);
  const code = String(body.code || "").toUpperCase().replace(/[^A-Z0-9]/g, "");
  if (code.length !== 8) return json({ error: "bad_code" }, 400);
  const auth = await authenticate(request, env, bodyBytes);
  if (auth.error) return json({ error: auth.error }, auth.status);
  const device = await deviceRow(env, auth.deviceId);
  if (!device) return json({ error: "unknown_device" }, 401);
  if (device.role !== "child") return json({ error: "child_only" }, 403);
  const row = await env.DB.prepare("SELECT household_id, used_at, expires_at FROM pair_codes WHERE code = ?").bind(code).first();
  if (!row) return json({ error: "bad_code" }, 404);
  if (row.used_at) return json({ error: "code_used" }, 409);
  if (row.expires_at < nowMs()) return json({ error: "code_expired" }, 410);
  if (device.household_id) return json({ error: "already_paired" }, 409);
  const now = nowMs();
  const claimed = await env.DB.prepare(
    "UPDATE pair_codes SET used_at = ? WHERE code = ? AND used_at IS NULL AND expires_at >= ?"
  ).bind(now, code, now).run();
  if (!claimed.meta || claimed.meta.changes !== 1) {
    const after = await env.DB.prepare("SELECT used_at, expires_at FROM pair_codes WHERE code = ?").bind(code).first();
    if (!after) return json({ error: "bad_code" }, 404);
    if (after.used_at) return json({ error: "code_used" }, 409);
    return json({ error: "code_expired" }, 410);
  }
  await env.DB.prepare("UPDATE devices SET household_id = ? WHERE id = ? AND household_id IS NULL").bind(row.household_id, device.id).run();
  await env.DB.prepare("INSERT INTO device_bindings (id, household_id, device_id, bound_at) VALUES (?, ?, ?, ?)").bind(newId("bind"), row.household_id, device.id, now).run();
  const relink = await env.DB.prepare(
    "SELECT id, household_id, old_device_id, requested_by, code, status, expires_at FROM relink_requests WHERE code = ? AND status IN ('waiting','claimed')"
  ).bind(code).first();
  if (relink) return await claimRelink(env, relink, device, now);
  const parent = await env.DB.prepare(
    "SELECT d.id, d.name, k.pubkey FROM devices d JOIN device_keys k ON k.device_id = d.id WHERE d.household_id = ? AND d.role = 'parent' AND d.revoked_at IS NULL ORDER BY d.created_at LIMIT 1"
  ).bind(row.household_id).first();
  const answer = { household_id: row.household_id };
  if (parent) {
    if (parent.name) answer.parent_name = parent.name;
    try {
      answer.parent_pubkey = JSON.parse(parent.pubkey);
    } catch (e) {
      answer.parent_pubkey_missing = true;
    }
  } else {
    answer.parent_pubkey_missing = true;
  }
  return json(answer, 200);
}
__name(claimPairing, "claimPairing");
var RELINK_WINDOW_MS = 24 * 60 * 60 * 1e3;
async function claimRelink(env, relink, device, now) {
  const oldKey = await env.DB.prepare("SELECT pubkey FROM device_keys WHERE device_id = ?").bind(relink.old_device_id).first();
  const newKey = await env.DB.prepare("SELECT pubkey FROM device_keys WHERE device_id = ?").bind(device.id).first();
  const sameKey = !!(oldKey && newKey && oldKey.pubkey === newKey.pubkey);
  if (sameKey) {
    await finishRelink(env, relink, device.id, true, now);
    return json({ household_id: relink.household_id, relink: "done" }, 200);
  }
  await env.DB.prepare("UPDATE devices SET revoked_at = ? WHERE id = ?").bind(now, device.id).run();
  await env.DB.prepare(
    "UPDATE relink_requests SET status = 'claimed', new_device_id = ?, same_key = 0, claimed_at = ? WHERE id = ?"
  ).bind(device.id, now, relink.id).run();
  await audit(env, relink.household_id, device.id, "relink_claimed", relink.old_device_id, { request: relink.id });
  return json({ household_id: relink.household_id, relink: "awaiting_approval" }, 200);
}
__name(claimRelink, "claimRelink");
async function finishRelink(env, relink, newDeviceId, sameKey, now) {
  const old = await env.DB.prepare("SELECT id, name FROM devices WHERE id = ?").bind(relink.old_device_id).first();
  await env.DB.prepare("UPDATE devices SET name = ?, revoked_at = NULL WHERE id = ?").bind(old ? old.name : null, newDeviceId).run();
  await env.DB.prepare("UPDATE devices SET revoked_at = ? WHERE id = ?").bind(now, relink.old_device_id).run();
  await env.DB.prepare(
    "UPDATE relink_requests SET status = 'done', new_device_id = ?, same_key = ?, decided_at = ? WHERE id = ?"
  ).bind(newDeviceId, sameKey ? 1 : 0, now, relink.id).run();
  await env.DB.prepare("UPDATE pair_codes SET used_at = ? WHERE code = ?").bind(now, relink.code).run();
  await audit(env, relink.household_id, relink.requested_by, "relink_done", relink.old_device_id, {
    new_device: newDeviceId,
    same_key: !!sameKey
  });
  await householdEvent(env, relink.household_id, newDeviceId, "relink_done", "\u062A\u0645 \u0631\u0628\u0637 \u0627\u0644\u062C\u0647\u0627\u0632 \u0645\u0646 \u062C\u062F\u064A\u062F");
}
__name(finishRelink, "finishRelink");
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
    "SELECT id, code, expires_at FROM relink_requests WHERE household_id = ? AND old_device_id = ? AND status IN ('waiting','claimed') AND expires_at > ?"
  ).bind(device.household_id, targetId, now).first();
  if (open) return json({ error: "already_relinking", id: open.id, code: open.code, expires_at: Number(open.expires_at) }, 409);
  const code = newPairCode();
  const id = newId("relink");
  const expiresAt = now + RELINK_WINDOW_MS;
  await env.DB.batch([
    env.DB.prepare("INSERT INTO pair_codes (code, household_id, created_at, expires_at) VALUES (?, ?, ?, ?)").bind(code, device.household_id, now, expiresAt),
    env.DB.prepare(
      "INSERT INTO relink_requests (id, household_id, old_device_id, requested_by, created_at, expires_at, status, code) VALUES (?, ?, ?, ?, ?, ?, 'waiting', ?)"
    ).bind(id, device.household_id, targetId, device.id, now, expiresAt, code)
  ]);
  await audit(env, device.household_id, device.id, "relink_requested", targetId, { request: id });
  await householdEvent(env, device.household_id, targetId, "relink_requested", "\u0648\u0644\u064A \u0627\u0644\u0623\u0645\u0631 \u0637\u0644\u0628 \u0625\u0639\u0627\u062F\u0629 \u0631\u0628\u0637 \u0627\u0644\u062C\u0647\u0627\u0632");
  return json({ id, code, expires_at: expiresAt }, 201);
}
__name(relinkRequest, "relinkRequest");
async function relinkCancel(request, env, device, bodyBytes) {
  if (request.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  if (!device.household_id) return json({ error: "not_paired" }, 409);
  const body = parseJson(bodyBytes) || {};
  const targetId = String(body.device_id || "");
  if (!targetId) return json({ error: "bad_request" }, 400);
  const now = nowMs();
  const open = await env.DB.prepare(
    "SELECT id, household_id, code, new_device_id FROM relink_requests WHERE household_id = ? AND old_device_id = ? AND status IN ('waiting','claimed')"
  ).bind(device.household_id, targetId).first();
  if (!open) return json({ error: "no_relink" }, 404);
  await cancelRelink(env, open, device.id, now);
  return json({ ok: true }, 200);
}
__name(relinkCancel, "relinkCancel");
async function cancelRelink(env, relink, actorDeviceId, now) {
  await env.DB.prepare("UPDATE relink_requests SET status = 'cancelled', decided_at = ? WHERE id = ?").bind(now, relink.id).run();
  await env.DB.prepare("DELETE FROM pair_codes WHERE code = ? AND used_at IS NULL").bind(relink.code).run();
  await purgePendingDevice(env, relink.household_id, relink.new_device_id);
  await audit(env, relink.household_id, actorDeviceId, "relink_cancelled", relink.id, null);
}
__name(cancelRelink, "cancelRelink");
async function purgePendingDevice(env, householdId, deviceId) {
  if (!deviceId) return;
  await deletePhotoObjects(env, householdId, deviceId);
  await env.DB.batch([
    env.DB.prepare("DELETE FROM device_keys WHERE device_id = ?").bind(deviceId),
    env.DB.prepare("DELETE FROM device_status WHERE device_id = ?").bind(deviceId),
    env.DB.prepare("DELETE FROM locations WHERE device_id = ?").bind(deviceId),
    env.DB.prepare("DELETE FROM safe_zones WHERE device_id = ?").bind(deviceId),
    env.DB.prepare("DELETE FROM commands WHERE device_id = ?").bind(deviceId),
    env.DB.prepare("DELETE FROM photos WHERE device_id = ?").bind(deviceId),
    env.DB.prepare("DELETE FROM avatars WHERE device_id = ?").bind(deviceId),
    env.DB.prepare("DELETE FROM nonces WHERE device_id = ?").bind(deviceId),
    env.DB.prepare("DELETE FROM rate_limits WHERE device_id = ?").bind(deviceId),
    env.DB.prepare("DELETE FROM events WHERE device_id = ?").bind(deviceId),
    env.DB.prepare("DELETE FROM device_bindings WHERE device_id = ?").bind(deviceId),
    env.DB.prepare("DELETE FROM device_apps WHERE device_id = ?").bind(deviceId),
    env.DB.prepare("DELETE FROM command_states WHERE device_id = ?").bind(deviceId),
    env.DB.prepare("DELETE FROM devices WHERE id = ?").bind(deviceId)
  ]);
}
__name(purgePendingDevice, "purgePendingDevice");
async function relinkStatus(request, env, device, url) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  if (!device.household_id) return json({ relinks: [] }, 200);
  const targetId = url.searchParams.get("device_id") || "";
  const rows = await env.DB.prepare(
    "SELECT r.id, r.old_device_id, r.status, r.created_at, r.expires_at, r.claimed_at, r.new_device_id, r.same_key, d.name AS new_name FROM relink_requests r LEFT JOIN devices d ON d.id = r.new_device_id WHERE r.household_id = ? AND r.status IN ('waiting','claimed')" + (targetId ? " AND r.old_device_id = ?" : "")
  ).bind(...targetId ? [device.household_id, targetId] : [device.household_id]).all();
  return json({
    relinks: (rows.results || []).map((r) => ({
      id: r.id,
      device_id: r.old_device_id,
      status: r.status,
      since: Number(r.created_at),
      expires_at: Number(r.expires_at),
      claimed_at: r.claimed_at === null || r.claimed_at === void 0 ? null : Number(r.claimed_at),
      new_device_name: r.new_name || null,
      same_key: r.same_key === null ? null : !!r.same_key
    }))
  }, 200);
}
__name(relinkStatus, "relinkStatus");
async function relinkDecide(request, env, device, bodyBytes, approve) {
  if (request.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  if (!device.household_id) return json({ error: "not_paired" }, 409);
  const body = parseJson(bodyBytes) || {};
  const id = String(body.id || "");
  if (!id) return json({ error: "bad_request" }, 400);
  const relink = await env.DB.prepare(
    "SELECT id, household_id, old_device_id, requested_by, code, status, new_device_id FROM relink_requests WHERE id = ?"
  ).bind(id).first();
  if (!relink) return json({ error: "unknown_relink" }, 404);
  if (relink.household_id !== device.household_id) return json({ error: "not_your_device" }, 403);
  if (relink.status !== "claimed" || !relink.new_device_id) return json({ error: "nothing_to_decide" }, 409);
  const now = nowMs();
  if (approve) {
    await finishRelink(env, relink, relink.new_device_id, false, now);
    return json({ ok: true, status: "done" }, 200);
  }
  await env.DB.prepare("UPDATE relink_requests SET status = 'cancelled', decided_at = ? WHERE id = ?").bind(now, id).run();
  await purgePendingDevice(env, relink.household_id, relink.new_device_id);
  await audit(env, relink.household_id, device.id, "relink_rejected", relink.old_device_id, { request: id });
  return json({ ok: true, status: "cancelled" }, 200);
}
__name(relinkDecide, "relinkDecide");
var MAX_APPS = 500;
async function replaceApps(env, device, bodyBytes) {
  if (device.role !== "child") return json({ error: "child_only" }, 403);
  if (!device.household_id) return json({ error: "not_paired" }, 409);
  const body = parseJson(bodyBytes);
  if (!body || !Array.isArray(body.apps)) return json({ error: "bad_request" }, 400);
  if (body.apps.length > MAX_APPS) return json({ error: "too_many_apps", max: MAX_APPS }, 413);
  const now = nowMs();
  const rows = [];
  const seen = /* @__PURE__ */ new Set();
  for (const raw of body.apps) {
    const pkg = String(raw && raw.package || "").trim().slice(0, 200);
    if (!pkg || seen.has(pkg)) continue;
    const label = String(raw && raw.label || "").trim().slice(0, 120) || pkg;
    seen.add(pkg);
    rows.push({ pkg, label });
  }
  const stmts = [env.DB.prepare("DELETE FROM device_apps WHERE device_id = ?").bind(device.id)];
  for (const r of rows) {
    stmts.push(
      env.DB.prepare(
        "INSERT INTO device_apps (device_id, household_id, package, label, updated_at) VALUES (?, ?, ?, ?, ?)"
      ).bind(device.id, device.household_id, r.pkg, r.label, now)
    );
  }
  await env.DB.batch(stmts);
  return json({ ok: true, count: rows.length }, 200);
}
__name(replaceApps, "replaceApps");
async function listApps(env, device, url) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  if (!device.household_id) return json({ apps: [] }, 200);
  const wanted = url.searchParams.get("device_id") || "";
  if (!wanted) return json({ error: "bad_request" }, 400);
  const target = await deviceRow(env, wanted);
  if (!target || target.household_id !== device.household_id) return json({ error: "not_your_device" }, 403);
  const rows = await env.DB.prepare(
    "SELECT package, label, updated_at FROM device_apps WHERE device_id = ? ORDER BY label COLLATE NOCASE"
  ).bind(target.id).all();
  return json({
    apps: (rows.results || []).map((r) => ({ package: r.package, label: r.label, updated_at: Number(r.updated_at) }))
  }, 200);
}
__name(listApps, "listApps");
var COMMAND_STATES = ["pending", "received", "active", "expired", "cancelled", "failed"];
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
  const args = state === "active" ? [state, reason, now, now, String(body.id), device.id] : [state, reason, now, String(body.id), device.id];
  const sql = "UPDATE command_states SET state = ?, reason = ?, updated_at = ?" + (state === "active" ? ", applied_at = ?" : "") + " WHERE command_id = ? AND device_id = ?";
  const result = await env.DB.prepare(sql).bind(...args).run();
  return json({ ok: true, changed: result.meta ? result.meta.changes : 0 }, 200);
}
__name(reportCommandState, "reportCommandState");
async function listCommands(env, device, url) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  if (!device.household_id) return json({ commands: [] }, 200);
  const wanted = url.searchParams.get("device_id") || "";
  if (!wanted) return json({ error: "bad_request" }, 400);
  const target = await deviceRow(env, wanted);
  if (!target || target.household_id !== device.household_id) return json({ error: "not_your_device" }, 403);
  const wantedState = (url.searchParams.get("state") || "").toLowerCase();
  const rows = wantedState ? await env.DB.prepare(
    "SELECT command_id, type, package, label, until, state, reason, created_at, updated_at, applied_at FROM command_states WHERE device_id = ? AND household_id = ? AND state = ? ORDER BY created_at DESC LIMIT 200"
  ).bind(target.id, device.household_id, wantedState).all() : await env.DB.prepare(
    "SELECT command_id, type, package, label, until, state, reason, created_at, updated_at, applied_at FROM command_states WHERE device_id = ? AND household_id = ? ORDER BY created_at DESC LIMIT 200"
  ).bind(target.id, device.household_id).all();
  const commands = (rows.results || []).map((r) => ({
    id: r.command_id,
    type: r.type,
    package: r.package,
    label: r.label === void 0 ? null : r.label,
    until: r.until === null || r.until === void 0 ? null : Number(r.until),
    state: r.state,
    reason: r.reason === void 0 ? null : r.reason,
    created_at: Number(r.created_at),
    updated_at: Number(r.updated_at),
    applied_at: r.applied_at === null || r.applied_at === void 0 ? null : Number(r.applied_at)
  }));
  return json({ commands }, 200);
}
__name(listCommands, "listCommands");
var PAUSED_AFTER_MS = 90 * 60 * 1e3;
var STOPPED_AFTER_MS = 24 * 60 * 60 * 1e3;
function protectionOf(lastSeen, now) {
  if (!lastSeen) return { state: "stopped", reason: "never_seen" };
  const age = now - Number(lastSeen);
  if (age >= STOPPED_AFTER_MS) return { state: "stopped", reason: "silent_24h" };
  if (age >= PAUSED_AFTER_MS) return { state: "paused", reason: "silent_90m" };
  return { state: "protected", reason: "recent" };
}
__name(protectionOf, "protectionOf");
async function protectionStatus(env, device) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  const now = nowMs();
  if (!device.household_id) return json({ now, children: [], alerts: [] }, 200);
  const rows = await env.DB.prepare(
    "SELECT d.id, d.name, s.ts AS status_ts, (SELECT MAX(ts) FROM events e WHERE e.device_id = d.id) AS last_event_ts, (SELECT lat FROM locations l WHERE l.device_id = d.id ORDER BY ts DESC LIMIT 1) AS lat, (SELECT lon FROM locations l WHERE l.device_id = d.id ORDER BY ts DESC LIMIT 1) AS lon, (SELECT ts FROM locations l WHERE l.device_id = d.id ORDER BY ts DESC LIMIT 1) AS loc_ts FROM devices d LEFT JOIN device_status s ON s.device_id = d.id WHERE d.household_id = ? AND d.role = 'child' AND d.revoked_at IS NULL"
  ).bind(device.household_id).all();
  const openRows = await env.DB.prepare(
    "SELECT r.id, r.old_device_id, r.status, r.created_at, r.expires_at, r.claimed_at, r.new_device_id, r.same_key, d.name AS new_name FROM relink_requests r LEFT JOIN devices d ON d.id = r.new_device_id WHERE r.household_id = ? AND r.status IN ('waiting','claimed')"
  ).bind(device.household_id).all();
  const openRelinks = /* @__PURE__ */ new Map();
  for (const r of openRows.results || []) {
    if (Number(r.expires_at) < now) {
      await env.DB.prepare("UPDATE relink_requests SET status = 'expired', decided_at = ? WHERE id = ?").bind(now, r.id).run();
      if (r.status === "claimed") await purgePendingDevice(env, device.household_id, r.new_device_id);
      continue;
    }
    openRelinks.set(r.old_device_id, r);
  }
  const children = [];
  for (const r of rows.results || []) {
    const lastSeen = Number(r.status_ts || r.last_event_ts || 0) || null;
    const info = protectionOf(lastSeen, now);
    const relink = openRelinks.get(r.id) || null;
    const state = relink ? "relinking" : info.state;
    const reason = relink ? relink.status === "claimed" ? "awaiting_approval" : "relink_requested" : info.reason;
    const last = await env.DB.prepare(
      "SELECT state FROM protection_events WHERE device_id = ? ORDER BY ts DESC LIMIT 1"
    ).bind(r.id).first();
    const prevState = last ? last.state : null;
    if (prevState !== state) {
      await env.DB.prepare(
        "INSERT INTO protection_events (id, household_id, device_id, state, prev_state, ts) VALUES (?, ?, ?, ?, ?, ?)"
      ).bind(newId("prot"), device.household_id, r.id, state, prevState, now).run();
    }
    children.push({
      device_id: r.id,
      name: r.name || "\u062C\u0647\u0627\u0632",
      state,
      reason,
      last_seen: lastSeen,
      last_location: r.lat === null || r.lon === null ? null : { lat: r.lat, lon: r.lon, ts: Number(r.loc_ts) },
      relink: relink ? {
        id: relink.id,
        status: relink.status,
        since: Number(relink.created_at),
        expires_at: Number(relink.expires_at),
        claimed_at: relink.claimed_at === null || relink.claimed_at === void 0 ? null : Number(relink.claimed_at),
        new_device_name: relink.new_name || null,
        same_key: relink.same_key === null ? null : !!relink.same_key
      } : null
    });
  }
  const alertRows = await env.DB.prepare(
    "SELECT id, device_id, state, prev_state, ts FROM protection_events WHERE household_id = ? ORDER BY ts DESC LIMIT 50"
  ).bind(device.household_id).all();
  const alerts = (alertRows.results || []).map((a) => ({
    id: a.id,
    device_id: a.device_id,
    state: a.state,
    from: a.prev_state === void 0 ? null : a.prev_state,
    ts: Number(a.ts)
  }));
  return json({ now, children, alerts }, 200);
}
__name(protectionStatus, "protectionStatus");
function parseJson(bytes) {
  try {
    return JSON.parse(new TextDecoder().decode(bytes));
  } catch (e) {
    return null;
  }
}
__name(parseJson, "parseJson");
async function nextCommand(env, device) {
  if (device.role !== "child") return json({ error: "child_only" }, 403);
  if (!device.household_id) return json({ error: "not_paired" }, 409);
  const row = await env.DB.prepare(
    "SELECT id, type, payload, client_id, exp, aud, sig FROM commands WHERE device_id = ? AND acked_at IS NULL ORDER BY created_at LIMIT 1"
  ).bind(device.id).first();
  if (!row) return new Response(null, { status: 204 });
  await env.DB.prepare("UPDATE commands SET attempts = attempts + 1 WHERE id = ?").bind(row.id).run();
  const command = {
    id: row.id,
    type: row.type,
    client_id: row.client_id,
    exp: row.exp,
    aud: row.aud,
    sig: row.sig
  };
  if (row.payload) command.payload = JSON.parse(row.payload);
  return json({ command }, 200);
}
__name(nextCommand, "nextCommand");
async function ackCommand(env, device, bodyBytes) {
  const body = parseJson(bodyBytes);
  if (!body || !body.id) return json({ error: "bad_request" }, 400);
  const status = body.status === "failed" ? "failed" : "executed";
  const result = await env.DB.prepare(
    "UPDATE commands SET acked_at = ?, status = ? WHERE id = ? AND device_id = ? AND acked_at IS NULL"
  ).bind(nowMs(), status, String(body.id), device.id).run();
  return json({ ok: true, changed: result.meta ? result.meta.changes : 0 }, 200);
}
__name(ackCommand, "ackCommand");
async function audit(env, householdId, actorDeviceId, action, target, meta) {
  await env.DB.prepare(
    "INSERT INTO audit_log (id, household_id, actor_device_id, action, target, meta, ts) VALUES (?, ?, ?, ?, ?, ?, ?)"
  ).bind(newId("aud"), householdId, actorDeviceId, action, target, meta ? JSON.stringify(meta) : null, nowMs()).run();
}
__name(audit, "audit");
async function householdEvent(env, householdId, deviceId, type, message) {
  await env.DB.prepare(
    "INSERT INTO events (id, household_id, device_id, type, kind, message, payload, ts) VALUES (?, ?, ?, ?, ?, ?, ?, ?)"
  ).bind(newId("ev"), householdId, deviceId, type, type, message || type, null, nowMs()).run();
}
__name(householdEvent, "householdEvent");
async function unbindDevice(env, householdId, device, actorId) {
  const now = nowMs();
  await env.DB.batch([
    env.DB.prepare("UPDATE devices SET revoked_at = ? WHERE id = ? AND revoked_at IS NULL").bind(now, device.id),
    env.DB.prepare("UPDATE device_bindings SET revoked_at = ? WHERE device_id = ? AND household_id = ? AND revoked_at IS NULL").bind(now, device.id, householdId)
  ]);
  await audit(env, householdId, actorId, "device_revoked", device.id, null);
  await householdEvent(env, householdId, device.id, "device_revoked", "\u062A\u0645 \u0625\u0644\u063A\u0627\u0621 \u0631\u0628\u0637 \u0627\u0644\u062C\u0647\u0627\u0632");
}
__name(unbindDevice, "unbindDevice");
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
__name(revokeDevice, "revokeDevice");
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
  await deletePhotoObjects(env, target.household_id, target.id);
  const stmts = [
    env.DB.prepare("DELETE FROM device_keys WHERE device_id = ?").bind(target.id),
    env.DB.prepare("DELETE FROM device_status WHERE device_id = ?").bind(target.id),
    env.DB.prepare("DELETE FROM locations WHERE device_id = ?").bind(target.id),
    env.DB.prepare("DELETE FROM safe_zones WHERE device_id = ?").bind(target.id),
    env.DB.prepare("DELETE FROM commands WHERE device_id = ?").bind(target.id),
    env.DB.prepare("DELETE FROM photos WHERE device_id = ?").bind(target.id),
    env.DB.prepare("DELETE FROM avatars WHERE device_id = ?").bind(target.id),
    env.DB.prepare("DELETE FROM nonces WHERE device_id = ?").bind(target.id),
    env.DB.prepare("DELETE FROM rate_limits WHERE device_id = ?").bind(target.id),
    env.DB.prepare("DELETE FROM events WHERE device_id = ?").bind(target.id),
    env.DB.prepare("DELETE FROM device_bindings WHERE device_id = ?").bind(target.id),
    env.DB.prepare("DELETE FROM devices WHERE id = ?").bind(target.id)
  ];
  await env.DB.batch(stmts);
  await audit(env, device.household_id, device.id, "device_deleted", target.id, null);
  return json({ deleted: true, device_id: target.id }, 200);
}
__name(deleteDevice, "deleteDevice");
async function deletePhotoObjects(env, householdId, deviceId) {
  if (deviceId) {
    await env.DB.prepare("DELETE FROM photos WHERE household_id = ? AND device_id = ?").bind(householdId, deviceId).run();
  } else {
    await env.DB.prepare("DELETE FROM photos WHERE household_id = ?").bind(householdId).run();
  }
}
__name(deletePhotoObjects, "deletePhotoObjects");
async function queueCommand(env, device, bodyBytes, request) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  const body = parseJson(bodyBytes);
  if (!body || !body.device_id || !body.type) return json({ error: "bad_request" }, 400);
  const target = await env.DB.prepare("SELECT id, household_id, role FROM devices WHERE id = ?").bind(String(body.device_id)).first();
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
    "SELECT id FROM commands WHERE household_id = ? AND client_id = ?"
  ).bind(device.household_id, clientId).first();
  if (seen) return json({ error: "duplicate_command", id: seen.id }, 409);
  const id = newId("cmd");
  const type = String(body.type).slice(0, 40);
  const payload = body.payload && typeof body.payload === "object" ? body.payload : null;
  if (type === "block" && payload && payload.package) {
    const listed = await env.DB.prepare("SELECT COUNT(*) AS n FROM device_apps WHERE device_id = ?").bind(target.id).first();
    if (listed && Number(listed.n) > 0) {
      const hit = await env.DB.prepare("SELECT package FROM device_apps WHERE device_id = ? AND package = ?").bind(target.id, String(payload.package)).first();
      if (!hit) return json({ error: "unknown_package" }, 409);
    }
  }
  await env.DB.prepare(
    "INSERT INTO commands (id, household_id, device_id, type, payload, client_id, exp, aud, sig, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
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
    now
  ).run();
  if ((type === "block" || type === "unblock") && payload && payload.package) {
    await env.DB.prepare(
      "INSERT INTO command_states (command_id, household_id, device_id, issued_by, type, package, label, until, state, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'pending', ?, ?)"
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
      now
    ).run();
  }
  return json({ id }, 201);
}
__name(queueCommand, "queueCommand");
async function recordEvent(env, device, bodyBytes) {
  if (device.role !== "child") return json({ error: "child_only" }, 403);
  const body = parseJson(bodyBytes);
  if (!body || !body.type) return json({ error: "bad_request" }, 400);
  if (!device.household_id) return json({ error: "not_paired" }, 409);
  const now = nowMs();
  const MAX_AGE_MS = 7 * 24 * 60 * 60 * 1e3;
  const MAX_FUTURE_MS = 5 * 60 * 1e3;
  let ts = Number(body.ts);
  if (!Number.isFinite(ts)) ts = now;
  if (ts > now + MAX_FUTURE_MS) ts = now + MAX_FUTURE_MS;
  if (ts < now - MAX_AGE_MS) ts = now - MAX_AGE_MS;
  const type = String(body.type).slice(0, 30);
  await env.DB.prepare(
    "INSERT INTO events (id, household_id, device_id, type, kind, message, payload, ts) VALUES (?, ?, ?, ?, ?, ?, ?, ?)"
  ).bind(
    newId("ev"),
    device.household_id,
    device.id,
    type,
    body.kind ? String(body.kind).slice(0, 40) : null,
    body.message ? String(body.message).slice(0, 200) : null,
    JSON.stringify(body),
    ts
  ).run();
  if (type === "status") {
    await env.DB.prepare(
      "INSERT INTO device_status (device_id, household_id, battery, locked, ts) VALUES (?, ?, ?, ?, ?) ON CONFLICT(device_id) DO UPDATE SET battery = excluded.battery, locked = excluded.locked, ts = excluded.ts"
    ).bind(device.id, device.household_id, body.battery ?? null, body.locked ? 1 : 0, ts).run();
  }
  if (type === "location" && typeof body.lat === "number" && typeof body.lon === "number") {
    await env.DB.prepare(
      "INSERT INTO locations (id, device_id, household_id, lat, lon, accuracy, ts) VALUES (?, ?, ?, ?, ?, ?, ?)"
    ).bind(newId("loc"), device.id, device.household_id, body.lat, body.lon, body.accuracy ?? null, ts).run();
  }
  return json({ ok: true }, 201);
}
__name(recordEvent, "recordEvent");
async function storePhoto(env, device, bodyBytes, request) {
  if (!device.household_id) return json({ error: "not_paired" }, 409);
  if (!bodyBytes || bodyBytes.length === 0) return json({ error: "empty_photo" }, 400);
  if (bodyBytes.length > MAX_PHOTO_BYTES) return json({ error: "photo_too_large", max: MAX_PHOTO_BYTES }, 413);
  const kind = (request.headers.get("x-amaan-kind") || "back").toLowerCase().replace(/[^a-z0-9_-]/g, "").slice(0, 20) || "back";
  const id = newId("ph");
  const now = nowMs();
  const inserted = await env.DB.prepare(
    "INSERT INTO photos (id, household_id, device_id, kind, bytes_b64, size, created_at) SELECT ?, ?, ?, ?, ?, ?, ? WHERE (SELECT COUNT(*) FROM photos WHERE household_id = ?) < ? AND (SELECT COALESCE(SUM(size), 0) FROM photos WHERE household_id = ?) + ? <= ?"
  ).bind(
    id,
    device.household_id,
    device.id,
    kind,
    bytesToB64(bodyBytes),
    bodyBytes.length,
    now,
    device.household_id,
    MAX_PHOTOS_PER_HOUSEHOLD,
    device.household_id,
    bodyBytes.length,
    MAX_PHOTO_BYTES_PER_HOUSEHOLD
  ).run();
  if (!inserted.meta || inserted.meta.changes !== 1) {
    const used2 = await env.DB.prepare(
      "SELECT COUNT(*) AS photos, COALESCE(SUM(size), 0) AS bytes FROM photos WHERE household_id = ?"
    ).bind(device.household_id).first();
    const count = used2 ? used2.photos : 0;
    const bytes = used2 ? used2.bytes : 0;
    const reason = count >= MAX_PHOTOS_PER_HOUSEHOLD ? "count" : "bytes";
    return json({
      error: "photo_quota_exceeded",
      reason,
      limit: reason === "count" ? MAX_PHOTOS_PER_HOUSEHOLD : MAX_PHOTO_BYTES_PER_HOUSEHOLD,
      used: reason === "count" ? count : bytes
    }, 413);
  }
  const used = await env.DB.prepare(
    "SELECT COUNT(*) AS photos, COALESCE(SUM(size), 0) AS bytes FROM photos WHERE household_id = ?"
  ).bind(device.household_id).first();
  return json({
    ok: true,
    id,
    quota: {
      photos_left: MAX_PHOTOS_PER_HOUSEHOLD - (used ? used.photos : 0),
      bytes_left: MAX_PHOTO_BYTES_PER_HOUSEHOLD - (used ? used.bytes : 0)
    }
  }, 201);
}
__name(storePhoto, "storePhoto");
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
    headers: { "content-type": "image/jpeg", "x-amaan-kind": row.kind || "back", "x-amaan-ts": String(row.created_at) }
  });
}
__name(sendPhoto, "sendPhoto");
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
__name(avatarTarget, "avatarTarget");
async function storeAvatar(env, device, bodyBytes, request) {
  if (!device.household_id) return json({ error: "not_paired" }, 409);
  const wanted = request.headers.get("x-amaan-target") || "";
  const found = await avatarTarget(env, device, wanted);
  if (found.error) return json({ error: found.error }, found.status);
  if (!bodyBytes || bodyBytes.length === 0) return json({ error: "empty_avatar" }, 400);
  if (bodyBytes.length > MAX_AVATAR_BYTES) {
    return json({ error: "avatar_too_large", max: MAX_AVATAR_BYTES }, 413);
  }
  if (bodyBytes[0] !== 255 || bodyBytes[1] !== 216) return json({ error: "bad_image" }, 400);
  const hash = (await sha256Hex(bodyBytes)).slice(0, 32);
  const now = nowMs();
  await env.DB.prepare(
    "INSERT INTO avatars (device_id, household_id, bytes_b64, size, hash, updated_at) VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT(device_id) DO UPDATE SET bytes_b64 = excluded.bytes_b64, size = excluded.size, hash = excluded.hash, updated_at = excluded.updated_at"
  ).bind(found.target.id, device.household_id, bytesToB64(bodyBytes), bodyBytes.length, hash, now).run();
  return json({ ok: true, device_id: found.target.id, hash, size: bodyBytes.length, updated_at: now }, 200);
}
__name(storeAvatar, "storeAvatar");
async function sendAvatar(env, device, url) {
  if (!device.household_id) return json({ error: "not_paired" }, 409);
  const wanted = url.searchParams.get("device") || "";
  const found = await avatarTarget(env, device, wanted);
  if (found.error) return json({ error: found.error }, found.status);
  const row = await env.DB.prepare("SELECT bytes_b64, hash, updated_at FROM avatars WHERE device_id = ?").bind(found.target.id).first();
  if (!row) return json({ error: "no_avatar" }, 404);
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
      "x-amaan-updated-at": String(row.updated_at)
    }
  });
}
__name(sendAvatar, "sendAvatar");
async function listChildren(env, device) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  if (!device.household_id) return json({ children: [] }, 200);
  const rows = await env.DB.prepare(
    "SELECT d.id, d.name, d.created_at, s.battery, s.locked, s.ts AS status_ts, (SELECT MAX(ts) FROM events e WHERE e.device_id = d.id) AS last_event_ts, (SELECT hash FROM avatars a WHERE a.device_id = d.id) AS avatar_hash, (SELECT updated_at FROM avatars a WHERE a.device_id = d.id) AS avatar_updated_at FROM devices d LEFT JOIN device_status s ON s.device_id = d.id WHERE d.household_id = ? AND d.role = 'child' AND d.revoked_at IS NULL"
  ).bind(device.household_id).all();
  const children = (rows.results || []).map((r) => ({
    id: r.id,
    name: r.name || "\u062C\u0647\u0627\u0632",
    battery: r.battery === null ? null : r.battery,
    locked: r.locked === null ? null : !!r.locked,
    last_seen: r.status_ts || r.last_event_ts || null,
    online: false,
    avatar_hash: r.avatar_hash || null,
    avatar_updated_at: r.avatar_updated_at || null
  }));
  return json({ children }, 200);
}
__name(listChildren, "listChildren");
var EVENT_PAYLOAD_KEYS = [
  "battery",
  "locked",
  "lat",
  "lon",
  "accuracy",
  "kind",
  "message",
  "ts",
  "bytes",
  "sha256",
  "live",
  "online"
];
async function listEvents(env, device, url) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  const since = Number(url.searchParams.get("since") || "0") || 0;
  const rows = await env.DB.prepare(
    "SELECT id, device_id, type, kind, message, payload, ts FROM events WHERE household_id = ? AND ts >= ? ORDER BY ts DESC LIMIT 200"
  ).bind(device.household_id, since).all();
  const events = (rows.results || []).map((r) => {
    const out = {
      id: r.id,
      device_id: r.device_id,
      type: r.type,
      kind: r.kind || r.type,
      message: r.message || r.kind || r.type,
      ts: r.ts
    };
    let payload = null;
    try {
      payload = r.payload ? JSON.parse(r.payload) : null;
    } catch (e) {
      payload = null;
    }
    if (payload && typeof payload === "object" && !Array.isArray(payload)) {
      for (const key of EVENT_PAYLOAD_KEYS) {
        if (key in payload && payload[key] !== void 0 && payload[key] !== null && !(key in out)) {
          out[key] = payload[key];
        }
      }
      out.payload = payload;
    }
    return out;
  });
  return json({ events }, 200);
}
__name(listEvents, "listEvents");
async function storageStats(env, device) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  if (!device.household_id) return json({ error: "no_household" }, 409);
  const hh = device.household_id;
  const perDevice = ["device_status", "safe_zones", "device_keys", "nonces", "rate_limits"];
  const perHousehold = ["locations", "events", "commands", "photos", "pair_codes", "device_bindings", "audit_log"];
  const counts = {};
  for (const table of perHousehold) {
    const row = await env.DB.prepare(`SELECT COUNT(*) AS n FROM ${table} WHERE household_id = ?`).bind(hh).first();
    counts[table] = row ? row.n : 0;
  }
  for (const table of perDevice) {
    const row = await env.DB.prepare(
      `SELECT COUNT(*) AS n FROM ${table} WHERE device_id IN (SELECT id FROM devices WHERE household_id = ?)`
    ).bind(hh).first();
    counts[table] = row ? row.n : 0;
  }
  const devices = await env.DB.prepare("SELECT COUNT(*) AS n FROM devices WHERE household_id = ?").bind(hh).first();
  counts.devices = devices ? devices.n : 0;
  const mine = await env.DB.prepare(
    "SELECT COUNT(*) AS photos, COALESCE(SUM(size), 0) AS bytes, COALESCE(SUM(LENGTH(bytes_b64)), 0) AS stored FROM photos WHERE household_id = ?"
  ).bind(hh).first();
  return json({
    household_id: hh,
    tables: counts,
    photos: {
      count: mine ? mine.photos : 0,
      bytes: mine ? mine.bytes : 0,
      stored_bytes: mine ? mine.stored : 0,
      max_count: MAX_PHOTOS_PER_HOUSEHOLD,
      max_bytes: MAX_PHOTO_BYTES_PER_HOUSEHOLD
    },
    note: "row counts for your household only; D1 does not expose a page-level size from a Worker"
  }, 200);
}
__name(storageStats, "storageStats");
async function deleteAccount(env, device) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  const householdId = device.household_id;
  if (!householdId) return json({ error: "no_household" }, 409);
  const devices = await env.DB.prepare("SELECT id FROM devices WHERE household_id = ?").bind(householdId).all();
  const ids = (devices.results || []).map((d) => d.id);
  const stmts = [];
  stmts.push(env.DB.prepare("UPDATE devices SET revoked_at = ? WHERE household_id = ? AND revoked_at IS NULL").bind(nowMs(), householdId));
  const perDevice = [
    "DELETE FROM device_keys WHERE device_id = ?",
    "DELETE FROM device_status WHERE device_id = ?",
    "DELETE FROM locations WHERE device_id = ?",
    "DELETE FROM safe_zones WHERE device_id = ?",
    "DELETE FROM commands WHERE device_id = ?",
    "DELETE FROM photos WHERE device_id = ?",
    "DELETE FROM nonces WHERE device_id = ?",
    "DELETE FROM rate_limits WHERE device_id = ?"
  ];
  for (const id of ids) {
    for (const sql of perDevice) stmts.push(env.DB.prepare(sql).bind(id));
  }
  stmts.push(env.DB.prepare("DELETE FROM avatars WHERE household_id = ?").bind(householdId));
  stmts.push(env.DB.prepare("DELETE FROM events WHERE household_id = ?").bind(householdId));
  stmts.push(env.DB.prepare("DELETE FROM pair_codes WHERE household_id = ?").bind(householdId));
  stmts.push(env.DB.prepare("DELETE FROM device_bindings WHERE household_id = ?").bind(householdId));
  stmts.push(env.DB.prepare("DELETE FROM devices WHERE household_id = ?").bind(householdId));
  stmts.push(env.DB.prepare("DELETE FROM audit_log WHERE household_id = ?").bind(householdId));
  stmts.push(env.DB.prepare("DELETE FROM households WHERE id = ?").bind(householdId));
  await deletePhotoObjects(env, householdId);
  await env.DB.batch(stmts);
  return json({ deleted: true, devices: ids.length }, 200);
}
__name(deleteAccount, "deleteAccount");
async function childSocket(request, env) {
  const upgrade = request.headers.get("Upgrade") || "";
  if (upgrade.toLowerCase() !== "websocket") return json({ error: "expected_websocket" }, 426);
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
    const still = await env.DB.prepare("SELECT revoked_at FROM devices WHERE id = ?").bind(device.id).first();
    if (!still || still.revoked_at) {
      try {
        server.send(JSON.stringify({ type: "revoked" }));
      } catch (e) {
      }
      try {
        server.close(1008, "revoked");
      } catch (e) {
      }
      return;
    }
    if (type === "ping") server.send(JSON.stringify({ type: "pong", ts: nowMs() }));
  });
  return new Response(null, { status: 101, webSocket: client });
}
__name(childSocket, "childSocket");
var DAY_MS = 24 * 60 * 60 * 1e3;
var RETENTION_DAYS = {
  locations: 30,
  events: 90,
  photos: 7,
  commands: 30
};
async function purge(env, table, keyColumn, column, cutoff, extra = "", limit = 500) {
  let total = 0;
  for (let round = 0; round < 5; round++) {
    const res = await env.DB.prepare(
      `DELETE FROM ${table} WHERE ${keyColumn} IN (SELECT ${keyColumn} FROM ${table} WHERE ${column} < ? ${extra} LIMIT ${limit})`
    ).bind(cutoff).run();
    const n = res.meta ? res.meta.changes : 0;
    total += n;
    if (n < limit) break;
  }
  return total;
}
__name(purge, "purge");
async function purgePhotos(env, cutoff) {
  let total = 0;
  for (let round = 0; round < 5; round++) {
    const res = await env.DB.prepare(
      "DELETE FROM photos WHERE id IN (SELECT id FROM photos WHERE fetched_at IS NOT NULL OR created_at < ? LIMIT 500)"
    ).bind(cutoff).run();
    const n = res.meta ? res.meta.changes : 0;
    total += n;
    if (n < 500) break;
  }
  return total;
}
__name(purgePhotos, "purgePhotos");
async function runRetention(env) {
  const now = nowMs();
  const results = [];
  results.push(["locations", await purge(env, "locations", "id", "ts", now - RETENTION_DAYS.locations * DAY_MS)]);
  results.push(["events", await purge(env, "events", "id", "ts", now - RETENTION_DAYS.events * DAY_MS)]);
  results.push([
    "commands",
    await purge(env, "commands", "id", "acked_at", now - RETENTION_DAYS.commands * DAY_MS, "AND acked_at IS NOT NULL")
  ]);
  results.push(["pair_codes", await purge(env, "pair_codes", "code", "expires_at", now)]);
  results.push(["photos", await purgePhotos(env, now - RETENTION_DAYS.photos * DAY_MS)]);
  for (const [table, deleted] of results) {
    await env.DB.prepare("INSERT INTO retention_runs (id, table_name, deleted, ran_at, note) VALUES (?, ?, ?, ?, ?)").bind(newId("run"), table, deleted, now, null).run();
  }
  return results;
}
__name(runRetention, "runRetention");
var RETENTION_INTERVAL_MS = DAY_MS;
var SWEEP_MARKER = "__sweep__";
async function maybeRunRetention(env) {
  try {
    const row = await env.DB.prepare(
      "SELECT MAX(ran_at) AS last FROM retention_runs WHERE table_name <> ?"
    ).bind(SWEEP_MARKER).first();
    const last = row && row.last != null ? Number(row.last) : 0;
    const now = nowMs();
    if (last && now - last < RETENTION_INTERVAL_MS) return null;
    const slot = "sweep:" + Math.floor(now / RETENTION_INTERVAL_MS);
    try {
      await env.DB.prepare(
        "INSERT INTO retention_runs (id, table_name, deleted, ran_at, note) VALUES (?, ?, 0, ?, ?)"
      ).bind(slot, SWEEP_MARKER, now, "lazy claim").run();
    } catch (e) {
      return null;
    }
    return await runRetention(env);
  } catch (e) {
    return null;
  }
}
__name(maybeRunRetention, "maybeRunRetention");
function oldError(status, error, message) {
  const body = { error };
  if (message) body.message = message;
  return json(body, status);
}
__name(oldError, "oldError");
function toSeconds(ms) {
  return Math.floor(ms / 1e3);
}
__name(toSeconds, "toSeconds");
var OLD_COMMAND_TYPES = [
  "status",
  "location",
  "photo_front",
  "photo_back",
  "set_zone",
  "clear_zone",
  "help",
  "stop_guard",
  "unpair_rejected",
  "protection_off_rejected"
];
async function pairStartCompat(env, device) {
  if (device.role !== "parent") return oldError(403, "not_parent", "only a parent device can start pairing");
  if (!device.household_id) return oldError(409, "not_paired", "register the parent first");
  const now = nowMs();
  const code = newPairCode();
  const expiresAt = now + CODE_TTL_MS;
  await env.DB.prepare("INSERT INTO pair_codes (code, household_id, created_at, expires_at) VALUES (?, ?, ?, ?)").bind(code, device.household_id, now, expiresAt).run();
  await audit(env, device.household_id, device.id, "pair.code_created", null, null);
  return json({ code, expires_at: toSeconds(expiresAt), ttl_seconds: Math.round(CODE_TTL_MS / 1e3) }, 201);
}
__name(pairStartCompat, "pairStartCompat");
async function revokeCompat(env, device, bodyBytes) {
  const body = parseJson(bodyBytes);
  if (!body) return oldError(400, "bad_json");
  const targetId = String(body.device_id || device.id);
  const target = await env.DB.prepare("SELECT id, household_id, role, revoked_at FROM devices WHERE id = ?").bind(targetId).first();
  if (!target) return oldError(404, "unknown_device");
  if (target.id !== device.id) {
    if (device.role !== "parent") return oldError(403, "parent_only");
    if (!device.household_id || target.household_id !== device.household_id) {
      return oldError(403, "not_same_household");
    }
    if (target.role !== "child") return oldError(400, "not_a_child_device");
  }
  const now = nowMs();
  await env.DB.batch([
    env.DB.prepare("UPDATE devices SET revoked_at = ? WHERE id = ? AND revoked_at IS NULL").bind(now, targetId),
    // The old relay marked queued commands cancelled so the child stopped seeing them.
    env.DB.prepare("UPDATE commands SET acked_at = ?, status = 'cancelled' WHERE device_id = ? AND acked_at IS NULL").bind(now, targetId),
    env.DB.prepare("DELETE FROM nonces WHERE device_id = ?").bind(targetId)
  ]);
  await audit(env, device.household_id || target.household_id, device.id, "device_revoked", targetId, null);
  return json({ revoked: targetId }, 200);
}
__name(revokeCompat, "revokeCompat");
async function commandCompat(env, device, body) {
  if (device.role !== "parent") return oldError(403, "not_parent");
  if (!device.household_id) return oldError(409, "not_paired", "start a pairing code first");
  if (!body.type) return oldError(400, "bad_type", OLD_COMMAND_TYPES.join(", "));
  if (!OLD_COMMAND_TYPES.includes(body.type)) return oldError(400, "bad_type", OLD_COMMAND_TYPES.join(", "));
  const child = await env.DB.prepare(
    "SELECT id FROM devices WHERE household_id = ? AND role = 'child' AND revoked_at IS NULL ORDER BY created_at LIMIT 1"
  ).bind(device.household_id).first();
  if (!child) return oldError(409, "no_child", "no paired child device");
  const payload = body.payload && typeof body.payload === "object" ? body.payload : {};
  const now = nowMs();
  const id = newId("cmd");
  await env.DB.prepare(
    "INSERT INTO commands (id, household_id, device_id, type, payload, created_at) VALUES (?, ?, ?, ?, ?, ?)"
  ).bind(id, device.household_id, child.id, String(body.type).slice(0, 40), JSON.stringify(payload), now).run();
  await audit(env, device.household_id, device.id, "command.queued", body.type, null);
  return json({ id, status: "queued", type: body.type, payload, expires_at: toSeconds(now + 60 * 1e3), pushed: false }, 201);
}
__name(commandCompat, "commandCompat");
async function householdBoth(env, device) {
  if (device.role !== "parent") return json({ error: "parent_only" }, 403);
  if (!device.household_id) return json({ household_id: null, children: [], devices: [] }, 200);
  const rows = await env.DB.prepare(
    "SELECT d.id, d.role, d.name, d.created_at, d.revoked_at, s.ts AS status_ts FROM devices d LEFT JOIN device_status s ON s.device_id = d.id WHERE d.household_id = ? ORDER BY d.created_at"
  ).bind(device.household_id).all();
  const all = rows.results || [];
  const children = all.filter((d) => d.role === "child" && !d.revoked_at).map((d) => ({ id: d.id, name: d.name || "\u062C\u0647\u0627\u0632" }));
  const devices = all.map((d) => ({
    id: d.id,
    role: d.role,
    name: d.name || "",
    last_seen: d.status_ts ? Number(d.status_ts) : null,
    paired_at: Number(d.created_at) || null,
    revoked: Boolean(d.revoked_at)
  }));
  return json({ household_id: device.household_id, children, devices }, 200);
}
__name(householdBoth, "householdBoth");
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
  const send = /* @__PURE__ */ __name((obj) => {
    if (closed) return;
    try {
      server.send(JSON.stringify(obj));
    } catch (e) {
      closed = true;
    }
  }, "send");
  const flush = /* @__PURE__ */ __name(async () => {
    if (closed || !householdId) return;
    const events = await env.DB.prepare(
      "SELECT id, device_id, type, kind, message, payload, ts FROM events WHERE household_id = ? AND ts > ? ORDER BY ts ASC LIMIT 50"
    ).bind(householdId, eventCursor).all();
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
          ...extra
        }
      });
      if (Number(r.ts) > eventCursor) eventCursor = Number(r.ts);
    }
    const photos = await env.DB.prepare(
      "SELECT id, kind, bytes_b64, size, created_at FROM photos WHERE household_id = ? AND created_at > ? AND fetched_at IS NULL ORDER BY created_at ASC LIMIT 10"
    ).bind(householdId, photoCursor).all();
    for (const p of photos.results || []) {
      const bytes = b64ToBytes(p.bytes_b64);
      send({
        type: "photo",
        id: p.id,
        kind: p.kind || "back",
        bytes: Number(p.size),
        sha256: await sha256Hex(bytes),
        created_at: toSeconds(Number(p.created_at))
      });
      try {
        server.send(bytes.buffer);
      } catch (e) {
        closed = true;
      }
      await env.DB.prepare("UPDATE photos SET fetched_at = ? WHERE id = ?").bind(nowMs(), p.id).run();
      if (Number(p.created_at) > photoCursor) photoCursor = Number(p.created_at);
    }
  }, "flush");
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
    }
  });
  try {
    await flush();
  } catch (e) {
  }
  return new Response(null, { status: 101, webSocket: client });
}
__name(parentSocket, "parentSocket");
export {
  worker_default as default
};
//# sourceMappingURL=worker.js.map
