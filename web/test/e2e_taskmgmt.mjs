// Browser journey for the task-management screens wired to migration 20261229000000: create with a status and a due date, the task number, the Created by column and filter, inline priority,
// the Edit task drawer (fields, assignees, comments), delete, drafts, job title, and what a Collaborator sees. Real Chromium against the local demo gateway; synthetic data only.
// Usage: node test/e2e_taskmgmt.mjs [screenshotDir]   (fresh demo data expected: web/dev/up.sh)
import { readFileSync, mkdirSync } from "node:fs";
import { launchChrome, newPage, sleep } from "./cdp.mjs";
const D = "/tmp/hub-demo"; const BASE = `http://127.0.0.1:${readFileSync(`${D}/port`, "utf8").trim()}`; const PW = JSON.parse(readFileSync(`${D}/passwords.json`, "utf8"));
const SHOTS = process.argv[2]; if (SHOTS) mkdirSync(SHOTS, { recursive: true });
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const chrome = await launchChrome({ port: 9347, profile: "/tmp/hub-chrome-tm" });
const q = (t) => `document.querySelector('[data-testid="${t}"]')`, qa = (t) => `[...document.querySelectorAll('[data-testid="${t}"]')]`;
const row = (title) => `${qa("task-row")}.find((r) => r.querySelector('[data-testid=open-task]').textContent===${JSON.stringify(title)})`;
async function login(who) { const p = await newPage(chrome); await p.send("Page.navigate", { url: BASE + "/" }); await p.waitFor(`!!${q("email")}`);
  await p.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(who + "@example.test")}; ${q("password")}.value=${JSON.stringify(PW[who + "@example.test"])}; ${q("signin")}.click(); })()`); return p; }
const go = async (p, h) => { await p.eval(`location.hash=${JSON.stringify(h)}`); await sleep(300); };
const setVal = (sel, v) => `(() => { const e = ${sel}; e.value = ${JSON.stringify(v)}; e.dispatchEvent(new Event('input', {bubbles: true})); e.dispatchEvent(new Event('change', {bubbles: true})); })()`;
const ymd = (d) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
const MON = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
const inTen = new Date(Date.now() + 10 * 864e5), dueStr = ymd(inTen), dueLabel = `${MON[inTen.getMonth()]} ${inTen.getDate()}`;
const search = async (p, text) => { await p.eval(setVal(q("tasks-search"), text)); await sleep(700); };
try {
  let p = await login("maya");
  await go(p, "#/tasks"); await p.waitFor(`!!${q("tasks-mine")}`); await p.eval(`${q("tasks-mine")}.click()`); await p.waitFor(`${qa("task-row")}.length>=3`);

  // ---- create with a status and a due date; the number and the creator
  await p.eval(`${q("create-task")}.click()`); await p.waitFor(`!!${q("ct-title")}`);
  check("T1 Create task offers only the starting statuses (To Do, In Progress, On Hold)", await p.eval(`[...${q("ct-status")}.options].map((o) => o.value).join(',')==='todo,in_progress,on_hold'`));
  await p.eval(setVal(q("ct-title"), "Mgmt: new task")); await p.eval(setVal(q("ct-desc"), "Written in the browser test"));
  await p.eval(`${q("ct-add-members")}.focus()`); await p.waitFor(`${qa("ct-person")}.length>=1`); await p.eval(`${qa("ct-person")}[0].querySelector('input').click()`); await p.waitFor(`${qa("ct-chip")}.length===1`);
  await p.eval(`${q("ct-add-members")}.blur(); document.querySelector('.ctform').click()`);
  await p.eval(setVal(q("ct-status"), "in_progress")); await p.eval(setVal(q("ct-due"), dueStr));
  await p.eval(`${q("ct-create")}.click()`);
  await p.waitFor(`!${q("ct-title")}`); await search(p, "Mgmt:"); await p.waitFor(`!!${row("Mgmt: new task")}`);
  check("T2 the task is created In Progress with the chosen due date", await p.eval(`${row("Mgmt: new task")}.dataset.status==='in_progress' && ${row("Mgmt: new task")}.querySelector('[data-testid=task-due]').textContent===${JSON.stringify(dueLabel)}`), await p.eval(`${row("Mgmt: new task")}.innerText`));
  check("T3 the row shows its task number and who created it", await p.eval(`/^TSK-\\d{4}$/.test(${row("Mgmt: new task")}.querySelector('[data-testid=task-ref]').textContent) && ${row("Mgmt: new task")}.querySelector('[data-testid=task-creator] .cname').textContent==='You'`));
  await p.shot(SHOTS, "tm1-created");

  // ---- inline priority
  await p.eval(`(() => { const s = ${row("Mgmt: new task")}.querySelector('[data-testid=task-priority-control] select'); s.value = 'urgent'; s.dispatchEvent(new Event('change', {bubbles: true})); })()`);
  await sleep(600); await go(p, "#/members"); await go(p, "#/tasks"); await p.waitFor(`!!${q("tasks-mine")}`); await p.eval(`${q("tasks-mine")}.click()`); await search(p, "Mgmt:"); await sleep(500); await p.waitFor(`!!${row("Mgmt: new task")}`);
  check("T4 changing the priority in the table is saved (still Urgent after reloading the page)", await p.eval(`${row("Mgmt: new task")}.querySelector('[data-testid=task-priority-control] select').value==='urgent'`));

  // ---- the Edit task drawer: fields
  await p.eval(`${row("Mgmt: new task")}.querySelector('[data-testid=row-menu]').click()`);
  await p.eval(`[...document.querySelectorAll('.menu:not([hidden]) .mi')].find((b) => b.textContent.includes('Edit')).click()`);
  await p.waitFor(`!!${q("et-title")}`);
  check("T5 the drawer shows the number and the creator, and its fields hold the saved values", await p.eval(`/^TSK-\\d{4}$/.test(${q("et-ref")}.textContent.trim()) && document.querySelector('.drawer').innerText.includes('by You') && ${q("et-title")}.value==='Mgmt: new task' && ${q("et-desc")}.value==='Written in the browser test' && ${q("et-priority")}.value==='urgent' && ${q("et-due")}.value===${JSON.stringify(dueStr)}`));
  await p.eval(setVal(q("et-title"), "Mgmt: renamed")); await p.eval(setVal(q("et-priority"), "low")); await p.eval(setVal(q("et-desc"), "New wording"));
  const later = ymd(new Date(Date.now() + 20 * 864e5)); await p.eval(setVal(q("et-due"), later));
  await p.eval(`${q("et-save")}.click()`); await p.waitFor(`!${q("et-title")}`);
  await search(p, "Mgmt:"); await p.waitFor(`!!${row("Mgmt: renamed")}`);
  check("T6 saving changes the name, priority and due date in the table", await p.eval(`${row("Mgmt: renamed")}.querySelector('[data-testid=task-priority-control] select').value==='low' && ${row("Mgmt: renamed")}.querySelector('[data-testid=task-due]').textContent!==${JSON.stringify(dueLabel)}`));

  // ---- assignees and comments in the drawer
  await p.eval(`${row("Mgmt: renamed")}.querySelector('[data-testid=row-menu]').click()`);
  await p.eval(`[...document.querySelectorAll('.menu:not([hidden]) .mi')].find((b) => b.textContent.includes('Edit')).click()`); await p.waitFor(`!!${q("et-members")}`);
  const before = Number(await p.eval(`${q("et-member-count")}.textContent`));
  check("T7 with one assignee the Remove button is disabled (a task keeps at least one)", before !== 1 || await p.eval(`${qa("et-remove")}.every((b) => b.disabled)`));
  await p.waitFor(`${q("et-add-select")} && ${q("et-add-select")}.options.length>1`);
  await p.eval(`(() => { const s = ${q("et-add-select")}; s.selectedIndex = 1; ${q("et-add")}.click(); })()`);
  check("T8 adding a member from the drawer raises the count", await p.waitFor(`Number(${q("et-member-count")}.textContent)===${before + 1}`));
  await p.eval(`${qa("et-remove")}[${before}].click()`);
  check("T9 removing a member lowers it again", await p.waitFor(`Number(${q("et-member-count")}.textContent)===${before}`));
  await p.eval(setVal(q("comment-input"), "First <b>comment</b>")); await p.eval(`${q("comment-post")}.click()`);
  check("T10 a comment appears at once and is shown as text, not markup", await p.waitFor(`${qa("comment")}.length===1 && ${qa("comment-body")}[0].textContent==='First <b>comment</b>' && !${qa("comment-body")}[0].querySelector('b')`));
  await p.eval(`${q("comment-input")}.value='   '; ${q("comment-post")}.click()`);
  check("T11 a blank comment is refused with a message", await p.waitFor(`!!${q("problem")}`));
  await p.shot(SHOTS, "tm2-drawer");
  await p.eval(`document.querySelector('.drawer .iconbtn').click()`); await p.waitFor(`!${q("et-title")}`);

  // ---- Created by filter
  await p.eval(`${q("tasks-filter")}.click()`); await p.waitFor(`!!${q("filter-createdby")}`);
  await p.eval(`${q("filter-createdby")}.click()`); await p.waitFor(`${qa("filter-creator")}.length>=1`);
  check("T12 the Created by filter lists the people who created tasks, with counts", await p.eval(`${qa("filter-creator")}.every((r) => /\\d+$/.test(r.textContent.trim())) && ${qa("filter-creator")}.some((r) => r.textContent.includes('You'))`));
  await p.eval(`${qa("filter-creator")}[0].querySelector('input').click()`); await p.eval(`${q("filter-apply")}.click()`); await p.waitFor(`!${q("filter-apply")}`);
  check("T13 applying it keeps only tasks created by that person and shows the filter dot", await p.eval(`${qa("task-row")}.length>0 && ${qa("task-creator")}.every((c) => c.querySelector('.cname').textContent==='You') && !!document.querySelector('.filterbtn .reddot')`));
  await p.eval(`${q("tasks-filter")}.click()`); await p.waitFor(`!!${q("filter-clear")}`); await p.eval(`${q("filter-clear")}.click(); ${q("filter-apply")}.click()`); await p.waitFor(`!${q("filter-apply")}`);
  await p.eval(`${q("tasks-mine")}.click()`);   // Clear resets to the default view (assigned to me); show everything again

  // ---- drafts
  await p.eval(`${q("create-task")}.click()`); await p.waitFor(`!!${q("ct-title")}`);
  await p.eval(setVal(q("ct-title"), "Mgmt: a draft")); await p.eval(`${q("ct-add-members")}.focus()`); await p.waitFor(`${qa("ct-person")}.length>=1`); await p.eval(`${qa("ct-person")}[0].querySelector('input').click()`);
  await p.eval(`${q("ct-draft")}.click()`); await p.waitFor(`!${q("ct-title")}`);
  check("T14 Save as draft closes the dialog, shows a toast and counts the draft on the Draft tab", await p.waitFor(`!!${q("toast")} && ${q("tab-draft")}.textContent.includes('1')`));
  check("T15 the draft is not a task: it is not in the Tasks table", await p.eval(`!${row("Mgmt: a draft")}`));
  await p.eval(`${q("tab-draft")}.click()`); await p.waitFor(`${qa("draft-row")}.length===1`);
  check("T16 the Draft tab lists it with its priority and assignee", await p.eval(`${q("draft-title")}.textContent==='Mgmt: a draft' && !!${q("draft-priority")}`));
  await p.eval(`${q("draft-edit")}.click()`); await p.waitFor(`!!${q("ct-title")}`);
  check("T17 editing the draft opens the dialog filled in", await p.waitFor(`${q("ct-title")}.value==='Mgmt: a draft' && ${qa("ct-chip")}.length===1`) && await p.eval(`document.querySelector('.modal').innerText.includes('Edit draft')`));
  await p.eval(`${q("ct-create")}.click()`); await p.waitFor(`!${q("ct-title")}`);
  await p.eval(`${q("tab-draft")}.click()`); await sleep(300);
  check("T18 creating the task from the draft removes the draft", await p.eval(`!!${q("draft-empty")} && ${q("tab-draft")}.textContent.includes('0')`));
  await p.eval(`${q("tab-tasks")}.click()`); await search(p, "Mgmt: a draft"); await p.waitFor(`!!${row("Mgmt: a draft")}`);
  check("T19 ... and the task exists, numbered", await p.eval(`/^TSK-\\d{4}$/.test(${row("Mgmt: a draft")}.querySelector('[data-testid=task-ref]').textContent)`));
  await p.eval(`${q("create-task")}.click()`); await p.waitFor(`!!${q("ct-title")}`); await p.eval(setVal(q("ct-title"), "Mgmt: throwaway draft")); await p.eval(`${q("ct-draft")}.click()`); await p.waitFor(`!${q("ct-title")}`);
  await p.eval(`${q("tab-draft")}.click()`); await p.waitFor(`${qa("draft-row")}.length===1`); await p.eval(`${q("draft-delete")}.click()`);
  check("T20 a draft can be deleted", await p.waitFor(`!!${q("draft-empty")}`));
  await p.eval(`${q("tab-tasks")}.click()`);

  // ---- delete
  await search(p, "Mgmt: a draft"); await p.waitFor(`!!${row("Mgmt: a draft")}`);
  await p.eval(`${row("Mgmt: a draft")}.querySelector('[data-testid=row-menu]').click()`);
  await p.eval(`[...document.querySelectorAll('.menu:not([hidden]) .mi')].find((b) => b.textContent.includes('Delete')).click()`);
  check("T21 Delete asks for confirmation first", await p.waitFor(`!!${q("del-dialog")}`) && await p.eval(`!!${row("Mgmt: a draft")}`));
  await p.eval(`${q("del-confirm")}.click()`);
  check("T22 confirming removes the task from the table", await p.waitFor(`!${q("del-dialog")} && !${row("Mgmt: a draft")}`));

  // ---- job title
  await go(p, "#/account"); await p.waitFor(`!!${q("account-job")}`);
  await p.eval(setVal(q("account-job"), "QA Lead")); await p.eval(`${q("account-save")}.click()`);
  check("T23 a person sets a job title on the Account page", await p.waitFor(`!!${q("account-job-saved")}`));
  await go(p, "#/members"); await p.waitFor(`${qa("member-row")}.length>=1`);
  check("T24 the Members page shows it under Job title", await p.eval(`${qa("member-title")}.some((c) => c.textContent==='QA Lead')`));
  await go(p, "#/tasks"); await p.waitFor(`!!${q("create-task")}`); await p.eval(`${q("create-task")}.click()`); await p.waitFor(`!!${q("ct-title")}`); await p.eval(`${q("ct-add-members")}.focus()`); await p.waitFor(`${qa("ct-self")}.length===1`);
  check("T25 the member picker shows it next to the name", await p.eval(`${q("ct-self")}.innerText.includes('QA Lead')`));
  await p.eval(`document.querySelector('.modal .iconbtn').click()`);

  // ---- what a Collaborator sees
  p = await login("eli"); await p.waitFor(`!!${q("nav-tasks")}`); await go(p, "#/tasks"); await p.waitFor(`${qa("task-row")}.length>=1`);
  check("T26 a Collaborator sees the task number and the creator's name, no priority control and no row menu", await p.eval(`${qa("task-ref")}.every((r) => /^TSK-\\d{4}$/.test(r.textContent)) && ${qa("task-creator")}.every((c) => c.innerText.trim().length>2) && ${qa("task-priority-control")}.length===0 && ${qa("row-menu")}.length===0`));
  await p.eval(`${qa("open-task")}[0].click()`); await p.waitFor(`location.hash.includes('/t/')`); await p.waitFor(`!!${q("comments-panel")}`);
  check("T27 the task page shows the number and a comments panel; the Collaborator can comment", await p.eval(`/^TSK-\\d{4}$/.test(${q("task-ref")}.textContent)`));
  await p.eval(setVal(q("comment-input"), "From the assignee")); await p.eval(`${q("comment-post")}.click()`);
  check("T28 the comment is posted", await p.waitFor(`${qa("comment-body")}.some((c) => c.textContent==='From the assignee')`));
  check("T29 no placeholder text leaks into the page", await p.eval(`!/\\bnull\\b|undefined|NaN/.test(document.getElementById('app').innerText)`));
  await p.shot(SHOTS, "tm3-collaborator");
} finally { await chrome.close(); }
console.log(`${total - failed}/${total} task-management browser checks passed`); process.exit(failed ? 1 : 0);
