// Acceptance of the EXPLICIT local-database mode (`npm run dev:local`), from a CLEAN CHECKOUT directory:  node web/test/dev_workflow.mjs <checkout-dir>
// The checkout must already have run `npm ci`. This test then follows the documented path: db:start, db:setup, db:seed (one-time, explicit), `npm run dev`
// (plain, no shell wrapper), real Chromium: sign in with a synthetic account, load a workspace, and list the real Auth and API requests Network shows.
// It also checks the terminal log (method, path, status, time; no bodies, secrets or query strings) and that Ctrl+C stops the server. Ports: app 8791, database 54331.
import { spawn, spawnSync } from "node:child_process";
import { readFileSync, existsSync, mkdirSync } from "node:fs";
import net from "node:net";
import path from "node:path";
import { launchChrome, newPage, sleep } from "./cdp.mjs";

const DIR = path.resolve(process.argv[2] || "."); const SHOTS = process.argv[3]; if (SHOTS) mkdirSync(SHOTS, { recursive: true });
const APP = 8791, ENV = { ...process.env, PORT: String(APP), LOCAL_DB_PORT: "54331" }; delete ENV.DATABASE_URL;
const BASE = `http://127.0.0.1:${APP}`;
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const npm = (...a) => spawnSync("npm", a, { cwd: DIR, env: ENV, encoding: "utf8" });
const portOpen = (port) => new Promise((res) => { const s = net.connect(port, "127.0.0.1"); s.on("connect", () => { s.destroy(); res(true); }); s.on("error", () => res(false)); });

check("package.json is at the repository root and `npm run dev` and `npm run dev:local` are plain node (no shell wrapper)", (() => { const p = JSON.parse(readFileSync(path.join(DIR, "package.json"), "utf8")); return p.scripts["dev:local"] === "node web/dev/local-server.mjs" && p.scripts.dev === "node web/dev/server.mjs" && !/\b(sh|bash|zsh)\b|\.sh/.test(p.scripts.dev + p.scripts["dev:local"]); })());
check("node_modules is present from `npm ci` and no database state exists yet", existsSync(path.join(DIR, "node_modules", "pg")) && !existsSync(path.join(DIR, ".local")));

// 1. plain `npm run dev` with no database must refuse, with the setup commands, and must not create anything
let r = npm("run", "dev:local");
check("npm run dev:local with no database exits non-zero and says exactly what to run", r.status !== 0 && /npm run db:start && npm run db:setup && npm run db:seed/.test(r.stderr) && /ECONNREFUSED/.test(r.stderr), r.stderr.slice(-300));
check("... and it did not start or create a database", !existsSync(path.join(DIR, ".local")));

// 2. explicit one-time setup
check("db:start", npm("run", "db:start").status === 0);
r = npm("run", "dev:local"); check("npm run dev:local on an empty database refuses and names db:setup / db:seed", r.status !== 0 && /npm run db:setup/.test(r.stderr), r.stderr.slice(-200));
check("db:setup applies every migration", /applied the local stand-ins and \d+ migrations/.test(npm("run", "db:setup").stdout));
check("db:seed creates synthetic data", /seeded synthetic data: 7 accounts/.test(npm("run", "db:seed").stdout));
check("passwords file is mode 0600", (readFileSync(path.join(DIR, ".local/passwords.json")), (spawnSync("stat", ["-c", "%a", path.join(DIR, ".local/passwords.json")], { encoding: "utf8" }).stdout.trim() === "600")));
const PW = JSON.parse(readFileSync(path.join(DIR, ".local/passwords.json"), "utf8"));

// 3. plain npm run dev, in its own process group so Ctrl+C reaches the whole tree like in a terminal
const dev = spawn("npm", ["run", "dev:local"], { cwd: DIR, env: ENV, detached: true, stdio: ["ignore", "pipe", "pipe"] });
let log = ""; dev.stdout.on("data", (d) => (log += d)); dev.stderr.on("data", (d) => (log += d));
for (let i = 0; i < 60 && !/Stop:/.test(log); i++) await sleep(250);
check("startup prints the app URL, the API target and how to stop (dev:local)", log.includes(`App:        ${BASE}/`) && /API target: http:\/\/127\.0\.0\.1:8791\/.*PostgreSQL 127\.0\.0\.1:54331/.test(log) && /Ctrl\+C/.test(log), log);
check("startup says the hosted project is never contacted and does not mention a key or password", /never contacted/.test(log) && !/sb_publishable|password:|apikey/i.test(log));

