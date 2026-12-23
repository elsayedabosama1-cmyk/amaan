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
r = await call(parent, "POST", "/v1/command", { device_id: child.id, type: "photo_back" });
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
r = await call(stranger, "POST", "/v1/command", { device_id: child.id, type: "location" });
check("other household cannot command the child", r.status === 403, JSON.stringify(r.body));

// ---------------------------------------------------------------- app blocking
// 1. the phone publishes what it can be blocked from, and a second upload replaces the first
r = await call(child, "POST", "/v1/apps", { apps: [
  { package: "com.whatsapp", label: "WhatsApp" },
  { package: "com.instagram.android", label: "Instagram" },
] });
check("child uploads its app list", r.status === 200 && r.body.count === 2, JSON.stringify(r.body));
r = await call(child, "POST", "/v1/apps", { apps: [{ package: "com.whatsapp", label: "WhatsApp" }] });
check("a second upload replaces the list", r.status === 200 && r.body.count === 1, JSON.stringify(r.body));
r = await call(parent, "GET", `/v1/apps?device_id=${child.id}`);
check("parent reads the child's app list",
  r.status === 200 && r.body.apps.length === 1 && r.body.apps[0].package === "com.whatsapp",
  JSON.stringify(r.body));
r = await call(stranger, "GET", `/v1/apps?device_id=${child.id}`);
check("another household cannot read the app list", r.status === 403, String(r.status));
r = await call(parent, "POST", "/v1/apps", { apps: [] });
check("a parent cannot upload an app list", r.status === 403 && r.body.error === "child_only", JSON.stringify(r.body));
r = await call(child, "POST", "/v1/apps", { apps: [{ package: "not a package", label: "x" }] });
check("a malformed package is refused", r.status === 400 && r.body.error === "bad_package", JSON.stringify(r.body));

// 2. a block command starts at pending and is never active before the phone says so
r = await call(parent, "POST", "/v1/command", { device_id: child.id, type: "block", payload: { package: "com.whatsapp", until: null } });
check("parent queues a block", r.status === 201, JSON.stringify(r.body));
const blockId = r.body.id;
r = await call(parent, "GET", `/v1/commands?device_id=${child.id}`);
check("the block starts pending",
  r.status === 200 && r.body.commands[0].id === blockId && r.body.commands[0].state === "pending",
  JSON.stringify(r.body));
check("nothing is shown active before the phone confirms",
  r.body.commands.every((c) => c.state !== "active"), JSON.stringify(r.body));

// 3. validation
r = await call(parent, "POST", "/v1/command", { device_id: child.id, type: "block", payload: { package: "com.unknown.app" } });
check("blocking an app the phone never reported is refused",
  r.status === 422 && r.body.error === "unknown_package", JSON.stringify(r.body));
r = await call(parent, "POST", "/v1/command", { device_id: child.id, type: "block", payload: { package: "com.whatsapp", until: Date.now() - 1000 } });
check("a block whose time already passed is refused",
  r.status === 422 && r.body.error === "until_in_past", JSON.stringify(r.body));

// 4. the phone walks the state forward: received, then active
r = await call(child, "GET", "/v1/command/next");
check("child receives the block",
  r.status === 200 && r.body.command.id === blockId && r.body.command.type === "block", JSON.stringify(r.body));
r = await call(child, "POST", "/v1/command/state", { id: blockId, state: "received" });
check("phone reports received", r.status === 200 && r.body.state === "received", JSON.stringify(r.body));
r = await call(parent, "GET", `/v1/commands?device_id=${child.id}`);
check("parent sees received, still not active", r.body.commands[0].state === "received", JSON.stringify(r.body));
r = await call(child, "POST", "/v1/command/ack", { id: blockId, status: "executed", state: "active" });
check("phone acks the block as active", r.status === 200 && r.body.state === "active", JSON.stringify(r.body));
r = await call(parent, "GET", `/v1/commands?device_id=${child.id}`);
check("parent now sees active", r.body.commands[0].state === "active", JSON.stringify(r.body));

