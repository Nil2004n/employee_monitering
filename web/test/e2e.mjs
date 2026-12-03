// Browser end-to-end test: real Chromium (headless) against the local demo gateway, driven over the DevTools protocol
// (no test framework needed). Needs web/dev/up.sh running. Synthetic data only. Usage: node test/e2e.mjs [screenshotDir]
import { spawn } from "node:child_process";
import { readFileSync, mkdirSync, writeFileSync, rmSync } from "node:fs";

const D = "/tmp/hub-demo";
const BASE = `http://127.0.0.1:${readFileSync(`${D}/port`, "utf8").trim()}`;
const PW = JSON.parse(readFileSync(`${D}/passwords.json`, "utf8"));
const SHOTS = process.argv[2];
if (SHOTS) mkdirSync(SHOTS, { recursive: true });
const DESIGN = "00000000-0000-4000-8000-0000000000b1", SUPPORT = "00000000-0000-4000-8000-0000000000b2", OTHER = "00000000-0000-4000-8000-0000000000b3";
const PROFILE = "/tmp/hub-chrome-prof", PORT = 9333;

let results = [], failed = 0;
const check = (name, ok, detail = "") => { results.push({ name, ok, detail }); if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + name + (ok ? "" : "  <- " + detail)); };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const chrome = spawn("chromium", ["--headless=new", "--disable-gpu", "--no-first-run", "--no-default-browser-check", `--user-data-dir=${PROFILE}`,
  `--remote-debugging-port=${PORT}`, "--window-size=1100,900", "about:blank"], { stdio: "ignore" });
async function endpoint() {
  for (let i = 0; i < 60; i++) { try { const r = await fetch(`http://127.0.0.1:${PORT}/json/version`); return (await r.json()).webSocketDebuggerUrl; } catch { await sleep(250); } }
  throw new Error("chromium did not start");
}

