// Local development database for the web portal: EXPLICIT commands only. `npm run dev` (the hosted default) never calls any of this; `npm run dev:local` needs it.
//   npm run db:start   one-time initdb (.local/pg/data) if needed, then start PostgreSQL on 127.0.0.1:54329 (loopback only)
//   npm run db:setup   apply the local Supabase stand-ins and every migration in supabase/migrations to an EMPTY database
//   npm run db:seed    load the synthetic demo data and create the synthetic Auth accounts (passwords: .local/passwords.json, mode 0600)
//   npm run db:stop | db:status | db:reset (reset deletes .local/pg and .local/objects)
// Refuses any non-loopback target. Synthetic data only; never point this at a real project.
import { spawnSync } from "node:child_process";
import { existsSync, mkdirSync, readFileSync, readdirSync, rmSync, writeFileSync, chmodSync } from "node:fs";
import crypto from "node:crypto";
import zlib from "node:zlib";
import path from "node:path";
import { fileURLToPath } from "node:url";
import pg from "pg";

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../..");
export const LOCAL = path.join(ROOT, ".local");
const DATA = path.join(LOCAL, "pg", "data"), SOCK = path.join(LOCAL, "pg");
export const PORT = Number(process.env.LOCAL_DB_PORT || 54329);
export const DEFAULT_URL = `postgres://postgres@127.0.0.1:${PORT}/postgres`;

export function pgBin() {
  if (process.env.PGBIN) return process.env.PGBIN;
  const base = "/usr/lib/postgresql";
  if (existsSync(base)) { const v = readdirSync(base).filter((x) => /^\d+$/.test(x)).sort((a, b) => b - a)[0]; if (v) return path.join(base, v, "bin"); }
  return "";   // fall back to PATH
}
const bin = (n) => (pgBin() ? path.join(pgBin(), n) : n);
export function assertLoopback(url) {
  const u = new URL(url);
  if (!["127.0.0.1", "localhost", "::1", "[::1]", ""].includes(u.hostname) && !u.searchParams.get("host")?.startsWith("/")) {
    throw new Error(`refusing database host '${u.hostname}': the web portal's development tools only talk to a loopback or socket PostgreSQL (never a hosted project)`);
  }
}
export async function connect(url = process.env.DATABASE_URL || DEFAULT_URL) {
  assertLoopback(url);
  const c = new pg.Client({ connectionString: url }); await c.connect(); return c;
}
const run = (cmd, args, opts = {}) => { const r = spawnSync(cmd, args, { encoding: "utf8", ...opts }); if (r.error) throw new Error(`cannot run ${cmd}: ${r.error.message} (set PGBIN to your PostgreSQL bin directory)`); return r; };
export function dbRunning() { return existsSync(path.join(DATA, "postmaster.pid")) && run(bin("pg_ctl"), ["-D", DATA, "status"]).status === 0; }

export function hashPassword(pw) { const salt = crypto.randomBytes(16); return `scrypt$${salt.toString("hex")}$${crypto.scryptSync(pw, salt, 32).toString("hex")}`; }

async function sqlFile(c, file) { await c.query(readFileSync(file, "utf8")); }

const USERS = [["maya", "d1"], ["eli", "d2"], ["ana", "d3"], ["sam", "d4"], ["olive", "d5"], ["nina", "d6"], ["newt", "d7"]];
const uid = (s) => `00000000-0000-4000-8000-0000000000${s}`;

// Synthetic PNGs for the screenshot demo (a pattern with the word SYNTHETIC; no real screen content).
const FONT = { S: ["01111", "10000", "01110", "00001", "11110"], Y: ["10001", "01010", "00100", "00100", "00100"], N: ["10001", "11001", "10101", "10011", "10001"], T: ["11111", "00100", "00100", "00100", "00100"],
  H: ["10001", "10001", "11111", "10001", "10001"], E: ["11111", "10000", "11110", "10000", "11111"], I: ["11111", "00100", "00100", "00100", "11111"], C: ["01111", "10000", "10000", "10000", "01111"] };
