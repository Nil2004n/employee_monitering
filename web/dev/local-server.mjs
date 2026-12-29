// KeyRing web portal: LOCAL development server with a local database (npm run dev:local; the default `npm run dev` is frontend-only against the hosted project). Node only, no shell wrapper, no mocks.
//   * serves web/ with the generated Content-Security-Policy (demo configuration; same renderer family as the hosted-test build)
//   * /auth/v1/*   a LOCAL stand-in for Supabase Auth (GoTrue) over the local database's auth.users. Real fetch() requests: inspect them in DevTools -> Network
//   * /rest/v1/*   a transparent pass-through to a LOCAL PostgreSQL: each request runs in a transaction as the role the token names, with request.jwt.sub set (what PostgREST does).
//                  It holds NO authorization logic: row-level security, grants and function checks decide.
//   * /storage/v1/object/authenticated/evidence/*   local Storage emulation (bytes from .local/objects, access decided by the database policy)
//   * /dev/mail    the local mail outbox (nothing is ever sent)
// It never starts, resets, migrates or seeds a database (see `npm run db:*`), never connects to a non-loopback database, and never contacts the hosted project.
// Terminal log: method, path, status and elapsed time only. No bodies, query strings, tokens, passwords, cookies or key values are logged.
import http from "node:http";
import crypto from "node:crypto";
import { readFileSync, existsSync, realpathSync, statSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import pg from "pg";
import { csp, renderFile, FILES } from "./render.mjs";
import { assertLoopback, DEFAULT_URL, LOCAL } from "./localdb.mjs";
import { authRoutes } from "./auth.mjs";

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../..");
const PORT = Number(process.env.PORT || 8787);
const HOST = "127.0.0.1";
const DATABASE_URL = process.env.DATABASE_URL || DEFAULT_URL;
const OBJECTS = process.env.OBJECTS_DIR || path.join(LOCAL, "objects");

pg.types.setTypeParser(20, (v) => Number(v));          // int8 -> number (durations in ms; far below 2^53)
pg.types.setTypeParser(1082, (v) => v);                // date -> "YYYY-MM-DD" (no timezone shifting)
pg.types.setTypeParser(1114, (v) => v);                // timestamp without time zone -> raw
pg.types.setTypeParser(1184, (v) => new Date(v).toISOString());   // timestamptz -> ISO instant

// Parameters that are real SQL arrays (uuid[]), passed as arrays; every other object or array argument is jsonb and is passed as JSON text. The hosted API reads the function signature for this.
const ARRAY_PARAMS = new Set(["p_more_assignees", "p_ids", "p_assignees"]);
export const RPCS = new Set(["profile_get", "profile_update", "profile_names", "search_all", "notif_list", "notif_unread_count", "notif_mark_read", "notif_mark_all_read", "msg_start", "msg_conversations", "msg_thread", "msg_send", "msg_mark_read", "msg_unread_count", "dash_overview", "task_list_all", "people_all", "hub_my_workspaces", "hub_people", "hub_join", "hub_join_set", "hub_join_info", "hub_set_role", "hub_remove_member", "hub_list_announcements", "hub_post_announcement",
  "hub_update_announcement", "hub_delete_announcement", "mon_workspace_context", "mon_live_board", "mon_minutes", "mon_sessions", "mon_session_detail", "mon_timesheet", "mon_telemetry", "mon_observations", "mon_probe_summary", "mon_devices",
  "mon_screenshots", "mon_screenshot_ref", "mon_findings", "mon_activity", "mon_rating", "task_create", "task_submit", "task_review", "task_list", "task_detail", "task_time_summary", "task_time_report", "task_set_status", "task_activity", "task_update", "task_delete", "task_assignee_add", "task_assignee_remove", "task_comment_add", "task_comment_list", "task_draft_save", "task_draft_list", "task_draft_delete", "task_draft_publish", "profile_set_job_title",
  "ws_create", "ws_my_permissions", "ws_members", "ws_invite", "ws_invitations", "ws_invite_revoke", "ws_invite_resend", "ws_invite_lookup", "ws_invite_accept", "ws_settings", "ws_settings_update", "ws_profile_update", "ws_archive", "ws_unarchive", "ws_delete", "ws_restore", "ws_deleted_list", "ws_transfer_ownership", "ws_set_monitoring",
  "portfolio_status", "portfolio_save", "portfolio_mine", "portfolio_publish", "portfolio_unpublish", "public_portfolio_list", "public_portfolio_entry", "profile_history",
  ...(process.env.EXTRA_RPCS ? process.env.EXTRA_RPCS.split(",") : [])]);
export const TABLES = new Set(["announcements", "workspaces", "workspace_members", "employees", "work_sessions", "session_events", "telemetry_samples", "devices", "observations", "screenshots", "analysis_windows",
  "analysis_findings", "activity_windows", "activity_ratings", "tasks", "task_submissions", "task_reviews", "portfolio_entries", "portfolio_settings", "workspace_join_codes", "workspace_invitations"]);
const STORAGE = "/storage/v1/object/authenticated/evidence/";
const OBJ = /^[0-9a-f-]{36}\/[0-9a-f-]{36}\/[0-9a-f-]{36}\.png$/;
const EMBED = /^workspace:workspaces\(id,code,name,tenant_id\)$/;
const IDENT = /^[a-z_][a-z0-9_]{0,40}$/;
const TYPES = { ".html": "text/html; charset=utf-8", ".js": "text/javascript; charset=utf-8", ".css": "text/css; charset=utf-8", ".woff2": "font/woff2" };
const STATIC = new Map([["/", "index.html"], ["/index.html", "index.html"], ["/config.js", "config.js"], ...[...FILES, "config.js"].map((f) => ["/" + f, f])]);
const qi = (s) => '"' + String(s).replace(/"/g, '""') + '"';

// ---- JWT (HS256, local only; a fresh secret per start, so tokens do not survive a restart)
const SECRET = crypto.randomBytes(32);
const b64u = (b) => Buffer.from(b).toString("base64url");
const ACCESS_TTL = Number(process.env.AUTH_ACCESS_TTL_SECONDS || 3600);   // tests shorten it to exercise renewal
export function makeJwt(sub, email, ttl = ACCESS_TTL) {
  const h = b64u(JSON.stringify({ alg: "HS256", typ: "JWT" })), now = Math.floor(Date.now() / 1000);
  const p = b64u(JSON.stringify({ sub, email, role: "authenticated", aud: "authenticated", iat: now, exp: now + ttl }));
  return `${h}.${p}.${crypto.createHmac("sha256", SECRET).update(`${h}.${p}`).digest("base64url")}`;
}
/** Refresh tokens: signed, stateless, 30 days (the local stand-in keeps no token table; a restart invalidates them, as it does access tokens). */
export function makeRefresh(sub, email) {
  const p = b64u(JSON.stringify({ sub, email, typ: "r", jti: crypto.randomBytes(6).toString("hex"), exp: Math.floor(Date.now() / 1000) + 30 * 86400 }));
  return `${p}.${crypto.createHmac("sha256", SECRET).update(p).digest("base64url")}`;
}
function readRefresh(t) {
  try { const [p, s] = String(t).split("."); const want = crypto.createHmac("sha256", SECRET).update(p).digest("base64url");
    if (!s || s.length !== want.length || !crypto.timingSafeEqual(Buffer.from(s), Buffer.from(want))) return null;
    const c = JSON.parse(Buffer.from(p, "base64url").toString()); return c.typ === "r" && c.exp > Date.now() / 1000 ? c : null; } catch { return null; }
}
function readJwt(token) {
  try {
    const [h, p, s] = token.split("."); const want = crypto.createHmac("sha256", SECRET).update(`${h}.${p}`).digest("base64url");
    if (s.length !== want.length || !crypto.timingSafeEqual(Buffer.from(s), Buffer.from(want))) return null;
    const c = JSON.parse(Buffer.from(p, "base64url").toString()); return c.exp > Date.now() / 1000 && c.role === "authenticated" ? c : null;
  } catch { return null; }
}

const pool = new pg.Pool({ connectionString: DATABASE_URL, max: 8 });
async function withDb(fn) { const c = await pool.connect(); try { return await fn(c); } finally { c.release(); } }

/** One transaction as the caller's role, mapping database errors like PostgREST (42501 -> 401/403, 23505/40001/55000 -> 409, others 400). */
async function run(claims, fn) {
  const c = await pool.connect();
  try {
    await c.query("begin");
    await c.query(`set local role ${claims ? "authenticated" : "anon"}`);
    await c.query("select set_config('request.jwt.sub', $1, true), set_config('request.jwt.claims', $2, true)", [claims ? claims.sub : "", JSON.stringify(claims || {})]);
    const out = await fn(c); await c.query("commit"); return [200, out];
  } catch (e) {
    try { await c.query("rollback"); } catch {}
    if (!e.code || !/^[0-9A-Z]{5}$/.test(e.code)) { return [503, { code: "unavailable", message: "The local database is not reachable. Is it running? (npm run db:start)" }]; }
    let status = 400; if (e.code === "42501") status = claims ? 403 : 401; else if (["23505", "40001", "55000"].includes(e.code)) status = 409;
    return [status, { code: e.code, message: e.message }];
  } finally { c.release(); }
}

function send(res, code, body, ctype = "application/json", extra = {}) {
  const data = Buffer.isBuffer(body) ? body : Buffer.from(JSON.stringify(body));
  res.writeHead(code, { "Content-Type": ctype, "Content-Length": data.length, "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff", "Referrer-Policy": "no-referrer", "Content-Security-Policy": csp("demo", true), ...extra });
  res.end(data);
}
async function readBody(req) {
  const chunks = []; let n = 0;
  for await (const ch of req) { n += ch.length; if (n > 1_000_000) throw Object.assign(new Error("body too large"), { status: 413 }); chunks.push(ch); }
  const t = Buffer.concat(chunks).toString("utf8"); if (!t) return {};
  try { return JSON.parse(t); } catch { throw Object.assign(new Error("invalid JSON"), { status: 400 }); }
}
const identity = (req) => { const a = req.headers.authorization || ""; return a.startsWith("Bearer ") ? readJwt(a.slice(7)) : null; };   // null = anon (the publishable key alone is not a user)
const rowsOf = (r) => r.rows;

async function rpc(req, res, fn) {
  if (!RPCS.has(fn)) return send(res, 404, { message: "no such function" });
  const args = await readBody(req);
  if (!args || typeof args !== "object" || Array.isArray(args) || !Object.keys(args).every((k) => IDENT.test(k))) return send(res, 400, { message: "bad arguments" });
  const keys = Object.keys(args);
  const [s, out] = await run(identity(req), async (c) => {
    const named = keys.map((k, i) => `${qi(k)} => $${i + 1}`).join(", ");
    const r = await c.query(`select * from public.${qi(fn)}(${named})`, keys.map((k) => (args[k] !== null && typeof args[k] === "object" && !(Array.isArray(args[k]) && ARRAY_PARAMS.has(k)) ? JSON.stringify(args[k]) : args[k])));
    const cols = r.fields.map((f) => f.name);
    if (cols.length === 1 && cols[0] === fn) return r.rows.length && r.rows[0][fn] !== "" ? r.rows[0][fn] : null;
    return r.rows;
  });
  send(res, s, out);
}

async function table(req, res, method, u) {
  const name = u.pathname.slice("/rest/v1/".length);
  if (!TABLES.has(name)) return send(res, 404, { message: "no such table" });
  const q = u.searchParams; const filters = [...q.entries()].filter(([k]) => k !== "select" && k !== "order");
  for (const [k, v] of filters) if (!IDENT.test(k) || !v.startsWith("eq.")) return send(res, 400, { message: "only eq filters" });
  const params = filters.map(([, v]) => v.slice(3)); const where = filters.length ? " where " + filters.map(([k], i) => `${qi(k)} = $${i + 1}`).join(" and ") : "";
  const tbl = `public.${qi(name)}`; let s, out;
  if (method === "GET" && name === "workspace_members" && EMBED.test(q.get("select") || "")) {
    const mw = filters.length ? " where " + filters.map(([k], i) => `m.${qi(k)} = $${i + 1}`).join(" and ") : "";   // the agent's membership read with its embedded workspace
    [s, out] = await run(identity(req), async (c) => rowsOf(await c.query(`select jsonb_build_object('workspace', jsonb_build_object('id', w.id, 'code', w.code, 'name', w.name, 'tenant_id', w.tenant_id)) as j from public.workspace_members m join public.workspaces w on w.id = m.workspace_id${mw}`, params)).map((r) => r.j));
  } else if (method === "GET") {
    [s, out] = await run(identity(req), async (c) => rowsOf(await c.query(`select * from ${tbl}${where}`, params)));
  } else if (method === "POST" || method === "PATCH") {
    const b = await readBody(req); const cols = Object.keys(b);
    if (!cols.length || !cols.every((k) => IDENT.test(k))) return send(res, 400, { message: "bad body" });
    const vals = cols.map((k) => (b[k] !== null && typeof b[k] === "object" ? JSON.stringify(b[k]) : b[k]));
    if (method === "POST") [s, out] = await run(identity(req), async (c) => rowsOf(await c.query(`insert into ${tbl} (${cols.map(qi).join(", ")}) values (${cols.map((_, i) => `$${i + 1}`).join(", ")}) returning *`, vals)));
    else {
      const shifted = filters.map(([k], i) => `${qi(k)} = $${cols.length + i + 1}`).join(" and ");
      [s, out] = await run(identity(req), async (c) => rowsOf(await c.query(`update ${tbl} set ${cols.map((k, i) => `${qi(k)} = $${i + 1}`).join(", ")}${filters.length ? " where " + shifted : ""} returning *`, [...vals, ...params])));
    }
  } else {
    [s, out] = await run(identity(req), async (c) => rowsOf(await c.query(`delete from ${tbl}${where} returning *`, params)));
  }
  send(res, s === 200 && method === "POST" ? 201 : s, out);
}

async function object(res, req, name) {
  const notFound = () => send(res, 404, { message: "Object not found" });
  if (!existsSync(OBJECTS) || !OBJ.test(name)) return notFound();
  const [s, out] = await run(identity(req), async (c) => rowsOf(await c.query("select 1 from storage.objects where bucket_id = 'evidence' and name = $1", [name])));
  if (s !== 200 || !out.length) return s === 200 ? notFound() : send(res, s, out);
  const file = path.join(OBJECTS, name);
  try { const real = realpathSync(file); if (!real.startsWith(realpathSync(OBJECTS) + path.sep) || !statSync(real).isFile()) return notFound(); send(res, 200, readFileSync(real), "image/png"); } catch { notFound(); }
}

const auth = authRoutes({ withDb, makeJwt, makeRefresh, readRefresh, accessTtl: ACCESS_TTL, readBody, send, identity, origin: () => `http://${HOST}:${PORT}` });

async function handle(req, res) {
  const u = new URL(req.url, `http://${HOST}:${PORT}`); const method = req.method;
  if (method === "GET" && STATIC.has(u.pathname)) { const n = STATIC.get(u.pathname); return send(res, 200, renderFile(n, "demo"), TYPES[path.extname(n)]); }
  if (u.pathname.startsWith("/auth/v1/") || u.pathname === "/dev/mail") { if (await auth(req, res, u)) return; return send(res, 404, { message: "not found" }); }
  if (u.pathname.startsWith("/rest/v1/rpc/") && method === "POST") return rpc(req, res, u.pathname.slice("/rest/v1/rpc/".length));
  if (u.pathname.startsWith("/rest/v1/") && ["GET", "POST", "PATCH", "DELETE"].includes(method)) return table(req, res, method, u);
  if (method === "GET" && u.pathname.startsWith(STORAGE)) return object(res, req, u.pathname.slice(STORAGE.length));
  send(res, 404, { message: "not found" });
}

const server = http.createServer(async (req, res) => {
  const t0 = process.hrtime.bigint();
  res.on("finish", () => console.log(`${new Date().toISOString().slice(11, 23)}  ${req.method.padEnd(6)} ${new URL(req.url, "http://x").pathname}  ${res.statusCode}  ${(Number(process.hrtime.bigint() - t0) / 1e6).toFixed(1)} ms`));
  try { await handle(req, res); }
  catch (e) { if (!res.headersSent) send(res, e.status || 500, { message: e.status ? e.message : "internal error" }); else res.end(); }
});

async function preflight() {
  try { assertLoopback(DATABASE_URL); } catch (e) { return fail(e.message); }
  try {
    const r = await pool.query("select to_regclass('public.workspaces') as w, to_regclass('auth.users') as u, (select count(*)::int from public.tenants) as t").catch(async (e) => { if (e.code === "42P01") return { rows: [{ w: null }] }; throw e; });
    if (!r.rows[0].w || !r.rows[0].u) return fail(`the database is reachable but has no schema.\n  Run once:  npm run db:setup   then   npm run db:seed`);
    return { tenants: r.rows[0].t };
  } catch (e) {
    return fail(`cannot connect to the local database (${new URL(DATABASE_URL).host}${new URL(DATABASE_URL).pathname}): ${e.code || e.message}\n  One-time setup, then start:\n    npm run db:start && npm run db:setup && npm run db:seed\n  After a reboot only:  npm run db:start   (then npm run dev:local)\n  Or set DATABASE_URL to another LOOPBACK PostgreSQL that already has the schema.`);
  }
}
function fail(msg) { console.error(`\nCannot start the local dev server (npm run dev:local):\n  ${msg}\n`); process.exit(1); }

const info = await preflight();
server.listen(PORT, HOST, () => {
  const u = new URL(DATABASE_URL);
  console.log(`\nKeyRing web portal (local development)\n  App:        http://${HOST}:${PORT}/\n  API target: http://${HOST}:${PORT}/  (Auth /auth/v1, data /rest/v1, files /storage/v1) -> PostgreSQL ${u.host}${u.pathname}  [local; the hosted project is never contacted]`);
  console.log(`  Local mail: http://${HOST}:${PORT}/dev/mail  (nothing is ever sent)\n  Network:    open DevTools -> Network and filter by "auth" or "rest" to inspect the requests. This terminal logs method, path, status and time only.`);
  if (!info.tenants) console.log("  Note: the database has no data yet. Run `npm run db:seed` for the synthetic demo accounts.");
  console.log("  Stop:       Ctrl+C\n");
});
server.on("error", (e) => fail(e.code === "EADDRINUSE" ? `port ${PORT} is in use (set PORT=...)` : e.message));
for (const sig of ["SIGINT", "SIGTERM"]) process.on(sig, () => { console.log(`\n${sig}: stopping`); server.close(); pool.end().finally(() => process.exit(0)); setTimeout(() => process.exit(0), 1500).unref(); });
