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
  check("D2 the dashboard greets by name and shows today's date", await p.waitFor(`!!${q("greeting")} && ${q("greeting")}.textContent.endsWith('Ana.')`) && await p.eval(`/^(Good morning|Good afternoon|Good evening), Ana\\.$/.test(${q("greeting")}.textContent) && ${q("today")}.textContent.length > 8`));
  check("D3 the four stat cards load: two workspaces, three assigned tasks", await p.waitFor(`${q("stat-workspaces-value")} && ${q("stat-workspaces-value")}.textContent==='2' && ${q("stat-assigned-value")}.textContent==='3'`));
  check("D4 the workspace list keeps its hooks: two workspaces, each with its role", await p.eval(`${qa("workspace")}.length===2 && ${qa("role")}.length===2 && ${qa("role")}.every((e) => e.textContent==='Collaborator')`));
  check("D5 My Tasks lists the three tasks, each with a status badge (a Collaborator gets no status form)", await p.waitFor(`${qa("dash-task")}.length===3`) && await p.eval(`${qa("task-status")}.length===3 && ${qa("task-status-control")}.length===0`));
  check("D6 the chart, its accessible table and the summary figures are present", await p.eval(`!!${q("hours-chart")} && !!${q("chart-table")} && !!${q("sum-completion")} && ${q("tracked-total")}.textContent.includes('h')`));
  check("D7 no placeholder text leaks into the page", await p.eval(`!/\\bnull\\b|undefined|NaN/.test(document.getElementById('app').innerText)`));
  check("D8 a task title opens the task page", await p.eval(`(${qa("dash-task")}[0].querySelector('a').click(), true)`) && await p.waitFor(`location.hash.includes('/t/')`));
  await go(p, "#/"); await p.waitFor(`!!${q("greeting")}`);
  await p.shot(SHOTS, "d1-dashboard");
  // sidebar workspace menu
  await p.eval(`${qa("side-workspace")}[0].querySelector('.menubtn').click()`);
  check("D9 a workspace's ⋯ menu opens with its links, and Escape closes it", await p.eval(`!${qa("side-workspace")}[0].querySelector('.menu').hidden && ${qa("side-workspace")}[0].querySelectorAll('.menu a').length >= 3`) && await p.eval(`(document.dispatchEvent(new KeyboardEvent('keydown', {key: 'Escape'})), ${qa("side-workspace")}[0].querySelector('.menu').hidden)`));
  // cross-workspace pages
  await go(p, "#/tasks");
  check("D10 the Task page lists the same three tasks with filters, and the search narrows them", await p.waitFor(`${qa("all-task-row")}.length===3`) && await p.eval(`(()=>{ const i = document.querySelector('input[type=search].filterin'); i.value = 'zzzz-no-such'; i.dispatchEvent(new Event('input', {bubbles: true})); return true; })()`) && await p.waitFor(`${qa("all-task-row")}.length===0 && !!${q("no-tasks")}`));
  await go(p, "#/members");
  check("D11 the Member page lists the people of every workspace, with the workspace named", await p.waitFor(`!!${q("members-table")} && ${qa("member-row")}.length>=2`) && await p.eval(`${qa("member-row")}.every((r) => r.cells.length===4)`));
  await go(p, "#/activity");
  check("D12 the Activity Monitoring page shows a card per workspace with its links", await p.waitFor(`${qa("activity-card")}.length===2`) && await p.eval(`${qa("activity-card")}[0].querySelectorAll('a').length>=1`));
  await go(p, "#/workspaces");
  check("D13 My workspace keeps the class-code form and the workspace cards", await p.waitFor(`!!${q("join-form")} && ${qa("workspace")}.length===2`));
  // coming-soon pages: every feature the database does not have yet
  for (const k of ["invitations", "download", "help"]) {
    await go(p, "#/" + k);
    check(`D14 #/${k} opens a "Coming soon" page (nothing is faked)`, await p.waitFor(`!!${q("coming-soon")} && ${q("coming-soon")}.dataset.feature==='${k}'`) && await p.eval(`${q("coming-soon")}.innerText.includes('Coming soon')`));
  }
  check("D15 the notifications item shows no invented unread badge", await p.eval(`!${q("nav-notifications")}.querySelector('.badge, .count')`));
  await p.shot(SHOTS, "d2-coming-soon");
  // the account menu and sign out
  await p.eval(`${q("usermenu")}.click()`);
  check("D16 the account menu shows the email address and Sign out", await p.eval(`!document.getElementById('usermenu').hidden && ${q("who")}.textContent==='ana@example.test'`));
  await p.eval(`document.getElementById('signout').click()`);
  check("D17 signing out hides the sidebar and shows the sign-in form", await p.waitFor(`!!${q("email")} && document.getElementById('side').hidden`));
  // a manager: the status control and the task-creation menu
  p = await login("maya");
  check("D18 an Owner sees the New-task menu listing the workspaces she manages", await p.waitFor(`!!${q("add-task")}`) && await p.eval(`(${q("add-task")}.click(), true)`) && await p.eval(`document.querySelectorAll('.popover a').length>=1`));
  await go(p, "#/new");
  check("D19 other pages (create workspace) sit inside the same frame", await p.waitFor(`!document.getElementById('side').hidden && !!document.querySelector('form')`));
  await p.shot(SHOTS, "d3-owner");
} finally { await chrome.close(); }
console.log(`${total - failed}/${total} passed`); process.exit(failed ? 1 : 0);
