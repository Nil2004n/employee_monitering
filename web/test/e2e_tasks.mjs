// Acceptance journey for Phase 3c in real Chromium against the local demo gateway: manager publishes a task -> employee submits -> manager requests changes ->
// employee submits a new revision -> manager accepts; plus a stale tab, a peer and another manager refused, markup-like input shown as text, links validated.
// Usage: node test/e2e_tasks.mjs [screenshotDir]. Synthetic data only.
import { readFileSync, mkdirSync } from "node:fs";
import { launchChrome, newPage, sleep } from "./cdp.mjs";
const D = "/tmp/hub-demo"; const BASE = `http://127.0.0.1:${readFileSync(`${D}/port`, "utf8").trim()}`; const PW = JSON.parse(readFileSync(`${D}/passwords.json`, "utf8"));
const SHOTS = process.argv[2]; if (SHOTS) mkdirSync(SHOTS, { recursive: true });
const DESIGN = "00000000-0000-4000-8000-0000000000b1", SUPPORT = "00000000-0000-4000-8000-0000000000b2";
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const chrome = await launchChrome({ port: 9339, profile: "/tmp/hub-chrome-tasks" });
const q = (t) => `document.querySelector('[data-testid="${t}"]')`, qa = (t) => `[...document.querySelectorAll('[data-testid="${t}"]')]`;
async function login(who) { const p = await newPage(chrome); await p.send("Page.navigate", { url: BASE + "/" }); await p.waitFor(`!!${q("email")}`); await p.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(who + "@example.test")}; ${q("password")}.value=${JSON.stringify(PW[who + "@example.test"])}; ${q("signin")}.click(); })()`); await p.waitFor(`!!${q("workspace-list")}`); return p; }
const go = async (p, h) => { await p.eval(`location.hash=${JSON.stringify(h)}`); await sleep(250); };
// opening the same address again does not reload a hash route, so leave it first (as a reader navigating away and back would)
const reopen = async (p, h) => { await go(p, '#/'); await go(p, h); };
const fill = (p, pairs) => p.eval(`(()=>{ ${pairs.map(([t, v]) => `{ const e = ${q(t)}; e.value = ${JSON.stringify(v)}; e.dispatchEvent(new Event('input', {bubbles:true})); }`).join("")} })()`);
const TITLE = `Quarterly <img src=x onerror="window.__x=1"> plan`, BODY = `Write the plan. <script>window.__x=1</script> & "quotes"`;
let taskUrl;
try {
  let m = await login("maya"); await go(m, `#/w/${DESIGN}/tasks`);
  check("T1 the manager's task list shows the workspace's five tasks, with assignees and deadlines in the workspace timezone", await m.waitFor(`${qa("task-row")}.length===5`) && await m.eval(`${qa("task-row")}.every((r) => r.innerText.includes('eli@') || r.innerText.includes('ana@')) && document.body.innerText.includes('Europe/Berlin')`));
  check("T2 a submitted task is flagged for the manager", await m.eval(`${qa("task-row")}.find((r) => r.dataset.state==='submitted').innerText.includes('Needs your review')`));
  await m.eval(`${q("filter-state")}.value='submitted'; ${q("filter-state")}.dispatchEvent(new Event('change'))`);
  check("T3 the state filter narrows the list", await m.waitFor(`${qa("task-row")}.length===1`)); await m.eval(`${q("filter-state")}.value=''; ${q("filter-state")}.dispatchEvent(new Event('change'))`); await m.waitFor(`${qa("task-row")}.length===5`);
  await m.eval(`${q("new-task")}.querySelector('summary').click()`);
  await fill(m, [["new-task-title", TITLE], ["new-task-body", BODY], ["new-task-deadline", "2099-01-05T10:00"]]);
  await m.eval(`(()=>{ const s = ${q("new-task-assignee")}; s.value = [...s.options].find((o) => o.text.includes('eli@')).value; })()`);
  await m.eval(`${q("publish-task")}.click()`);
  check("A1 the manager publishes a task for Eli with a deadline", await m.waitFor(`!!${q("task-published")} && ${qa("task-row")}.length===6`));
  check("A2 markup-like text in the title is shown as text and nothing runs", await m.eval(`!document.querySelector('#app img') && window.__x===undefined && ${qa("open-task")}.some((a) => a.textContent.includes('<img src=x onerror='))`));
  await m.shot(SHOTS, "k1-manager-task-list");
  await m.eval(`${qa("open-task")}.find((a) => a.textContent.includes('Quarterly')).click()`); await m.waitFor(`!!${q("task-title")}`); taskUrl = await m.eval(`location.hash`);
  check("A3 the task page shows instructions as text, the state, and the deadline with its timezone", await m.eval(`${q("task-instructions")}.textContent.includes('<script>window.__x=1</script>') && ${q("task-state")}.textContent==='Assigned' && ${q("task-deadline")}.textContent.includes('Europe/Berlin') && !${q("submit-form")} && !${q("review-form")}`));
  // employee
  let e = await login("eli"); await go(e, `#/w/${DESIGN}/tasks`);
  check("A4 Eli sees only their own tasks (4), without assignee columns, and not other people's", await e.waitFor(`${qa("task-row")}.length===4`) && await e.eval(`!${q("new-task")} && !document.body.innerText.includes('ana@')`));
  await go(e, taskUrl); await e.waitFor(`!!${q("submit-form")}`);
  await fill(e, [["submit-note", "First draft <b>bold?</b>"], ["submit-links", "http://insecure.example/work"]]); await e.eval(`${q("submit-revision")}.click()`);
  check("A5 an http link is refused in the form and nothing is submitted", await e.waitFor(`!!${q("problem")}`) && await e.eval(`${q("problem")}.textContent.includes('https://') && ${qa("revision")}.length===0`));
  await fill(e, [["submit-links", "https://example.org/work?id=1\njavascript:alert(1)"]]); await e.eval(`${q("submit-revision")}.click()`);
  check("A6 a javascript: link is refused too", await e.waitFor(`!!${q("problem")}`) && await e.eval(`${qa("revision")}.length===0`));
  await fill(e, [["submit-links", "https://example.org/work?id=1\nhttps://example.org/second"]]); await e.eval(`${q("submit-revision")}.click()`);
  check("A7 with https links the submission is recorded as revision 1 and the task is awaiting review", await e.waitFor(`${qa("revision")}.length===1`) && await e.eval(`${q("task-state")}.textContent.includes('awaiting review') && !${q("submit-form")}`));
  check("A8 the note is text; the links are safe anchors (https, noopener, new tab) and the page says they are not checked", await e.eval(`${q("rev-note")}.textContent==='First draft <b>bold?</b>' && !document.querySelector('#app b') && ${qa("work-link")}.length===2 && ${qa("work-link")}.every((a) => a.href.startsWith('https://') && a.rel.includes('noopener') && a.target==='_blank') && document.body.innerText.includes('does not open or check them')`));
  // manager reviews
  await reopen(m, taskUrl); await m.waitFor(`!!${q("review-form")}`);
  check("A9 the manager sees revision 1 and a review form, with the note that feedback is private", await m.eval(`${qa("revision")}.length===1 && ${q("review-form")}.innerText.includes('private')`));
  await m.eval(`${q("submit-review")}.click()`);
  check("A10 requesting changes without a reason is refused", await m.waitFor(`!!${q("problem")}`) && await m.eval(`${q("task-state")}.textContent.includes('awaiting review')`));
  await fill(m, [["review-feedback", "Please add the risks section <i>first</i>."]]); await m.eval(`${q("submit-review")}.click()`);
  check("A11 the manager requests changes with private feedback; the task state follows", await m.waitFor(`${q("task-state")}.textContent==='Changes requested' && !${q("review-form")}`) && await m.eval(`${q("feedback")}.textContent==='Please add the risks section <i>first</i>.' && ${q("decision")}.textContent.includes('Changes requested')`));
  // stale tab: two Eli pages open on the same task state
  let e2 = await login("eli"); await go(e2, taskUrl); await e2.waitFor(`!!${q("submit-form")}`);
  await reopen(e, taskUrl); await e.waitFor(`!!${q("submit-form")}`);
  check("A12 the employee sees the manager's feedback and a form for a new revision, with the earlier revision kept", await e.eval(`${q("feedback")}.textContent.includes('risks section') && ${q("submit-form")}.innerText.includes('Submit a new revision (2)') && ${qa("revision")}.length===1`));
  await fill(e, [["submit-note", "Second draft with the risks section."], ["submit-links", "https://example.org/work?id=2"]]); await e.eval(`${q("submit-revision")}.click()`);
  check("A13 the new revision is added after the first; the reviewed one is untouched", await e.waitFor(`${qa("revision")}.length===2`) && await e.eval(`${qa("revision")}[0].querySelector('[data-testid="review"]') && !${qa("revision")}[1].querySelector('[data-testid="review"]') && ${q("task-state")}.textContent.includes('awaiting review')`));
  await fill(e2, [["submit-note", "A second tab that is out of date."]]); await e2.eval(`${q("submit-revision")}.click()`);
  check("A14 a stale tab cannot add another revision: it is told the task changed", await e2.waitFor(`!!${q("problem")}`) && await e2.eval(`${q("problem")}.textContent.includes('changed since you opened it')`));
  await reopen(m, taskUrl); await m.waitFor(`${qa("revision")}.length===2`);
  check("A15 the manager sees exactly two revisions (the stale attempt created none) and the earlier decision", await m.eval(`${qa("revision")}.length===2 && ${qa("decision")}.length===1`));
  await fill(m, [["review-feedback", "Good."]]); await m.eval(`${q("review-decision")}.value='accepted'; ${q("submit-review")}.click()`);
  check("A16 the manager accepts revision 2: both reviews are shown in order and the task is closed", await m.waitFor(`${q("task-state")}.textContent==='Accepted' && ${qa("decision")}.length===2`) && await m.eval(`${qa("decision")}[0].textContent.includes('Changes requested') && ${qa("decision")}[1].textContent.includes('Accepted') && !!${q("closed-note")} && !${q("review-form")}`));
  await m.eval(`${q("task-title")}.scrollIntoView()`); await m.shot(SHOTS, "k2-task-accepted");
  await reopen(e, taskUrl); await e.waitFor(`${qa("revision")}.length===2`);
  check("A17 the employee sees the accepted task with the full history and feedback; no form remains", await e.eval(`${q("task-state")}.textContent==='Accepted' && ${qa("feedback")}.length===2 && !${q("submit-form")}`));
  // others
  let a = await login("ana"); await go(a, taskUrl);
  check("P1 a same-workspace peer who opens the task link is refused: no task, no feedback", await a.waitFor(`!!${q("problem")}`) && await a.eval(`!${q("task-title")} && !document.body.innerText.includes('risks section')`));
  await go(a, `#/w/${DESIGN}/tasks`);
  check("P2 the peer's own list holds only their tasks, with the overdue one flagged", await a.waitFor(`${qa("task-row")}.length===2`) && await a.eval(`${qa("task-row")}.find((r) => r.innerText.includes('Logo variants')).innerText.includes('Overdue') && !document.body.innerText.includes('Quarterly')`));
  let s = await login("sam"); await go(s, taskUrl);
  check("P3 the manager of another workspace is refused", await s.waitFor(`!!${q("problem")}`) && await s.eval(`!${q("task-title")}`));
  await go(s, `#/w/${SUPPORT}/t/${taskUrl.split("/").pop()}`);
  check("P4 the same task id under a workspace it does not belong to shows nothing", await s.waitFor(`!!${q("problem")}`) && await s.eval(`!${q("task-title")}`));
  // layout and keyboard
  await e.send("Emulation.setDeviceMetricsOverride", { width: 390, height: 800, deviceScaleFactor: 1, mobile: true }); await sleep(250);
  check("N1 narrow layout: the task page fits without page-level horizontal scroll", await e.eval(`document.documentElement.scrollWidth <= window.innerWidth + 1`));
  await e.send("Emulation.clearDeviceMetricsOverride");
  await go(m, `#/w/${DESIGN}/tasks`); await m.waitFor(`!!${q("new-task")}`); await m.eval(`${q("new-task")}.open = true`);
  check("K1 every form control has a label", await m.eval(`[...${q("new-task")}.querySelectorAll('input, textarea, select')].every((i) => document.querySelector('label[for="' + i.id + '"]'))`));
  check("K2 no agent controls and no edit or delete of a task exist anywhere", await m.eval(`![...document.querySelectorAll('button, a')].some((b) => /clock|start session|stop session|resume|recover|delete task|edit task/i.test(b.textContent))`));
} catch (err) { check("run completed without an unexpected error", false, String(err && err.stack || err)); }
finally { await chrome.close(); }
console.log(`\n${total - failed}/${total} task-workflow browser checks passed`); process.exit(failed ? 1 : 0);