// 5. expiry comes from the phone, not from the relay
r = await call(child, "POST", "/v1/command/state", { id: blockId, state: "expired" });
check("phone reports expiry", r.status === 200, JSON.stringify(r.body));
r = await call(parent, "GET", `/v1/commands?device_id=${child.id}`);
check("parent sees expired", r.body.commands[0].state === "expired", JSON.stringify(r.body));
r = await call(child, "POST", "/v1/command/state", { id: blockId, state: "active" });
check("expired cannot go back to active",
  r.status === 409 && r.body.error === "bad_transition", JSON.stringify(r.body));

// 6. an unblock cancels the block it lifts
r = await call(parent, "POST", "/v1/command", { device_id: child.id, type: "block", payload: { package: "com.whatsapp" } });
const block2 = r.body.id;
r = await call(child, "GET", "/v1/command/next");
check("child receives the second block", r.body.command.id === block2, JSON.stringify(r.body));
await call(child, "POST", "/v1/command/ack", { id: block2, status: "executed", state: "active" });
r = await call(parent, "POST", "/v1/command", { device_id: child.id, type: "unblock", payload: { package: "com.whatsapp" } });
check("parent queues an unblock", r.status === 201, JSON.stringify(r.body));
const unblockId = r.body.id;
r = await call(child, "GET", "/v1/command/next");
check("child receives the unblock",
  r.body.command.id === unblockId && r.body.command.type === "unblock", JSON.stringify(r.body));
await call(child, "POST", "/v1/command/ack", { id: unblockId, status: "executed", state: "active" });
r = await call(parent, "GET", `/v1/commands?device_id=${child.id}`);
const cancelledBlock = r.body.commands.find((c) => c.id === block2);
check("the unblock cancels the block it lifts",
  !!cancelledBlock && cancelledBlock.state === "cancelled", JSON.stringify(r.body));

// 7. another household cannot touch any of it
const otherKid = await device();
await call(otherKid, "POST", "/v1/register", { role: "child", name: "child two", pubkey: otherKid.pubkey });
r = await call(otherKid, "POST", "/v1/command/state", { id: block2, state: "expired" });
check("a child from another household cannot report a state", r.status === 404, JSON.stringify(r.body));
r = await call(stranger, "POST", "/v1/command/state", { id: block2, state: "expired" });
check("a parent cannot report a state at all", r.status === 403 && r.body.error === "child_only", JSON.stringify(r.body));
r = await call(stranger, "GET", `/v1/commands?device_id=${child.id}`);
check("another household cannot read the commands", r.status === 403, String(r.status));
r = await call(stranger, "POST", "/v1/command", { device_id: child.id, type: "block", payload: { package: "com.whatsapp" } });
check("another household cannot queue a block", r.status === 403, JSON.stringify(r.body));

// 7b. the protected list: the parent cannot switch off the phone, the emergency path or Amaan
for (const pkg of ["com.android.dialer", "com.android.emergency", "com.android.systemui", "com.amaan.app", "com.android.settings"]) {
  await call(child, "POST", "/v1/apps", { apps: [{ package: pkg, label: pkg }] });
  r = await call(parent, "POST", "/v1/command", { device_id: child.id, type: "block", payload: { package: pkg } });
  check(`protected package is refused: ${pkg}`, r.status === 422 && r.body.error === "protected_package", JSON.stringify(r.body));
}

