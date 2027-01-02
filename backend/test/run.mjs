// Local test harness: a D1 shim over node:sqlite, real EC P-256 signatures, real HTTP requests.
import { DatabaseSync } from "node:sqlite";
import { readFileSync } from "node:fs";
import worker from "../worker.js";

const db = new DatabaseSync(":memory:");
db.exec(readFileSync(new URL("../schema.sql", import.meta.url), "utf8"));

class Stmt {
  constructor(sql) { this.sql = sql; this.args = []; }
  bind(...args) { this.args = args; return this; }
  // A plain read of a pair code is answered from a snapshot taken now but delivered a moment later.
  // That is how two real requests in two D1 isolates behave: both read used_at = NULL, then both
  // write. Without it a single-threaded test can never reach the race the fix is about.
  first() {
    const row = db.prepare(this.sql).get(...this.args) ?? null;
    if (/^\s*SELECT/i.test(this.sql) && /pair_codes/i.test(this.sql)) {
      return new Promise((resolve) => setTimeout(() => resolve(row), 20));
    }
    // Same idea for the photo usage read: two phones uploading together both see the old usage.
    if (/^\s*SELECT/i.test(this.sql) && /FROM photos WHERE household_id/i.test(this.sql) && /COUNT\(\*\)/.test(this.sql)) {
      return new Promise((resolve) => setTimeout(() => resolve(row), 20));
    }
    return row;
  }
  all() { return { results: db.prepare(this.sql).all(...this.args) }; }
  run() { const r = db.prepare(this.sql).run(...this.args); return { meta: { changes: r.changes } }; }
}
// D1 runs a batch inside one transaction; so does the shim, so a failed statement rolls the rest back.
const env = {
  DB: {
    prepare: (sql) => new Stmt(sql),
    batch(stmts) {
      db.exec("BEGIN");
      try {
        const out = stmts.map((s) => s.run());
        db.exec("COMMIT");
        return out;
      } catch (e) {
        db.exec("ROLLBACK");
        throw e;
      }
    },
  },
};

const enc = new TextEncoder();
const b64u = (bytes) => Buffer.from(bytes).toString("base64").replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
async function sha256Hex(bytes) {
  const d = await crypto.subtle.digest("SHA-256", bytes);
  return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, "0")).join("");
}
async function device() {
  const kp = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const jwk = await crypto.subtle.exportKey("jwk", kp.publicKey);
  const id = crypto.randomUUID();
  return { id, kp, pubkey: { kty: "EC", crv: "P-256", x: jwk.x, y: jwk.y } };
}
async function call(dev, method, path, body, opts = {}) {
  const bytes = body === undefined ? new Uint8Array(0) : enc.encode(JSON.stringify(body));
  const ts = opts.ts ?? Math.floor(Date.now() / 1000);
  const nonce = opts.nonce ?? b64u(crypto.getRandomValues(new Uint8Array(12)));
  const message = `${method}\n${path}\n${await sha256Hex(bytes)}\n${ts}\n${nonce}`;
  const sig = b64u(await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, dev.kp.privateKey, enc.encode(message)));
  const headers = {
    "x-amaan-device": dev.id,
    "x-amaan-ts": String(ts),
    "x-amaan-nonce": nonce,
    "x-amaan-sig": sig,
  };
  if (body !== undefined) headers["content-type"] = "application/json";
  if (opts.extra) Object.assign(headers, opts.extra);
  const res = await worker.fetch(new Request("https://relay.test" + path, { method, headers, body: body === undefined ? undefined : bytes }), env, opts.ctx || {});
  let parsed = null;
  const text = await res.text();
  try { parsed = text ? JSON.parse(text) : null; } catch (e) { parsed = text; }
  return { status: res.status, body: parsed };
}

/** A command exactly as the parent's phone sends it: signed, fresh client id, short expiry. */
async function sendCommand(dev, body) {
  const signed = Object.assign({}, body, {
    client_id: crypto.randomUUID(),
    exp: Date.now() + 5 * 60 * 1000,
    aud: "relay.test",
    sig: b64u(crypto.getRandomValues(new Uint8Array(64))),
  });
  return call(dev, "POST", "/v1/command", signed);
}

let pass = 0, fail = 0;
function check(name, cond, extra = "") {
  if (cond) { pass++; console.log("  ok  ", name); }
  else { fail++; console.log("  FAIL", name, extra); }
}

const parent = await device();
const child = await device();

// 1. registration
let r = await call(parent, "POST", "/v1/register", { role: "parent", name: "الأب", pubkey: parent.pubkey });
check("parent registers", r.status === 201, JSON.stringify(r.body));
const parentHousehold = r.body?.household_id;
r = await call(parent, "POST", "/v1/register", { role: "parent", name: "الأب", pubkey: parent.pubkey });
check("parent re-register is 409", r.status === 409, String(r.status));
r = await call(child, "POST", "/v1/register", { role: "child", name: "البنت", pubkey: child.pubkey });
check("child registers", r.status === 201, JSON.stringify(r.body));

// 2. signature, timestamp, replay
r = await call(child, "POST", "/v1/register", { role: "child", name: "x", pubkey: child.pubkey });
check("replay of a used nonce is refused", r.status === 409 || r.status === 403, String(r.status));
const fixedNonce = b64u(crypto.getRandomValues(new Uint8Array(12)));
r = await call(child, "POST", "/v1/pair/claim", { code: "AAAAAAAA" }, { nonce: fixedNonce });
check("unknown code is bad_code", r.status === 404 && r.body.error === "bad_code", JSON.stringify(r.body));
r = await call(child, "POST", "/v1/pair/claim", { code: "AAAAAAAA" }, { nonce: fixedNonce });
check("replayed nonce refused on claim", r.status === 409 && r.body.error === "replayed_nonce", JSON.stringify(r.body));
r = await call(child, "POST", "/v1/pair/claim", { code: "AAAAAAAA" }, { ts: Math.floor(Date.now() / 1000) - 600 });
check("stale timestamp refused", r.status === 401 && r.body.error === "stale_timestamp", JSON.stringify(r.body));

// 3. pairing
r = await call(parent, "POST", "/v1/pair/code", { role: "parent" });
check("parent gets a pairing code", r.status === 200 && /^[A-Z0-9]{8}$/.test(r.body.code), JSON.stringify(r.body));
const code = r.body.code;
r = await call(child, "POST", "/v1/pair/claim", { code });
check("child claims the code", r.status === 200 && r.body.household_id === parentHousehold, JSON.stringify(r.body));
r = await call(child, "POST", "/v1/pair/claim", { code });
check("code cannot be used twice", r.status === 409 && r.body.error === "code_used", JSON.stringify(r.body));

// 4. commands
r = await sendCommand(parent, { device_id: child.id, type: "photo_back" });
check("parent queues a command", r.status === 201, JSON.stringify(r.body));
const cmdId = r.body.id;
r = await call(child, "GET", "/v1/command/next");
check("child gets the command", r.status === 200 && r.body.command.id === cmdId && r.body.command.type === "photo_back", JSON.stringify(r.body));
r = await call(child, "POST", "/v1/command/ack", { id: cmdId, status: "executed" });
check("child acks it", r.status === 200, JSON.stringify(r.body));
r = await call(child, "GET", "/v1/command/next");
check("queue is empty after the ack", r.status === 204, String(r.status));

// 5. events
r = await call(child, "POST", "/v1/event", { type: "status", battery: 77, locked: true, ts: Date.now() });
check("status event is 201", r.status === 201, String(r.status));
r = await call(child, "POST", "/v1/event", { type: "location", lat: 30.04, lon: 31.23, accuracy: 8, ts: Date.now() });
check("location event is 201", r.status === 201, String(r.status));
r = await call(parent, "GET", "/v1/children");
check("parent sees the child with battery", r.status === 200 && r.body.children.length === 1 && r.body.children[0].battery === 77, JSON.stringify(r.body));
r = await call(parent, "GET", "/v1/events?since=0");
check("parent sees the events", r.status === 200 && r.body.events.length >= 2, JSON.stringify(r.body).slice(0, 120));

// The parent app reads battery/lat/lon straight off the event, so the route must carry the payload
// the child posted — flattened onto the event and kept as the nested object.
const statusEvent = r.body.events.find((e) => e.type === "status");
check("status event carries battery flattened", !!statusEvent && statusEvent.battery === 77, JSON.stringify(statusEvent));
check("status event carries locked flattened", !!statusEvent && statusEvent.locked === true, JSON.stringify(statusEvent));
const locEvent = r.body.events.find((e) => e.type === "location");
check("location event carries lat flattened", !!locEvent && locEvent.lat === 30.04, JSON.stringify(locEvent));
check("location event carries lon and accuracy flattened", !!locEvent && locEvent.lon === 31.23 && locEvent.accuracy === 8, JSON.stringify(locEvent));
check("nested payload object is still there", !!statusEvent && !!statusEvent.payload && statusEvent.payload.battery === 77, JSON.stringify(statusEvent));
check("the stored ts is not overwritten by the device clock", !!statusEvent && typeof statusEvent.ts === "number" && statusEvent.ts > 1_000_000_000_000, JSON.stringify(statusEvent && statusEvent.ts));

// 6. photos survive until the parent fetches them
const jpeg = new Uint8Array([0xff, 0xd8, 0xff, 0xe0, 1, 2, 3, 4, 5, 6, 7, 8]);
const photoBytes = enc.encode("jpegbytes");
const ts = Math.floor(Date.now() / 1000);
const nonce = b64u(crypto.getRandomValues(new Uint8Array(12)));
const msg = `PUT\n/v1/photo\n${await sha256Hex(photoBytes)}\n${ts}\n${nonce}`;
const sig = b64u(await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, child.kp.privateKey, enc.encode(msg)));
let res = await worker.fetch(new Request("https://relay.test/v1/photo", {
  method: "PUT",
  headers: { "x-amaan-device": child.id, "x-amaan-ts": String(ts), "x-amaan-nonce": nonce, "x-amaan-sig": sig, "x-amaan-kind": "front", "content-type": "image/jpeg" },
  body: photoBytes,
}), env, {});
check("photo upload is 201", res.status === 201, String(res.status));
const photoId = (await res.json()).id;
r = await call(parent, "GET", `/v1/photo?id=${photoId}`);
check("parent fetches the photo bytes", r.status === 200, String(r.status));

// 7. isolation between households
const stranger = await device();
await call(stranger, "POST", "/v1/register", { role: "parent", name: "غريب", pubkey: stranger.pubkey });
r = await call(stranger, "GET", "/v1/children");
check("other household sees no children", r.status === 200 && r.body.children.length === 0, JSON.stringify(r.body));
r = await call(stranger, "GET", `/v1/photo?id=${photoId}`);
check("other household cannot read the photo", r.status === 403, String(r.status));
r = await sendCommand(stranger, { device_id: child.id, type: "location" });
check("other household cannot command the child", r.status === 403, JSON.stringify(r.body));

// 8. account deletion
r = await call(parent, "DELETE", "/v1/account");
check("account delete succeeds", r.status === 200 && r.body.deleted === true, JSON.stringify(r.body));
r = await call(parent, "GET", "/v1/children");
check("deleted device is refused", r.status === 401 || r.status === 403, String(r.status));


/* ============================================================================
 * Security review additions (items 1-7 of the review request).
 * Everything below runs against the same in-memory D1 and the same worker.
 * ========================================================================== */

const rowsOf = (sql, ...args) => db.prepare(sql).all(...args);

async function signedHeaders(dev, method, path, bytes) {
  const ts = Math.floor(Date.now() / 1000);
  const nonce = b64u(crypto.getRandomValues(new Uint8Array(12)));
  const message = `${method}\n${path}\n${await sha256Hex(bytes)}\n${ts}\n${nonce}`;
  const sig = b64u(await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, dev.kp.privateKey, enc.encode(message)));
  return { "x-amaan-device": dev.id, "x-amaan-ts": String(ts), "x-amaan-nonce": nonce, "x-amaan-sig": sig };
}



async function household() {
  const p = await device();
  const reg = await call(p, "POST", "/v1/register", { role: "parent", name: "بيت", pubkey: p.pubkey });
  const codeRes = await call(p, "POST", "/v1/pair/code", { role: "parent" });
  return { parent: p, householdId: reg.body.household_id, code: codeRes.body.code };
}

// Household A was deleted at the end of section 8, so the review sections get their own household
// with one paired child.
const revHh = await household();
const revParent = revHh.parent;
const revChild = await device();
await call(revChild, "POST", "/v1/register", { role: "child", name: "طفل المراجعة", pubkey: revChild.pubkey });
const revPair = await call(revChild, "POST", "/v1/pair/claim", { code: revHh.code });


// ---------------------------------------------------------------- 9. /v1/ws/child must be authenticated
async function wsAttempt(dev, { sign = true, tamper = false, role = "child" } = {}) {
  const ts = Math.floor(Date.now() / 1000);
  const nonce = b64u(crypto.getRandomValues(new Uint8Array(12)));
  const message = `GET\n/v1/ws/child\n${await sha256Hex(new Uint8Array(0))}\n${ts}\n${nonce}`;
  let sig = b64u(await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, dev.kp.privateKey, enc.encode(message)));
  if (tamper) sig = b64u(new Uint8Array(64).fill(7));
  const headers = {
    Upgrade: "websocket",
    Connection: "Upgrade",
    "sec-websocket-key": "dGhlIHNhbXBsZSBub25jZQ==",
    "sec-websocket-version": "13",
  };
  if (sign) Object.assign(headers, {
    "x-amaan-device": dev.id,
    "x-amaan-ts": String(ts),
    "x-amaan-nonce": nonce,
    "x-amaan-sig": sig,
  });
  const res = await worker.fetch(new Request("https://relay.test/v1/ws/child", { headers }), env, {});
  const text = await res.text();
  let body = null;
  try { body = text ? JSON.parse(text) : null; } catch (e) { body = text; }
  return { status: res.status, body, nonce };
}

r = await wsAttempt(revChild, { sign: false });
check("ws: unsigned handshake is refused", r.status === 401 && r.body.error === "missing_headers", JSON.stringify(r.body));
r = await wsAttempt(revChild, { tamper: true });
check("ws: bad signature is refused", r.status === 401 && r.body.error === "bad_signature", JSON.stringify(r.body));
r = await wsAttempt(revParent, {});
check("ws: parent device cannot open the child socket", r.status === 403 && r.body.error === "child_only", JSON.stringify(r.body));

// A valid handshake must get through authentication. node has no WebSocketPair and its Response
// rejects status 101, so both are stubbed for this one call; that is the only reason for the shim.
const RealResponse = globalThis.Response;
class UpgradeResponse {
  constructor(body, init = {}) {
    this._body = body;
    this.status = init.status ?? 200;
    this.headers = init.headers || {};
    this.webSocket = init.webSocket || null;
  }
  async text() { return this._body == null ? "" : String(this._body); }
  async json() { return JSON.parse(await this.text()); }
}
globalThis.Response = UpgradeResponse;
globalThis.WebSocketPair = class {
  constructor() {
    const socket = () => ({ accept() {}, addEventListener() {}, send() {}, close() {} });
    this[0] = socket();
    this[1] = socket();
  }
};
r = await wsAttempt(revChild, {});
const wsNonceStored = rowsOf("SELECT 1 AS x FROM nonces WHERE device_id = ? AND nonce = ?", revChild.id, r.nonce).length;
globalThis.Response = RealResponse;
delete globalThis.WebSocketPair;
check("ws: a signed handshake is accepted (101)", r.status === 101, String(r.status));
check("ws: the accepted handshake consumed its nonce", wsNonceStored === 1, String(wsNonceStored));

