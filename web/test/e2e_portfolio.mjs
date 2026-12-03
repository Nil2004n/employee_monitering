// Acceptance journey for Phase 3d in real Chromium against the local demo gateway: an employee drafts a portfolio entry, previews exactly what would be public,
// publishes it (locally), an anonymous visitor sees only those fields, the employee unpublishes it, and anonymous access is denied again. Also the private
// profile under the workspace rule, the database publishing switch, and direct requests. Usage: node test/e2e_portfolio.mjs [screenshotDir]. Synthetic data only.
import { readFileSync, mkdirSync } from "node:fs";
import { execFileSync } from "node:child_process";
import { launchChrome, newPage, sleep } from "./cdp.mjs";
const D = "/tmp/hub-demo"; const BASE = `http://127.0.0.1:${readFileSync(`${D}/port`, "utf8").trim()}`; const PW = JSON.parse(readFileSync(`${D}/passwords.json`, "utf8"));
const SHOTS = process.argv[2]; if (SHOTS) mkdirSync(SHOTS, { recursive: true });
const DESIGN = "00000000-0000-4000-8000-0000000000b1", ELI = "00000000-0000-4000-8000-0000000000c2";
const DRAFT = "00000000-0000-4000-8000-00000000a002";
const setSwitch = (on) => execFileSync("psql", ["-X", "-q", "-h", D, "-U", "postgres", "-d", "postgres", "-c", `update portfolio_settings set publishing_enabled = ${on}`]);
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const chrome = await launchChrome({ port: 9340, profile: "/tmp/hub-chrome-portfolio" });
const q = (t) => `document.querySelector('[data-testid="${t}"]')`, qa = (t) => `[...document.querySelectorAll('[data-testid="${t}"]')]`;
async function login(who) { const p = await newPage(chrome); await p.send("Page.navigate", { url: BASE + "/" }); await p.waitFor(`!!${q("email")}`); await p.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(who + "@example.test")}; ${q("password")}.value=${JSON.stringify(PW[who + "@example.test"])}; ${q("signin")}.click(); })()`); await p.waitFor(`!!${q("workspace-list")}`); return p; }
async function visitor(hash = "#/p") { const p = await newPage(chrome); await p.send("Page.navigate", { url: BASE + "/" + hash }); await p.waitFor("document.readyState==='complete'"); await sleep(300); return p; }
const go = async (p, h) => { await p.eval(`location.hash=${JSON.stringify(h)}`); await sleep(250); };
const reopen = async (p, h) => { await go(p, "#/"); await go(p, h); };
const fill = (p, pairs) => p.eval(`(()=>{ ${pairs.map(([t, v]) => `{ const e = ${q(t)}; e.value = ${JSON.stringify(v)}; }`).join("")} })()`);
let newId;
try {
  let v = await visitor();
  check("V1 an anonymous visitor (no sign-in) sees the public portfolio with the one published entry", await v.waitFor(`!!${q("public-heading")} && ${qa("public-entry")}.length===1`) && await v.eval(`!${q("signin")} && ${q("public-title")}.textContent==='Design review checklist'`));
  check("V2 the public card shows the chosen name, the contribution labelled as the employee's own, and the manager-acceptance marker with its limits", await v.eval(`document.body.innerText.includes('by Eli (demo)') && ${q("public-contribution")}.parentElement.innerText.includes('written by the employee') && ${q("public-marker")}.textContent.includes('not written by the employee') && ${q("public-marker")}.textContent.includes('not a code or Git verification')`));
  check("V3 nothing private is on the page: no email, task text, feedback, timesheet, session or rating", await v.eval(`!/@|example\\.test|risks section|accessibility notes\\)|Plain text only|timesheet|screenshot|rating|session/i.test(document.getElementById('app').innerText)`));
  await v.shot(SHOTS, "p1-public-before");
  // employee
  let e = await login("eli"); await go(e, `#/w/${DESIGN}`); await e.eval(`${q("tab-profile")}.click()`);
  check("E1 the Profile tab opens the employee's own private profile with their reviewed work", await e.waitFor(`${q("profile-title")} && ${q("profile-title")}.textContent==='Your profile' && ${qa("history-row")}.length===3`) && await e.eval(`${qa("history-row")}.find((r) => r.dataset.state==='accepted').innerText.includes('2026')`));
  check("E2 the history says what 'accepted' means and shows no feedback text", await e.eval(`document.body.innerText.includes('not a Git or code verification') && !document.body.innerText.includes('risks section')`));
  check("E3 the portfolio section lists the published entry and the private draft, with their status", await e.waitFor(`${qa("entry")}.length===2`) && await e.eval(`${qa("entry-status")}.map((s) => s.textContent).sort().join('|')==='Draft (private)|Published'`));
  check("E4 the draft without a public name cannot be published and says why", await e.eval(`(()=>{ const d = ${qa("entry")}.find((x) => x.dataset.status==='draft'); return d.querySelector('[data-testid="publish"]').disabled && d.innerText.includes('Choose the name to show publicly'); })()`));
  // draft a new entry
  await fill(e, [["pf-name", "Eli (portfolio)"], ["pf-title", "Quarterly <u>plan</u> review"], ["pf-contribution", "I wrote the quarterly plan <i>review</i>."], ["pf-summary", "A summary with <script>window.__x=1</script> markup-like text."], ["pf-link", "http://insecure.example/x"]]);
  await e.eval(`${q("pf-task")}.value = [...${q("pf-task")}.options].find((o) => o.text.startsWith('Design review checklist')).value`);
  await e.eval(`${q("save-entry")}.click()`);
  check("D1 an http public link is refused in the form (https only)", await e.waitFor(`!!${q("problem")}`) && await e.eval(`${q("problem")}.textContent.includes('https://') && ${qa("entry")}.length===2`));
  await fill(e, [["pf-link", "https://example.org/portfolio/plan"]]); await e.eval(`${q("save-entry")}.click()`);
  check("D2 the entry is saved as a private draft and appears with an exact public preview", await e.waitFor(`${qa("entry")}.length===3 && !!${q("saved")}`) && await e.eval(`${qa("entry")}.find((x) => x.innerText.includes('Quarterly')).dataset.status==='draft'`));
  check("D3 the preview shows exactly the public fields; markup-like text is shown as text and nothing ran", await e.eval(`(()=>{ const c = ${qa("entry")}.find((x) => x.innerText.includes('Quarterly')); return c.querySelector('[data-testid="public-title"]').textContent==='Quarterly <u>plan</u> review' && c.innerText.includes('exactly what would become public') && !document.querySelector('#app u, #app i') && window.__x===undefined && c.querySelector('[data-testid="public-marker"]').textContent.includes('Accepted by a workspace manager'); })()`));
  let v2 = await visitor();
  check("V4 the anonymous visitor still sees only the original published entry: the draft is private", await v2.waitFor(`${qa("public-entry")}.length===1`) && await v2.eval(`!document.body.innerText.includes('Quarterly')`));
  newId = await e.eval(`${qa("entry")}.find((x) => x.innerText.includes('Quarterly')).querySelector('[data-testid="public-title"]').closest('article').dataset.id`);
  await visitor(`#/p/${newId}`).then(async (p) => check("V5 a direct request for the draft's public address returns nothing", await p.waitFor(`!!${q("public-missing")}`) && await p.eval(`!document.body.innerText.includes('Quarterly')`)));
  // publish
  await e.eval(`${qa("entry")}.find((x) => x.innerText.includes('Quarterly')).querySelector('[data-testid="publish"]').click()`);
  check("P1 the employee publishes with an explicit action: the entry is marked Published", await e.waitFor(`${qa("entry")}.find((x) => x.innerText.includes('Quarterly')).dataset.status==='published'`));
  let v3 = await visitor();
  check("V6 the anonymous visitor now sees the new entry with exactly the previewed fields", await v3.waitFor(`${qa("public-entry")}.length===2`) && await v3.eval(`${qa("public-title")}.some((t) => t.textContent==='Quarterly <u>plan</u> review') && !document.querySelector('#app u, #app i') && window.__x===undefined`));
  check("V7 the public page shows the accepted marker (the linked task was accepted by a manager) and a safe https link; no email appears", await v3.eval(`${qa("public-marker")}.some((m) => m.textContent.includes('Accepted by a workspace manager')) && ${qa("work-link")}.every((a) => a.href.startsWith('https://') && a.rel.includes('noopener')) && !/@/.test(document.getElementById('app').innerText)`));
  await v3.shot(SHOTS, "p3-public-published");
  await go(v3, `#/p/${newId}`);
  check("V8 the single public entry page shows the same fields", await v3.waitFor(`${qa("public-entry")}.length===1`) && await v3.eval(`${q("public-summary")}.textContent.includes('markup-like text')`));
  // edit unpublishes
  await e.eval(`${qa("entry")}.find((x) => x.innerText.includes('Quarterly')).querySelector('[data-testid="edit-entry"]').click()`);
  check("U1 editing a published entry warns that it unpublishes and returns it to draft on save", await e.eval(`${q("portfolio-form")}.innerText.includes('Editing a published entry unpublishes it')`));
  await fill(e, [["pf-title", "Quarterly plan review (v2)"]]); await e.eval(`${q("save-entry")}.click()`);
  check("U2 after the edit the entry is a draft again and is no longer public", await e.waitFor(`${qa("entry")}.find((x) => x.innerText.includes('(v2)')) && ${qa("entry")}.find((x) => x.innerText.includes('(v2)')).dataset.status==='draft'`));
  await reopen(v3, "#/p"); check("U3 the anonymous list is back to one entry", await v3.waitFor(`${qa("public-entry")}.length===1`));
  await e.eval(`${qa("entry")}.find((x) => x.innerText.includes('(v2)')).querySelector('[data-testid="publish"]').click()`); await e.waitFor(`${qa("entry")}.find((x) => x.innerText.includes('(v2)')).dataset.status==='published'`);
  await e.eval(`${qa("entry")}.find((x) => x.innerText.includes('(v2)')).querySelector('[data-testid="unpublish"]').click()`);
  check("U4 the employee unpublishes the entry", await e.waitFor(`${qa("entry")}.find((x) => x.innerText.includes('(v2)')).dataset.status==='draft'`));
  await reopen(v3, "#/p");
  check("U5 anonymous access to it is denied again: only the original entry is listed", await v3.waitFor(`${qa("public-entry")}.length===1`) && await v3.eval(`!document.body.innerText.includes('(v2)')`));
  await go(v3, `#/p/${newId}`); check("U6 ... and a direct request for it returns nothing", await v3.waitFor(`!!${q("public-missing")}`));
  // direct anonymous requests to private tables and owner functions
  const direct = await v3.eval(`(async()=>{ const cfg = (await import('/config.js')).config; const call = async (path, body) => { const r = await fetch(cfg.apiUrl + path, { method: body ? 'POST' : 'GET', headers: { apikey: cfg.anonKey, Authorization: 'Bearer ' + cfg.anonKey, 'Content-Type': 'application/json' }, body: body ? JSON.stringify(body) : undefined }); return r.status; }; return { table: await call('/rest/v1/portfolio_entries'), tasks: await call('/rest/v1/tasks'), mine: await call('/rest/v1/rpc/portfolio_mine', { p_workspace: '${DESIGN}' }), profile: await call('/rest/v1/rpc/profile_history', { p_workspace: '${DESIGN}', p_employee: '${ELI}' }) }; })()`);
  check("X1 anonymous direct requests to the private tables and to the owner's and profile functions are refused", Object.values(direct).every((s) => s === 401 || s === 403), JSON.stringify(direct));
  // manager and peer
  let m = await login("maya"); await go(m, `#/w/${DESIGN}/time`); await m.waitFor(`${qa("team-member")}.length===3`);
  await m.eval(`${qa("team-member")}.find((r) => r.innerText.includes('eli@')).querySelector('[data-testid="open-profile"]').click()`);
  check("M1 a manager reads the employee's work history in their workspace but not their portfolio", await m.waitFor(`${qa("history-row")}.length===3`) && await m.eval(`${q("profile-title")}.textContent==='Profile' && !${q("portfolio")} && !${q("publish")} && document.body.innerText.includes('Portfolio entries belong to the employee')`));
  let a = await login("ana"); await go(a, `#/w/${DESIGN}/p/${ELI}`);
  check("M2 a same-workspace peer who opens the profile link is refused", await a.waitFor(`!!${q("problem")}`) && await a.eval(`${qa("history-row")}.length===0 && !${q("portfolio")}`));
  let s = await login("sam"); await go(s, `#/w/${DESIGN}/p/${ELI}`);
  check("M3 the manager of another workspace is refused", await s.waitFor(`!!${q("problem")}`));
  // publishing switch
  setSwitch(false); await reopen(e, `#/w/${DESIGN}/profile`); await e.waitFor(`${qa("entry")}.length>=2`);
  check("G1 with publishing switched off in the database, the page says so and Publish is disabled", await e.eval(`!!${q("publish-switch")} && ${qa("publish")}.every((b) => b.disabled)`));
  setSwitch(true);
  // layout / keyboard
  await v3.send("Emulation.setDeviceMetricsOverride", { width: 390, height: 800, deviceScaleFactor: 1, mobile: true }); await go(v3, "#/p"); await sleep(250);
  check("N1 narrow layout: the public page fits without horizontal scroll", await v3.eval(`document.documentElement.scrollWidth <= window.innerWidth + 1`));
  await v3.send("Emulation.clearDeviceMetricsOverride");
  check("K1 every portfolio form control has a label", await e.eval(`[...${q("portfolio-form")}.querySelectorAll('input, textarea, select')].every((i) => document.querySelector('label[for="' + i.id + '"]'))`));
} catch (err) { check("run completed without an unexpected error", false, String(err && err.stack || err)); }
finally { try { setSwitch(true); } catch {} await chrome.close(); }
console.log(`\n${total - failed}/${total} private-profile and portfolio browser checks passed`); process.exit(failed ? 1 : 0);
