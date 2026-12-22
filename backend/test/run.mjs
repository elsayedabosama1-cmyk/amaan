// Local test harness: a D1 shim over node:sqlite, real EC P-256 signatures, real HTTP requests.
import { DatabaseSync } from "node:sqlite";
import { readFileSync } from "node:fs";
import worker from "../worker.js";

const db = new DatabaseSync(":memory:");
db.exec(readFileSync(new URL("../schema.sql", import.meta.url), "utf8"));

class Stmt {
  constructor(sql) { this.sql = sql; this.args = []; }
  bind(...args) { this.args = args; return this; }
  first() { return db.prepare(this.sql).get(...this.args) ?? null; }
  all() { return { results: db.prepare(this.sql).all(...this.args) }; }
  run() { const r = db.prepare(this.sql).run(...this.args); return { meta: { changes: r.changes } }; }
}
const env = { DB: { prepare: (sql) => new Stmt(sql) } };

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
  const res = await worker.fetch(new Request("https://relay.test" + path, { method, headers, body: body === undefined ? undefined : bytes }), env, {});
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

// 8. account deletion
r = await call(parent, "DELETE", "/v1/account");
check("account delete succeeds", r.status === 200 && r.body.deleted === true, JSON.stringify(r.body));
r = await call(parent, "GET", "/v1/children");
check("deleted device is refused", r.status === 401 || r.status === 403, String(r.status));

console.log(`\n${pass} passed, ${fail} failed`);
process.exit(fail === 0 ? 0 : 1);
