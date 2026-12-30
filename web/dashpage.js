// The Dashboard, laid out like the mockup: date range, six figures, Working hours, Tasks (search, "Assigned to me", Filter drawer), Workspace pulse.
// Data: task_list_all, dash_overview (the person's own employee id per workspace), mon_timesheet (own hours per day), hub_people and mon_live_board (Owners and Admins only).
// What the database does not record yet is not invented: idle and flagged time are not split out, and who created a task is not recorded.
import { hub, mon, api as monApi, dash as dashApi, session } from "./api.js";
import { h, explain, problem, loading, roleLabel, isAdmin } from "./ui.js";
import { icon, tile, myName } from "./shell.js";
import { fill, dateRange, ymd, addDay, eachDay, dayLabel, dowShort, hm, toggle, avatarStack, withTip, avatar } from "./kit.js";
import { loadTaskWorld, defaultFilters, applyFilters, filtersActive, isOverdue, dueLabel } from "./taskdata.js";
import { taskTable } from "./tasktable.js";
import { openFilterDrawer } from "./filters.js";
import { editTaskDrawer, createTaskModal, confirmDeleteTask } from "./taskforms.js";

const NS = "http://www.w3.org/2000/svg";
const DAYS = ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"];
const FULL_MONTHS = ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"];
const ordinal = (n) => n + (n % 10 === 1 && n !== 11 ? "st" : n % 10 === 2 && n !== 12 ? "nd" : n % 10 === 3 && n !== 13 ? "rd" : "th");
const COL = { active: "#23c55e", flagged: "#f04444", idle: "#f69d0b", brk: "#d9dad5" };

function statCard(label, value, testid, sub) { return h("div", { class: "stat flat", "data-testid": testid }, h("span", { class: "statlabel", text: label }), h("strong", { class: "statvalue", "data-testid": testid + "-value", text: value }), sub ? h("span", { class: "statsub", text: sub }) : null); }

/** One stacked bar per day: Active (green) with Break (grey, not counted) above it. Idle and Flagged are in the legend but have no data to draw yet. */
export function workingHoursChart(days, today) {
  const W = 1000, H = 222, L = 38, R = 8, T = 22, B = 36, pw = W - L - R, ph = H - T - B;
  const s = (tag, attrs = {}, ...kids) => { const e = document.createElementNS(NS, tag); for (const [k, v] of Object.entries(attrs)) e.setAttribute(k, String(v)); for (const c of kids) if (c != null) e.append(c); return e; };
  const txt = (x, y, anchor, str, size = 11, fill = "#9a9a95", weight = "400") => s("text", { x, y, "text-anchor": anchor, "font-size": size, fill, "font-weight": weight }, document.createTextNode(str));
  const maxH = Math.max(8, Math.ceil(Math.max(...days.map((d) => (d.work + d.brk) / 3600000), 0) / 2) * 2), y = (v) => T + ph - (v / maxH) * ph;
  const svg = s("svg", { viewBox: `0 0 ${W} ${H}`, width: "100%", class: "chart whchart", role: "img", "data-testid": "hours-chart", "aria-label": "Your tracked hours per day. The same numbers are in the table below the chart." });
  for (let v = 0; v <= maxH; v += 2) svg.append(s("line", { x1: L, y1: y(v), x2: W - R, y2: y(v), stroke: "#e8e9e4" }), txt(L - 8, y(v) + 4, "end", v + "h", 11, "#9a9a95"));
  const slot = pw / days.length, bw = Math.min(72, slot * 0.5), every = Math.ceil(days.length / 14);
  days.forEach((d, i) => {
    const cx = L + slot * i + slot / 2, wh = d.work / 3600000, bh = d.brk / 3600000;
    if (d.work > 0) svg.append(s("rect", { x: cx - bw / 2, y: y(wh), width: bw, height: y(0) - y(wh), fill: COL.active }, s("title", {}, document.createTextNode(`${d.label}: ${hm(d.work)} tracked`))));
    if (d.brk > 0) svg.append(s("rect", { x: cx - bw / 2, y: y(wh + bh), width: bw, height: y(wh) - y(wh + bh), fill: COL.brk }, s("title", {}, document.createTextNode(`${d.label}: ${hm(d.brk)} break (not counted)`))));
    const top = y((d.work + d.brk) / 3600000);
    if (d.work > 0) svg.append(txt(cx, top - 6, "middle", hm(d.work).replace(/ 0(\d)m/, " $1m").replace(" 00m", "").replace(/^0h /, ""), 12, "#1a1a1a", "600"));
    if (i % every === 0 || i === days.length - 1) svg.append(txt(cx, H - 16, "middle", d.label, 12, "#6b6b6b"));
    if (d.day === today && (i % every === 0 || i === days.length - 1)) svg.append(txt(cx, H - 3, "middle", "today · live", 10, "#23c55e", "500"));
  });
  return svg;
}