// ---------------------------------------------------------------- 10. a pairing code cannot be spent twice
const hh2 = await household();
const child2 = await device();
await call(child2, "POST", "/v1/register", { role: "child", name: "طفل", pubkey: child2.pubkey });
const both = await Promise.all([
  call(child2, "POST", "/v1/pair/claim", { code: hh2.code }),
  call(child2, "POST", "/v1/pair/claim", { code: hh2.code }),
]);
const wins = both.filter((x) => x.status === 200).length;
const losses = both.filter((x) => x.status === 409 || x.status === 410).length;
check("pairing: two simultaneous claims, exactly one wins", wins === 1 && losses === 1, JSON.stringify(both.map((x) => [x.status, x.body && x.body.error])));
const bindings = rowsOf("SELECT id FROM device_bindings WHERE device_id = ? AND household_id = ?", child2.id, hh2.householdId);
check("pairing: exactly one binding row exists", bindings.length === 1, String(bindings.length));

// Two different children racing for one code: still only one household child.
const hh3 = await household();
const kidA = await device();
const kidB = await device();
await call(kidA, "POST", "/v1/register", { role: "child", name: "أ", pubkey: kidA.pubkey });
await call(kidB, "POST", "/v1/register", { role: "child", name: "ب", pubkey: kidB.pubkey });
const race = await Promise.all([
  call(kidA, "POST", "/v1/pair/claim", { code: hh3.code }),
  call(kidB, "POST", "/v1/pair/claim", { code: hh3.code }),
]);
const kidsInHh3 = rowsOf("SELECT id FROM devices WHERE household_id = ? AND role = 'child'", hh3.householdId);
check("pairing: two children racing, one child lands in the household", race.filter((x) => x.status === 200).length === 1 && kidsInHh3.length === 1, JSON.stringify(race.map((x) => [x.status, x.body && x.body.error])));

// ---------------------------------------------------------------- 11. concurrent acks change the row once
const cmd = await sendCommand(hh2.parent, { device_id: child2.id, type: "photo_back" });
const cmdId2 = cmd.body.id;
await call(child2, "GET", "/v1/command/next");
const acks = await Promise.all([
  call(child2, "POST", "/v1/command/ack", { id: cmdId2, status: "executed" }),
  call(child2, "POST", "/v1/command/ack", { id: cmdId2, status: "executed" }),
]);
const changed = acks.reduce((n, x) => n + (x.body && x.body.changed ? x.body.changed : 0), 0);
check("ack: two simultaneous acks change the row exactly once", changed === 1, String(changed));

// ---------------------------------------------------------------- 12. access control matrix
r = await sendCommand(revChild, { device_id: revChild.id, type: "location" });
check("acl: child cannot queue commands", r.status === 403 && r.body.error === "parent_only", JSON.stringify(r.body));
r = await call(revChild, "GET", "/v1/children");
check("acl: child cannot list children", r.status === 403 && r.body.error === "parent_only", JSON.stringify(r.body));
r = await call(revChild, "GET", "/v1/events?since=0");
check("acl: child cannot read household events", r.status === 403 && r.body.error === "parent_only", JSON.stringify(r.body));
r = await call(revChild, "GET", "/v1/household");
check("acl: child cannot read household info", r.status === 403 && r.body.error === "parent_only", JSON.stringify(r.body));
r = await call(revChild, "DELETE", "/v1/account");
check("acl: child cannot delete the household", r.status === 403 && r.body.error === "parent_only", JSON.stringify(r.body));
r = await call(hh2.parent, "GET", "/v1/command/next");
check("acl: parent cannot poll the child command queue", r.status === 403 && r.body.error === "child_only", JSON.stringify(r.body));
r = await call(hh2.parent, "POST", "/v1/event", { type: "status", battery: 1 });
check("acl: parent cannot post child events", r.status === 403 && r.body.error === "child_only", JSON.stringify(r.body));

const ghost = await device();
r = await call(ghost, "GET", "/v1/children");
check("acl: an unregistered device is refused", r.status === 401 && r.body.error === "unknown_device", JSON.stringify(r.body));

const revokedKid = await device();
await call(revokedKid, "POST", "/v1/register", { role: "child", name: "ملغي", pubkey: revokedKid.pubkey });
db.prepare("UPDATE devices SET revoked_at = ? WHERE id = ?").run(Date.now(), revokedKid.id);
r = await call(revokedKid, "GET", "/v1/command/next");
check("acl: a revoked device is refused", r.status === 403 && r.body.error === "device_revoked", JSON.stringify(r.body));

// replay of a whole signed request, not just a nonce
const replayNonce = b64u(crypto.getRandomValues(new Uint8Array(12)));
const first = await call(hh2.parent, "GET", "/v1/children", undefined, { nonce: replayNonce });
const second = await call(hh2.parent, "GET", "/v1/children", undefined, { nonce: replayNonce });
check("replay: the same signed request twice is refused the second time", first.status === 200 && second.status === 409, `${first.status}/${second.status}`);

// a signature made by one device but claimed by another
{
  const ts = Math.floor(Date.now() / 1000);
  const nonce = b64u(crypto.getRandomValues(new Uint8Array(12)));
  const message = `GET\n/v1/children\n${await sha256Hex(new Uint8Array(0))}\n${ts}\n${nonce}`;
  const sig = b64u(await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, child2.kp.privateKey, enc.encode(message)));
  const res = await worker.fetch(new Request("https://relay.test/v1/children", {
    headers: { "x-amaan-device": hh2.parent.id, "x-amaan-ts": String(ts), "x-amaan-nonce": nonce, "x-amaan-sig": sig },
  }), env, {});
  const body = await res.json();
  check("acl: a signature from another device does not authenticate", res.status === 401 && body.error === "bad_signature", JSON.stringify(body));
}

// ---------------------------------------------------------------- 13. household isolation, deeper
r = await call(hh2.parent, "GET", "/v1/events?since=0");
check("isolation: another household sees none of household A's events", r.status === 200 && r.body.events.every((e) => e.device_id === child2.id), JSON.stringify(r.body).slice(0, 120));
r = await call(hh2.parent, "GET", "/v1/household");
check("isolation: household info names only its own household", r.body.household_id === hh2.householdId, JSON.stringify(r.body));
r = await call(hh2.parent, "POST", "/v1/command/ack", { id: cmdId2, status: "failed" });
check("isolation: another household cannot ack this household's command", r.status === 200 && r.body.changed === 0, JSON.stringify(r.body));

// ---------------------------------------------------------------- 14. photos: limits and exact bytes
const bigBytes = new Uint8Array(400 * 1024 + 1);
async function putPhoto(dev, bytes, kind = "back") {
  const ts = Math.floor(Date.now() / 1000);
  const nonce = b64u(crypto.getRandomValues(new Uint8Array(12)));
  const msg = `PUT\n/v1/photo\n${await sha256Hex(bytes)}\n${ts}\n${nonce}`;
  const sig = b64u(await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, dev.kp.privateKey, enc.encode(msg)));
  const res = await worker.fetch(new Request("https://relay.test/v1/photo", {
    method: "PUT",
    headers: { "x-amaan-device": dev.id, "x-amaan-ts": String(ts), "x-amaan-nonce": nonce, "x-amaan-sig": sig, "x-amaan-kind": kind, "content-type": "image/jpeg" },
    body: bytes,
  }), env, {});
  const text = await res.text();
  let body = null;
  try { body = text ? JSON.parse(text) : null; } catch (e) { body = text; }
  return { status: res.status, body };
}
r = await putPhoto(child2, bigBytes);
check("photos: a photo over the limit is refused with 413", r.status === 413 && r.body.error === "photo_too_large", JSON.stringify(r.body));
r = await putPhoto(child2, new Uint8Array(0));
check("photos: an empty photo is refused", r.status === 400 && r.body.error === "empty_photo", JSON.stringify(r.body));

const exact = new Uint8Array(1024);
for (let i = 0; i < exact.length; i++) exact[i] = (i * 37 + 11) & 0xff;
r = await putPhoto(child2, exact, "front");
const photoId2 = r.body.id;
const fetched = await worker.fetch(new Request("https://relay.test/v1/photo?id=" + photoId2, {
  headers: await signedHeaders(hh2.parent, "GET", "/v1/photo?id=" + photoId2, new Uint8Array(0)),
}), env, {});
const gotBytes = new Uint8Array(await fetched.arrayBuffer());
check("photos: the stored bytes come back byte for byte", fetched.status === 200 && gotBytes.length === exact.length && gotBytes.every((b, i) => b === exact[i]), `${fetched.status}/${gotBytes.length}`);
check("photos: the kind header survives the round trip", fetched.headers.get("x-amaan-kind") === "front", String(fetched.headers.get("x-amaan-kind")));
const fetchRow = rowsOf("SELECT fetched_at FROM photos WHERE id = ?", photoId2)[0];
check("photos: fetching marks the photo as fetched", !!(fetchRow && fetchRow.fetched_at), JSON.stringify(fetchRow));

const childFetch = await worker.fetch(new Request("https://relay.test/v1/photo?id=" + photoId2, {
  headers: await signedHeaders(child2, "GET", "/v1/photo?id=" + photoId2, new Uint8Array(0)),
}), env, {});
check("photos: a child device cannot fetch photos", childFetch.status === 403, String(childFetch.status));

// ---------------------------------------------------------------- 15. account deletion really removes everything
{
  const hh = await household();
  const kid = await device();
  await call(kid, "POST", "/v1/register", { role: "child", name: "طفل الحذف", pubkey: kid.pubkey });
  await call(kid, "POST", "/v1/pair/claim", { code: hh.code });
  await sendCommand(hh.parent, { device_id: kid.id, type: "photo_back" });
  await call(kid, "GET", "/v1/command/next");
  await call(kid, "POST", "/v1/event", { type: "status", battery: 42, locked: false, ts: Date.now() });
  await call(kid, "POST", "/v1/event", { type: "location", lat: 30.1, lon: 31.2, accuracy: 5, ts: Date.now() });
  await putPhoto(kid, new Uint8Array([1, 2, 3, 4]));
  db.prepare("INSERT INTO safe_zones (device_id, household_id, lat, lon, radius_m, armed, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)")
    .run(kid.id, hh.householdId, 30.1, 31.2, 300, 1, Date.now());
  const before = {
    devices: rowsOf("SELECT id FROM devices WHERE household_id = ?", hh.householdId).length,
    events: rowsOf("SELECT id FROM events WHERE household_id = ?", hh.householdId).length,
    photos: rowsOf("SELECT id FROM photos WHERE household_id = ?", hh.householdId).length,
    commands: rowsOf("SELECT id FROM commands WHERE household_id = ?", hh.householdId).length,
    locations: rowsOf("SELECT id FROM locations WHERE household_id = ?", hh.householdId).length,
    status: rowsOf("SELECT device_id FROM device_status WHERE household_id = ?", hh.householdId).length,
  };
  check("deletion: the household has data before deleting", before.devices === 2 && before.events >= 2 && before.photos === 1 && before.commands === 1 && before.locations === 1 && before.status === 1, JSON.stringify(before));

  r = await call(hh.parent, "DELETE", "/v1/account");
  check("deletion: the call succeeds", r.status === 200 && r.body.deleted === true, JSON.stringify(r.body));

  const left = {
    households: rowsOf("SELECT id FROM households WHERE id = ?", hh.householdId).length,
    devices: rowsOf("SELECT id FROM devices WHERE household_id = ? OR id = ? OR id = ?", hh.householdId, hh.parent.id, kid.id).length,
    device_keys: rowsOf("SELECT device_id FROM device_keys WHERE device_id = ? OR device_id = ?", hh.parent.id, kid.id).length,
    device_bindings: rowsOf("SELECT id FROM device_bindings WHERE household_id = ? OR device_id = ? OR device_id = ?", hh.householdId, hh.parent.id, kid.id).length,
    locations: rowsOf("SELECT id FROM locations WHERE household_id = ? OR device_id = ?", hh.householdId, kid.id).length,
    device_status: rowsOf("SELECT device_id FROM device_status WHERE household_id = ? OR device_id = ?", hh.householdId, kid.id).length,
    safe_zones: rowsOf("SELECT device_id FROM safe_zones WHERE household_id = ? OR device_id = ?", hh.householdId, kid.id).length,
    events: rowsOf("SELECT id FROM events WHERE household_id = ?", hh.householdId).length,
    commands: rowsOf("SELECT id FROM commands WHERE household_id = ?", hh.householdId).length,
    photos: rowsOf("SELECT id FROM photos WHERE household_id = ?", hh.householdId).length,
    pair_codes: rowsOf("SELECT code FROM pair_codes WHERE household_id = ?", hh.householdId).length,
    audit_log: rowsOf("SELECT id FROM audit_log WHERE household_id = ?", hh.householdId).length,
    nonces: rowsOf("SELECT nonce FROM nonces WHERE device_id = ? OR device_id = ?", hh.parent.id, kid.id).length,
    rate_limits: rowsOf("SELECT device_id FROM rate_limits WHERE device_id = ? OR device_id = ?", hh.parent.id, kid.id).length,
  };
  const leftovers = Object.entries(left).filter(([, n]) => n !== 0);
  check("deletion: every table is empty for that household", leftovers.length === 0, JSON.stringify(left));

  const afterParent = await call(hh.parent, "GET", "/v1/children");
  const afterKid = await call(kid, "GET", "/v1/command/next");
  check("deletion: the parent device no longer authenticates", afterParent.status === 401 && afterParent.body.error === "unknown_device", JSON.stringify(afterParent.body));
  check("deletion: the child device no longer authenticates", afterKid.status === 401 && afterKid.body.error === "unknown_device", JSON.stringify(afterKid.body));
}

// ---------------------------------------------------------------- 16. events cannot carry a wild timestamp
{
  const future = Date.now() + 365 * 24 * 60 * 60 * 1000;
  r = await call(revChild, "POST", "/v1/event", { type: "status", battery: 5, ts: future });
  const stored = rowsOf("SELECT ts FROM events WHERE device_id = ? ORDER BY ts DESC LIMIT 1", revChild.id)[0];
  check("events: a timestamp a year ahead is clamped to now (+5 min at most)", r.status === 201 && stored && stored.ts > Date.now() - 5000 && stored.ts < Date.now() + 6 * 60 * 1000, JSON.stringify(stored));
}

// ---------------------------------------------------------------- 17. revoking a device
{
  r = await call(hh2.parent, "POST", "/v1/device/revoke", { device_id: child2.id });
  check("revoke: the parent can revoke its own child", r.status === 200 && r.body.revoked === true, JSON.stringify(r.body));
  const after = await call(child2, "GET", "/v1/command/next");
  check("revoke: the revoked child is refused from then on", after.status === 403 && after.body.error === "device_revoked", JSON.stringify(after.body));
  r = await call(hh2.parent, "POST", "/v1/device/revoke", { device_id: child2.id });
  check("revoke: revoking twice is not an error", r.status === 200 && r.body.already === true, JSON.stringify(r.body));
  r = await call(hh2.parent, "POST", "/v1/device/revoke", { device_id: revChild.id });
  check("revoke: another household's child cannot be revoked", r.status === 403 && r.body.error === "not_your_device", JSON.stringify(r.body));
  r = await call(revChild, "POST", "/v1/device/revoke", { device_id: revChild.id });
  check("revoke: a child cannot revoke anything", r.status === 403 && r.body.error === "parent_only", JSON.stringify(r.body));
  r = await sendCommand(hh2.parent, { device_id: child2.id, type: "photo_back" });
  check("revoke: a revoked device cannot be given new commands", r.status === 409 && r.body.error === "device_revoked", JSON.stringify(r.body));
}

// ---------------------------------------------------------------- 18. the signature covers the query string
{
  const ts = Math.floor(Date.now() / 1000);
  const nonce = b64u(crypto.getRandomValues(new Uint8Array(12)));
  const pathOnly = `GET\n/v1/photo\n${await sha256Hex(new Uint8Array(0))}\n${ts}\n${nonce}`;
  const sig = b64u(await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, revParent.kp.privateKey, enc.encode(pathOnly)));
  const res = await worker.fetch(new Request("https://relay.test/v1/photo?id=whatever", {
    headers: { "x-amaan-device": revParent.id, "x-amaan-ts": String(ts), "x-amaan-nonce": nonce, "x-amaan-sig": sig },
  }), env, {});
  const body = await res.json();
  check("signature: a path-only signature does not cover a query string", res.status === 401 && body.error === "bad_signature", JSON.stringify(body));
}

