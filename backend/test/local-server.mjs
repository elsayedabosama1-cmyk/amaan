// Runs the worker over real HTTP against the in-memory D1 shim, so the smoke test can be checked
// before it ever points at staging.
import { createServer } from "node:http";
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
const env = {
  DB: {
    prepare: (sql) => new Stmt(sql),
    batch(stmts) {
      db.exec("BEGIN");
      try { const out = stmts.map((s) => s.run()); db.exec("COMMIT"); return out; }
      catch (e) { db.exec("ROLLBACK"); throw e; }
    },
  },
};

const server = createServer(async (req, res) => {
  const chunks = [];
  for await (const c of req) chunks.push(c);
  const body = chunks.length ? Buffer.concat(chunks) : undefined;
  const request = new Request("http://localhost:8787" + req.url, {
    method: req.method,
    headers: req.headers,
    body: req.method === "GET" || req.method === "HEAD" ? undefined : body,
  });
  const response = await worker.fetch(request, env, {});
  res.writeHead(response.status, Object.fromEntries(response.headers));
  const buf = Buffer.from(await response.arrayBuffer());
  res.end(buf);
});
server.listen(8787, () => console.log("local worker on http://localhost:8787"));
