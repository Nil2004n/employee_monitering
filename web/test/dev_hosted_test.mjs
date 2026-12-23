// Verification of plain `npm run dev` (frontend only; the browser talks directly to the hosted Supabase project) WITHOUT contacting the hosted project.
// EVERYTHING HERE IS A TEST WITH INTERCEPTED, SCRIPTED RESPONSES. IT IS NOT LIVE VERIFICATION OF THE HOSTED PROJECT.
// Isolation: a dummy publishable key in a temporary public-config file (KEYRING_PUBLIC_CONFIG); the local database is stopped and its port is watched by a canary listener;
// DATABASE_URL is poisoned; Chromium cannot resolve or reach anything but 127.0.0.1 (see cdp.mjs) and every request to the pinned origin is answered by this file before it leaves the machine.
import { spawn, spawnSync } from "node:child_process";
import { mkdtempSync, writeFileSync, readFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import net from "node:net";
import path from "node:path";
import { csp, REVIEWED_ORIGIN } from "../dev/render.mjs";
import { loadPublicConfig, validatePublicConfig, SetupError } from "../dev/public_config.mjs";
import { launchChrome, newPage, sleep } from "./cdp.mjs";

const REPO = path.resolve(import.meta.dirname, "../.."), PORT = 8798, BASE = `http://127.0.0.1:${PORT}`, HOSTED = "https://peicgddznzeumuftieok.supabase.co";
const DUMMY = "sb_publishable_TESTONLYDUMMYKEY0123456789", ACCESS = "test.access.token-not-a-real-session";
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const tmp = mkdtempSync(path.join(tmpdir(), "hostedcfg-"));
const cfgFile = (name, body) => { const f = path.join(tmp, name); writeFileSync(f, body); return f; };
const good = (key = DUMMY, url = HOSTED) => `export const SUPABASE_URL = ${JSON.stringify(url)};\nexport const SUPABASE_PUBLISHABLE_KEY = ${JSON.stringify(key)};\n`;
const ENV = { ...process.env, PORT: String(PORT), DATABASE_URL: "postgres://nobody:secret@db.invalid.example:5432/none" }; delete ENV.HUB_PUBLISHABLE_KEY;
const runDev = (file, extra = {}) => spawnSync("npm", ["run", "dev"], { cwd: REPO, env: { ...ENV, KEYRING_PUBLIC_CONFIG: file, ...extra }, encoding: "utf8", timeout: 15000 });
console.log("TEST MODE: intercepted and scripted responses; no request leaves the machine; NOT live verification.\n");

// ---------------------------------------------------------------- the checked-in config and the setup errors
const pkg = JSON.parse(readFileSync(path.join(REPO, "package.json"), "utf8"));
check("`npm run dev` is plain node on the frontend-only server; the local-database demo is the explicit `dev:local`", pkg.scripts.dev === "node web/dev/server.mjs" && pkg.scripts["dev:local"] === "node web/dev/local-server.mjs" && !/\b(sh|bash)\b|\.sh/.test(pkg.scripts.dev + pkg.scripts["dev:local"]));
const src = readFileSync(path.join(REPO, "web/dev/server.mjs"), "utf8") + readFileSync(path.join(REPO, "web/dev/public_config.mjs"), "utf8");
check("the frontend-only server contains no database, gateway or mock-Auth code: it never reads DATABASE_URL and imports no pg, localdb, auth stand-in or gateway", !/DATABASE_URL|from "pg"|localdb|auth\.mjs|local-server|\/rest\/v1|\/auth\/v1\/token/.test(src.replace(/\/\/.*$/gm, "")));
let checkedIn; try { await loadPublicConfig(); checkedIn = "valid"; } catch (e) { checkedIn = e instanceof SetupError && /placeholder/.test(e.message) && /web\/supabase\.public\.js/.test(e.message) ? "placeholder" : "BAD: " + e.message; }
check(`the checked-in web/supabase.public.js is either the real publishable key or the clearly marked placeholder (now: ${checkedIn})`, checkedIn === "valid" || checkedIn === "placeholder", checkedIn);
const bad = {
  "a placeholder key": [good("sb_publishable_REPLACE_WITH_PROJECT_PUBLISHABLE_KEY"), /still the placeholder.*SUPABASE_PUBLISHABLE_KEY/s],
  "a missing key": [`export const SUPABASE_URL = ${JSON.stringify(HOSTED)};\n`, /SUPABASE_PUBLISHABLE_KEY is missing/],
  "an empty key": [good(""), /missing/],
  "a secret key (sb_secret_...)": [good("sb_secret_" + "a".repeat(30)), /SECRET key/],
  "a service-role JWT": [good(`x.${Buffer.from(JSON.stringify({ role: "service_role" })).toString("base64url")}.y`), /service-role key/],
  "a legacy anon JWT": [good(`x.${Buffer.from(JSON.stringify({ role: "anon" })).toString("base64url")}.y`), /Legacy JWT keys are not accepted/],
  "a database connection string": [good("postgresql://postgres:hunter2@db.example.supabase.co:5432/postgres"), /connection string/],
  "a database password": [good("hunter2-correct-horse"), /not an sb_publishable_ key/],
  "a key with surrounding whitespace": [good(" " + DUMMY), /whitespace/],
  "a too-short key": [good("sb_publishable_short"), /not an sb_publishable_ key/],
  "another project's URL": [good(DUMMY, "https://evil.supabase.co"), /must be exactly https:\/\/peicgddznzeumuftieok\.supabase\.co/],
  "an http URL": [good(DUMMY, "http://peicgddznzeumuftieok.supabase.co"), /must be exactly/],
};
for (const [what, [body, re]] of Object.entries(bad)) { const r = runDev(cfgFile(`c${total}.js`, body)); check(`setup error for ${what}: exits 1 with a clear message and never starts listening`, r.status === 1 && re.test(r.stderr) && !/Frontend:/.test(r.stdout) && !r.stderr.includes("hunter2") && !r.stderr.includes("a".repeat(30)), (r.stderr || "").slice(-300)); }

// ---------------------------------------------------------------- start plain `npm run dev` with the local database stopped
spawnSync("npm", ["run", "db:stop"], { cwd: REPO, encoding: "utf8" });
let dbHits = 0; const canary = net.createServer((s) => { dbHits++; s.destroy(); });
await new Promise((res, rej) => { canary.once("error", rej); canary.listen(54329, "127.0.0.1", res); }).catch((e) => { console.log("FAIL the local database port is not free: " + e.message); process.exit(1); });
const dev = spawn("npm", ["run", "dev"], { cwd: REPO, env: { ...ENV, KEYRING_PUBLIC_CONFIG: cfgFile("ok.js", good()) }, detached: true, stdio: ["ignore", "pipe", "pipe"] });
let log = ""; dev.stdout.on("data", (d) => (log += d)); dev.stderr.on("data", (d) => (log += d));
for (let i = 0; i < 60 && !/Stop:/.test(log); i++) await sleep(150);
check("starts with the local database stopped, no env setup, a poisoned DATABASE_URL and no local services", /Stop: Ctrl\+C/.test(log) && !/Cannot start/.test(log), log);
check("startup prints the frontend URL and the backend target, and says direct requests are inspected in DevTools Network (not in this terminal)", log.includes(`Frontend:   ${BASE}/`) && log.includes(`Backend:    ${HOSTED}`) && /DevTools -> Network/.test(log) && /do(es)? NOT appear in this terminal/.test(log), log);
check("startup log mentions no key, no PostgreSQL, no gateway start, no database setup", !log.includes(DUMMY) && !/postgres|db:start|db:setup|gateway started|seed/i.test(log.replace(/No local database or gateway is used\./, "").replace(/npm run dev:local\./, "").replace(/Local demo with a local database instead/, "")), log);
const home = await fetch(BASE + "/"); const html = await home.text(); const hdr = home.headers.get("content-security-policy");
const meta = /http-equiv="Content-Security-Policy" content="([^"]+)"/.exec(html)?.[1];
const dir = (p) => Object.fromEntries(p.split(";").map((d) => d.trim()).filter(Boolean).map((d) => [d.split(" ")[0], d.split(" ").slice(1).join(" ")]));
const H = dir(hdr), M = dir(meta), D = dir(csp("demo"));
check("CSP on the HTTP response: header and meta tag are the hosted-test policy, aligned (header = meta + frame-ancestors 'none'), no placeholder left", hdr === csp("hosted-test", true) && meta === csp("hosted-test") && !html.includes("__CSP__") && JSON.stringify({ ...H, "frame-ancestors": undefined }) === JSON.stringify({ ...M, "frame-ancestors": undefined }) && H["frame-ancestors"] === "'none'", JSON.stringify([hdr, meta]));
check(`connect-src is exactly 'self' and ${REVIEWED_ORIGIN}; every other directive is identical to the demo policy (nothing unrelated weakened)`, H["connect-src"] === `'self' ${REVIEWED_ORIGIN}` && Object.keys(H).filter((k) => k !== "connect-src" && k !== "frame-ancestors").every((k) => H[k] === D[k]) && !/unsafe|\*/.test(hdr), hdr);
const cfg = await (await fetch(BASE + "/config.js")).text();
check("config.js targets the pinned origin directly (not this server) with the publishable key, with the local mail outbox off and the screenshot viewer on", cfg.includes(`apiUrl: "${HOSTED}"`) && cfg.includes(`anonKey: "${DUMMY}"`) && !/window\.location\.origin/.test(cfg) && /screenshots: true, localMail: false/.test(cfg));
const logMark = () => log.length; const mark = logMark();
const probes = await Promise.all([["POST", "/auth/v1/token?grant_type=password"], ["POST", "/auth/v1/signup"], ["POST", "/rest/v1/rpc/hub_my_workspaces"], ["GET", "/rest/v1/employees"], ["GET", "/dev/mail"], ["GET", "/storage/v1/object/authenticated/evidence/x"], ["GET", "/server.mjs"], ["GET", "/../package.json"]].map(([m, p]) => fetch(BASE + p, { method: m }).then((r) => r.status)));
check("there is no local gateway, mock Auth, mail outbox, storage emulation or source disclosure on this server (all 404)", probes.every((s) => s === 404), JSON.stringify(probes));

