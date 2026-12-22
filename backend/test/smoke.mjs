// Live smoke test against a running deployment (staging). No dependencies.
//
//   node smoke.mjs https://amaan-backend-staging.<account>.workers.dev
//
// It proves more than a 200 from /health: it writes real rows, reads them back, and checks that
// unauthenticated calls are refused. Every request it makes is signed with a real EC P-256 key, so a
// signature or canonical-query mistake fails here and not on a child's phone.

const base = (process.argv[2] || "").replace(/\/+$/, "");
if (!base) {
  console.error("usage: node smoke.mjs https://your-staging-url");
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

/** Signs with the canonical query form the server rebuilds: sorted keys, RFC 3986, no empty parts. */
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

async function call(dev, method, pathWithQuery, body) {
  const bytes = body === undefined ? new Uint8Array(0) : enc.encode(JSON.stringify(body));
  const ts = Math.floor(Date.now() / 1000);
  const nonce = b64u(crypto.getRandomValues(new Uint8Array(12)));
  const message = `${method}\n${canonical(pathWithQuery)}\n${await sha256Hex(bytes)}\n${ts}\n${nonce}`;
  const sig = b64u(await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, dev.kp.privateKey, enc.encode(message)));
  const headers = { "x-amaan-device": dev.id, "x-amaan-ts": String(ts), "x-amaan-nonce": nonce, "x-amaan-sig": sig };
  if (body !== undefined) headers["content-type"] = "application/json";
  const res = await fetch(base + pathWithQuery, { method, headers, body: body === undefined ? undefined : bytes });
  const text = await res.text();
  let parsed = null;
  try { parsed = text ? JSON.parse(text) : null; } catch (e) { parsed = text; }
  return { status: res.status, body: parsed, raw: res };
}

async function putPhoto(dev, bytes, kind = "back") {
  const ts = Math.floor(Date.now() / 1000);
  const nonce = b64u(crypto.getRandomValues(new Uint8Array(12)));
  const message = `PUT\n/v1/photo\n${await sha256Hex(bytes)}\n${ts}\n${nonce}`;
  const sig = b64u(await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, dev.kp.privateKey, enc.encode(message)));
  const res = await fetch(base + "/v1/photo", {
    method: "PUT",
    headers: {
      "x-amaan-device": dev.id, "x-amaan-ts": String(ts), "x-amaan-nonce": nonce,
      "x-amaan-sig": sig, "x-amaan-kind": kind, "content-type": "image/jpeg",
    },
    body: bytes,
  });
  const text = await res.text();
  let parsed = null;
  try { parsed = text ? JSON.parse(text) : null; } catch (e) { parsed = text; }
  return { status: res.status, body: parsed };
}

let pass = 0;
let fail = 0;
const failures = [];
function check(name, ok, detail = "") {
  if (ok) { pass++; console.log("  ok  ", name); }
  else { fail++; failures.push(name); console.log("  FAIL", name, detail); }
}

