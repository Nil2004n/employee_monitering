// Browser journeys for CPU/RAM charts, probe observations, weekly timesheets and device context (Phase 3b increments B and C).
// Real Chromium against the local demo gateway; synthetic data only. Usage: node test/e2e_b.mjs [screenshotDir]
import { readFileSync, mkdirSync } from "node:fs";
import { launchChrome, newPage, sleep } from "./cdp.mjs";
const D = "/tmp/hub-demo"; const BASE = `http://127.0.0.1:${readFileSync(`${D}/port`, "utf8").trim()}`; const PW = JSON.parse(readFileSync(`${D}/passwords.json`, "utf8"));
const SHOTS = process.argv[2]; if (SHOTS) mkdirSync(SHOTS, { recursive: true });
const DESIGN = "00000000-0000-4000-8000-0000000000b1", ELI = "00000000-0000-4000-8000-0000000000c2", ANA = "00000000-0000-4000-8000-0000000000c3";
const SID = (n) => `00000000-0000-4000-8000-0000000001${String(n).padStart(2, "0")}`;
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const chrome = await launchChrome({ port: 9337, profile: "/tmp/hub-chrome-b" });
const q = (t) => `document.querySelector('[data-testid="${t}"]')`, qa = (t) => `[...document.querySelectorAll('[data-testid="${t}"]')]`;
async function login(who) { const p = await newPage(chrome); await p.send("Page.navigate", { url: BASE + "/" }); await p.waitFor(`!!${q("email")}`); await p.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(who + "@example.test")}; ${q("password")}.value=${JSON.stringify(PW[who + "@example.test"])}; ${q("signin")}.click(); })()`); await p.waitFor(`!!${q("workspace-list")}`); return p; }
const go = async (p, h) => { await p.eval(`location.hash=${JSON.stringify(h)}`); await sleep(200); };
try {
  let p = await login("maya"); await go(p, `#/w/${DESIGN}/s/${SID(2)}`);
  check("B1 the session page loads the CPU chart and the memory chart", await p.waitFor(`!!${q("cpu-chart")} && !!${q("mem-chart")}`));
  check("B2 the CPU chart is an image with a text alternative and plotted series", await p.eval(`${q("cpu-chart")}.getAttribute('role')==='img' && ${q("cpu-chart")}.getAttribute('aria-label').includes('gaps') && ${q("cpu-chart")}.querySelectorAll('path[data-series]').length===2`));
  check("B3 missing samples are drawn as hatched gaps and the break as a band (never as zero)", await p.eval(`${q("cpu-chart")}.querySelectorAll('rect[data-gap]').length>=1 && ${q("cpu-chart")}.querySelectorAll('rect[data-band="break"]').length===1`));
  check("B4 the chart line breaks at the gaps: the series has several separate segments", await p.eval(`(${q("cpu-chart")}.querySelector('path[data-series="average"]').getAttribute('d').match(/M/g)||[]).length>=3`));
  check("B5 the page states the stale tail, the unavailable CPU readings and the units", await p.eval(`${qa("tel-note")}.map((n) => n.textContent).join(' ').includes('Stale tail') && ${qa("tel-note")}.map((n) => n.textContent).join(' ').includes('unavailable, not 0 %') && document.body.innerText.includes('CPU is system CPU in %')`));
  check("B6 the plotted values are available as a table", await p.eval(`(()=>{ ${q("tel-table")}.closest('details').open = true; return ${qa("tel-row")}.length > 20 && ${qa("tel-row")}.some((r) => r.innerText.includes('unavailable')); })()`));
  await p.eval(`${q("cpu-chart")}.scrollIntoView()`); await p.eval(`window.scrollBy(0, -80)`); await p.shot(SHOTS, "b1-cpu-ram-manager");
  check("B7 the observations table lists 7 readings; statuses unsupported and failed are shown apart from OK", await p.waitFor(`${qa("observation")}.length===7`) && await p.eval(`${qa("observation")}.some((o) => o.dataset.status==='UNSUPPORTED') && ${qa("observation")}.some((o) => o.dataset.status==='FAILED')`));
  check("B8 probe chips: the GPU probe is not supported here; the process probe stopped 1 h 35 min before clock-out", await p.eval(`${qa("probe-chip")}.find((c) => c.dataset.kind==='gpu').innerText.includes('not supported on this device') && ${qa("probe-chip")}.find((c) => c.dataset.kind==='processes').innerText.includes('Stale') && ${qa("probe-chip")}.find((c) => c.dataset.kind==='processes').innerText.includes('1 h 35 min')`));
  check("B9 the manager sees aggregates only: no process names, no connections, no coordinates", await p.eval(`!/synthetic-editor|synthetic-browser|private-browser|52\\.52|13\\.405/.test(document.body.innerText) && document.body.innerText.includes('coordinates are visible to the employee only')`));
  check("B9b the chart legend renders as text (no object placeholders)", await p.eval(`!document.body.innerText.includes('[object ') && document.body.innerText.includes('maximum in bucket')`));
  check("B10 the page says it is device-reported and not a live feed", await p.eval(`document.body.innerText.includes('not a live feed')`));
  await go(p, `#/w/${DESIGN}/s/${SID(5)}`);
  check("B11 a session with no samples says so (no zero chart)", await p.waitFor(`!!${q("tel-empty")}`) && await p.eval(`!${q("cpu-chart")} && ${q("obs-empty") ? "true" : "false"}`));
  await go(p, `#/w/${DESIGN}/e/${ELI}`); await p.waitFor(`${qa("session-row")}.length===8`);
  check("W1 the weekly timesheet opens on the week of the newest session: Monday 30 March to Sunday 5 April, 16 h", await p.waitFor(`!!${q("week-range")}`) && await p.eval(`${q("week-range")}.textContent.includes('Mon, 30 Mar 2026') && ${q("week-range")}.textContent.includes('Sun, 05 Apr 2026') && ${q("week-total")}.textContent.includes('Week total: 16 h')`));
  check("W2 that week flags the unfinished session and the interruption of unknown length, and shows the excluded interruption", await p.eval(`!!${q("week-open")} && !!${q("week-unknown")} && ${q("week-total")}.textContent.includes('1 h known interruptions')`));
  check("W3 the Monday after the Sunday-night session carries only its 1 h after local midnight", await p.eval(`${qa("week-day")}.find((r) => r.dataset.day==='2026-03-30').innerText.includes('1 h')`));
  await p.eval(`${q("week-prev")}.click()`);
  check("W4 the previous week (23 to 29 March, across the DST change) totals 24 h 5 min, with Sunday 29 March at 6 h", await p.waitFor(`${q("week-range")} && ${q("week-range")}.textContent.includes('Mon, 23 Mar 2026')`) && await p.eval(`${q("week-total")}.textContent.includes('Week total: 24 h 5 min') && ${qa("week-day")}.find((r) => r.dataset.day==='2026-03-29').innerText.includes('6 h')`));
  check("W5 the two weeks add up to the daily timesheet total (24 h 5 min + 16 h = 40 h 5 min)", await p.eval(`${q("sheet-total")}.textContent.includes('40 h 5 min')`));
  await p.eval(`${q("week-prev")}.click()`);
  check("W6 a week with no uploaded records says so instead of showing zero", await p.waitFor(`!!${q("week-empty")}`) && await p.eval(`${q("week-empty")}.textContent.includes('not zero work')`));
  await p.eval(`${q("week-next")}.click()`); await p.waitFor(`${q("week-range")} && ${q("week-range")}.textContent.includes('Mon, 23 Mar 2026')`);
  await p.eval(`${q("week-next")}.click()`);
  check("W7 next-week navigation returns to the newest week", await p.waitFor(`${q("week-total")} && ${q("week-total")}.textContent.includes('16 h')`));
  check("D1 device context lists only devices used in this workspace (Eli: laptop 7 sessions and desktop 1)", await p.waitFor(`${qa("device")}.length===2`) && await p.eval(`${qa("device")}.some((d) => d.innerText.includes('synthetic-eli-laptop') && d.innerText.includes('7')) && ${qa("device")}.some((d) => d.innerText.includes('synthetic-eli-desktop'))`));
  await go(p, `#/w/${DESIGN}/e/${ANA}`); await p.waitFor(`${qa("session-row")}.length===2`);
  check("D2 Ana in Design shows her Design desktop only, not her Support laptop", await p.waitFor(`${qa("device")}.length===1`) && await p.eval(`${qa("device")}[0].innerText.includes('synthetic-ana-desktop') && !document.body.innerText.includes('synthetic-ana-laptop')`));
  await go(p, `#/w/${DESIGN}/s/${SID(10)}`);
  check("B12 Ana's Support session cannot be opened by a Design manager (no charts, no probes)", await p.waitFor(`!!${q("problem")}`) && await p.eval(`!${q("cpu-chart")} && !${q("probes")}`));
  // narrow layout and keyboard
  await go(p, `#/w/${DESIGN}/s/${SID(2)}`); await p.waitFor(`!!${q("cpu-chart")}`);
  await p.send("Emulation.setDeviceMetricsOverride", { width: 390, height: 800, deviceScaleFactor: 1, mobile: true }); await sleep(250);
  check("B13 narrow layout: charts and tables fit (no page-level horizontal scroll)", await p.eval(`document.documentElement.scrollWidth <= window.innerWidth + 1`));
  await p.shot(SHOTS, "b2-cpu-ram-narrow"); await p.send("Emulation.clearDeviceMetricsOverride");
  p = await login("maya"); await go(p, `#/w/${DESIGN}/e/${ELI}`); await p.waitFor(`!!${q("week-prev")}`);
  await p.eval(`${q("week-prev")}.focus()`);
  check("B14 the week navigation buttons are real buttons that take keyboard focus with a visible indicator", await p.eval(`document.activeElement===${q("week-prev")} && parseFloat(getComputedStyle(document.activeElement).outlineWidth) >= 2`));
  await p.send("Input.dispatchKeyEvent", { type: "keyDown", key: "Enter", code: "Enter", windowsVirtualKeyCode: 13, text: "\r" }); await p.send("Input.dispatchKeyEvent", { type: "keyUp", key: "Enter", code: "Enter", windowsVirtualKeyCode: 13 });
  check("B15 Enter on the focused button moves the week", await p.waitFor(`${q("week-range")} && ${q("week-range")}.textContent.includes('Mon, 23 Mar 2026')`));
  // employee: own full detail
  p = await login("eli"); await go(p, `#/w/${DESIGN}/s/${SID(2)}`); await p.waitFor(`${qa("observation")}.length===7`);
  check("E1 the employee sees their own full readings, including process names and their location", await p.eval(`document.body.innerText.includes('synthetic-editor') && document.body.innerText.includes('52.52') && document.body.innerText.includes('Your own full readings')`));
  p = await login("ana"); await go(p, `#/w/${DESIGN}/s/${SID(2)}`);
  check("E2 a peer cannot open Eli's session charts", await p.waitFor(`!!${q("problem")}`) && await p.eval(`!${q("cpu-chart")}`));
} catch (e) { check("run completed without an unexpected error", false, String(e && e.stack || e)); }
finally { await chrome.close(); }
console.log(`\n${total - failed}/${total} charts, probes and weekly-timesheet browser checks passed`); process.exit(failed ? 1 : 0);
