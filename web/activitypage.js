// Activity Monitoring, laid out like the mockup: the team page (figures, Team activity, Team members) and the member page (Overview, Activity, Screenshots, Websites & Apps, System Usage).
// Everything comes from functions the database already has and already authorizes (mon_timesheet, mon_sessions, mon_session_detail, mon_activity, mon_screenshots, task_time_report):
// a person you may not monitor simply does not appear. Idle, flagged and "productive" splits are not recorded per day or per task yet, so they are shown as "–", never estimated.
import { hub, wsapi, mon, tasks, fetchEvidenceImage } from "./api.js";
import { h, explain, problem, loading, roleLabel, isAdmin, localToInstant, fmtClock, fmtDur, localDay, VIEW_TZ, VIEW_LABEL } from "./ui.js";
import { icon, tile } from "./shell.js";
import { modal, fill, dateRange, ymd, addDay, eachDay, dayLabel, dowShort, dowLong, hm, hmShort, avatar, avatarStack, withTip, pager, drawer, checkRow } from "./kit.js";
import { telemetrySection } from "./telemetry.js";

const NS = "http://www.w3.org/2000/svg";
const COL = { active: "#22c55e", flagged: "#ef4444", idle: "#f59e0b", brk: "#d6d3cd" };
const nameOf = (p) => p.display_name || String(p.email).split("@")[0].replace(/[._-]+/g, " ").replace(/\b\w/g, (c) => c.toUpperCase());
const legend4 = (full) => { const items = [["Active", COL.active, true], ["Flagged (counted)", COL.flagged, false], ["Idle", COL.idle, false], ["Break (not counted)", COL.brk, true]]; const box = h("div", { class: "legend3" }, items.map(([n, , has]) => h("span", { class: has ? "" : "nodata", title: has ? null : "Not recorded separately yet" }, h("i", { class: "sq" }), n))); box.querySelectorAll(".sq").forEach((el, i) => { el.style.background = items[i][1]; }); if (full) box.append(h("span", {}, h("i", { class: "sq hollow" }), "Not tracking (clocked out)"), h("span", {}, h("i", { class: "tick" }), "Clock in"), h("span", {}, h("i", { class: "tick" }), "Clock out")); return box; };
const rangeText = (a, b) => `${dayLabel(a)} – ${a.slice(0, 7) === b.slice(0, 7) ? Number(b.slice(8)) : dayLabel(b)}`;
const toInstant = (day, tz, end) => localToInstant(`${day}T${end ? "23:59" : "00:00"}`, tz);

// ------------------------------------------------------------------ team data
async function loadTeam(range) {
  const wss = await hub.workspaces(); const people = new Map(); const taskIndex = [];
  await Promise.all(wss.map(async (w) => {
    let ctx, perms, members = [];
    try { ctx = await mon.context(w.workspace_id); perms = await wsapi.permissions(w.workspace_id); members = await hub.people(w.workspace_id); } catch (e) { return; }
    const watch = ctx.is_manager && perms.can_monitor; const list = watch ? members : members.filter((m) => m.is_me);
    let report = []; try { report = await tasks.report(w.workspace_id, { from: toInstant(range.from, ctx.timezone), to: toInstant(range.to, ctx.timezone, true) }); } catch (e) { /* no task time for this workspace */ }
    if (!watch) for (const m of members.filter((x) => !x.is_me)) { const p = people.get(m.email) || { email: m.email, name: nameOf(m), isMe: false, locked: true, workspaces: [], work: 0, brk: 0, tasks: new Map(), emp: new Map() }; if (!p.workspaces.some((x) => x.w.workspace_id === w.workspace_id)) p.workspaces.push({ w, role: w.role, tz: ctx.timezone }); people.set(m.email, p); }
    await Promise.all(list.map(async (m) => {
      let rows = []; try { rows = await mon.timesheet(w.workspace_id, m.employee_id, range.from, range.to); } catch (e) { return; }
      const p = people.get(m.email) || { email: m.email, name: nameOf(m), isMe: !!m.is_me, workspaces: [], work: 0, brk: 0, tasks: new Map(), emp: new Map() }; p.locked = false;
      if (!p.workspaces.some((x) => x.w.workspace_id === w.workspace_id)) p.workspaces.push({ w, role: w.role, tz: ctx.timezone }); p.emp.set(w.workspace_id, m.employee_id);
      for (const r of rows) { p.work += Number(r.work_ms) || 0; p.brk += Number(r.break_ms) || 0; }
      for (const r of report) if (r.employee_id === m.employee_id && Number(r.total_ms) > 0) { const cur = p.tasks.get(r.task_id) || { id: r.task_id, title: r.title, ws: w, ms: 0 }; cur.ms += Number(r.total_ms); p.tasks.set(r.task_id, cur); taskIndex.push({ id: r.task_id, title: r.title, ws: w }); }
      people.set(m.email, p);
    }));
  }));
  return { wss, people: [...people.values()] };
}

