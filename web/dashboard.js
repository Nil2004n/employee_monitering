// The signed-in home page and the pages that look across all of a person's workspaces: Dashboard, Task, Member, Activity Monitoring.
// Every number here is read from data the person may already see (their workspaces, their own tasks, their own timesheet days) and combined in the browser;
// nothing is stored. Where an exact figure would need a new database function it is approximated and said so (pending.md lists them).
import { hub, mon, tasks, session } from "./api.js";
import { h, explain, problem, loading, roleLabel, isAdmin, localDay, addDays, fmtTime, STATUS_ORDER, priorityBadge, viewDay, personLabel } from "./ui.js";
import { tile, icon, myName } from "./shell.js";

/** replaceChildren that skips null/false (a bare null would be inserted as the text "null"). */
const fill = (el, ...kids) => el.replaceChildren(...kids.flat().filter((k) => k != null && k !== false));
const NS = "http://www.w3.org/2000/svg";
const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
const DAYS = ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"];
const FULL_MONTHS = ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"];
const ordinal = (n) => n + (n % 10 === 1 && n !== 11 ? "st" : n % 10 === 2 && n !== 12 ? "nd" : n % 10 === 3 && n !== 13 ? "rd" : "th");
const hm = (ms) => { const m = Math.round(ms / 60000); return `${Math.floor(m / 60)}h ${String(m % 60).padStart(2, "0")}m`; };
const hhmm = (ms) => { const m = Math.round(ms / 60000); return `${Math.floor(m / 60)}:${String(m % 60).padStart(2, "0")}`; };
const GREEN = "#22c55e", INK = "#1a1a1a", BLUE = "#3b82f6";

export const STATUS_LOOK = { todo: ["To Do", "st-todo"], in_progress: ["In Progress", "st-progress"], in_review: ["In Review", "st-review"], on_hold: ["On Hold", "st-hold"], completed: ["Completed", "st-done"] };
export const statusPill = (s) => h("span", { class: "pill " + (STATUS_LOOK[s] ? STATUS_LOOK[s][1] : ""), "data-testid": "task-status", "data-status": s }, h("i", { class: "dot", "aria-hidden": "true" }), STATUS_LOOK[s] ? STATUS_LOOK[s][0] : String(s));

// ------------------------------------------------------------------ data
/** Everything the cross-workspace pages need, loaded once per visit: for each workspace, my tasks and my timesheet days for the last 180 days. */
export async function loadOverview() {
  const list = await hub.workspaces();
  const now = new Date(), today = viewDay(now.toISOString()), from = addDays(today, -179);
  const ranges = [0, 1, 2].map((i) => [addDays(from, i * 60), addDays(from, i * 60 + 59)]);
  const per = await Promise.all(list.map(async (w) => {
    const o = { w, ctx: null, tasks: [], days: [], failed: null, truncated: false };
    try {
      o.ctx = await mon.context(w.workspace_id);
      const [tl, ...chunks] = await Promise.all([tasks.list(w.workspace_id, { assignee: o.ctx.my_employee_id, limit: 100 }), ...ranges.map(([a, b]) => mon.timesheet(w.workspace_id, o.ctx.my_employee_id, a, b))]);
      o.tasks = tl; o.truncated = tl.length >= 100; o.days = chunks.flat().map((d) => ({ day: String(d.day).slice(0, 10), ms: Number(d.work_ms) || 0 }));
    } catch (e) { o.failed = e; }
    return o;
  }));
  return { list, per, now, today };
}
const msBetween = (days, a, b) => days.reduce((n, d) => (d.day >= a && d.day <= b ? n + d.ms : n), 0);
const sumHours = (per, a, b) => per.reduce((n, o) => n + msBetween(o.days, a, b), 0);
const pct = (now, before) => (before > 0 ? Math.round(((now - before) / before) * 100) : null);
const monthOf = (iso, tz) => localDay(iso, tz).slice(0, 7);
const allTasks = (per) => per.flatMap((o) => o.tasks.map((t) => ({ ...t, ws: o.w, tz: o.ctx ? o.ctx.timezone : "UTC", mgr: !!(o.ctx && o.ctx.is_manager) })));
const isOpen = (t) => t.status !== "completed";
const overdue = (t, now) => t.deadline && isOpen(t) && new Date(t.deadline) < now;
const dueDay = (t) => (t.deadline ? localDay(t.deadline, t.tz) : null);
function dueText(t) { const d = dueDay(t); if (!d) return "No deadline"; const [, m, day] = d.split("-").map(Number); return `Due ${MONTHS[m - 1]} ${day}`; }
const compareDue = (a, b) => (a.deadline && b.deadline ? new Date(a.deadline) - new Date(b.deadline) : a.deadline ? -1 : b.deadline ? 1 : 0);

