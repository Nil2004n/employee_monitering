// Local Chromium check of the SERVED configuration (header + meta), with no live API call.
//  * builds the demo and the hosted-test configurations with dev/render.py and serves each with dev/serve_static.py
//  * Chromium runs with name resolution disabled for everything but loopback, and every non-loopback request is intercepted and
//    answered locally, so nothing can reach the network (not even the reviewed project origin); the requests the page makes are recorded
//  * shows: the configured project origin is allowed, unrelated origins are blocked, the app's own sign-in request goes to the
//    configured origin with the publishable key only, unrelated directives still block script/eval/foreign images, and the OLD
//    self-only meta (the defect) would have blocked the intended request
import { execFileSync, spawn } from "node:child_process";
import { mkdirSync, readFileSync, writeFileSync, rmSync } from "node:fs";
import { launchChrome, newPage, sleep } from "./cdp.mjs";

const ROOT = new URL("..", import.meta.url).pathname;
const TMP = "/tmp/csp-check"; rmSync(TMP, { recursive: true, force: true }); mkdirSync(TMP, { recursive: true });
const ORIGIN = "https://peicgddznzeumuftieok.supabase.co";
const KEY = "sb_publishable_LOCALCHECKPLACEHOLDER0";           // placeholder; the real key is never used in this task
const OLD_META = "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self' data:; base-uri 'none'; form-action 'none'";
let failed = 0, total = 0;
const check = (name, ok, detail = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + name + (ok ? "" : "  <- " + detail)); };
const render = (mode, out) => execFileSync("python3", [`${ROOT}dev/render.py`, "--mode", mode, "--out", out, ...(mode === "hosted-test" ? ["--publishable-key", KEY] : [])], { stdio: "pipe" });
const parse = (p) => Object.fromEntries(p.split(";").map((d) => d.trim()).filter(Boolean).map((d) => [d.split(/\s+/)[0], d.split(/\s+/).slice(1).join(" ")]));

render("demo", `${TMP}/demo`); render("hosted-test", `${TMP}/hosted`);
render("hosted-test", `${TMP}/regress`);                       // same as hosted, then the old self-only meta is put back
const idx = readFileSync(`${TMP}/regress/index.html`, "utf8"); const meta = readFileSync(`${TMP}/hosted/build.json`, "utf8");
writeFileSync(`${TMP}/regress/index.html`, idx.replace(JSON.parse(meta)["meta-csp"], OLD_META));

const servers = [], builds = { demo: 8801, hosted: 8802, regress: 8803 };
for (const [name, port] of Object.entries(builds)) servers.push(spawn("python3", [`${ROOT}dev/serve_static.py`, "--dir", `${TMP}/${name}`, "--port", String(port)], { stdio: "ignore" }));
await sleep(800);
const chrome = await launchChrome({ port: 9334, profile: "/tmp/csp-chrome-prof", args: ["--host-resolver-rules=MAP * ~NOTFOUND , EXCLUDE 127.0.0.1"] });

async function session(build) {
  const p = await newPage(chrome); const out = [];
  await p.send("Page.addScriptToEvaluateOnNewDocument", { source: `window.__csp=[]; document.addEventListener('securitypolicyviolation', e => window.__csp.push({d:e.effectiveDirective, u:e.blockedURI}));` });
  await p.send("Fetch.enable", { patterns: [{ urlPattern: "*" }] });
  p.on("Fetch.requestPaused", async (e) => {
    const u = e.request.url;
    if (u.startsWith("http://127.0.0.1:")) return p.send("Fetch.continueRequest", { requestId: e.requestId }).catch(() => {});
    out.push({ url: u, method: e.request.method, headers: e.request.headers, body: e.request.postData });   // intercepted: never leaves the machine
    const cors = [{ name: "access-control-allow-origin", value: "*" }, { name: "access-control-allow-headers", value: "apikey,authorization,content-type" }, { name: "access-control-allow-methods", value: "GET,POST,OPTIONS" }];
    if (e.request.method === "OPTIONS") return p.send("Fetch.fulfillRequest", { requestId: e.requestId, responseCode: 204, responseHeaders: cors }).catch(() => {});
    const signin = u.includes("/auth/v1/token");
    return p.send("Fetch.fulfillRequest", { requestId: e.requestId, responseCode: signin ? 400 : 200, responseHeaders: [...cors, { name: "content-type", value: "application/json" }],
      body: Buffer.from(signin ? '{"error_code":"invalid_credentials"}' : "{}").toString("base64") }).catch(() => {});
  });
  await p.send("Page.navigate", { url: `http://127.0.0.1:${builds[build]}/` }); await p.waitFor("document.readyState==='complete'"); await sleep(300);
  return { p, out };
}
const probe = (p, url) => p.eval(`(async()=>{ const n=window.__csp.length; try { const r = await fetch(${JSON.stringify(url)}, {mode:'cors'}); return {allowed:true, status:r.status, violations: window.__csp.slice(n)}; } catch(e) { await new Promise(r=>setTimeout(r,50)); return {allowed:false, violations: window.__csp.slice(n)}; } })()`);
const blocked = (r) => r.allowed === false && r.violations.some((v) => v.d === "connect-src");