function teamBars(rows, maxMs) {
  const W = 760, rowH = 34, L = 150, T = 6, B = 26, H = T + rows.length * rowH + B, pw = W - L - 150;
  const s = (tag, attrs = {}, ...kids) => { const e = document.createElementNS(NS, tag); for (const [k, v] of Object.entries(attrs)) e.setAttribute(k, String(v)); for (const c of kids) if (c != null) e.append(c); return e; };
  const t = (x, y, a, str, size = 12, fillc = "#55554f", wt = "400") => s("text", { x, y, "text-anchor": a, "font-size": size, fill: fillc, "font-weight": wt }, document.createTextNode(str));
  const top = Math.max(8, Math.ceil(maxMs / 3600000 / 8) * 8), x = (ms) => L + (ms / 3600000 / top) * pw;
  const svg = s("svg", { viewBox: `0 0 ${W} ${H}`, width: "100%", class: "chart", role: "img", "data-testid": "team-chart", "aria-label": "Tracked time per member" });
  for (let v = 0; v <= top; v += top / 4) svg.append(s("line", { x1: L + (v / top) * pw, y1: T, x2: L + (v / top) * pw, y2: H - B, stroke: "#eeece7" }), t(L + (v / top) * pw, H - 8, "middle", v + "h", 11, "#8a8a85"));
  rows.forEach((r, i) => {
    const y = T + i * rowH + 6;
    if (r.locked) { svg.append(t(L - 12, y + 14, "end", r.name.length > 18 ? r.name.slice(0, 17) + "…" : r.name, 12, "#55554f"), s("rect", { x: L, y, width: W - 150 - L, height: 18, rx: 4, fill: "#f6f8f1", stroke: "#cfd6c4", "stroke-dasharray": "3 3" }), t(L + 12, y + 13, "start", "Only visible to Owners and Admins", 11, "#8b8b86"), t(W - 8, y + 14, "end", "—", 12, "#8b8b86")); return; }
    svg.append(t(L - 12, y + 14, "end", r.name.length > 18 ? r.name.slice(0, 17) + "…" : r.name, 12, "#1a1a1a"), s("rect", { x: L, y, width: Math.max(0, x(r.work) - L), height: 18, rx: 3, fill: COL.active }, s("title", {}, document.createTextNode(`${r.name}: ${hm(r.work)} tracked`))));
    if (r.brk > 0) svg.append(s("rect", { x: x(r.work), y, width: Math.max(0, x(r.brk) - L), height: 18, rx: 3, fill: COL.brk }, s("title", {}, document.createTextNode(`${r.name}: ${hm(r.brk)} break (not counted)`))));
    svg.append(t(W - 8, y + 14, "end", hmShort(r.work), 12, "#1a1a1a", "500"));
  });
  return svg;
}