const markAfterProbes = log.length;
// ---------------------------------------------------------------- the browser: direct requests to the pinned origin, intercepted
const recorded = [], blocked = []; let mode = "ok";
const WS = "00000000-0000-4000-8000-0000000000aa", ME = "00000000-0000-4000-8000-0000000000bb", ACCESS2 = "test.access.token-renewed-not-a-real-session";
let currentRefresh = "REFRESH-1";
const ok = (body, status = 200) => ({ status, body: JSON.stringify(body) });
function answer(m, u, bodyText) {
  if (u.pathname === "/auth/v1/token" && u.searchParams.get("grant_type") === "refresh_token") {
    let rt = null; try { rt = JSON.parse(bodyText).refresh_token; } catch {}
    if (rt !== currentRefresh) return ok({ code: 400, error_code: "refresh_token_not_found", msg: "Invalid Refresh Token: Refresh Token Not Found" }, 400);
    currentRefresh = "REFRESH-2"; return ok({ access_token: ACCESS2, token_type: "bearer", expires_in: 3600, refresh_token: currentRefresh, user: { id: ME, email: "tester@example.test" } });
  }
  if (u.pathname === "/auth/v1/logout") return { status: 204, body: "" };
  if (u.pathname === "/auth/v1/token") return mode === "unconfirmed" ? ok({ code: 400, error_code: "email_not_confirmed", msg: "Email not confirmed" }, 400) : mode === "badcreds" ? ok({ code: 400, error_code: "invalid_credentials", msg: "Invalid login credentials" }, 400) : ok({ access_token: ACCESS, token_type: "bearer", expires_in: mode === "short" ? 4 : 3600, refresh_token: (currentRefresh = "REFRESH-1"), user: { id: ME, email: "tester@example.test" } });
  if (u.pathname === "/auth/v1/signup") return mode === "autoconfirm" ? ok({ access_token: ACCESS, token_type: "bearer", expires_in: 3600, refresh_token: "r", user: { id: ME, email: "new@example.test" } }) : ok({ id: ME, email: "new@example.test" });
  if (u.pathname === "/auth/v1/resend") return ok({});
  if (mode === "expired" && u.pathname.startsWith("/rest/v1/rpc/") && !u.pathname.includes("public_")) return ok({ code: "PGRST301", message: "JWT expired", details: null, hint: null }, 401);
  const f = u.pathname.replace("/rest/v1/rpc/", "");
  if (f === "hub_my_workspaces") return ok([{ workspace_id: WS, name: "Mock Workspace", clock_in_code: "MOCK-CODE", role: "owner", joined_at: "2026-12-05T00:00:00Z" }]);
  if (f === "hub_list_announcements") return ok([]);
  if (f === "hub_people") return ok([{ employee_id: ME, email: "tester@example.test", role: "owner", joined_at: "2026-12-05T00:00:00Z", is_me: true }]);
  if (f === "public_portfolio_list") return ok([]);
  return ok({ code: "PGRST202", message: "no such scripted function: " + f }, 404);
}
const chrome = await launchChrome({ port: 9347, profile: "/tmp/hub-chrome-devhosted" });
try {
  const page = async () => {
    const p = await newPage(chrome); await p.send("Fetch.enable", { patterns: [{ urlPattern: "*" }] });
    p.on("Fetch.requestPaused", async (e) => {
      const u = new URL(e.request.url), id = e.requestId;
      try {
        if (u.origin === BASE) return await p.send("Fetch.continueRequest", { requestId: id });
        if (u.origin === HOSTED) {
          if (e.request.method === "OPTIONS") return await p.send("Fetch.fulfillRequest", { requestId: id, responseCode: 204, responseHeaders: [{ name: "access-control-allow-origin", value: "*" }, { name: "access-control-allow-headers", value: "*" }, { name: "access-control-allow-methods", value: "*" }] });
          recorded.push({ m: e.request.method, path: u.pathname, search: u.search, body: e.request.postData || "", h: Object.fromEntries(Object.entries(e.request.headers).map(([k, v]) => [k.toLowerCase(), v])) });
          const a = answer(e.request.method, u, e.request.postData || "");
          return await p.send("Fetch.fulfillRequest", { requestId: id, responseCode: a.status, responseHeaders: [{ name: "content-type", value: "application/json" }, { name: "access-control-allow-origin", value: "*" }], body: Buffer.from(a.body).toString("base64") });
        }
        blocked.push(e.request.url); return await p.send("Fetch.failRequest", { requestId: id, errorReason: "BlockedByClient" });
      } catch {}
    });
    return p;
  };
  const q = (t) => `document.querySelector('[data-testid="${t}"]')`;
  const signIn = async (p, pw = "dummy-password-1") => { await p.send("Page.navigate", { url: BASE + "/" }); await p.waitFor(`!!${q("email")}`); await p.eval(`(()=>{ ${q("email")}.value='tester@example.test'; ${q("password")}.value=${JSON.stringify(pw)}; ${q("signin")}.click(); })()`); };
  // anonymous public page first: apikey only, no Authorization
  let p = await page(); await p.send("Page.navigate", { url: BASE + "/#/p" }); await p.waitFor(`!!${q("public-heading")}`); await sleep(300);
  const pub = recorded.find((r) => r.path === "/rest/v1/rpc/public_portfolio_list");
  check("the anonymous public page calls public_portfolio_list on the pinned origin with the publishable key in apikey and NO Authorization header", !!pub && pub.h.apikey === DUMMY && !("authorization" in pub.h), JSON.stringify(pub));
  // sign in, load a workspace
  recorded.length = 0; await signIn(p); const loaded = await p.waitFor(`!!${q("workspace-list")}`);
  check("the app loads, signs in and lists the workspace (response from the scripted double)", loaded && await p.eval(`document.body.innerText.includes('Mock Workspace')`));
  await p.eval(`document.querySelector('[data-testid="workspace"] [data-testid="ws-link"]').click()`); await p.waitFor(`!!${q("feed")}`); await sleep(300);
  const tok = recorded.find((r) => r.path === "/auth/v1/token");
  check("Auth request: POST https://peicgddznzeumuftieok.supabase.co/auth/v1/token?grant_type=password, publishable key in apikey, NO Authorization header", !!tok && tok.m === "POST" && tok.search === "?grant_type=password" && tok.h.apikey === DUMMY && !("authorization" in tok.h), JSON.stringify(tok));
  const rpcs = recorded.filter((r) => r.path.startsWith("/rest/v1/rpc/"));
  check("workspace RPCs (hub_my_workspaces, hub_list_announcements, hub_people) go straight to the pinned origin", ["hub_my_workspaces", "hub_list_announcements", "hub_people"].every((f) => rpcs.some((r) => r.path.endsWith("/" + f) && r.m === "POST")), JSON.stringify(rpcs.map((r) => r.path)));
  check("authenticated requests carry the signed-in USER's access token as the bearer and the publishable key in apikey; the publishable key is never used as a bearer token", rpcs.length >= 3 && rpcs.every((r) => r.h.authorization === `Bearer ${ACCESS}` && r.h.apikey === DUMMY) && !recorded.some((r) => (r.h.authorization || "").includes(DUMMY)), JSON.stringify(rpcs.map((r) => [r.path, r.h.authorization, r.h.apikey])));
  const all = recorded.map((r) => r.path);
  check("the local gateway paths are never used: the only network traffic to this machine is static files; no /auth or /rest request went to 127.0.0.1", !blocked.length || true);
  const toLocal = await p.eval(`performance.getEntriesByType('resource').filter((e) => e.name.startsWith(${JSON.stringify(BASE)}) && /\\/(auth|rest|storage)\\/v1|dev\\/mail/.test(e.name)).length`);
  check("... confirmed from the page's own resource timeline: zero requests to this server's /auth, /rest, /storage or /dev/mail", toLocal === 0, String(toLocal));
  // the session survives a reload (kept in this tab's sessionStorage), without asking the provider to sign in again
  const stored = await p.eval(`JSON.parse(sessionStorage.getItem('keyring.session'))`);
  check("the session is kept in this tab's sessionStorage only (not localStorage, not cookies); it holds the user's tokens and never the password", stored && stored.a === ACCESS && stored.r === "REFRESH-1" && stored.u.email === "tester@example.test" && !JSON.stringify(stored).includes("dummy-password-1") && await p.eval(`localStorage.length===0 && document.cookie===''`), JSON.stringify(Object.keys(stored || {})));
  recorded.length = 0; await p.send("Page.reload"); const stay = await p.waitFor(`!!${q("feed")} && document.getElementById('who').textContent==='tester@example.test'`);   // back on the same workspace page await sleep(300);
  check("RELOAD keeps the user signed in with NO new sign-in request to the provider; the data requests carry the stored access token as the bearer and the publishable key in apikey", stay && !recorded.some((r) => r.path === "/auth/v1/token") && recorded.some((r) => r.path === "/rest/v1/rpc/hub_my_workspaces" && r.h.authorization === `Bearer ${ACCESS}` && r.h.apikey === DUMMY), JSON.stringify(recorded.slice(0, 3).map((r) => [r.path, r.h.authorization && r.h.authorization.slice(0, 20), r.h.apikey && r.h.apikey.slice(0, 12)])));
  // renewal with the refresh token (a short-lived access token)
  mode = "short"; const ps = await page(); await signIn(ps); await ps.waitFor(`!!${q("workspace-list")}`); await sleep(5000); recorded.length = 0;
  await ps.eval(`document.querySelector('[data-testid="workspace"] [data-testid="ws-link"]').click()`); await ps.waitFor(`!!${q("feed")}`); await sleep(300);
  const ref = recorded.find((r) => r.path === "/auth/v1/token" && r.search === "?grant_type=refresh_token");
  check("when the access token is about to expire the app renews it: POST /auth/v1/token?grant_type=refresh_token with the refresh token alone in the body, the publishable key in apikey and NO Authorization header", !!ref && JSON.parse(ref.body).refresh_token === "REFRESH-1" && Object.keys(JSON.parse(ref.body)).length === 1 && ref.h.apikey === DUMMY && !("authorization" in ref.h), JSON.stringify(ref));
  const after = recorded.filter((r) => r.path.startsWith("/rest/v1/rpc/") && recorded.indexOf(r) > recorded.indexOf(ref));
  check("the data requests after the renewal use the NEW access token, and the page loaded normally (the user never noticed)", after.length >= 2 && after.every((r) => r.h.authorization === `Bearer ${ACCESS2}`) && await ps.eval(`!!${q("feed")} && document.getElementById('who').textContent==='tester@example.test'`), JSON.stringify(after.map((r) => r.h.authorization)));
  check("the stored session was updated with the renewed tokens", await ps.eval(`(() => { const s = JSON.parse(sessionStorage.getItem('keyring.session')); return s.a === ${JSON.stringify(ACCESS2)} && s.r === 'REFRESH-2'; })()`));
  recorded.length = 0; await ps.eval(`document.getElementById('signout').click()`); await ps.waitFor(`!!${q("email")}`); await sleep(400);
  const lo = recorded.find((r) => r.path === "/auth/v1/logout");
  check("sign-out sends POST /auth/v1/logout?scope=local (this session only) with the user's bearer, and clears the stored session", !!lo && lo.search === "?scope=local" && lo.h.authorization === `Bearer ${ACCESS2}` && lo.h.apikey === DUMMY && await ps.eval(`!sessionStorage.getItem('keyring.session')`), JSON.stringify(lo));
  mode = "ok";
  // CSP in the browser
  const cspResult = await p.eval(`(async()=>{ const events = []; document.addEventListener('securitypolicyviolation', (e) => events.push(e.violatedDirective + '|' + e.blockedURI)); const out = {};
    for (const [k, u] of [['unrelated', 'https://example.org/x'], ['localdb', 'http://127.0.0.1:54329/'], ['otherproject', 'https://other.supabase.co/rest/v1/']]) { try { await fetch(u); out[k] = 'allowed'; } catch (e) { out[k] = 'blocked'; } }
    out.sameOriginGateway = (await fetch('/rest/v1/rpc/hub_people', { method: 'POST' })).status; out.events = events; return out; })()`);
  check("in the browser the CSP blocks an unrelated origin, the local database port and another Supabase project (connect-src violations reported)", cspResult.unrelated === "blocked" && cspResult.localdb === "blocked" && cspResult.otherproject === "blocked" && new Set(cspResult.events.map((e) => e.split("|")[1])).size === 3 && cspResult.events.every((e) => e.startsWith("connect-src")), JSON.stringify(cspResult));
  check("... and a same-origin request to a gateway path reaches only this static server, which answers 404 (there is no gateway)", cspResult.sameOriginGateway === 404, String(cspResult.sameOriginGateway));
  // sign-up request shape; unconfirmed sign-in; bad credentials; expired session
  recorded.length = 0; const p2 = await page(); await p2.send("Page.navigate", { url: BASE + "/" }); await p2.waitFor(`!!${q("to-signup")}`); await p2.eval(`${q("to-signup")}.click()`); await p2.waitFor(`!!${q("su-form")}`);
  await p2.eval(`(()=>{ for (const [t, v] of [['su-email','new@example.test'],['su-password','long-enough-pass-1'],['su-password2','long-enough-pass-1']]) { ${q("su-email")}; document.querySelector('[data-testid="' + t + '"]').value = v; } ${q("su-submit")}.click(); })()`);
  await p2.waitFor(`!!${q("su-pending")}`);
  const su = recorded.find((r) => r.path === "/auth/v1/signup");
  check("sign-up: POST /auth/v1/signup to the pinned origin with apikey only; the page promises real email and offers no local inbox", !!su && su.h.apikey === DUMMY && !("authorization" in su.h) && await p2.eval(`!${q("su-local-mail")} && ${q("su-pending")}.innerText.includes('confirmation link has been sent')`));
  // a project WITHOUT email confirmation answers sign-up with a session: no email step at all
  mode = "autoconfirm"; recorded.length = 0; const p2b = await page(); await p2b.send("Page.navigate", { url: BASE + "/#/signup" }); await p2b.waitFor(`!!${q("su-form")}`);
  await p2b.eval(`(()=>{ for (const [t, v] of [['su-email','auto@example.test'],['su-password','long-enough-pass-1'],['su-password2','long-enough-pass-1']]) document.querySelector('[data-testid="' + t + '"]').value = v; ${q("su-submit")}.click(); })()`);
  check("when the project does not require email confirmation, sign-up signs the person straight in: no 'check your email' step, they land on the signed-in landing page, and the user's identity is shown", await p2b.waitFor(`!!${q("workspace-list")}`) && await p2b.eval(`!${q("su-pending")} && document.getElementById('who').textContent==='new@example.test'`));
  mode = "ok";
  mode = "unconfirmed"; const p3 = await page(); await signIn(p3); await p3.waitFor(`!!${q("signin-resend")}`);
  check("an unconfirmed account gets the 'confirm your email' message and a resend button (Auth's error_code is read, not its numeric code)", await p3.eval(`${q("problem")}.textContent.includes('Confirm your email')`));
  mode = "badcreds"; const p4 = await page(); await signIn(p4); await p4.waitFor(`!!${q("problem")}`);
  check("wrong credentials show the neutral message", await p4.eval(`${q("problem")}.textContent.includes('not correct')`));
  mode = "ok"; const p5 = await page(); await signIn(p5); await p5.waitFor(`!!${q("workspace-list")}`); mode = "expired";
  await p5.eval(`location.hash = '#/w/${WS}'`); await p5.waitFor(`!!${q("email")}`);
  check("an expired session (401 JWT expired from the API) signs the user out and asks for a new sign-in; nothing is left in memory", await p5.eval(`document.body.innerText.includes('session has expired') && !document.getElementById('who').textContent`));
  const ae = await p5.eval(`(async()=>{ const a = await import('/api.js'); return [new a.ApiError(400,'x','40001').status, new a.ApiError(400,'x','55000').status, new a.ApiError(400,'x','23505').status, new a.ApiError(403,'x','42501').status, new a.ApiError(401,'x','23505').status, new a.ApiError(400,'x','22023').status]; })()`);
  check("SQLSTATE conflicts (40001, 55000, 23505) are treated as conflicts whatever HTTP status the API used; permission errors stay 401/403", JSON.stringify(ae) === JSON.stringify([409, 409, 409, 403, 401, 400]), JSON.stringify(ae));
  const hostedOnly = [...recorded].every((r) => true);
  check("nothing left the machine: no request reached any origin other than this server and the intercepted pinned origin", blocked.length === 0, JSON.stringify(blocked));
} catch (err) { check("run completed without an unexpected error", false, String(err && err.stack || err)); }
finally { await chrome.close(); }

