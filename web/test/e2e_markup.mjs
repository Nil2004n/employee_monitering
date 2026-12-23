// Integrated markup-safety check across the app (Phase 3): a temporary workspace whose NAME, announcement, task, submission note, review feedback and portfolio text
// all contain markup-like strings; every page that shows them must show them as text and run nothing. The temporary rows are removed afterwards.
import { readFileSync } from "node:fs";
import { execFileSync } from "node:child_process";
import { launchChrome, newPage, sleep } from "./cdp.mjs";
const D = "/tmp/hub-demo"; const BASE = `http://127.0.0.1:${readFileSync(`${D}/port`, "utf8").trim()}`; const PW = JSON.parse(readFileSync(`${D}/passwords.json`, "utf8"));
const psql = (sql) => execFileSync("psql", ["-X", "-q", "-At", "-h", D, "-U", "postgres", "-d", "postgres", "-v", "ON_ERROR_STOP=1", "-c", sql]).toString();
const ID = (n) => `00000000-0000-4000-8000-0000000fff${String(n).padStart(2, "0")}`;
const M = "<img src=x onerror=\"window.__x=1\"> & <b>bold</b> <script>window.__x=1</script> <u>u</u> <i>i</i>";
const S = '<b>x</b><img src=x onerror="window.__x=1">';   // short enough for the 60-character public name and 100-character portfolio title
const sq = (s) => s.replace(/'/g, "''");
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const cleanup = () => psql(`delete from portfolio_entries where id='${ID(8)}'; delete from task_reviews where id='${ID(7)}'; delete from task_submissions where id='${ID(6)}'; delete from tasks where id='${ID(5)}'; delete from announcements where id='${ID(4)}'; delete from workspace_members where workspace_id='${ID(1)}'; delete from workspace_settings where workspace_id='${ID(1)}'; delete from workspaces where id='${ID(1)}';`);
const chrome = await launchChrome({ port: 9341, profile: "/tmp/hub-chrome-markup" });
const q = (t) => `document.querySelector('[data-testid="${t}"]')`;
async function login(who) { const p = await newPage(chrome); await p.send("Page.navigate", { url: BASE + "/" }); await p.waitFor(`!!${q("email")}`); await p.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(who + "@example.test")}; ${q("password")}.value=${JSON.stringify(PW[who + "@example.test"])}; ${q("signin")}.click(); })()`); await p.waitFor(`!!${q("workspace-list")}`); return p; }
const go = async (p, h) => { await p.eval(`location.hash=${JSON.stringify(h)}`); await sleep(350); };
const clean = (p) => p.eval(`(()=>{ const a = document.getElementById('app'); return window.__x === undefined && !a.querySelector('img, script, b, u, i') && !document.getElementById('who').querySelector('*'); })()`);
try {
  cleanup().toString();
  psql(`insert into workspaces(id,tenant_id,code,name) values ('${ID(1)}','00000000-0000-4000-8000-0000000000a1','MARKUP-WS','${sq(M)}');
        insert into workspace_settings(workspace_id,timezone) values ('${ID(1)}','UTC');
        insert into workspace_members(workspace_id,employee_id,role) values ('${ID(1)}','00000000-0000-4000-8000-0000000000c1','manager'),('${ID(1)}','00000000-0000-4000-8000-0000000000c2','employee');
        insert into announcements(id,workspace_id,author_employee_id,title,body) values ('${ID(4)}','${ID(1)}','00000000-0000-4000-8000-0000000000c1','${sq(M)}','${sq(M)}');
        insert into tasks(id,workspace_id,assignee_employee_id,created_by_employee_id,title,instructions,state,revision_count) values ('${ID(5)}','${ID(1)}','00000000-0000-4000-8000-0000000000c2','00000000-0000-4000-8000-0000000000c1','${sq(M)}','${sq(M)}','changes_requested',1);
        insert into task_assignees(task_id,employee_id) select id, assignee_employee_id from tasks where id = '${ID(5)}';   -- a task written straight into the table needs the assignee row that task_create would have written
        insert into task_submissions(id,task_id,revision,note,links) values ('${ID(6)}','${ID(5)}',1,'${sq(M)}','["https://example.org/ok"]');
        insert into task_reviews(id,submission_id,decision,feedback,reviewer_employee_id) values ('${ID(7)}','${ID(6)}','changes_requested','${sq(M)}','00000000-0000-4000-8000-0000000000c1');
        insert into portfolio_entries(id,employee_id,workspace_id,task_id,display_name,title,contribution,summary,status) values ('${ID(8)}','00000000-0000-4000-8000-0000000000c2','${ID(1)}','${ID(5)}','${sq(S)}','${sq(S)}','${sq(M)}','${sq(M)}','draft');`);
  let m = await login("maya"); await m.waitFor(`!!${q("workspace-list")}`); await m.eval(`location.hash="#/workspaces"`); await m.waitFor(`!!${q("join-form")}`);
  check("K1 the workspace NAME with markup is shown as text on the landing page", await m.eval(`[...document.querySelectorAll('[data-testid="workspace"] h2 a')].some((a) => a.textContent.includes('<img src=x'))`) && await clean(m));
  await go(m, `#/w/${ID(1)}`);
  check("K2 the announcement title and body are text", await m.waitFor(`!!${q("feed")} && document.querySelectorAll('[data-testid="announcement"]').length===1`) && await m.eval(`${q("a-title")}.textContent===${JSON.stringify(M)} && ${q("a-body")}.textContent===${JSON.stringify(M)}`) && await clean(m));
  await go(m, `#/w/${ID(1)}/tasks`); await m.waitFor(`!!${q("tasks")}`);
  check("K3 the task list shows the markup-like title as text", await m.eval(`document.querySelector('[data-testid="open-task"]').textContent===${JSON.stringify(M)}`) && await clean(m));
  await go(m, `#/w/${ID(1)}/t/${ID(5)}`); await m.waitFor(`!!${q("task-title")}`);
  check("K4 the task page shows title, instructions, note and feedback as text", await m.eval(`${q("task-title")}.textContent===${JSON.stringify(M)} && ${q("task-instructions")}.textContent===${JSON.stringify(M)} && ${q("rev-note")}.textContent===${JSON.stringify(M)} && ${q("feedback")}.textContent===${JSON.stringify(M)}`) && await clean(m));
  let e = await login("eli"); await go(e, `#/w/${ID(1)}/profile`); await e.waitFor(`!!${q("portfolio")}`); await e.waitFor(`document.querySelectorAll('[data-testid="entry"]').length===1`);
  check("K5 the portfolio preview shows name, title, contribution and summary as text", await e.eval(`${q("public-title")}.textContent===${JSON.stringify(S)} && ${q("public-contribution")}.textContent===${JSON.stringify(M)} && ${q("public-summary")}.textContent===${JSON.stringify(M)}`) && await clean(e));
  await e.eval(`${q("edit-entry")}.click()`);
  check("K6 the editor fields hold the text literally", await e.eval(`${q("pf-title")}.value===${JSON.stringify(S)} && ${q("pf-summary")}.value===${JSON.stringify(M)}`) && await clean(e));
  await go(e, `#/w/${ID(1)}/tasks`); await e.waitFor(`!!${q("tasks")}`); await go(e, `#/w/${ID(1)}/t/${ID(5)}`); await e.waitFor(`!!${q("task-title")}`);
  check("K7 the employee's task page, with the new-revision form, shows the same text safely", await e.eval(`${q("feedback")}.textContent===${JSON.stringify(M)}`) && await clean(e));
  check("K8 nothing executed anywhere", await e.eval(`window.__x===undefined`) && await m.eval(`window.__x===undefined`));
} catch (err) { check("run completed without an unexpected error", false, String(err && err.stack || err)); }
finally { try { cleanup(); } catch {} await chrome.close(); }
console.log(`\n${total - failed}/${total} markup-safety browser checks passed`); process.exit(failed ? 1 : 0);
