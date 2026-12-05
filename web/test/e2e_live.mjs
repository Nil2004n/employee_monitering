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
await db.query(`delete from evidence_batches where session_id::text like '00000000-0000-4000-8000-00000009%'; delete from session_events where session_id::text like '00000000-0000-4000-8000-00000009%'; delete from work_sessions where id::text like '00000000-0000-4000-8000-00000009%'`);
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
  // ---- polling rules with a fake clock (no real 20 s wait): one timer, stops on navigation, no requests while hidden, refresh on becoming visible, no duplicates on remount
  const poll = await p.eval(`(async () => {
    const live = await import('/live.js'); const api = await import('/api.js'); const out = {};
    let timers = new Map(), nextId = 1, hidden = false, visCb = new Set(), calls = 0;
    const origFetch = window.fetch; window.fetch = (...a) => { if (String(a[0]).includes('mon_live_board')) calls++; return origFetch(...a); };
    const env = { pollMs: 20000, hidden: () => hidden, setTimer: (f, ms) => { const id = nextId++; timers.set(id, { f, ms }); return id; }, clearTimer: (id) => timers.delete(id), onVisible: (f) => { visCb.add(f); return () => visCb.delete(f); } };
    const tick = () => [...timers.values()].forEach((t) => t.f());
    const host = document.createElement('div'); document.body.append(host);
    await live.livePage('${DESIGN}', host, env); out.afterMount = { timers: timers.size, interval: [...timers.values()][0].ms, calls };
    calls = 0; tick(); await new Promise((r) => setTimeout(r, 400)); out.afterTick = calls;
    calls = 0; hidden = true; tick(); tick(); await new Promise((r) => setTimeout(r, 300)); out.whileHidden = calls;
    hidden = false; calls = 0; visCb.forEach((f) => f()); await new Promise((r) => setTimeout(r, 400)); out.onVisible = calls;
    const host2 = document.createElement('div'); document.body.append(host2); await live.livePage('${DESIGN}', host2, env); out.afterSecondMount = timers.size;
    calls = 0; host.remove(); tick(); await new Promise((r) => setTimeout(r, 300)); out.afterFirstRemoved = { timers: timers.size, calls };
    host2.remove(); tick(); out.afterAllRemoved = timers.size; out.listeners = visCb.size;
    window.fetch = origFetch; return out; })()`);
  check("polling: mounting starts exactly one timer at the configured 20 s interval", poll.afterMount.timers === 1 && poll.afterMount.interval === 20000, JSON.stringify(poll));
  check("polling: a timer tick loads the board once", poll.afterTick === 1, JSON.stringify(poll));
  check("polling: nothing is requested while the tab is hidden", poll.whileHidden === 0, JSON.stringify(poll));
  check("polling: becoming visible again refreshes once", poll.onVisible === 1, JSON.stringify(poll));
  check("polling: mounting a second board does not leave two live timers (the first, no longer on screen, stops itself on its next tick)", poll.afterSecondMount === 2 && poll.afterFirstRemoved.timers === 1, JSON.stringify(poll));
  check("polling: a board that left the screen requests nothing and, once every board is gone, no timer or listener remains", poll.afterFirstRemoved.calls === 1 && poll.afterAllRemoved === 0 && poll.listeners === 0, JSON.stringify(poll));
  // ---- minute batches on a finished session, in IST, in the observed minute
  await db.query(`insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at,clock_out_at,created_at) values ($1::uuid,$2::uuid,$3::uuid,$4::uuid,'00000000-0000-4000-8000-0000000000f2'::uuid, now()-interval '40 minutes', now()-interval '30 minutes', now()-interval '39 minutes')`, [sid(7), T, DESIGN, C(3)]);
  await db.query(`insert into evidence_batches(id,session_id,tenant_id,workspace_id,employee_id,minute_start,minute_end,counts,created_at) select gen_random_uuid(), $1::uuid,$2::uuid,$3::uuid,$4::uuid, m, m + interval '1 minute', '{"telemetry":3,"probes":1}'::jsonb, case when m < date_trunc('minute', now()-interval '39 minutes') + interval '2 minutes' then m + interval '70 seconds' else now() - interval '5 minutes' end from generate_series(date_trunc('minute', now()-interval '40 minutes'), date_trunc('minute', now()-interval '37 minutes'), interval '1 minute') m`, [sid(7), T, DESIGN, C(3)]);
  await p.eval(`location.hash='#/w/${DESIGN}/s/${sid(7)}'`); await p.waitFor(`!!${q("minutes")} && ${qa("minute-row")}.length>0`, 15000);
  const mins = await p.eval(`JSON.stringify({ n: ${qa("minute-row")}.length, heads: ${qa("minute-heading")}.map(e=>e.textContent), minute: ${qa("minute-row")}.map(e=>e.dataset.minute), how: ${qa("minute-row")}.map(e=>e.children[3].textContent), text: ${q("minutes")}.innerText })`);
  const M = JSON.parse(mins);
  check("minute batches: four rows, filed under the minute observed", M.n === 4 && M.minute.every((x) => x.endsWith(":00.000Z") || x.endsWith(":00Z")), mins.slice(0, 300));
  check("minute headings are IST (UTC+05:30): each heading equals the UTC minute shifted by exactly 5 h 30 min", M.heads.every((hd, i) => { const d = new Date(M.minute[i]); const ist = new Date(d.getTime() + 330 * 60000); const pad = (n) => String(n).padStart(2, "0"); return hd === `${pad(ist.getUTCHours())}:${pad(ist.getUTCMinutes())} IST`; }), M.heads.join(","));
  check("receipt is shown separately and a minute that arrived after the session ended is not called live", M.how.includes("after clock-out") && M.how.some((x) => x.startsWith("live")), M.how.join("|"));
  check("the page names its zone and the session page's own times say IST", M.text.includes("IST") && await p.eval(`${q("zone-note")}.textContent.includes('IST')`) && await p.eval(`${q("s-in")}.textContent.endsWith('IST')`));
  const sp = await p.eval(`document.body.innerText`);
  check("the session summary no longer asserts 'after clock-out' for a receipt time it did not measure, and says when the session row arrived", /Session record first received/.test(sp) && /while the session was running: a live update/.test(sp));
  // ---- an Admin WITHOUT monitoring access
  await db.query(`insert into workspace_members(workspace_id,employee_id,role,monitoring_access) values ($1::uuid,$2::uuid,'manager',false) on conflict (workspace_id,employee_id) do update set role='manager', monitoring_access=false`, [DESIGN, C(6)]);
  const pn = await newPage(chrome); await login(pn, "newt@example.test");
  await pn.eval(`location.hash='#/w/${DESIGN}/s/${sid(7)}'`); await pn.waitFor(`!!${q("problem")} || !!${q("session-title")}`, 12000).catch(() => {}); await sleep(500);
  const nt = await pn.eval(`document.body.innerText`);
  check("an Admin without monitoring access gets a refusal for the session and sees no minutes or evidence", !(await pn.eval(`!!${q("minute-row")}`)) && !(await pn.eval(`!!${q("shot")}`)) && /not permitted|no access|do not have access|not available|cannot/i.test(nt), nt.slice(-300));
  const direct = await pn.eval(`(async()=>{ const api = await import('/api.js'); const out = {}; for (const [k, path] of Object.entries({ eli: '00000000-0000-4000-8000-0000000000d2/00000000-0000-4000-8000-000000000101/00000000-0000-4000-8000-000000000201.png' })) { try { await api.fetchEvidenceImage(path); out[k] = 200; } catch (e) { out[k] = e.status; } } return out; })()`);
  check("... and a direct request for a private screenshot object is refused (not 200)", direct.eli !== 200, JSON.stringify(direct));
  const pm = await newPage(chrome); await login(pm, "maya@example.test");
  const dm = await pm.eval(`(async()=>{ const api = await import('/api.js'); try { await api.fetchEvidenceImage('00000000-0000-4000-8000-0000000000d2/00000000-0000-4000-8000-000000000101/00000000-0000-4000-8000-000000000201.png'); return 200; } catch (e) { return e.status; } })()`);
  check("the Owner with monitoring access can fetch the same object directly", dm === 200, String(dm));
  await db.query(`update workspace_members set monitoring_access=false where workspace_id=$1::uuid and employee_id=$2::uuid`, [DESIGN, C(1)]);
  const dm2 = await pm.eval(`(async()=>{ const api = await import('/api.js'); try { await api.fetchEvidenceImage('00000000-0000-4000-8000-0000000000d2/00000000-0000-4000-8000-000000000101/00000000-0000-4000-8000-000000000201.png'); return 200; } catch (e) { return e.status; } })()`);
  check("monitoring access withdrawn: the very next direct request is refused", dm2 !== 200, String(dm2));
  await db.query(`update workspace_members set monitoring_access=true where workspace_id=$1::uuid and employee_id=$2::uuid`, [DESIGN, C(1)]);
  // ---- a Collaborator
  const p2 = await newPage(chrome); await login(p2, "eli@example.test");
  await p2.eval(`location.hash='#/w/${DESIGN}'`); await sleep(1200);
  check("a Collaborator has no Live tab", await p2.eval(`!${q("tab-live")} || ${q("tab-live")}.hidden`));
  await p2.eval(`location.hash='#/w/${DESIGN}/live'`); await sleep(1500);
  const t2 = await p2.eval(`document.body.innerText`);
  check("... and the address shows a refusal with no names or rows", !(await p2.eval(`!!${q("live-row")}`)) && /monitoring access|not available|not permitted|no access/i.test(t2) && !t2.includes("ana@example.test"), t2.slice(0, 200));
} catch (err) { check("run completed without an unexpected error", false, String(err && err.stack || err)); }
finally { await db.query(`delete from session_events where session_id::text like '00000000-0000-4000-8000-00000009%'; delete from evidence_batches where session_id::text like '00000000-0000-4000-8000-00000009%'; delete from work_sessions where id::text like '00000000-0000-4000-8000-00000009%'`); await db.end(); await chrome.close(); }
console.log(`\n${total - failed}/${total} live-board browser checks passed`); process.exit(failed ? 1 : 0);