export async function activityPage(into) {
  const today = ymd(new Date()); const range = { from: addDay(today, -5), to: today };
  const state = { q: "", sort: "tracked", page: 0, size: 10, ws: null, task: null, people: new Set() };
  const cards = h("div", { class: "stats three", "data-testid": "stats" }), chart = h("section", { class: "card panel", "data-testid": "team-activity" }), tbl = h("section", { class: "card panel", "data-testid": "team-members" }), note = h("div");
  let data = { wss: [], people: [] }; let ticket = 0;
  const search = h("div", { class: "searchbar wide" }, icon("search"), h("input", { type: "search", placeholder: "Search members or tasks", "aria-label": "Search members or tasks", "data-testid": "act-search", oninput: (ev) => { state.q = ev.target.value; state.page = 0; const pos = ev.target.selectionStart; paint(); const n = search.querySelector("input"); n.focus(); n.setSelectionRange(pos, pos); } }));
  const rangePill = dateRange(range.from, range.to, (a, b) => { range.from = a; range.to = b; load(); }, { max: today, testid: "act-range" });
  const fbtn = h("button", { type: "button", class: "filterbtn", "data-testid": "act-filter", onclick: openFilter }, "Filter", icon("filter"));
  fill(into, h("div", { class: "pagehead" }, h("h1", { text: "Activity Monitoring" })), h("div", { class: "toolbar spread" }, search, rangePill, fbtn), note, cards, chart, tbl);

  function openFilter() {
    const draft = { ws: state.ws ? new Set(state.ws) : null, task: state.task, people: new Set(state.people) }; const body = h("div", { class: "fbody" });
    const allTasks = new Map(); for (const p of data.people) for (const t of p.tasks.values()) allTasks.set(t.id, t);
    const draw = () => fill(body,
      h("section", { class: "fsec" }, h("div", { class: "fsechead" }, h("h3", { text: "Workspace" })), data.wss.map((w) => checkRow({ checked: !draft.ws || draft.ws.has(w.workspace_id), label: h("span", { class: "wslabel" }, tile(w, "tile xs sq"), h("span", { text: w.name }), h("span", { class: "rolechip", text: roleLabel(w.role) })), count: data.people.filter((p) => p.emp.has(w.workspace_id)).length, testid: "act-filter-ws",
        onchange: (on) => { const s = draft.ws ? new Set(draft.ws) : new Set(data.wss.map((x) => x.workspace_id)); if (on) s.add(w.workspace_id); else s.delete(w.workspace_id); draft.ws = s.size === data.wss.length ? null : s; draw(); } }))),
      h("section", { class: "fsec" }, h("div", { class: "fsechead" }, h("h3", { text: "Task" }), h("button", { type: "button", class: "textbtn", onclick: () => { draft.task = null; draw(); }, text: "All" })),
        [...allTasks.values()].map((t) => h("label", { class: "chk radio" }, (() => { const i = h("input", { type: "radio", name: "acttask", onchange: () => { draft.task = t.id; draw(); } }); i.checked = draft.task === t.id; return i; })(), h("span", { class: "chkbody" }, t.title, h("span", { class: "hint", text: "  " + t.ws.name })))), allTasks.size ? null : h("p", { class: "hint", text: "No task has tracked time in this period." })),
      h("section", { class: "fsec" }, h("div", { class: "fsechead" }, h("h3", { text: "People" }), h("button", { type: "button", class: "textbtn", onclick: () => { draft.people.clear(); draw(); }, text: "All" })),
        data.people.map((p) => checkRow({ checked: draft.people.size === 0 || draft.people.has(p.email), label: h("span", { class: "wslabel" }, avatar({ name: p.name, key: p.email }, "sm"), h("span", { text: p.name + (p.isMe ? " (you)" : "") })), onchange: (on) => { if (draft.people.size === 0) for (const x of data.people) draft.people.add(x.email); if (on) draft.people.add(p.email); else draft.people.delete(p.email); if (draft.people.size === data.people.length) draft.people.clear(); draw(); } }))));
    draw();
    const d = drawer("Filter activity", "In Collaborator workspaces you only see your own time", body, [h("button", { type: "button", class: "ghostbtn", onclick: () => { state.ws = null; state.task = null; state.people = new Set(); d.close(); paint(); }, text: "Reset" }), h("button", { type: "button", class: "primary wide", "data-testid": "act-filter-apply", onclick: () => { state.ws = draft.ws; state.task = draft.task; state.people = draft.people; state.page = 0; d.close(); paint(); }, text: "Apply" })]);
  }
  const visible = () => {
    const q = state.q.trim().toLowerCase();
    return data.people.filter((p) => (state.people.size === 0 || state.people.has(p.email)) && (!state.ws || p.workspaces.some((x) => state.ws.has(x.w.workspace_id))) && (!state.task || p.tasks.has(state.task))
      && (!q || p.name.toLowerCase().includes(q) || p.email.toLowerCase().includes(q) || [...p.tasks.values()].some((t) => t.title.toLowerCase().includes(q))));
  };
  function paint() {
    const rows = visible(); const total = rows.reduce((n, p) => n + p.work, 0), brk = rows.reduce((n, p) => n + p.brk, 0); const collabIn = data.wss.filter((w) => !isAdmin(w.role)); const onlyOwn = collabIn.length === data.wss.length && data.wss.length > 0;
    const taskSet = new Map(); for (const p of rows) for (const t of p.tasks.values()) taskSet.set(t.id, (taskSet.get(t.id) || 0) + 1); const shared = [...taskSet.values()].filter((n) => n > 1).length;
    const seg = (frac, col) => { const i = h("i", { class: "seg" }); i.style.width = Math.round(frac * 100) + "%"; i.style.background = col; return i; };
    fill(note, collabIn.length ? h("div", { class: "collabbanner", "data-testid": "collab-banner" }, h("span", { class: "lockbadge" }, icon("lock")), h("div", {}, h("strong", { text: `You're a Collaborator in ${collabIn.map((w) => w.name).join(", ")}` }), h("p", { text: "You can see your own activity here. Other members' time, screenshots and status are only visible to Owners and Admins." }))) : null);
    fill(cards, h("div", { class: "stat flat", "data-testid": "stat-tracked" }, h("span", { class: "statlabel", text: "Total Tracked Hours" }), h("strong", { class: "statvalue", "data-testid": "stat-tracked-value", text: hm(total) }),
        h("span", { class: "stackbar" }, seg(total ? 1 : 0, COL.active)), h("span", { class: "statsub", text: brk ? `${hm(brk)} break, not counted` : "No break recorded" })),
      h("div", { class: "stat flat", "data-testid": "stat-tasks" }, h("span", { class: "statlabel", text: "Tasks Worked On" }), h("strong", { class: "statvalue", "data-testid": "stat-tasks-value", text: String(taskSet.size) }), h("span", { class: "statsub", text: shared ? `${shared} shared task${shared === 1 ? "" : "s"}, counted once` : "Each task counted once" })),
      h("div", { class: "stat flat", "data-testid": "stat-flagged" }, h("span", { class: "statlabel", text: "Flagged Time" }), h("strong", { class: "statvalue", text: "–" }), h("span", { class: "statsub", text: "Not recorded separately yet" })));
    const sorted = rows.slice().sort((a, b) => (a.locked ? 1 : 0) - (b.locked ? 1 : 0) || (state.sort === "name" ? a.name.localeCompare(b.name) : state.sort === "tasks" ? b.tasks.size - a.tasks.size : b.work - a.work));
    fill(chart, h("div", { class: "panelhead stackhead" }, h("div", {}, h("h2", { text: "Team activity" }), h("p", { class: "psub", text: `${onlyOwn ? data.wss.map((w) => w.name).join(", ") + " · " : ""}Tracked time per member · ${rangeText(range.from, range.to)}${onlyOwn ? " · your time only" : ""}` })), legend4()),
      sorted.length ? teamBars(sorted, Math.max(...sorted.map((p) => p.work + p.brk), 1)) : h("p", { class: "hint pad", "data-testid": "no-activity", text: "No one has tracked time in this period." }));
    const slice = sorted.slice(state.page * state.size, state.page * state.size + state.size);
    const sortSel = h("select", { class: "pillsel", "aria-label": "Sort members", "data-testid": "act-sort", onchange: (ev) => { state.sort = ev.target.value; paint(); } }, [["tracked", "Sort: Tracked, high to low"], ["tasks", "Sort: Tasks, most first"], ["name", "Sort: Name"]].map(([v, t]) => h("option", { value: v, text: t, selected: v === state.sort })));
    fill(tbl, h("div", { class: "panelhead" }, h("h2", { text: "Team members" }), sortSel),
      slice.length ? h("div", { class: "scroll" }, h("table", { class: "tt members", "data-testid": "act-members" }, h("thead", {}, h("tr", {}, ["Member", "Workspaces", "Tasks", "Tracked", ""].map((x) => h("th", { scope: "col", text: x })))),
        h("tbody", {}, slice.map((p) => h("tr", { "data-testid": p.locked ? "act-member-locked" : "act-member", "data-email": p.email, class: p.locked ? "lockedrow" : "" },
          h("td", {}, h("div", { class: "memcell" }, avatar({ name: p.name, key: p.email }), h("div", {}, (p.locked ? h("span", { class: "ttl", text: p.name }) : h("a", { class: "ttl", href: "#/activity/m/" + encodeURIComponent(p.email), text: p.name + (p.isMe ? " (you)" : "") })), h("div", { class: "memsub", text: p.email })))),
          h("td", {}, withTip(h("span", { class: "wscell" }, h("span", { class: "tilestack" }, p.workspaces.slice(0, 2).map((x) => tile(x.w))), h("span", { class: "wscount" }, h("strong", { text: `${p.workspaces.length} workspace${p.workspaces.length === 1 ? "" : "s"}` }), h("span", { class: "memsub", text: p.workspaces[0].w.name + (p.workspaces.length > 1 ? ` + ${p.workspaces.length - 1} more` : "") }))),
            h("div", { class: "tipcard" }, h("p", { class: "tiphead", text: `${p.workspaces.length} workspace${p.workspaces.length === 1 ? "" : "s"} · your role` }), p.workspaces.map((x) => h("p", { class: "tiprow split" }, tile(x.w, "tile xs sq"), h("span", { text: x.w.name }), h("span", { class: "tipdim", text: roleLabel(x.role) })))))),
          h("td", {}, p.locked ? h("span", { class: "muted", text: "—" }) : withTip(h("strong", { text: String(p.tasks.size) }), h("div", { class: "tipcard" }, h("p", { class: "tiphead", text: `${p.tasks.size} task${p.tasks.size === 1 ? "" : "s"} · ${rangeText(range.from, range.to)}` }), [...p.tasks.values()].map((t) => h("p", { class: "tiprow split" }, h("span", { text: t.title }), h("span", { class: "tipdim", text: hmShort(t.ms) }))), h("p", { class: "tiprow split total" }, h("span", { text: "Total tracked" }), h("span", { text: hm(p.work) }))))),
          h("td", { class: "tnum", "data-testid": "act-tracked", text: p.locked ? "—" : hm(p.work) }), h("td", { class: "tact" }, p.locked ? h("button", { type: "button", class: "ghostbtn", disabled: true, title: "Only Owners and Admins can open other members' activity" }, "View details") : h("a", { class: "ghostbtn", href: "#/activity/m/" + encodeURIComponent(p.email), "data-testid": "view-details" }, "View details", icon("right")))))))) : h("p", { class: "hint pad", "data-testid": "no-members", text: "No member matches." }),
      pager({ total: sorted.length, page: state.page, size: state.size, noun: "members", onpage: (n) => { state.page = n; paint(); }, onsize: (n) => { state.size = n; state.page = 0; paint(); } }));
  }
  async function load() {
    const mine = ++ticket; fill(note); fill(chart, loading("team activity")); fill(tbl); fill(cards);
    try { const d = await loadTeam(range); if (mine !== ticket) return; data = d; if (!d.wss.some((w) => isAdmin(w.role))) fill(note, h("p", { class: "hint", text: "In Collaborator workspaces you only see your own time." })); paint(); }
    catch (e) { fill(chart, problem(explain(e))); }
  }
  await load();
}