// 7c. the audit trail carries who, what, when and how it ended
await call(child, "POST", "/v1/apps", { apps: [
  { package: "com.whatsapp", label: "WhatsApp" },
  { package: "com.instagram.android", label: "Instagram" },
] });
r = await call(parent, "POST", "/v1/command", { device_id: child.id, type: "block", payload: { package: "com.instagram.android", until: Date.now() + 60_000 } });
const auditBlock = r.body.id;
r = await call(parent, "GET", `/v1/commands?device_id=${child.id}`);
const audited = r.body.commands.find((c) => c.id === auditBlock);
check("the command carries the app label the phone reported", !!audited && audited.label === "Instagram", JSON.stringify(audited));
check("issued time is recorded", !!audited && typeof audited.created_at === "number" && audited.created_at > 1_000_000_000_000, JSON.stringify(audited));
check("applied_at is empty until the phone confirms", !!audited && audited.applied_at === null, JSON.stringify(audited));

r = await call(child, "GET", "/v1/command/next");
check("the audited block reaches the phone", r.body.command.id === auditBlock, JSON.stringify(r.body));
await call(child, "POST", "/v1/command/ack", { id: auditBlock, status: "executed", state: "active" });
r = await call(parent, "GET", `/v1/commands?device_id=${child.id}`);
const audited2 = r.body.commands.find((c) => c.id === auditBlock);
check("applied_at is filled once the phone confirms", !!audited2 && typeof audited2.applied_at === "number", JSON.stringify(audited2));

const auditRow = (action) => (db.prepare(
  "SELECT COUNT(*) AS n FROM audit_log WHERE household_id = ? AND action = ?",
).get(parentHousehold, action) || {}).n || 0;
check("the audit log records the block being issued", auditRow("block_queued") >= 1, String(auditRow("block_queued")));
check("the audit log records the block being applied", auditRow("block_active") >= 1, String(auditRow("block_active")));
const auditMeta = db.prepare(
  "SELECT meta FROM audit_log WHERE household_id = ? AND action = 'block_active' ORDER BY ts DESC LIMIT 1",
).get(parentHousehold);
check("the audit row names the app and the command",
  !!auditMeta && /com\.instagram\.android/.test(auditMeta.meta) && /cmd-/.test(auditMeta.meta),
  String(auditMeta && auditMeta.meta));

// 7d. an app that leaves the phone cannot stay blocked
await call(child, "POST", "/v1/apps", { apps: [{ package: "com.whatsapp", label: "WhatsApp" }] });
r = await call(parent, "GET", `/v1/commands?device_id=${child.id}`);
const gone = r.body.commands.find((c) => c.id === auditBlock);
check("uninstalling the app closes its block with a reason",
  !!gone && gone.state === "failed" && gone.reason === "app_uninstalled", JSON.stringify(gone));

// 7e. an unblock beats a block that has not been delivered yet
r = await call(parent, "POST", "/v1/command", { device_id: child.id, type: "block", payload: { package: "com.whatsapp" } });
const pendingBlock = r.body.id;
r = await call(parent, "POST", "/v1/command", { device_id: child.id, type: "unblock", payload: { package: "com.whatsapp" } });
const winningUnblock = r.body.id;
check("the unblock is queued", r.status === 201, JSON.stringify(r.body));
r = await call(parent, "GET", `/v1/commands?device_id=${child.id}`);
const superseded = r.body.commands.find((c) => c.id === pendingBlock);
check("the undelivered block is cancelled by the unblock",
  !!superseded && superseded.state === "cancelled", JSON.stringify(superseded));
r = await call(child, "GET", "/v1/command/next");
check("the phone is handed the unblock, never the cancelled block",
  r.body.command.id === winningUnblock && r.body.command.type === "unblock", JSON.stringify(r.body));
await call(child, "POST", "/v1/command/ack", { id: winningUnblock, status: "executed", state: "active" });

