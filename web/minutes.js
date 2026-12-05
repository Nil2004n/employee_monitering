// One-minute evidence batches of one session (read-only; same access rule as the session). A batch is the evidence OBSERVED inside one UTC minute [start, start+60 s); it carries the exact
// window, the counts, and the time the SERVER received it. The heading is the minute in IST (09:12:00 to 09:12:59 UTC is "14:42 IST"). A late or retried upload keeps its minute (the
// minute comes from the observation, never from the arrival), and the receipt time is shown separately. Silence is never read as a stop.
import { api } from "./api.js";
import { h, explain, note, loading, fmtClock, fmtTime, viewDay, fmtDay, fmtDateTimeFull, VIEW_LABEL } from "./ui.js";

const KINDS = { telemetry: "CPU/RAM readings", probes: "device probes", activity: "activity windows", logs: "log windows", findings: "log findings", screenshots: "screenshots" };

/** "14:42 IST" for the minute starting at the given UTC instant. */
export const minuteHeading = (iso) => `${fmtClock(iso)} ${VIEW_LABEL}`;

/** Groups batches by IST day so a session across IST midnight shows a date heading at the right place. */
export function groupByDay(batches) {
  const days = [];
  for (const b of batches) {
    const day = viewDay(b.minute_start);
    const last = days[days.length - 1];
    if (last && last.day === day) last.items.push(b); else days.push({ day, items: [b] });
  }
  return days;
}

export const countsText = (c) => Object.entries(c || {}).filter(([, n]) => Number(n) > 0).map(([k, n]) => `${n} ${KINDS[k] || k}`).join(", ") || "no records";

export function minutesSection(sid, session) {
  const box = h("section", { "aria-label": "Minute batches", "data-testid": "minutes" }, h("h2", { text: "Evidence by minute" }), loading("minute batches"));
  api.minutes(sid).then((rows) => {
    const body = [h("h2", { text: "Evidence by minute" }),
      note(`Each row is one minute of device time, shown in ${VIEW_LABEL}. Evidence is filed under the minute it was OBSERVED, whenever it arrived; the received time is when the server got it. Only people who enabled live evidence send batches during a session; everything else arrives after clock-out and is not listed here.`)];
    if (!rows.length) body.push(h("p", { "data-testid": "minutes-empty", text: "No minute batches for this session. That is expected unless the person had live evidence turned on before clocking in; the session's evidence, if any, is shown in the sections below." }));
    else for (const d of groupByDay(rows)) {
      body.push(h("h3", { "data-testid": "minute-day", text: fmtDay(d.day) + " (" + VIEW_LABEL + ")" }), h("div", { class: "scroll" }, h("table", { "data-testid": "minute-table" },
        h("thead", {}, h("tr", {}, ["Minute", "Evidence", "Received by the server", "How"].map((x) => h("th", { scope: "col", text: x })))),
        h("tbody", {}, d.items.map((b) => h("tr", { "data-testid": "minute-row", "data-minute": b.minute_start },
          h("th", { scope: "row", "data-testid": "minute-heading", text: minuteHeading(b.minute_start) }), h("td", { text: countsText(b.counts) }),
          h("td", { class: "small", text: fmtDateTimeFull(b.received_at) }), h("td", { class: "small", text: b.received_live ? "live, while the session ran" : "after clock-out" }))))))); 
    }
    box.replaceChildren(...body);
  }).catch((e) => {
    const missing = e && (e.status === 404 || /not find the function|PGRST202/i.test(String(e.message)));
    box.replaceChildren(h("h2", { text: "Evidence by minute" }), missing ? note("This server has not been updated for minute batches yet, so they cannot be listed. The rest of the session is shown as usual.", "minutes-unsupported") : note(explain(e), "minutes-error"));
  });
  return box;
}
