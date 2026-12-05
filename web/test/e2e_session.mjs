// Session persistence in real Chromium against the local server started with a SHORT access-token lifetime (AUTH_ACCESS_TTL_SECONDS=8): a reload keeps you signed in, the session is renewed
// with the refresh token (before expiry while working, and at page load after expiry), sign-out ends it, damaged storage cannot sign anyone in, and a second tab starts signed out.
import { readFileSync } from "node:fs";
import { launchChrome, newPage, sleep } from "./cdp.mjs";
const D = process.env.HUB_DIR || "/tmp/hub-demo"; const BASE = `http://127.0.0.1:${readFileSync(`${D}/port`, "utf8").trim()}`; const PW = JSON.parse(readFileSync(`${D}/passwords.json`, "utf8"));
const DESIGN = "00000000-0000-4000-8000-0000000000b1", TTL = 8;
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const q = (t) => `document.querySelector('[data-testid="${t}"]')`, qa = (t) => `[...document.querySelectorAll('[data-testid="${t}"]')]`;
const chrome = await launchChrome({ port: 9348, profile: "/tmp/hub-chrome-session" });
let reqs = [];
const watch = async (p) => { await p.send("Network.enable"); const by = new Map(); p.on("Network.requestWillBeSent", (e) => { const u = new URL(e.request.url); by.set(e.requestId, { m: e.request.method, p: u.pathname, s: u.search, a: e.request.headers.Authorization || e.request.headers.authorization || "", t: e.type }); }); p.on("Network.responseReceived", (e) => { const r = by.get(e.requestId); if (r) { r.st = e.response.status; reqs.push(r); } }); };
const store = (p) => p.eval(`JSON.parse(sessionStorage.getItem('keyring.session') || 'null')`);
const signedIn = (p) => p.waitFor(`!!${q("workspace-list")} && document.getElementById('who').textContent==='eli@example.test'`);
try {
  const p = await newPage(chrome); await watch(p);
  await p.send("Page.navigate", { url: BASE + "/" }); await p.waitFor(`!!${q("email")}`);
  await p.eval(`(()=>{ ${q("email")}.value='eli@example.test'; ${q("password")}.value=${JSON.stringify(PW["eli@example.test"])}; ${q("signin")}.click(); })()`); await signedIn(p);
  const s1 = await store(p);
  check("after sign-in the session (tokens, expiry, user) is in THIS tab's sessionStorage, and the password is nowhere in it", !!s1 && typeof s1.a === "string" && typeof s1.r === "string" && s1.u.email === "eli@example.test" && !JSON.stringify(s1).includes(PW["eli@example.test"]));
  check("it is not in localStorage or cookies (so it does not outlive the tab, and is not sent to any server by the browser)", await p.eval(`localStorage.length===0 && document.cookie===''`));
  await p.eval(`location.hash='#/w/${DESIGN}/tasks'`); await p.waitFor(`!!${q("tasks")}`);
  reqs = []; await p.send("Page.reload"); const back = await p.waitFor(`!!${q("tasks")} && document.getElementById('who').textContent==='eli@example.test'`);
  check("RELOAD keeps you signed in and on the same page (the Tasks list reappears; no sign-in form)", back && await p.eval(`location.hash==='#/w/${DESIGN}/tasks' && !${q("email")}`));
  check("... without asking the Auth provider for a new password sign-in", !reqs.some((r) => r.p === "/auth/v1/token" && r.s.includes("password")), JSON.stringify(reqs.filter((r) => r.p.startsWith("/auth"))));
  check("... and the first data request after the reload carries the stored access token", reqs.some((r) => r.p.startsWith("/rest/v1/rpc/") && r.a === "Bearer " + s1.a));
  // renewal while working: wait past the lifetime, then move around the app
  await sleep((TTL + 2) * 1000); reqs = []; await p.eval(`location.hash='#/w/${DESIGN}/people'`); await p.waitFor(`!!${q("people")}`); await sleep(300);
  const s2 = await store(p);
  check(`after the ${TTL}-second access token expired, working in the app renews it first (grant_type=refresh_token) and the page just loads: no sign-out, no error`, reqs.some((r) => r.p === "/auth/v1/token" && r.s === "?grant_type=refresh_token" && r.st === 200) && await p.eval(`document.getElementById('who').textContent==='eli@example.test' && !${q("email")}`), JSON.stringify(reqs.slice(0, 4)));
  check("... the stored session now holds a NEW access token and refresh token, and the data request used the new one", s2.a !== s1.a && s2.r !== s1.r && reqs.some((r) => r.p === "/rest/v1/rpc/hub_people" && r.a === "Bearer " + s2.a));
  // reload after the token has expired: renewed at page load
  await sleep((TTL + 2) * 1000); reqs = []; await p.send("Page.reload");
  check("a reload AFTER the access token expired renews the session at page load and stays signed in", await p.waitFor(`!!${q("people")} && document.getElementById('who').textContent==='eli@example.test'`) && reqs.some((r) => r.p === "/auth/v1/token" && r.s === "?grant_type=refresh_token" && r.st === 200));
  // a second tab starts signed out (sessionStorage is per tab)
  const t2 = await newPage(chrome); await t2.send("Page.navigate", { url: BASE + "/" });
  check("another tab of the same browser starts signed out (the session is not shared)", await t2.waitFor(`!!${q("email")}`) && await t2.eval(`!sessionStorage.getItem('keyring.session')`));
  // sign out
  reqs = []; await p.eval(`document.getElementById('signout').click()`); await p.waitFor(`!!${q("email")}`); await sleep(400);
  check("sign-out clears the stored session, shows the sign-in form, and revokes only this session at the provider (POST /auth/v1/logout?scope=local)", await p.eval(`!sessionStorage.getItem('keyring.session')`) && reqs.some((r) => r.p === "/auth/v1/logout" && r.s === "?scope=local" && r.a.startsWith("Bearer ")), JSON.stringify(reqs));
  await p.send("Page.reload"); await p.waitFor(`!!${q("email")}`);
  check("after sign-out a reload stays signed out", await p.eval(`!document.getElementById('who').textContent && !${q("workspace-list")}`));
  // damaged and stale storage cannot sign anyone in and must not break the page
  const errs = []; await p.send("Runtime.enable"); p.on("Runtime.exceptionThrown", (e) => errs.push(e.exceptionDetails.text));
  for (const [name, val] of [["garbage", "{not json"], ["no user", JSON.stringify({ a: "x.y.z", r: "r", e: 1, u: null })], ["forged tokens", JSON.stringify({ a: "forged.access.token", r: "forged-refresh", e: 4102444800, u: { id: "00000000-0000-4000-8000-000000000001", email: "forged@example.test" } })], ["expired with a bad refresh token", JSON.stringify({ a: "x.y.z", r: "not-a-real-refresh", e: 1, u: { id: "00000000-0000-4000-8000-000000000001", email: "forged@example.test" } })]]) {
    await p.eval(`sessionStorage.setItem('keyring.session', ${JSON.stringify(val)})`); await p.send("Page.reload"); await p.waitFor(`!!${q("email")}`); await sleep(500);
    const nothing = await p.eval(`!${q("workspace-list")} && !${q("empty-state")}`);
    check(`${name} in storage: the app starts at the sign-in form, signed in as nobody`, nothing && await p.eval(`!document.getElementById('who').textContent.includes('forged')`));
  }
  check("... and none of that raised an uncaught error", errs.length === 0, JSON.stringify(errs));
  // forged-but-unexpired tokens are useless: the API refuses them and the app ends the session with a message
  await p.eval(`sessionStorage.setItem('keyring.session', ${JSON.stringify(JSON.stringify({ a: "forged.access.token", r: "forged-refresh", e: 4102444800, u: { id: "00000000-0000-4000-8000-000000000001", email: "forged@example.test" } }))})`);
  await p.send("Page.reload"); await p.waitFor(`!!${q("email")} || !!${q("workspace-list")} || !!${q("empty-state")}`); await sleep(800);
  const forged = await p.eval(`({ email: !!${q("email")}, notice: document.body.innerText.slice(0, 200).replace(/\\n+/g, ' | '), stored: !!sessionStorage.getItem('keyring.session') })`);
  check("forged tokens that look unexpired get no data: the first API call is refused and the app ends that session and asks for a sign-in", forged.email && !forged.stored, JSON.stringify(forged));
} catch (err) { check("run completed without an unexpected error", false, String(err && err.stack || err)); }
finally { await chrome.close(); }
console.log(`\n${total - failed}/${total} session-persistence browser checks passed`); process.exit(failed ? 1 : 0);
