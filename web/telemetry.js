// Phase 3b increments B and C: CPU/RAM series and probe observations for one session (read-only; same access rule as the session itself).
import { mon } from "./api.js";
import { h, explain, problem, note, loading, fmtTime, fmtClock, fmtDur } from "./ui.js";
import { timeSeriesChart, legend } from "./charts.js";

const GIB = 1024 ** 3;
const bytes = (n) => n == null ? "unavailable" : n >= GIB ? (n / GIB).toFixed(2) + " GiB" : n >= 1048576 ? (n / 1048576).toFixed(1) + " MiB" : n >= 1024 ? (n / 1024).toFixed(1) + " KiB" : n + " B";
const PROBE = { processes: "Own processes", network: "Network counters", gpu: "GPU", location: "Location" };
const STATUS = { OK: ["OK", ""], UNSUPPORTED: ["Unsupported on this device", "info"], DENIED: ["Denied (permission)", "warn"], FAILED: ["Failed", "warn"] };

/** Receipt wording from the REAL receipt times of the samples (first and last arrival), never from the session row. */
export function receiptText(d) {
  if (!d.received_at) return "Receipt time unknown for this record.";
  const first = d.first_received_at || d.received_at;
  const same = Math.abs(new Date(d.received_at) - new Date(first)) < 1000;
  return same ? `Received by the server ${fmtTime(d.received_at)}.` : `Received by the server between ${fmtTime(first)} and ${fmtTime(d.received_at)} (in batches).`;
}

/** Top CPU values (% of one core). A missing value is "unavailable" (the first reading has no previous counter to compare with), never blank and never 0. */
export function cpuList(values) {
  const v = Array.isArray(values) ? values : [];
  if (!v.length) return "no process readings";
  const known = v.filter((x) => x !== null && x !== undefined && x !== "" && Number.isFinite(Number(x))).map(Number);
  if (!known.length) return "CPU per process unavailable for this reading (the first reading has nothing to compare with)";
  const missing = v.length - known.length;
  return `top CPU (% of one core): ${known.join(", ")}${missing ? ` (${missing} more unavailable)` : ""}`;
}

/** Cumulative network counters summed over the interfaces the agent reported: one readable line, with the per-interface values behind a toggle (aggregate counters only, nothing more than was already shown). */
export function networkSummary(ifaces) {
  const list = Array.isArray(ifaces) ? ifaces : [];
  if (!list.length) return { line: "no interface counters", rows: [] };
  const sum = (k) => list.reduce((a, i) => a + (Number(i[k]) || 0), 0);
  const known = list.every((i) => i.rx_bytes_total != null && i.tx_bytes_total != null);
  return { line: `${list.length} interface${list.length === 1 ? "" : "s"}: received ${known ? bytes(sum("rx_bytes_total")) : "unavailable"}, sent ${known ? bytes(sum("tx_bytes_total")) : "unavailable"} in total (cumulative counters since the device started counting)`,
    rows: list.map((i) => `${i.name}: received ${bytes(i.rx_bytes_total)}, sent ${bytes(i.tx_bytes_total)}`) };
}

function detailCell(o, own) {
  const d = o.summary || {};
  if (o.kind === "network" && o.status === "OK") {
    const n = networkSummary(d.interfaces);
    return h("td", { class: "small" }, n.line, n.rows.length > 1 ? h("details", {}, h("summary", { text: "Per interface" }), h("ul", { class: "small" }, n.rows.map((r) => h("li", { text: r })))) : null);
  }
  return h("td", { class: "small", text: summaryText(o, own) || o.detail || "" });
}

