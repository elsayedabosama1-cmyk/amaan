// Live end-to-end against a running deployment, in the exact order the two apps use.
//
//   node test/live-e2e.mjs https://amaan-backend-staging.elsayedabosama1.workers.dev
//
// Every request is signed with a real EC P-256 key, the same string the Worker rebuilds. On the
// first failing step it prints the status, the raw body and the headers it sent, then exits 1.

const base = (process.argv[2] || "").replace(/\/+$/, "");
if (!base) {
  console.error("usage: node live-e2e.mjs https://your-staging-url");
  process.exit(2);
}

const enc = new TextEncoder();
const b64u = (bytes) =>
  Buffer.from(bytes).toString("base64").replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");

async function sha256Hex(bytes) {
  const d = await crypto.subtle.digest("SHA-256", bytes);
  return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

async function newDevice() {
  const kp = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const jwk = await crypto.subtle.exportKey("jwk", kp.publicKey);
  return { id: crypto.randomUUID(), kp, pubkey: { kty: "EC", crv: "P-256", x: jwk.x, y: jwk.y } };
}

/** The canonical query the Worker rebuilds: sorted keys, RFC 3986, no empty parts. */
function canonical(pathWithQuery) {
  const [path, query = ""] = pathWithQuery.split("?");
  if (!query) return path;
  const pairs = query.split("&").map((p) => {
    const [k, v = ""] = p.split("=");
    return [decodeURIComponent(k), decodeURIComponent(v)];
  });
  pairs.sort((a, b) => (a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : 0));
  const enc3986 = (s) => encodeURIComponent(s).replace(/[!'()*]/g, (c) => "%" + c.charCodeAt(0).toString(16).toUpperCase());
  return path + "?" + pairs.map(([k, v]) => `${enc3986(k)}=${enc3986(v)}`).join("&");
}

async function signedHeaders(dev, method, pathWithQuery, bodyBytes) {
  const ts = Math.floor(Date.now() / 1000);
  const nonce = b64u(crypto.getRandomValues(new Uint8Array(12)));
  const message = `${method}\n${canonical(pathWithQuery)}\n${await sha256Hex(bodyBytes)}\n${ts}\n${nonce}`;
  const sig = b64u(await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, dev.kp.privateKey, enc.encode(message)));
  return {
    "x-amaan-device": dev.id,
    "x-amaan-ts": String(ts),
    "x-amaan-nonce": nonce,
    "x-amaan-sig": sig,
  };
}

let failed = false;
const created = [];

function show(step, res, extra = "") {
  const body = typeof res.body === "string" ? res.body.slice(0, 400) : JSON.stringify(res.body).slice(0, 400);
  console.log(`\n${step}\n  status: ${res.status}${extra ? "  " + extra : ""}\n  body:   ${body}`);
}

function stop(step, res, headers) {
  failed = true;
  console.log(`\n*** STOPPED at: ${step}`);
  console.log("  status:", res.status);
  console.log("  raw body:", res.raw);
  console.log("  headers sent:", JSON.stringify(headers, null, 2));
  process.exit(1);
}

async function call(dev, method, pathWithQuery, body) {
  const bodyBytes = body === undefined ? new Uint8Array(0) : enc.encode(JSON.stringify(body));
  const headers = await signedHeaders(dev, method, pathWithQuery, bodyBytes);
  if (body !== undefined) headers["content-type"] = "application/json";
  const res = await fetch(base + pathWithQuery, { method, headers, body: body === undefined ? undefined : bodyBytes });
  const raw = await res.text();
  let parsed = null;
  try { parsed = raw ? JSON.parse(raw) : null; } catch (e) { parsed = raw; }
  return { status: res.status, body: parsed, raw, headers };
}

async function putPhoto(dev, bytes, kind = "back") {
  const ts = Math.floor(Date.now() / 1000);
  const nonce = b64u(crypto.getRandomValues(new Uint8Array(12)));
  const message = `PUT\n/v1/photo\n${await sha256Hex(bytes)}\n${ts}\n${nonce}`;
  const sig = b64u(await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, dev.kp.privateKey, enc.encode(message)));
  const headers = {
    "x-amaan-device": dev.id, "x-amaan-ts": String(ts), "x-amaan-nonce": nonce,
    "x-amaan-sig": sig, "x-amaan-kind": kind, "content-type": "image/jpeg",
  };
  const res = await fetch(base + "/v1/photo", { method: "PUT", headers, body: bytes });
  const raw = await res.text();
  let parsed = null;
  try { parsed = raw ? JSON.parse(raw) : null; } catch (e) { parsed = raw; }
  return { status: res.status, body: parsed, raw, headers };
}

async function getPhotoBytes(dev, id) {
  const path = "/v1/photo?id=" + encodeURIComponent(id);
  const headers = await signedHeaders(dev, "GET", path, new Uint8Array(0));
  const res = await fetch(base + path, { headers });
  const bytes = new Uint8Array(await res.arrayBuffer());
  return { status: res.status, bytes, headers };
}

const run = async () => {
  console.log(`live e2e against ${base}`);

  // 0. health
  const health = await fetch(base + "/health");
  const hb = await health.json().catch(() => null);
  show("0) GET /health", { status: health.status, body: hb });
  if (health.status !== 200 || !hb || hb.db !== "ok") stop("health", { status: health.status, body: hb, raw: JSON.stringify(hb) }, {});

  // 1. parent registers, then asks for a pairing code
  const parent = await newDevice();
  const pReg = await call(parent, "POST", "/v1/register", { role: "parent", name: "e2e-parent", pubkey: parent.pubkey });
  show("1a) parent POST /v1/register", pReg);
  if (pReg.status !== 201 || !pReg.body.household_id) stop("parent register", pReg, pReg.headers);
  const householdId = pReg.body.household_id;

  const pCode = await call(parent, "POST", "/v1/pair/code", { role: "parent" });
  show("1b) parent POST /v1/pair/code", pCode);
  if (pCode.status !== 200 || !pCode.body.code) stop("pair code", pCode, pCode.headers);

  // 2. child registers and claims the code
  const child = await newDevice();
  const cReg = await call(child, "POST", "/v1/register", { role: "child", name: "e2e-child", pubkey: child.pubkey });
  show("2a) child POST /v1/register", cReg);
  if (cReg.status !== 201) stop("child register", cReg, cReg.headers);

  const claim = await call(child, "POST", "/v1/pair/claim", { code: pCode.body.code });
  show("2b) child POST /v1/pair/claim", claim);
  if (claim.status !== 200 || claim.body.household_id !== householdId) stop("pair claim", claim, claim.headers);

  // 3. parent commands, child picks it up and acks
  const cmd = await call(parent, "POST", "/v1/command", { device_id: child.id, type: "status", payload: { reason: "e2e" } });
  show("3a) parent POST /v1/command", cmd);
  if (cmd.status !== 201 || !cmd.body.id) stop("command", cmd, cmd.headers);

  const next = await call(child, "GET", "/v1/command/next");
  show("3b) child GET /v1/command/next", next);
  if (next.status !== 200 || !next.body.command || next.body.command.id !== cmd.body.id) stop("command/next", next, next.headers);

  const ack = await call(child, "POST", "/v1/command/ack", { id: cmd.body.id, status: "executed" });
  show("3c) child POST /v1/command/ack", ack);
  if (ack.status !== 200 || ack.body.changed !== 1) stop("command/ack", ack, ack.headers);

  const afterAck = await call(child, "GET", "/v1/command/next");
  show("3d) child GET /v1/command/next after ack (expect 204)", afterAck, "(204 = queue empty)");
  if (afterAck.status !== 204) stop("command/next after ack", afterAck, afterAck.headers);

  // 4. child posts an event, parent reads it
  const ev = await call(child, "POST", "/v1/event", { type: "status", battery: 63, locked: true, ts: Date.now() });
  show("4a) child POST /v1/event", ev);
  if (ev.status !== 201) stop("event", ev, ev.headers);

  const evs = await call(parent, "GET", "/v1/events?since=0");
  const seen = (evs.body && evs.body.events) || [];
  show("4b) parent GET /v1/events?since=0", evs, `(${seen.length} events)`);
  if (evs.status !== 200 || !seen.some((e) => e.type === "status" && e.device_id === child.id)) stop("events", evs, evs.headers);

  // 5. child uploads a photo, parent fetches the same bytes by id
  const bytes = new Uint8Array(2048);
  for (let i = 0; i < bytes.length; i++) bytes[i] = (i * 37 + 11) & 0xff;
  const up = await putPhoto(child, bytes, "front");
  show("5a) child PUT /v1/photo", up);
  if (up.status !== 201 || !up.body.id) stop("photo upload", up, up.headers);

  const got = await getPhotoBytes(parent, up.body.id);
  const same = got.status === 200 && got.bytes.length === bytes.length && got.bytes.every((b, i) => b === bytes[i]);
  show("5b) parent GET /v1/photo?id=", { status: got.status, body: `<${got.bytes.length} bytes>` }, same ? "(byte-identical)" : "(MISMATCH)");
  if (!same) stop("photo fetch", { status: got.status, body: `<${got.bytes.length} bytes>`, raw: "byte mismatch" }, got.headers);

  // 6. parent revokes the child; the child is refused afterwards
  const rev = await call(parent, "POST", "/v1/device/revoke", { device_id: child.id });
  show("6a) parent POST /v1/device/revoke", rev);
  if (rev.status !== 200) stop("device/revoke", rev, rev.headers);

  const refused = await call(child, "GET", "/v1/command/next");
  show("6b) child GET /v1/command/next after revoke (expect 403)", refused);
  if (refused.status !== 403) stop("revoked child", refused, refused.headers);

  // 7. parent deletes the account; the household is gone
  const del = await call(parent, "DELETE", "/v1/account", {});
  show("7a) parent DELETE /v1/account", del);
  if (del.status !== 200 || del.body.deleted !== true) stop("delete account", del, del.headers);

  const afterDel = await call(parent, "GET", "/v1/household");
  show("7b) parent GET /v1/household after deletion", afterDel);
  const stillThere = afterDel.status === 200 && afterDel.body.household_id;
  if (stillThere) stop("household after deletion", afterDel, afterDel.headers);

  console.log("\nALL STEPS PASSED");
  console.log("created on the server (now deleted):", JSON.stringify({ household_id: householdId, parent: parent.id, child: child.id }));
};

run().catch((e) => {
  console.error("crashed:", e && e.message ? e.message : e);
  process.exit(1);
});