// ---------------------------------------------------------------- 19. nonces and rate-limit buckets stay bounded
{
  const oldSec = Math.floor(Date.now() / 1000) - 7200;
  db.prepare("INSERT INTO nonces (device_id, nonce, ts) VALUES (?, ?, ?)").run(revChild.id, "old-nonce-1", oldSec);
  db.prepare("INSERT INTO rate_limits (device_id, window_start, count) VALUES (?, ?, ?)").run(revChild.id, oldSec - (oldSec % 60), 5);
  await call(revChild, "GET", "/v1/children");
  const leftNonces = rowsOf("SELECT nonce FROM nonces WHERE device_id = ? AND nonce = ?", revChild.id, "old-nonce-1").length;
  const leftBuckets = rowsOf("SELECT window_start FROM rate_limits WHERE device_id = ? AND window_start = ?", revChild.id, oldSec - (oldSec % 60)).length;
  const recent = rowsOf("SELECT count(*) AS n FROM nonces WHERE device_id = ? AND ts >= ?", revChild.id, Math.floor(Date.now() / 1000) - 600)[0];
  check("pruning: a stale nonce and an old rate-limit bucket are removed", leftNonces === 0 && leftBuckets === 0, `${leftNonces}/${leftBuckets}`);
  check("pruning: the nonce of the request itself is kept", recent && recent.n >= 1, JSON.stringify(recent));
}

// ---------------------------------------------------------------- 20. signature encoding: raw r||s or DER
{
  // A real Android Keystore signs with SHA256withECDSA and Java hands back DER. DeviceKey.kt converts
  // it to raw r||s; a client that forgets would send DER. Both must verify, or the child app can be
  // locked out by an encoding detail nobody can see from the outside.
  const rawToDer = (raw) => {
    const trim = (bytes) => {
      let i = 0;
      while (i < bytes.length - 1 && bytes[i] === 0) i++;
      let out = bytes.slice(i);
      if (out[0] & 0x80) out = new Uint8Array([0, ...out]);
      return out;
    };
    const r = trim(raw.slice(0, 32));
    const s = trim(raw.slice(32));
    const body = new Uint8Array([0x02, r.length, ...r, 0x02, s.length, ...s]);
    return new Uint8Array([0x30, body.length, ...body]);
  };

  const ts = Math.floor(Date.now() / 1000);
  const nonce = b64u(crypto.getRandomValues(new Uint8Array(12)));
  const message = `GET\n/v1/children\n${await sha256Hex(new Uint8Array(0))}\n${ts}\n${nonce}`;
  const raw = new Uint8Array(await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, revParent.kp.privateKey, enc.encode(message)));
  const derSig = b64u(rawToDer(raw));
  const res = await worker.fetch(new Request("https://relay.test/v1/children", {
    headers: { "x-amaan-device": revParent.id, "x-amaan-ts": String(ts), "x-amaan-nonce": nonce, "x-amaan-sig": derSig },
  }), env, {});
  check("signature: a DER-encoded signature is accepted too", res.status === 200, String(res.status));

  const ts2 = Math.floor(Date.now() / 1000);
  const nonce2 = b64u(crypto.getRandomValues(new Uint8Array(12)));
  const junk = b64u(new Uint8Array([0x30, 0x40, 0x02, 0x20, ...new Uint8Array(62)]));
  const res2 = await worker.fetch(new Request("https://relay.test/v1/children", {
    headers: { "x-amaan-device": revParent.id, "x-amaan-ts": String(ts2), "x-amaan-nonce": nonce2, "x-amaan-sig": junk },
  }), env, {});
  check("signature: bytes that only look like DER are refused", res2.status === 401, String(res2.status));
}

/* ============================================================================
 * v2: canonical query, unbind vs delete, retention sweep, photos in R2.
 * ========================================================================== */


/** Runs the cron handler and waits for the work it hands to ctx.waitUntil. */
async function runSweep() {
  await new Promise((resolve, reject) => {
    worker.scheduled({ cron: "0 3 * * *" }, env, {
      waitUntil: (p) => Promise.resolve(p).then(resolve, reject),
    });
  });
}

async function callRaw(dev, method, urlPath, signedPath, body) {
  const bytes = body === undefined ? new Uint8Array(0) : enc.encode(JSON.stringify(body));
  const ts = Math.floor(Date.now() / 1000);
  const nonce = b64u(crypto.getRandomValues(new Uint8Array(12)));
  const message = `${method}\n${signedPath}\n${await sha256Hex(bytes)}\n${ts}\n${nonce}`;
  const sig = b64u(await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, dev.kp.privateKey, enc.encode(message)));
  const headers = { "x-amaan-device": dev.id, "x-amaan-ts": String(ts), "x-amaan-nonce": nonce, "x-amaan-sig": sig };
  if (body !== undefined) headers["content-type"] = "application/json";
  const res = await worker.fetch(new Request("https://relay.test" + urlPath, { method, headers, body: body === undefined ? undefined : bytes }), env, {});
  const text = await res.text();
  let parsed = null;
  try { parsed = text ? JSON.parse(text) : null; } catch (e) { parsed = text; }
  return { status: res.status, body: parsed };
}

// ---------------------------------------------------------------- 21. the canonical query form
{
  const v2 = await household();
  const kid = await device();
  await call(kid, "POST", "/v1/register", { role: "child", name: "طفل v2", pubkey: kid.pubkey });
  await call(kid, "POST", "/v1/pair/claim", { code: v2.code });

  r = await callRaw(v2.parent, "GET", "/v1/events?since=0&limit=50", "/v1/events?limit=50&since=0");
  check("query: keys are sorted before signing, so any wire order is accepted", r.status === 200, String(r.status));

  r = await callRaw(v2.parent, "GET", "/v1/events?since=0&limit=50", "/v1/events?since=0&limit=50");
  check("query: an unsorted signed string is refused", r.status === 401 && r.body.error === "bad_signature", JSON.stringify(r.body));

  r = await callRaw(v2.parent, "GET", "/v1/events?x=a%20b", "/v1/events?x=a%20b");
  check("query: a space is signed as %20", r.status === 200, String(r.status));

  r = await callRaw(v2.parent, "GET", "/v1/events?x=a+b", "/v1/events?x=a+b");
  check("query: the form-encoded + is not the same string", r.status === 401, String(r.status));

  r = await callRaw(v2.parent, "GET", "/v1/events?since=", "/v1/events?since=");
  check("query: an empty value is refused", r.status === 400 && r.body.error === "empty_query_value", JSON.stringify(r.body));

  r = await callRaw(v2.parent, "GET", "/v1/events?since=1&since=2", "/v1/events?since=1&since=2");
  check("query: a repeated key is refused", r.status === 400 && r.body.error === "duplicate_query_key", JSON.stringify(r.body));

  r = await callRaw(v2.parent, "GET", "/v1/events?=1", "/v1/events?=1");
  check("query: an empty key is refused", r.status === 400 && r.body.error === "empty_query_key", JSON.stringify(r.body));

  const many = Array.from({ length: 11 }, (_, i) => `k${i}=1`).join("&");
  r = await callRaw(v2.parent, "GET", `/v1/events?${many}`, `/v1/events?${many}`);
  check("query: more than ten pairs is refused", r.status === 400 && r.body.error === "too_many_query_pairs", JSON.stringify(r.body));

  r = await call(v2.parent, "GET", "/v1/events?since=0");
  check("query: a plain one-pair query still works", r.status === 200, String(r.status));
}

// ---------------------------------------------------------------- 22. unbind vs delete a device
{
  const v2 = await household();
  const kid = await device();
  await call(kid, "POST", "/v1/register", { role: "child", name: "طفل الحذف v2", pubkey: kid.pubkey });
  await call(kid, "POST", "/v1/pair/claim", { code: v2.code });
  await call(kid, "POST", "/v1/event", { type: "location", lat: 30.0, lon: 31.0, ts: Date.now() });
  await putPhoto(kid, new Uint8Array([9, 9, 9, 9]));
  const locationsBefore = rowsOf("SELECT id FROM locations WHERE device_id = ?", kid.id).length;
  const photosBefore = rowsOf("SELECT id FROM photos WHERE device_id = ?", kid.id).length;

  r = await call(v2.parent, "POST", "/v1/device/revoke", { device_id: kid.id });
  check("unbind: succeeds", r.status === 200 && r.body.revoked === true, JSON.stringify(r.body));
  const auditRows = rowsOf("SELECT action, target FROM audit_log WHERE household_id = ? AND action = 'device_revoked'", v2.householdId);
  check("unbind: is written to the audit log", auditRows.length === 1 && auditRows[0].target === kid.id, JSON.stringify(auditRows));
  const evRows = rowsOf("SELECT id FROM events WHERE household_id = ? AND type = 'device_revoked'", v2.householdId);
  check("unbind: is written to the household events", evRows.length === 1, String(evRows.length));
  const bindingRow = rowsOf("SELECT revoked_at FROM device_bindings WHERE device_id = ?", kid.id)[0];
  check("unbind: the binding is marked revoked, not deleted", bindingRow && bindingRow.revoked_at, JSON.stringify(bindingRow));
  const stillThere = rowsOf("SELECT id FROM locations WHERE device_id = ?", kid.id).length;
  check("unbind: the device's own data is kept", stillThere === locationsBefore, `${stillThere}/${locationsBefore}`);
  check("unbind: the device's photos are kept", rowsOf("SELECT id FROM photos WHERE device_id = ?", kid.id).length === photosBefore, "photos");

  // A sibling device in the same household must be untouched by all of this.
  const sibling = await device();
  await call(sibling, "POST", "/v1/register", { role: "child", name: "جهاز تاني", pubkey: sibling.pubkey });

  r = await call(v2.parent, "DELETE", "/v1/device", { device_id: kid.id });
  check("delete: the device's data is erased", r.status === 200 && r.body.deleted === true, JSON.stringify(r.body));
  const left = {
    device: rowsOf("SELECT id FROM devices WHERE id = ?", kid.id).length,
    keys: rowsOf("SELECT device_id FROM device_keys WHERE device_id = ?", kid.id).length,
    locations: rowsOf("SELECT id FROM locations WHERE device_id = ?", kid.id).length,
    photos: rowsOf("SELECT id FROM photos WHERE device_id = ?", kid.id).length,
    commands: rowsOf("SELECT id FROM commands WHERE device_id = ?", kid.id).length,
    bindings: rowsOf("SELECT id FROM device_bindings WHERE device_id = ?", kid.id).length,
  };
  check("delete: every row of that device is gone", Object.values(left).every((n) => n === 0), JSON.stringify(left));
  check("delete: its photo rows are gone with the rest", rowsOf("SELECT id FROM photos WHERE device_id = ?", kid.id).length === 0, "photos");
  check("delete: the household and the sibling survive", rowsOf("SELECT id FROM households WHERE id = ?", v2.householdId).length === 1 && rowsOf("SELECT id FROM devices WHERE id = ?", sibling.id).length === 1, "household");
  check("delete: is written to the audit log", rowsOf("SELECT id FROM audit_log WHERE household_id = ? AND action = 'device_deleted'", v2.householdId).length === 1, "audit");
  r = await call(hh2.parent, "DELETE", "/v1/device", { device_id: sibling.id });
  check("delete: another household cannot delete this device", r.status === 403, String(r.status));
}

// ---------------------------------------------------------------- 23. the retention sweep deletes for real
{
  const v3 = await household();
  const kid = await device();
  await call(kid, "POST", "/v1/register", { role: "child", name: "طفل الاحتفاظ", pubkey: kid.pubkey });
  await call(kid, "POST", "/v1/pair/claim", { code: v3.code });
  const DAY = 24 * 60 * 60 * 1000;
  const now = Date.now();

  db.prepare("INSERT INTO locations (id, device_id, household_id, lat, lon, accuracy, ts) VALUES (?, ?, ?, ?, ?, ?, ?)").run("loc-old", kid.id, v3.householdId, 30, 31, 5, now - 31 * DAY);
  db.prepare("INSERT INTO locations (id, device_id, household_id, lat, lon, accuracy, ts) VALUES (?, ?, ?, ?, ?, ?, ?)").run("loc-new", kid.id, v3.householdId, 30, 31, 5, now - 3 * DAY);
  db.prepare("INSERT INTO events (id, household_id, device_id, type, ts) VALUES (?, ?, ?, ?, ?)").run("ev-old", v3.householdId, kid.id, "status", now - 91 * DAY);
  db.prepare("INSERT INTO events (id, household_id, device_id, type, ts) VALUES (?, ?, ?, ?, ?)").run("ev-new", v3.householdId, kid.id, "status", now - 5 * DAY);
  db.prepare("INSERT INTO protection_events (id, household_id, device_id, state, prev_state, ts) VALUES (?, ?, ?, ?, ?, ?)")
    .run("prot-old", v3.householdId, kid.id, "stopped", "protected", now - 91 * DAY);
  db.prepare("INSERT INTO protection_events (id, household_id, device_id, state, prev_state, ts) VALUES (?, ?, ?, ?, ?, ?)")
    .run("prot-new", v3.householdId, kid.id, "paused", "protected", now - 5 * DAY);
  db.prepare("INSERT INTO audit_log (id, household_id, actor_device_id, action, target, ts) VALUES (?, ?, ?, ?, ?, ?)").run("aud-old", v3.householdId, v3.parent.id, "register", kid.id, now - 181 * DAY);
  db.prepare("INSERT INTO audit_log (id, household_id, actor_device_id, action, target, ts) VALUES (?, ?, ?, ?, ?, ?)").run("aud-new", v3.householdId, v3.parent.id, "register", kid.id, now - 100 * DAY);
  db.prepare("INSERT INTO commands (id, household_id, device_id, type, created_at, acked_at) VALUES (?, ?, ?, ?, ?, ?)").run("cmd-old-acked", v3.householdId, kid.id, "photo_back", now - 40 * DAY, now - 39 * DAY);
  db.prepare("INSERT INTO commands (id, household_id, device_id, type, created_at, acked_at) VALUES (?, ?, ?, ?, ?, ?)").run("cmd-old-open", v3.householdId, kid.id, "photo_back", now - 40 * DAY, null);
  db.prepare("INSERT INTO pair_codes (code, household_id, created_at, expires_at) VALUES (?, ?, ?, ?)").run("EXPIRED1", v3.householdId, now - 60 * 60 * 1000, now - 30 * 60 * 1000);
  db.prepare("INSERT INTO pair_codes (code, household_id, created_at, expires_at) VALUES (?, ?, ?, ?)").run("VALIDCD1", v3.householdId, now, now + 5 * 60 * 1000);

  const oldPhoto = await putPhoto(kid, new Uint8Array([7, 7, 7]));
  db.prepare("UPDATE photos SET created_at = ? WHERE id = ?").run(now - 8 * DAY, oldPhoto.body.id);
  const freshPhoto = await putPhoto(kid, new Uint8Array([8, 8, 8]));
  const fetchedPhoto = await putPhoto(kid, new Uint8Array([6, 6, 6]));
  db.prepare("UPDATE photos SET fetched_at = ? WHERE id = ?").run(now - 1, fetchedPhoto.body.id);

  await runSweep();

  check("retention: a 31-day-old location is deleted", rowsOf("SELECT id FROM locations WHERE id = 'loc-old'").length === 0, "loc-old");
  check("retention: a 3-day-old location is kept", rowsOf("SELECT id FROM locations WHERE id = 'loc-new'").length === 1, "loc-new");
  check("retention: a 91-day-old event is deleted and a 5-day-old one kept", rowsOf("SELECT id FROM events WHERE id = 'ev-old'").length === 0 && rowsOf("SELECT id FROM events WHERE id = 'ev-new'").length === 1, "events");
  check("retention: protection transitions older than 90 days are deleted while recent ones are kept",
    rowsOf("SELECT id FROM protection_events WHERE id = 'prot-old'").length === 0 &&
    rowsOf("SELECT id FROM protection_events WHERE id = 'prot-new'").length === 1, "protection_events");
  check("retention: audit rows remain for active accounts until account deletion", rowsOf("SELECT id FROM audit_log WHERE id = 'aud-old'").length === 1 && rowsOf("SELECT id FROM audit_log WHERE id = 'aud-new'").length === 1, "audit");
  check("retention: an acked command past 30 days is deleted, an unacked one is kept", rowsOf("SELECT id FROM commands WHERE id = 'cmd-old-acked'").length === 0 && rowsOf("SELECT id FROM commands WHERE id = 'cmd-old-open'").length === 1, "commands");
  check("retention: an expired pairing code is deleted, a valid one kept", rowsOf("SELECT code FROM pair_codes WHERE code = 'EXPIRED1'").length === 0 && rowsOf("SELECT code FROM pair_codes WHERE code = 'VALIDCD1'").length === 1, "codes");
  check("retention: old and fetched photos are deleted, while a fresh un-fetched photo is kept", rowsOf("SELECT id FROM photos WHERE id = ?", oldPhoto.body.id).length === 0 && rowsOf("SELECT id FROM photos WHERE id = ?", fetchedPhoto.body.id).length === 0 && rowsOf("SELECT id FROM photos WHERE id = ?", freshPhoto.body.id).length === 1, "photos");
  check("retention: every table records what it deleted", rowsOf("SELECT table_name FROM retention_runs WHERE ran_at > ?", now - 60000).length === 6, "runs");
}

