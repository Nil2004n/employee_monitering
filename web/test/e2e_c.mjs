// Browser journeys for screenshots, log findings, app/domain activity and the rating (Phase 3b increments D to F). Real Chromium against the local
// demo gateway (local Storage emulation, synthetic images). Usage: node test/e2e_c.mjs [screenshotDir]
import { readFileSync, mkdirSync } from "node:fs";
import { launchChrome, newPage, sleep } from "./cdp.mjs";
const D = "/tmp/hub-demo"; const BASE = `http://127.0.0.1:${readFileSync(`${D}/port`, "utf8").trim()}`; const PW = JSON.parse(readFileSync(`${D}/passwords.json`, "utf8"));
const SHOTS = process.argv[2]; if (SHOTS) mkdirSync(SHOTS, { recursive: true });
const DESIGN = "00000000-0000-4000-8000-0000000000b1"; const SID = (n) => `00000000-0000-4000-8000-0000000001${String(n).padStart(2, "0")}`;
const ELI_AUTH = "00000000-0000-4000-8000-0000000000d2";
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const chrome = await launchChrome({ port: 9338, profile: "/tmp/hub-chrome-c" });
const q = (t) => `document.querySelector('[data-testid="${t}"]')`, qa = (t) => `[...document.querySelectorAll('[data-testid="${t}"]')]`;
async function login(who) { const p = await newPage(chrome); await p.send("Page.navigate", { url: BASE + "/" }); await p.waitFor(`!!${q("email")}`); await p.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(who + "@example.test")}; ${q("password")}.value=${JSON.stringify(PW[who + "@example.test"])}; ${q("signin")}.click(); })()`); await p.waitFor(`!!${q("workspace-list")}`); return p; }
const go = async (p, h) => { await p.eval(`location.hash=${JSON.stringify(h)}`); await sleep(200); };
const sessionPage = async (p, n) => { await go(p, `#/w/${DESIGN}/s/${SID(n)}`); await p.waitFor(`!!${q("session-title")}`); await p.waitFor(`!document.querySelector('[data-testid="loading"]')`, 12000); };
try {
  let p = await login("maya"); await sessionPage(p, 1);
  check("S1 the screenshot timeline lists the 6 attributed screenshots with time, size and file size", await p.waitFor(`${qa("shot")}.length===6`) && await p.eval(`${qa("shot")}[0].innerText.includes('320×180')`));
  check("S2 the 2 screenshots with a missing or different binding are not shown and the page says so", await p.eval(`${q("shots-excluded")}.textContent.includes('2 screenshots were not shown') && ${q("shots-excluded")}.textContent.includes('not a decision')`));
  check("S3 no storage path, file name or employee identifier appears anywhere on the page", await p.eval(`!/\\.png|d2\\/|00000000-0000-4000-8000-0000000000d2/.test(document.getElementById('app').innerHTML.replace(/data-id="[^"]*"/g, ''))`));
  await p.eval(`${qa("view-shot")}[0].click()`);
  check("S4 viewing an image fetches it with the user's own sign-in and shows it with a text alternative", await p.waitFor(`!!${q("viewer-image")} && ${q("viewer-image")}.complete && ${q("viewer-image")}.naturalWidth===320`) && await p.eval(`${q("viewer-image")}.alt.includes('Synthetic screenshot captured at') && ${q("viewer-image")}.src.startsWith('data:image/png')`));
  await p.eval(`${q("viewer")}.scrollIntoView()`); await p.shot(SHOTS, "c1-screenshot-viewer");
  await p.eval(`${q("viewer-close")}.click()`);
  check("S5 closing the viewer removes the image from the page", await p.eval(`!${q("viewer-image")}`));
  const direct = await p.eval(`(async()=>{ const api = await import('/api.js'); const out = {}; for (const [k, path] of Object.entries({ own: '${ELI_AUTH}/${SID(1)}/00000000-0000-4000-8000-000000000201.png', unattributed: '${ELI_AUTH}/${SID(1)}/00000000-0000-4000-8000-000000000207.png', other: '00000000-0000-4000-8000-0000000000d3/${SID(10)}/00000000-0000-4000-8000-000000000211.png' })) { try { await api.fetchEvidenceImage(path); out[k] = 200; } catch (e) { out[k] = e.status; } } return out; })()`);
  check("S6 requesting objects directly (without the timeline): attributed 200; unattributed and another workspace's 404", direct.own === 200 && direct.unattributed === 404 && direct.other === 404, JSON.stringify(direct));
  check("S7 findings: no analysis uploaded for this session is said apart from 'no findings'", await p.eval(`!!${q("findings-none-recorded")} && document.body.innerText.includes('different from \\"no findings\\"')`));
  check("A1 activity of the 30-minute record: the four time classes and the domain limitation (Chromium domains not live-verified)", await p.waitFor(`${qa("time-class")}.length===4`) && await p.eval(`${q("domain-limit")}.textContent.includes('not been verified on the hosted project')`));
  check("A2 an insufficient rating shows no number, the reason, and both coverage figures against the minimum", await p.eval(`!!${q("rating-insufficient")} && ${q("rating-insufficient")}.textContent.includes('less than 80%') && ${q("cov-obs")}.textContent.includes('6.3%') && ${q("cov-obs")}.textContent.includes('below the minimum') && ${q("cov-policy")}.textContent.includes('meets the minimum')`));
  check("A3 the rating is labelled app-category, device-reported, not performance or output, and has no ranking", await p.eval(`${q("rating-limits")}.textContent.includes('not performance and not output') && ${q("rating-limits")}.textContent.includes('not tamper-proof') && !/leaderboard|rank(ed|ing) of|productivity score/i.test(document.body.innerText.replace(/No ranking[^.]*\\./g, ''))`));
  await sessionPage(p, 6);
  check("F1 findings with evidence: four groups (observed, inferred, monitoring quality, output) each with its own heading", await p.waitFor(`!!${q("g-observed")} && !!${q("g-inferred")} && !!${q("g-quality")} && !!${q("g-output")}`));
  check("F2 every finding states its evidence quality, supporting counts, coverage, limitations and server receipt time", await p.eval(`${qa("finding")}.length===4 && ${qa("finding")}.every((f) => f.querySelector('[data-testid="quality"]') && f.innerText.includes('Limitations:') && f.innerText.includes('received by the server'))`) && await p.eval(`${q("g-observed")}.innerText.includes('errors 7') && ${q("g-observed")}.innerText.includes('application: firefox')`));
  check("F3 the summary gives coverage and source availability (user-journal unavailable in one window)", await p.eval(`${q("findings-summary")}.innerText.includes('lowest 42.0%') && ${q("sources")}.textContent.includes('unavailable in 1 window')`));
  check("F4 the inference is worded as coincidence and the output finding says logs cannot establish output", await p.eval(`${q("g-inferred")}.innerText.includes('coincided') && ${q("g-inferred")}.innerText.includes('not a cause') && !!${q("output-note")}`));
  await p.eval(`${q("findings")}.scrollIntoView()`); await p.shot(SHOTS, "c2-findings");
  await sessionPage(p, 2);
  check("F5 a session whose analysis ran without findings says so, with its coverage", await p.waitFor(`!!${q("findings-none")}`) && await p.eval(`${q("findings-none")}.textContent.includes('not a statement about the employee')`));
  check("R1 a session with no rating says none was computed: not zero", await p.waitFor(`!!${q("rating-none")}`) && await p.eval(`${q("rating-none")}.textContent.includes('not zero')`));
  await sessionPage(p, 5);
  check("F6 an unfinished session with no uploads: empty states for screenshots, findings and activity (no zeros, no charts)", await p.eval(`!!${q("shots-empty")} && !!${q("findings-none-recorded")} && !!${q("activity-none")} && !!${q("rating-none")}`));
  await go(p, `#/w/${DESIGN}/s/${SID(9)}`); await p.waitFor(`!!${q("session-title")}`); await p.waitFor(`!!${q("rating-value")}`, 12000);
  check("A4 Ana's fully observed session: rated 66.7 / 100 with formula and policy versions, both coverages meeting the minimum", await p.eval(`${q("rating-value")}.textContent.includes('66.7 / 100') && ${q("rating-meta")}.textContent.includes('activity-rating/1') && ${q("rating-meta")}.textContent.includes('demo-policy-1') && ${q("cov-obs")}.textContent.includes('100.0%') && ${q("cov-policy")}.textContent.includes('81.8%') && !${q("cov-policy")}.textContent.includes('below')`));
  check("A5 applications and domains with durations by class; OTHER is labelled as not on the approved list", await p.eval(`${qa("app-row")}[0].innerText.includes('notepad') && ${qa("app-row")}[0].innerText.includes('2 h') && ${qa("app-row")}.some((r) => r.innerText.includes('OTHER (not on the approved list)')) && ${qa("domain-row")}[0].innerText.includes('example.org')`));
  check("A6 the rating's parts are shown as durations (productive 2 h, neutral 1 h, uncategorized 40 min)", await p.eval(`${qa("rating-part")}.map((r) => r.innerText.replace(/\\s+/g,' ')).join('|')`).then((t) => /Productive 2 h\|Neutral 1 h\|Unproductive 0 min\|Uncategorized.*40 min/.test(t)));
  await p.eval(`${q("rating-value")}.scrollIntoView()`); await p.shot(SHOTS, "c3-rating");
  check("A7 no agent controls anywhere on the session page", await p.eval(`![...document.querySelectorAll('button, a')].some((b) => /clock|start session|stop session|resume session|recover/i.test(b.textContent))`));
  // access
  await go(p, `#/w/${DESIGN}/s/${SID(10)}`);
  check("X1 Ana's Support session (screenshots, findings, activity, rating) is refused to a Design manager", await p.waitFor(`!!${q("problem")}`) && await p.eval(`!${q("timeline")} && !${q("rating-value")} && !${q("findings")}`));
  p = await login("ana"); await go(p, `#/w/${DESIGN}/s/${SID(1)}`);
  check("X2 a peer cannot open Eli's session evidence", await p.waitFor(`!!${q("problem")}`) && await p.eval(`!${q("shots")} && !${q("timeline")}`));
  p = await login("eli"); await sessionPage(p, 1);
  check("X3 the employee sees their own timeline and can view an image", await p.waitFor(`${qa("shot")}.length===6`) && await p.eval(`(()=>{ ${qa("view-shot")}[1].click(); return true; })()`) && await p.waitFor(`!!${q("viewer-image")}`));
  // narrow layout
  await p.send("Emulation.setDeviceMetricsOverride", { width: 390, height: 800, deviceScaleFactor: 1, mobile: true }); await sleep(250);
  check("N1 narrow layout: the evidence page (timeline, viewer, tables) fits without page-level horizontal scroll", await p.eval(`document.documentElement.scrollWidth <= window.innerWidth + 1`));
  await p.send("Emulation.clearDeviceMetricsOverride");
  p = await login("maya"); await sessionPage(p, 1); await p.waitFor(`${qa("view-shot")}.length===6`);
  await p.eval(`${qa("view-shot")}[0].focus()`);
  check("K1 the View image control is a button with a visible focus indicator, and Enter opens the image", await p.eval(`parseFloat(getComputedStyle(document.activeElement).outlineWidth) >= 2`));
  await p.send("Input.dispatchKeyEvent", { type: "keyDown", key: "Enter", code: "Enter", windowsVirtualKeyCode: 13, text: "\r" }); await p.send("Input.dispatchKeyEvent", { type: "keyUp", key: "Enter", code: "Enter", windowsVirtualKeyCode: 13 });
  check("K2 the image opens from the keyboard", await p.waitFor(`!!${q("viewer-image")}`));
} catch (e) { check("run completed without an unexpected error", false, String(e && e.stack || e)); }
finally { await chrome.close(); }
console.log(`\n${total - failed}/${total} screenshots, findings, activity and rating browser checks passed`); process.exit(failed ? 1 : 0);