function png(name) {
  const w = 320, h = 180, seed = crypto.createHash("sha256").update(name).digest(); const base = [60 + seed[0] % 120, 60 + seed[1] % 120, 90 + seed[2] % 120];
  const px = Array.from({ length: h }, (_, y) => Array.from({ length: w }, (_, x) => [Math.min(255, base[0] + (y / 3 | 0)), Math.min(255, base[1] + (x / 4 | 0)), base[2]]));
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) { if ((x + y) % 48 < 4) px[y][x] = [255, 255, 255]; if (x < 3 || y < 3 || x >= w - 3 || y >= h - 3) px[y][x] = [20, 20, 30]; }
  const x0 = 22, y0 = 76, sc = 4;
  [..."SYNTHETIC"].forEach((ch, ci) => FONT[ch].forEach((row, ry) => [...row].forEach((bit, rx) => { if (bit === "1") for (let dy = 0; dy < sc; dy++) for (let dx = 0; dx < sc; dx++) px[y0 + ry * sc + dy][x0 + ci * 6 * sc + rx * sc + dx] = [255, 255, 255]; })));
  const raw = Buffer.concat(px.map((row) => Buffer.concat([Buffer.from([0]), Buffer.from(row.flat())])));
  const crcTable = Array.from({ length: 256 }, (_, n) => { let c = n; for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1; return c >>> 0; });
  const crc = (b) => { let c = 0xffffffff; for (const x of b) c = crcTable[(c ^ x) & 255] ^ (c >>> 8); return (c ^ 0xffffffff) >>> 0; };
  const chunk = (t, d) => { const len = Buffer.alloc(4); len.writeUInt32BE(d.length); const td = Buffer.concat([Buffer.from(t), d]); const c = Buffer.alloc(4); c.writeUInt32BE(crc(td)); return Buffer.concat([len, td, c]); };
  const ihdr = Buffer.alloc(13); ihdr.writeUInt32BE(w, 0); ihdr.writeUInt32BE(h, 4); ihdr[8] = 8; ihdr[9] = 2;
  return Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), chunk("IHDR", ihdr), chunk("IDAT", zlib.deflateSync(raw, { level: 9 })), chunk("IEND", Buffer.alloc(0))]);
}
export async function writeObjects(c, dir) {
  const { rows } = await c.query("select name from storage.objects where bucket_id = 'evidence'"); let n = 0;
  for (const { name } of rows) {
    if (!/^[0-9a-f-]{36}\/[0-9a-f-]{36}\/[0-9a-f-]{36}\.png$/.test(name)) continue;
    const p = path.join(dir, name); mkdirSync(path.dirname(p), { recursive: true }); writeFileSync(p, png(name)); n++;
  }
  return n;
}

export async function setup(c) {
  const { rows } = await c.query("select to_regclass('public.workspaces') as t, to_regclass('auth.users') as u");
  if (rows[0].t || rows[0].u) throw new Error("this database already has the schema (run `npm run db:reset` to start over)");
  await sqlFile(c, path.join(ROOT, "supabase/tests/local_stub.sql"));
  const dir = path.join(ROOT, "supabase/migrations"); const files = readdirSync(dir).filter((f) => f.endsWith(".sql")).sort();
  for (const f of files) { try { await sqlFile(c, path.join(dir, f)); } catch (e) { throw new Error(`migration ${f} failed: ${e.message}`); } }
  return files.length;
}
export async function seed(c, { passwordsFile, objectsDir }) {
  const { rows } = await c.query("select count(*)::int n from public.tenants");
  if (rows[0].n) throw new Error("the database already has data (run `npm run db:reset` to start over)");
  await sqlFile(c, path.join(ROOT, "web/dev/seed.sql"));
  const pw = {};
  for (const [name, s] of USERS) {
    const email = `${name}@example.test`; pw[email] = crypto.randomBytes(12).toString("base64url");
    await c.query("insert into auth.users (id, email, encrypted_password, email_confirmed_at) values ($1, $2, $3, now())", [uid(s), email, hashPassword(pw[email])]);
  }
  mkdirSync(path.dirname(passwordsFile), { recursive: true });
  writeFileSync(passwordsFile, JSON.stringify(pw, null, 1), { mode: 0o600 }); chmodSync(passwordsFile, 0o600);
  mkdirSync(objectsDir, { recursive: true, mode: 0o700 });
  return { users: USERS.length, images: await writeObjects(c, objectsDir) };
}