export async function dashboardPage(into, list) {
  const now = new Date(), hour = now.getHours(), today = ymd(now);
  const hello = hour < 12 ? "Good morning" : hour < 17 ? "Good afternoon" : "Good evening";
  let from = addDay(today, -5), to = today;
  const range = { from, to };
  const stats = h("div", { class: "stats six", "data-testid": "stats" }), chartCard = h("section", { class: "card panel", "data-testid": "chart-card" }), taskCard = h("section", { class: "card panel taskcard", "data-testid": "my-tasks" });
  const pulse = h("div", { class: "pulsegrid", "data-testid": "workspace-list" }), status = h("div");
  const rangePill = dateRange(from, to, (a, b) => { range.from = a; range.to = b; paintAll(); }, { max: today, testid: "dash-range" });
  const nameNode = h("h1", { "data-testid": "greeting", text: `${hello}, ${(myName(session.email) || "").split(" ")[0] || "there"}.` });
  const head = h("header", { class: "greet withrange" }, h("div", {}, h("p", { class: "date", "data-testid": "today", text: `${DAYS[now.getDay()]}, ${FULL_MONTHS[now.getMonth()]} ${ordinal(now.getDate())}` }), nameNode), rangePill);
  fill(into, head, stats, chartCard, taskCard, h("div", { class: "sectionhead" }, h("h2", { text: "Workspace pulse" }), h("a", { href: "#/workspaces", class: "viewall2", text: "View all" })), pulse, status);
  fill(stats, ...["Workspaces", "Task created", "Assigned to others", "Assigned to me", "Completed", "Tracked Hours"].map((l) => statCard(l, "–", "stat-" + l.toLowerCase().replace(/ /g, "-"))));
  fill(chartCard, loading("your hours")); fill(taskCard, loading("your tasks"));
  // The workspace cards appear at once from the list the page already has; hours, tasks and people join them when the figures arrive.
  fill(pulse, list.map((w) => h("div", { class: "card pulsecard", "data-testid": "workspace", "data-id": w.workspace_id },
    h("div", { class: "pulsehead" }, tile(w), h("div", { class: "pulsetitle" }, h("a", { class: "pulselink", href: "#/w/" + w.workspace_id, "data-testid": "ws-link", text: w.name }), h("span", { class: "rowsub", "data-testid": "role", "data-role": w.role, text: roleLabel(w.role) }), w.archived_at ? h("span", { class: "pill st-hold archived", "data-testid": "ws-archived", text: "Archived: read-only" }) : null)))));

  let world, ov;
  try { [world, ov] = await Promise.all([loadTaskWorld(), dashApi.overview(1)]); } catch (e) { fill(chartCard, problem(explain(e))); fill(taskCard); fill(stats); return; }
  const wsInfo = new Map(ov.workspaces.map((w) => [w.workspace_id, w]));
  const filters = defaultFilters(world.me); const fstate = { q: "" };
  let sheet = new Map();   // workspace id -> [{day, work, brk}] for the range
  let tracking = 0;

  const loadSheet = async () => {
    const ticket = ++tracking; const out = new Map();
    await Promise.all(world.workspaces.map(async (w) => { const info = wsInfo.get(w.workspace_id); if (!info) return; try { out.set(w.workspace_id, (await mon.timesheet(w.workspace_id, info.my_employee_id, range.from, range.to)).map((r) => ({ day: String(r.day).slice(0, 10), work: Number(r.work_ms) || 0, brk: Number(r.break_ms) || 0 }))); } catch (e) { /* a workspace that refuses adds no hours */ } }));
    if (ticket === tracking) sheet = out;
  };
  const sumWs = (id, key) => (sheet.get(id) || []).reduce((n, r) => n + r[key], 0);
  const inRange = (iso) => { if (!iso) return false; const d = ymd(new Date(iso)); return d >= range.from && d <= range.to; };

  const paintStats = () => {
    const rows = world.rows; const total = [...sheet.keys()].reduce((n, id) => n + sumWs(id, "work"), 0);
    const created = rows.filter((t) => inRange(t.created_at)).length, others = rows.filter((t) => t.open && t.mgr && !t.mine).length, mineOpen = rows.filter((t) => t.open && t.mine).length, done = rows.filter((t) => !t.open && inRange(t.completed_at)).length;
    fill(stats, statCard("Workspaces", String(world.workspaces.filter((w) => !w.archived_at).length), "stat-workspaces"), statCard("Task created", String(created), "stat-task-created"), statCard("Assigned to others", String(others), "stat-assigned-to-others"),
      statCard("Assigned to me", String(mineOpen), "stat-assigned-to-me"), statCard("Completed", String(done), "stat-completed"), statCard("Tracked Hours", hm(total).replace(/^0h /, "0h "), "stat-tracked-hours"));
  };
  const paintChart = () => {
    const days = eachDay(range.from, range.to).map((d) => { let work = 0, brk = 0; for (const rs of sheet.values()) for (const r of rs) if (r.day === d) { work += r.work; brk += r.brk; } return { day: d, label: `${dowShort(d)} ${Number(d.slice(8))}`, work, brk }; });
    const span = `Your tracked time per day · ${dayLabel(range.from)} – ${dayLabel(range.to).replace(/^[A-Za-z]+ /, "")}`.replace(/(\w+ \d+) – (\d+)$/, "$1 – $2");
    const none = days.every((d) => d.work === 0 && d.brk === 0);
    const legend = [["Active", COL.active, true], ["Flagged", COL.flagged, false], ["Idle", COL.idle, false], ["Break (not counted)", COL.brk, true]];
    const chart = workingHoursChart(days, today); if (none) chart.classList.add("is-empty");
    fill(chartCard, h("div", { class: "panelhead stackhead" }, h("div", {}, h("h2", { text: "Working hours" }), h("p", { class: "psub", text: span })),
      h("div", { class: "legend3" }, legend.map(([n, c, has]) => h("span", { class: has ? "" : "nodata", title: has ? null : "Idle and flagged time are not recorded separately yet" }, h("i", { class: "sq", style: null }), n)))),
      none ? h("div", { class: "chart-empty", "data-testid": "no-hours" }, h("span", { class: "chart-empty-icon", "aria-hidden": "true" }, icon("calendar")), h("strong", { text: "No tracked time in this period" }), h("p", { class: "hint", text: "Hours recorded by the desktop agent will appear here." })) : null,
      chart,
      h("table", { class: "visually-hidden", "data-testid": "chart-table" }, h("caption", { text: "Tracked hours per day" }), h("thead", {}, h("tr", {}, ["Day", "Tracked", "Break"].map((x) => h("th", { text: x })))), h("tbody", {}, days.map((d) => h("tr", {}, h("td", { text: d.day }), h("td", { text: hm(d.work) }), h("td", { text: hm(d.brk) }))))));
    chartCard.querySelectorAll(".legend3 .sq").forEach((el, i) => { el.style.background = legend[i][1]; });
  };
  const paintTasks = () => {
    const f = filters; f.q = fstate.q; const shown = applyFilters(world.rows, f, now).sort((a, b) => (a.deadline && b.deadline ? new Date(a.deadline) - new Date(b.deadline) : a.deadline ? -1 : b.deadline ? 1 : 0));
    const mineOnly = f.assignees.size === 1 && f.assignees.has(world.me), wsCount = new Set(shown.map((t) => t.workspace_id)).size;
    const sub = !filtersActive(f, world.me) ? `${shown.length} open task${shown.length === 1 ? "" : "s"} assigned to you across ${wsCount} workspace${wsCount === 1 ? "" : "s"} · sorted by due date` : `${shown.length} task${shown.length === 1 ? "" : "s"} match your filters · sorted by due date`;
    const search = h("div", { class: "searchbar" }, icon("search"), h("input", { type: "search", placeholder: "Search tasks", value: fstate.q, "aria-label": "Search tasks", "data-testid": "dash-search", oninput: (ev) => { fstate.q = ev.target.value; const pos = ev.target.selectionStart; paintTasks(); const n = taskCard.querySelector('[data-testid="dash-search"]'); if (n) { n.focus(); n.setSelectionRange(pos, pos); } } }));
    const fbtn = h("button", { type: "button", class: "filterbtn", "data-testid": "dash-filter", onclick: () => openFilterDrawer(world, filters, `${dayLabel(range.from)} – ${dayLabel(range.to).replace(/^[A-Za-z]+ /, "")}, ${range.to.slice(0, 4)} · ${mineOnly ? "My tasks" : "All tasks"}`, (nf) => { Object.assign(filters, nf); paintTasks(); }) }, "Filter", icon("filter"), filtersActive(f, world.me) ? h("i", { class: "reddot", "aria-label": "Filters are on" }) : null);
    const sw = toggle("Assigned to me", mineOnly, (on) => { if (on) { filters.assignees = new Set([world.me]); } else filters.assignees = new Set(); paintTasks(); }, "dash-mine");
    const err = h("div");
    fill(taskCard, h("div", { class: "panelhead stackhead" }, h("div", {}, h("h2", { text: "Tasks" }), h("p", { class: "psub", "data-testid": "tasks-sub", text: sub })), h("a", { class: "viewall2", href: "#/tasks", "data-testid": "view-all-tasks", text: "View all tasks" })),
      h("div", { class: "toolbar" }, search, sw, fbtn), err,
      shown.length ? taskTable({ world, rows: shown.slice(0, 5), columns: "dashboard", now, onStatus: () => { paintStats(); paintTasks(); }, onError: (m) => fill(err, problem(m)), onEdit: (t) => editTaskDrawer(world, t, () => reloadTasks()), onDelete: (t) => confirmDeleteTask(t, () => reloadTasks()) }) : h("p", { class: "hint pad", "data-testid": "no-tasks", text: world.rows.length ? "No task matches these filters." : "No tasks are assigned to you." }));
  };
  const paintPulse = async () => {
    const cards = await Promise.all(world.workspaces.map(async (w) => {
      const info = wsInfo.get(w.workspace_id); const admin = isAdmin(w.role); let people = [], live = null;
      try { people = await hub.people(w.workspace_id); } catch (e) { /* the avatars are optional */ }
      if (admin) { try { live = await monApi.live(w.workspace_id); } catch (e) { /* only Owners and Admins with access see it */ } }
      const rows = world.rows.filter((t) => t.workspace_id === w.workspace_id); const done = rows.filter((t) => !t.open).length;
      const next = rows.filter((t) => t.open && t.mine && t.deadline).sort((a, b) => new Date(a.deadline) - new Date(b.deadline))[0];
      const mineHours = sumWs(w.workspace_id, "work"); const online = live ? live.filter((r) => r.is_open).length : null;
      const pct = rows.length ? Math.round((done / rows.length) * 100) : 0; const bar = h("i", { class: "fill" }); bar.style.width = pct + "%"; bar.style.background = "#23c55e";
      const ppl = people.map((p) => ({ name: p.display_name || p.email.split("@")[0], key: p.email }));
      return h("div", { class: "card pulsecard", "data-testid": "workspace", "data-id": w.workspace_id },
        h("div", { class: "pulsehead" }, tile(w), h("div", { class: "pulsetitle" }, h("a", { class: "pulselink", href: "#/w/" + w.workspace_id, "data-testid": "ws-link", text: w.name }), h("span", { class: "rowsub", "data-testid": "role", "data-role": w.role, text: roleLabel(w.role) }), w.archived_at ? h("span", { class: "pill st-hold archived", "data-testid": "ws-archived", text: "Archived: read-only" }) : null), avatarStack(ppl, 3, "right")),
        h("div", { class: "pulsehours" }, h("span", { class: "statlabel", text: "Your hours" }), h("strong", { class: "statvalue md", "data-testid": "pulse-hours", text: hm(mineHours) })),
        h("div", { class: "pulsebar" }, h("div", { class: "barline" }, h("span", { class: "statlabel", text: admin ? "Workspace tasks" : "Your tasks" }), h("span", { class: "small", text: `${done} / ${rows.length} done` })), h("span", { class: "track" }, bar)),
        h("div", { class: "pulsefoot" }, h("p", {}, h("span", { class: "lbl", text: "Next due" }), next ? [h("span", { text: " " + next.title + " · " }), h("span", { class: isOverdue(next, now) ? "late" : "", text: isOverdue(next, now) ? "overdue" : dueLabel(next) })] : h("span", { class: "muted", text: " Nothing due" })),
          h("p", {}, h("span", { class: "lbl", text: "Now" }), online == null ? h("span", { class: "muted", text: " Live status is for Owners and Admins" }) : h("span", { text: online ? ` ${online} on now` : " No one on now" }))));
    }));
    fill(pulse, cards.length ? cards : h("p", { class: "hint", text: "You are not in a workspace yet." }));
  };
  const reloadTasks = async () => { try { world = Object.assign(world, await loadTaskWorld()); } catch (e) { fill(err, problem(explain(e))); } paintStats(); paintTasks(); };
  const paintAll = async () => { fill(chartCard, loading("your hours")); await loadSheet(); paintStats(); paintChart(); paintPulse(); };
  paintTasks(); await paintAll();
}