// ------------------------------------------------------------------ small parts
const select = (options, value, onchange, label) => h("select", { class: "pillsel", "aria-label": label, onchange: (ev) => onchange(ev.target.value) }, options.map(([v, t]) => h("option", { value: v, text: t, selected: String(v) === String(value) })));
const deltaNode = (p, suffix) => (p == null ? h("span", { class: "delta", text: "No earlier data to compare" }) : h("span", { class: "delta " + (p >= 0 ? "up" : "down") }, (p >= 0 ? "\u2191 " : "\u2193 ") + Math.abs(p) + "%" + (suffix ? " " + suffix : "")));

function statCard(label, value, sub, testid) {
  return h("div", { class: "stat", "data-testid": testid }, h("span", { class: "statlabel", text: label }), h("strong", { class: "statvalue", "data-testid": testid + "-value", text: value }), h("span", { class: "statsub", text: sub }));
}

/** A status control: the Owner/Admin can change it (the database re-checks); everyone else sees the badge. */
function statusControl(t, onChanged) {
  if (!t.mgr || t.workspace_archived || t.state === "accepted") return statusPill(t.status);
  const wrap = h("span", { class: "pill pillselect " + STATUS_LOOK[t.status][1], "data-testid": "task-status-control" }, h("i", { class: "dot", "aria-hidden": "true" }));
  const sel = h("select", { "aria-label": `Status of ${t.title}`, onchange: async () => {
    const to = sel.value, was = t.status; wrap.className = "pill pillselect " + STATUS_LOOK[to][1];
    try { await tasks.setStatus(t.task_id, to); t.status = to; if (onChanged) onChanged(t); }
    catch (e) { sel.value = was; wrap.className = "pill pillselect " + STATUS_LOOK[was][1]; wrap.parentElement && wrap.parentElement.append(problem(explain(e))); }
  } }, STATUS_ORDER.map((k) => h("option", { value: k, text: STATUS_LOOK[k][0], selected: k === t.status })));
  wrap.append(sel); return wrap;
}