// ---------------------------------------------------------------- 24. photo quotas and the storage counter
{
  const v4 = await household();
  const kid = await device();
  await call(kid, "POST", "/v1/register", { role: "child", name: "طفل الحصة", pubkey: kid.pubkey });
  await call(kid, "POST", "/v1/pair/claim", { code: v4.code });

  const bytes = new Uint8Array([0xff, 0xd8, 0xff, 1, 2, 3, 4, 5]);
  const up = await putPhoto(kid, bytes, "back");
  const row = rowsOf("SELECT bytes_b64, size FROM photos WHERE id = ?", up.body.id)[0];
  check("photos: the row carries the bytes and the raw size", row && row.bytes_b64.length > 0 && row.size === bytes.length, JSON.stringify({ size: row && row.size }));
  check("photos: the upload answers with what is left of the quota", up.body.quota && typeof up.body.quota.photos_left === "number", JSON.stringify(up.body.quota));

  const fetched = await worker.fetch(new Request("https://relay.test/v1/photo?id=" + up.body.id, {
    headers: await signedHeaders(v4.parent, "GET", "/v1/photo?id=" + up.body.id, new Uint8Array(0)),
  }), env, {});
  const got = new Uint8Array(await fetched.arrayBuffer());
  check("photos: the parent gets the exact bytes back", fetched.status === 200 && got.length === bytes.length && got.every((b, i) => b === bytes[i]), `${fetched.status}/${got.length}`);

  const strangerFetch = await worker.fetch(new Request("https://relay.test/v1/photo?id=" + up.body.id, {
    headers: await signedHeaders(hh2.parent, "GET", "/v1/photo?id=" + up.body.id, new Uint8Array(0)),
  }), env, {});
  check("photos: another household cannot read it", strangerFetch.status === 403, String(strangerFetch.status));

  // Count ceiling: fill the household to the limit, then one more must be refused by name.
  const now = Date.now();
  const room = 60 - rowsOf("SELECT id FROM photos WHERE household_id = ?", v4.householdId).length;
  for (let i = 0; i < room; i++) {
    db.prepare("INSERT INTO photos (id, household_id, device_id, kind, bytes_b64, size, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)")
      .run(`fill-${i}`, v4.householdId, kid.id, "back", "AAAA", 4, now);
  }
  r = await putPhoto(kid, bytes);
  check("quota: the 61st photo in a household is refused by count", r.status === 413 && r.body.error === "photo_quota_exceeded" && r.body.reason === "count", JSON.stringify(r.body));

  // Byte ceiling: a fresh household whose photos already fill the byte budget.
  const v5 = await household();
  const kid5 = await device();
  await call(kid5, "POST", "/v1/register", { role: "child", name: "طفل الحجم", pubkey: kid5.pubkey });
  await call(kid5, "POST", "/v1/pair/claim", { code: v5.code });
  db.prepare("INSERT INTO photos (id, household_id, device_id, kind, bytes_b64, size, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)")
    .run("big-1", v5.householdId, kid5.id, "back", "AAAA", 16 * 1024 * 1024 - 2, now);
  r = await putPhoto(kid5, new Uint8Array(16));
  check("quota: a photo that would pass the byte budget is refused by size", r.status === 413 && r.body.reason === "bytes", JSON.stringify(r.body));

  r = await call(v5.parent, "GET", "/v1/storage");
  check("storage: the parent gets per-table counts and its own photo usage", r.status === 200 && typeof r.body.tables.photos === "number" && r.body.photos.max_count === 60, JSON.stringify(r.body.photos));
  r = await call(kid5, "GET", "/v1/storage");
  check("storage: a child cannot read the counter", r.status === 403, String(r.status));
}

// ---------------------------------------------------------------- 25. quotas under concurrent uploads
{
  const v6 = await household();
  const phoneA = await device();
  await call(phoneA, "POST", "/v1/register", { role: "child", name: "فون", pubkey: phoneA.pubkey });
  await call(phoneA, "POST", "/v1/pair/claim", { code: v6.code });
  // Leave room for exactly five more photos, then fire ten at once from two phones.
  const now = Date.now();
  for (let i = 0; i < 55; i++) {
    db.prepare("INSERT INTO photos (id, household_id, device_id, kind, bytes_b64, size, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)")
      .run(`pre-${i}`, v6.householdId, phoneA.id, "back", "AAAA", 4, now);
  }
  // One household has one child, so the burst comes from that one phone: the race is about
  // simultaneous requests, not about how many devices exist.
  const burst = await Promise.all(
    Array.from({ length: 10 }, (_, i) => putPhoto(phoneA, new Uint8Array([1, 2, 3, i]))),
  );
  const accepted = burst.filter((x) => x.status === 201).length;
  const refused = burst.filter((x) => x.status === 413 && x.body && x.body.error === "photo_quota_exceeded");
  const stored = rowsOf("SELECT id FROM photos WHERE household_id = ?", v6.householdId).length;
  check("quota: ten simultaneous uploads cannot cross the 60-photo ceiling", accepted === 5 && stored === 60, `accepted=${accepted} stored=${stored}`);
  check("quota: every refusal names the reason, the limit and the usage", refused.length === 5 && refused.every((x) => x.body.reason === "count" && x.body.limit === 60 && x.body.used === 60), JSON.stringify(refused.map((x) => x.body)));

  // The byte ceiling under the same kind of race: room for two more 1000-byte photos only.
  const v7 = await household();
  const phoneC = await device();
  await call(phoneC, "POST", "/v1/register", { role: "child", name: "فون", pubkey: phoneC.pubkey });
  await call(phoneC, "POST", "/v1/pair/claim", { code: v7.code });
  db.prepare("INSERT INTO photos (id, household_id, device_id, kind, bytes_b64, size, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)")
    .run("fill-bytes", v7.householdId, phoneC.id, "back", "AAAA", 16 * 1024 * 1024 - 2000, now);
  const burst2 = await Promise.all(Array.from({ length: 5 }, () => putPhoto(phoneC, new Uint8Array(1000))));
  const accepted2 = burst2.filter((x) => x.status === 201).length;
  const total = rowsOf("SELECT COALESCE(SUM(size), 0) AS b FROM photos WHERE household_id = ?", v7.householdId)[0].b;
  check("quota: simultaneous uploads cannot cross the 16 MB ceiling", accepted2 === 2 && total <= 16 * 1024 * 1024, `accepted=${accepted2} total=${total}`);
  check("quota: the byte refusal names bytes, not count", burst2.filter((x) => x.status === 413).every((x) => x.body.reason === "bytes"), JSON.stringify(burst2.filter((x) => x.status === 413).map((x) => x.body)));
}

// ---------------------------------------------------------------- 26. the counter never shows another household
{
  const v8 = await household();
  const kidA = await device();
  await call(kidA, "POST", "/v1/register", { role: "child", name: "أ", pubkey: kidA.pubkey });
  await call(kidA, "POST", "/v1/pair/claim", { code: v8.code });
  await putPhoto(kidA, new Uint8Array([5, 5, 5]));
  await call(kidA, "POST", "/v1/event", { type: "location", lat: 1, lon: 2, ts: Date.now() });

  const v9 = await household();
  const mine = await call(v9.parent, "GET", "/v1/storage");
  check("storage: a fresh household sees zero photos and zero events, not the other household's", mine.status === 200 && mine.body.photos.count === 0 && mine.body.tables.events === 0 && mine.body.tables.locations === 0, JSON.stringify(mine.body.tables));
  check("storage: the household id it reports is its own", mine.body.household_id === v9.householdId, String(mine.body.household_id));
  const theirs = await call(v8.parent, "GET", "/v1/storage");
  check("storage: the household that does have data sees exactly its own", theirs.body.photos.count === 1 && theirs.body.tables.events >= 1, JSON.stringify(theirs.body.photos));
}

// ---------------------------------------------------------------- 27. health actually touches the database
{
  const res = await worker.fetch(new Request("https://relay.test/health"), env, {});
  const body = await res.json();
  check("health: answers 200 and reports the database as reachable", res.status === 200 && body.ok === true && body.db === "ok", JSON.stringify(body));

  const broken = { DB: { prepare() { throw new Error("no such table"); } } };
  const res2 = await worker.fetch(new Request("https://relay.test/health"), broken, {});
  const body2 = await res2.json();
  check("health: a broken database is reported as 503, not a cheerful 200", res2.status === 503 && body2.ok === false && body2.db === "error", JSON.stringify(body2));
}

// ---------------------------------------------------------------- 24. lazy retention: no cron at all
{
  const sweepRows = () => rowsOf("SELECT id FROM retention_runs WHERE table_name <> '__sweep__'").length;
  const markerRows = () => rowsOf("SELECT id FROM retention_runs WHERE table_name = '__sweep__'").length;
  // One plain request, with a ctx that captures whatever the Worker hands to waitUntil.
  const requestAndSweep = async () => {
    const pending = [];
    const ctx = { waitUntil: (p) => pending.push(Promise.resolve(p)) };
    const res = await worker.fetch(new Request("https://relay.test/health"), env, ctx);
    await Promise.all(pending);
    return res;
  };

  db.exec("DELETE FROM retention_runs");
  const res = await requestAndSweep();
  check(
    "lazy: a request with no previous sweep runs it, and the response is still a healthy 200",
    res.status === 200 && sweepRows() === 6 && markerRows() === 1,
    `status=${res.status} runs=${sweepRows()} markers=${markerRows()}`,
  );

  const afterFirst = sweepRows();
  await requestAndSweep();
  await requestAndSweep();
  check(
    "lazy: two more requests inside the same 24h do not sweep again",
    sweepRows() === afterFirst,
    `runs=${sweepRows()} expected=${afterFirst}`,
  );

  // Move the clock past the window: every recorded run is 25 hours old, and the claim belongs to the
  // previous window, exactly as it would if a day had really gone by.
  db.exec(`UPDATE retention_runs SET ran_at = ran_at - ${25 * 60 * 60 * 1000}`);
  db.exec("UPDATE retention_runs SET id = 'sweep:previous-window' WHERE table_name = '__sweep__'");
  await requestAndSweep();
  check(
    "lazy: once 24h have passed, the next request sweeps again",
    sweepRows() === afterFirst + 6,
    `runs=${sweepRows()} expected=${afterFirst + 6}`,
  );

  db.exec("DELETE FROM retention_runs");
  const pending = [];
  const ctx = { waitUntil: (p) => pending.push(Promise.resolve(p)) };
  await Promise.all(Array.from({ length: 5 }, () => worker.fetch(new Request("https://relay.test/health"), env, ctx)));
  await Promise.all(pending);
  check(
    "lazy: five concurrent requests sweep once, not five times",
    sweepRows() === 6 && markerRows() === 1,
    `runs=${sweepRows()} markers=${markerRows()}`,
  );
}

// ---------------------------------------------------------------- 25. compat with the old parent app
// The parent app was built against the previous relay and cannot be rebuilt. These checks pin the
// exact shapes it reads: 201 from pair/start, {revoked:<id>} from revoke, the old command body with
// no device id, and household.devices[].
{
  const ch = await household();
  const parent = ch.parent;
  const start = await call(parent, "POST", "/v1/pair/start", {});
  check(
    "compat: pair/start answers 201 with code, expires_at in seconds and ttl_seconds",
    start.status === 201 &&
      /^[A-Z0-9]{8}$/.test(start.body.code || "") &&
      typeof start.body.expires_at === "number" &&
      start.body.expires_at > 1e9 && start.body.expires_at < 1e10 &&
      start.body.ttl_seconds === 600,
    JSON.stringify(start.body),
  );
  const startCode = start.body.code;
  const kid = await device();
  await call(kid, "POST", "/v1/register", { role: "child", name: "طفل", pubkey: kid.pubkey });
  const claimed = await call(kid, "POST", "/v1/pair/claim", { code: startCode });
  check("compat: a child claims the code from pair/start", claimed.status === 200 && claimed.body.household_id === ch.householdId, JSON.stringify(claimed.body));

  const oldCmd = await call(parent, "POST", "/v1/command", { type: "photo_back", payload: {} });
  check(
    "compat: command with the old body (no device_id) answers 201 {id, status:queued, type, payload, expires_at, pushed}",
    oldCmd.status === 201 && oldCmd.body.id && oldCmd.body.status === "queued" &&
      oldCmd.body.type === "photo_back" && typeof oldCmd.body.expires_at === "number" && oldCmd.body.pushed === false,
    JSON.stringify(oldCmd.body),
  );
  const badType = await call(parent, "POST", "/v1/command", { type: "nonsense" });
  check("compat: an unknown command type answers 400 bad_type", badType.status === 400 && badType.body.error === "bad_type", JSON.stringify(badType.body));

  const hh = await call(parent, "GET", "/v1/household");
  const devs = (hh.body && hh.body.devices) || [];
  check(
    "compat: household carries both children[] and the old devices[]",
    hh.status === 200 && Array.isArray(hh.body.children) && Array.isArray(hh.body.devices) &&
      devs.length === 2 && devs.every((d) => typeof d.id === "string" && typeof d.revoked === "boolean" && "last_seen" in d),
    JSON.stringify(hh.body).slice(0, 160),
  );

  const legacyPhoto = await call(parent, "GET", "/v1/photo/abc123");
  check(
    "compat: the old /v1/photo/<id> path still answers 410 photos_are_live_only",
    legacyPhoto.status === 410 && legacyPhoto.body.error === "photos_are_live_only",
    JSON.stringify(legacyPhoto.body),
  );

  const revoked = await call(parent, "POST", "/v1/revoke", { device_id: kid.id });
  check("compat: revoke answers 200 {revoked:<id>}", revoked.status === 200 && revoked.body.revoked === kid.id, JSON.stringify(revoked.body));
  const afterRevoke = await call(kid, "GET", "/v1/command/next");
  check("compat: the revoked child is refused afterwards", afterRevoke.status === 403, String(afterRevoke.status));
  const foreign = await device();
  await call(foreign, "POST", "/v1/register", { role: "parent", name: "بيت تاني", pubkey: foreign.pubkey });
  const cross = await call(foreign, "POST", "/v1/revoke", { device_id: parent.id });
  check("compat: revoking another household's device answers 403 not_same_household", cross.status === 403 && cross.body.error === "not_same_household", JSON.stringify(cross.body));
}