// ------------------------------------------------------------------ member page
const SEG_COL = { work: COL.active, break: COL.brk };
const pctOf = (day, tz, lo, hi, iso) => { const t0 = new Date(localToInstant(`${day}T00:00`, tz)).getTime() + lo * 3600000; return Math.min(100, Math.max(0, ((new Date(iso).getTime() - t0) / ((hi - lo) * 3600000)) * 100)); };
function timelineRow(day, tz, sessions, lo, hi) {
  const W = 1000, T = 6, bar = 22;
  const s = (tag, attrs = {}, ...kids) => { const e = document.createElementNS(NS, tag); for (const [k, v] of Object.entries(attrs)) e.setAttribute(k, String(v)); for (const c of kids) if (c != null) e.append(c); return e; };
  const x = (iso) => (pctOf(day, tz, lo, hi, iso) / 100) * W;
  const svg = s("svg", { viewBox: `0 0 ${W} ${T * 2 + bar}`, width: "100%", preserveAspectRatio: "none", class: "chart tline", role: "img", "aria-label": `Activity on ${day}`, "data-testid": "timeline-row" });
  svg.append(s("rect", { x: 0, y: T, width: W, height: bar, rx: 4, fill: "#f4f2ee" }));
  let prevEnd = null;
  for (const se of sessions) {
    for (const g of se.segments) { if (g.kind !== "work" && g.kind !== "break") continue; const a = x(g.start), b = x(g.end); if (b <= a) continue; svg.append(s("rect", { x: a, y: T, width: Math.max(1, b - a), height: bar, fill: SEG_COL[g.kind] }, s("title", {}, document.createTextNode(`${g.kind === "work" ? "Tracked" : "Break (not counted)"} ${fmtClock(g.start, tz)}–${fmtClock(g.end, tz)}`)))); }
    prevEnd = se.clock_out_at || se.clock_in_at;
  }
  return svg;
}
/** "Off 45m" labels sit in the gaps between sessions of the same day (only gaps under 8 hours are a pause; longer ones are simply not working). */
function gapLabels(day, tz, sessions, lo, hi) {
  const out = []; for (let i = 1; i < sessions.length; i++) { const a = sessions[i - 1].clock_out_at, b = sessions[i].clock_in_at; if (!a || new Date(b) <= new Date(a)) continue; const ms = new Date(b) - new Date(a); if (ms > 8 * 3600000) continue; const l = pctOf(day, tz, lo, hi, a), r = pctOf(day, tz, lo, hi, b); const el = h("span", { class: "offgap", text: `Off ${hmShort(ms)}` }); el.style.left = l + "%"; el.style.width = Math.max(0, r - l) + "%"; out.push(el); } return out;
}

