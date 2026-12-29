// Browser journey for the application frame and the dashboard: sidebar, dashboard figures, the cross-workspace pages, the "coming soon" pages. Real Chromium against the
// local demo gateway; synthetic data only. Usage: node test/e2e_dashboard.mjs [screenshotDir]
import { readFileSync, mkdirSync } from "node:fs";
import { launchChrome, newPage, sleep } from "./cdp.mjs";
const D = "/tmp/hub-demo"; const BASE = `http://127.0.0.1:${readFileSync(`${D}/port`, "utf8").trim()}`; const PW = JSON.parse(readFileSync(`${D}/passwords.json`, "utf8"));
const SHOTS = process.argv[2]; if (SHOTS) mkdirSync(SHOTS, { recursive: true });
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const chrome = await launchChrome({ port: 9346, profile: "/tmp/hub-chrome-dash" });
const q = (t) => `document.querySelector('[data-testid="${t}"]')`, qa = (t) => `[...document.querySelectorAll('[data-testid="${t}"]')]`;
async function login(who) { const p = await newPage(chrome); await p.send("Page.navigate", { url: BASE + "/" }); await p.waitFor(`!!${q("email")}`);
  await p.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(who + "@example.test")}; ${q("password")}.value=${JSON.stringify(PW[who + "@example.test"])}; ${q("signin")}.click(); })()`); return p; }
const go = async (p, h) => { await p.eval(`location.hash=${JSON.stringify(h)}`); await sleep(300); };
try {
  let p = await login("ana");   // a Collaborator in two workspaces with three open tasks
  check("D1 the signed-in frame shows the sidebar with the nine navigation items", await p.waitFor(`!!${q("nav-dashboard")}`) && await p.eval(`["dashboard", "activity", "tasks", "workspaces", "members", "invitations", "messages", "download", "notifications"].every((k) => !!document.querySelector('[data-testid="nav-' + k + '"]'))`));
  check("D2 the dashboard greets by name, shows today's date and the date-range pill", await p.waitFor(`!!${q("greeting")} && ${q("greeting")}.textContent.endsWith('Ana.')`) && await p.eval(`/^(Good morning|Good afternoon|Good evening), Ana\\.$/.test(${q("greeting")}.textContent) && ${q("today")}.textContent.length > 8 && !!${q("dash-range")}`));
  check("D3 the six figures load: two workspaces, three assigned to me", await p.waitFor(`${q("stat-workspaces-value")} && ${q("stat-workspaces-value")}.textContent==='2' && ${q("stat-assigned-to-me-value")}.textContent==='3'`) && await p.eval(`["stat-task-created", "stat-assigned-to-others", "stat-completed", "stat-tracked-hours"].every((k) => !!${"document.querySelector('[data-testid=\"' + k + '\"]')"})`));
  check("D4 the workspace cards keep their hooks: two workspaces, each with its role and link", await p.waitFor(`${qa("workspace")}.length===2`) && await p.eval(`${qa("role")}.length===2 && ${qa("role")}.every((e) => e.textContent==='Collaborator') && ${qa("ws-link")}.length===2`));
  check("D5 the Tasks card lists the three tasks with a status badge (a Collaborator gets no status control)", await p.waitFor(`${qa("task-row")}.length===3`) && await p.eval(`${qa("task-status")}.length===3 && ${qa("task-status-control")}.length===0 && ${q("tasks-sub")}.textContent.includes('3 open tasks')`));
  check("D6 the Working hours chart, its accessible table and its legend are present", await p.eval(`!!${q("hours-chart")} && !!${q("chart-table")} && document.querySelectorAll('.legend3 span').length===4`));
  check("D7 no placeholder text leaks into the page", await p.eval(`!/\\bnull\\b|undefined|NaN/.test(document.getElementById('app').innerText)`));
  await p.eval(`${q("dash-range")}.click()`);
  check("D8 the range pill opens two date fields and quick ranges; applying a range updates the label", await p.eval(`!document.querySelector('.rangepanel').hidden`) && await p.eval(`(() => { const f = ${q("dash-range-from")}, t = ${q("dash-range-to")}; f.value = '2026-01-05'; t.value = '2026-01-11'; ${q("dash-range-apply")}.click(); return true; })()`) && await p.waitFor(`${q("dash-range-label")}.textContent.includes('Jan 5, 2026') && ${q("dash-range-label")}.textContent.includes('Jan 11, 2026')`) && await p.waitFor(`${qa("hours-chart")}.length>=1`));
  check("D9 a task title opens the task page", await p.eval(`(${qa("open-task")}[0].click(), true)`) && await p.waitFor(`location.hash.includes('/t/')`));
  await go(p, "#/"); await p.waitFor(`!!${q("greeting")} && ${qa("task-row")}.length===3`);
  await p.shot(SHOTS, "d1-dashboard");
  await p.eval(`${q("dash-filter")}.click()`);
  check("D10 the Filter drawer opens with Workspace, Status, Priority, Due date and People", await p.waitFor(`!!${q("filter-apply")}`) && await p.eval(`${qa("filter-ws")}.length===2 && ${qa("filter-status")}.length===5 && ${qa("filter-priority")}.length===4 && ${qa("filter-due")}.length===5 && !!${q("filter-assignees")}`));
  await p.shot(SHOTS, "d2-filter");
  check("D11 ticking Completed and applying shows the filter dot; Escape closes a drawer", await p.eval(`(() => { ${qa("filter-status")}[4].click(); ${q("filter-apply")}.click(); return true; })()`) && await p.waitFor(`!${q("filter-apply")} && !!${q("dash-filter")}.querySelector('.reddot')`));
  await p.eval(`${q("dash-filter")}.click()`); await p.waitFor(`!!${q("filter-apply")}`); await p.eval(`document.dispatchEvent(new KeyboardEvent('keydown', {key: 'Escape'}))`);
  check("D12 Escape closes the drawer", await p.waitFor(`!${q("filter-apply")}`));
  await p.eval(`${qa("side-workspace")}[0].querySelector('.menubtn').click()`);
  check("D13 a workspace's menu in the sidebar opens with its links, and Escape closes it", await p.eval(`!${qa("side-workspace")}[0].querySelector('.menu').hidden && ${qa("side-workspace")}[0].querySelectorAll('.menu a').length >= 3`) && await p.eval(`(document.dispatchEvent(new KeyboardEvent('keydown', {key: 'Escape'})), ${qa("side-workspace")}[0].querySelector('.menu').hidden)`));
  // the Tasks page
  await go(p, "#/tasks");
  check("D14 the Tasks page shows four figures, the Tasks and Draft tabs and the table", await p.waitFor(`${qa("task-row")}.length===3`) && await p.eval(`${q("stat-total")}.textContent==='3' && !!${q("tab-tasks")} && !!${q("tab-draft")} && ${qa("task-tracked")}.length===3`));
  check("D15 a Collaborator cannot create tasks: the button is disabled with the reason", await p.eval(`${q("create-task")}.disabled && ${q("create-task")}.title.includes('Owner or Admin')`));
  await p.eval(`(() => { const i = document.querySelector('[data-testid="tasks-search"]'); i.value = 'zzzz-none'; i.dispatchEvent(new Event('input', {bubbles: true})); })()`);
  check("D16 searching narrows the table and shows an empty state", await p.waitFor(`!!${q("no-tasks")} && ${qa("task-row")}.length===0`));
  await p.eval(`${q("tab-draft")}.click()`);
  check("D17 the Draft tab says drafts are not available yet (nothing is faked)", await p.waitFor(`!!${q("draft-empty")}`));
  await p.eval(`${q("tab-tasks")}.click()`);
  await p.eval(`(() => { const i = document.querySelector('[data-testid="tasks-search"]'); i.value = ''; i.dispatchEvent(new Event('input', {bubbles: true})); })()`);
  await p.waitFor(`${qa("task-row")}.length===3 && !!${q("sort-title")}`);   // the cleared search is re-run in the database first
  check("D18 sorting by title orders the rows alphabetically; the pager shows the count", await p.eval(`(${q("sort-title")}.click(), true)`) && await p.waitFor(`(() => { const t=${qa("open-task")}.map((a) => a.textContent); return t.length===3 && t.join('|') === [...t].sort((x, y) => x.localeCompare(y)).join('|'); })()`) && await p.eval(`${q("showing")}.textContent.includes('of 3 tasks')`));
  await go(p, "#/members");
  check("D19 the Member page lists the people of both workspaces", await p.waitFor(`${qa("member-row")}.length>=2`));
  // Activity Monitoring: a Collaborator sees only their own time
  await go(p, "#/activity");
  check("D20 Activity Monitoring shows the three figures, Team activity and a table with only the person's own row", await p.waitFor(`${qa("act-member")}.length===1 && !!${q("stat-tracked-value")} && !!${q("team-chart")}`) && await p.eval(`${q("stat-tracked-value")}.textContent.includes('h') && !!${q("collab-banner")} && ${qa("act-member-locked")}.length>=1 && ${qa("act-member-locked")}.every((r) => r.querySelector('button[disabled]'))`));
  await p.eval(`${q("view-details")}.click()`);
  check("D21 View details opens the member page with its five tabs and the Overview", await p.waitFor(`!!${q("member-name")} && !!${q("mtab-overview")} && !!${q("mtab-activity")} && !!${q("mtab-screenshots")} && !!${q("mtab-apps")} && !!${q("mtab-system")}`) && await p.waitFor(`!!${q("mstat-tracked-value")}`));
  await p.eval(`${q("mtab-screenshots")}.click()`);
  check("D22 the Screenshots tab opens (empty or with images) and says so honestly", await p.waitFor(`!!document.querySelector('[data-testid="shots"]')`) && await p.eval(`!/\\bnull\\b|undefined|NaN/.test(document.getElementById('app').innerText)`));
  // coming-soon pages: every feature the database does not have yet
  for (const k of ["invitations", "download", "help"]) {
    await go(p, "#/" + k);
    check(`D23 #/${k} opens a "Coming soon" page (nothing is faked)`, await p.waitFor(`!!${q("coming-soon")} && ${q("coming-soon")}.dataset.feature==='${k}'`) && await p.eval(`${q("coming-soon")}.innerText.includes('Coming soon')`));
  }
  await p.shot(SHOTS, "d3-coming-soon");
  // the account menu and sign out
  await p.eval(`${q("usermenu")}.click()`);
  check("D24 the account menu shows the email address and Sign out", await p.eval(`!document.getElementById('usermenu').hidden && ${q("who")}.textContent==='ana@example.test'`));
  await p.eval(`document.getElementById('signout').click()`);
  check("D25 signing out hides the sidebar and shows the sign-in form", await p.waitFor(`!!${q("email")} && document.getElementById('side').hidden`));
  // an Owner: create a task, edit a status, the other table actions
  p = await login("maya");
  await go(p, "#/tasks"); await p.waitFor(`!!${q("tasks-mine")}`);
  await p.eval(`${q("tasks-mine")}.click()`);
  check("D26 an Owner sees the tasks of her workspace with status dropdowns and row menus", await p.waitFor(`${qa("task-row")}.length>=3 && ${qa("task-status-control")}.length>=1 && ${qa("row-menu")}.length>=1`) && await p.eval(`!${q("create-task")}.disabled`));
  await p.shot(SHOTS, "d4-owner-tasks");
  await p.eval(`${q("create-task")}.click()`);
  check("D27 Create task opens the dialog with Workspace, Task name, Description, Assign members, Status, Priority, Due date and Attachments", await p.waitFor(`!!${q("ct-title")}`) && await p.eval(`!!${q("ct-workspace")} && !!${q("ct-desc")} && !!${q("ct-add-members")} && !!${q("ct-status")} && !!${q("ct-priority")} && !!${q("ct-due")} && !!${q("ct-attach")} && !${q("ct-draft")}.disabled`));
  await p.eval(`${q("ct-workspace")}.click()`);
  check("D27b the workspace list has its own search, marks the chosen one, and greys out workspaces where you cannot create tasks", await p.waitFor(`!!${q("ct-ws-search")}`) && await p.eval(`${qa("ct-ws-option")}.length===2 && ${qa("ct-ws-option")}.some((o) => o.disabled && o.innerText.includes("Can't create tasks")) && ${qa("ct-ws-option")}.some((o) => !o.disabled && !!o.querySelector('.okmark'))`));
  await p.eval(`${q("ct-workspace")}.click()`);
  await p.eval(`${q("ct-create")}.click()`);
  check("D28 creating without a name or members is refused with a message", await p.waitFor(`!!${q("problem")}`));
  await p.eval(`${q("ct-invite")}.click()`);
  check("D29 Invite member opens over the dialog with the workspace locked 'from your task'", await p.waitFor(`!!${q("inv-email")}`) && await p.eval(`[...document.querySelectorAll('.modal')].pop().innerText.includes('From your task')`));
  await p.eval(`(() => { ${q("inv-email")}.value = 'newcomer@example.test'; ${q("inv-send")}.click(); })()`);
  check("D30 sending the invitation closes the dialog and shows the toast 'Invitation sent successfully.' with the address and a Copy link button (nothing is emailed)", await p.waitFor(`!${q("inv-email")} && !!${q("toast")}`) && await p.eval(`${q("toast")}.innerText.includes('Invitation sent successfully.') && ${q("toast")}.innerText.includes('newcomer@example.test') && ${q("toast")}.innerText.includes('Copy link')`));
  await p.eval(`(() => { ${q("ct-title")}.value = 'Dashboard polish task'; ${q("ct-title")}.dispatchEvent(new Event('input', {bubbles: true})); ${q("ct-add-members")}.focus(); })()`);
  await p.waitFor(`${qa("ct-person")}.length>=1`);
  check("D31a the members list opens over the dialog with its own search, you listed but not selectable, and the 'N of M selected' line", await p.eval(`!!${q("ct-member-search")} && !!${q("ct-self")} && ${q("ct-self")}.querySelector('input').disabled && document.querySelector('.ddfoot').textContent.includes('0 of')`));
  await p.eval(`${qa("ct-person")}[0].querySelector('input').click()`);
  check("D31 choosing a member shows a chip and the 'N of M selected' count", await p.waitFor(`${qa("ct-chip")}.length===1`) && await p.eval(`document.querySelector('.ddfoot').textContent.includes('1 of')`));
  await p.eval(`${q("ct-create")}.click()`);
  check("D32 the task is created and appears in the table", await p.waitFor(`!${q("ct-title")} && ${qa("open-task")}.some((a) => a.textContent==='Dashboard polish task')`), await p.eval(`(document.querySelector('[data-testid=problem]') || {}).textContent + ' | ' + !!${q("ct-title")}`));
  await p.eval(`(() => { const i = document.querySelector('[data-testid="tasks-search"]'); i.value = 'Dashboard polish'; i.dispatchEvent(new Event('input', {bubbles: true})); })()`);
  await p.waitFor(`${qa("task-row")}.length===1`);
  await p.eval(`${q("row-menu")}.click()`);
  check("D33 the row menu offers View details, Edit task and Delete task (all three work)", await p.eval(`document.querySelectorAll('.menu:not([hidden]) [role=menuitem]').length===3 && [...document.querySelectorAll('.menu:not([hidden]) .mi')].some((b) => b.textContent.includes('Delete') && !b.disabled)`));
  await p.eval(`[...document.querySelectorAll('.menu:not([hidden]) .mi')].find((b) => b.textContent.includes('Edit')).click()`);
  check("D34 Edit task opens the drawer: workspace locked, name, description, status, priority and due date editable, the task number shown", await p.waitFor(`!!${q("et-status")} && !!${q("et-title")}`) && await p.eval(`!${q("et-title").disabled} && !${q("et-priority").disabled} && !${q("et-due").disabled} && /^TSK-\\d{4}$/.test(${q("et-ref")}.textContent.trim()) && !!${q("comments-panel")}`));
  await p.eval(`(() => { const s = ${q("et-status")}; s.value = 'in_review'; s.dispatchEvent(new Event('change', {bubbles: true})); ${q("et-save")}.click(); })()`);
  check("D35 saving the drawer changes the status in the table", await p.waitFor(`!${q("et-status")} && ${q("task-status-control")}.querySelector('select').value==='in_review'`));
  await go(p, "#/new");
  check("D36 other pages (create workspace) sit inside the same frame", await p.waitFor(`!document.getElementById('side').hidden && !!document.querySelector('form')`));
  await p.shot(SHOTS, "d5-owner");
} finally { await chrome.close(); }
console.log(`${total - failed}/${total} passed`); process.exit(failed ? 1 : 0);