// ---------------------------------------------------------------- 26. two children in one household
// The relay used to refuse a second child (household_full). These checks hold the behaviour that
// replaced it: two children in one household, each with its own data, events and commands.
{
  const hh = await household();
  const parent = hh.parent;
  const kidA = await device();
  const kidB = await device();

  await call(kidA, "POST", "/v1/register", { role: "child", name: "سارة", pubkey: kidA.pubkey });
  const claimA = await call(kidA, "POST", "/v1/pair/claim", { code: hh.code });
  check("two children: the first child claims the code", claimA.status === 200, JSON.stringify(claimA.body));

  const codeB = await call(parent, "POST", "/v1/pair/code", {});
  await call(kidB, "POST", "/v1/register", { role: "child", name: "منى", pubkey: kidB.pubkey });
  const claimB = await call(kidB, "POST", "/v1/pair/claim", { code: codeB.body.code });
  check(
    "two children: a second child claims its own code in the same household",
    claimB.status === 200 && claimB.body.household_id === claimA.body.household_id,
    JSON.stringify(claimB.body),
  );

  const kids = await call(parent, "GET", "/v1/children");
  const listed = (kids.body.children || []).map((c) => c.id).sort();
  check(
    "two children: /v1/children lists both of them",
    kids.status === 200 && listed.length === 2 && listed.includes(kidA.id) && listed.includes(kidB.id),
    JSON.stringify(kids.body).slice(0, 200),
  );

  await call(kidA, "POST", "/v1/event", { type: "status", battery: 50, locked: true, ts: Date.now() });
  await call(kidB, "POST", "/v1/event", { type: "status", battery: 90, locked: false, ts: Date.now() });
  const after = await call(parent, "GET", "/v1/children");
  const rowA = (after.body.children || []).find((c) => c.id === kidA.id);
  const rowB = (after.body.children || []).find((c) => c.id === kidB.id);
  check(
    "two children: each child keeps its own battery and lock state",
    !!rowA && !!rowB && rowA.battery === 50 && rowA.locked === true && rowB.battery === 90 && rowB.locked === false,
    JSON.stringify(after.body.children || []).slice(0, 200),
  );

  const ev = await call(parent, "GET", "/v1/events?since=0");
  const statuses = (ev.body.events || []).filter((e) => e.type === "status");
  check(
    "two children: both children's events arrive, each stamped with its own device_id",
    statuses.some((e) => e.device_id === kidA.id) && statuses.some((e) => e.device_id === kidB.id),
    JSON.stringify(statuses.map((e) => e.device_id)).slice(0, 200),
  );

  const cmd = await sendCommand(parent, { device_id: kidB.id, type: "status" });
  check("two children: a command names one child", cmd.status === 201, JSON.stringify(cmd.body));
  const nextA = await call(kidA, "GET", "/v1/command/next");
  const nextB = await call(kidB, "GET", "/v1/command/next");
  check(
    "two children: only the targeted child receives the command",
    nextB.status === 200 && nextB.body && nextB.body.command && nextB.body.command.type === "status" &&
      (nextA.status === 204 || !nextA.body || !nextA.body.command),
    JSON.stringify({ a: nextA.status, b: nextB.status }).slice(0, 120),
  );

  const hhInfo = await call(parent, "GET", "/v1/household");
  const hhIds = (hhInfo.body.children || []).map((c) => c.id).sort();
  check(
    "two children: /v1/household lists both",
    hhInfo.status === 200 && hhIds.length === 2 && hhIds.includes(kidA.id) && hhIds.includes(kidB.id),
    JSON.stringify(hhInfo.body).slice(0, 200),
  );
}

// ---------------------------------------------------------------- 27. profile pictures
// Avatars are not photos: separate table, separate route, no quota, no retention. These checks hold
// the rules that matter — the size ceiling, JPEG only, one row per device (so a replacement frees
// the old bytes), a 304 when the app already has that picture, and a household that cannot touch
// another household's pictures.
async function putAvatar(dev, bytes, target) {
  const path = "/v1/avatar";
  const ts = Math.floor(Date.now() / 1000);
  const nonce = b64u(crypto.getRandomValues(new Uint8Array(12)));
  const msg = `PUT\n${path}\n${await sha256Hex(bytes)}\n${ts}\n${nonce}`;
  const sig = b64u(await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, dev.kp.privateKey, enc.encode(msg)));
  const headers = {
    "x-amaan-device": dev.id,
    "x-amaan-ts": String(ts),
    "x-amaan-nonce": nonce,
    "x-amaan-sig": sig,
    "content-type": "image/jpeg",
  };
  if (target) headers["x-amaan-target"] = target;
  const res = await worker.fetch(new Request("https://relay.test" + path, { method: "PUT", headers, body: bytes }), env, {});
  const text = await res.text();
  let body = null;
  try { body = text ? JSON.parse(text) : null; } catch (e) { body = text; }
  return { status: res.status, body };
}
function jpegBytes(n, seed = 1) {
  const out = new Uint8Array(n);
  out[0] = 0xff;
  out[1] = 0xd8;
  for (let i = 2; i < n; i++) out[i] = (i * 31 + seed) & 0xff;
  return out;
}

{
  const hh = await household();
  const parent = hh.parent;
  const kidA = await device();
  const kidB = await device();
  await call(kidA, "POST", "/v1/register", { role: "child", name: "سارة", pubkey: kidA.pubkey });
  await call(kidA, "POST", "/v1/pair/claim", { code: hh.code });
  const codeB = await call(parent, "POST", "/v1/pair/code", {});
  await call(kidB, "POST", "/v1/register", { role: "child", name: "منى", pubkey: kidB.pubkey });
  await call(kidB, "POST", "/v1/pair/claim", { code: codeB.body.code });

  const picture = jpegBytes(4096, 7);
  const up = await putAvatar(parent, picture, kidA.id);
  check("avatar: a parent sets a child's picture and gets its hash back",
    up.status === 200 && up.body.ok === true && typeof up.body.hash === "string" && up.body.size === 4096,
    JSON.stringify(up.body));

  const path = "/v1/avatar?device=" + kidA.id;
  const got = await worker.fetch(new Request("https://relay.test" + path, {
    headers: await signedHeaders(parent, "GET", path, new Uint8Array(0)),
  }), env, {});
  const bytes = new Uint8Array(await got.arrayBuffer());
  check("avatar: the parent fetches the same bytes back",
    got.status === 200 && bytes.length === picture.length && bytes.every((b, i) => b === picture[i]),
    `${got.status}/${bytes.length}`);

  const sameHash = await worker.fetch(new Request("https://relay.test" + path + "&hash=" + up.body.hash, {
    headers: await signedHeaders(parent, "GET", path + "&hash=" + up.body.hash, new Uint8Array(0)),
  }), env, {});
  check("avatar: the app that already has this picture gets 304 and no bytes",
    sameHash.status === 304, String(sameHash.status));

  const replaced = await putAvatar(parent, jpegBytes(2048, 99), kidA.id);
  check("avatar: replacing it gives a new hash",
    replaced.status === 200 && replaced.body.hash !== up.body.hash, JSON.stringify(replaced.body));
  const rowCount = db.prepare("SELECT COUNT(*) AS n FROM avatars WHERE device_id = ?").get(kidA.id);
  check("avatar: a replacement leaves one row, so the old bytes are gone",
    rowCount && rowCount.n === 1, JSON.stringify(rowCount));

  const big = new Uint8Array(150 * 1024 + 1);
  big[0] = 0xff; big[1] = 0xd8;
  const tooBig = await putAvatar(parent, big, kidA.id);
  check("avatar: anything over 150 KB is refused with 413",
    tooBig.status === 413 && tooBig.body.error === "avatar_too_large", JSON.stringify(tooBig.body));

  const notJpeg = await putAvatar(parent, new Uint8Array([1, 2, 3, 4]), kidA.id);
  check("avatar: a body that is not a JPEG is refused",
    notJpeg.status === 400 && notJpeg.body.error === "bad_image", JSON.stringify(notJpeg.body));

  const kids = await call(parent, "GET", "/v1/children");
  const row = (kids.body.children || []).find((c) => c.id === kidA.id);
  check("avatar: /v1/children carries the picture hash so the app knows when to refetch",
    !!row && row.avatar_hash === replaced.body.hash, JSON.stringify(row || {}).slice(0, 160));

  const sibling = await putAvatar(kidB, jpegBytes(1024, 3), kidA.id);
  check("avatar: a child cannot change a sibling's picture",
    sibling.status === 403 && sibling.body.error === "parent_only", JSON.stringify(sibling.body));

  const own = await putAvatar(kidB, jpegBytes(1024, 5));
  check("avatar: a child can still set its own picture", own.status === 200, JSON.stringify(own.body));

  const otherHh = await household();
  const stranger = await putAvatar(otherHh.parent, jpegBytes(1024, 9), kidA.id);
  check("avatar: another household cannot touch this child's picture",
    stranger.status === 403 && stranger.body.error === "not_your_device", JSON.stringify(stranger.body));

  await call(parent, "GET", "/v1/protection");
  const protectionBefore = db.prepare("SELECT COUNT(*) AS n FROM protection_events WHERE device_id = ?").get(kidA.id);
  check("device deletion: protection history exists before deletion", protectionBefore.n > 0, String(protectionBefore.n));
  const deleted = await call(parent, "DELETE", "/v1/device", { device_id: kidA.id });
  const goneRow = db.prepare("SELECT COUNT(*) AS n FROM avatars WHERE device_id = ?").get(kidA.id);
  const goneProtection = db.prepare("SELECT COUNT(*) AS n FROM protection_events WHERE device_id = ?").get(kidA.id);
  check("avatar: deleting the device removes its picture too",
    deleted.status === 200 && goneRow && goneRow.n === 0, JSON.stringify(goneRow));
  check("device deletion: protection history is erased with the device",
    goneProtection && goneProtection.n === 0, JSON.stringify(goneProtection));
}

// --------------------------------------------- 28. deleting an account leaves nothing behind
// The rule the product promised: deleting the account erases the household, in one event, with no
// row of any kind left. This walks every table that can hold a household's data, so a table added
// later without a delete statement shows up here as a failure rather than as a leak in production.
{
  const hh = await household();
  const kid = await device();
  await call(kid, "POST", "/v1/register", { role: "child", name: "طفل الحذف", pubkey: kid.pubkey });
  await call(kid, "POST", "/v1/pair/claim", { code: hh.code });
  await call(kid, "POST", "/v1/event", { type: "status", battery: 44, locked: false, ts: Date.now() });
  await call(kid, "POST", "/v1/event", { type: "location", lat: 30.1, lon: 31.2, accuracy: 5, ts: Date.now() });
  await putPhoto(kid, jpegBytes(2048, 41));
  await sendCommand(hh.parent, { device_id: kid.id, type: "lock" });
  await putAvatar(hh.parent, jpegBytes(2048, 42), kid.id);
  await putAvatar(hh.parent, jpegBytes(2048, 43));
  await call(hh.parent, "GET", "/v1/protection");

  const hhId = hh.householdId;
  const one = (sql, arg) => (db.prepare(sql).get(arg) || {}).n || 0;
  check("account: the household has avatars before deletion",
    one("SELECT COUNT(*) AS n FROM avatars WHERE household_id = ?", hhId) === 2,
    String(one("SELECT COUNT(*) AS n FROM avatars WHERE household_id = ?", hhId)));
  check("account: the household has photos and events before deletion",
    one("SELECT COUNT(*) AS n FROM photos WHERE household_id = ?", hhId) > 0 &&
      one("SELECT COUNT(*) AS n FROM events WHERE household_id = ?", hhId) > 0,
    "no data to delete");

  // Isolate the expiry assertion from earlier pending commands in this same household.
  db.prepare("UPDATE commands SET acked_at = ?, status = 'executed' WHERE device_id = ? AND acked_at IS NULL")
    .run(Date.now(), kid.id);
  const stale = await sendCommand(hh.parent, { device_id: kid.id, type: "location" });
  db.prepare("UPDATE commands SET created_at = ? WHERE id = ?").run(Date.now() - 25 * 60 * 60 * 1000, stale.body.id);
  const staleNext = await call(kid, "GET", "/v1/command/next");
  const staleRow = db.prepare("SELECT status, acked_at FROM commands WHERE id = ?").get(stale.body.id);
  check("commands: a stale action is never delivered after reconnect",
    staleNext.status === 204 && staleRow.status === "expired" && staleRow.acked_at != null,
    JSON.stringify({ status: staleNext.status, row: staleRow }));

  const del = await call(hh.parent, "DELETE", "/v1/account", {});
  check("account: deletion succeeds", del.status === 200, `${del.status} ${JSON.stringify(del.body)}`);

  const byHousehold = ["avatars", "protection_events", "photos", "events", "commands", "locations", "device_status",
    "safe_zones", "pair_codes", "device_bindings", "audit_log"];
  for (const table of byHousehold) {
    const n = one(`SELECT COUNT(*) AS n FROM ${table} WHERE household_id = ?`, hhId);
    check(`account: no ${table} row is left`, n === 0, `${n} row(s) left`);
  }
  const byDevice = ["device_keys", "nonces", "rate_limits", "avatars"];
  for (const table of byDevice) {
    for (const dev of [hh.parent, kid]) {
      const n = one(`SELECT COUNT(*) AS n FROM ${table} WHERE device_id = ?`, dev.id);
      check(`account: no ${table} row is left for a deleted device`, n === 0, `${n} row(s) left`);
    }
  }
  check("account: the household row itself is gone", one("SELECT COUNT(*) AS n FROM households WHERE id = ?", hhId) === 0, "household row left");
  check("account: no device row is left", one("SELECT COUNT(*) AS n FROM devices WHERE household_id = ?", hhId) === 0, "device row left");
}

// ------------------------------------------- 29. who is allowed to revoke a device
// Same household is not the same as permission: the monitored phone holds a valid key of its own,
// and it must not be able to take the parent's device (and with it the whole household) offline.
{
  const hh = await household();
  const kid = await device();
  const sibling = await device();
  await call(kid, "POST", "/v1/register", { role: "child", name: "طفل", pubkey: kid.pubkey });
  await call(kid, "POST", "/v1/pair/claim", { code: hh.code });
  await call(sibling, "POST", "/v1/register", { role: "child", name: "طفل ٢", pubkey: sibling.pubkey });
  const secondCode = (await call(hh.parent, "POST", "/v1/pair/code", {})).body.code;
  await call(sibling, "POST", "/v1/pair/claim", { code: secondCode });

  const attack = await call(kid, "POST", "/v1/revoke", { device_id: hh.parent.id });
  const parentRow = db.prepare("SELECT revoked_at FROM devices WHERE id = ?").get(hh.parent.id);
  check("revoke: a child cannot revoke the parent device",
    attack.status === 403 && !parentRow.revoked_at,
    `${attack.status} ${JSON.stringify(attack.body)} revoked=${parentRow.revoked_at}`);
  const stillWorks = await call(hh.parent, "GET", "/v1/children");
  check("revoke: the parent keeps working after a refused revoke", stillWorks.status === 200, String(stillWorks.status));

  const onSibling = await call(kid, "POST", "/v1/revoke", { device_id: sibling.id });
  check("revoke: a child cannot revoke another child",
    onSibling.status === 403, `${onSibling.status} ${JSON.stringify(onSibling.body)}`);

  const byParent = await call(hh.parent, "POST", "/v1/revoke", { device_id: sibling.id });
  check("revoke: a parent still revokes its own child",
    byParent.status === 200 && byParent.body.revoked === sibling.id, JSON.stringify(byParent.body));

  const self = await call(hh.parent, "POST", "/v1/revoke", {});
  check("revoke: a device still revokes itself, which the reset path needs",
    self.status === 200 && self.body.revoked === hh.parent.id, JSON.stringify(self.body));
}