class Page {
  constructor(ws) { this.ws = ws; this.id = 0; this.pending = new Map(); this.ws.onmessage = (m) => { const d = JSON.parse(m.data); if (d.id && this.pending.has(d.id)) { this.pending.get(d.id)(d); this.pending.delete(d.id); } }; }
  send(method, params = {}) { return new Promise((res, rej) => { const id = ++this.id; this.pending.set(id, (d) => d.error ? rej(new Error(JSON.stringify(d.error))) : res(d.result)); this.ws.send(JSON.stringify({ id, method, params })); }); }
  async eval(expr) { const r = await this.send("Runtime.evaluate", { expression: expr, awaitPromise: true, returnByValue: true }); if (r.exceptionDetails) throw new Error(r.exceptionDetails.exception?.description || "eval failed"); return r.result.value; }
  async waitFor(expr, ms = 8000) { const t = Date.now(); while (Date.now() - t < ms) { try { if (await this.eval(expr)) return true; } catch {} await sleep(100); } return false; }
  async shot(name) { if (!SHOTS) return; const r = await this.send("Page.captureScreenshot", { format: "png" }); writeFileSync(`${SHOTS}/${name}.png`, Buffer.from(r.data, "base64")); }
}
const browserWs = await endpoint();
async function newPage() {
  const bws = new WebSocket(browserWs); await new Promise((r) => (bws.onopen = r));
  const id = 1; const created = await new Promise((res) => { bws.onmessage = (m) => { const d = JSON.parse(m.data); if (d.id === id) res(d.result); }; bws.send(JSON.stringify({ id, method: "Target.createTarget", params: { url: "about:blank" } })); });
  const info = await (await fetch(`http://127.0.0.1:${PORT}/json`)).json(); const t = info.find((x) => x.id === created.targetId);
  const ws = new WebSocket(t.webSocketDebuggerUrl); await new Promise((r) => (ws.onopen = r));
  const p = new Page(ws); await p.send("Page.enable"); await p.send("Runtime.enable"); return p;
}
const q = (sel) => `document.querySelector('[data-testid="${sel}"]')`;
const qa = (sel) => `[...document.querySelectorAll('[data-testid="${sel}"]')]`;
async function open(p, hash = "") { await p.send("Page.navigate", { url: BASE + "/" + (hash ? "#" + hash : "") }); await p.waitFor("document.readyState==='complete'"); await sleep(200); }
async function signIn(p, who, password) {
  await p.waitFor(`!!${q("email")}`);
  await p.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(who + "@example.test")}; ${q("password")}.value=${JSON.stringify(password ?? PW[who + "@example.test"])}; ${q("signin")}.click(); })()`);
}
// A UI bypass: call the app's own API module (and so the signed-in user's in-memory session) with calls the UI would never offer.
const viaApi = (p, call) => p.eval(`(async()=>{ const api = await import('/api.js'); try { const r = await (${call}); return {ok:true, r}; } catch(e) { return {ok:false, status:e.status, msg:e.message}; } })()`);

try {
  // ---------- sign-in
  let p = await newPage(); await open(p);
  check("signed-out visitors see only the sign-in form", await p.waitFor(`!!${q("signin")} && !${q("workspace-list")}`));
  await signIn(p, "maya", "wrong-password");
  check("a wrong password shows an error and no workspace", await p.waitFor(`!!${q("problem")} && !${q("workspace-list")}`));
  await p.shot("1-sign-in");
  await signIn(p, "maya");

  // ---------- manager
  check("manager signs in and sees the workspace landing page", await p.waitFor(`${qa("workspace")}.length===2`));
  const cards = await p.eval(`${qa("workspace")}.map(c=>c.innerText.replace(/\\s+/g,' '))`);
  check("landing lists Design Team as manager and Support Team as employee", cards.some((c) => /Design Team/.test(c) && /manager/.test(c)) && cards.some((c) => /Support Team/.test(c) && /employee/.test(c)), JSON.stringify(cards));
  check("the clock-in code is shown as an agent code, not a join credential", cards.every((c) => /not a way to join/.test(c)));
  await p.shot("2-landing-manager");
  await p.send("Page.reload");
  check("reloading the page drops the in-memory sign-in (sign-in form again)", await p.waitFor(`!!${q("signin")}`));
  await signIn(p, "maya"); await p.waitFor(`!!${q("workspace-list")}`);
  await p.eval(`location.hash = '#/w/${DESIGN}'`);
  check("manager sees the announcement composer", await p.waitFor(`!!${q("composer")}`));
  check("manager sees the two seeded announcements with edit/delete controls", await p.waitFor(`${qa("announcement")}.length===2 && ${qa("edit")}.length===2 && ${qa("delete")}.length===2`));
  const xss = `<img src=x onerror="window.__pwned=1"><script>window.__pwned=1</script>`;
  await p.eval(`(()=>{ ${q("new-title")}.value='Hello <b>team</b>'; ${q("new-body")}.value=${JSON.stringify(xss)}; ${q("post")}.click(); })()`);
  check("manager posts an announcement; it appears in the feed", await p.waitFor(`${qa("announcement")}.length===3`));
  check("markup in an announcement is shown as text, never run", await p.eval(`document.querySelector('[data-testid="feed"] img')===null && document.querySelector('[data-testid="feed"] script')===null && window.__pwned===undefined && ${qa("a-body")}[0].textContent.includes('<img src=x')`));
  await p.shot("3-announcements-manager");
  await p.eval(`${qa("edit")}[0].click()`);
  await p.eval(`(()=>{ ${q("edit-title")}.value='Edited title'; ${q("save")}.click(); })()`);
  check("manager edits an announcement", await p.waitFor(`${qa("a-title")}[0].textContent==='Edited title'`));
  await p.eval(`${qa("delete")}[0].click()`); await p.eval(`${q("confirm-delete")}.click()`);
  check("manager deletes it (after confirming)", await p.waitFor(`${qa("announcement")}.length===2`));
  await p.eval(`location.hash = '#/w/${DESIGN}/people'`);
  check("manager's People view lists all three members", await p.waitFor(`${qa("person")}.length===3`));
  await p.shot("4-people-manager");
  const asManagerElsewhere = await viaApi(p, `api.hub.post('${SUPPORT}','x','y')`);
  check("manager cannot post in the workspace where they are only an employee (API)", !asManagerElsewhere.ok && [401, 403].includes(asManagerElsewhere.status), JSON.stringify(asManagerElsewhere));
  await p.eval(`document.getElementById('signout').click()`);
  check("sign out returns to the sign-in form", await p.waitFor(`!!${q("signin")}`));
  const afterSignOut = await viaApi(p, `api.hub.workspaces()`);
  check("after sign out the API refuses (no session)", !afterSignOut.ok && [401, 403].includes(afterSignOut.status), JSON.stringify(afterSignOut));

  // ---------- member
  p = await newPage(); await open(p); await signIn(p, "eli"); await p.waitFor(`!!${q("workspace-list")}`);
  check("member sees only their own workspace", await p.eval(`${qa("workspace")}.length===1 && ${qa("role")}[0].textContent==='employee'`));
  await p.eval(`location.hash = '#/w/${DESIGN}'`);
  check("member reads the announcements", await p.waitFor(`${qa("announcement")}.length===2`));
  check("member sees no composer and no edit/delete controls", await p.eval(`!${q("composer")} && ${qa("edit")}.length===0 && ${qa("delete")}.length===0`));
  await p.shot("5-announcements-member");
  await p.eval(`location.hash = '#/w/${DESIGN}/people'`);
  check("member's People view shows the manager and themselves only", await p.waitFor(`${qa("person")}.length===2`) && await p.eval(`!document.body.innerText.includes('ana@example.test')`));
  // UI bypass attempts with the member's own session
  const bypass = {
    post: await viaApi(p, `api.hub.post('${DESIGN}','pwn','pwn')`),
    edit: await viaApi(p, `api.hub.update('00000000-0000-4000-8000-0000000000e1','pwn','pwn')`),
    del: await viaApi(p, `api.hub.remove('00000000-0000-4000-8000-0000000000e1')`),
    otherWs: await viaApi(p, `api.hub.announcements('${SUPPORT}')`),
    otherCo: await viaApi(p, `api.hub.announcements('${OTHER}')`),
  };
  for (const [k, v] of Object.entries(bypass)) check(`member bypassing the UI: ${k} is refused by the server`, !v.ok && [401, 403].includes(v.status), JSON.stringify(v));
  await p.eval(`location.hash = '#/w/${DESIGN}'`);
  check("after the bypass attempts the feed is unchanged", await p.waitFor(`${qa("announcement")}.length===2 && ${qa("a-title")}[0].textContent!=='pwn'`));

  // ---------- outsider (same tenant) changing the workspace id in the address bar
  p = await newPage(); await open(p); await signIn(p, "sam"); await p.waitFor(`!!${q("workspace-list")}`);
  await p.eval(`location.hash = '#/w/${DESIGN}'`);
  check("outsider who edits the workspace id gets a refusal and no announcements", await p.waitFor(`!!${q("problem")}`) && await p.eval(`${qa("announcement")}.length===0 && !document.body.innerText.includes('Welcome to the Design Team')`));
  await p.shot("6-outsider-refused");
  await p.eval(`location.hash = '#/w/${DESIGN}/people'`);
  check("outsider gets no People list either", await p.waitFor(`!!${q("problem")}`) && await p.eval(`${qa("person")}.length===0`));
  const o1 = await viaApi(p, `api.hub.post('${DESIGN}','pwn','pwn')`); const o2 = await viaApi(p, `api.hub.remove('00000000-0000-4000-8000-0000000000e1')`);
  check("outsider cannot post or delete in Design via the API", !o1.ok && !o2.ok && [401, 403].includes(o1.status) && [401, 403].includes(o2.status), JSON.stringify([o1, o2]));
  await p.eval(`location.hash = '#/w/not-a-valid-id'`);
  check("a malformed workspace id is rejected in the UI", await p.waitFor(`!!${q("problem")}`));

  // ---------- other tenant manager and an account with no employee record
  p = await newPage(); await open(p); await signIn(p, "olive"); await p.waitFor(`!!${q("workspace-list")}`);
  await p.eval(`location.hash = '#/w/${DESIGN}'`);
  check("a manager of another company is refused Design", await p.waitFor(`!!${q("problem")}`) && await p.eval(`${qa("announcement")}.length===0`));
  p = await newPage(); await open(p); await signIn(p, "nina");
  check("a signed-in account with no employee record sees an empty hub", await p.waitFor(`!!${q("no-workspaces")}`));
} catch (e) {
  check("test run completed without an unexpected error", false, String(e && e.stack || e));
} finally {
  chrome.kill("SIGTERM"); await sleep(500); rmSync(PROFILE, { recursive: true, force: true });
}
console.log(`\n${results.length - failed}/${results.length} browser checks passed`);
process.exit(failed ? 1 : 0);