// 8. the command path that existed before still behaves exactly as it did
r = await call(parent, "POST", "/v1/command", { device_id: child.id, type: "location" });
check("an old-style command still queues", r.status === 201, JSON.stringify(r.body));
const locCmd = r.body.id;
r = await call(child, "GET", "/v1/command/next");
check("the old-style command is served", r.body.command.id === locCmd, JSON.stringify(r.body));
r = await call(child, "POST", "/v1/command/ack", { id: locCmd, status: "executed" });
check("the old-style ack still works", r.status === 200, JSON.stringify(r.body));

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
const cmd = await call(hh2.parent, "POST", "/v1/command", { device_id: child2.id, type: "photo_back" });
const cmdId2 = cmd.body.id;
await call(child2, "GET", "/v1/command/next");
const acks = await Promise.all([
  call(child2, "POST", "/v1/command/ack", { id: cmdId2, status: "executed" }),
  call(child2, "POST", "/v1/command/ack", { id: cmdId2, status: "executed" }),
]);
const changed = acks.reduce((n, x) => n + (x.body && x.body.changed ? x.body.changed : 0), 0);
check("ack: two simultaneous acks change the row exactly once", changed === 1, String(changed));

// ---------------------------------------------------------------- 12. access control matrix
r = await call(revChild, "POST", "/v1/command", { device_id: revChild.id, type: "location" });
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
  await call(hh.parent, "POST", "/v1/command", { device_id: kid.id, type: "photo_back" });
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
  r = await call(hh2.parent, "POST", "/v1/command", { device_id: child2.id, type: "photo_back" });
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
  check("retention: audit rows remain for active accounts until account deletion", rowsOf("SELECT id FROM audit_log WHERE id = 'aud-old'").length === 1 && rowsOf("SELECT id FROM audit_log WHERE id = 'aud-new'").length === 1, "audit");
  check("retention: an acked command past 30 days is deleted, an unacked one is kept", rowsOf("SELECT id FROM commands WHERE id = 'cmd-old-acked'").length === 0 && rowsOf("SELECT id FROM commands WHERE id = 'cmd-old-open'").length === 1, "commands");
  check("retention: an expired pairing code is deleted, a valid one kept", rowsOf("SELECT code FROM pair_codes WHERE code = 'EXPIRED1'").length === 0 && rowsOf("SELECT code FROM pair_codes WHERE code = 'VALIDCD1'").length === 1, "codes");
  check("retention: old and fetched photos are deleted, while a fresh un-fetched photo is kept", rowsOf("SELECT id FROM photos WHERE id = ?", oldPhoto.body.id).length === 0 && rowsOf("SELECT id FROM photos WHERE id = ?", fetchedPhoto.body.id).length === 0 && rowsOf("SELECT id FROM photos WHERE id = ?", freshPhoto.body.id).length === 1, "photos");
  check("retention: every table records what it deleted", rowsOf("SELECT table_name FROM retention_runs WHERE ran_at > ?", now - 60000).length === 5, "runs");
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
    res.status === 200 && sweepRows() === 5 && markerRows() === 1,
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
    sweepRows() === afterFirst + 5,
    `runs=${sweepRows()} expected=${afterFirst + 6}`,
  );

  db.exec("DELETE FROM retention_runs");
  const pending = [];
  const ctx = { waitUntil: (p) => pending.push(Promise.resolve(p)) };
  await Promise.all(Array.from({ length: 5 }, () => worker.fetch(new Request("https://relay.test/health"), env, ctx)));
  await Promise.all(pending);
  check(
    "lazy: five concurrent requests sweep once, not five times",
    sweepRows() === 5 && markerRows() === 1,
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

  const cmd = await call(parent, "POST", "/v1/command", { device_id: kidB.id, type: "status" });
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

  const deleted = await call(parent, "DELETE", "/v1/device", { device_id: kidA.id });
  const goneRow = db.prepare("SELECT COUNT(*) AS n FROM avatars WHERE device_id = ?").get(kidA.id);
  check("avatar: deleting the device removes its picture too",
    deleted.status === 200 && goneRow && goneRow.n === 0, JSON.stringify(goneRow));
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
  await call(hh.parent, "POST", "/v1/command", { device_id: kid.id, type: "lock" });
  await putAvatar(hh.parent, jpegBytes(2048, 42), kid.id);
  await putAvatar(hh.parent, jpegBytes(2048, 43));

  const hhId = hh.householdId;
  const one = (sql, arg) => (db.prepare(sql).get(arg) || {}).n || 0;
  check("account: the household has avatars before deletion",
    one("SELECT COUNT(*) AS n FROM avatars WHERE household_id = ?", hhId) === 2,
    String(one("SELECT COUNT(*) AS n FROM avatars WHERE household_id = ?", hhId)));
  check("account: the household has photos and events before deletion",
    one("SELECT COUNT(*) AS n FROM photos WHERE household_id = ?", hhId) > 0 &&
      one("SELECT COUNT(*) AS n FROM events WHERE household_id = ?", hhId) > 0,
    "no data to delete");

  const del = await call(hh.parent, "DELETE", "/v1/account", {});
  check("account: deletion succeeds", del.status === 200, `${del.status} ${JSON.stringify(del.body)}`);

  const byHousehold = ["avatars", "photos", "events", "commands", "locations", "device_status",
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

// ------------------------------------------------------- 29. protection status
// The parent must be able to tell "the phone is offline for a while" from "the protection is gone",
// and must never be told the child deleted the app. Each state is produced here from a real silence
// of the right length, and a transition is recorded once, not on every poll.
{
  const hh = await household();
  const HOUR = 60 * 60 * 1000;
  async function childWith(name, silentForMs) {
    const kid = await device();
    await call(kid, "POST", "/v1/register", { role: "child", name, pubkey: kid.pubkey });
    const code = (await call(hh.parent, "POST", "/v1/pair/code", {})).body.code;
    await call(kid, "POST", "/v1/pair/claim", { code });
    await call(kid, "POST", "/v1/event", {
      type: "status", battery: 50, locked: false, ts: Date.now() - silentForMs,
    });
    return kid;
  }
  const live = await childWith("طفل متصل", 0);
  const away = await childWith("طفل بعيد ساعتين", 2 * HOUR);
  const gone = await childWith("طفل ساكت يوم", 26 * HOUR);

  let r = await call(hh.parent, "GET", "/v1/protection");
  const byId = Object.fromEntries((r.body.children || []).map((c) => [c.device_id, c]));
  check("protection: the route answers the parent", r.status === 200 && !!r.body.now, `${r.status}`);
  check("protection: a child heard just now is protected", byId[live.id]?.state === "protected", JSON.stringify(byId[live.id]));
  check("protection: two hours of silence is paused, not stopped", byId[away.id]?.state === "paused", JSON.stringify(byId[away.id]));
  check("protection: a day of silence is stopped", byId[gone.id]?.state === "stopped", JSON.stringify(byId[gone.id]));
  check("protection: the reason is reported with the state", byId[away.id]?.reason === "silent" && byId[gone.id]?.reason === "long_silence", `${byId[away.id]?.reason}/${byId[gone.id]?.reason}`);

  const countRows = (id) => (db.prepare("SELECT COUNT(*) AS n FROM protection_events WHERE device_id = ?").get(id) || {}).n || 0;
  const firstCount = countRows(away.id);
  await call(hh.parent, "GET", "/v1/protection");
  await call(hh.parent, "GET", "/v1/protection");
  check("protection: polling again does not record the same transition twice", countRows(away.id) === firstCount, `${firstCount} -> ${countRows(away.id)}`);

  // Recovery: the child comes back, and the parent sees the change in the other direction too.
  await call(gone, "POST", "/v1/event", { type: "status", battery: 70, locked: true, ts: Date.now() });
  r = await call(hh.parent, "GET", "/v1/protection");
  const recovered = (r.body.children || []).find((c) => c.device_id === gone.id);
  check("protection: a returning device goes back to protected", recovered?.state === "protected", JSON.stringify(recovered));
  const lastAlert = (r.body.alerts || []).find((a) => a.device_id === gone.id);
  check("protection: the return is recorded as a transition from stopped", lastAlert?.state === "protected" && lastAlert?.from === "stopped", JSON.stringify(lastAlert));

  // Last known location travels with the state, so the parent can see where the child was.
  await call(away, "POST", "/v1/event", { type: "location", lat: 30.05, lon: 31.24, accuracy: 9, ts: Date.now() - 2 * HOUR });
  r = await call(hh.parent, "GET", "/v1/protection");
  const awayNow = (r.body.children || []).find((c) => c.device_id === away.id);
  check("protection: the last known location is included", awayNow?.last_location?.lat === 30.05 && awayNow?.last_location?.lon === 31.24, JSON.stringify(awayNow?.last_location));

  r = await call(live, "GET", "/v1/protection");
  check("protection: a child cannot read the protection route", r.status === 403 && r.body.error === "parent_only", `${r.status} ${JSON.stringify(r.body)}`);

  const other = await household();
  r = await call(other.parent, "GET", "/v1/protection");
  check("protection: another household sees none of these children", (r.body.children || []).length === 0, JSON.stringify(r.body.children));
}

// ------------------------------------------- 30. a stored photo must be announced to the parent
// The parent app only learns about a photo from an event: it reads /v1/events and then pulls
// /v1/photo?id=<event id>. On staging the bytes were stored and no event was written, so a photo
// was taken, uploaded, and never seen. These checks hold the two halves together.
{
  const hh = await household();
  const kid = await device();
  await call(kid, "POST", "/v1/register", { role: "child", name: "طفل الصور", pubkey: kid.pubkey });
  const code = (await call(hh.parent, "POST", "/v1/pair/code", {})).body.code;
  await call(kid, "POST", "/v1/pair/claim", { code });

  const bytes = jpegBytes(3072, 77);
  const up = await putPhoto(kid, bytes, "front");
  check("photos: the upload answers 201 with the photo id", up.status === 201 && !!up.body.id, `${up.status} ${JSON.stringify(up.body).slice(0, 100)}`);
  const photoId = up.body.id;

  const ev = await call(hh.parent, "GET", "/v1/events?since=0");
  const photoEvent = (ev.body.events || []).find((e) => e.type === "photo");
  check("photos: an event of type photo is written for the parent", !!photoEvent, JSON.stringify((ev.body.events || []).map((e) => e.type)));
  check("photos: the event id is the photo id, so the parent's pull finds the bytes", photoEvent?.id === photoId, `${photoEvent?.id} vs ${photoId}`);
  check("photos: the event carries the kind", photoEvent?.kind === "front", String(photoEvent?.kind));

  const got = await worker.fetch(new Request("https://relay.test/v1/photo?id=" + encodeURIComponent(photoId), {
    headers: await signedHeaders(hh.parent, "GET", "/v1/photo?id=" + encodeURIComponent(photoId), new Uint8Array(0)),
  }), env, {});
  const fetched = new Uint8Array(await got.arrayBuffer());
  check("photos: pulling by the event id returns the same bytes", got.status === 200 && fetched.length === bytes.length && fetched.every((b, i) => b === bytes[i]), `${got.status}/${fetched.length}`);

  // A refused upload must not announce anything: the parent would otherwise chase a photo that is
  // not there.
  const before = (db.prepare("SELECT COUNT(*) AS n FROM events WHERE type = 'photo'").get() || {}).n || 0;
  const empty = await putPhoto(kid, new Uint8Array(0), "back");
  const after = (db.prepare("SELECT COUNT(*) AS n FROM events WHERE type = 'photo'").get() || {}).n || 0;
  check("photos: a refused upload writes no event", empty.status === 400 && after === before, `${empty.status} ${before}->${after}`);
}

console.log(`\n${pass} passed, ${fail} failed`);
process.exit(fail === 0 ? 0 : 1);
