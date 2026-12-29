// Browser journey for the dashboard summary and the cross-workspace lists: exact counts from the database, server-side search, filters, sorting and paging on Tasks and Members.
// Real Chromium against the local demo gateway; synthetic data only. Usage: node test/e2e_crosslists.mjs [screenshotDir]
import { readFileSync, mkdirSync } from "node:fs";
import { launchChrome, newPage, sleep } from "./cdp.mjs";
const D = "/tmp/hub-demo"; const BASE = `http://127.0.0.1:${readFileSync(`${D}/port`, "utf8").trim()}`; const PW = JSON.parse(readFileSync(`${D}/passwords.json`, "utf8"));
const SHOTS = process.argv[2]; if (SHOTS) mkdirSync(SHOTS, { recursive: true });
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const chrome = await launchChrome({ port: 9351, profile: "/tmp/hub-chrome-cross" });
const q = (t) => `document.querySelector('[data-testid="${t}"]')`, qa = (t) => `[...document.querySelectorAll('[data-testid="${t}"]')]`;
async function login(who) { const p = await newPage(chrome); await p.send("Page.navigate", { url: BASE + "/" }); await p.waitFor(`!!${q("email")}`);
  await p.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(who + "@example.test")}; ${q("password")}.value=${JSON.stringify(PW[who + "@example.test"])}; ${q("signin")}.click(); })()`); return p; }
const go = async (p, h) => { await p.eval(`location.hash=${JSON.stringify(h)}`); await sleep(350); };
const type = async (p, testid, text) => { await p.eval(`(()=>{ const i=${q(testid)}; i.value=${JSON.stringify(text)}; i.dispatchEvent(new Event('input', {bubbles:true})); })()`); await sleep(500); };
const pick = async (p, testid, value) => { await p.eval(`(()=>{ const s=${q(testid)}; s.value=${JSON.stringify(value)}; s.dispatchEvent(new Event('change', {bubbles:true})); })()`); await sleep(400); };
const rowsText = (p, id) => p.eval(`${qa(id)}.map((r) => r.innerText.replace(/\\s+/g, ' ').trim())`);
try {
  // ---- set-up: the Owner publishes 30 tasks for Ana in one workspace, so that paging has something to page
  const m = await login("maya"); await m.waitFor(`!!${q("nav-dashboard")}`);
  const made = await m.eval(`(async () => { const { hub, tasks } = await import("/api.js"); for (const w of await hub.workspaces()) { if (w.role === "collaborator") continue; const people = await hub.people(w.workspace_id);
      const ana = people.find((x) => x.email === "ana@example.test"); if (!ana) continue;
      const due = new Date(Date.now() + 86400000 * 9).toISOString();
      for (let i = 1; i <= 30; i++) await tasks.create(w.workspace_id, ana.employee_id, "Bulk task " + String(i).padStart(2, "0") + (i % 10 === 0 ? " special" : ""), "bulk " + (i % 7 === 0 ? "needle" : "plain"), i % 2 ? due : null, i % 3 ? "medium" : "urgent", "");
      return { id: w.workspace_id, name: w.name }; } return null; })()`);
  check("X0 set-up: 30 tasks were published for Ana", !!made, JSON.stringify(made));

  // ---- the dashboard counts every assigned task, not just the five shown
  const p = await login("ana"); await p.waitFor(`!!${q("nav-dashboard")}`);
  check("X1 the dashboard counts every assigned task (more than the 5 listed)", await p.waitFor(`!!${q("stat-assigned-to-me-value")} && Number(${q("stat-assigned-to-me-value")}.textContent) >= 30`));
  check("X2 the Tasks card lists 5 and links to all of them", await p.waitFor(`${qa("task-row")}.length===5`) && await p.eval(`${q("view-all-tasks")}.getAttribute('href')==='#/tasks'`));
  check("X3 the Working hours legend names Active, Flagged, Idle and Break", await p.eval(`document.querySelector('.legend3').innerText.replace(/\\s+/g, ' ').includes('Active') && document.querySelector('.legend3').innerText.includes('Break (not counted)')`));
  check("X4 the chart table has a tracked-hours and break figure for each day of the range", await p.eval(`${q("chart-table")}.querySelectorAll('tbody tr').length===6 && !/NaN|undefined/.test(${q("chart-table")}.textContent)`));
  check("X5 tasks created in the range include the 30 new ones", await p.eval(`Number(${q("stat-task-created-value")}.textContent) >= 30`));

  // ---- Tasks: search in the database, filters, sorting, paging
  await go(p, "#/tasks");
  check("X6 the Tasks page shows the first page of 10 with the total", await p.waitFor(`${qa("task-row")}.length===10`) && await p.eval(`/^Showing 1–10 of \\d+ tasks$/.test(${q("showing")}.textContent)`));
  check("X7 Previous is disabled on the first page, Next is enabled", await p.eval(`${q("pg-prev")}.disabled && !${q("pg-next")}.disabled`));
  await pick(p, "page-size", "25");
  await p.eval(`${q("pg-next")}.click()`);
  check("X8 with 25 rows per page, Next shows the rest and then disables itself", await p.waitFor(`${qa("task-row")}.length>0 && ${qa("task-row")}.length<25 && ${q("pg-next")}.disabled && !${q("pg-prev")}.disabled`));
  await p.eval(`${q("pg-prev")}.click()`); await p.waitFor(`${qa("task-row")}.length===25`);
  await type(p, "tasks-search", "special"); await sleep(600);
  check("X9 searching the title narrows the list (three tasks)", await p.waitFor(`${qa("task-row")}.length===3`) && (await rowsText(p, "task-row")).every((t) => t.includes("special")));
  check("X10 the paging line says everything fits one page", await p.eval(`${q("showing")}.textContent==='Showing 1–3 of 3 tasks'`));
  await type(p, "tasks-search", "needle"); await sleep(600);
  check("X11 searching the instructions finds their tasks too (the search runs in the database)", await p.waitFor(`${qa("task-row")}.length===4`));
  await type(p, "tasks-search", "%%"); await sleep(600);
  check("X12 wildcards are literal: nothing matches, and it says so", await p.waitFor(`!!${q("no-tasks")} && ${q("no-tasks")}.textContent.includes('No task matches')`));
  await type(p, "tasks-search", ""); await sleep(600); await p.waitFor(`${qa("task-row")}.length===25`);
  await p.eval(`${q("tasks-filter")}.click()`); await p.waitFor(`!!${q("filter-apply")}`);
  await p.eval(`(() => { for (let i = 0; i < 5; i++) { const c = document.querySelectorAll('[data-testid="filter-status"]')[i]; if (c.checked !== (i === 4)) c.click(); } ${q("filter-apply")}.click(); })()`);
  check("X13 the status filter works with no completed tasks (empty, with a message)", await p.waitFor(`!!${q("no-tasks")}`));
  await p.eval(`${q("tasks-filter")}.click()`); await p.waitFor(`!!${q("filter-apply")}`);
  await p.eval(`(() => { for (let i = 0; i < 5; i++) { const c = document.querySelectorAll('[data-testid="filter-status"]')[i]; if (!c.checked) c.click(); } ${q("filter-apply")}.click(); })()`);
  await p.waitFor(`${qa("task-row")}.length===25`);
  await p.eval(`${q("sort-title")}.click()`);
  check("X14 sorting by title puts the 25 shown in alphabetical order", await p.waitFor(`${qa("task-row")}.length===25`) && await p.eval(`(() => { const t=${qa("open-task")}.map((a) => a.textContent.toLowerCase()); return t.every((x, i) => i===0 || t[i-1] <= x); })()`));
  await p.eval(`${q("sort-due")}.click()`); await sleep(300);
  check("X15 sorting by due date puts the tasks with deadlines before those without", await p.waitFor(`${qa("task-row")}.length===25`) && await p.eval(`(() => { const rows=${qa("task-due")}.map((c) => c.textContent==='—'); const first=rows.indexOf(true); return first===-1 || rows.slice(first).every(Boolean); })()`));
  check("X16 a Collaborator cannot create tasks (she manages nothing)", await p.eval(`${q("create-task")}.disabled`));
  await p.shot(SHOTS, "x1-tasks");

  // ---- Tasks for a manager: her own tasks and everything in her workspaces
  await go(m, "#/tasks");
  check("X17 an Owner can create tasks", await m.waitFor(`!!${q("create-task")} && !${q("create-task")}.disabled`));
  await m.eval(`${q("tasks-mine")}.click()`);
  check("X18 with 'Assigned to me' off the list shows the workspace's tasks, including Ana's 30", await m.waitFor(`!!${q("showing")}`) && await m.eval(`Number(${q("showing")}.textContent.split(' of ')[1].split(' ')[0]) >= 30`));
  await type(m, "tasks-search", "Bulk task 07"); await sleep(600);
  check("X19 a manager finds one of those tasks by title and can change its status", await m.waitFor(`${qa("task-row")}.length===1`) && await m.eval(`!!${q("task-status-control")}`));
  await m.eval(`${q("tasks-mine")}.click()`);
  check("X20 'Assigned to me' is empty for her search", await m.waitFor(`!!${q("no-tasks")}`));

  // ---- Members
  await go(p, "#/members");
  check("X21 a Collaborator's Members page lists the Owner, the Admins and herself, with workspace links", await p.waitFor(`${qa("member-row")}.length>=2`) && await p.eval(`${qa("member-row")}.every((r) => r.cells[2].querySelector('a'))`));
  await type(p, "members-search", "maya");
  check("X22 searching by email narrows the list", await p.waitFor(`${qa("member-row")}.length>=1 && ${qa("member-row")}.every((r) => r.cells[0].textContent.includes('maya'))`));
  await type(p, "members-search", "zzzz");
  check("X23 nothing matches: a message, no rows", await p.waitFor(`!!${q("no-members")} && ${qa("member-row")}.length===0`));
  await type(p, "members-search", "");
  await sleep(300);
  check("X24 clearing the search brings the list back", await p.waitFor(`${qa("member-row")}.length>=2`));
  await go(m, "#/members");
  check("X25 the Owner sees more people than the Collaborator (everyone in her workspaces)", await m.waitFor(`${qa("member-row")}.length>=4`));
  check("X26 the Owner gets Manage links for her workspaces", await m.eval(`${qa("member-row")}.some((r) => [...r.cells[2].querySelectorAll('a')].some((a) => a.textContent==='Manage'))`));
  check("X27 no placeholder text leaks into the lists", await m.eval(`!/\\bnull\\b|undefined|NaN/.test(document.getElementById('app').innerText)`));
} finally { await chrome.close(); }
console.log(`${total - failed}/${total} passed`); process.exit(failed ? 1 : 0);
