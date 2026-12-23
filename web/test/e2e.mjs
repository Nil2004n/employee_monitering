// Browser end-to-end test: real Chromium (headless) against the local demo gateway, driven over the DevTools protocol
// (no test framework needed). Needs web/dev/up.sh running. Synthetic data only. Usage: node test/e2e.mjs [screenshotDir]
import { readFileSync, mkdirSync } from "node:fs";
import { launchChrome, newPage as newPageOn, sleep } from "./cdp.mjs";

const D = "/tmp/hub-demo";
const BASE = `http://127.0.0.1:${readFileSync(`${D}/port`, "utf8").trim()}`;
const PW = JSON.parse(readFileSync(`${D}/passwords.json`, "utf8"));
const SHOTS = process.argv[2];
if (SHOTS) mkdirSync(SHOTS, { recursive: true });
const DESIGN = "00000000-0000-4000-8000-0000000000b1", SUPPORT = "00000000-0000-4000-8000-0000000000b2", OTHER = "00000000-0000-4000-8000-0000000000b3";
const PROFILE = "/tmp/hub-chrome-prof", PORT = 9333;

let results = [], failed = 0;
const check = (name, ok, detail = "") => { results.push({ name, ok, detail }); if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + name + (ok ? "" : "  <- " + detail)); };

const chrome = await launchChrome({ port: PORT, profile: PROFILE });
const newPage = () => newPageOn(chrome);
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
  await p.shot(SHOTS, "1-sign-in");
  await signIn(p, "maya");

  // ---------- manager
  check("manager signs in and sees the workspace landing page", await p.waitFor(`${qa("workspace")}.length===2`));
  const cards = await p.eval(`${qa("workspace")}.map(c=>c.innerText.replace(/\\s+/g,' '))`);
  check("landing lists Design Team as Owner and Support Team as Collaborator", cards.some((c) => /Design Team/.test(c) && /Owner/.test(c)) && cards.some((c) => /Support Team/.test(c) && /Collaborator/.test(c)), JSON.stringify(cards));
  await p.eval(`location.hash="#/workspaces"`); await p.waitFor(`${qa("workspace")}.length===2 && !!${q("join-form")}`);   // the clock-in code note lives on the My workspace page
  const wsCards = await p.eval(`${qa("workspace")}.map(c=>c.innerText.replace(/\\s+/g,' '))`);
  check("the clock-in code is shown as an agent code, not a join credential", wsCards.length === 2 && wsCards.every((c) => /not a way to join/.test(c)));
  await p.eval(`location.hash="#/"`); await p.waitFor(`${qa("workspace")}.length===2`);
  await p.shot(SHOTS, "2-landing-manager");
  await p.send("Page.reload");
  check("reloading the page keeps the signed-in session (the landing page reappears, no sign-in form)", await p.waitFor(`${qa("workspace")}.length===2`) && await p.eval(`!${q("signin")} && document.getElementById('who').textContent==='maya@example.test'`));
  await p.eval(`location.hash = '#/w/${DESIGN}'`);
  check("manager sees the announcement composer", await p.waitFor(`!!${q("composer")}`));
  check("manager sees the two seeded announcements with edit/delete controls", await p.waitFor(`${qa("announcement")}.length===2 && ${qa("edit")}.length===2 && ${qa("delete")}.length===2`));
  const xss = `<img src=x onerror="window.__pwned=1"><script>window.__pwned=1</script>`;
  await p.eval(`(()=>{ ${q("new-title")}.value='Hello <b>team</b>'; ${q("new-body")}.value=${JSON.stringify(xss)}; ${q("post")}.click(); })()`);
  check("manager posts an announcement; it appears in the feed", await p.waitFor(`${qa("announcement")}.length===3`));
  check("markup in an announcement is shown as text, never run", await p.eval(`document.querySelector('[data-testid="feed"] img')===null && document.querySelector('[data-testid="feed"] script')===null && window.__pwned===undefined && ${qa("a-body")}[0].textContent.includes('<img src=x')`));
  await p.shot(SHOTS, "3-announcements-manager");
  await p.eval(`${qa("edit")}[0].click()`);
  await p.eval(`(()=>{ ${q("edit-title")}.value='Edited title'; ${q("save")}.click(); })()`);
  check("manager edits an announcement", await p.waitFor(`${qa("a-title")}[0].textContent==='Edited title'`));
  await p.eval(`${qa("delete")}[0].click()`); await p.eval(`${q("confirm-delete")}.click()`);
  check("manager deletes it (after confirming)", await p.waitFor(`${qa("announcement")}.length===2`));
  await p.eval(`location.hash = '#/w/${DESIGN}/people'`);
  check("manager's People view lists all three members", await p.waitFor(`${qa("person")}.length===3`));
  await p.shot(SHOTS, "4-people-manager");
  const asManagerElsewhere = await viaApi(p, `api.hub.post('${SUPPORT}','x','y')`);
  check("manager cannot post in the workspace where they are only an employee (API)", !asManagerElsewhere.ok && [401, 403].includes(asManagerElsewhere.status), JSON.stringify(asManagerElsewhere));
  await p.eval(`document.getElementById('signout').click()`);
  check("sign out returns to the sign-in form", await p.waitFor(`!!${q("signin")}`));
  const afterSignOut = await viaApi(p, `api.hub.workspaces()`);
  check("after sign out the API refuses (no session)", !afterSignOut.ok && [401, 403].includes(afterSignOut.status), JSON.stringify(afterSignOut));

  // ---------- member
  p = await newPage(); await open(p); await signIn(p, "eli"); await p.waitFor(`!!${q("workspace-list")}`);
  check("member sees only their own workspace", await p.eval(`${qa("workspace")}.length===1 && ${qa("role")}[0].textContent==='Collaborator'`));
  await p.eval(`location.hash = '#/w/${DESIGN}'`);
  check("member reads the announcements", await p.waitFor(`${qa("announcement")}.length===2`));
  check("member sees no composer and no edit/delete controls", await p.eval(`!${q("composer")} && ${qa("edit")}.length===0 && ${qa("delete")}.length===0`));
  await p.shot(SHOTS, "5-announcements-member");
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
  await p.shot(SHOTS, "6-outsider-refused");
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
  await chrome.close();
}
console.log(`\n${results.length - failed}/${results.length} browser checks passed`);
process.exit(failed ? 1 : 0);