// ------------------------- 30. the tables the deployed worker writes exist with the right columns
// The published bundle inserts into these three tables; a schema that lacks them fails on the first
// blocked app or the first relink, in production, with no test to catch it.
{
  const columns = (table) => db.prepare(`PRAGMA table_info(${table})`).all().map((c) => c.name);
  const expected = {
    device_apps: ["device_id", "household_id", "package", "label", "updated_at"],
    command_states: ["command_id", "household_id", "device_id", "issued_by", "type", "package",
      "label", "until", "state", "reason", "created_at", "updated_at"],
    relink_requests: ["id", "household_id", "old_device_id", "new_device_id", "requested_by",
      "code", "status", "same_key", "created_at", "expires_at", "claimed_at", "decided_at"],
  };
  for (const [table, want] of Object.entries(expected)) {
    const have = columns(table);
    check(`schema: ${table} has the columns the deployed worker writes`,
      want.every((c) => have.includes(c)), JSON.stringify({ want, have }));
  }
  // The exact insert shapes, so a renamed or retyped column fails here rather than at runtime.
  const now = Date.now();
  db.prepare("INSERT INTO device_apps (device_id, household_id, package, label, updated_at) VALUES (?, ?, ?, ?, ?)")
    .run("d-apps", "h-apps", "com.example.app", "Example", now);
  db.prepare("INSERT INTO command_states (command_id, household_id, device_id, issued_by, type, package, label, until, state, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'pending', ?, ?)")
    .run("c-apps", "h-apps", "d-apps", "p-apps", "block_app", "com.example.app", "Example", now + 60000, now, now);
  db.prepare("INSERT INTO relink_requests (id, household_id, old_device_id, requested_by, created_at, expires_at, status, code) VALUES (?, ?, ?, ?, ?, ?, 'waiting', ?)")
    .run("r-apps", "h-apps", "d-old", "p-apps", now, now + 600000, "ABCD2345");
  check("schema: a block command and a relink request can be written",
    db.prepare("SELECT state FROM command_states WHERE command_id = ?").get("c-apps").state === "pending" &&
    db.prepare("SELECT code FROM relink_requests WHERE id = ?").get("r-apps").code === "ABCD2345");
}

// ------------------------- 31. the block-command pipeline: signed command -> state -> read back
{
  const hh = await household();
  const kid = await device();
  await call(kid, "POST", "/v1/register", { role: "child", name: "طفل الحجب", pubkey: kid.pubkey });
  await call(kid, "POST", "/v1/pair/claim", { code: hh.code });

  const unsigned = await call(hh.parent, "POST", "/v1/command", { device_id: kid.id, type: "block", payload: { package: "com.x" } });
  check("commands: an unsigned command is refused",
    unsigned.status === 400 && unsigned.body.error === "unsigned_command", JSON.stringify(unsigned.body));

  const wrongAud = await call(hh.parent, "POST", "/v1/command", {
    device_id: kid.id, type: "block", payload: { package: "com.x" },
    client_id: crypto.randomUUID(), exp: Date.now() + 60000, aud: "other.host", sig: "x",
  });
  check("commands: a command signed for another relay is refused",
    wrongAud.status === 400 && wrongAud.body.error === "wrong_audience", JSON.stringify(wrongAud.body));

  const tooLong = await call(hh.parent, "POST", "/v1/command", {
    device_id: kid.id, type: "block", payload: { package: "com.x" },
    client_id: crypto.randomUUID(), exp: Date.now() + 60 * 60 * 1000, aud: "relay.test", sig: "x",
  });
  check("commands: a signature that outlives the window is refused",
    tooLong.status === 400 && tooLong.body.error === "ttl_too_long", JSON.stringify(tooLong.body));

  const expired = await call(hh.parent, "POST", "/v1/command", {
    device_id: kid.id, type: "block", payload: { package: "com.x" },
    client_id: crypto.randomUUID(), exp: Date.now() - 1000, aud: "relay.test", sig: "x",
  });
  check("commands: an expired signature is refused",
    expired.status === 409 && expired.body.error === "expired_command", JSON.stringify(expired.body));

  const clientId = crypto.randomUUID();
  const first = await call(hh.parent, "POST", "/v1/command", {
    device_id: kid.id, type: "block", payload: { package: "com.example.game", label: "لعبة", until: Date.now() + 3600000 },
    client_id: clientId, exp: Date.now() + 60000, aud: "relay.test", sig: b64u(crypto.getRandomValues(new Uint8Array(64))),
  });
  check("commands: a signed block is queued", first.status === 201 && !!first.body.id, JSON.stringify(first.body));
  const again = await call(hh.parent, "POST", "/v1/command", {
    device_id: kid.id, type: "block", payload: { package: "com.example.game" },
    client_id: clientId, exp: Date.now() + 60000, aud: "relay.test", sig: "x",
  });
  check("commands: the same client id twice is a duplicate, not a second command",
    again.status === 409 && again.body.error === "duplicate_command" && again.body.id === first.body.id,
    JSON.stringify(again.body));

  const pending = db.prepare("SELECT state, package, label FROM command_states WHERE command_id = ?").get(first.body.id);
  check("commands: a block starts as pending with the package it names",
    !!pending && pending.state === "pending" && pending.package === "com.example.game", JSON.stringify(pending));

  const listed = await call(hh.parent, "GET", `/v1/commands?device_id=${kid.id}`);
  check("commands: the parent reads the block back",
    listed.status === 200 && listed.body.commands.length === 1 && listed.body.commands[0].id === first.body.id &&
      listed.body.commands[0].state === "pending" && listed.body.commands[0].package === "com.example.game",
    JSON.stringify(listed.body));

  const badState = await call(kid, "POST", "/v1/command/state", { id: first.body.id, state: "exploded" });
  check("commands: an unknown state is refused", badState.status === 400 && badState.body.error === "bad_state", JSON.stringify(badState.body));

  const otherChild = await device();
  await call(otherChild, "POST", "/v1/register", { role: "child", name: "طفل تاني", pubkey: otherChild.pubkey });
  const siblingCode = (await call(hh.parent, "POST", "/v1/pair/code", {})).body.code;
  await call(otherChild, "POST", "/v1/pair/claim", { code: siblingCode });
  const foreign = await call(otherChild, "POST", "/v1/command/state", { id: first.body.id, state: "active" });
  check("commands: another device cannot move this command", foreign.status === 200 && foreign.body.changed === 0, JSON.stringify(foreign.body));

  const active = await call(kid, "POST", "/v1/command/state", { id: first.body.id, state: "active", reason: "حجب فعلي" });
  check("commands: the child moves its own command to active", active.status === 200 && active.body.changed === 1, JSON.stringify(active.body));
  const applied = db.prepare("SELECT state, applied_at, reason FROM command_states WHERE command_id = ?").get(first.body.id);
  check("commands: active stamps applied_at once", applied.state === "active" && applied.applied_at > 0 && applied.reason === "حجب فعلي", JSON.stringify(applied));

  const onlyActive = await call(hh.parent, "GET", `/v1/commands?device_id=${kid.id}&state=active`);
  check("commands: the state filter works",
    onlyActive.status === 200 && onlyActive.body.commands.length === 1 && onlyActive.body.commands[0].applied_at > 0,
    JSON.stringify(onlyActive.body));

  const stranger = await device();
  await call(stranger, "POST", "/v1/register", { role: "parent", name: "غريب", pubkey: stranger.pubkey });
  const peek = await call(stranger, "GET", `/v1/commands?device_id=${kid.id}`);
  check("commands: another household cannot read them", peek.status === 403 && peek.body.error === "not_your_device", JSON.stringify(peek.body));

  // The app list is written by /v1/apps in the next stage; the guard is checked directly here.
  db.prepare("INSERT INTO device_apps (device_id, household_id, package, label, updated_at) VALUES (?, ?, ?, ?, ?)")
    .run(kid.id, hh.householdId, "com.allowed.one", "مسموح", Date.now());
  const unknownPkg = await sendCommand(hh.parent, { device_id: kid.id, type: "block", payload: { package: "com.not.listed" } });
  check("commands: a block for a package this phone never listed is refused",
    unknownPkg.status === 409 && unknownPkg.body.error === "unknown_package", JSON.stringify(unknownPkg.body));
  const knownPkg = await sendCommand(hh.parent, { device_id: kid.id, type: "block", payload: { package: "com.allowed.one" } });
  check("commands: a listed package is accepted", knownPkg.status === 201, JSON.stringify(knownPkg.body));
}

// ------------------------------------- 32. the installed-app list: replace, dedupe, and the ceiling
{
  const hh = await household();
  const kid = await device();
  await call(kid, "POST", "/v1/register", { role: "child", name: "طفل التطبيقات", pubkey: kid.pubkey });
  await call(kid, "POST", "/v1/pair/claim", { code: hh.code });

  const byParent = await call(hh.parent, "POST", "/v1/apps", { apps: [{ package: "com.x", label: "X" }] });
  check("apps: only the child uploads its own list", byParent.status === 403 && byParent.body.error === "child_only", JSON.stringify(byParent.body));

  const notArray = await call(kid, "POST", "/v1/apps", { apps: "com.x" });
  check("apps: a body that is not a list is refused", notArray.status === 400 && notArray.body.error === "bad_request", JSON.stringify(notArray.body));

  const tooMany = await call(kid, "POST", "/v1/apps", {
    apps: Array.from({ length: 501 }, (_, i) => ({ package: "com.p" + i, label: "P" + i })),
  });
  check("apps: the 500 ceiling holds", tooMany.status === 413 && tooMany.body.error === "too_many_apps" && tooMany.body.max === 500, JSON.stringify(tooMany.body));

  const first = await call(kid, "POST", "/v1/apps", {
    apps: [
      { package: "com.zebra", label: "Zebra" },
      { package: "com.alpha", label: "Alpha" },
      { package: "com.alpha", label: "Alpha again" },
      { package: "   ", label: "blank" },
      { package: "com.nolabel" },
    ],
  });
  check("apps: duplicates and blanks are dropped, the label falls back to the package",
    first.status === 200 && first.body.count === 3, JSON.stringify(first.body));

  const read = await call(hh.parent, "GET", `/v1/apps?device_id=${kid.id}`);
  check("apps: the parent reads them sorted by label",
    read.status === 200 && read.body.apps.map((a) => a.package).join(",") === "com.alpha,com.nolabel,com.zebra",
    JSON.stringify(read.body));
  check("apps: every row carries package, label and updated_at",
    read.body.apps.every((a) => typeof a.package === "string" && typeof a.label === "string" && a.updated_at > 0),
    JSON.stringify(read.body.apps[0]));

  const replaced = await call(kid, "POST", "/v1/apps", { apps: [{ package: "com.only", label: "Only" }] });
  const after = await call(hh.parent, "GET", `/v1/apps?device_id=${kid.id}`);
  check("apps: an upload replaces the whole list, it does not merge",
    replaced.body.count === 1 && after.body.apps.length === 1 && after.body.apps[0].package === "com.only",
    JSON.stringify(after.body));

  const noId = await call(hh.parent, "GET", "/v1/apps");
  check("apps: reading without a device id is a bad request", noId.status === 400 && noId.body.error === "bad_request", JSON.stringify(noId.body));

  const stranger = await device();
  await call(stranger, "POST", "/v1/register", { role: "parent", name: "غريب", pubkey: stranger.pubkey });
  const peek = await call(stranger, "GET", `/v1/apps?device_id=${kid.id}`);
  check("apps: another household cannot read the list", peek.status === 403 && peek.body.error === "not_your_device", JSON.stringify(peek.body));

  const byChild = await call(kid, "GET", `/v1/apps?device_id=${kid.id}`);
  check("apps: a child cannot read lists", byChild.status === 403 && byChild.body.error === "parent_only", JSON.stringify(byChild.body));

  // The list is what makes a block possible: the package just uploaded is now accepted.
  const block = await sendCommand(hh.parent, { device_id: kid.id, type: "block", payload: { package: "com.only" } });
  check("apps: a package from the list can be blocked", block.status === 201, JSON.stringify(block.body));
}

// ------------------- 33. deletion reaches every table, discovered from the schema itself
// The lists in deleteDevice/deleteAccount are hand-written, and every table added since they were
// written was missed once (device_apps, command_states, protection_events, relink_requests). So the
// test does not trust a list: it asks SQLite which tables carry a device_id or a household_id and
// requires every one of them to be empty afterwards.
{
  const allTables = db.prepare("SELECT name FROM sqlite_master WHERE type='table'").all().map((r) => r.name);
  const tablesWith = (col) => allTables.filter((t) => db.prepare(`PRAGMA table_info(${t})`).all().some((c) => c.name === col));

  const deviceTables = tablesWith("device_id");
  const householdTables = tablesWith("household_id");
  check("deletion: the schema exposes tables to check", deviceTables.length >= 12 && householdTables.length >= 8,
    JSON.stringify({ deviceTables, householdTables }));

  // --- deleting one device
  const hh = await household();
  const kid = await device();
  await call(kid, "POST", "/v1/register", { role: "child", name: "طفل الحذف الشامل", pubkey: kid.pubkey });
  await call(kid, "POST", "/v1/pair/claim", { code: hh.code });
  await call(kid, "POST", "/v1/event", { type: "status", battery: 30, ts: Date.now() });
  await call(kid, "POST", "/v1/apps", { apps: [{ package: "com.del.one", label: "واحد" }] });
  const blockCmd = await sendCommand(hh.parent, { device_id: kid.id, type: "block", payload: { package: "com.del.one" } });
  await call(kid, "POST", "/v1/command/state", { id: blockCmd.body.id, state: "active" });
  await call(hh.parent, "GET", "/v1/protection");
  const before = deviceTables.map((t) => db.prepare(`SELECT COUNT(*) AS n FROM ${t} WHERE device_id = ?`).get(kid.id).n)
    .reduce((a, b) => a + b, 0);
  check("deletion: the device has rows to erase before the delete", before > 5, String(before));

  const del = await call(hh.parent, "DELETE", "/v1/device", { device_id: kid.id });
  check("deletion: the device delete succeeds", del.status === 200, JSON.stringify(del.body));
  const leftOnDevice = deviceTables
    .map((t) => ({ table: t, rows: db.prepare(`SELECT COUNT(*) AS n FROM ${t} WHERE device_id = ?`).get(kid.id).n }))
    .filter((x) => x.rows > 0);
  check("deletion: no row survives in any table that carries a device_id", leftOnDevice.length === 0, JSON.stringify(leftOnDevice));

  // --- deleting the whole account
  const hh2 = await household();
  const kid2 = await device();
  await call(kid2, "POST", "/v1/register", { role: "child", name: "طفل الحساب", pubkey: kid2.pubkey });
  await call(kid2, "POST", "/v1/pair/claim", { code: hh2.code });
  await call(kid2, "POST", "/v1/event", { type: "location", lat: 30, lon: 31, ts: Date.now() });
  await call(kid2, "POST", "/v1/apps", { apps: [{ package: "com.del.two", label: "اتنين" }] });
  const block2 = await sendCommand(hh2.parent, { device_id: kid2.id, type: "block", payload: { package: "com.del.two" } });
  await call(kid2, "POST", "/v1/command/state", { id: block2.body.id, state: "active" });
  await call(hh2.parent, "GET", "/v1/protection");
  const hhId = hh2.householdId;
  const ids = [hh2.parent.id, kid2.id];

  const gone = await call(hh2.parent, "DELETE", "/v1/account", {});
  check("deletion: the account delete succeeds", gone.status === 200, JSON.stringify(gone.body));
  const leftByHousehold = householdTables
    .map((t) => ({ table: t, rows: db.prepare(`SELECT COUNT(*) AS n FROM ${t} WHERE household_id = ?`).get(hhId).n }))
    .filter((x) => x.rows > 0);
  check("deletion: no row survives in any table that carries this household_id", leftByHousehold.length === 0, JSON.stringify(leftByHousehold));
  const leftByDevice = deviceTables
    .map((t) => ({ table: t, rows: ids.reduce((sum, id) => sum + db.prepare(`SELECT COUNT(*) AS n FROM ${t} WHERE device_id = ?`).get(id).n, 0) }))
    .filter((x) => x.rows > 0);
  check("deletion: no row survives for either device of the deleted household", leftByDevice.length === 0, JSON.stringify(leftByDevice));
}

