// Class code and membership management in real Chromium against the local dev server (fresh demo data expected). Management lives in Settings -> Members:
// the Owner turns the class code on, a person of the same organisation joins as a Collaborator with it, the Owner makes them an Admin and back, removes them, resets the
// code; Collaborators see no management controls; another organisation cannot join; a Collaborator can leave. Synthetic data only.
import { readFileSync, mkdirSync } from "node:fs";
import { launchChrome, newPage, sleep } from "./cdp.mjs";
const D = process.env.HUB_DIR || "/tmp/hub-demo"; const BASE = `http://127.0.0.1:${readFileSync(`${D}/port`, "utf8").trim()}`; const PW = JSON.parse(readFileSync(`${D}/passwords.json`, "utf8"));
const SHOTS = process.argv[2]; if (SHOTS) mkdirSync(SHOTS, { recursive: true });
const DESIGN = "00000000-0000-4000-8000-0000000000b1", SUPPORT = "00000000-0000-4000-8000-0000000000b2";
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const chrome = await launchChrome({ port: 9342, profile: "/tmp/hub-chrome-classroom" });
const q = (t) => `document.querySelector('[data-testid="${t}"]')`, qa = (t) => `[...document.querySelectorAll('[data-testid="${t}"]')]`;
async function login(who) { const p = await newPage(chrome); await p.send("Page.navigate", { url: BASE + "/" }); await p.waitFor(`!!${q("email")}`); await p.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(who + "@example.test")}; ${q("password")}.value=${JSON.stringify(PW[who + "@example.test"])}; ${q("signin")}.click(); })()`); await p.waitFor(`!!(${q("workspace-list")} || ${q("empty-state")})`); return p; }
const go = async (p, h) => { await p.eval(`location.hash=${JSON.stringify(h)}`); await sleep(300); };
const row = (email) => `${qa("member")}.find((r) => r.dataset.email === ${JSON.stringify(email)})`;
const click = (p, expr) => p.eval(`${expr}.click()`);
try {
  const m = await login("maya"); await go(m, `#/w/${DESIGN}/settings`); await m.waitFor(`!!${q("code-panel")}`);
  check("R1 the Owner sees Settings with a class-code panel and the Members section", await m.eval(`!!${q("settings-members")} && ${q("my-role")}.dataset.role==='owner' && !!${q("no-code")}`));
  await go(m, `#/w/${DESIGN}/team`); await m.waitFor(`!!${q("team")}`);
  check("R1b the Owner (who has monitoring access) sees the Team overview with a Sessions link per person, task counts, and a prompt for submissions waiting for review, under the workspace header", await m.eval(`${qa("team-row").length}>=3 && ${qa("team-sessions").length}>=3 && ${q("team-waiting")}.textContent.includes('waiting for review') && ${q("ws-name")}.textContent==='Design Team'`));
  await go(m, `#/w/${DESIGN}/settings`); await m.waitFor(`!!${q("code-panel")}`);
  await click(m, q("code-on")); check("R2 the Owner turns the class code on and sees a 12-character code", await m.waitFor(`!!${q("class-code")}`) && await m.eval(`/^[0-9a-f]{12}$/.test(${q("class-code")}.textContent) && ${q("code-state")}.textContent==='On'`));
  const code = await m.eval(`${q("class-code")}.textContent`); await m.shot(SHOTS, "c1-owner-settings");
  const e = await login("eli"); await go(e, `#/w/${DESIGN}/settings`); await e.waitFor(`!!${q("general-form")}`);
  check("S1 a Collaborator sees General settings read-only, no Members section, no class code", await e.eval(`!${q("settings-members")} && !${q("code-panel")} && ${q("g-name")}.disabled && !${q("g-save")}`));
  await go(e, `#/w/${DESIGN}/people`); await e.waitFor(`${qa("person")}.length>=2`);
  check("S2 on People a Collaborator sees the Owner and Admins and themselves, with only Leave for themselves", await e.eval(`${qa("person")}.length===2 && !${q("manage-members")} && !${q("remove")} && !!${q("leave")}`));
  const o = await login("olive"); await o.waitFor(`!!${q("workspace-list")} || !!${q("join-form")}`); await o.eval(`location.hash="#/workspaces"`); await o.waitFor(`!!${q("join-code")}`); await o.eval(`${q("join-code")}.value=${JSON.stringify(code)}; ${q("join-submit")}.click()`);
  check("J1 a member of another organisation cannot join with a valid code", await o.waitFor(`!!${q("problem")}`) && await o.eval(`!location.hash.includes('${DESIGN}')`));
  const n = await login("newt"); await n.shot(SHOTS, "c2-newt-landing");
  check("J2 a person in no workspace sees the empty state: create a workspace or accept an invitation, plus the code form", await n.eval(`!!${q("empty-state")} && !!${q("to-create")} && !!${q("invite-hint")} && !!${q("join-form")}`));
  await n.eval(`${q("join-code")}.value='000000000000'; ${q("join-submit")}.click()`);
  check("J3 a wrong code is refused without saying why", await n.waitFor(`!!${q("problem")}`) && await n.eval(`${q("problem")}.textContent.includes('not valid, or joining is turned off')`));
  await n.eval(`${q("join-code")}.value=${JSON.stringify(code.toUpperCase())}; ${q("join-submit")}.click()`);
  check("J4 the right code (any case) joins and lands in the workspace", await n.waitFor(`location.hash.includes('${DESIGN}')`));
  await go(n, "#/"); await n.waitFor(`${qa("workspace")}.length===1`);
  check("J5 the landing page shows the workspace with the Collaborator badge", await n.eval(`${q("role")}.textContent==='Collaborator' && ${q("role")}.dataset.role==='employee'`));
  await go(n, `#/w/${DESIGN}/settings`); await n.waitFor(`!!${q("general-form")}`);
  check("J6 a new Collaborator has no Members section and no class code", await n.eval(`!${q("settings-members")} && !${q("code-panel")}`));
  // a brand-new account (no employee record at all) joins with the same code
  const NEWMAIL = `joiner.${Date.now().toString(36)}@example.test`, NEWPW = "correct-horse-battery-1"; const post = (p, b) => fetch(BASE + p, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(b) }).then((r) => r.json());
  await post("/auth/v1/signup", { email: NEWMAIL, password: NEWPW }); const jt = (await (await fetch(`${BASE}/dev/mail?to=${encodeURIComponent(NEWMAIL)}`)).json()).map((x) => /#\/confirm\/([0-9a-f]{48})/.exec(x.body)).find(Boolean)[1]; await post("/auth/v1/verify", { type: "signup", token: jt });
  const jp = await newPage(chrome); await jp.send("Page.navigate", { url: BASE + "/" }); await jp.waitFor(`!!${q("email")}`); await jp.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(NEWMAIL)}; ${q("password")}.value=${JSON.stringify(NEWPW)}; ${q("signin")}.click(); })()`); await jp.waitFor(`!!${q("empty-state")}`);
  await jp.eval(`${q("join-code")}.value=${JSON.stringify(code)}; ${q("join-submit")}.click()`);
  check("J7 a brand-new account with no employee record joins with the class code and lands in the workspace", await jp.waitFor(`location.hash.includes('${DESIGN}')`));
  await go(jp, "#/"); await jp.waitFor(`${qa("workspace")}.length===1`);
  check("J8 ... as a Collaborator, with no management section", await jp.eval(`${q("role")}.dataset.role==='employee'`));
  await go(m, "#/"); await go(m, `#/w/${DESIGN}/settings/members`); await m.waitFor(`${qa("member")}.length===5`);
  check("T1 the Owner sees the new Collaborators in Members", await m.eval(`!!${row("newt@example.test")} && ${row("newt@example.test")}.dataset.role==='employee'`));
  await click(m, `${row("newt@example.test")}.querySelector('[data-testid="make-admin"]')`);
  check("T2 the Owner makes them an Admin (shown as Admin) with NO monitoring access", await m.waitFor(`${row("newt@example.test")}.dataset.role==='manager' && ${row("newt@example.test")}.querySelector('[data-testid="member-role"]').textContent==='Admin'`) && await m.eval(`${row("newt@example.test")}.querySelector('[data-testid="monitoring-toggle"]').getAttribute('aria-pressed')==='false'`));
  await go(n, "#/"); await go(n, `#/w/${DESIGN}/settings/members`); await n.waitFor(`!!${q("members")}`);
  check("T3 the new Admin sees Members and the invite form, but no role controls, no transfer, cannot remove the Owner, and may invite Collaborators only", await n.eval(`!!${q("invite-form")} && !${q("make-admin")} && !${q("make-collaborator")} && !${row("maya@example.test")}.querySelector('[data-testid="remove"]') && !${q("transfer-form")} && [...${q("iv-role")}.options].every((o) => o.value==='employee')`));
  await go(n, `#/w/${DESIGN}/settings`); await n.waitFor(`!!${q("general-form")}`);
  check("T3b ... and sees the class code on General", await n.eval(`!!${q("code-panel")} && !${q("g-name")}.disabled`));
  await click(m, `${row("newt@example.test")}.querySelector('[data-testid="make-collaborator"]')`);
  check("T4 the Owner makes them a Collaborator again", await m.waitFor(`${row("newt@example.test")}.dataset.role==='employee'`));
  m.eval("window.confirm = () => true"); await click(m, `${row("newt@example.test")}.querySelector('[data-testid="remove"]')`);
  check("T5 the Owner removes them", await m.waitFor(`!${row("newt@example.test")}`));
  await go(n, "#/"); await sleep(300);
  check("T6 the removed person is back to the empty state", await n.waitFor(`!!${q("empty-state")}`));
  await go(m, `#/w/${DESIGN}/settings`); await m.waitFor(`!!${q("code-panel")}`); await click(m, q("code-reset")); await m.waitFor(`${q("class-code")}.textContent !== ${JSON.stringify(code)}`);
  await n.eval(`${q("join-code")}.value=${JSON.stringify(code)}; ${q("join-submit")}.click()`);
  check("T7 after a reset the old code stops working", await n.waitFor(`!!${q("problem")}`));
  await click(m, q("code-off")); check("T8 the Owner can turn the code off", await m.waitFor(`${q("code-state")}.textContent==='Off'`));
  const a = await login("ana"); await go(a, `#/w/${SUPPORT}/settings`); await a.waitFor(`!!${q("general-form")}`);
  check("X1 a Collaborator of Support sees no management there", await a.eval(`!${q("settings-members")} && !${q("code-panel")}`));
  const s = await login("sam"); await go(s, `#/w/${DESIGN}/settings/members`);
  check("X2 the Owner of another workspace has no access to this one", await s.waitFor(`!!${q("problem")}`) && await s.eval(`!${q("members")}`));
  e.eval("window.confirm = () => true"); await go(e, `#/w/${DESIGN}/people`); await e.waitFor(`!!${q("leave")}`); await click(e, q("leave"));
  check("L1 a Collaborator can leave the workspace and then has none", await e.waitFor(`!!${q("empty-state")}`));
} catch (err) { check("run completed without an unexpected error", false, String(err && err.stack || err)); }
finally { await chrome.close(); }
console.log(`\n${total - failed}/${total} class-code and membership browser checks passed`); process.exit(failed ? 1 : 0);