const chrome = await launchChrome({ port: 9343, profile: "/tmp/hub-chrome-devwf" });
let token = null, anonKey = null; const seen = [];
try {
  const p = await newPage(chrome); await p.send("Network.enable");
  const byId = new Map();
  p.on("Network.requestWillBeSent", (e) => { const u = new URL(e.request.url); byId.set(e.requestId, { method: e.request.method, origin: u.origin, path: u.pathname, type: e.type, headers: e.request.headers, query: u.search }); });
  p.on("Network.responseReceived", (e) => { const q = byId.get(e.requestId); if (q) { q.status = e.response.status; seen.push(q); } });
  await p.send("Page.navigate", { url: BASE + "/" });
  await p.waitFor("!!document.querySelector('[data-testid=\"email\"]')");
  await p.eval(`(()=>{ document.querySelector('[data-testid="email"]').value=${JSON.stringify("eli@example.test")}; document.querySelector('[data-testid="password"]').value=${JSON.stringify(PW["eli@example.test"])}; document.querySelector('[data-testid="signin"]').click(); })()`);
  check("synthetic sign-in succeeds in the browser", await p.waitFor("!!document.querySelector('[data-testid=\"workspace-list\"]')"));
  await p.eval("document.querySelector('[data-testid=\"workspace\"] h2 a').click()");
  check("the workspace loads (announcements visible)", await p.waitFor("!!document.querySelector('[data-testid=\"feed\"]')"));
  await sleep(400);
  const fetches = seen.filter((q) => q.type === "Fetch" || q.type === "XHR");
  console.log("\n  Requests DevTools -> Network shows (type Fetch/XHR):"); for (const q of fetches) console.log(`    ${q.method.padEnd(5)} ${q.path}  ${q.status}`);
  console.log();
  const tok = fetches.find((q) => q.path === "/auth/v1/token");
  check("Network shows the real Auth request: POST /auth/v1/token -> 200", !!tok && tok.method === "POST" && tok.status === 200 && tok.query === "?grant_type=password");
  check("Network shows the API requests: hub_my_workspaces, then the workspace's People and announcements", ["hub_my_workspaces", "hub_list_announcements", "hub_people"].every((f) => fetches.some((q) => q.path === "/rest/v1/rpc/" + f && q.status === 200)));
  check("every request goes to the local app origin only (no hosted project, no third party)", seen.every((q) => q.origin === BASE), JSON.stringify([...new Set(seen.map((q) => q.origin))]));
  const apiReq = fetches.find((q) => q.path === "/rest/v1/rpc/hub_my_workspaces"); token = (apiReq.headers.Authorization || apiReq.headers.authorization || "").replace("Bearer ", ""); anonKey = apiReq.headers.apikey;
  check("the API requests carry the user's bearer token and the local key (visible in Network headers, as intended for debugging)", token.split(".").length === 3 && anonKey === "local-demo-publishable-key");
  if (SHOTS) await p.shot(SHOTS, "n1-signed-in");
} catch (err) { check("workflow completed without an unexpected error", false, String(err && err.stack || err)); }
finally { await chrome.close(); }
await sleep(300);

// 3b. the whole workspace-administration journey (sign-up, confirm, create, invite, accept, transfer, tasks) against THIS dev server
const adm = spawnSync("node", ["web/test/e2e_admin.mjs", ...(SHOTS ? [SHOTS] : [])], { cwd: DIR, env: { ...ENV, HUB_URL: BASE }, encoding: "utf8", timeout: 240000 });
const admOut = (adm.stdout || "") + (adm.stderr || ""); console.log(admOut.split("\n").filter((l) => /^(FAIL|PASS 7|\d+\/\d+ )|^    (POST|GET)/.test(l)).join("\n"));
check("the administration acceptance journey passes against `npm run dev:local` (sign-up, workspace, invitations, roles, transfer, tasks)", adm.status === 0 && /\d+\/\d+ workspace-administration acceptance checks passed/.test(admOut), admOut.slice(-400));
await sleep(300);

// 4. terminal log: method, path, status, time; nothing sensitive
const lines = log.split("\n").filter((l) => /^\d\d:\d\d:\d\d\.\d{3}\s+(GET|POST|PATCH|DELETE)/.test(l));
check("terminal shows request summaries: method, path, status, elapsed ms", lines.some((l) => /POST\s+\/auth\/v1\/token\s+200\s+[\d.]+ ms/.test(l)) && lines.some((l) => /POST\s+\/rest\/v1\/rpc\/hub_my_workspaces\s+200\s+[\d.]+ ms/.test(l)), lines.slice(0, 5).join("\n"));
const must = ["/auth/v1/signup", "/auth/v1/verify", "/auth/v1/token", "/rest/v1/rpc/ws_create", "/rest/v1/rpc/ws_invite", "/rest/v1/rpc/ws_invite_accept", "/rest/v1/rpc/ws_transfer_ownership", "/rest/v1/rpc/task_create", "/rest/v1/rpc/task_submit", "/rest/v1/rpc/task_review"];
check("terminal shows summaries for the Auth, workspace, invitation and task requests of the journey", must.every((pth) => lines.some((l) => l.includes(pth + " ") && /\s(200|403)\s/.test(l))), must.filter((pth) => !lines.some((l) => l.includes(pth + " "))).join(","));
check("terminal log has no invitation or confirmation token, password, or email address", !/correct-horse|\/#\/(invite|confirm)|@example\.test|[0-9a-f]{48}/.test(log));
check("terminal log has no query strings (grant_type etc.), bodies, bearer token, key value or password", !lines.some((l) => l.includes("?")) && !log.includes(token || "∅") && !log.includes(PW["eli@example.test"]) && !/local-demo-publishable-key|Authorization|Bearer|"password"|"email"/.test(log));

// 5. Ctrl+C
process.kill(-dev.pid, "SIGINT");
const exited = await Promise.race([new Promise((r) => dev.on("exit", () => r(true))), sleep(5000).then(() => false)]);
await sleep(300);
check("Ctrl+C (SIGINT to the process group) stops npm run dev:local and frees the port", exited && !(await portOpen(APP)), String(exited));
npm("run", "db:stop");
check("db:stop stops the database; data is kept", !(await portOpen(54331)) && existsSync(path.join(DIR, ".local/pg/data")));
console.log(`\n${total - failed}/${total} clean-checkout dev-workflow checks passed`); process.exit(failed ? 1 : 0);