// ------------------------------------------- 34. relink: replacing a child's phone
// A parent asks for a code, the new phone presents it, and the new phone stays revoked until a
// parent approves. Approval hands the child's history to the new phone; a rejection removes the
// phone that was waiting and leaves the old one exactly as it was.
{
  const hh = await household();
  const oldPhone = await device();
  await call(oldPhone, "POST", "/v1/register", { role: "child", name: "هاتف قديم", pubkey: oldPhone.pubkey });
  await call(oldPhone, "POST", "/v1/pair/claim", { code: hh.code });

  // History that belongs to the child rather than to the handset.
  await call(oldPhone, "POST", "/v1/apps", { apps: [{ package: "com.relink.one", label: "واحد" }] });
  const blockCmd = await sendCommand(hh.parent, { device_id: oldPhone.id, type: "block", payload: { package: "com.relink.one" } });
  await call(oldPhone, "POST", "/v1/command/state", { id: blockCmd.body.id, state: "active" });
  await call(hh.parent, "GET", "/v1/protection");
  const oldProtection = db.prepare("SELECT COUNT(*) AS n FROM protection_events WHERE device_id = ?").get(oldPhone.id).n;

  // --- the request
  const req = await call(hh.parent, "POST", "/v1/relink/request", { device_id: oldPhone.id });
  check("relink: the parent gets a code", req.status === 201 && /^[A-Z0-9]{8}$/.test(req.body.code || ""), JSON.stringify(req.body));
  const life = req.body.expires_at - Date.now();
  check("relink: the code lives for an hour", life > 59 * 60 * 1000 && life <= 60 * 60 * 1000, String(life));
  check("relink: the code is not in pair_codes",
    db.prepare("SELECT COUNT(*) AS n FROM pair_codes WHERE code = ?").get(req.body.code).n === 0);
  const again = await call(hh.parent, "POST", "/v1/relink/request", { device_id: oldPhone.id });
  check("relink: a second open request is refused", again.status === 409 && again.body.error === "already_relinking", JSON.stringify(again.body));
  const byChild = await call(oldPhone, "POST", "/v1/relink/request", { device_id: oldPhone.id });
  check("relink: a child cannot ask for a relink", byChild.status === 403 && byChild.body.error === "parent_only", JSON.stringify(byChild.body));
  const otherHousehold = await call(hh.parent, "POST", "/v1/relink/request", { device_id: revChild.id });
  check("relink: another household's device is refused", otherHousehold.status === 403 && otherHousehold.body.error === "not_your_device", JSON.stringify(otherHousehold.body));

  // --- the new phone presents the code
  const newPhone = await device();
  await call(newPhone, "POST", "/v1/register", { role: "child", name: "هاتف جديد", pubkey: newPhone.pubkey });
  const claim = await call(newPhone, "POST", "/v1/pair/claim", { code: req.body.code });
  check("relink: the new phone waits for approval",
    claim.status === 200 && claim.body.relink === "awaiting_approval" && claim.body.household_id === hh.householdId,
    JSON.stringify(claim.body));
  const claimedRow = db.prepare("SELECT household_id, revoked_at FROM devices WHERE id = ?").get(newPhone.id);
  check("relink: the claim does not pair the phone", claimedRow.household_id === null, JSON.stringify(claimedRow));
  check("relink: the waiting phone is revoked", claimedRow.revoked_at !== null, JSON.stringify(claimedRow));
  const blocked = await call(newPhone, "GET", "/v1/command/next");
  check("relink: a waiting phone can do nothing", blocked.status === 403 && blocked.body.error === "device_revoked", JSON.stringify(blocked.body));

  // The code is single use: a second phone presenting it is refused, and stays unpaired.
  const thief = await device();
  await call(thief, "POST", "/v1/register", { role: "child", name: "متطفل", pubkey: thief.pubkey });
  const secondClaim = await call(thief, "POST", "/v1/pair/claim", { code: req.body.code });
  check("relink: a claimed code cannot be claimed again", secondClaim.status === 409 && secondClaim.body.error === "code_used", JSON.stringify(secondClaim.body));
  check("relink: the refused phone is not paired",
    db.prepare("SELECT household_id FROM devices WHERE id = ?").get(thief.id).household_id === null);
  // ...and it is not a pairing code either: it never binds a device by itself.
  check("relink: no binding was written for the waiting phone",
    db.prepare("SELECT COUNT(*) AS n FROM device_bindings WHERE device_id = ?").get(newPhone.id).n === 0);

  // --- what the parent sees
  const list = await call(hh.parent, "GET", "/v1/relink");
  check("relink: the parent sees the pending claim",
    list.status === 200 && list.body.relinks.some((x) => x.status === "claimed" && x.device_id === oldPhone.id && x.new_device_name === "هاتف جديد"),
    JSON.stringify(list.body));
  const forOne = await call(hh.parent, "GET", `/v1/relink?device_id=${oldPhone.id}`);
  check("relink: the list filters by device", forOne.status === 200 && forOne.body.relinks.length === 1, JSON.stringify(forOne.body));
  const stranger = await call(revParent, "GET", "/v1/relink");
  check("relink: another household sees none of it",
    stranger.status === 200 && !stranger.body.relinks.some((x) => x.id === req.body.id), JSON.stringify(stranger.body));
  const strangerDecides = await call(revParent, "POST", "/v1/relink/approve", { id: req.body.id });
  check("relink: another household cannot decide", strangerDecides.status === 403 && strangerDecides.body.error === "not_your_device", JSON.stringify(strangerDecides.body));

  // --- a second parent of the same household may decide, not only the one who asked
  const secondParent = await device();
  db.prepare("INSERT INTO devices (id, household_id, role, name, created_at) VALUES (?, ?, 'parent', ?, ?)")
    .run(secondParent.id, hh.householdId, "الأم", Date.now());
  db.prepare("INSERT INTO device_keys (device_id, pubkey, created_at) VALUES (?, ?, ?)")
    .run(secondParent.id, JSON.stringify(secondParent.pubkey), Date.now());
  const approved = await call(secondParent, "POST", "/v1/relink/approve", { id: req.body.id });
  check("relink: the other parent can approve", approved.status === 200 && approved.body.status === "done", JSON.stringify(approved.body));

  // --- the handover
  const newRow = db.prepare("SELECT household_id, role, name, revoked_at FROM devices WHERE id = ?").get(newPhone.id);
  check("relink: the new phone joins the household",
    newRow.household_id === hh.householdId && newRow.role === "child" && newRow.revoked_at === null, JSON.stringify(newRow));
  check("relink: it keeps the child's name", newRow.name === "هاتف قديم", JSON.stringify(newRow));
  check("relink: the old phone is revoked",
    db.prepare("SELECT revoked_at FROM devices WHERE id = ?").get(oldPhone.id).revoked_at !== null);
  check("relink: the app list moved to the new phone",
    db.prepare("SELECT COUNT(*) AS n FROM device_apps WHERE device_id = ?").get(newPhone.id).n === 1 &&
      db.prepare("SELECT COUNT(*) AS n FROM device_apps WHERE device_id = ?").get(oldPhone.id).n === 0);
  check("relink: the block state moved to the new phone",
    db.prepare("SELECT COUNT(*) AS n FROM command_states WHERE device_id = ?").get(newPhone.id).n === 1 &&
      db.prepare("SELECT COUNT(*) AS n FROM command_states WHERE device_id = ?").get(oldPhone.id).n === 0);
  check("relink: the protection history moved to the new phone",
    oldProtection > 0 &&
      db.prepare("SELECT COUNT(*) AS n FROM protection_events WHERE device_id = ?").get(newPhone.id).n === oldProtection &&
      db.prepare("SELECT COUNT(*) AS n FROM protection_events WHERE device_id = ?").get(oldPhone.id).n === 0);
  const live = await call(newPhone, "GET", "/v1/command/next");
  check("relink: the new phone works after approval", live.status === 204 || live.status === 200, String(live.status));
  const kids = await call(hh.parent, "GET", "/v1/children");
  check("relink: the parent sees the new phone and not the old one",
    kids.body.children.some((c) => c.id === newPhone.id) && !kids.body.children.some((c) => c.id === oldPhone.id),
    JSON.stringify(kids.body.children.map((c) => c.id)));
  const decidedAgain = await call(hh.parent, "POST", "/v1/relink/approve", { id: req.body.id });
  check("relink: a decided request cannot be decided twice",
    decidedAgain.status === 404 || (decidedAgain.status === 409 && decidedAgain.body.error === "nothing_to_decide"),
    JSON.stringify(decidedAgain.body));

  // --- rejection removes the phone that was waiting, and nothing else
  const hh2 = await household();
  const old2 = await device();
  await call(old2, "POST", "/v1/register", { role: "child", name: "طفل الرفض", pubkey: old2.pubkey });
  await call(old2, "POST", "/v1/pair/claim", { code: hh2.code });
  await call(old2, "POST", "/v1/apps", { apps: [{ package: "com.relink.two", label: "اتنين" }] });
  const req2 = await call(hh2.parent, "POST", "/v1/relink/request", { device_id: old2.id });
  const new2 = await device();
  await call(new2, "POST", "/v1/register", { role: "child", name: "هاتف مرفوض", pubkey: new2.pubkey });
  await call(new2, "POST", "/v1/pair/claim", { code: req2.body.code });
  const rejected = await call(hh2.parent, "POST", "/v1/relink/reject", { id: req2.body.id });
  check("relink: rejection answers cancelled", rejected.status === 200 && rejected.body.status === "cancelled", JSON.stringify(rejected.body));
  check("relink: rejection removes the waiting phone",
    db.prepare("SELECT COUNT(*) AS n FROM devices WHERE id = ?").get(new2.id).n === 0);
  check("relink: rejection leaves the old phone alone",
    db.prepare("SELECT revoked_at FROM devices WHERE id = ?").get(old2.id).revoked_at === null);
  check("relink: rejection leaves the child's apps where they were",
    db.prepare("SELECT COUNT(*) AS n FROM device_apps WHERE device_id = ?").get(old2.id).n === 1);
  const reRegister = await call(new2, "POST", "/v1/register", { role: "child", name: "بعد الرفض", pubkey: new2.pubkey });
  check("relink: a rejected phone can register cleanly again", reRegister.status === 201, JSON.stringify(reRegister.body));

  // --- cancel works before anyone claims, and an expired code is refused
  const hh3 = await household();
  const old3 = await device();
  await call(old3, "POST", "/v1/register", { role: "child", name: "طفل الإلغاء", pubkey: old3.pubkey });
  await call(old3, "POST", "/v1/pair/claim", { code: hh3.code });
  const req3 = await call(hh3.parent, "POST", "/v1/relink/request", { device_id: old3.id });
  const cancelled = await call(hh3.parent, "POST", "/v1/relink/cancel", { device_id: old3.id });
  check("relink: cancelling an open request succeeds", cancelled.status === 200 && cancelled.body.ok === true, JSON.stringify(cancelled.body));
  const noOpen = await call(hh3.parent, "POST", "/v1/relink/cancel", { device_id: old3.id });
  check("relink: cancelling twice is no_relink", noOpen.status === 404 && noOpen.body.error === "no_relink", JSON.stringify(noOpen.body));
  const req4 = await call(hh3.parent, "POST", "/v1/relink/request", { device_id: old3.id });
  check("relink: a cancelled request can be replaced", req4.status === 201, JSON.stringify(req4.body));
  db.prepare("UPDATE relink_requests SET expires_at = ? WHERE id = ?").run(Date.now() - 1000, req4.body.id);
  const latePhone = await device();
  await call(latePhone, "POST", "/v1/register", { role: "child", name: "متأخر", pubkey: latePhone.pubkey });
  const expired = await call(latePhone, "POST", "/v1/pair/claim", { code: req4.body.code });
  check("relink: an expired code is refused", expired.status === 410 && expired.body.error === "code_expired", JSON.stringify(expired.body));
  check("relink: an expired code leaves the phone unpaired",
    db.prepare("SELECT household_id FROM devices WHERE id = ?").get(latePhone.id).household_id === null);

  // --- a reinstalled phone that kept its key needs no approval
  const hh4 = await household();
  const old4 = await device();
  await call(old4, "POST", "/v1/register", { role: "child", name: "طفل نفس المفتاح", pubkey: old4.pubkey });
  await call(old4, "POST", "/v1/pair/claim", { code: hh4.code });
  const req5 = await call(hh4.parent, "POST", "/v1/relink/request", { device_id: old4.id });
  const sameKeyPhone = { id: crypto.randomUUID(), kp: old4.kp, pubkey: old4.pubkey };
  await call(sameKeyPhone, "POST", "/v1/register", { role: "child", name: "نفس الجهاز", pubkey: sameKeyPhone.pubkey });
  const sameKeyClaim = await call(sameKeyPhone, "POST", "/v1/pair/claim", { code: req5.body.code });
  check("relink: the same key finishes without approval",
    sameKeyClaim.status === 200 && sameKeyClaim.body.relink === "done", JSON.stringify(sameKeyClaim.body));
  check("relink: the same-key phone is live",
    db.prepare("SELECT household_id, revoked_at FROM devices WHERE id = ?").get(sameKeyPhone.id).household_id === hh4.householdId);
  check("relink: the same-key phone replaced the old one",
    db.prepare("SELECT revoked_at FROM devices WHERE id = ?").get(old4.id).revoked_at !== null);
}

