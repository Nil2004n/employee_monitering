// The Tasks page, laid out like the mockup: four figures, Tasks / Draft tabs, search, "Assigned to me", Filter drawer, a sortable table with tracked time and paging,
// and the Create task / Edit task dialogs. Reads task_list_all, hub_workspaces, task_time_report; changes only a task's status (task_set_status).
import { explain, problem, loading, h } from "./ui.js";
import { icon } from "./shell.js";
import { fill, toggle, pager, hm } from "./kit.js";
import { loadTaskWorld, loadTracked, defaultFilters, applyFilters, filtersActive, isOverdue, STATUSES } from "./taskdata.js";
import { taskTable } from "./tasktable.js";
import { openFilterDrawer } from "./filters.js";
import { createTaskModal, editTaskDrawer } from "./taskforms.js";

const stat = (label, node, sub, cls, testid) => h("div", { class: "stat flat", "data-testid": testid }, h("span", { class: "statlabel", text: label }), h("div", { class: "statrow" }, node, sub ? h("span", { class: "statsub " + (cls || ""), text: sub }) : null));
const PRIO_ORDER = { urgent: 0, high: 1, medium: 2, low: 3 }, STATUS_ORDER = Object.fromEntries(STATUSES.map(([k], i) => [k, i]));

export async function tasksPage(into) {
  fill(into, h("h1", { text: "Tasks" }), loading("your tasks"));
  let world; try { world = await loadTaskWorld(); } catch (e) { fill(into, h("h1", { text: "Tasks" }), problem(explain(e))); return; }
  const now = new Date(); let timer = null, ticket = 0; let tracked = new Map(); let tab = "tasks", page = 0, size = 10; const sort = { key: "due", dir: 1 };
  const filters = defaultFilters(world.me); filters.statuses = new Set(STATUSES.map(([k]) => k)); const fs = { q: "" };
  const canCreate = world.workspaces.some((w) => (w.role === "owner" || w.role === "manager") && !w.archived_at);
  const statsBox = h("div", { class: "stats four", "data-testid": "stats" }), tabsBox = h("div", { class: "tabs2", role: "tablist" }), toolbar = h("div", { class: "toolbar" }), body = h("div"), msg = h("div");
  const create = h("button", { type: "button", class: "primary withicon", "data-testid": "create-task", disabled: !canCreate || null, title: canCreate ? null : "Only an Owner or Admin can create tasks", onclick: () => createTaskModal(world, () => reload()) }, icon("plus"), "Create task");
  fill(into, h("div", { class: "pagehead" }, h("h1", { text: "Tasks" }), create), statsBox, tabsBox, toolbar, msg, body);

  const baseRows = () => world.rows.filter((t) => (filters.assignees.size === 0 || t.people.some((p) => filters.assignees.has(p.email))) && (!filters.workspaces || filters.workspaces.has(t.workspace_id)));
  const paintStats = () => {
    const rows = baseRows(), wsN = new Set(rows.map((t) => t.workspace_id)).size, prog = rows.filter((t) => t.status === "in_progress"), done = rows.filter((t) => !t.open), late = rows.filter((t) => isOverdue(t, now));
    const progMs = prog.reduce((n, t) => n + (tracked.get(t.task_id) || 0), 0);
    fill(statsBox, stat("Total Tasks", h("strong", { class: "statvalue", "data-testid": "stat-total", text: String(rows.length) }), `Across ${wsN} workspace${wsN === 1 ? "" : "s"}`, "", "stat-total-tasks"),
      stat("In Progress", h("strong", { class: "statvalue", "data-testid": "stat-progress", text: String(prog.length) }), `${hm(progMs).replace(/ 00m$/, "")} tracked so far`, "", "stat-in-progress"),
      stat("Completed", h("strong", { class: "statvalue", "data-testid": "stat-completed", text: String(done.length) }), rows.length ? `${Math.round((done.length / rows.length) * 100)}% of all tasks` : "", "", "stat-completed"),
      stat("Overdue", h("strong", { class: "statvalue late", "data-testid": "stat-overdue", text: String(late.length) }), "Past due, not completed", "late", "stat-overdue"));
  };
  const paintTabs = (shownCount) => {
    const mk = (k, label, n) => h("button", { type: "button", role: "tab", class: "tab2" + (tab === k ? " on" : ""), "aria-selected": String(tab === k), "data-testid": "tab-" + k, onclick: () => { tab = k; page = 0; paint(); } }, label, h("span", { class: "tabcount", text: String(n) }));
    fill(tabsBox, mk("tasks", "Tasks", shownCount), mk("draft", "Draft", 0));
  };
  const paintToolbar = () => {
    const mineOnly = filters.assignees.size === 1 && filters.assignees.has(world.me);
    const search = h("div", { class: "searchbar" }, icon("search"), h("input", { type: "search", placeholder: "Search tasks", value: fs.q, "aria-label": "Search tasks", "data-testid": "tasks-search", oninput: (ev) => { fs.q = ev.target.value; page = 0; clearTimeout(timer); timer = setTimeout(() => search_(), 300); } }));
    const fbtn = h("button", { type: "button", class: "filterbtn", "data-testid": "tasks-filter", onclick: () => openFilterDrawer(world, filters, `${mineOnly ? "My tasks" : "All tasks"}`, (nf) => { Object.assign(filters, nf); page = 0; paint(); }) }, "Filter", icon("filter"), filtersActive(filters, world.me) && !(filters.statuses.size === 5 && !filters.q && filters.workspaces === null && filters.priorities.size === 0 && filters.due === "any" && mineOnly) ? h("i", { class: "reddot", "aria-label": "Filters are on" }) : null);
    fill(toolbar, search, toggle("Assigned to me", mineOnly, (on) => { filters.assignees = on ? new Set([world.me]) : new Set(); page = 0; paint(); }, "tasks-mine"), fbtn);
  };
  const cmp = {
    title: (a, b) => a.title.localeCompare(b.title), priority: (a, b) => PRIO_ORDER[a.priority] - PRIO_ORDER[b.priority], status: (a, b) => STATUS_ORDER[a.status] - STATUS_ORDER[b.status],
    due: (a, b) => (a.open !== b.open ? (a.open ? -1 : 1) : a.deadline && b.deadline ? new Date(a.deadline) - new Date(b.deadline) : a.deadline ? -1 : b.deadline ? 1 : 0), tracked: (a, b) => (tracked.get(a.task_id) || 0) - (tracked.get(b.task_id) || 0),
  };
  function paint(keepToolbar) {
    filters.q = ""; paintStats();   // the search runs in the database (titles and instructions); it is not applied twice here
    const rows = applyFilters(world.rows, filters, now).sort((a, b) => cmp[sort.key](a, b) * sort.dir);
    paintTabs(rows.length); if (!keepToolbar) paintToolbar();
    if (tab === "draft") { fill(body, h("div", { class: "emptybox", "data-testid": "draft-empty" }, h("strong", { text: "No drafts" }), h("p", { class: "hint", text: "Saving a task as a draft is not available yet." }))); return; }
    if (page * size >= rows.length && page > 0) page = 0;
    const slice = rows.slice(page * size, page * size + size);
    fill(body, rows.length ? [taskTable({ world, rows: slice, columns: "tasks", tracked, now, sort, onSort: (k) => { if (sort.key === k) sort.dir *= -1; else { sort.key = k; sort.dir = 1; } paint(); }, onStatus: () => paint(), onError: (m) => fill(msg, problem(m)), onEdit: (t) => editTaskDrawer(world, t, () => paint()) }),
      pager({ total: rows.length, page, size, onpage: (p) => { page = p; paint(); }, onsize: (n) => { size = n; page = 0; paint(); } })] : h("div", { class: "emptybox", "data-testid": "no-tasks" }, h("strong", { text: world.rows.length || fs.q ? "No task matches these filters" : "No tasks yet" }), h("p", { class: "hint", text: world.rows.length || fs.q ? "Clear the search and filters to see every task." : "Tasks assigned to you, or created in workspaces you manage, appear here." })));
  }
  async function search_() { const mine = ++ticket; try { const w = await loadTaskWorld(fs.q.trim()); if (mine !== ticket) return; Object.assign(world, w); } catch (e) { fill(msg, problem(explain(e))); return; } fill(msg); paint(true); }
  async function reload() { try { world = Object.assign(world, await loadTaskWorld(fs.q.trim())); } catch (e) { fill(msg, problem(explain(e))); } paint(); loadTracked([...new Set(world.rows.map((t) => t.workspace_id))]).then((m) => { tracked = m; paint(true); }); }
  paint();
  loadTracked([...new Set(world.rows.map((t) => t.workspace_id))]).then((m) => { tracked = m; paint(true); });
}