// ------------------------------------------------------------------ the chart
function barChart(months, series) {
  const W = 640, Hh = 250, L = 44, R = 40, T = 14, B = 30, pw = W - L - R, ph = Hh - T - B;
  const s = (tag, attrs = {}, ...kids) => { const e = document.createElementNS(NS, tag); for (const [k, v] of Object.entries(attrs)) e.setAttribute(k, String(v)); for (const c of kids) if (c != null) e.append(c); return e; };
  const text = (x, y, anchor, str) => s("text", { x, y, "text-anchor": anchor, "font-size": 11, fill: "#8a8a85" }, document.createTextNode(str));
  const maxH = Math.max(1, ...series.hours.map((v) => v / 3600000)), maxT = Math.max(1, ...series.created, ...series.completed);
  const stepH = maxH <= 4 ? 1 : maxH <= 10 ? 2 : maxH <= 40 ? 10 : maxH <= 100 ? 20 : maxH <= 250 ? 50 : 100, topH = Math.ceil(maxH / stepH) * stepH;
  const topT = Math.max(1, Math.ceil(maxT / 4) * 4);
  const y = (v) => T + ph - (v / topH) * ph, yT = (v) => T + ph - (v / topT) * ph;
  const svg = s("svg", { viewBox: `0 0 ${W} ${Hh}`, width: "100%", class: "chart bars", role: "img", "data-testid": "hours-chart", "aria-label": "Hours tracked, tasks created and tasks completed by month. The same numbers are in the table below the chart." });
  for (let v = 0; v <= topH; v += stepH) { svg.append(s("line", { x1: L, y1: y(v), x2: W - R, y2: y(v), stroke: "#eeece7" }), text(L - 8, y(v) + 4, "end", v + "h")); }
  for (let i = 0; i <= 4; i++) { const v = (topT / 4) * i; svg.append(text(W - R + 8, yT(v) + 4, "start", String(Math.round(v)))); }
  const slot = pw / months.length, bw = Math.min(34, slot * 0.28);
  months.forEach((m, i) => {
    const cx = L + slot * i + slot / 2, hv = series.hours[i] / 3600000;
    svg.append(s("rect", { x: cx - bw - 2, y: y(hv), width: bw, height: Math.max(0, y(0) - y(hv)), rx: 3, fill: GREEN }, s("title", {}, document.createTextNode(`${m.label}: ${hm(series.hours[i])} tracked`))));
    svg.append(s("rect", { x: cx + 2, y: yT(series.created[i]), width: bw, height: Math.max(0, yT(0) - yT(series.created[i])), rx: 3, fill: INK }, s("title", {}, document.createTextNode(`${m.label}: ${series.created[i]} tasks created`))));
    svg.append(text(cx, Hh - 8, "middle", m.label));
  });
  const pts = months.map((m, i) => [L + slot * i + slot / 2, yT(series.completed[i])]);
  svg.append(s("path", { d: pts.map((p, i) => (i ? "L" : "M") + p[0].toFixed(1) + " " + p[1].toFixed(1)).join(" "), fill: "none", stroke: BLUE, "stroke-width": 2 }));
  pts.forEach((p, i) => svg.append(s("circle", { cx: p[0].toFixed(1), cy: p[1].toFixed(1), r: 3.5, fill: BLUE }, s("title", {}, document.createTextNode(`${months[i].label}: ${series.completed[i]} tasks completed`)))));
  return svg;
}
function chartTable(months, series) {
  return h("table", { class: "visually-hidden", "data-testid": "chart-table" }, h("caption", { text: "Hours tracked, tasks created and tasks completed by month" }),
    h("thead", {}, h("tr", {}, ["Month", "Hours tracked", "Tasks created", "Tasks completed"].map((t) => h("th", { text: t })))),
    h("tbody", {}, months.map((m, i) => h("tr", {}, h("td", { text: m.label }), h("td", { text: hhmm(series.hours[i]) }), h("td", { text: String(series.created[i]) }), h("td", { text: String(series.completed[i]) })))));
}