const run = async () => {
  console.log(`smoke test against ${base}\n`);

  // 1. health, which now touches D1
  const health = await fetch(base + "/health");
  const healthBody = await health.json().catch(() => null);
  check("health answers 200 and the database is reachable", health.status === 200 && healthBody && healthBody.db === "ok", JSON.stringify(healthBody));

  // 2. unauthenticated calls are refused, not served
  const anon = await fetch(base + "/v1/children");
  check("an unsigned request is refused with 401", anon.status === 401, String(anon.status));
  const anonPhoto = await fetch(base + "/v1/photo?id=x");
  check("an unsigned photo fetch is refused with 401", anonPhoto.status === 401, String(anonPhoto.status));
  const wrongSig = await fetch(base + "/v1/children", {
    headers: { "x-amaan-device": "nobody", "x-amaan-ts": String(Math.floor(Date.now() / 1000)), "x-amaan-nonce": "abc", "x-amaan-sig": "abc" },
  });
  check("a bogus signature is refused with 401", wrongSig.status === 401, String(wrongSig.status));

  // 3. write a parent, then read it back through a different request
  const parent = await newDevice();
  const reg = await call(parent, "POST", "/v1/register", { role: "parent", name: "smoke", pubkey: parent.pubkey });
  check("a parent registers (201) — a real write to D1", reg.status === 201 && reg.body.household_id, JSON.stringify(reg.body));
  const kids = await call(parent, "GET", "/v1/children");
  check("the same device reads its household back (200, empty list)", kids.status === 200 && Array.isArray(kids.body.children) && kids.body.children.length === 0, JSON.stringify(kids.body));

  // 4. pairing writes, then the parent reads the new child
  const codeRes = await call(parent, "POST", "/v1/pair/code", { role: "parent" });
  check("a pairing code comes back", codeRes.status === 200 && /^[A-Z0-9]{8}$/.test(codeRes.body.code || ""), JSON.stringify(codeRes.body));
  const child = await newDevice();
  const childReg = await call(child, "POST", "/v1/register", { role: "child", name: "smoke-child", pubkey: child.pubkey });
  check("a child registers", childReg.status === 201, JSON.stringify(childReg.body));
  const claim = await call(child, "POST", "/v1/pair/claim", { code: codeRes.body.code });
  check("the child claims the code", claim.status === 200 && claim.body.household_id === reg.body.household_id, JSON.stringify(claim.body));
  const kids2 = await call(parent, "GET", "/v1/children");
  check("the parent now sees one child — the pair really was stored", kids2.status === 200 && kids2.body.children.length === 1, JSON.stringify(kids2.body));

  // 5. an event written by the child is visible to the parent
  const ev = await call(child, "POST", "/v1/event", { type: "status", battery: 42, locked: false, ts: Date.now() });
  check("the child posts a status event (201)", ev.status === 201, String(ev.status));
  const events = await call(parent, "GET", "/v1/events?since=0");
  check("the parent reads that event back", events.status === 200 && events.body.events.length >= 1 && events.body.events[0].type === "status", JSON.stringify(events.body).slice(0, 120));

  // 6. a photo makes the round trip byte for byte
  const bytes = new Uint8Array(2048);
  for (let i = 0; i < bytes.length; i++) bytes[i] = (i * 31 + 7) & 0xff;
  const up = await putPhoto(child, bytes, "front");
  check("the child uploads a photo (201)", up.status === 201 && up.body.id, JSON.stringify(up.body).slice(0, 120));
  const photoPath = `/v1/photo?id=${up.body.id}`;
  const ts2 = Math.floor(Date.now() / 1000);
  const nonce2 = b64u(crypto.getRandomValues(new Uint8Array(12)));
  const msg2 = `GET\n${canonical(photoPath)}\n${await sha256Hex(new Uint8Array(0))}\n${ts2}\n${nonce2}`;
  const sig2 = b64u(await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, parent.kp.privateKey, enc.encode(msg2)));
  const photoRes = await fetch(base + photoPath, {
    headers: { "x-amaan-device": parent.id, "x-amaan-ts": String(ts2), "x-amaan-nonce": nonce2, "x-amaan-sig": sig2 },
  });
  const gotBytes = photoRes.ok ? new Uint8Array(await photoRes.arrayBuffer()) : new Uint8Array(0);
  check("the parent gets the same bytes back", photoRes.status === 200 && gotBytes.length === bytes.length && gotBytes.every((b, i) => b === bytes[i]), `${photoRes.status}/${gotBytes.length}`);

  // 7. the counter answers and is scoped to this household
  const stats = await call(parent, "GET", "/v1/storage");
  check("the storage counter answers for this household", stats.status === 200 && stats.body.household_id === reg.body.household_id && stats.body.photos.count === 1, JSON.stringify(stats.body.photos));

  // 8. no route leaked a database error
  const paths = ["/v1/children", "/v1/events?since=0", "/v1/household", "/v1/storage", "/v1/command/next"];
  for (const p of paths) {
    const res = await call(p === "/v1/command/next" ? child : parent, "GET", p);
    check(`no server error on ${p} (got ${res.status})`, res.status < 500, JSON.stringify(res.body).slice(0, 120));
  }

  console.log(`\n${pass} passed, ${fail} failed`);
  if (fail) console.log("failed:", failures.join(", "));
  process.exit(fail === 0 ? 0 : 1);
};

run().catch((e) => {
  console.error("smoke test crashed:", e && e.message ? e.message : e);
  process.exit(1);
});
