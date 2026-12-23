// Browser journey for: task priority and estimate, task search and sorting, workspace description/icon/colour/target date, and task time in the portal
// (task page, team time by task, a person's time by task). Real Chromium against the local demo gateway; synthetic data only. Usage: node test/e2e_fields.mjs [screenshotDir]
import { readFileSync, mkdirSync } from "node:fs";
import { spawnSync } from "node:child_process";
import { launchChrome, newPage, sleep } from "./cdp.mjs";
const D = "/tmp/hub-demo"; const BASE = `http://127.0.0.1:${readFileSync(`${D}/port`, "utf8").trim()}`; const PW = JSON.parse(readFileSync(`${D}/passwords.json`, "utf8"));
const SHOTS = process.argv[2]; if (SHOTS) mkdirSync(SHOTS, { recursive: true });
const DESIGN = "00000000-0000-4000-8000-0000000000b1", ELI = "00000000-0000-4000-8000-0000000000c2";
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const chrome = await launchChrome({ port: 9341, profile: "/tmp/hub-chrome-fields" });
const q = (t) => `document.querySelector('[data-testid="${t}"]')`, qa = (t) => `[...document.querySelectorAll('[data-testid="${t}"]')]`;
async function login(who) { const p = await newPage(chrome); await p.send("Page.navigate", { url: BASE + "/" }); await p.waitFor(`!!${q("email")}`); await p.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(who + "@example.test")}; ${q("password")}.value=${JSON.stringify(PW[who + "@example.test"])}; ${q("signin")}.click(); })()`); await p.waitFor(`!!${q("workspace-list")} || !!${q("no-workspaces")}`); return p; }
const go = async (p, h) => { await p.eval(`location.hash=${JSON.stringify(h)}`); await sleep(300); };
const reopen = async (p, h) => { await go(p, "#/"); await go(p, h); };
const set = (p, id, v) => p.eval(`(()=>{ const e = ${q(id)}; e.value = ${JSON.stringify(v)}; e.dispatchEvent(new Event('input', {bubbles:true})); e.dispatchEvent(new Event('change', {bubbles:true})); })()`);
const sql = (text) => { const r = spawnSync("/usr/lib/postgresql/18/bin/psql", ["-h", D, "-U", "postgres", "-X", "-q", "-v", "ON_ERROR_STOP=1", "-At", "-c", text], { encoding: "utf8" }); if (r.status !== 0) throw new Error(r.stderr); return r.stdout.trim(); };
const rowTitles = (p) => p.eval(`${qa("open-task")}.map((a) => a.textContent)`);
try {
  let m = await login("maya"); await go(m, `#/w/${DESIGN}/tasks`); await m.waitFor(`${qa("task-row")}.length>=5`);
  const before = await m.eval(`${qa("task-row")}.length`);
  check("P1 every existing task shows a priority and an estimate column (default Medium, no estimate)", await m.eval(`${qa("task-row")}.every((r) => r.querySelector('[data-testid="task-priority"]') && r.querySelector('[data-testid="task-estimate"]'))`) && await m.eval(`${qa("task-priority")}.every((b) => b.dataset.priority === 'medium')`));
  // publish with an urgent priority and an estimate
  await m.eval(`${q("new-task")}.querySelector('summary').click()`);
  await set(m, "new-task-title", "Urgent <b>estimated</b> task"); await set(m, "new-task-body", "Do it quickly."); await set(m, "new-task-priority", "urgent"); await set(m, "new-task-estimate", "2.5");
  await m.eval(`(()=>{ const s = ${q("new-task-assignee")}; s.value = [...s.options].find((o) => o.text.includes('eli@')).value; })()`);
  await m.eval(`${q("publish-task")}.click()`);
  check("P2 the manager publishes a task with priority Urgent and 2.5 hours", await m.waitFor(`!!${q("task-published")} && ${qa("task-row")}.length===${before + 1}`));
  check("P3 the list shows it as Urgent with its estimate (markup in the title stays text)", await m.eval(`(() => { const r = ${qa("task-row")}.find((x) => x.innerText.includes('Urgent <b>estimated</b> task')); return !!r && r.querySelector('[data-testid="task-priority"]').dataset.priority === 'urgent' && r.querySelector('[data-testid="task-estimate"]').textContent === '2.5 h estimated' && !r.querySelector('b'); })()`));
  await set(m, "new-task-title", "Plain default task"); await set(m, "new-task-body", "Nothing special.");
  await m.eval(`(()=>{ const s = ${q("new-task-assignee")}; s.value = [...s.options].find((o) => o.text.includes('eli@')).value; })()`);
  await m.eval(`${q("publish-task")}.click()`); await m.waitFor(`${qa("task-row")}.length===${before + 2}`);
  check("P4 a task published with the defaults is Medium with no estimate", await m.eval(`(() => { const r = ${qa("task-row")}.find((x) => x.innerText.includes('Plain default task')); return r.querySelector('[data-testid="task-priority"]').dataset.priority === 'medium' && r.querySelector('[data-testid="task-estimate"]').textContent === 'No estimate'; })()`));
  // search
  await set(m, "filter-search", "estimated"); await sleep(900);
  check("S1 searching narrows the list to the matching task", await m.waitFor(`${qa("task-row")}.length===1`) && (await rowTitles(m))[0].includes("Urgent"));
  await set(m, "filter-search", "%"); await sleep(900);
  check("S2 a % in the search is an ordinary character: no match and no error", await m.waitFor(`${qa("task-row")}.length===0 && !${q("problem")}`));
  await set(m, "filter-search", "nothing-like-this-zzzz"); await sleep(900);
  check("S3 no match shows the empty message", await m.waitFor(`!!${q("no-tasks")}`));
  await set(m, "filter-search", ""); await sleep(900); await m.waitFor(`${qa("task-row")}.length===${before + 2}`);
  // sort
  await set(m, "filter-sort", "priority"); await sleep(700);
  check("O1 sorting by priority puts the urgent task first", await m.waitFor(`${qa("task-row")}.length===${before + 2} && ${qa("task-priority")}[0].dataset.priority==='urgent'`));
  await set(m, "filter-sort", "title"); await sleep(700);
  const titles = await rowTitles(m);
  check("O2 sorting by title is alphabetical", JSON.stringify(titles) === JSON.stringify([...titles].sort((a, b) => a.toLowerCase().localeCompare(b.toLowerCase()))), titles.join(" | "));
  await set(m, "filter-sort", "deadline"); await sleep(700);
  check("O3 sorting by deadline works and keeps every task", await m.eval(`${qa("task-row")}.length===${before + 2}`));
  await m.shot(SHOTS, "f1-task-list");
  // detail
  await set(m, "filter-sort", "newest"); await set(m, "filter-search", "estimated"); await sleep(900); await m.waitFor(`${qa("task-row")}.length===1`);
  await m.eval(`${qa("open-task")}[0].click()`); await m.waitFor(`!!${q("task-title")}`);
  const taskHash = await m.eval(`location.hash`); const taskId = taskHash.split("/").pop();
  check("D1 the task page shows its priority and estimate", await m.eval(`${q("task-priority")}.dataset.priority==='urgent' && ${q("task-estimate")}.textContent==='2.5 h estimated'`));
  check("D2 the time card is there, with nothing tracked yet", await m.waitFor(`!!${q("task-time-card")} && ${q("task-time-total")}.textContent.startsWith('0')`));
  // task time: give Eli a session with 90 minutes on this task, an unfinished span, and an event naming the task inside another person's session
  sql(`insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at,clock_out_at)
       select '00000000-0000-4000-8000-0000000009a1', w.tenant_id, w.id, '${ELI}', (select id from devices where employee_id='${ELI}' limit 1), '2026-03-02 08:00+00', '2026-03-02 18:00+00' from workspaces w where w.id='${DESIGN}';
       insert into session_events(session_id,type,reason,at) values ('00000000-0000-4000-8000-0000000009a1','CLOCK_IN',null,'2026-03-02 08:00+00'),('00000000-0000-4000-8000-0000000009a1','TASK_START','${taskId}','2026-03-02 09:00+00'),
         ('00000000-0000-4000-8000-0000000009a1','TASK_STOP','${taskId}','2026-03-02 10:30+00'),('00000000-0000-4000-8000-0000000009a1','CLOCK_OUT',null,'2026-03-02 18:00+00')`);
  await reopen(m, taskHash); await m.waitFor(`!!${q("task-time-total")}`);
  check("D3 after the desktop tool recorded 1 h 30 min, the task page shows it against the 2.5 h estimate (60%)", await m.eval(`${q("task-time-total")}.textContent.includes('1 h 30 min') && ${q("task-time-total")}.textContent.includes('60%')`), await m.eval(`${q("task-time-total")}.textContent`));
  check("D4 the span is listed", await m.eval(`!!${q("task-spans")} && ${q("task-spans")}.querySelectorAll('tbody tr').length===1`));
  // team time by task (manager with monitoring access)
  await go(m, `#/w/${DESIGN}/time`); await m.waitFor(`!!${q("task-time-section")}`);
  check("T1 the team page shows time by task for the whole team, with the person", await m.waitFor(`${qa("task-time-row")}.length>=1`) && await m.eval(`${qa("task-time-row")}.some((r) => r.innerText.includes('eli@') && r.innerText.includes('1 h 30 min'))`));
  await set(m, "tt-from", "2026-03-03"); await set(m, "tt-to", "2026-03-04"); await m.eval(`${q("tt-apply")}.click()`); await sleep(700);
  check("T2 a date range without that work shows none", await m.waitFor(`!!${q("task-time-none")}`));
  await set(m, "tt-from", "2026-03-02"); await set(m, "tt-to", "2026-03-02"); await m.eval(`${q("tt-apply")}.click()`); await sleep(700);
  check("T3 the day of the work shows it again", await m.waitFor(`${qa("task-time-row")}.length>=1`));
  await go(m, `#/w/${DESIGN}/e/${ELI}`); await m.waitFor(`!!${q("task-time-section")}`);
  check("T4 a person's page has their own time by task (no person column)", await m.waitFor(`${qa("task-time-row")}.length>=1`) && await m.eval(`!${q("task-time-table")}.innerText.includes('Person')`));
  await m.shot(SHOTS, "f2-task-time");
  // the employee sees their own time, and the task page's time card
  let e = await login("eli"); await go(e, taskHash); await e.waitFor(`!!${q("task-time-total")}`);
  check("E1 the assignee sees the time on their task", await e.eval(`${q("task-time-total")}.textContent.includes('1 h 30 min')`));
  await go(e, `#/w/${DESIGN}/e/${ELI}`); await e.waitFor(`!!${q("task-time-section")}`);
  check("E2 the assignee sees their own time by task", await e.waitFor(`${qa("task-time-row")}.length>=1`));
  // workspace face
  await go(m, `#/w/${DESIGN}/settings`); await m.waitFor(`!!${q("g-name")}`);
  check("W1 the settings page offers the four new fields to an Admin", await m.eval(`!${q("p-desc")}.disabled && !${q("p-icon")}.disabled && !${q("p-color")}.disabled && !${q("p-date")}.disabled`));
  await set(m, "p-desc", "Ship the <b>redesign</b> & the new site"); await set(m, "p-icon", "rocket"); await set(m, "p-color", "#2563eb"); await set(m, "p-date", "2027-03-01");
  await m.eval(`${q("g-save")}.click()`);
  check("W2 saving works", await m.waitFor(`!!${q("g-saved")}`));
  await go(m, "#/workspaces"); await m.waitFor(`${qa("workspace")}.length>=1`);   // the workspace face (icon, description, date, colour) is on the My workspace page
  check("W3 the workspace list shows the icon, description (as text), target date and colour", await m.eval(`(() => { const c = ${qa("workspace")}.find((x) => x.innerText.includes('Design')); return !!c && c.innerText.includes('\\u{1F680}') && c.querySelector('[data-testid="ws-description"]').textContent === 'Ship the <b>redesign</b> & the new site' && !c.querySelector('b') && c.querySelector('[data-testid="ws-target"]').textContent.includes('2027') && getComputedStyle(c).borderLeftColor === 'rgb(37, 99, 235)'; })()`));
  await go(m, `#/w/${DESIGN}`); await m.waitFor(`!!${q("ws-header")}`); await sleep(400);
  check("W4 the workspace header shows the same, and never the word null", await m.eval(`${q("ws-header")}.innerText.includes('Ship the') && !/\\bnull\\b|undefined/.test(${q("ws-header")}.innerText)`));
  await m.shot(SHOTS, "f3-workspace-face");
  await go(e, "#/workspaces"); await e.waitFor(`${qa("workspace")}.length>=1`);
  check("W5 a Collaborator sees the fields in their list", await e.eval(`${qa("workspace")}.some((c) => c.innerText.includes('Design') && c.querySelector('[data-testid="ws-description"]'))`));
  await go(e, `#/w/${DESIGN}/settings`); await e.waitFor(`!!${q("g-name")}`);
  check("W6 ... but cannot change them: the fields are disabled", await e.eval(`${q("p-desc")}.disabled && ${q("p-icon")}.disabled && ${q("p-color")}.disabled && ${q("p-date")}.disabled && !${q("g-save")}`));
  // clearing them
  await go(m, `#/w/${DESIGN}/settings`); await m.waitFor(`!!${q("g-name")}`);
  await set(m, "p-desc", ""); await set(m, "p-icon", ""); await set(m, "p-color", ""); await set(m, "p-date", ""); await m.eval(`${q("g-save")}.click()`); await m.waitFor(`!!${q("g-saved")}`);
  await go(m, "#/"); await m.waitFor(`${qa("workspace")}.length>=1`);
  check("W7 clearing the fields removes them from the list", await m.eval(`${qa("workspace")}.every((c) => !c.querySelector('[data-testid="ws-description"]') && !c.querySelector('[data-testid="ws-target"]'))`));
  // creating a workspace with the fields
  await go(m, "#/new"); await m.waitFor(`!!${q("ws-name")}`);
  await set(m, "ws-name", "Fields Lab"); await set(m, "ws-slug", "fields-lab-1"); await set(m, "p-desc", "A workspace made with every field"); await set(m, "p-icon", "book"); await set(m, "p-color", "#16a34a"); await set(m, "p-date", "2027-12-31");
  await m.eval(`${q("ws-create")}.click()`);
  check("C1 creating a workspace with all four fields works", await m.waitFor(`location.hash.includes('/settings')`));
  await go(m, "#/workspaces"); await m.waitFor(`${qa("workspace")}.length>=2`);
  check("C2 the new workspace appears with its fields", await m.eval(`${qa("workspace")}.some((c) => c.innerText.includes('Fields Lab') && c.innerText.includes('A workspace made with every field') && c.innerText.includes('\\u{1F4DA}'))`));
} finally { await chrome.close(); }
console.log(`\n${total - failed}/${total} priority, search, sorting, workspace-face and task-time browser checks passed`); process.exit(failed ? 1 : 0);