// ------------------------------------------------------------------ the dashboard
export async function dashboardPage(into, list) {
  const name = myName(session.email).split(" ")[0] || "there";
  const now = new Date(), hour = now.getHours();
  const hello = hour < 12 ? "Good morning" : hour < 17 ? "Good afternoon" : "Good evening";
  const stats = h("div", { class: "stats", "data-testid": "stats" });
  const chartCard = h("section", { class: "card panel chartcard", "data-testid": "chart-card" }), tracked = h("section", { class: "card panel", "data-testid": "tracked-card" });
  const mine = h("section", { class: "card panel", "data-testid": "workspaces-card" }), taskCard = h("section", { class: "card panel taskcard", "data-testid": "my-tasks" });
  const status = h("div");
  // The workspace card is drawn at once from the list the page already has; hours and task counts join it when the figures arrive.
  const wsRows = new Map();
  const wsList = h("ul", { class: "wslist", "data-testid": "workspace-list" }, list.map((w) => {
    const sub = h("span", { class: "rowsub", "data-testid": "ws-sub", text: roleLabel(w.role) }), hrs = h("span", { class: "rowend", text: "" });
    wsRows.set(w.workspace_id, { sub, hrs });
    return h("li", { class: "row", "data-testid": "workspace", "data-id": w.workspace_id }, tile(w), h("span", { class: "rowmain" }, h("a", { class: "rowtitle", href: "#/w/" + w.workspace_id, "data-testid": "ws-link", text: w.name }), h("span", { class: "visually-hidden", "data-role": w.role, "data-testid": "role", text: roleLabel(w.role) }), sub, w.archived_at ? h("span", { class: "pill st-hold archived", "data-testid": "ws-archived", text: "Archived: read-only" }) : null), hrs);
  }));
  mine.append(h("div", { class: "panelhead" }, h("h2", { text: "My Workspaces" })), wsList, h("p", { class: "viewall" }, h("a", { href: "#/workspaces", "data-testid": "all-workspaces", text: "All workspaces, class code and deleted workspaces" })));
  chartCard.append(loading("your figures")); tracked.append(loading("your tracked time")); taskCard.append(h("div", { class: "panelhead" }, h("h2", { text: "My Tasks" })), loading("your tasks"));
  stats.append(...["Active Workspaces", "Assigned Tasks", "Completed This Month", "Tracked Hours"].map((l) => statCard(l, "–", "Loading…", "stat-" + l.toLowerCase().replace(/ /g, "-"))));
  fill(into, h("header", { class: "greet" }, h("p", { class: "date", "data-testid": "today", text: `${DAYS[now.getDay()]}, ${FULL_MONTHS[now.getMonth()]} ${ordinal(now.getDate())}` }), h("h1", { "data-testid": "greeting", text: `${hello}, ${name}.` })),
    stats, h("div", { class: "grid2" }, chartCard, h("div", { class: "stack" }, tracked, mine)), taskCard, status);

  let ov; try { ov = await loadOverview(); } catch (e) { fill(chartCard, problem(explain(e))); return; }
  const { per, today } = ov; const ok = per.filter((o) => !o.failed); const failed = per.filter((o) => o.failed);
  if (failed.length) status.append(h("p", { class: "hint", "data-testid": "partial", text: `Some figures are missing: ${failed.map((o) => o.w.name).join(", ")} could not be read right now.` }));
  const tk = allTasks(ok), month = today.slice(0, 7), prevMonth = (() => { const [y, m] = month.split("-").map(Number); return m === 1 ? `${y - 1}-12` : `${y}-${String(m - 1).padStart(2, "0")}`; })();

  // --- stat cards
  const open = tk.filter(isOpen), late = open.filter((t) => overdue(t, now)), dueToday = open.filter((t) => dueDay(t) === localDay(now.toISOString(), t.tz) && !overdue(t, now));
  const doneNow = tk.filter((t) => !isOpen(t) && monthOf(t.updated_at, t.tz) === month).length, donePrev = tk.filter((t) => !isOpen(t) && monthOf(t.updated_at, t.tz) === prevMonth).length;
  const h30 = sumHours(ok, addDays(today, -29), today), hPrev30 = sumHours(ok, addDays(today, -59), addDays(today, -30));
  const activeWs = ov.list.filter((w) => !w.archived_at).length;
  const dd = doneNow - donePrev, hp = pct(h30, hPrev30);
  fill(stats, 
    statCard("Active Workspaces", String(activeWs), "Across all your teams", "stat-workspaces"),
    statCard("Assigned Tasks", String(open.length), `${late.length} overdue · ${dueToday.length} due today`, "stat-assigned"),
    statCard("Completed This Month", String(doneNow), `${dd >= 0 ? "+" : ""}${dd} vs last month`, "stat-completed"),
    statCard("Tracked Hours", hm(h30), hp == null ? "Last 30 days" : `${hp >= 0 ? "+" : ""}${hp}% vs previous 30 days`, "stat-hours"));

  // --- chart
  const drawChart = (n) => {
    const months = []; { let [y, m] = month.split("-").map(Number); for (let i = 0; i < n; i++) { months.unshift({ key: `${y}-${String(m).padStart(2, "0")}`, label: MONTHS[m - 1] }); m -= 1; if (m === 0) { m = 12; y -= 1; } } }
    const idx = new Map(months.map((m, i) => [m.key, i])); const sr = { hours: months.map(() => 0), created: months.map(() => 0), completed: months.map(() => 0) };
    for (const o of ok) for (const d of o.days) { const i = idx.get(d.day.slice(0, 7)); if (i != null) sr.hours[i] += d.ms; }
    for (const t of tk) { const c = idx.get(monthOf(t.created_at, t.tz)); if (c != null) sr.created[c] += 1; if (!isOpen(t)) { const k = idx.get(monthOf(t.updated_at, t.tz)); if (k != null) sr.completed[k] += 1; } }
    const sum = (a) => a.reduce((x, y) => x + y, 0), cr = sum(sr.created), cp = sum(sr.completed);
    fill(chartCard, h("div", { class: "panelhead" }, h("h2", { text: "Total Hours & Tasks" }), select([[3, "Last 3 Months"], [6, "Last 6 Months"]], n, (v) => drawChart(Number(v)), "Chart period")),
      h("p", { class: "legend2" }, h("span", {}, h("i", { class: "dot g" }), "Hours tracked"), h("span", {}, h("i", { class: "dot k" }), "Tasks created"), h("span", {}, h("i", { class: "line b" }), "Tasks completed")),
      barChart(months, sr), chartTable(months, sr),
      h("div", { class: "sums" }, [["Hours", hhmm(sum(sr.hours)), "sum-hours"], ["Tasks created", String(cr), "sum-created"], ["Tasks completed", String(cp), "sum-completed"], ["Completion", cr ? Math.min(100, Math.round((cp / cr) * 100)) + "%" : "–", "sum-completion"]].map(([l, v, id]) => h("div", {}, h("span", { class: "statlabel", text: l }), h("strong", { "data-testid": id, text: v })))),
      ok.some((o) => o.truncated) ? h("p", { class: "hint", text: "Counts use each workspace's 100 most recent tasks. A task counts as completed in the month it was last updated." }) : null);
  };
  drawChart(3);

  // --- tracked time
  const drawTracked = (days) => {
    const a = addDays(today, -(days - 1)), pa = addDays(today, -(2 * days - 1)), pb = addDays(today, -days);
    const rows = ok.map((o) => ({ o, ms: msBetween(o.days, a, today) })).sort((x, y) => y.ms - x.ms), total = rows.reduce((n, r) => n + r.ms, 0), before = sumHours(ok, pa, pb);
    fill(tracked, h("div", { class: "panelhead" }, h("h2", { text: "Tracked Time" }), select([[30, "Last 30 Days"], [90, "Last 90 Days"]], days, (v) => drawTracked(Number(v)), "Tracked time period")),
      h("ul", { class: "bars" }, rows.map(({ o, ms }) => { const fill = h("i", { class: "fill" }); fill.style.width = (total ? Math.round((ms / total) * 100) : 0) + "%"; fill.style.background = GREEN;
        return h("li", { "data-testid": "tracked-row" }, tile(o.w), h("span", { class: "barmain" }, h("span", { class: "barline" }, h("a", { href: "#/w/" + o.w.workspace_id + "/time", text: o.w.name }), h("strong", { text: hm(ms) })), h("span", { class: "track" }, fill))); })),
      h("div", { class: "totalline" }, h("span", { class: "statlabel", text: "Total across all workspaces" }), h("strong", { class: "bigtotal", "data-testid": "tracked-total", text: hm(total) }), " ", deltaNode(pct(total, before))));
  };
  drawTracked(90);

  // --- my workspaces: roles are the real roles; task counts are mine
  const drawMine = (days) => {
    const a = addDays(today, -(days - 1));
    for (const o of per) { const r = wsRows.get(o.w.workspace_id); if (!r) continue; if (o.failed) { r.sub.textContent = roleLabel(o.w.role) + " · figures unavailable"; continue; }
      const done = o.tasks.filter((t) => !isOpen(t)).length; const ms = msBetween(o.days, a, today);
      r.sub.textContent = `${roleLabel(o.w.role)} · ${done}/${o.tasks.length} tasks completed`; r.hrs.textContent = ms ? hm(ms) : "–"; }
  };
  drawMine(30);
  mine.querySelector(".panelhead").append(select([[30, "Last 30 Days"], [90, "Last 90 Days"]], 30, (v) => drawMine(Number(v)), "Workspaces period"));

  // --- my tasks
  const managed = ov.list.filter((w) => isAdmin(w.role) && !w.archived_at);
  const addMenu = managed.length ? h("details", { class: "addmenu" }, h("summary", { "aria-label": "New task", title: "New task", "data-testid": "add-task" }, icon("plus")), h("div", { class: "popover" }, h("p", { class: "hint", text: "New task in…" }), managed.map((w) => h("a", { href: `#/w/${w.workspace_id}/tasks`, text: w.name })))) : h("span", { class: "addoff", title: "Only Owners and Admins can create tasks", "aria-label": "New task (Owners and Admins only)" }, icon("plus"));
  const ordered = [...tk.filter(isOpen).sort(compareDue), ...tk.filter((t) => !isOpen(t)).sort((x, y) => new Date(y.updated_at) - new Date(x.updated_at))].slice(0, 8);
  fill(taskCard, h("div", { class: "panelhead" }, h("h2", { text: "My Tasks" }), addMenu),
    ordered.length ? h("ul", { class: "tasklist", "data-testid": "task-rows" }, ordered.map((t) => h("li", { class: "taskrow", "data-testid": "dash-task", "data-id": t.task_id, "data-status": t.status },
      h("span", { class: "tmain" }, h("a", { class: "ttitle", href: `#/w/${t.workspace_id || t.ws.workspace_id}/t/${t.task_id}`, text: t.title }), h("span", { class: "tmeta" }, dueText(t) + " · " + t.ws.name), overdue(t, now) ? h("span", { class: "pill st-late", text: "Overdue" }) : null),
      statusControl(t)))) : h("p", { class: "hint", "data-testid": "no-tasks", text: "No tasks are assigned to you." }),
    tk.length > ordered.length ? h("p", { class: "viewall" }, h("a", { href: "#/tasks", text: `View all ${tk.length} tasks` })) : null);
}

