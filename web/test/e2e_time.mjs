// Browser journeys for the sessions and timesheet slice (Phase 3b-1): real Chromium (headless) against the local demo gateway, as manager and
// as employees, plus address-bar tampering, keyboard focus and wide/narrow layouts. Synthetic data only. Usage: node test/e2e_time.mjs [screenshotDir]
import { readFileSync, mkdirSync } from "node:fs";
import { launchChrome, newPage, sleep } from "./cdp.mjs";

const D = "/tmp/hub-demo"; const BASE = `http://127.0.0.1:${readFileSync(`${D}/port`, "utf8").trim()}`; const PW = JSON.parse(readFileSync(`${D}/passwords.json`, "utf8"));
const SHOTS = process.argv[2]; if (SHOTS) mkdirSync(SHOTS, { recursive: true });
const DESIGN = "00000000-0000-4000-8000-0000000000b1", SUPPORT = "00000000-0000-4000-8000-0000000000b2";
const ELI = "00000000-0000-4000-8000-0000000000c2", ANA = "00000000-0000-4000-8000-0000000000c3";
const SID = (n) => `00000000-0000-4000-8000-0000000001${String(n).padStart(2, "0")}`;
let total = 0, failed = 0; const check = (name, ok, detail = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + name + (ok ? "" : "  <- " + detail)); return ok; };
const chrome = await launchChrome({ port: 9336, profile: "/tmp/hub-chrome-time" });
const q = (t) => `document.querySelector('[data-testid="${t}"]')`, qa = (t) => `[...document.querySelectorAll('[data-testid="${t}"]')]`;
const text = (t) => `(${q(t)} ? ${q(t)}.textContent : null)`;

