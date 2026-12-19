// Phase 3b slice 1: sessions and daily timesheets. Read-only: nothing here starts, stops, resumes or recovers a session.
// All numbers come from the database functions (mon_*), which also decide who may read what. A "day" is a day in the WORKSPACE timezone.
import { hub, mon, wsapi } from "./api.js";
import { minutesSection } from "./minutes.js";
import { h, UUID, zoneNote, explain, problem, note, loading, fmtTime, fmtClock, fmtDateTimeFull, localDay, fmtDay, addDays, fmtDur } from "./ui.js";
import { telemetrySection, probeSection } from "./telemetry.js";
import { screenshotSection, findingsSection, activitySection } from "./evidence.js";
import { taskTimeSection } from "./tasks.js";

/** When the SESSION ROW first reached the server, and whether that was while the session ran (a live update) or after clock-out. Never used as the receipt time of other evidence. */
export function receivedText(d) {
  if (!d.received_at) return "not recorded";
  const live = !d.clock_out_at || new Date(d.received_at) < new Date(d.clock_out_at);
  return `${fmtDateTimeFull(d.received_at)} (${live ? "while the session was running: a live update" : "after clock-out"})`;
}
const DEVICE_NOTE = "Device-reported and editable by the employee: not tamper-proof. Records normally upload after clock-out. A person who turned on live updates or live evidence also sends the start, breaks and one-minute batches while the session runs. This is not a live feed, and nobody is shown as offline because data is late.";

const table = (testid, heads, rows) => h("div", { class: "scroll" }, h("table", { "data-testid": testid },
  h("thead", {}, h("tr", {}, heads.map((x) => h("th", { scope: "col", text: x })))), h("tbody", {}, rows)));
const badge = (text, cls, testid) => h("span", { class: "badge " + (cls || ""), "data-testid": testid || null, text });

const STATE = { completed: ["Completed", ""], open: ["No clock-out recorded", "warn"], inconsistent: ["Inconsistent record", "warn"] };

/** Human notes for one session row: what the totals do and do not include. */
function sessionNotes(s) {
  const out = [];
  if (s.state === "open") out.push(badge("Open: no clock-out recorded; the open time is not counted", "warn", "n-open"));
  if (s.state === "inconsistent") out.push(badge("Clock-out column and events disagree; totals use the events", "warn", "n-inconsistent"));
  if (Number(s.interruption_ms) > 0) out.push(badge(`Interruption excluded: ${fmtDur(s.interruption_ms)}`, "info", "n-interruption"));
  if (s.unknown_interruptions > 0) out.push(badge("Interruption of unknown length: total may include time not worked", "warn", "n-unknown"));
  return out;
}
function coverageText(s) {
  if (s.sample_count === 0) return "No samples recorded (this is not a measure of activity)";
  return `${s.sampled_minutes} of ${s.work_minutes} work minutes have a sample`;
}

/** Manager: pick a person. Employee: go straight to their own page. */
export async function timeIndex(ws, into) {
  into.replaceChildren(loading("workspace"));
  const ctx = await mon.context(ws);
  if (!ctx.is_manager) { location.replace(`#/w/${ws}/e/${ctx.my_employee_id}`); return; }
  const people = await hub.people(ws);
  const perms = await wsapi.permissions(ws);
  if (!perms.can_monitor) {   // administering a workspace is not monitoring: the Owner grants monitoring access explicitly
    into.replaceChildren(h("h1", { text: "Sessions & timesheets" }),
      h("p", { class: "msg", "data-testid": "no-monitoring", text: "You administer this workspace, but you have not been granted monitoring access. Sessions, timesheets, telemetry, screenshots and ratings of other people stay unavailable to you until the Owner grants it (Settings, Members). Your own sessions are always yours." }),
      h("p", {}, h("a", { href: `#/w/${ws}/e/${ctx.my_employee_id}`, "data-testid": "own-sessions", text: "Your own sessions" })),
      h("p", {}, h("a", { href: `#/w/${ws}/settings/members`, text: "Members and work profiles" })));
    return;
  }
  into.replaceChildren(
    h("h1", { text: "Sessions & timesheets" }),
    note(`Days are ${ctx.timezone} days. You see sessions recorded in this workspace for people who are currently its members. Break notes are visible to the employee only.`),
    note(DEVICE_NOTE), note(zoneNote(ctx.timezone), "zone-note"),
    table("team", ["Person", "Role", ""], people.map((p) => h("tr", { "data-testid": "team-member" },
      h("td", { text: p.email + (p.is_me ? " (you)" : "") }), h("td", {}, badge(p.role, p.role)),
      h("td", {}, h("a", { href: `#/w/${ws}/e/${p.employee_id}`, "data-testid": "open-employee", text: "Sessions & timesheet" }), " · ", h("a", { href: `#/w/${ws}/p/${p.employee_id}`, "data-testid": "open-profile", text: "Work profile" }))))));
  const taskBox = h("div"); into.append(taskBox);   // below the people table; a failure here never hides the rest of the page
  taskTimeSection(ws, { members: people, tz: ctx.timezone, title: "Team time by task" }).then((b) => taskBox.replaceChildren(b)).catch((e) => taskBox.replaceChildren(problem(explain(e))));
}

