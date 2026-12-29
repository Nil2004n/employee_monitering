// The task rows shared by the Dashboard and the Tasks page, and the filter model behind their drawers. Everything is read through functions the database already has
// (task_list_all, hub_workspaces, people_all, task_time_report) and filtered in the browser; nothing is stored.
import { hub, taskAll, peopleAll, tasks, session } from "./api.js";
import { localDay } from "./ui.js";
import { ymd, addDay } from "./kit.js";

export const STATUSES = [["todo", "To Do", "st-todo"], ["in_progress", "In Progress", "st-progress"], ["in_review", "In Review", "st-review"], ["on_hold", "On Hold", "st-hold"], ["completed", "Completed", "st-done"]];
export const STATUS_NAME = Object.fromEntries(STATUSES.map(([k, n]) => [k, n])), STATUS_CLASS = Object.fromEntries(STATUSES.map(([k, , c]) => [k, c]));
export const PRIORITIES = [["urgent", "Urgent", "p-urgent"], ["high", "High", "p-high"], ["medium", "Medium", "p-medium"], ["low", "Low", "p-low"]];
export const PRIO_NAME = Object.fromEntries(PRIORITIES.map(([k, n]) => [k, n])), PRIO_CLASS = Object.fromEntries(PRIORITIES.map(([k, , c]) => [k, c]));
export const DUE = [["any", "Any time"], ["overdue", "Overdue"], ["week", "Due this week"], ["30", "Next 30 days"], ["none", "No due date"]];
export const ROLE = { owner: "Owner", manager: "Admin", employee: "Collaborator" };

/** The short reference shown for a task: TSK-0024 (the number is per workspace). */
export const taskRef = (n) => "TSK-" + String(n == null ? 0 : n).padStart(4, "0");
const nameFromEmail = (email) => { const w = String(email || "").split("@")[0].replace(/\+.*$/, "").split(/[._\-\d]+/).filter(Boolean); return w.map((x) => x[0].toUpperCase() + x.slice(1).toLowerCase()).join(" ") || String(email || ""); };

/** The signed-in person's view of everything: workspaces (with the caller's role), all task rows they may see, and a name for every person who appears on them. */
export async function loadTaskWorld(search = "") {
  const [workspaces, rows] = await Promise.all([hub.workspaces(), loadAllRows(search)]);
  const wsById = new Map(workspaces.map((w) => [w.workspace_id, w]));
  const names = new Map(); // email -> display name
  try { for (let off = 0; off < 400; off += 100) { const page = await peopleAll.list({ limit: 100, offset: off }); for (const p of page) if (p.display_name) names.set(p.email, p.display_name); if (page.length < 100) break; } } catch (e) { /* names are optional */ }
  const titles = new Map(); await Promise.all(workspaces.map(async (w) => { for (const [id, t] of await hub.jobTitles(w.workspace_id)) titles.set(id, t); }));
  const me = session.email;
  const personName = (email) => (email === me ? "You" : names.get(email) || nameFromEmail(email));
  const fullName = (email) => names.get(email) || nameFromEmail(email);
  for (const t of rows) {
    t.ws = wsById.get(t.workspace_id) || { workspace_id: t.workspace_id, name: t.workspace_name, role: t.workspace_role, color: null };
    t.people = (t.assignees && t.assignees.length ? t.assignees : [{ id: t.assignee_id, email: t.assignee_email }]).map((a) => ({ id: a.id, email: a.email, name: fullName(a.email), key: a.email, title: titles.get(a.id) || null }));
    t.ref = taskRef(t.task_number);
    t.creator = { id: t.created_by_id, email: t.created_by_email, name: t.created_by_email === me ? "You" : (t.created_by_name || fullName(t.created_by_email)), fullName: t.created_by_name || fullName(t.created_by_email), key: t.created_by_email, title: titles.get(t.created_by_id) || null };
    t.mine = t.people.some((p) => p.email === me);
    t.mgr = t.workspace_role === "owner" || t.workspace_role === "manager";
    t.open = t.status !== "completed";
    t.locked = !!t.workspace_archived || t.state === "accepted";
  }
  return { workspaces, rows, me, personName, fullName, names, jobTitle: (id) => titles.get(id) || null };
}
async function loadAllRows(search) {
  const out = [];
  for (let off = 0; off < 500; off += 100) { const page = await taskAll.list({ scope: "all", sort: "deadline", search, limit: 100, offset: off }); out.push(...page); if (page.length < 100) break; }
  return out;
}
/** Tracked time per task id (the caller's own, or everyone's for an Owner/Admin), one call per workspace. */
export async function loadTracked(workspaceIds) {
  const map = new Map();
  await Promise.all(workspaceIds.map(async (ws) => { try { for (const r of await tasks.report(ws)) map.set(r.task_id, (map.get(r.task_id) || 0) + Number(r.total_ms || 0)); } catch (e) { /* a workspace that refuses shows no tracked time */ } }));
  return map;
}

