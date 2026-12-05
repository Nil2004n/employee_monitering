// Live board in real Chromium against the local demo (after web/dev/up.sh): the Owner sees who is working, on a break or finished with honest wording; a Collaborator has no Live tab and gets
// a plain refusal at the address; a break reason never reaches the page; Refresh shows a new update; leaving the page stops the polling.
import { readFileSync } from "node:fs";
import pg from "pg";
import { launchChrome, newPage, sleep } from "./cdp.mjs";
const D = process.env.HUB_DIR || "/tmp/hub-demo"; const BASE = `http://127.0.0.1:${readFileSync(`${D}/port`, "utf8").trim()}`; const PW = JSON.parse(readFileSync(`${D}/passwords.json`, "utf8"));
const DESIGN = "00000000-0000-4000-8000-0000000000b1", T = "00000000-0000-4000-8000-0000000000a1";
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const q = (t) => `document.querySelector('[data-testid="${t}"]')`, qa = (t) => `[...document.querySelectorAll('[data-testid="${t}"]')]`;
const db = new pg.Client({ connectionString: process.env.DATABASE_URL || `postgres://postgres@localhost/postgres?host=${D}` }); await db.connect();
const sid = (n) => `00000000-0000-4000-8000-00000009${String(n).padStart(4, "0")}`;
await db.query(`delete from session_events where session_id::text like '00000000-0000-4000-8000-00000009%'; delete from work_sessions where id::text like '00000000-0000-4000-8000-00000009%'`);
const sess = (n, emp, dev, mins, out, recv) => db.query(`insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at,clock_out_at,created_at) values ($1::uuid,$2::uuid,$3::uuid,$4::uuid,$5::uuid, now()-($6::int*interval '1 minute'), case when $7::int is null then null else now()-($7::int*interval '1 minute') end, now()-($8::int*interval '1 minute'))`, [sid(n), T, DESIGN, emp, dev, mins, out, recv]);
const ev = (n, type, mins, recv, reason = null) => db.query(`insert into session_events(id,session_id,type,reason,at,created_at) values (gen_random_uuid(),$1::uuid,$2::text,$3::text,now()-($4::int*interval '1 minute'), now()-($5::int*interval '1 minute'))`, [sid(n), type, reason, mins, recv]);
const C = (n) => `00000000-0000-4000-8000-0000000000c${n}`;
await sess(1, C(2), "00000000-0000-4000-8000-0000000000f1", 30, null, 30); await ev(1, "CLOCK_IN", 30, 30);                                          // eli: open, live
await sess(2, C(3), "00000000-0000-4000-8000-0000000000f2", 90, null, 90); await ev(2, "CLOCK_IN", 90, 90); await ev(2, "BREAK_START", 5, 5, "SECRET-BREAK-REASON"); // ana: on a break
const chrome = await launchChrome({ port: 9351, profile: "/tmp/hub-chrome-live" });
const login = async (p, email) => { await p.send("Page.navigate", { url: BASE + "/" }); await p.waitFor(`!!${q("email")}`); await p.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(email)}; ${q("password")}.value=${JSON.stringify(PW[email])}; ${q("signin")}.click(); })()`); await p.waitFor(`!!${q("workspace-list")}`); };
try {
  const p = await newPage(chrome); await login(p, "maya@example.test");
  await p.eval(`location.hash='#/w/${DESIGN}'`); await p.waitFor(`!!${q("tab-live")} && !${q("tab-live")}.hidden`);
  check("the Owner sees a Live tab", true);
  await p.eval(`${q("tab-live")}.click()`); await p.waitFor(`!!${q("live")}`);
  const rows = await p.eval(`JSON.stringify(${qa("live-row")}.map(r=>[r.dataset.email, r.dataset.state, r.querySelector('[data-testid=live-source]').textContent]))`);
  const m = new Map(JSON.parse(rows).map((r) => [r[0], r]));
  check("every member appears (Owner, both Collaborators)", m.size === 3 && m.has("maya@example.test") && m.has("eli@example.test") && m.has("ana@example.test"), rows);
  check("Eli is Working and was received live; Ana is On a break; Maya has no recent session", m.get("eli@example.test")[1] === "working" && m.get("eli@example.test")[2] === "live" && m.get("ana@example.test")[1] === "on_break" && m.get("maya@example.test")[1] === "no_recent_session", rows);
  const text = await p.eval(`document.body.innerText`);
  check("the break reason is nowhere on the page", !text.includes("SECRET-BREAK-REASON"));
  check("the page says silence is not a stop, and shows when it was updated", /does not mean a session stopped/.test(text) && /Updated \d\d:\d\d/.test(text));
  check("each reported row shows the device time and when it was received", /device time/.test(text) && /received (just now|\d+ min ago)/.test(text));
  check("a Logs column is shown for every row (nothing uploaded yet for these sessions)", await p.eval(`${qa("live-row")}.every(r=>!!r.querySelector('[data-testid=live-logs]'))`));
  check("the page has no footer", await p.eval(`!document.querySelector('footer')`));
  // a new update appears on Refresh
  await ev(2, "RESUME", 0, 0);
  await p.eval(`${q("live-refresh")}.click()`); await sleep(700);
  check("after Ana resumes, Refresh shows her Working", await p.eval(`${qa("live-row")}.find(r=>r.dataset.email==='ana@example.test').dataset.state==='working'`));
  // a long silence is not a stop
  await db.query(`update session_events set at = now() - interval '30 hours', created_at = now() - interval '30 hours' where session_id = $1`, [sid(1)]); await db.query(`update work_sessions set clock_in_at = now() - interval '30 hours' where id = $1`, [sid(1)]);
  await p.eval(`${q("live-refresh")}.click()`); await sleep(700);
  check("an open session silent for over 12 hours stays Working with a neutral note (never Finished or Offline)", await p.eval(`(()=>{const r=${qa("live-row")}.find(r=>r.dataset.email==='eli@example.test'); return r.dataset.state==='working' && /does not mean the session stopped/.test(r.innerText);})()`));
  // polling stops when leaving the page
  const calls = []; await p.send("Network.enable"); p.on("Network.requestWillBeSent", (e) => { if (e.request.url.includes("mon_live_board")) calls.push(1); });
  await p.eval(`location.hash='#/w/${DESIGN}/people'`); await p.waitFor(`!!${q("people")}`); calls.length = 0; await sleep(1500);
  check("leaving the Live page leaves nothing polling", calls.length === 0);
  // Collaborator
  const p2 = await newPage(chrome); await login(p2, "eli@example.test");
  await p2.eval(`location.hash='#/w/${DESIGN}'`); await sleep(1200);
  check("a Collaborator has no Live tab", await p2.eval(`!${q("tab-live")} || ${q("tab-live")}.hidden`));
  await p2.eval(`location.hash='#/w/${DESIGN}/live'`); await sleep(1500);
  const t2 = await p2.eval(`document.body.innerText`);
  check("... and the address shows a refusal with no names or rows", !(await p2.eval(`!!${q("live-row")}`)) && /monitoring access|not available|not permitted|no access/i.test(t2) && !t2.includes("ana@example.test"), t2.slice(0, 200));
} catch (err) { check("run completed without an unexpected error", false, String(err && err.stack || err)); }
finally { await db.query(`delete from session_events where session_id::text like '00000000-0000-4000-8000-00000009%'; delete from work_sessions where id::text like '00000000-0000-4000-8000-00000009%'`); await db.end(); await chrome.close(); }
console.log(`\n${total - failed}/${total} live-board browser checks passed`); process.exit(failed ? 1 : 0);