export async function memberPage(into, email) {
  fill(into, loading("member"));
  const today = ymd(new Date()); const range = { from: addDay(today, -5), to: today }; let tab = "overview";
  const wss = await hub.workspaces();
  const found = []; // [{w, ctx, person}]
  await Promise.all(wss.map(async (w) => { try { const ctx = await mon.context(w.workspace_id); const ppl = await hub.people(w.workspace_id); const p = ppl.find((x) => x.email === email); if (p) found.push({ w, ctx, p }); } catch (e) { /* not visible */ } }));
  if (!found.length) { fill(into, h("p", { class: "crumbs" }, h("a", { href: "#/activity", text: "Activity Monitoring" })), problem("That person is not visible to you.")); return; }
  const person = found[0].p, name = nameOf(person); const body = h("div"), tabs = h("nav", { class: "tabs3", role: "tablist" }), cache = { key: "", data: null };
  const rangePill = dateRange(range.from, range.to, (a, b) => { range.from = a; range.to = b; cache.key = ""; paint(); }, { max: today, testid: "mem-range" });
  fill(into, h("p", { class: "crumbs back" }, h("a", { href: "#/activity" }, icon("left"), "Back")), h("div", { class: "pagehead" }, h("div", { class: "memhead" }, avatar({ name, key: email }, "lg"), h("div", {}, h("h1", { "data-testid": "member-name", text: name }), h("p", { class: "memsub", text: email }))), rangePill), tabs, body);
  const TABS = [["overview", "Overview"], ["activity", "Activity"], ["screenshots", "Screenshots"], ["apps", "Websites & Apps"], ["system", "System Usage"]];
  const drawTabs = () => fill(tabs, TABS.map(([k, l]) => h("button", { type: "button", role: "tab", class: "tab3" + (tab === k ? " on" : ""), "aria-selected": String(tab === k), "data-testid": "mtab-" + k, onclick: () => { tab = k; paint(); } }, l)));

  async function loadData() {
    const key = range.from + range.to; if (cache.key === key) return cache.data;
    const sessions = [];
    await Promise.all(found.map(async ({ w, ctx, p }) => {
      let list = []; try { list = await mon.sessions(w.workspace_id, p.employee_id, { from: range.from, to: range.to, limit: 40 }); } catch (e) { return; }
      await Promise.all(list.map(async (s) => { try { const d = await mon.session(s.session_id); sessions.push({ ...s, w, tz: VIEW_TZ, segments: d.segments || [], totals: d.totals, events: d.events || [] }); } catch (e) { sessions.push({ ...s, w, tz: VIEW_TZ, segments: [], totals: null, events: [] }); } }));
    }));
    sessions.sort((a, b) => new Date(a.clock_in_at) - new Date(b.clock_in_at));
    let sheet = []; await Promise.all(found.map(async ({ w, p }) => { try { for (const r of await mon.timesheet(w.workspace_id, p.employee_id, range.from, range.to)) sheet.push({ ws: w, day: String(r.day).slice(0, 10), work: Number(r.work_ms) || 0, brk: Number(r.break_ms) || 0 }); } catch (e) { /* none */ } }));
    const report = []; await Promise.all(found.map(async ({ w, ctx, p }) => { try { for (const r of await tasks.report(w.workspace_id, { employee: p.employee_id, from: toInstant(range.from, ctx.timezone), to: toInstant(range.to, ctx.timezone, true) })) report.push({ ...r, ws: w, mgr: isAdmin(w.role) }); } catch (e) { /* none */ } }));
    cache.key = key; cache.data = { sessions, sheet, report }; return cache.data;
  }
  async function paint() {
    drawTabs(); fill(body, loading(tab === "overview" ? "overview" : "this tab")); let d; try { d = await loadData(); } catch (e) { fill(body, problem(explain(e))); return; }
    const work = d.sheet.reduce((n, r) => n + r.work, 0), brk = d.sheet.reduce((n, r) => n + r.brk, 0);
    if (tab === "overview") return fill(body, overview(d, work, brk));
    if (tab === "activity") return fill(body, activityTab(d));
    if (tab === "screenshots") return screenshotsTab(d);
    if (tab === "apps") return appsTab(d);
    return systemTab(d);
  }
  function overview(d, work, brk) {
    const rtxt = rangeText(range.from, range.to); const card = (label, value, sub, testid, extra) => h("div", { class: "stat flat tall", "data-testid": testid || null }, h("div", { class: "statline" }, h("span", { class: "statlabel", text: label }), h("span", { class: "statdate", text: rtxt })), h("strong", { class: "statvalue", "data-testid": testid ? testid + "-value" : null, text: value }), extra || null, h("span", { class: "statsub", text: sub }));
    const bar = h("span", { class: "stackbar" }, (() => { const i = h("i", { class: "seg" }); i.style.width = work ? "100%" : "0%"; i.style.background = COL.active; return i; })());
    const cards = h("div", { class: "stats three" }, card("Total Tracked Hours", hm(work), "Idle and flagged time are not recorded separately yet", "mstat-tracked", bar), card("Break Time", hm(brk), "Not counted in tracked hours"), card("Flagged Time", "–", "Not recorded separately yet"));
    return [cards, activityCard(d, work, brk), workspacesCard(d)];
  }
  function dayGroups(d) { const by = new Map(); for (const s of d.sessions) { const day = localDay(s.clock_in_at, s.tz); if (!by.has(day)) by.set(day, []); by.get(day).push(s); } return by; }
  function activityCard(d, work, brk) {
    const by = dayGroups(d); const days = eachDay(range.from, range.to).filter((x) => by.has(x));
    let lo = 24, hi = 0; for (const s of d.sessions) { const a = Number(fmtClock(s.clock_in_at, s.tz).slice(0, 2)), b = Number((s.clock_out_at ? fmtClock(s.clock_out_at, s.tz) : "18:00").slice(0, 2)) + 1; lo = Math.min(lo, a); hi = Math.max(hi, b); } if (lo > hi) { lo = 8; hi = 18; } lo = Math.max(0, lo - 1); hi = Math.min(24, Math.max(hi + 1, lo + 8));
    const axis = h("div", { class: "axisrow" }, h("div", { class: "tllabel" }), h("div", { class: "axis" }, Array.from({ length: hi - lo + 1 }, (_, i) => h("span", { text: String(lo + i).padStart(2, "0") + ":00" }))));
    const rows = days.map((day) => { const ss = by.get(day).slice().sort((x, y) => new Date(x.clock_in_at) - new Date(y.clock_in_at)); const tz = ss[0].tz; const firstIn = ss.reduce((m, x) => (new Date(x.clock_in_at) < new Date(m) ? x.clock_in_at : m), ss[0].clock_in_at); const open = ss.some((x) => !x.clock_out_at); const lastOut = ss.reduce((m, x) => (x.clock_out_at && (!m || new Date(x.clock_out_at) > new Date(m)) ? x.clock_out_at : m), null);
      const pin = h("span", { class: "pillin", text: `In ${fmtClock(firstIn, tz)}` }); pin.style.left = pctOf(day, tz, lo, hi, firstIn) + "%";
      const pout = h("span", { class: "pillout" + (open ? " live" : ""), text: open ? "Live" : `Out ${fmtClock(lastOut, tz)}` }); pout.style.left = pctOf(day, tz, lo, hi, open ? new Date().toISOString() : lastOut) + "%";
      return h("div", { class: "tlrow", "data-testid": "tl-day", "data-day": day }, h("div", { class: "tllabel" }, h("strong", { text: `${dowShort(day)}, ${dayLabel(day)}` }), h("span", { class: "memsub", text: hmShort(ss.reduce((n, x) => n + (Number(x.work_ms) || 0), 0)) })),
        h("div", { class: "tlbar" }, timelineRow(day, tz, ss, lo, hi), pin, pout, gapLabels(day, tz, ss, lo, hi))); });
    let gaps = 0; for (const day of days) { const ss = by.get(day).slice().sort((x, y) => new Date(x.clock_in_at) - new Date(y.clock_in_at)); for (let i = 1; i < ss.length; i++) { const a = ss[i - 1].clock_out_at, c = ss[i].clock_in_at; if (a && new Date(c) > new Date(a) && new Date(c) - new Date(a) <= 8 * 3600000) gaps += new Date(c) - new Date(a); } }
    const totals = [["Tracked", hm(work), "Active + idle"], ["Active", "–", "Not recorded separately yet"], ["Idle", "–", "Not recorded separately yet"], ["Break", hm(brk), "Not counted"], ["Flagged", "–", "Not recorded separately yet"], ["Not tracking", hm(gaps), "Gaps between start and stop"]];
    return h("section", { class: "card panel", "data-testid": "activity-card" }, h("div", { class: "panelhead stackhead" }, h("div", {}, h("h2", { text: "Activity" }), h("p", { class: "psub", text: `${rangeText(range.from, range.to)} · one row per day · hover a block for the exact times · times in ${VIEW_LABEL}` })), h("span", { class: "visually-hidden" })),
      h("div", { class: "legendrow" }, legend4(true)), rows.length ? [axis, rows] : h("p", { class: "hint pad", "data-testid": "no-sessions", text: "No sessions in this period." }),
      h("p", { class: "psub", text: `Totals for ${rangeText(range.from, range.to)}` }), h("div", { class: "totalsrow" }, totals.map(([l, v, s]) => h("div", {}, h("span", { class: "statlabel", text: l }), h("strong", { text: v }), h("span", { class: "statsub", text: s })))));
  }
  function workspacesCard(d) {
    const by = dayGroups(d); const days = [...by.keys()].sort().reverse();
    const taskRows = d.report.filter((r) => Number(r.total_ms) > 0);
    const wsDay = days.map((day) => { const ss = by.get(day); const perWs = new Map(); for (const s of ss) { const e = perWs.get(s.w.workspace_id) || { w: s.w, n: 0, work: 0, brk: 0 }; e.n++; e.work += Number(s.work_ms) || 0; e.brk += Number(s.break_ms) || 0; perWs.set(s.w.workspace_id, e); }
      const rowsFor = []; return [h("tr", { class: "dayrow", "data-testid": "day-row", "data-day": day, "data-open": "true", onclick: (ev) => { const tr = ev.currentTarget; const open = tr.dataset.open !== "true"; tr.dataset.open = String(open); let n = tr.nextElementSibling; while (n && n.classList.contains("dayws")) { n.hidden = !open; n = n.nextElementSibling; } } }, h("td", { colspan: "5" }, h("span", { class: "chevtoggle" }, icon("chevron")), h("strong", { text: `${dowShort(day)}, ${dayLabel(day)}` }), h("span", { class: "memsub", text: `  ${perWs.size} workspace${perWs.size === 1 ? "" : "s"}` }))),
        ...[...perWs.values()].map((e) => h("tr", { class: "dayws", "data-testid": "day-ws" }, h("td", {}, h("span", { class: "wsnm" }, tile(e.w, "tile xs sq"), e.w.name)), h("td", { class: "tnum", text: String(e.n) }), h("td", { class: "tnum", text: hm(e.work) }), h("td", { class: "tnum", text: hm(e.brk) }), h("td", { class: "muted", text: "– · – · –" })))]; }).flat();
    const nWs = new Set(d.sessions.map((x) => x.w.workspace_id)).size, nTasks = new Set(taskRows.map((r) => r.task_id)).size; let allOpen = true;
    const toggleAll = h("button", { type: "button", class: "ghostbtn sm", "data-testid": "collapse-all", onclick: () => { allOpen = !allOpen; for (const tr of document.querySelectorAll('[data-testid="ws-tasks"] tr[data-day]')) tr.dataset.open = String(allOpen); for (const tr of document.querySelectorAll('[data-testid="ws-tasks"] tr.dayws')) tr.hidden = !allOpen; toggleAll.textContent = allOpen ? "Collapse all" : "Expand all"; }, text: "Collapse all" });
    return h("section", { class: "card panel", "data-testid": "ws-tasks" }, h("div", { class: "panelhead stackhead" }, h("div", {}, h("div", { class: "titlebadges" }, h("h2", { text: "Workspaces & tasks" }), h("span", { class: "metabadge", text: `${days.length} day${days.length === 1 ? "" : "s"} · ${nWs} workspace${nWs === 1 ? "" : "s"} · ${nTasks} task${nTasks === 1 ? "" : "s"}` })), h("p", { class: "psub", text: `${rangeText(range.from, range.to)} · day by day · time recorded against tasks is shown for the whole period below` })), toggleAll),
      days.length ? h("div", { class: "scroll" }, h("table", { class: "tt" }, h("thead", {}, h("tr", {}, ["Day / workspace / task", "Sessions", "Tracked", "Break", "Active · Idle · Flagged"].map((x) => h("th", { text: x })))), h("tbody", {}, wsDay))) : h("p", { class: "hint pad", text: "No sessions in this period." }),
      h("h3", { class: "subhead", text: "Time by task (whole period)" }), taskRows.length ? h("div", { class: "scroll" }, h("table", { class: "tt", "data-testid": "task-time" }, h("thead", {}, h("tr", {}, ["Task", "Workspace", "Tracked"].map((x) => h("th", { text: x })))), h("tbody", {}, taskRows.map((r) => h("tr", {}, h("td", {}, h("a", { class: "ttl", href: `#/w/${r.ws.workspace_id}/t/${r.task_id}`, text: r.title })), h("td", { text: r.ws.name }), h("td", { class: "tnum", text: hm(Number(r.total_ms)) })))))) : h("p", { class: "hint", text: "No time was recorded against a task in this period. Time per day and task is not available yet." }));
  }
  function activityTab(d) { return h("section", { class: "card panel" }, h("div", { class: "panelhead" }, h("h2", { text: "Sessions" })), d.sessions.length ? h("div", { class: "scroll" }, h("table", { class: "tt", "data-testid": "sessions-table" }, h("thead", {}, h("tr", {}, ["Date", "Workspace", "In", "Out", "Tracked", "Break", ""].map((x) => h("th", { text: x })))),
    h("tbody", {}, d.sessions.slice().reverse().map((s) => h("tr", { "data-testid": "session-row" }, h("td", { text: dayLabel(localDay(s.clock_in_at, s.tz)) }), h("td", { text: s.w.name }), h("td", { text: fmtClock(s.clock_in_at, s.tz) }), h("td", { text: s.clock_out_at ? fmtClock(s.clock_out_at, s.tz) : "Live" }), h("td", { class: "tnum", text: hm(Number(s.work_ms) || 0) }), h("td", { class: "tnum", text: hm(Number(s.break_ms) || 0) }), h("td", { class: "tact" }, h("a", { class: "ghostbtn", href: `#/w/${s.w.workspace_id}/s/${s.session_id}`, text: "Details" }))))))) : h("p", { class: "hint pad", text: "No sessions in this period." })); }
  function deleteShotModal(it, img) {
    const thumb = img.querySelector("img") ? h("img", { src: img.querySelector("img").src, alt: "" }) : h("span", { class: "muted", text: "Preview not loaded" });
    const confirm = h("button", { type: "button", class: "primary", disabled: true, title: "Deleting a screenshot is not available yet", "data-testid": "shot-delete-confirm", text: "Delete screenshot" });
    const m = modal("Delete this screenshot?", null, h("div", {}, h("p", { class: "ovsub", text: "The screenshot will be permanently removed for everyone in this workspace. Tracked time stays the same — only the image is deleted." }),
      h("div", { class: "delshot" }, h("span", { class: "delthumb" }, thumb), h("div", {}, h("strong", { text: `${fmtClock(it.at, it.s.tz)} · ${dowShort(localDay(it.at, it.s.tz))}, ${dayLabel(localDay(it.at, it.s.tz))}` }), h("p", { class: "memsub", text: it.s.w.name }))),
      h("p", { class: "soonnote left", text: "Deleting screenshots is not available yet, so this button is off." })), [h("button", { type: "button", class: "ghostbtn", onclick: () => m.close(), text: "Cancel" }), confirm]);
  }
  async function screenshotsTab(d) {
    const days = new Map(); const wrap = h("div", { class: "shotdays", "data-testid": "shots" });
    fill(body, h("section", { class: "card panel" }, h("div", { class: "panelhead" }, h("h2", { text: "Screenshots" })), wrap));
    const ses = d.sessions.slice().reverse().slice(0, 20); let total = 0;
    await Promise.all(ses.map(async (s) => { try { const r = await mon.screenshots(s.session_id, { limit: 12 }); for (const it of r.items) { const day = localDay(it.at, s.tz); if (!days.has(day)) days.set(day, []); days.get(day).push({ ...it, s }); total++; } } catch (e) { /* not allowed */ } }));
    fill(wrap, [...days.keys()].sort().reverse().map((day) => { const items = days.get(day).sort((a, b) => new Date(b.at) - new Date(a.at)).slice(0, 4);
      return h("div", { class: "shotday" }, h("h3", { class: "subhead", text: `${dowShort(day)}, ${dayLabel(day)}` }), h("div", { class: "shotgrid" }, items.map((it) => { const img = h("div", { class: "shotimg" }, h("span", { class: "muted", text: "Loading…" }));
        mon.screenshotRef(it.id).then(async (ref) => { if (ref.object_present === false) return fill(img, h("span", { class: "muted", text: "Image not stored" })); fill(img, h("img", { src: await fetchEvidenceImage(ref.object_path), alt: `Screenshot at ${fmtClock(it.at, it.s.tz)}`, loading: "lazy" })); }).catch(() => fill(img, h("span", { class: "muted", text: "Image not available" })));
        return h("figure", { class: "shotcard", "data-testid": "shot" }, img, h("figcaption", {}, h("strong", { text: fmtClock(it.at, it.s.tz) }), h("span", { class: "memsub", text: ` ${it.s.w.name}` }), h("button", { type: "button", class: "iconbtn del", "aria-label": "Delete screenshot", "data-testid": "shot-delete", onclick: () => deleteShotModal(it, img) }, icon("trash")))); }))); }));
    if (!total) fill(wrap, h("p", { class: "hint pad", "data-testid": "shots-empty", text: "No screenshots in this period. That is expected when screenshots were off." }));
  }
  async function appsTab(d) {
    const wrap = h("div", { "data-testid": "apps" }); fill(body, h("section", { class: "card panel" }, h("div", { class: "panelhead" }, h("h2", { text: "Websites & apps" })), h("p", { class: "psub", text: "Top applications and sites by observed time. Categories (Productive, Neutral, Flagged) are not assigned yet." }), wrap));
    const byDay = new Map();
    await Promise.all(d.sessions.slice(-30).map(async (s) => { try { const a = await mon.activity(s.session_id); if (a.state !== "ok") return; const day = localDay(s.clock_in_at, s.tz); const m = byDay.get(day) || new Map(); for (const [kind, list] of [["App", a.apps], ["Site", a.domains]]) for (const x of list) { const key = kind + "|" + x.name; const e = m.get(key) || { name: x.name, kind, ms: 0 }; e.ms += Number(x.below_threshold_ms) + Number(x.idle_ms) + Number(x.unclassified_ms); m.set(key, e); } byDay.set(day, m); } catch (e) { /* not allowed or none */ } }));
    fill(wrap, [...byDay.keys()].sort().reverse().map((day) => { const list = [...byDay.get(day).values()].sort((a, b) => b.ms - a.ms).slice(0, 6), max = list[0] ? list[0].ms : 1;
      return h("div", { class: "appday" }, h("h3", { class: "subhead", text: `${dowShort(day)}, ${dayLabel(day)}` }), list.map((x) => { const f = h("i", { class: "fill" }); f.style.width = Math.max(2, Math.round((x.ms / max) * 100)) + "%"; f.style.background = "#9ca3af";
        return h("div", { class: "approw", "data-testid": "app-row" }, avatar({ name: x.name, key: x.name }, "sm"), h("div", { class: "appmain" }, h("div", { class: "barline" }, h("span", {}, h("strong", { text: x.name }), h("span", { class: "memsub", text: `  ${x.kind === "App" ? "Desktop app" : "Website"}` })), h("span", { class: "tnum", text: hmShort(x.ms) })), h("span", { class: "track" }, f)), h("span", { class: "cat", text: "Uncategorized" })); })); }));
    if (!byDay.size) fill(wrap, h("p", { class: "hint pad", "data-testid": "apps-empty", text: "No application or site activity was recorded in this period (it needs the application and domain consents on the device)." }));
  }
  async function systemTab(d) {
    const last = d.sessions.slice(-3).reverse(); fill(body, h("section", { class: "card panel" }, h("div", { class: "panelhead" }, h("h2", { text: "System usage" })), h("p", { class: "psub", text: "CPU and memory while tracking, for the most recent sessions in this period." }), ...(last.length ? last.map((s) => h("div", { class: "syssession" }, h("h3", { class: "subhead", text: `${dowShort(localDay(s.clock_in_at, s.tz))}, ${dayLabel(localDay(s.clock_in_at, s.tz))} · ${s.w.name}` }), h("div", { "data-testid": "system-box" }))) : [h("p", { class: "hint pad", text: "No sessions in this period." })])));
    const boxes = body.querySelectorAll('[data-testid="system-box"]'); last.forEach((s, i) => { telemetrySection(s.session_id, s.tz).then((node) => boxes[i] && boxes[i].replaceChildren(node)).catch(() => {}); });
  }
  paint();
}