/** One person's sessions (paged) and daily timesheet in one workspace. */
export async function employeePage(ws, emp, into) {
  if (!UUID.test(emp)) { into.replaceChildren(problem("That link is not valid.")); return; }
  into.replaceChildren(loading("sessions"));
  const filters = { from: "", to: "" }; let rows = [], more = false, tz = "UTC", ctx;
  ctx = await mon.context(ws); tz = ctx.timezone;
  const first = await mon.sessions(ws, emp, { limit: 25 });                       // the database authorizes this call
  let label = "this person"; try { const p = (await hub.people(ws)).find((x) => x.employee_id === emp); if (p) label = p.email + (p.is_me ? " (you)" : ""); } catch (e) { /* the label is optional */ }
  const own = first.length ? first[0].is_own : ctx.my_employee_id === emp;
  const head = h("div", {}, h("p", { class: "crumbs" }, h("a", { href: `#/w/${ws}/time`, text: "Sessions & timesheets" }), " › ", label),
    h("h1", { "data-testid": "employee-title", text: own ? "Your sessions" : `Sessions of ${label}` }),
    note(`Sessions recorded in this workspace. Days are ${tz} days; a session that crosses midnight is split between days.`), note(DEVICE_NOTE), h("p", {}, h("a", { href: `#/w/${ws}/p/${emp}`, "data-testid": "to-profile", text: "Reviewed work and profile" })));
  const from = h("input", { type: "date", id: "f-from", "data-testid": "filter-from" }), to = h("input", { type: "date", id: "f-to", "data-testid": "filter-to" });
  const filterMsg = h("div");
  const sessionsBox = h("section", { "aria-label": "Sessions" }), sheetBox = h("section", { "aria-label": "Daily timesheet" }), weekBox = h("section", { "aria-label": "Weekly timesheet", "data-testid": "week" }), devBox = h("section", { "aria-label": "Devices", "data-testid": "devices" });
  let weekStartDay = null;
  const form = h("form", { class: "card filters", "data-testid": "filters", onsubmit: async (ev) => {
    ev.preventDefault(); filterMsg.replaceChildren();
    if (from.value && to.value && to.value < from.value) return filterMsg.replaceChildren(problem("The end date is before the start date."));
    if (from.value && to.value && new Date(to.value) - new Date(from.value) > 92 * 864e5) return filterMsg.replaceChildren(problem("Choose a range of at most 92 days."));
    filters.from = from.value; filters.to = to.value; await reload();
  } },
    h("label", { for: "f-from", text: "From (workspace day)" }), from, h("label", { for: "f-to", text: "To" }), to,
    h("button", { type: "submit", "data-testid": "apply-filter", text: "Apply" }),
    h("button", { type: "button", class: "link", text: "Clear", onclick: async () => { from.value = ""; to.value = ""; filters.from = ""; filters.to = ""; filterMsg.replaceChildren(); await reload(); } }), filterMsg);
  into.replaceChildren(head, form, sessionsBox, sheetBox, weekBox, devBox);
  const taskBox = h("div"); into.append(taskBox);
  taskTimeSection(ws, { employee: emp, tz, title: "Time by task" }).then((b) => taskBox.replaceChildren(b)).catch((e) => taskBox.replaceChildren(problem(explain(e))));

  async function reload() {
    sessionsBox.replaceChildren(loading("sessions")); sheetBox.replaceChildren();
    try { const page = await mon.sessions(ws, emp, { from: filters.from, to: filters.to, limit: 25 }); rows = page; more = page.length === 25; draw(); await drawSheet(); }
    catch (e) { sessionsBox.replaceChildren(problem(explain(e))); }
  }
  function draw() {
    if (!rows.length) { sessionsBox.replaceChildren(h("h2", { text: "Sessions" }), h("p", { "data-testid": "no-sessions", text: filters.from || filters.to ? "No sessions recorded in this range. That is not the same as zero work: it means nothing was uploaded for these days." : "No sessions have been recorded in this workspace for this person yet." })); return; }
    const body = rows.map((s) => {
      const [st, cls] = STATE[s.state] || ["Unknown", "warn"];
      return h("tr", { "data-testid": "session-row", "data-id": s.session_id },
        h("td", {}, h("a", { href: `#/w/${ws}/s/${s.session_id}`, "data-testid": "open-session", text: fmtDay(localDay(s.clock_in_at, tz)) })),
        h("td", { text: `${fmtClock(s.clock_in_at)} to ${s.clock_out_at ? fmtClock(s.clock_out_at) : "not recorded"}` }),
        h("td", { "data-testid": "work", text: fmtDur(s.work_ms) }), h("td", { "data-testid": "breaks", text: fmtDur(s.break_ms) }),
        h("td", {}, badge(st, cls, "state"), " ", sessionNotes(s)),
        h("td", { class: "small", text: coverageText(s) }), h("td", { class: "small", text: fmtTime(s.received_at) }));
    });
    sessionsBox.replaceChildren(h("h2", { text: "Sessions" }), table("sessions", ["Day", "Clock in to out", "Work", "Breaks", "Status", "Monitoring coverage", "Received by server"], body),
      note("Work time is clock-in or resume until break or clock-out, minus known interruptions. Monitoring coverage is shown separately and never changes recorded time."),
      more ? h("button", { type: "button", "data-testid": "older", text: "Load older sessions", onclick: async (ev) => {
        ev.target.disabled = true;
        try { const page = await mon.sessions(ws, emp, { from: filters.from, to: filters.to, limit: 25, before: rows[rows.length - 1].clock_in_at }); rows = rows.concat(page); more = page.length === 25; draw(); } catch (e) { sessionsBox.append(problem(explain(e))); }
      } }) : note("End of the list.", "end-of-list"));
  }
  async function drawSheet() {
    if (!rows.length) return;
    let lo = filters.from, hi = filters.to, trimmed = false;
    if (!hi) hi = localDay(rows[0].clock_in_at, tz);
    if (!lo) lo = addDays(hi, -13);
    if (new Date(hi) - new Date(lo) > 61 * 864e5) { lo = addDays(hi, -61); trimmed = true; }
    try {
      const days = await mon.timesheet(ws, emp, lo, hi);
      const total = days.reduce((a, d) => a + Number(d.work_ms), 0);
      const rowsHtml = days.map((d) => {
        const notes = [];
        if (d.open_sessions > 0) notes.push(badge(`${d.open_sessions} session without a clock-out (not counted)`, "warn"));
        if (d.unknown_interruptions > 0) notes.push(badge("interruption of unknown length", "warn"));
        if (Number(d.interruption_ms) > 0) notes.push(badge(`interruption excluded: ${fmtDur(d.interruption_ms)}`, "info"));
        return h("tr", { "data-testid": "day-row", "data-day": d.day }, h("th", { scope: "row", text: fmtDay(d.day) }), h("td", { "data-testid": "day-work", text: fmtDur(d.work_ms) }), h("td", { text: fmtDur(d.break_ms) }), h("td", { text: String(d.sessions) }), h("td", {}, notes));
      });
      sheetBox.replaceChildren(h("h2", { text: "Daily timesheet" }), note(`${fmtDay(lo)} to ${fmtDay(hi)} (${tz} days)${trimmed ? "; a timesheet covers at most 62 days, so the latest 62 are shown" : ""}. Days with no records are not listed: that means nothing was uploaded for them, not zero work.`),
        days.length ? table("timesheet", ["Day", "Recorded work", "Breaks", "Sessions", "Notes"], rowsHtml) : h("p", { "data-testid": "no-days", text: "No records in this range." }),
        days.length ? h("p", { "data-testid": "sheet-total" }, h("strong", { text: `Total recorded work: ${fmtDur(total)}` }), " (excludes breaks, known interruptions and sessions without a clock-out)") : null);
    } catch (e) { sheetBox.replaceChildren(problem(explain(e))); }
  }
  rows = first; more = first.length === 25; draw(); await drawSheet(); await drawWeek(); drawDevices();

  // ---- weekly timesheet: ISO weeks (Monday to Sunday) of workspace-local days; the same mon_timesheet calculation as the daily table
  function mondayOf(ymd) { const [y, m, d] = ymd.split("-").map(Number); const dow = new Date(Date.UTC(y, m - 1, d)).getUTCDay(); return addDays(ymd, -((dow + 6) % 7)); }
  async function drawWeek() {
    if (!rows.length) { weekBox.replaceChildren(); return; }
    if (!weekStartDay) weekStartDay = mondayOf(localDay(rows[0].clock_in_at, tz));
    const lo = weekStartDay, hi = addDays(lo, 6);
    const go = (n) => async () => { weekStartDay = addDays(weekStartDay, n * 7); weekBox.replaceChildren(loading("week")); await drawWeek(); };
    const nav = h("p", { class: "actions" }, h("button", { type: "button", "data-testid": "week-prev", onclick: go(-1), text: "Previous week" }), h("button", { type: "button", "data-testid": "week-next", onclick: go(1), text: "Next week" }));
    try {
      const days = await mon.timesheet(ws, emp, lo, hi);
      const sum = (k) => days.reduce((a, d) => a + Number(d[k]), 0);
      const open = days.reduce((a, d) => a + d.open_sessions, 0), unk = days.reduce((a, d) => a + d.unknown_interruptions, 0);
      weekBox.replaceChildren(...[h("h2", { text: "Weekly timesheet" }), note(`Weeks run Monday to Sunday in ${tz} days. The week total adds the same daily figures shown above.`), nav,
        h("p", { "data-testid": "week-range", text: `${fmtDay(lo)} to ${fmtDay(hi)}` }),
        ...(days.length ? [table("week-days", ["Day", "Recorded work", "Breaks", "Interruptions excluded"], days.map((d) => h("tr", { "data-testid": "week-day", "data-day": d.day }, h("th", { scope: "row", text: fmtDay(d.day) }), h("td", { text: fmtDur(d.work_ms) }), h("td", { text: fmtDur(d.break_ms) }), h("td", { text: fmtDur(d.interruption_ms) })))),
          h("p", { "data-testid": "week-total" }, h("strong", { text: `Week total: ${fmtDur(sum("work_ms"))}` }), ` recorded work, ${fmtDur(sum("break_ms"))} breaks, ${fmtDur(sum("interruption_ms"))} known interruptions (not work)`),
          open ? badge(`${open} session without a clock-out in this week (open time not counted)`, "warn", "week-open") : null, unk ? badge(`${unk} interruption of unknown length: total may include time not worked`, "warn", "week-unknown") : null]
          : [h("p", { "data-testid": "week-empty", text: "No records this week. That means nothing was uploaded for these days, not zero work." })])].filter(Boolean));
    } catch (e) { weekBox.replaceChildren(h("h2", { text: "Weekly timesheet" }), problem(explain(e))); }
  }
  async function drawDevices() {
    try {
      const dv = await mon.devices(ws, emp);
      devBox.replaceChildren(h("h2", { text: "Devices used in this workspace" }), note("Only devices that recorded sessions in this workspace are listed; a person's other devices and other workspaces are not shown."),
        dv.length ? table("devices", ["Device", "OS", "Sessions", "First used", "Last used"], dv.map((d) => h("tr", { "data-testid": "device" }, h("td", { text: d.hostname }), h("td", { text: d.os }), h("td", { text: String(d.sessions) }), h("td", { text: fmtTime(d.first_session_at) }), h("td", { text: fmtTime(d.last_session_at) })))) : h("p", { text: "No devices." }));
    } catch (e) { devBox.replaceChildren(problem(explain(e))); }
  }
}

