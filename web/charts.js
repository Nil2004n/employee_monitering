// Small accessible SVG time-series chart. Presentation attributes only (no style attributes, no inline scripts), so the strict CSP holds.
// Missing samples are GAPS: a bucket that is absent (or has an unavailable value) breaks the line and is hatched; nothing is drawn as zero.
import { h, fmtClock, fmtDur } from "./ui.js";

const NS = "http://www.w3.org/2000/svg";
const s = (tag, attrs = {}, ...kids) => { const e = document.createElementNS(NS, tag); for (const [k, v] of Object.entries(attrs)) e.setAttribute(k, String(v)); for (const c of kids.flat()) if (c != null) e.append(c); return e; };

/** series: [{label, color, value: (p) => number|null}]; points: [{t (ISO), ...}]; bands: [{start, end, kind}]. */
export function timeSeriesChart({ title, label, points, from, to, bucketMs, yMax, yTicks, fmtY, series, bands = [], tz, testid }) {
  const W = 720, H = 230, L = 58, R = 12, T = 12, B = 34, pw = W - L - R, ph = H - T - B;
  const t0 = new Date(from).getTime(), t1 = Math.max(new Date(to).getTime(), t0 + bucketMs);
  const x = (ms) => L + ((ms - t0) / (t1 - t0)) * pw, y = (v) => T + ph - (Math.min(v, yMax) / yMax) * ph;
  const svg = s("svg", { viewBox: `0 0 ${W} ${H}`, width: "100%", role: "img", "aria-label": label, "data-testid": testid || null, class: "chart" }, s("title", {}, document.createTextNode(title)));
  const defs = s("defs", {}, s("pattern", { id: "hatch", width: 6, height: 6, patternUnits: "userSpaceOnUse", patternTransform: "rotate(45)" }, s("line", { x1: 0, y1: 0, x2: 0, y2: 6, stroke: "#b7bfcc", "stroke-width": 2 })));
  svg.append(defs, s("rect", { x: L, y: T, width: pw, height: ph, fill: "#ffffff", stroke: "#d9dee7" }));
  for (const b of bands) { const a = new Date(b.start).getTime(), e = new Date(b.end).getTime(); svg.append(s("rect", { x: x(a), y: T, width: Math.max(1, x(e) - x(a)), height: ph, fill: b.kind === "break" ? "#fff4d6" : "#e8f0fb", "data-band": b.kind }, s("title", {}, document.createTextNode(`${b.kind === "break" ? "Break" : "Interruption"}: no samples expected`)))); }
  // gaps: spans between consecutive points that are further apart than one bucket (and the unavailable buckets), hatched and labelled
  const valid = (sr) => points.filter((p) => sr.value(p) != null).map((p) => ({ a: new Date(p.t).getTime(), v: sr.value(p) }));
  const first = valid(series[0]);
  const gaps = []; let prev = t0;
  for (const p of first) { if (p.a - prev > bucketMs * 1.5) gaps.push([prev, p.a]); prev = p.a + bucketMs; }
  if (first.length && t1 - prev > bucketMs * 1.5) gaps.push([prev, t1]);
  if (!first.length) gaps.push([t0, t1]);
  for (const [a, e] of gaps) svg.append(s("rect", { x: x(a), y: T, width: Math.max(1, x(e) - x(a)), height: ph, fill: "url(#hatch)", opacity: 0.55, "data-gap": "1" }, s("title", {}, document.createTextNode(`No samples for ${fmtDur(e - a)}`))));
  for (const v of yTicks) { svg.append(s("line", { x1: L, y1: y(v), x2: W - R, y2: y(v), stroke: "#eef1f6" }), s("text", { x: L - 6, y: y(v) + 4, "text-anchor": "end", "font-size": 11, fill: "#5b6678" }, document.createTextNode(fmtY(v)))); }
  const nT = 6; for (let i = 0; i <= nT; i++) { const ms = t0 + ((t1 - t0) * i) / nT; svg.append(s("text", { x: x(ms), y: H - 12, "text-anchor": i === 0 ? "start" : i === nT ? "end" : "middle", "font-size": 11, fill: "#5b6678" }, document.createTextNode(fmtClock(new Date(ms).toISOString(), tz)))); }
  for (const sr of series) {
    const pts = valid(sr); let d = "", run = null;
    for (const p of pts) { const cx = x(p.a + bucketMs / 2), cy = y(p.v); if (run !== null && p.a - run <= bucketMs * 1.01) d += ` L${cx.toFixed(1)} ${cy.toFixed(1)}`; else d += ` M${cx.toFixed(1)} ${cy.toFixed(1)}`; run = p.a; }
    svg.append(s("path", { d: d.trim(), fill: "none", stroke: sr.color, "stroke-width": sr.width || 2, "data-series": sr.label }));
    for (const p of pts) svg.append(s("circle", { cx: x(p.a + bucketMs / 2).toFixed(1), cy: y(p.v).toFixed(1), r: 1.8, fill: sr.color }));
  }
  return svg;
}

/** Legend + an accessible table of exactly the plotted values. */
export function legend(items) { return h("p", { class: "legend" }, items.map((i) => [h("span", { class: "swatch", "data-color": i.name }), ` ${i.label}   `])); }