try {
  // ---------- served policy: header and meta, every enforced policy
  for (const build of ["demo", "hosted"]) {
    const mode = build === "demo" ? "demo" : "hosted-test"; const b = JSON.parse(readFileSync(`${TMP}/${build}/build.json`, "utf8"));
    const res = await fetch(`http://127.0.0.1:${builds[build]}/`); const header = res.headers.get("content-security-policy");
    const { p } = await session(build); const metaTags = await p.eval(`[...document.querySelectorAll('meta[http-equiv="Content-Security-Policy"]')].map(m=>m.content)`);
    check(`${build}: exactly one enforced meta policy, equal to the generated one`, metaTags.length === 1 && metaTags[0] === b["meta-csp"], JSON.stringify(metaTags));
    check(`${build}: the HTTP header equals the generated header policy`, header === b["header-csp"], String(header));
    const hp = parse(header), mp = parse(metaTags[0]);
    check(`${build}: header and meta agree on every directive except the header-only frame-ancestors`, Object.keys(mp).every((k) => mp[k] === hp[k]) && Object.keys(hp).filter((k) => !(k in mp)).join() === "frame-ancestors");
    const want = build === "demo" ? "'self'" : `'self' ${ORIGIN}`;
    check(`${build}: connect-src is exactly ${want}`, hp["connect-src"] === want && mp["connect-src"] === want, `${hp["connect-src"]} | ${mp["connect-src"]}`);
  }
  // ---------- hosted-test configuration in a real browser
  let { p, out } = await session("hosted");
  const cfg = await p.eval(`import('/config.js').then(m => m.config)`);
  check("hosted-test config: apiUrl is the reviewed origin and the key is the publishable placeholder", cfg.apiUrl === ORIGIN && cfg.anonKey === KEY, JSON.stringify(cfg));
  check("hosted-test config: the screenshot viewer is enabled (images still need the viewer's own sign-in and database permission)", cfg.features && cfg.features.screenshots === true, JSON.stringify(cfg.features));
  const okProbe = await probe(p, `${ORIGIN}/rest/v1/rpc/hub_my_workspaces`);
  check("configured project origin is ALLOWED (request left the page; intercepted locally)", okProbe.allowed && okProbe.violations.length === 0 && out.some((r) => r.url.startsWith(ORIGIN) && r.method === "GET"), JSON.stringify(okProbe));
  const same = await probe(p, "/config.js");
  check("same origin is allowed", same.allowed && same.status === 200);
  for (const [label, url] of [["an unrelated origin", "https://example.invalid/x"], ["another supabase project", "https://other.supabase.co/x"],
      ["a look-alike host that merely starts with the project origin", `${ORIGIN}.attacker.invalid/x`], ["the project host over plain http", "http://peicgddznzeumuftieok.supabase.co/x"],
      ["the project host on another port", `${ORIGIN}:8443/x`], ["another loopback port", "http://127.0.0.1:9/x"]]) {
    const r = await probe(p, url);
    check(`${label} is BLOCKED by connect-src`, blocked(r) && !out.some((o) => o.url === url), JSON.stringify(r));
  }
  // DevTools evaluation bypasses the eval restriction unless told not to, so ask for the page's own enforcement.
  const evalRes = await p.send("Runtime.evaluate", { expression: `(()=>{ try { new Function('return 1')(); return 'allowed'; } catch(e) { return 'refused: ' + e.name; } })()`, returnByValue: true, allowUnsafeEvalBlockedByCSP: false });
  const evalOk = String(evalRes.result.value).startsWith("refused");
  const inline = await p.eval(`(async()=>{ const s=document.createElement('script'); s.textContent='window.__inline=1'; document.body.append(s); await new Promise(r=>setTimeout(r,100)); return window.__inline===undefined; })()`);
  const foreignScript = await p.eval(`(async()=>{ const n=window.__csp.length; const s=document.createElement('script'); s.src='https://example.invalid/a.js'; document.body.append(s); await new Promise(r=>setTimeout(r,200)); return window.__csp.slice(n).some(v=>v.d==='script-src-elem'||v.d==='script-src'); })()`);
  const foreignImg = await p.eval(`(async()=>{ const n=window.__csp.length; const i=new Image(); i.src='https://example.invalid/a.png'; document.body.append(i); await new Promise(r=>setTimeout(r,200)); return window.__csp.slice(n).some(v=>v.d==='img-src'); })()`);
  check("unrelated directives still enforce: eval is refused", evalOk); check("... inline script is refused", inline);
  check("... a script from a foreign origin is refused", foreignScript); check("... an image from a foreign origin is refused", foreignImg);
  // the app's own request, through the real UI
  out.length = 0;
  await p.eval(`(()=>{ const q=(t)=>document.querySelector('[data-testid="'+t+'"]'); q('email').value='nobody@example.test'; q('password').value='not-a-real-password'; q('signin').click(); })()`);
  check("the app's sign-in request goes to the configured origin", await (async () => { for (let i = 0; i < 40 && !out.some((r) => r.method === "POST" && r.url.startsWith(`${ORIGIN}/auth/v1/token`)); i++) await sleep(100); return out.some((r) => r.method === "POST" && r.url.startsWith(`${ORIGIN}/auth/v1/token`)); })(), JSON.stringify(out.map((r) => r.url)));
  const req = out.find((r) => r.method === "POST");
  check("... carrying the publishable key only (in apikey; a non-JWT publishable key is not also sent as a bearer token; no other credential header)", req && req.headers.apikey === KEY && !req.headers.Authorization && !req.headers.authorization && !JSON.stringify(req.headers).includes("service_role"), JSON.stringify(req && req.headers));
  check("... and every request the page made went to loopback or the configured origin", out.every((r) => r.url.startsWith(ORIGIN)), JSON.stringify(out.map((r) => r.url)));
  check("the UI reports the (locally simulated) refused sign-in, not a network or CSP failure", await p.waitFor(`!!document.querySelector('[data-testid="problem"]') && document.querySelector('[data-testid="problem"]').textContent.includes('not correct')`));
  // ---------- demo configuration is self-contained
  ({ p } = await session("demo"));
  const demoProbe = await probe(p, `${ORIGIN}/rest/v1/rpc/hub_my_workspaces`);
  check("demo configuration: the project origin is BLOCKED (self-contained)", blocked(demoProbe), JSON.stringify(demoProbe));
  check("demo configuration: same origin is allowed", (await probe(p, "/config.js")).allowed);
  // ---------- regression: the old self-only meta together with the hosted header
  ({ p, out } = await session("regress"));
  await p.eval(`(()=>{ const q=(t)=>document.querySelector('[data-testid="'+t+'"]'); q('email').value='nobody@example.test'; q('password').value='not-a-real-password'; q('signin').click(); })()`);
  await sleep(1200);
  const viol = await p.eval(`window.__csp`);
  check("regression: a self-only meta policy blocks the intended request (this is the defect the generated policy removes)", out.length === 0 && viol.some((v) => v.d === "connect-src" && v.u.startsWith(ORIGIN)), JSON.stringify({ out, viol }));
} catch (e) {
  check("run completed without an unexpected error", false, String(e && e.stack || e));
} finally {
  await chrome.close(); servers.forEach((s) => s.kill("SIGTERM")); rmSync(TMP, { recursive: true, force: true });
}
console.log(`\n${total - failed}/${total} CSP browser checks passed`);
process.exit(failed ? 1 : 0);