// ------------------------------------------------------------------ Task (across workspaces)
export async function tasksOverviewPage(into) {
  fill(into, h("h1", { text: "Tasks" }), loading("your tasks"));
  const ov = await loadOverview(); const tk = allTasks(ov.per.filter((o) => !o.failed)).sort((a, b) => (isOpen(b) - isOpen(a)) || compareDue(a, b));
  const f = { q: "", status: "", ws: "" }; const body = h("div"); const now = new Date();
  const draw = () => {
    const rows = tk.filter((t) => (!f.status || t.status === f.status) && (!f.ws || t.ws.workspace_id === f.ws) && (!f.q || t.title.toLowerCase().includes(f.q.toLowerCase())));
    fill(body, rows.length ? h("div", { class: "scroll" }, h("table", { "data-testid": "all-tasks" }, h("thead", {}, h("tr", {}, ["Task", "Workspace", "Priority", "Due", "Status"].map((x) => h("th", { text: x })))),
      h("tbody", {}, rows.map((t) => h("tr", { "data-testid": "all-task-row" }, h("td", {}, h("a", { href: `#/w/${t.ws.workspace_id}/t/${t.task_id}`, text: t.title })), h("td", { text: t.ws.name }), h("td", {}, priorityBadge(t.priority)),
        h("td", { class: "small" }, dueText(t), overdue(t, now) ? [" ", h("span", { class: "pill st-late", text: "Overdue" })] : null), h("td", {}, statusControl(t))))))) : h("p", { class: "hint", "data-testid": "no-tasks", text: tk.length ? "No task matches these filters." : "No tasks are assigned to you." }));
  };
  const q = h("input", { type: "search", class: "filterin", placeholder: "Search tasks", "aria-label": "Search tasks", oninput: (ev) => { f.q = ev.target.value; draw(); } });
  const st = h("select", { class: "pillsel", "aria-label": "Status", onchange: (ev) => { f.status = ev.target.value; draw(); } }, h("option", { value: "", text: "All statuses" }), STATUS_ORDER.map((k) => h("option", { value: k, text: STATUS_LOOK[k][0] })));
  const wsel = h("select", { class: "pillsel", "aria-label": "Workspace", onchange: (ev) => { f.ws = ev.target.value; draw(); } }, h("option", { value: "", text: "All workspaces" }), ov.list.map((w) => h("option", { value: w.workspace_id, text: w.name })));
  const failed = ov.per.filter((o) => o.failed);
  fill(into, h("h1", { text: "Tasks" }), h("p", { class: "hint", text: "Tasks assigned to you, across all your workspaces. Open a task to submit work or see its history." }), h("div", { class: "filters" }, q, st, wsel), body,
    failed.length ? h("p", { class: "hint", text: `${failed.map((o) => o.w.name).join(", ")} could not be read right now.` }) : null);
  draw();
}