async function login(who) {
  const p = await newPage(chrome); await p.send("Page.navigate", { url: BASE + "/" }); await p.waitFor("document.readyState==='complete'");
  await p.waitFor(`!!${q("email")}`);
  await p.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(who + "@example.test")}; ${q("password")}.value=${JSON.stringify(PW[who + "@example.test"])}; ${q("signin")}.click(); })()`);
  await p.waitFor(`!!${q("workspace-list")} || !!${q("no-workspaces")}`); return p;
}
const go = async (p, hash) => { await p.eval(`location.hash=${JSON.stringify(hash)}`); await sleep(150); };
const noOverflow = (p) => p.eval(`document.documentElement.scrollWidth <= window.innerWidth + 1`);

try {
  // =============================== manager: Maya (manager of Design, employee in Support)
  let p = await login("maya");
  await go(p, `#/w/${DESIGN}`);
  check("M1 the workspace page has a Sessions & timesheets tab", await p.waitFor(`!!${q("tab-time")}`));
  await p.eval(`${q("tab-time")}.click()`);
  check("M2 the manager sees the team list (3 members, with a note that days are Europe/Berlin days)", await p.waitFor(`${qa("team-member")}.length===3`) && await p.eval(`document.body.innerText.includes('Europe/Berlin')`));
  await p.eval(`${qa("team-member")}.find((r) => r.innerText.includes('eli@')).querySelector('[data-testid="open-employee"]').click()`);
  check("M3 opening Eli lists his 8 sessions", await p.waitFor(`${qa("session-row")}.length===8`) && await p.eval(`${text("employee-title")}.includes('eli@example.test')`));
  const rowOf = (n) => `${qa("session-row")}.find((r) => r.dataset.id==='${SID(n)}')`;
  check("M4 normal session: 8 h work", await p.eval(`${rowOf(1)}.querySelector('[data-testid="work"]').textContent==='8 h'`));
  check("M5 session with a break: 7 h 20 min work and 45 min of break (not work)", await p.eval(`${rowOf(2)}.querySelector('[data-testid="work"]').textContent==='7 h 20 min' && ${rowOf(2)}.querySelector('[data-testid="breaks"]').textContent==='45 min'`));
  check("M6 the unfinished session is labelled, has no clock-out, and counts no work", await p.eval(`${rowOf(5)}.innerText.includes('No clock-out recorded') && ${rowOf(5)}.innerText.includes('not recorded') && ${rowOf(5)}.querySelector('[data-testid="work"]').textContent==='0 min'`));
  check("M7 a known interruption is excluded and said so; an unknown one is flagged", await p.eval(`${rowOf(6)}.querySelector('[data-testid="work"]').textContent==='7 h' && ${rowOf(6)}.innerText.includes('Interruption excluded: 1 h') && ${rowOf(7)}.innerText.includes('unknown length')`));
  check("M8 incomplete monitoring coverage is shown apart from time (60 of 420 minutes; the 7 h is unchanged)", await p.eval(`${rowOf(6)}.innerText.includes('60 of 420 work minutes have a sample')`));
  check("M9 a session with no samples says so without calling it inactivity", await p.eval(`${rowOf(5)}.innerText.includes('No samples recorded') && ${rowOf(5)}.innerText.includes('not a measure of activity')`));
  check("M10 the receipt time is shown separately from the clock times", await p.eval(`document.querySelector('th:last-child, thead th:last-child').textContent==='Received by server'`));
  check("M11 the daily timesheet lists 8 days, with total 40 h 5 min, and no row for a day without records", await p.waitFor(`${qa("day-row")}.length===8 && ${text("sheet-total")}.includes('40 h 5 min')`) && await p.eval(`!${qa("day-row")}.some((r) => r.dataset.day==='2026-03-28') && ${qa("day-row")}.find((r) => r.dataset.day==='2026-03-29').querySelector('[data-testid="day-work"]').textContent==='6 h'`));
  await p.shot(SHOTS, "t1-manager-employee-sessions");
  await p.eval(`(()=>{ ${q("filter-from")}.value='2026-03-25'; ${q("filter-to")}.value='2026-03-27'; ${q("apply-filter")}.click(); })()`);
  check("M12 the date filter narrows the list to the sessions in that range", await p.waitFor(`${qa("session-row")}.length===2`));
  await p.eval(`${q("filters")}.querySelector('button.link').click()`);
  check("M13 clearing the filter restores the list", await p.waitFor(`${qa("session-row")}.length===8`) && await p.eval(`!!${q("end-of-list")}`));
  // session detail: the break
  await p.eval(`${rowOf(2)}.querySelector('[data-testid="open-session"]').click()`);
  check("M14 the break session opens with its events and segments", await p.waitFor(`${qa("event")}.length===4 && ${qa("segment")}.length===3`) && await p.eval(`${text("session-title")}.includes('25 Mar 2026')`));
  check("M15 the manager sees the break but not the employee's note", await p.eval(`${qa("event")}.some((e) => e.innerText.includes('Break started') && e.innerText.includes('visible to the employee only')) && !document.body.innerText.includes('Lunch')`));
  check("M16 recorded work 7 h 20 min, breaks 45 min, received time shown", await p.eval(`${text("s-work")}==='7 h 20 min' && ${text("s-breaks")}==='45 min' && ${text("s-received")}.includes('2026')`));
  await p.shot(SHOTS, "t2-manager-session-detail");
  // midnight, DST, open, interruption
  const open = async (n) => { await p.eval(`history.back()`); await p.waitFor(`${qa("session-row")}.length===8`); await p.eval(`${rowOf(n)}.querySelector('[data-testid="open-session"]').click()`); await p.waitFor(`!!${q("session-title")}`); };
  check("M16b no stray 'null' or 'undefined' text is rendered on the detail page", await p.waitFor(`!!${q("telemetry")} && !document.querySelector('[data-testid="loading"]')`) && await p.eval(`!/\\bnull\\b|undefined/.test(document.getElementById('app').innerText)`), await p.eval(`(document.getElementById('app').innerText.match(/.{0,40}(\\bnull\\b|undefined).{0,40}/)||[''])[0]`));
  await open(3);
  check("M17 a session across midnight is split between local days (1 h 30 min and 1 h 15 min)", await p.waitFor(`${qa("split-day")}.length===2`) && await p.eval(`${qa("split-day")}.map((r) => r.innerText.replace(/\\s+/g,' ')).join('|')`).then((t) => /26 Mar 2026 1 h 30 min\|.*27 Mar 2026 1 h 15 min/.test(t), () => false));
  await open(4);
  check("M18 the DST-change session shows 4 h of real time on one 23-hour Berlin day, with its clock times in IST (23:30 UTC = 05:00 IST, 03:30 UTC = 09:00 IST: the offset is fixed, so DST changes nothing)", await p.waitFor(`${qa("split-day")}.length===1`) && await p.eval(`${text("s-work")}==='4 h' && ${text("s-in")}.endsWith('IST') && ${text("s-out")}.endsWith('IST') && ${text("s-in")}.includes('29 Mar 2026, 05:00:00') && ${text("s-out")}.includes('29 Mar 2026, 09:00:00') && document.body.innerText.includes('Europe/Berlin')`));
  await open(5);
  check("M19 the unfinished session explains itself and does not invent a clock-out", await p.waitFor(`!!${q("open-note")}`) && await p.eval(`${text("s-out")}.startsWith('not recorded') && ${text("s-work")}==='0 min' && ${text("open-note")}.includes('does not count the open time')`));
  await open(6);
  check("M20 the known interruption is a segment that is not work, and its system note is visible", await p.waitFor(`${qa("segment")}.some((s) => s.dataset.kind==='interruption')`) && await p.eval(`${text("s-interruptions")}==='1 h' && ${text("s-work")}==='7 h' && ${text("coverage")}.includes('60 of 420 work minutes')`));
  await open(7);
  check("M21 an interruption of unknown length is flagged on the page", await p.waitFor(`!!${q("unknown-note")}`) && await p.eval(`${text("unknown-note")}.includes('may include time that was not worked')`));
  // tampering through the address bar
  await go(p, `#/w/${SUPPORT}/e/${ANA}`);
  check("M22 in Support (where Maya is only an employee) Ana's sessions are refused and none are shown", await p.waitFor(`!!${q("problem")}`) && await p.eval(`${qa("session-row")}.length===0`));
  await go(p, `#/w/${DESIGN}/s/${SID(10)}`);
  check("M23 Ana's Support session cannot be opened under Design (by changing the id)", await p.waitFor(`!!${q("problem")}`) && await p.eval(`!${q("s-work")}`));
  await go(p, `#/w/${DESIGN}/s/${SID(1)}`);
  await p.waitFor(`!!${q("session-title")}`);
  await go(p, `#/w/${SUPPORT}/s/${SID(1)}`);
  check("M24 a session shown under a workspace it is not recorded in is not displayed", await p.waitFor(`!!${q("problem")}`) && await p.eval(`!${q("s-work")} && document.body.innerText.includes('not recorded in this workspace')`));
  await go(p, `#/w/${DESIGN}/e/not-an-id`);
  check("M25 a malformed employee id is rejected", await p.waitFor(`!!${q("problem")}`));
  // Maya's own view in Support (employee there): goes to her own page
  await go(p, `#/w/${SUPPORT}/time`);
  check("M26 in Support, where Maya is an employee, the Time tab opens her own sessions only", await p.waitFor(`${qa("session-row")}.length===1`) && await p.eval(`${text("employee-title")}==='Your sessions' && !${q("team-member")}`));
  // layouts
  await go(p, `#/w/${DESIGN}/e/${ELI}`); await p.waitFor(`${qa("session-row")}.length===8`);
  await p.send("Emulation.setDeviceMetricsOverride", { width: 1280, height: 900, deviceScaleFactor: 1, mobile: false });
  check("M27 wide layout (1280 px): no horizontal page scroll", await noOverflow(p));
  await p.send("Emulation.setDeviceMetricsOverride", { width: 390, height: 800, deviceScaleFactor: 1, mobile: true }); await sleep(250);
  check("M28 narrow layout (390 px): the page does not overflow; wide tables scroll inside their own container", await noOverflow(p) && await p.eval(`!!document.querySelector('.scroll') && document.querySelector('.scroll').scrollWidth >= document.querySelector('.scroll').clientWidth`));
  await p.shot(SHOTS, "t3-narrow-sessions");
  await p.send("Emulation.clearDeviceMetricsOverride");
  // keyboard
  p = await login("maya"); await go(p, `#/w/${DESIGN}`); await p.waitFor(`!!${q("tab-time")}`);
  let reached = false;
  for (let i = 0; i < 14 && !reached; i++) { await p.send("Input.dispatchKeyEvent", { type: "keyDown", key: "Tab", code: "Tab", windowsVirtualKeyCode: 9 }); await p.send("Input.dispatchKeyEvent", { type: "keyUp", key: "Tab", code: "Tab", windowsVirtualKeyCode: 9 }); reached = await p.eval(`document.activeElement && document.activeElement.dataset.testid==='tab-time'`); }
  check("M29 the keyboard reaches the Sessions & timesheets tab, and the focus indicator is visible", reached && await p.eval(`getComputedStyle(document.activeElement).outlineStyle !== 'none' && parseFloat(getComputedStyle(document.activeElement).outlineWidth) >= 2`));
  await p.send("Input.dispatchKeyEvent", { type: "keyDown", key: "Enter", code: "Enter", windowsVirtualKeyCode: 13, text: "\r" }); await p.send("Input.dispatchKeyEvent", { type: "keyUp", key: "Enter", code: "Enter", windowsVirtualKeyCode: 13 });
  check("M30 Enter opens it (links are real links)", await p.waitFor(`${qa("team-member")}.length===3`));

  // =============================== employee: Eli
  p = await login("eli"); await go(p, `#/w/${DESIGN}`);
  await p.eval(`${q("tab-time")}.click()`);
  check("E1 an employee who opens Sessions & timesheets lands on their own page", await p.waitFor(`${qa("session-row")}.length===8`) && await p.eval(`${text("employee-title")}==='Your sessions' && !${q("team-member")}`));
  check("E2 the same totals appear for the employee as for the manager", await p.waitFor(`${text("sheet-total")}.includes('40 h 5 min')`));
  await p.shot(SHOTS, "t4-employee-own-sessions");
  await p.eval(`${qa("session-row")}.find((r) => r.dataset.id==='${SID(2)}').querySelector('[data-testid="open-session"]').click()`);
  check("E3 the employee sees their own break note", await p.waitFor(`${qa("event")}.length===4`) && await p.eval(`${qa("event")}.some((e) => e.innerText.includes('Break started') && e.innerText.includes('Lunch'))`));
  await go(p, `#/w/${DESIGN}/e/${ANA}`);
  check("E4 a peer's page (Ana) is refused: no sessions", await p.waitFor(`!!${q("problem")}`) && await p.eval(`${qa("session-row")}.length===0`));
  await go(p, `#/w/${DESIGN}/s/${SID(8)}`);
  check("E5 a peer's session id is refused", await p.waitFor(`!!${q("problem")}`) && await p.eval(`!${q("s-work")}`));
  await go(p, `#/w/${SUPPORT}/time`);
  check("E6 a workspace the employee does not belong to is refused", await p.waitFor(`!!${q("problem")}`));
  await go(p, `#/w/${DESIGN}/e/${ELI}`); await p.waitFor(`${qa("session-row")}.length===8`);
  check("E7 there are no controls to start, stop, resume or recover a session, or to edit a record", await p.eval(`![...document.querySelectorAll('button, a')].some((b) => /clock|start session|stop session|resume|recover|edit|delete/i.test(b.textContent))`));
  check("E8 the page says it is device-reported, not a live feed, and never shows an online/offline status", await p.eval(`document.body.innerText.includes('not a live feed') && document.body.innerText.includes('not tamper-proof') && !${qa("state")}.some((s) => /online|offline|inactive|idle/i.test(s.textContent))`));

  // =============================== employee in two workspaces: Ana (Support is New York)
  p = await login("ana"); await go(p, `#/w/${SUPPORT}/time`);
  check("A1 Ana's Support page shows IST times (13:00-17:00 UTC = 18:30 to 22:30 IST) while its days stay America/New_York days, and says so", await p.waitFor(`${qa("session-row")}.length===1`) && await p.eval(`${qa("session-row")}[0].innerText.includes('18:30 to 22:30') && document.body.innerText.includes('America/New_York') && document.body.innerText.includes('IST')`));
  await go(p, `#/w/${DESIGN}/time`);
  check("A2 her Design page lists only her 2 Design sessions (not the Support one)", await p.waitFor(`${qa("session-row")}.length===2`));
} catch (e) { check("run completed without an unexpected error", false, String(e && e.stack || e)); }
finally { await chrome.close(); }
console.log(`\n${total - failed}/${total} sessions-and-timesheets browser checks passed`);
process.exit(failed ? 1 : 0);