// ------------------------------------- 35. rotate: the parent's identity in one step
// New key, new device id, same household, and the old key dead the same instant. The app treats
// `device_revoked` on a follow-up call as proof that the old identity is gone, so the old device has
// to answer that even after its key row is gone.
{
  const hh = await household();
  const kid = await device();
  await call(kid, "POST", "/v1/register", { role: "child", name: "طفل التدوير", pubkey: kid.pubkey });
  await call(kid, "POST", "/v1/pair/claim", { code: hh.code });
  const pending = await sendCommand(hh.parent, { device_id: kid.id, type: "location" });

  const byChild = await call(kid, "POST", "/v1/device/rotate", { new_pubkey: kid.pubkey });
  check("rotate: a child cannot rotate", byChild.status === 403 && byChild.body.error === "not_parent", JSON.stringify(byChild.body));

  const next = await device();
  const rotated = await call(hh.parent, "POST", "/v1/device/rotate", { new_pubkey: next.pubkey });
  check("rotate: the parent rotates", rotated.status === 200 && rotated.body.ok === true, JSON.stringify(rotated.body));
  check("rotate: the household is the same one", rotated.body.household_id === hh.householdId, JSON.stringify(rotated.body));
  check("rotate: a new device id is generated", typeof rotated.body.device_id === "string" && rotated.body.device_id !== hh.parent.id);
  check("rotate: the answer lists the children", Array.isArray(rotated.body.children) && rotated.body.children.includes(kid.id), JSON.stringify(rotated.body.children));
  check("rotate: the old key revocation time is reported", typeof rotated.body.old_key_revoked_at === "number", JSON.stringify(rotated.body));

  const oldRow = db.prepare("SELECT revoked_at FROM devices WHERE id = ?").get(hh.parent.id);
  check("rotate: the old device is revoked", oldRow.revoked_at !== null, JSON.stringify(oldRow));
  check("rotate: the old key is gone",
    db.prepare("SELECT COUNT(*) AS n FROM device_keys WHERE device_id = ?").get(hh.parent.id).n === 0);
  check("rotate: the old binding is revoked",
    db.prepare("SELECT revoked_at FROM device_bindings WHERE device_id = ? AND household_id = ?").get(hh.parent.id, hh.householdId).revoked_at !== null);
  const newRow = db.prepare("SELECT household_id, role, name, revoked_at FROM devices WHERE id = ?").get(rotated.body.device_id);
  check("rotate: the new device is a live parent in the same household",
    newRow.household_id === hh.householdId && newRow.role === "parent" && newRow.revoked_at === null, JSON.stringify(newRow));
  check("rotate: the new device carries the same name", newRow.name === "بيت", JSON.stringify(newRow));

  // The old identity is dead: its key is gone, and the answer says the device is revoked rather than
  // unknown, which is what the app's reset waits for.
  const stale = await call(hh.parent, "GET", "/v1/children");
  check("rotate: the old identity answers device_revoked", stale.status === 403 && stale.body.error === "device_revoked", JSON.stringify(stale.body));

  const working = { id: rotated.body.device_id, kp: next.kp, pubkey: next.pubkey };
  const seesKids = await call(working, "GET", "/v1/children");
  check("rotate: the new identity works at once",
    seesKids.status === 200 && seesKids.body.children.some((c) => c.id === kid.id), JSON.stringify(seesKids.body));

  // The child is untouched: same household, and the command queued before the rotation still arrives.
  check("rotate: the child stays in the household",
    db.prepare("SELECT household_id, revoked_at FROM devices WHERE id = ?").get(kid.id).household_id === hh.householdId);
  const kidStillGets = await call(kid, "GET", "/v1/command/next");
  check("rotate: the child's queued command survives",
    kidStillGets.status === 200 && kidStillGets.body.command.id === pending.body.id, JSON.stringify(kidStillGets.body));

  // A client that names its new id gets exactly that id.
  const hh2 = await household();
  const named = await device();
  const chosen = crypto.randomUUID();
  const withId = await call(hh2.parent, "POST", "/v1/device/rotate", { new_device_id: chosen, new_pubkey: named.pubkey, reason: "user_reset" });
  check("rotate: a named device id is used as given",
    withId.status === 200 && withId.body.device_id === chosen, JSON.stringify(withId.body));
  const takenAgain = await call({ id: chosen, kp: named.kp, pubkey: named.pubkey }, "POST", "/v1/device/rotate", { new_device_id: chosen, new_pubkey: (await device()).pubkey });
  check("rotate: a taken device id is refused", takenAgain.status === 409 && takenAgain.body.error === "device_id_taken", JSON.stringify(takenAgain.body));

  // A key that belongs to another device cannot be reused.
  const hh3 = await household();
  const otherParent = await device();
  await call(otherParent, "POST", "/v1/register", { role: "parent", name: "والد تاني", pubkey: otherParent.pubkey });
  const clash = await call(hh3.parent, "POST", "/v1/device/rotate", { new_pubkey: otherParent.pubkey });
  check("rotate: a key already used by another device is refused",
    clash.status === 403 && clash.body.error === "device_key_conflict", JSON.stringify(clash.body));
  check("rotate: a refused rotation changes nothing",
    db.prepare("SELECT revoked_at FROM devices WHERE id = ?").get(hh3.parent.id).revoked_at === null);

  // Bad input never rotates anything.
  const hh4 = await household();
  const unknownField = await call(hh4.parent, "POST", "/v1/device/rotate", { new_pubkey: (await device()).pubkey, device_id: hh4.parent.id });
  check("rotate: an unknown field is refused", unknownField.status === 400 && unknownField.body.error === "bad_request", JSON.stringify(unknownField.body));
  const badKey = await call(hh4.parent, "POST", "/v1/device/rotate", { new_pubkey: { kty: "EC", crv: "P-256", x: "nope", y: "nope" } });
  check("rotate: an unusable key is refused", badKey.status === 400 && badKey.body.error === "bad_pubkey", JSON.stringify(badKey.body));
  const missingKey = await call(hh4.parent, "POST", "/v1/device/rotate", {});
  check("rotate: a missing key is refused", missingKey.status === 400 && missingKey.body.error === "bad_pubkey", JSON.stringify(missingKey.body));
  const badBody = await call(hh4.parent, "POST", "/v1/device/rotate", [1, 2, 3]);
  check("rotate: a non-object body is refused", badBody.status === 400 && badBody.body.error === "bad_json", JSON.stringify(badBody.body));
  check("rotate: none of the refused calls rotated the device",
    db.prepare("SELECT revoked_at FROM devices WHERE id = ?").get(hh4.parent.id).revoked_at === null);

  // Three calls an hour, then the fourth is refused. The attempts themselves count, so a client that
  // loops on a failure cannot keep trying.
  const hh5 = await household();
  const bad = { kty: "EC", crv: "P-256", x: "nope", y: "nope" };
  for (let i = 0; i < 3; i++) await call(hh5.parent, "POST", "/v1/device/rotate", { new_pubkey: bad });
  const limited = await call(hh5.parent, "POST", "/v1/device/rotate", { new_pubkey: (await device()).pubkey });
  check("rotate: the fourth call in an hour is rate limited",
    limited.status === 429 && limited.body.error === "rate_limited", JSON.stringify(limited.body));

  // A parent that belongs to no household has nothing to rotate.
  const orphan = await device();
  db.prepare("INSERT INTO devices (id, household_id, role, name, created_at) VALUES (?, NULL, 'parent', ?, ?)")
    .run(orphan.id, "بلا بيت", Date.now());
  db.prepare("INSERT INTO device_keys (device_id, pubkey, created_at) VALUES (?, ?, ?)")
    .run(orphan.id, JSON.stringify(orphan.pubkey), Date.now());
  const noHousehold = await call(orphan, "POST", "/v1/device/rotate", { new_pubkey: (await device()).pubkey });
  check("rotate: a parent without a household is refused",
    noHousehold.status === 409 && noHousehold.body.error === "no_household", JSON.stringify(noHousehold.body));
}

// ------------------------------- 36. the event feed pages forward and loses nothing
// The parent app used to ask for "everything since" and take the newest 200; a phone that was off
// while a child queued more than 200 events then stepped over everything older than the newest
// page. These tests drive the route the way the app's poll loop drives it now: page by page, with
// the cursor the answer hands back.
{
  const hh6 = await household();
  const kid = await device();
  await call(kid, "POST", "/v1/register", { role: "child", name: "طفل الترقيم", pubkey: kid.pubkey });
  await call(kid, "POST", "/v1/pair/claim", { code: hh6.code });

  // 250 events written straight into the table: the per-device rate limit is not what this measures.
  const base = Date.now() - 60 * 60 * 1000;
  const insert = db.prepare(
    "INSERT INTO events (id, household_id, device_id, type, kind, message, payload, ts) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
  );
  for (let i = 0; i < 250; i++) {
    insert.run(`ev-page-${String(i).padStart(3, "0")}`, hh6.householdId, kid.id, "status", null, null, null, base + i * 1000);
  }

  // The app's loop: since/after, one page at a time, stop when has_more is false.
  const walk = async (limit) => {
    const seen = [];
    let since = 0, after = "", pages = 0, more = true;
    while (more && pages < 20) {
      // The signed query has to be in canonical order: after, limit, since.
      const path = after
        ? `/v1/events?after=${encodeURIComponent(after)}&limit=${limit}&since=${since}`
        : `/v1/events?limit=${limit}&since=${since}`;
      const p = await call(hh6.parent, "GET", path);
      pages++;
      if (p.status !== 200) return { seen, pages, body: p.body, status: p.status };
      for (const e of p.body.events) seen.push(e.id);
      more = !!p.body.has_more;
      since = p.body.next_since;
      after = p.body.next_after;
    }
    return { seen, pages, more };
  };

  const full = await walk(100);
  check("events paging: every one of 250 events is reachable page by page",
    full.seen.length === 250 && new Set(full.seen).size === 250, `${full.seen.length} rows in ${full.pages} pages`);
  check("events paging: 100/100/50 is three pages", full.pages === 3 && full.more === false, String(full.pages));
  check("events paging: the oldest event is the first one sent, not the newest",
    full.seen[0] === "ev-page-000" && full.seen[full.seen.length - 1] === "ev-page-249",
    `${full.seen[0]} .. ${full.seen[full.seen.length - 1]}`);

  // An older client that sends only `since` still gets a full page, oldest first.
  const legacy = await call(hh6.parent, "GET", "/v1/events?since=0");
  check("events paging: a client that sends only since gets the default page, oldest first",
    legacy.status === 200 && legacy.body.events.length === 200 && legacy.body.has_more === true &&
      legacy.body.events[0].id === "ev-page-000",
    JSON.stringify({ n: legacy.body.events.length, more: legacy.body.has_more }));
  check("events paging: the default page carries a cursor",
    legacy.body.next_since === base + 199 * 1000 && legacy.body.next_after === "ev-page-199",
    JSON.stringify({ since: legacy.body.next_since, after: legacy.body.next_after }));

  // An event written in the same millisecond as the cursor is neither skipped nor sent twice.
  const tieTs = base + 100 * 1000;
  for (const id of ["ev-tie-a", "ev-tie-b", "ev-tie-c"]) {
    db.prepare("DELETE FROM events WHERE id = ?").run(id);
    insert.run(id, hh6.householdId, kid.id, "status", null, null, null, tieTs);
  }
  const tieWalk = await walk(50);
  const tieIds = tieWalk.seen.filter((id) => id.startsWith("ev-tie-"));
  check("events paging: events sharing one millisecond are all sent exactly once",
    tieIds.length === 3 && new Set(tieIds).size === 3, JSON.stringify(tieIds));
  check("events paging: the tie does not make the walk lose any other row",
    tieWalk.seen.length === 253 && new Set(tieWalk.seen).size === 253, String(tieWalk.seen.length));

  // An event that arrives between two pages is picked up by the next page, not stepped over.
  const midWalkFirst = await call(hh6.parent, "GET", "/v1/events?limit=10&since=0");
  // Its timestamp sits after the last row of page one and before the first row of page two.
  insert.run("ev-arrived-mid", hh6.householdId, kid.id, "status", null, null, null, base + 9500);
  const midWalkSecond = await call(
    hh6.parent,
    "GET",
    `/v1/events?after=${midWalkFirst.body.next_after}&limit=10&since=${midWalkFirst.body.next_since}`,
  );
  check("events paging: an event that lands between two pages is on the next page",
    midWalkSecond.status === 200 && midWalkSecond.body.events.some((e) => e.id === "ev-arrived-mid"),
    JSON.stringify((midWalkSecond.body.events || []).map((e) => e.id)));

  // The page size is bounded, and a nonsense limit is answered with the default instead of an error.
  const capped = await call(hh6.parent, "GET", "/v1/events?limit=5000&since=0");
  check("events paging: a page never exceeds 500 rows",
    capped.status === 200 && capped.body.limit === 500 && capped.body.events.length === 254,
    JSON.stringify({ n: capped.body.events.length, limit: capped.body.limit }));
  const nonsense = await call(hh6.parent, "GET", "/v1/events?limit=abc&since=0");
  check("events paging: a nonsense limit falls back to the default",
    nonsense.status === 200 && nonsense.body.limit === 200, JSON.stringify(nonsense.body.limit));

  // Another household cannot page into this one by guessing a cursor.
  const other = await household();
  const peek = await call(other.parent, "GET", `/v1/events?after=ev-page-000&limit=10&since=${base}`);
  check("events paging: a cursor from another household reads nothing",
    peek.status === 200 && peek.body.events.length === 0, JSON.stringify(peek.body.events.length));
}

// ------------------- 37. the app's reset sequence, end to end against the relay
// Not a test of the route on its own: this is the exact order the parent app runs when someone taps
// "reset" — write the new identity down, ask the relay to rotate, adopt what it answers, and carry on
// with the same household. Every step is signed the way the app signs it.
{
  const hh = await household();
  const kid = await device();
  await call(kid, "POST", "/v1/register", { role: "child", name: "بنت", pubkey: kid.pubkey });
  await call(kid, "POST", "/v1/pair/claim", { code: hh.code });
  await call(kid, "POST", "/v1/event", { type: "status", battery: 42, locked: false, ts: Date.now() });

  // The phone: a new key in the free Keystore slot, and the new device id written down before the call.
  const next = await device();
  const newDeviceId = crypto.randomUUID();
  const rotated = await call(hh.parent, "POST", "/v1/device/rotate", {
    new_pubkey: next.pubkey,
    new_device_id: newDeviceId,
    reason: "user_reset",
  });
  check("app reset: the rotate request the app sends is accepted",
    rotated.status === 200 && rotated.body.ok === true, JSON.stringify(rotated.body));
  check("app reset: the relay answers with the device id the app wrote down",
    rotated.body.device_id === newDeviceId, JSON.stringify(rotated.body.device_id));
  check("app reset: the identity stays in the household the children are in",
    rotated.body.household_id === hh.householdId, JSON.stringify(rotated.body.household_id));
  check("app reset: the answer names the child that is still paired",
    Array.isArray(rotated.body.children) && rotated.body.children.includes(kid.id), JSON.stringify(rotated.body.children));

  // The app adopts the answer: from here it signs with the new key under the new id.
  const adopted = { id: newDeviceId, kp: next.kp, pubkey: next.pubkey };

  const oldCall = await call(hh.parent, "GET", "/v1/household");
  check("app reset: the old identity stops working at the same moment",
    oldCall.status === 403 && oldCall.body.error === "device_revoked", JSON.stringify(oldCall.body));

  const newHome = await call(adopted, "GET", "/v1/household");
  check("app reset: the new identity works on the next request",
    newHome.status === 200 && newHome.body.household_id === hh.householdId, JSON.stringify(newHome.body).slice(0, 120));

  // The history and the pairing survived the reset: that is the whole point of the route.
  const events = await call(adopted, "GET", "/v1/events?since=0");
  check("app reset: events from before the reset are still readable",
    events.status === 200 && events.body.events.some((e) => e.device_id === kid.id),
    JSON.stringify((events.body.events || []).length));
  const kids = await call(adopted, "GET", "/v1/children");
  check("app reset: the child is still paired to the new identity",
    kids.status === 200 && kids.body.children.length === 1 && kids.body.children[0].id === kid.id,
    JSON.stringify(kids.body.children));

  // The child keeps working, and the new identity can command it.
  const posted = await call(kid, "POST", "/v1/event", { type: "status", battery: 43, locked: false, ts: Date.now() });
  check("app reset: the child can still post after the parent rotated", posted.status === 201, String(posted.status));
  const cmd = await sendCommand(adopted, { device_id: kid.id, type: "photo_back" });
  check("app reset: the new identity can command the child", cmd.status === 201, JSON.stringify(cmd.body));

  // The app's recovery path when the answer never arrived: ask with the identity it was creating.
  const probe = await call(adopted, "GET", "/v1/household");
  check("app reset: the probe after a lost answer succeeds with the new identity",
    probe.status === 200, String(probe.status));
  const staleProbe = await call(hh.parent, "GET", "/v1/household");
  check("app reset: the same probe with the old identity does not (so it cannot be faked)",
    staleProbe.status === 403, String(staleProbe.status));

  // The defect this replaces: the empty body the app used to send.
  const other = await household();
  const empty = await call(other.parent, "POST", "/v1/device/rotate", {});
  check("app reset: the old empty body is still refused, which is why the contract is pinned",
    empty.status === 400 && empty.body.error === "bad_pubkey", JSON.stringify(empty.body));
  check("app reset: a refused rotate leaves that device alone",
    db.prepare("SELECT revoked_at FROM devices WHERE id = ?").get(other.parent.id).revoked_at === null);
}

console.log(`\n${pass} passed, ${fail} failed`);
process.exit(fail === 0 ? 0 : 1);