/** One session in full. The page refuses to show a session under a workspace it is not recorded in. */
export async function sessionPage(ws, sid, into) {
  if (!UUID.test(sid)) { into.replaceChildren(problem("That link is not valid.")); return; }
  into.replaceChildren(loading("session"));
  const d = await mon.session(sid);
  if (d.workspace_id !== ws) { into.replaceChildren(problem("This session is not recorded in this workspace.")); return; }
  const tz = d.timezone, own = d.is_own, t = d.totals;
  const [st, cls] = STATE[d.state] || ["Unknown", "warn"];
  const kv = (k, v, testid) => [h("dt", { text: k }), h("dd", { "data-testid": testid || null, text: v })];
  const KIND = { work: "Work", break: "Break (not work)", interruption: "Interruption (not work)", open: "Open: no clock-out recorded (not counted)", open_break: "Open break: no resume or clock-out recorded", unknown_interruption: "Interruption of unknown length (flagged, not deducted)" };
  const EVENT = { CLOCK_IN: "Clock in", CLOCK_OUT: "Clock out", BREAK_START: "Break started", RESUME: "Resumed", RECOVERY_ACK: "Interruption acknowledged" };
  const segRows = d.segments.map((g) => h("tr", { "data-testid": "segment", "data-kind": g.kind },
    h("td", { text: KIND[g.kind] || g.kind }), h("td", { text: g.start ? fmtTime(g.start) : "" }), h("td", { text: g.kind.startsWith("open") ? "not recorded" : fmtTime(g.end) }),
    h("td", { text: g.end && g.kind !== "unknown_interruption" ? fmtDur(new Date(g.end) - new Date(g.start)) : "" })));
  const evRows = d.events.map((e) => h("tr", { "data-testid": "event", "data-type": e.type },
    h("td", { text: fmtTime(e.at) }), h("td", { text: EVENT[e.type] || e.type }),
    h("td", { text: e.reason ? e.reason : e.type === "BREAK_START" && !own ? "(break note: visible to the employee only)" : "" })));
  into.replaceChildren(...[
    h("p", { class: "crumbs" }, h("a", { href: `#/w/${ws}/time`, text: "Sessions & timesheets" }), " › ", h("a", { href: `#/w/${ws}/e/${d.employee_id}`, text: d.employee_email || "employee" }), " › Session"),
    h("h1", { "data-testid": "session-title", text: `Session on ${fmtDay(localDay(d.clock_in_at, tz))}` }),
    note(DEVICE_NOTE), note(zoneNote(tz), "zone-note"),
    h("section", { class: "card", "aria-label": "Summary" }, h("dl", { class: "kv" },
      kv("Person", d.employee_email || "", "s-person"), kv("Device", d.device_label || "unknown device"), kv("Status", st, "s-state"),
      kv("Clock in", fmtDateTimeFull(d.clock_in_at), "s-in"), kv("Clock out", d.clock_out_at ? fmtDateTimeFull(d.clock_out_at) : "not recorded (nothing is assumed)", "s-out"),
      kv("Recorded work time", fmtDur(t.work_ms), "s-work"), kv("Breaks", fmtDur(t.break_ms), "s-breaks"), kv("Interruptions excluded", fmtDur(t.interruption_ms), "s-interruptions"),
      kv("Session record first received", receivedText(d), "s-received"))),
    t.has_open_segment ? h("p", { class: "problem soft", "data-testid": "open-note", text: "No clock-out has been recorded. The session may still be running, or its upload may be pending; this page cannot tell which, and does not count the open time." }) : null,
    t.unknown_interruptions > 0 ? h("p", { class: "problem soft", "data-testid": "unknown-note", text: "An interruption of unknown length was acknowledged. The recorded work time may include time that was not worked." }) : null,
    h("h2", { text: "Events" }), table("events", ["Time", "Event", "Note"], evRows),
    h("h2", { text: "Time by segment" }), table("segments", ["What", "From", "To", "Length"], segRows),
    h("h2", { text: "Work time by day" }), note(`Split at midnight in the workspace timezone (${tz}).`),
    d.days.length ? table("days", ["Day", "Recorded work"], d.days.map((x) => h("tr", { "data-testid": "split-day" }, h("th", { scope: "row", text: fmtDay(x.day) }), h("td", { text: fmtDur(x.work_ms) })))) : h("p", { text: "No work time recorded for this session." }),
    h("h2", { text: "Monitoring coverage" }),
    h("p", { "data-testid": "coverage", text: d.coverage.sample_count === 0 ? "No device samples were recorded for this session." : `${d.coverage.sample_count} CPU/RAM samples between ${fmtDateTimeFull(d.coverage.first_sample_at)} and ${fmtDateTimeFull(d.coverage.last_sample_at)}; ${d.coverage.sampled_minutes} of ${d.coverage.work_minutes} work minutes contain at least one sample.` }),
    note("Coverage describes the device monitoring, not the employee's work. Missing samples do not shorten the timesheet, and the timesheet is not a measure of output."),
    minutesSection(sid, d), await telemetrySection(sid, tz), await probeSection(sid, tz, own), await screenshotSection(sid, tz), await findingsSection(sid, tz), await activitySection(sid, tz)
  ].filter(Boolean));
}