function summaryText(o, own) {
  const d = o.summary || {};
  if (o.kind === "processes") return o.status !== "OK" ? "" : own ? `${d.own_process_count} own processes; top: ${(d.top || []).map((r) => `${r.name} ${r.cpu_pct_of_one_core}%`).join(", ") || "none"}` : `${d.own_process_count} own processes; ${cpuList(d.top_cpu_pct_of_one_core)}`;
  if (o.kind === "network") return (d.interfaces || []).map((i) => `${i.name}: received ${bytes(i.rx_bytes_total)}, sent ${bytes(i.tx_bytes_total)} (cumulative counters)`).join("; ");
  if (o.kind === "gpu") return (d.gpus || []).map((g) => `${g.name}: ${g.utilization_pct}% utilisation, VRAM ${bytes(g.vram_used_bytes)} of ${bytes(g.vram_total_bytes)}`).join("; ");
  if (o.kind === "location") return o.status !== "OK" ? "" : own ? `${d.latitude_deg}, ${d.longitude_deg} (accuracy ${d.accuracy_m} m)` : "A reading exists; coordinates are visible to the employee only.";
  return "";
}

export async function telemetrySection(sid, tz, bandsFrom) {
  const box = h("section", { "aria-label": "CPU and memory", "data-testid": "telemetry" }, h("h2", { text: "CPU and memory" }), loading("samples"));
  (async () => {
    try {
      const d = await mon.telemetry(sid, 96);
      const body = [h("h2", { text: "CPU and memory" })];
      if (d.state === "no_records") { box.replaceChildren(...body, h("p", { "data-testid": "tel-empty", text: "No device samples were uploaded for this session. That is a gap in monitoring, not zero load." })); return; }
      body.push(note(`${d.sample_count} samples, bucketed into ${fmtDur(d.bucket_ms)} buckets (average and maximum per bucket). Hatched areas are periods with no samples: gaps, not zero. Shaded bands are breaks and interruptions, when no samples are expected. Units: CPU is system CPU in %, memory is bytes.`));
      const notes = [];
      if (d.head_gap_ms > 120000) notes.push(`The first sample came ${fmtDur(d.head_gap_ms)} after clock-in.`);
      if (d.tail_gap_ms != null && d.tail_gap_ms > 120000) notes.push(`Stale tail: no samples for the last ${fmtDur(d.tail_gap_ms)} before clock-out.`);
      if (d.open) notes.push("The session has no clock-out; the chart ends at the last sample.");
      if (d.cpu_unavailable_samples > 0) notes.push(`${d.cpu_unavailable_samples} samples had no CPU reading (unavailable, not 0 %).`);
      if (d.memory_unavailable_samples > 0) notes.push(`${d.memory_unavailable_samples} samples had no memory reading.`);
      for (const n of notes) body.push(h("p", { class: "problem soft", "data-testid": "tel-note", text: n }));
      const memTotal = Math.max(...d.points.map((p) => Number(p.mem_total) || 0), 1);
      const common = { points: d.points, from: d.from, to: d.to, bucketMs: Number(d.bucket_ms), bands: d.breaks };
      body.push(h("h3", { text: "CPU (%)" }), timeSeriesChart({ ...common, testid: "cpu-chart", title: "CPU over the session", label: "CPU percent over the session; gaps are periods with no samples", yMax: 100, yTicks: [0, 25, 50, 75, 100], fmtY: (v) => v + " %",
        series: [{ label: "average", color: "#1a5fd0", value: (p) => p.cpu_avg == null ? null : Number(p.cpu_avg) }, { label: "maximum", color: "#8aa9e0", width: 1, value: (p) => p.cpu_max == null ? null : Number(p.cpu_max) }] }),
        legend([{ name: "cpu", label: "average" }, { name: "cpumax", label: "maximum in bucket" }]));
      body.push(h("h3", { text: "Memory in use" }), timeSeriesChart({ ...common, testid: "mem-chart", title: "Memory in use over the session", label: "Memory in use over the session; gaps are periods with no samples", yMax: memTotal, yTicks: [0, memTotal / 2, memTotal], fmtY: (v) => (v / GIB).toFixed(1) + " GiB",
        series: [{ label: "average", color: "#1f7a4d", value: (p) => p.mem_used_avg == null ? null : Number(p.mem_used_avg) }] }));
      const rows = d.points.map((p) => h("tr", { "data-testid": "tel-row" }, h("th", { scope: "row", text: fmtClock(p.t) }), h("td", { text: String(p.n) }), h("td", { text: p.cpu_avg == null ? "unavailable" : `${Number(p.cpu_avg).toFixed(1)} (max ${Number(p.cpu_max).toFixed(1)})` }), h("td", { text: p.mem_used_avg == null ? "unavailable" : bytes(Number(p.mem_used_avg)) })));
      body.push(h("details", {}, h("summary", { text: "Show the plotted values as a table" }), h("div", { class: "scroll" }, h("table", { "data-testid": "tel-table" }, h("thead", {}, h("tr", {}, ["Bucket start", "Samples", "CPU % average", "Memory average"].map((x) => h("th", { scope: "col", text: x })))), h("tbody", {}, rows)))));
      body.push(note(`Observed ${fmtTime(d.first_sample_at)} to ${fmtTime(d.last_sample_at)}; ${receiptText(d)} Device-reported; the page shows what was reported, not a live feed.`));
      box.replaceChildren(...body);
    } catch (e) { box.replaceChildren(h("h2", { text: "CPU and memory" }), problem(explain(e))); }
  })();
  return box;
}

