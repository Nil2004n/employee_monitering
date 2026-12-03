// Classroom-style roles in real Chromium against the local demo: the owner turns the class code on, a new person joins as a student with it, the owner makes them a teacher
// and back, removes them, resets the code; a student sees no teacher controls; an outsider cannot join. Fresh demo data expected. Synthetic data only.
import { readFileSync, mkdirSync } from "node:fs";
import { launchChrome, newPage, sleep } from "./cdp.mjs";
const D = "/tmp/hub-demo"; const BASE = `http://127.0.0.1:${readFileSync(`${D}/port`, "utf8").trim()}`; const PW = JSON.parse(readFileSync(`${D}/passwords.json`, "utf8"));
const SHOTS = process.argv[2]; if (SHOTS) mkdirSync(SHOTS, { recursive: true });
const DESIGN = "00000000-0000-4000-8000-0000000000b1";
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const chrome = await launchChrome({ port: 9342, profile: "/tmp/hub-chrome-classroom" });
const q = (t) => `document.querySelector('[data-testid="${t}"]')`, qa = (t) => `[...document.querySelectorAll('[data-testid="${t}"]')]`;
async function login(who) { const p = await newPage(chrome); await p.send("Page.navigate", { url: BASE + "/" }); await p.waitFor(`!!${q("email")}`); await p.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(who + "@example.test")}; ${q("password")}.value=${JSON.stringify(PW[who + "@example.test"])}; ${q("signin")}.click(); })()`); await p.waitFor(`!!(${q("workspace-list")} || ${q("no-workspaces")})`); return p; }
const go = async (p, h) => { await p.eval(`location.hash=${JSON.stringify(h)}`); await sleep(300); };
const row = (email) => `${qa("person")}.find((r) => r.innerText.includes(${JSON.stringify(email)}))`;
const click = (p, expr) => p.eval(`${expr}.click()`);
try {
  const m = await login("maya"); await go(m, `#/w/${DESIGN}/people`); await m.waitFor(`${qa("person")}.length>=3`);
  check("R1 the owner sees Owner teacher / Student labels and a class-code panel", await m.eval(`${row("maya@")}.querySelector('[data-testid="person-role"]').textContent==='Owner teacher' && ${row("eli@")}.querySelector('[data-testid="person-role"]').textContent==='Student' && !!${q("code-panel")}`));
  check("R2 the owner has no Leave or Remove for themselves", await m.eval(`!${row("maya@")}.querySelector('[data-testid="leave"], [data-testid="remove"]')`));
  check("R3 no class code exists yet", await m.eval(`!!${q("no-code")}`));
  await click(m, q("code-on")); check("R4 the owner turns the class code on and sees a 12-character code", await m.waitFor(`!!${q("class-code")}`) && await m.eval(`/^[0-9a-f]{12}$/.test(${q("class-code")}.textContent) && ${q("code-state")}.textContent==='On'`));
  const code = await m.eval(`${q("class-code")}.textContent`); await m.shot(SHOTS, "c1-owner-people");
  const e = await login("eli"); await go(e, `#/w/${DESIGN}/people`); await e.waitFor(`${qa("person")}.length>=2`);
  check("S1 a student sees the teachers and themselves, no code panel and no teacher controls", await e.eval(`!${q("code-panel")} && !${q("make-teacher")} && !${q("remove")} && !!${q("leave")} && ${qa("person")}.length===2`));
  const o = await login("olive"); await o.eval(`${q("join-code")}.value=${JSON.stringify(code)}; ${q("join-submit")}.click()`);
  check("J1 a member of another organisation cannot join with a valid code", await o.waitFor(`!!${q("problem")}`) && await o.eval(`!location.hash.includes('${DESIGN}')`));
  const n = await login("newt"); await n.shot(SHOTS, "c2-newt-landing");
  check("J2 a person in no class sees the join form", await n.eval(`!!${q("no-workspaces")} && !!${q("join-form")}`));
  await n.eval(`${q("join-code")}.value='000000000000'; ${q("join-submit")}.click()`);
  check("J3 a wrong code is refused without saying why", await n.waitFor(`!!${q("problem")}`) && await n.eval(`${q("problem")}.textContent.includes('not valid, or joining is turned off')`));
  await n.eval(`${q("join-code")}.value=${JSON.stringify(code.toUpperCase())}; ${q("join-submit")}.click()`);
  check("J4 the right code (any case) joins and lands in the class as a Student", await n.waitFor(`location.hash.includes('${DESIGN}')`));
  await go(n, "#/"); await n.waitFor(`${qa("workspace")}.length===1`);
  check("J5 the landing page shows the class with the Student badge", await n.eval(`${q("role")}.textContent==='Student' && ${q("role")}.dataset.role==='employee'`));
  await go(n, `#/w/${DESIGN}/people`); await n.waitFor(`${qa("person")}.length>=2`);
  check("J6 a new student has no teacher controls", await n.eval(`!${q("code-panel")} && !${q("make-teacher")} && !${q("remove")}`));
  await go(m, "#/"); await go(m, `#/w/${DESIGN}/people`); await m.waitFor(`${qa("person")}.length===4`);
  check("T1 the owner now sees the new student", await m.eval(`!!${row("newt@")} && ${row("newt@")}.dataset.role==='employee'`));
  await click(m, `${row("newt@")}.querySelector('[data-testid="make-teacher"]')`);
  check("T2 the owner makes them a teacher (shown as Teacher)", await m.waitFor(`${row("newt@")}.dataset.role==='manager' && ${row("newt@")}.querySelector('[data-testid="person-role"]').textContent==='Teacher'`));
  await go(n, "#/"); await go(n, `#/w/${DESIGN}/people`); await n.waitFor(`!!${q("code-panel")}`);
  check("T3 the new teacher now sees the class code panel and everyone, but cannot remove or demote a teacher or the owner", await n.eval(`!!${q("code-panel")} && ${qa("person")}.length===4 && !${row("maya@")}.querySelector('[data-testid="remove"], [data-testid="make-student"]')`));
  await click(m, `${row("newt@")}.querySelector('[data-testid="make-student"]')`);
  check("T4 the owner makes them a student again", await m.waitFor(`${row("newt@")}.dataset.role==='employee'`));
  m.eval("window.confirm = () => true"); await click(m, `${row("newt@")}.querySelector('[data-testid="remove"]')`);
  check("T5 the owner removes them from the class", await m.waitFor(`!${row("newt@")}`));
  await go(n, "#/"); await sleep(300);
  check("T6 the removed person no longer has the class and is told to join again", await n.waitFor(`!!${q("no-workspaces")}`));
  await click(m, q("code-reset")); await m.waitFor(`${q("class-code")}.textContent !== ${JSON.stringify(code)}`);
  await n.eval(`${q("join-code")}.value=${JSON.stringify(code)}; ${q("join-submit")}.click()`);
  check("T7 after a reset the old code stops working", await n.waitFor(`!!${q("problem")}`));
  await click(m, q("code-off")); check("T8 the owner can turn the code off", await m.waitFor(`${q("code-state")}.textContent==='Off'`));
  const a = await login("ana"); await go(a, `#/w/00000000-0000-4000-8000-0000000000b2/people`); await a.waitFor(`${qa("person")}.length>=1`);
  check("X1 a student of Support sees no controls there", await a.eval(`!${q("code-panel")} && !${q("make-teacher")}`));
  const s = await login("sam"); await go(s, `#/w/${DESIGN}/people`);
  check("X2 the owner of another class has no access to this one", await s.waitFor(`!!${q("problem")}`) && await s.eval(`!${q("code-panel")}`));
  e.eval("window.confirm = () => true"); await click(e, q("leave"));
  check("L1 a student can leave the class and then has no workspace", await e.waitFor(`!!${q("no-workspaces")}`));
} catch (err) { check("run completed without an unexpected error", false, String(err && err.stack || err)); }
finally { await chrome.close(); }
console.log(`\n${total - failed}/${total} Classroom-roles browser checks passed`); process.exit(failed ? 1 : 0);