async function main() {
  const cmd = process.argv[2];
  const url = process.env.DATABASE_URL || DEFAULT_URL;
  try {
    if (cmd === "start") {
      if (dbRunning()) return console.log(`local PostgreSQL is already running on 127.0.0.1:${PORT}`);
      if (!existsSync(DATA)) {
        mkdirSync(SOCK, { recursive: true, mode: 0o700 });
        const r = run(bin("initdb"), ["-D", DATA, "-U", "postgres", "-A", "trust", "-E", "UTF8"]); if (r.status) throw new Error(`initdb failed: ${r.stderr}`);
        console.log(`initialised ${path.relative(ROOT, DATA)}`);
      }
      const r = run(bin("pg_ctl"), ["-D", DATA, "-w", "-o", `-p ${PORT} -k ${SOCK} -c listen_addresses=127.0.0.1`, "-l", path.join(LOCAL, "pg", "postgres.log"), "start"]);
      if (r.status) throw new Error(`pg_ctl start failed: ${r.stderr || r.stdout}`);
      console.log(`local PostgreSQL started on 127.0.0.1:${PORT} (loopback only). Next: npm run db:setup (once), npm run db:seed (once), then npm run dev:local`);
    } else if (cmd === "setup") {
      const c = await connect(url); try { console.log(`applied the local stand-ins and ${await setup(c)} migrations`); } finally { await c.end(); }
    } else if (cmd === "seed") {
      const c = await connect(url);
      try { const r = await seed(c, { passwordsFile: process.env.PASSWORDS_FILE || path.join(LOCAL, "passwords.json"), objectsDir: process.env.OBJECTS_DIR || path.join(LOCAL, "objects") });
        console.log(`seeded synthetic data: ${r.users} accounts, ${r.images} synthetic images. Passwords: .local/passwords.json (mode 0600)`); } finally { await c.end(); }
    } else if (cmd === "stop") {
      if (!dbRunning()) return console.log("local PostgreSQL is not running");
      const r = run(bin("pg_ctl"), ["-D", DATA, "-m", "fast", "stop"]); if (r.status) throw new Error(r.stderr); console.log("local PostgreSQL stopped (data kept)");
    } else if (cmd === "reset") {
      if (dbRunning()) run(bin("pg_ctl"), ["-D", DATA, "-m", "immediate", "stop"]);
      rmSync(path.join(LOCAL, "pg"), { recursive: true, force: true }); rmSync(path.join(LOCAL, "objects"), { recursive: true, force: true }); rmSync(path.join(LOCAL, "passwords.json"), { force: true });
      console.log("deleted .local/pg, .local/objects and .local/passwords.json; start again with npm run db:start");
    } else if (cmd === "status") {
      console.log(`PostgreSQL ${dbRunning() ? "running" : "not running"} on 127.0.0.1:${PORT}`);
      if (dbRunning()) { const c = await connect(url); try { const { rows } = await c.query("select to_regclass('public.workspaces') is not null as schema, (select count(*)::int from public.tenants) as tenants"); console.log(`schema applied: ${rows[0].schema}; tenants: ${rows[0].tenants}`); } catch { console.log("schema applied: no"); } finally { await c.end(); } }
    } else { console.error("usage: node web/dev/localdb.mjs start|setup|seed|stop|reset|status"); process.exit(2); }
  } catch (e) { console.error("error:", e.message); process.exit(1); }
}
if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) main();