// ------------------------------------------------------------------ Member (across workspaces)
export async function membersOverviewPage(into) {
  fill(into, h("h1", { text: "Members" }), loading("members"));
  const list = await hub.workspaces();
  const sets = await Promise.all(list.map(async (w) => { try { return { w, rows: await hub.people(w.workspace_id) }; } catch (e) { return { w, err: e }; } }));
  fill(into, h("h1", { text: "Members" }), h("p", { class: "hint", text: "Owners and Admins see everyone in a workspace; Collaborators see the Owner, the Admins and themselves." }),
    ...sets.map(({ w, rows, err }) => h("section", { class: "card panel", "data-testid": "members-card" }, h("div", { class: "panelhead" }, h("span", { class: "titlewithtile" }, tile(w), h("h2", { text: w.name })), isAdmin(w.role) ? h("a", { href: `#/w/${w.workspace_id}/settings/members`, text: "Manage" }) : null),
      err ? problem(explain(err)) : h("div", { class: "scroll" }, h("table", {}, h("thead", {}, h("tr", {}, ["Email", "Role", "Joined"].map((x) => h("th", { text: x })))),
        h("tbody", {}, rows.map((r) => h("tr", { "data-testid": "member-row" }, h("td", { text: personLabel(r) }), h("td", {}, h("span", { class: "badge " + r.role, text: roleLabel(r.role) })), h("td", { class: "small", text: fmtTime(r.joined_at) })))))))));
}