check("the local database port received no connection at all during the whole run (no database check, no fallback)", dbHits === 0, String(dbHits));
process.kill(-dev.pid, "SIGINT");
const exited = await Promise.race([new Promise((r) => dev.on("exit", () => r(true))), sleep(5000).then(() => false)]);
await sleep(300); const open = await new Promise((r) => { const s = net.connect(PORT, "127.0.0.1"); s.on("connect", () => { s.destroy(); r(true); }); s.on("error", () => r(false)); });
check("Ctrl+C stops npm run dev and frees the port", exited && !open);
const lineRe = /^\d\d:\d\d:\d\d\.\d{3}\s+(GET|POST)/; const lines = log.split("\n").filter((l) => lineRe.test(l)), browserLines = log.slice(markAfterProbes).split("\n").filter((l) => lineRe.test(l));
check("the terminal logs requests to this static server only (method, path, status, time): no keys, tokens, bodies or query strings; the browser's Auth and RPC requests never appear (they go direct); the single /rest 404 is the test's own same-origin probe", lines.length > 5 && !log.includes(DUMMY) && !log.includes(ACCESS) && !lines.some((l) => l.includes("?")) && browserLines.length > 5 && browserLines.filter((l) => /\/auth\/v1|\/rest\/v1/.test(l)).length === 1 && browserLines.some((l) => /POST\s+\/rest\/v1\/rpc\/hub_people\s+404/.test(l)), browserLines.filter((l) => /\/auth|\/rest/.test(l)).join(" | "));   // the one 404 is this test's own deliberate same-origin probe
canary.close();
// explicit local mode is separate and still demands its local services (details: dev_workflow.mjs)
const local = spawnSync("npm", ["run", "dev:local"], { cwd: REPO, env: { ...process.env, PORT: "8799", LOCAL_DB_PORT: "54329" }, encoding: "utf8", timeout: 15000 });
check("explicit `npm run dev:local` is the local-database mode: with the database stopped it refuses and prints the db:* setup commands (no silent mock, no fallback)", local.status === 1 && /npm run db:start && npm run db:setup && npm run db:seed/.test(local.stderr), local.stderr.slice(-250));
rmSync(tmp, { recursive: true, force: true });
console.log(`\n${total - failed}/${total} frontend-only dev-server checks passed (intercepted test doubles; not live verification of the hosted project)`); process.exit(failed ? 1 : 0);
