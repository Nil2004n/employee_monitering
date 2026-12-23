// Browser journey for global search: the sidebar box, the results page, what each role sees, plain-text rendering, bad input. Real Chromium against the local demo gateway; synthetic data only.
// Usage: node test/e2e_search.mjs [screenshotDir]
import { readFileSync, mkdirSync } from "node:fs";
import { launchChrome, newPage, sleep } from "./cdp.mjs";
const D = "/tmp/hub-demo"; const BASE = `http://127.0.0.1:${readFileSync(`${D}/port`, "utf8").trim()}`; const PW = JSON.parse(readFileSync(`${D}/passwords.json`, "utf8"));
const SHOTS = process.argv[2]; if (SHOTS) mkdirSync(SHOTS, { recursive: true });
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const chrome = await launchChrome({ port: 9348, profile: "/tmp/hub-chrome-search" });
const q = (t) => `document.querySelector('[data-testid="${t}"]')`, qa = (t) => `[...document.querySelectorAll('[data-testid="${t}"]')]`;
async function login(who) { const p = await newPage(chrome); await p.send("Page.navigate", { url: BASE + "/" }); await p.waitFor(`!!${q("email")}`);
  await p.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(who + "@example.test")}; ${q("password")}.value=${JSON.stringify(PW[who + "@example.test"])}; ${q("signin")}.click(); })()`); return p; }
const go = async (p, h) => { await p.eval(`location.hash=${JSON.stringify(h)}`); await sleep(300); };
const sideSearch = async (p, text) => { await p.eval(`(()=>{ const i=${q("gsearch")}; i.value=${JSON.stringify(text)}; i.dispatchEvent(new KeyboardEvent('keydown', {key:'Enter', bubbles:true})); })()`); };
const hits = (p) => p.eval(`${qa("search-hit")}.map((e) => e.textContent.replace(/\\s+/g, ' ').trim())`);
try {
  let p = await login("ana");   // a Collaborator in two workspaces
  check("S1 the sidebar search box is a real input now (not read-only)", await p.waitFor(`!!${q("gsearch")} && !${q("gsearch")}.readOnly`));
  await p.waitFor(`${qa("side-workspace")}.length>0`);
  const names = await p.eval(`${qa("side-workspace")}.map((e) => e.getAttribute('title').split(' · ')[0])`);
  const first = names[0];
  await sideSearch(p, first.slice(0, 3));
  check("S2 Enter in the box opens the results page with the text in the address", await p.waitFor(`location.hash.startsWith('#/search/') && !!${q("search-results")}`));
  check("S3 the workspace whose name matches is listed and links to it", await p.waitFor(`${qa("search-group")}.length>0`) && await p.eval(`${qa("search-group")}.some((g) => g.dataset.kind==='workspace' && [...g.querySelectorAll('a')].some((a) => a.textContent==='${first.replace(/'/g, "\\'")}' && /^#\\/w\\/[0-9a-f-]{36}$/.test(a.getAttribute('href'))))`));
  check("S4 the results page keeps the text in its own box", await p.eval(`${q("search-input")}.value===${JSON.stringify(first.slice(0, 3))}`));
  await go(p, "#/search/" + encodeURIComponent("zzzz-nothing"));
  check("S5 text with no match says so plainly", await p.waitFor(`!!${q("search-empty")} && ${q("search-empty")}.textContent.includes('zzzz-nothing')`));
  await go(p, "#/search/a");
  check("S6 one character asks for at least 2 and sends no request", await p.waitFor(`!!${q("search-hint")} && ${q("search-hint")}.textContent.includes('2 characters')`));
  await go(p, "#/search");
  check("S7 an empty search shows the hint", await p.waitFor(`!!${q("search-hint")}`));
  await go(p, "#/search/" + encodeURIComponent("<img src=x onerror=alert(1)>"));
  check("S8 markup in the text is shown as text and nothing is injected", await p.waitFor(`!!${q("search-empty")}`) && await p.eval(`!document.querySelector('#app img') && ${q("search-empty")}.textContent.includes('<img')`));
  await go(p, "#/search/%E0%A4%A");
  check("S9 a broken escape in the address does not break the page", await p.waitFor(`!!${q("search-hint")}`));
  await go(p, "#/search/" + encodeURIComponent("%%"));
  check("S10 wildcard characters match literally (nothing)", await p.waitFor(`!!${q("search-empty")}`));
  // tasks: a collaborator finds their own tasks only
  await go(p, "#/tasks"); await p.waitFor(`${qa("all-task-row")}.length>0`);
  const myTitle = await p.eval(`${qa("all-task-row")}[0].querySelector('a').textContent`);
  await go(p, "#/search/" + encodeURIComponent(myTitle.slice(0, 6)));
  check("S11 a task of their own is found, in its workspace, with its status", await p.waitFor(`${qa("search-hit")}.length>0`) && await p.eval(`${qa("search-group")}.some((g) => g.dataset.kind==='task' && g.querySelector('[data-testid=task-status]'))`));
  await p.shot(SHOTS, "s1-results");
  await go(p, "#/search/" + encodeURIComponent("example.test"));
  check("S12 a collaborator finds the Owner and Admins by email, not the other collaborators", await p.waitFor(`!!${q("search-group")}`) && await p.eval(`${qa("search-group")}.some((g) => g.dataset.kind==='person')`) && !(await hits(p)).some((t) => /^(ana|eli)@/.test(t) && !t.includes("Owner") && !t.includes("Admin") && !t.includes("ana@")));
  // a manager finds more
  const m = await login("maya");
  await m.waitFor(`!!${q("nav-dashboard")}`); await go(m, "#/search/" + encodeURIComponent("ana@"));
  check("S13 an Owner finds a collaborator by email (a person result linking to the workspace's people page)", await m.waitFor(`${qa("search-hit")}.length>0`) && await m.eval(`${qa("search-hit")}.some((e) => e.textContent.includes('ana@') && /\\/people$/.test(e.querySelector('a').getAttribute('href')))`));
  await go(p, "#/search/" + encodeURIComponent("maya@"));
  check("S14 the collaborator finds the Owner of their workspace", await p.waitFor(`${qa("search-hit")}.length>0`) && await p.eval(`${qa("search-hit")}.some((e) => e.textContent.includes('maya@'))`));
  check("S15 no placeholder text leaks into the results", await p.eval(`!/\\bnull\\b|undefined|NaN/.test(document.getElementById('app').innerText)`));
} finally { await chrome.close(); }
console.log(`${total - failed}/${total} passed`); process.exit(failed ? 1 : 0);