export async function probeSection(sid, tz, own) {
  const box = h("section", { "aria-label": "Probe observations", "data-testid": "probes" }, h("h2", { text: "Probe observations" }), loading("observations"));
  (async () => {
    try {
      const [sum, first] = await Promise.all([mon.probes(sid), mon.observations(sid, { limit: 25 })]);
      let rows = first, more = first.length === 25;
      const head = h("h2", { text: "Probe observations" });
      const chips = Object.entries(sum).map(([k, v]) => h("li", { "data-testid": "probe-chip", "data-kind": k },
        h("strong", { text: PROBE[k] || k }), ` ${v.count} readings: ${v.ok} OK` + (v.unsupported ? `, ${v.unsupported} unsupported` : "") + (v.denied ? `, ${v.denied} denied` : "") + (v.failed ? `, ${v.failed} failed` : "") +
        (v.tail_gap_ms != null && v.tail_gap_ms > 600000 ? `. Stale: the last OK reading was ${fmtDur(v.tail_gap_ms)} before clock-out.` : "") + (v.ok === 0 && v.unsupported > 0 ? ". This probe is not supported on this device." : "")));
      const list = h("div"); const status = h("div");
      const draw = () => list.replaceChildren(...[rows.length ? h("div", { class: "scroll" }, h("table", { "data-testid": "observations" }, h("thead", {}, h("tr", {}, ["Observed", "Probe", "Status", "Source", "Reading (units in the text)", "Received"].map((x) => h("th", { scope: "col", text: x })))),
        h("tbody", {}, rows.map((o) => { const [st, cls] = STATUS[o.status] || [o.status, "warn"]; return h("tr", { "data-testid": "observation", "data-kind": o.kind, "data-status": o.status },
          h("td", { text: fmtTime(o.at) }), h("td", { text: PROBE[o.kind] || o.kind }), h("td", {}, h("span", { class: "badge " + cls, text: st })), h("td", { class: "small", text: o.source || "" }),
          detailCell(o, own), h("td", { class: "small", text: fmtTime(o.received_at) })); })))) : h("p", { "data-testid": "obs-empty", text: "No probe observations were uploaded for this session." }),
        more ? h("button", { type: "button", "data-testid": "obs-older", text: "Load older observations", onclick: async (ev) => { ev.target.disabled = true; try { const page = await mon.observations(sid, { limit: 25, before: rows[rows.length - 1].at }); rows = rows.concat(page); more = page.length === 25; draw(); } catch (e) { status.replaceChildren(problem(explain(e))); } } }) : null].filter(Boolean));
      draw();
      box.replaceChildren(...[head, note(own ? "Your own full readings." : "Aggregate readings only: process names, per-process connections and location coordinates are visible to the employee, not to managers. Counters are cumulative."), Object.keys(sum).length ? h("ul", { class: "chips" }, chips) : null, list, status].filter(Boolean));
    } catch (e) { box.replaceChildren(h("h2", { text: "Probe observations" }), problem(explain(e))); }
  })();
  return box;
}
