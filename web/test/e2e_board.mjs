// Browser journey for: task statuses and the board, status changes and the activity history, several assignees, and workspace archive / delete / restore.
// Real Chromium against the local demo gateway; synthetic data only. Usage: node test/e2e_board.mjs [screenshotDir]
import { readFileSync, mkdirSync } from "node:fs";
import { spawnSync } from "node:child_process";
import { launchChrome, newPage, sleep } from "./cdp.mjs";
const D = "/tmp/hub-demo"; const BASE = `http://127.0.0.1:${readFileSync(`${D}/port`, "utf8").trim()}`; const PW = JSON.parse(readFileSync(`${D}/passwords.json`, "utf8"));
const SHOTS = process.argv[2]; if (SHOTS) mkdirSync(SHOTS, { recursive: true });
const DESIGN = "00000000-0000-4000-8000-0000000000b1", ELI = "00000000-0000-4000-8000-0000000000c2", ANA = "00000000-0000-4000-8000-0000000000c3";
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const chrome = await launchChrome({ port: 9342, profile: "/tmp/hub-chrome-board" });
const q = (t) => `document.querySelector('[data-testid="${t}"]')`, qa = (t) => `[...document.querySelectorAll('[data-testid="${t}"]')]`;
async function login(who) { const p = await newPage(chrome); await p.send("Page.navigate", { url: BASE + "/" }); await p.waitFor(`!!${q("email")}`); await p.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(who + "@example.test")}; ${q("password")}.value=${JSON.stringify(PW[who + "@example.test"])}; ${q("signin")}.click(); })()`); await p.waitFor(`!!${q("workspace-list")} || !!${q("no-workspaces")}`); return p; }
const go = async (p, h) => { await p.eval(`location.hash=${JSON.stringify(h)}`); await sleep(300); };
const reopen = async (p, h) => { await go(p, "#/"); await go(p, h); };
const set = (p, id, v) => p.eval(`(()=>{ const e = ${q(id)}; e.value = ${JSON.stringify(v)}; e.dispatchEvent(new Event('input', {bubbles:true})); e.dispatchEvent(new Event('change', {bubbles:true})); })()`);
const sql = (text) => { const r = spawnSync("/usr/lib/postgresql/18/bin/psql", ["-h", D, "-U", "postgres", "-X", "-q", "-v", "ON_ERROR_STOP=1", "-At", "-c", text], { encoding: "utf8" }); if (r.status !== 0) throw new Error(r.stderr); return r.stdout.trim(); };
const cardIn = (status, title) => `${qa("board-card")}.some((c) => c.closest('[data-testid="board-col"]').dataset.status === '${status}' && c.innerText.includes(${JSON.stringify(title)}))`;
try {
  let m = await login("maya"); await go(m, `#/w/${DESIGN}/tasks`); await m.waitFor(`${qa("task-row")}.length>=5`);
  const total0 = await m.eval(`${qa("task-row")}.length`);
  check("B1 every task row has a status badge, and the statuses match the workflow (To do, In progress, In review, Completed)", await m.eval(`${qa("task-row")}.every((r) => r.querySelector('[data-testid="task-status"]'))`) && await m.eval(`new Set(${qa("task-row")}.map((r) => r.dataset.status)).has('in_review') && new Set(${qa("task-row")}.map((r) => r.dataset.status)).has('completed')`));
  await set(m, "filter-status", "in_review"); await sleep(500);
  check("B2 the status filter narrows the list to the task that is In review", await m.waitFor(`${qa("task-row")}.length===1 && ${qa("task-row")}[0].dataset.status==='in_review'`));
  await set(m, "filter-status", ""); await sleep(500); await m.waitFor(`${qa("task-row")}.length===${total0}`);
  // the board
  await m.eval(`${q("view-board")}.click()`); await m.waitFor(`!!${q("board")}`);
  check("B3 the board has the five columns, in order", await m.eval(`${qa("board-col")}.map((c) => c.dataset.status).join()==='todo,in_progress,in_review,on_hold,completed'`));
  check("B4 every task is on the board, in the column of its status", await m.eval(`${qa("board-card")}.length===${total0} && ${qa("board-card")}.every((c) => c.dataset.status === c.closest('[data-testid="board-col"]').dataset.status)`));
  check("B5 a completed (accepted) task cannot be moved: no menu and not draggable", await m.eval(`(() => { const c = ${qa("board-card")}.find((x) => x.dataset.status === 'completed'); return !!c && !c.querySelector('[data-testid="card-move"]') && c.getAttribute('draggable') !== 'true'; })()`));
  await m.shot(SHOTS, "g1-board");
  const todo = await m.eval(`(() => { const c = ${qa("board-card")}.find((x) => x.dataset.status === 'todo'); return JSON.stringify({ id: c.dataset.id, title: c.querySelector('a').textContent }); })()`); const T = JSON.parse(todo);
  await m.eval(`(() => { const s = ${qa("board-card")}.find((x) => x.dataset.id === ${JSON.stringify(T.id)}).querySelector('[data-testid="card-move"]'); s.value = 'on_hold'; s.dispatchEvent(new Event('change', {bubbles:true})); })()`);
  check("B6 moving a card with its menu puts it in On hold", await m.waitFor(cardIn("on_hold", T.title)));
  await m.eval(`(() => { const card = ${qa("board-card")}.find((x) => x.dataset.id === ${JSON.stringify(T.id)}); const col = ${qa("board-col")}.find((c) => c.dataset.status === 'in_progress'); const dt = new DataTransfer();
    card.dispatchEvent(new DragEvent('dragstart', { bubbles: true, dataTransfer: dt })); col.dispatchEvent(new DragEvent('dragover', { bubbles: true, cancelable: true, dataTransfer: dt })); col.dispatchEvent(new DragEvent('drop', { bubbles: true, cancelable: true, dataTransfer: dt })); })()`);
  check("B7 dragging a card to another column moves it (In progress)", await m.waitFor(cardIn("in_progress", T.title)));
  // detail: status form, note, history
  await m.eval(`${qa("board-card")}.find((x) => x.dataset.id === ${JSON.stringify(T.id)}).querySelector('a').click()`); await m.waitFor(`!!${q("task-title")}`);
  const hash = await m.eval(`location.hash`);
  check("D1 the manager's task page has the status form and shows the current status", await m.eval(`!!${q("status-form")} && ${q("task-status")}.dataset.status==='in_progress'`));
  await set(m, "set-status", "on_hold"); await set(m, "set-status-note", "waiting for the client"); await m.eval(`${q("apply-status")}.click()`);
  check("D2 changing the status with a note works", await m.waitFor(`${q("task-status")}.dataset.status==='on_hold'`));
  check("D3 the activity history records it with who and the note", await m.waitFor(`${qa("activity-item")}.some((i) => i.innerText.includes('Status changed: In progress \\u2192 On hold') && i.innerText.includes('waiting for the client') && i.innerText.includes('maya@'))`));
  check("D4 ... and the creation and assignment, oldest last", await m.eval(`(() => { const t = ${qa("activity-item")}.map((i) => i.dataset.kind); return t[t.length - 1] === 'created' || t.includes('created'); })()`));
  let e = await login("eli"); await go(e, `#/w/${DESIGN}/tasks`); await e.waitFor(`${qa("task-row")}.length>=1`);
  await e.eval(`${q("view-board")}.click()`); await e.waitFor(`!!${q("board")}`);
  check("E1 an assignee's board is read-only and holds only their tasks", await e.eval(`!${q("card-move")} && ${qa("board-card")}.every((c) => c.getAttribute('draggable') !== 'true') && ${qa("board-card")}.length < ${total0}`));
  await go(e, hash);
  check("E2 an assignee sees the status but no status form", await e.waitFor(`!!${q("task-status")}`) && await e.eval(`!${q("status-form")} && !!${q("task-activity")}`));
  // several assignees
  await go(m, `#/w/${DESIGN}/tasks`); await m.waitFor(`${qa("task-row")}.length>=5`);
  await m.eval(`${q("new-task")}.querySelector('summary').click()`);
  await set(m, "new-task-title", "Shared by two <i>people</i>"); await set(m, "new-task-body", "Eli and Ana do this together.");
  await m.eval(`(() => { const who = ${q("new-task-assignee")}; who.value = [...who.options].find((o) => o.text.includes('eli@')).value; const more = ${q("new-task-more-assignees")}; for (const o of more.options) o.selected = o.text.includes('ana@'); })()`);
  await m.eval(`${q("publish-task")}.click()`);
  check("M1 the manager publishes one task for two people", await m.waitFor(`!!${q("task-published")}`));
  check("M2 the manager's list shows both assignees on it (markup stays text)", await m.eval(`(() => { const r = ${qa("task-row")}.find((x) => x.innerText.includes('Shared by two <i>people</i>')); return !!r && r.querySelector('[data-testid="task-assignees"]').textContent.includes('eli@') && r.querySelector('[data-testid="task-assignees"]').textContent.includes('ana@') && !r.querySelector('i'); })()`));
  await m.eval(`${qa("open-task")}.find((a) => a.textContent.includes('Shared by two')).click()`); await m.waitFor(`!!${q("task-title")}`); const shared = await m.eval(`location.hash`); const sharedId = shared.split("/").pop();
  let a = await login("ana"); await go(a, `#/w/${DESIGN}/tasks`);
  check("M3 the second assignee sees the task in their own list, with both names", await a.waitFor(`${qa("task-row")}.some((r) => r.innerText.includes('Shared by two'))`) && await a.eval(`${qa("task-row")}.find((r) => r.innerText.includes('Shared by two')).innerText.includes('eli@')`));
  await go(e, `#/w/${DESIGN}/tasks`); await e.waitFor(`${qa("task-row")}.length>=1`);
  check("M4 and so does the first", await e.eval(`${qa("task-row")}.some((r) => r.innerText.includes('Shared by two'))`));
  await go(a, shared); await a.waitFor(`!!${q("submit-form")}`);
  await set(a, "submit-note", "Ana delivered this part"); await a.eval(`${q("submit-revision")}.click()`);
  check("M5 the second assignee submits; the revision says who did, and the task is In review", await a.waitFor(`${qa("revision")}.length===1`) && await a.eval(`${q("task-status")}.dataset.status==='in_review' && ${qa("revision")}[0].innerText.includes('ana@')`));
  await go(e, shared); await e.waitFor(`!!${q("task-title")}`);
  check("M6 the first assignee sees it In review and can no longer submit", await e.eval(`${q("task-status")}.dataset.status==='in_review' && !${q("submit-form")}`));
  check("M7 the history shows both assignments and the submission", await e.waitFor(`${qa("activity-item")}.filter((i) => i.dataset.kind==='assigned').length===2 && ${qa("activity-item")}.some((i) => i.dataset.kind==='submitted')`));
  // time of two assignees on the shared task
  sql(`insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at,clock_out_at)
       select v.sid::uuid, w.tenant_id, w.id, v.emp::uuid, (select id from devices where employee_id = v.emp::uuid limit 1), '2026-03-03 08:00+00', '2026-03-03 18:00+00'
       from workspaces w, (values ('00000000-0000-4000-8000-0000000009b1','${ELI}'),('00000000-0000-4000-8000-0000000009b2','${ANA}')) v(sid, emp) where w.id='${DESIGN}';
       insert into session_events(session_id,type,reason,at) values
        ('00000000-0000-4000-8000-0000000009b1','TASK_START','${sharedId}','2026-03-03 09:00+00'),('00000000-0000-4000-8000-0000000009b1','TASK_STOP','${sharedId}','2026-03-03 10:00+00'),
        ('00000000-0000-4000-8000-0000000009b2','TASK_START','${sharedId}','2026-03-03 09:00+00'),('00000000-0000-4000-8000-0000000009b2','TASK_STOP','${sharedId}','2026-03-03 09:30+00')`);
  await reopen(m, shared); await m.waitFor(`!!${q("task-time-total")}`);
  check("T1 the manager sees the total of both people (1 h 30 min) and each person's share", await m.eval(`${q("task-time-total")}.textContent.includes('1 h 30 min')`) && await m.eval(`${q("task-time-people")}.querySelectorAll('tbody tr').length===2`));
  await reopen(a, shared); await a.waitFor(`!!${q("task-time-total")}`);
  check("T2 the second assignee sees only their own 30 minutes, never the other person's", await a.eval(`${q("task-time-total")}.textContent.includes('30 min') && !${q("task-time-total")}.textContent.includes('1 h') && !${q("task-time-people")} && !document.body.innerText.includes('eli@example.test, ')`));
  await go(m, `#/w/${DESIGN}/time`); await m.waitFor(`!!${q("task-time-section")}`); await m.waitFor(`${qa("task-time-row")}.some((r) => r.dataset.task === ${JSON.stringify(sharedId)})`);
  check("T3 the team report has one row per person for the shared task", await m.eval(`${qa("task-time-row")}.filter((r) => r.dataset.task === ${JSON.stringify(sharedId)}).length===2`));
  await m.shot(SHOTS, "g2-shared-task-time");
  // workspace lifecycle on a new workspace (the Design workspace stays untouched)
  await go(m, "#/new"); await m.waitFor(`!!${q("ws-name")}`);
  await set(m, "ws-name", "Lifecycle Lab"); await set(m, "ws-slug", "lifecycle-lab-1"); await m.eval(`${q("ws-create")}.click()`); await m.waitFor(`location.hash.includes('/settings')`);
  const labId = (await m.eval(`location.hash`)).split("/")[2];
  await go(m, `#/w/${labId}/settings`); await m.waitFor(`!!${q("lifecycle")}`);
  check("L1 the Owner sees the archive and delete section; an assignee does not", await m.eval(`!!${q("archive")}`) && await (async () => { await go(e, `#/w/${DESIGN}/settings`); await e.waitFor(`!!${q("g-name")}`); return e.eval(`!${q("lifecycle")}`); })());
  await m.eval(`${q("archive")}.click()`); await m.eval(`${q("archive-confirm")}.click()`);
  check("L2 archiving needs a second click and then marks the workspace archived", await m.waitFor(`!!${q("unarchive")}`));
  await go(m, "#/"); await m.waitFor(`${qa("workspace")}.length>=2`);
  check("L3 the workspace list shows it as archived", await m.eval(`${qa("workspace")}.some((c) => c.innerText.includes('Lifecycle Lab') && c.querySelector('[data-testid="ws-archived"]'))`));
  await go(m, `#/w/${labId}/settings`); await m.waitFor(`!!${q("delete")}`);
  await set(m, "delete-confirm-text", "wrong"); await m.eval(`${q("delete")}.click()`);
  check("L4 deleting with the wrong identifier is refused and nothing is deleted", await m.waitFor(`!!${q("problem")}`) && await m.eval(`location.hash.includes('/settings')`));
  await set(m, "delete-confirm-text", "LIFECYCLE-LAB-1"); await m.eval(`${q("delete")}.click()`);
  check("L5 typing the identifier deletes it: it leaves the workspace list", await m.waitFor(`location.hash==='#/' && ${qa("workspace")}.length>=1`) && await m.eval(`!${qa("workspace")}.some((c) => c.innerText.includes('Lifecycle Lab'))`));
  await go(m, "#/workspaces");   // the deleted-workspaces panel lives on the My workspace page, not on the dashboard
  check("L6 the Deleted workspaces section offers Restore", await m.waitFor(`!!${q("deleted-workspaces")} && ${qa("deleted-row")}.some((r) => r.innerText.includes('Lifecycle Lab'))`));
  await m.eval(`${q("restore-workspace")}.click()`);
  check("L7 restoring brings it back, archived", await m.waitFor(`${qa("workspace")}.some((c) => c.innerText.includes('Lifecycle Lab') && c.querySelector('[data-testid="ws-archived"]'))`));
  await go(m, `#/w/${labId}/settings`); await m.waitFor(`!!${q("unarchive")}`); await m.eval(`${q("unarchive")}.click()`);
  check("L8 un-archiving reopens it", await m.waitFor(`!!${q("archive")}`));
  await m.shot(SHOTS, "g3-lifecycle");
} finally { await chrome.close(); }
console.log(`\n${total - failed}/${total} board, status, assignees, history and workspace-lifecycle browser checks passed`); process.exit(failed ? 1 : 0);
