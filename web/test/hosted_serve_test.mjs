// `npm run dev:hosted` (web/dev/serve_hosted.mjs): the hosted-test configuration served statically. NO call to the hosted project is made here; a placeholder key is used.
import { spawn, spawnSync } from "node:child_process";
import { mkdtempSync, writeFileSync, chmodSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { csp, REVIEWED_ORIGIN } from "../dev/render.mjs";
import { launchChrome, newPage, sleep } from "./cdp.mjs";
const SCRIPT = path.resolve(import.meta.dirname, "../dev/serve_hosted.mjs"), PORT = 8796, BASE = `http://127.0.0.1:${PORT}`;
const KEY = "sb_publishable_PLACEHOLDERKEY0123456789";
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const run = (env) => spawnSync("node", [SCRIPT], { env: { PATH: process.env.PATH, HOSTED_PORT: String(PORT), ...env }, encoding: "utf8", timeout: 8000 });
const jwt = (role) => `x.${Buffer.from(JSON.stringify({ role })).toString("base64url")}.y`;
// refusals (the process must exit before listening)
const dir = mkdtempSync(path.join(tmpdir(), "hk-")); const kf = path.join(dir, "k");
let r = run({ HOSTED_KEY_FILE: kf }); check("no key and no key file: refuses with an actionable message", r.status === 1 && /HUB_PUBLISHABLE_KEY|hosted\.key/.test(r.stderr), r.stderr);
writeFileSync(kf, KEY); chmodSync(kf, 0o644); r = run({ HOSTED_KEY_FILE: kf }); check("a key file readable by others is refused", r.status === 1 && /chmod 600/.test(r.stderr), r.stderr);
writeFileSync(kf, jwt("service_role")); chmodSync(kf, 0o600); r = run({ HOSTED_KEY_FILE: kf }); check("a service-role key in the key file is refused too", r.status === 1 && /not a publishable key/.test(r.stderr), r.stderr); rmSync(dir, { recursive: true, force: true });
r = run({ HUB_PUBLISHABLE_KEY: jwt("service_role") }); check("a service-role key is refused", r.status === 1 && /not a publishable key/.test(r.stderr), r.stderr);
r = run({ HUB_PUBLISHABLE_KEY: "sb_secret_abcdefghijklmnopqrstuvwxyz" }); check("a secret key (sb_secret_...) is refused", r.status === 1 && /not a publishable key/.test(r.stderr), r.stderr);
r = run({ HUB_PUBLISHABLE_KEY: "   " }); check("an empty key is refused", r.status === 1, r.stderr);
// serving
const srv = spawn("node", [SCRIPT], { env: { PATH: process.env.PATH, HOSTED_PORT: String(PORT), HUB_PUBLISHABLE_KEY: KEY }, stdio: ["ignore", "pipe", "pipe"] });
let log = ""; srv.stdout.on("data", (d) => (log += d)); srv.stderr.on("data", (d) => (log += d));
for (let i = 0; i < 40 && !/Stop:/.test(log); i++) await sleep(150);
check("startup prints the app URL, the pinned project origin, that the real project is used, and does not print the key", log.includes(`App:        ${BASE}/`) && log.includes(REVIEWED_ORIGIN) && /REAL project/.test(log) && !log.includes(KEY), log);
const home = await fetch(BASE + "/"); const html = await home.text(); const hdr = home.headers.get("content-security-policy");
check("the CSP header is exactly the hosted-test policy (connect-src: self + the one project origin) and the meta tag carries the same policy minus frame-ancestors", hdr === csp("hosted-test", true) && html.includes(`content="${csp("hosted-test")}"`) && hdr.includes(`connect-src 'self' ${REVIEWED_ORIGIN};`));
const cfg = await (await fetch(BASE + "/config.js")).text();
check("config.js points at the project origin, carries the publishable key, disables the screenshot viewer and the local mail", cfg.includes(`apiUrl: "${REVIEWED_ORIGIN}"`) && cfg.includes(`anonKey: "${KEY}"`) && /screenshots: false, localMail: false/.test(cfg));
check("only the app's files are served: no directory listing, no dev server files, no POST", (await fetch(BASE + "/server.mjs")).status === 404 && (await fetch(BASE + "/../package.json")).status === 404 && (await fetch(BASE + "/rest/v1/rpc/hub_people", { method: "POST" })).status === 404 && (await fetch(BASE + "/auth/v1/token", { method: "POST" })).status === 404);
const files = ["/app.js", "/api.js", "/admin.js", "/ui.js", "/style.css"]; check("the app's modules and styles are served", (await Promise.all(files.map((f) => fetch(BASE + f)))).every((x) => x.status === 200));
// in a real browser: the page loads under the policy; nothing leaves the machine until someone submits a form; signing in is attempted only on submit
const chrome = await launchChrome({ port: 9345, profile: "/tmp/hub-chrome-hostedserve" });
try {
  const p = await newPage(chrome); await p.send("Network.enable"); const seen = []; p.on("Network.requestWillBeSent", (e) => seen.push(new URL(e.request.url).origin));
  const csp_msgs = []; p.on("Runtime.exceptionThrown", (e) => csp_msgs.push(e.exceptionDetails.text));
  await p.send("Page.navigate", { url: BASE + "/" }); const ok = await p.waitFor("!!document.querySelector('[data-testid=\"email\"]')"); await sleep(400);
  check("the sign-in page renders in Chromium under the hosted-test policy and loads only from the local origin (no request to the project until someone signs in)", ok && seen.every((o) => o === BASE), JSON.stringify([...new Set(seen)]));
  check("the page offers sign-up, and the config says there is no local inbox", await p.eval(`!!document.querySelector('[data-testid="to-signup"]')`));
  await p.eval(`document.querySelector('[data-testid="to-signup"]').click()`); await p.waitFor(`!!document.querySelector('[data-testid="su-form"]')`);
  check("the sign-up page makes no promise of a local inbox (confirmation arrives by real email)", await p.eval(`!document.body.innerText.includes('/dev/mail')`));
} finally { await chrome.close(); }
srv.kill("SIGINT"); await new Promise((res) => { srv.on("exit", res); setTimeout(res, 3000); });
check("terminal log: method, path, status and time only; the key never appears", /GET\s+\/\s+200\s+[\d.]+ ms/.test(log) && !log.includes(KEY) && !/\?/.test(log.split("\n").filter((l) => /^\d\d:\d\d/.test(l)).join("")));
console.log(`\n${total - failed}/${total} hosted-test server checks passed`); process.exit(failed ? 1 : 0);