// ---- filters
export function defaultFilters(me) { return { q: "", workspaces: null, statuses: new Set(["todo", "in_progress", "in_review", "on_hold"]), priorities: new Set(), due: "any", assignees: new Set([me]), createdBy: new Set() }; }
export const cloneFilters = (f) => ({ ...f, workspaces: f.workspaces ? new Set(f.workspaces) : null, statuses: new Set(f.statuses), priorities: new Set(f.priorities), assignees: new Set(f.assignees), createdBy: new Set(f.createdBy || []) });
export function filtersActive(f, me) {
  const d = defaultFilters(me);
  return !!f.q || (f.createdBy && f.createdBy.size > 0) || f.workspaces !== null || f.priorities.size > 0 || f.due !== "any" || f.statuses.size !== d.statuses.size || [...d.statuses].some((s) => !f.statuses.has(s)) || !(f.assignees.size === 1 && f.assignees.has(me));
}
const dueBucket = (t, now) => {
  if (!t.deadline) return "none"; const d = new Date(t.deadline);
  if (t.open && d < now) return "overdue";
  const days = (d - now) / 864e5; const out = [];
  if (days >= 0 && days <= 7) out.push("week"); if (days >= 0 && days <= 30) out.push("30"); return out.join(" ");
};
const matches = (t, f, now, skip) => {
  if (skip !== "q" && f.q && !(t.title + " " + t.ws.name).toLowerCase().includes(f.q.toLowerCase())) return false;
  if (skip !== "ws" && f.workspaces && !f.workspaces.has(t.workspace_id)) return false;
  if (skip !== "status" && !f.statuses.has(t.status)) return false;
  if (skip !== "prio" && f.priorities.size && !f.priorities.has(t.priority)) return false;
  if (skip !== "due" && f.due !== "any") { const b = dueBucket(t, now); if (f.due === "none" ? b !== "none" : !b.split(" ").includes(f.due)) return false; }
  if (skip !== "who" && f.assignees.size && !t.people.some((p) => f.assignees.has(p.email))) return false;
  if (skip !== "by" && f.createdBy && f.createdBy.size && !f.createdBy.has(t.creator.email)) return false;
  return true;
};
export const applyFilters = (rows, f, now = new Date()) => rows.filter((t) => matches(t, f, now));
/** Counts for one facet are taken over the rows that pass every OTHER facet, so a number says what ticking that box would show. */
export function facetCounts(rows, f, now = new Date()) {
  const base = (skip) => rows.filter((t) => matches(t, f, now, skip));
  const count = (list, key) => { const m = new Map(); for (const t of list) { const k = key(t); for (const x of Array.isArray(k) ? k : [k]) m.set(x, (m.get(x) || 0) + 1); } return m; };
  const dueList = base("due");
  return {
    ws: count(base("ws"), (t) => t.workspace_id), status: count(base("status"), (t) => t.status), prio: count(base("prio"), (t) => t.priority),
    due: new Map([["any", dueList.length], ...["overdue", "week", "30", "none"].map((k) => [k, dueList.filter((t) => dueBucket(t, now).split(" ").includes(k)).length])]),
    who: count(base("who"), (t) => t.people.map((p) => p.email)), by: count(base("by"), (t) => t.creator.email),
  };
}
export const isOverdue = (t, now = new Date()) => !!t.deadline && t.open && new Date(t.deadline) < now;
export const dueLabel = (t) => { if (!t.deadline) return "No due date"; const d = localDay(t.deadline, t.workspace_timezone || "UTC"); const [, m, day] = d.split("-").map(Number); return ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"][m - 1] + " " + day; };
export const todayIn = () => ymd(new Date());
export const rangeOf = (days) => { const to = ymd(new Date()); return [addDay(to, -(days - 1)), to]; };