// ------------------------------------------------------------------ Activity Monitoring (across workspaces)
export async function activityOverviewPage(into) {
  fill(into, h("h1", { text: "Activity Monitoring" }), loading("your activity"));
  const ov = await loadOverview(); const { today } = ov; const wk = addDays(today, -6), mo = addDays(today, -29);
  fill(into, h("h1", { text: "Activity Monitoring" }), h("p", { class: "hint", text: "Your tracked time in each workspace. Owners and Admins can also open the live board and the team view; people can only see their own sessions unless they manage the workspace." }),
    ov.per.length ? h("div", { class: "cardgrid" }, ov.per.map((o) => h("section", { class: "card panel", "data-testid": "activity-card" }, h("div", { class: "panelhead" }, h("span", { class: "titlewithtile" }, tile(o.w), h("h2", { text: o.w.name })), h("span", { class: "badge " + o.w.role, text: roleLabel(o.w.role) })),
      o.failed ? problem(explain(o.failed)) : h("dl", { class: "kv" }, h("dt", { text: "Last 7 days" }), h("dd", { text: hm(msBetween(o.days, wk, today)) }), h("dt", { text: "Last 30 days" }), h("dd", { text: hm(msBetween(o.days, mo, today)) })),
      h("p", { class: "actions" }, h("a", { class: "button", href: `#/w/${o.w.workspace_id}/time`, text: "Sessions & timesheets" }), isAdmin(o.w.role) ? [h("a", { class: "button ghost", href: `#/w/${o.w.workspace_id}/live`, text: "Live board" }), h("a", { class: "button ghost", href: `#/w/${o.w.workspace_id}/team`, text: "Team" })] : null)))) : h("p", { class: "hint", text: "You are not in a workspace yet." }));
}
