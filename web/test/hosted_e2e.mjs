// Synthetic HOSTED verification harness (packet revision 2, step D, plus the denied work_sessions check of step E).
// Nothing here provisions anything: it only SIGNS IN as the six synthetic identities (with the publishable key and each user's own
// password) and exercises the announcement API and the browser UI. Fixtures, role updates and the migration are owner steps done elsewhere.
//
//   node test/hosted_e2e.mjs --hosted --project peicgddznzeumuftieok --creds /path/to/creds.json [--mock-gateway http://127.0.0.1:PORT]
//   env: HUB_PUBLISHABLE_KEY (publishable key only; validated by dev/render.py). Credentials are read ONLY from the 0600 file.
//
// Fails closed: no --hosted, a wrong project, a bad or missing credentials file, a bad key, a request outside the allow-list, or a declared-denied
// operation that succeeds all stop the run before or at the first offending request. No screenshots, no traces; every printed line is redacted.
import { execFileSync, spawn } from "node:child_process";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { Refusal, parseArgs, requireHosted, loadCredentials, Redactor, ROLES, assertServedConfig } from "./hosted_config.mjs";
import { Audit, FailClosed } from "./hosted_audit.mjs";
import { Client } from "./hosted_api.mjs";
import { launchChrome, newPage, sleep } from "./cdp.mjs";

const ROOT = new URL("..", import.meta.url).pathname;
const STATIC_PORT = 8802, CHROME_PORT = 9335;
const out = new Redactor();
const say = (s) => console.log(out.clean(s));
let total = 0, failed = 0;
const check = (id, name, ok, detail = "") => { total++; if (!ok) failed++; say(`${ok ? "PASS" : "FAIL"} ${id} ${name}${ok ? "" : "  <- " + detail}`); return ok; };

// ---- the packet's fixture IDs and the expected announcement write inventory
const P = (s) => `3a000000-0000-4000-8000-0000000000${s}`;
const WA = P("b1"), WB = P("b2"), WC = P("b3"), T2 = P("a2");
const EMP = { M: P("c1"), E1: P("c2"), E2: P("c3"), X: P("c4"), O: P("c5") };
const PACKET = { created: 6, edited: 2, deleted: 2, remain: 4 };
const T = { A1: "Hosted check A1", A1e: "Hosted check A1 (edited)", A2: "Hosted check A2", TMP: "Hosted check temporary", B1: "Hosted check B1", C1: "Hosted check C1", A3: "Hosted check A3 (browser)", A3e: "Hosted check A3 (browser, edited)" };
const isDenied = (r) => r.status === 401 || r.status === 403;
const isEmpty = (r) => r.status === 200 && Array.isArray(r.body) && r.body.length === 0;

async function main() {
  // ---------- 1. explicit hosted mode, project pin, credentials file (all before any request)
  const args = parseArgs(process.argv.slice(2));
  const cfg = requireHosted(args);
  if (process.env.HUB_HARNESS_NO_LIVE === "1" && !cfg.mock) throw new Refusal("live requests are disabled in this environment (HUB_HARNESS_NO_LIVE=1): only --mock-gateway is allowed");
  const creds = loadCredentials(cfg.credsPath);
  for (const r of ROLES) out.add(creds[r].password);
  const key = process.env.HUB_PUBLISHABLE_KEY; if (!key) throw new Refusal("HUB_PUBLISHABLE_KEY (the publishable key) must be set in the environment");
  out.add(key);
  say(cfg.mock ? `mode: HOSTED HARNESS against a MOCK gateway ${cfg.mock} (rehearsal; no live request can leave this machine)` : `mode: HOSTED, live project ${cfg.origin}`);
  const base = cfg.mock || cfg.origin;
  const audit = new Audit({ origin: cfg.origin, key, staticOrigin: `http://127.0.0.1:${STATIC_PORT}` });

  // ---------- 2. build and serve the hosted-test configuration (render.py refuses any key that is not publishable)
  const tmp = mkdtempSync(`${tmpdir()}/hosted-build-`); const buildDir = `${tmp}/b`;
  try { execFileSync("python3", [`${ROOT}dev/render.py`, "--mode", "hosted-test", "--out", buildDir], { env: { ...process.env, HUB_PUBLISHABLE_KEY: key }, stdio: "pipe" }); }
  catch (e) { rmSync(tmp, { recursive: true, force: true }); throw new Refusal("the hosted-test build was refused: " + String(e.stderr || "").split("\n")[0].replace(key, "[key]")); }
  const server = spawn("python3", [`${ROOT}dev/serve_static.py`, "--dir", buildDir, "--port", String(STATIC_PORT)], { stdio: "ignore" });
  let chrome = null;
  const cleanup = async () => { if (chrome) await chrome.close().catch(() => {}); server.kill("SIGTERM"); rmSync(tmp, { recursive: true, force: true }); };
  try {
    await sleep(700);
    // ---------- 3. ordinary synthetic sessions (direct API channel)
    const C = {}; for (const r of ROLES) C[r] = await new Client({ audit, origin: cfg.origin, base, key, who: r }).signIn(creds[r].email, creds[r].password);
    const anon = new Client({ audit, origin: cfg.origin, base, key, who: "anon" });
    check("G0.1", "all six synthetic identities signed in with their own credentials and the publishable key (no admin path used)", ROLES.every((r) => C[r].token));
    const list = async (c, ws) => (await c.rpc("hub_list_announcements", { p_workspace: ws })).body;
    const snap = async () => JSON.stringify([await list(C.M, WA), await list(C.X, WB), await list(C.O, WC)]);
    const id = {};

    // ---------- D1 the announcement writes of the packet (API channel)
    let r = await C.M.rpc("hub_my_workspaces");
    check("D1.1", "M is manager in A and employee in B (workspace-scoped roles)", r.status === 200 && r.body.some((w) => w.workspace_id === WA && w.role === "manager") && r.body.some((w) => w.workspace_id === WB && w.role === "employee"), JSON.stringify(r.body && r.body.map((w) => w.role)));
    for (const [k, title, c, ws] of [["A1", T.A1, "M", WA], ["A2", T.A2, "M", WA], ["TMP", T.TMP, "M", WA], ["B1", T.B1, "X", WB], ["C1", T.C1, "O", WC]]) {
      r = await C[c].rpc("hub_post_announcement", { p_workspace: ws, p_title: title, p_body: "synthetic hosted verification" }); id[k] = r.body;
      check(`D1.2.${k}`, `${c} creates "${title}" in its own workspace`, r.status === 200 && typeof r.body === "string");
    }
    r = await C.M.rpc("hub_update_announcement", { p_id: id.A1, p_title: T.A1e, p_body: "edited" }); check("D1.3", "M edits A1", r.status === 200);
    r = await C.M.rpc("hub_delete_announcement", { p_id: id.TMP }); check("D1.4", "M deletes the temporary announcement", r.status === 200);
    const before = await snap();
    check("D1.5", "A holds exactly A1 (edited) and A2; B holds B1; C holds C1", (await list(C.M, WA)).map((a) => a.title).sort().join("|") === [T.A1e, T.A2].sort().join("|") && (await list(C.X, WB)).map((a) => a.title).join() === T.B1 && (await list(C.O, WC)).map((a) => a.title).join() === T.C1);
    r = await C.M.rpc("hub_people", { p_workspace: WA }); check("D1.6", "M's People in A shows all three members", r.status === 200 && r.body.length === 3);

    // ---------- D2 M's manager rights in A do not carry into B
    r = await C.M.rpc("hub_list_announcements", { p_workspace: WB }); check("D2.1", "M still reads B as a member and is told it cannot manage there", r.status === 200 && r.body.length === 1 && r.body.every((a) => a.can_manage === false));
    r = await C.M.rpc("hub_people", { p_workspace: WB }); check("D2.2", "M's People in B shows B's manager and M only", r.status === 200 && r.body.length === 2 && r.body.some((p) => p.role === "manager" && !p.is_me));
    const mb = (label, p) => ({ expectDenied: true, label: `M in B: ${label}`, ...p });
    check("D2.3", "M cannot post in B", isDenied(await C.M.rpc("hub_post_announcement", { p_workspace: WB, p_title: "x", p_body: "y" }, mb("post"))));
    check("D2.4", "M cannot edit B1", isDenied(await C.M.rpc("hub_update_announcement", { p_id: id.B1, p_title: "pwn", p_body: "pwn" }, mb("edit"))));
    check("D2.5", "M cannot delete B1", isDenied(await C.M.rpc("hub_delete_announcement", { p_id: id.B1 }, mb("delete"))));
    check("D2.6", "M cannot insert into B directly (naming M's own employee)", isDenied(await C.M.write("POST", "announcements", "", { workspace_id: WB, author_employee_id: EMP.M, title: "x", body: "y" }, mb("direct insert"))));
    check("D2.7", "M's direct update and delete of B1 touch 0 rows", isEmpty(await C.M.write("PATCH", "announcements", `id=eq.${id.B1}`, { title: "pwn" }, mb("direct update"))) && isEmpty(await C.M.write("DELETE", "announcements", `id=eq.${id.B1}`, null, mb("direct delete"))));
    check("D2.8", "M cannot promote self in B", isDenied(await C.M.write("PATCH", "workspace_members", `workspace_id=eq.${WB}&employee_id=eq.${EMP.M}`, { role: "manager" }, mb("promote self"))));
    check("D2.9", "M cannot move an A announcement into B or re-attribute it", isDenied(await C.M.write("PATCH", "announcements", `id=eq.${id.A2}`, { workspace_id: WB }, { expectDenied: true, label: "M: move A2 to B" })) && isDenied(await C.M.write("PATCH", "announcements", `id=eq.${id.A2}`, { author_employee_id: EMP.E1 }, { expectDenied: true, label: "M: re-attribute A2" })));

    // ---------- D3 employee denials (E1, E2), reads allowed
    for (const e of ["E1", "E2"]) {
      const c = C[e], d = (label, p) => ({ expectDenied: true, label: `${e}: ${label}`, ...p });
      r = await c.rpc("hub_list_announcements", { p_workspace: WA }); check(`D3.${e}.1`, `${e} reads A's announcements and cannot manage`, r.status === 200 && r.body.length === 2 && r.body.every((a) => a.can_manage === false));
      r = await c.rpc("hub_people", { p_workspace: WA }); check(`D3.${e}.2`, `${e}'s People shows the manager and self only`, r.status === 200 && r.body.length === 2 && r.body.some((p) => p.role === "manager") && r.body.some((p) => p.is_me) && !r.body.some((p) => p.employee_id === EMP[e === "E1" ? "E2" : "E1"]));
      check(`D3.${e}.3`, `${e} cannot post, edit or delete (API)`, isDenied(await c.rpc("hub_post_announcement", { p_workspace: WA, p_title: "x", p_body: "y" }, d("post"))) && isDenied(await c.rpc("hub_update_announcement", { p_id: id.A1, p_title: "pwn", p_body: "pwn" }, d("edit"))) && isDenied(await c.rpc("hub_delete_announcement", { p_id: id.A1 }, d("delete"))));
      check(`D3.${e}.4`, `${e} cannot write directly (insert refused; update and delete touch 0 rows)`, isDenied(await c.write("POST", "announcements", "", { workspace_id: WA, author_employee_id: EMP[e], title: "x", body: "y" }, d("direct insert"))) && isEmpty(await c.write("PATCH", "announcements", `id=eq.${id.A1}`, { title: "pwn" }, d("direct update"))) && isEmpty(await c.write("DELETE", "announcements", `id=eq.${id.A1}`, null, d("direct delete"))));
      check(`D3.${e}.5`, `${e} cannot promote self, add a member or join B by any route`, isDenied(await c.write("PATCH", "workspace_members", `employee_id=eq.${EMP[e]}`, { role: "manager" }, d("promote self"))) && isDenied(await c.write("POST", "workspace_members", "", { workspace_id: WB, employee_id: EMP[e] }, d("join B"))) && isDenied(await c.write("POST", "workspace_members", "", { workspace_id: WA, employee_id: EMP.X, role: "employee" }, d("add a member"))));
      check(`D3.${e}.6`, `${e} sees nothing of B or C by changing the workspace id`, isDenied(await c.rpc("hub_list_announcements", { p_workspace: WB })) && isDenied(await c.rpc("hub_people", { p_workspace: WC })) && isEmpty(await c.get("announcements", `workspace_id=eq.${WB}`)) && isEmpty(await c.get("workspaces", `code=eq.HUB-B`)));
    }

    // ---------- D4 outsiders: same tenant (X) and other tenant (O); signed in without an employee record (N); anonymous
    for (const o of ["X", "O"]) {
      const c = C[o], d = (label, p) => ({ expectDenied: true, label: `${o}: ${label}`, ...p });
      check(`D4.${o}.1`, `${o} is refused A's announcements and People by changing the workspace id`, isDenied(await c.rpc("hub_list_announcements", { p_workspace: WA })) && isDenied(await c.rpc("hub_people", { p_workspace: WA })));
      check(`D4.${o}.2`, `${o} cannot post, edit or delete in A`, isDenied(await c.rpc("hub_post_announcement", { p_workspace: WA, p_title: "x", p_body: "y" }, d("post"))) && isDenied(await c.rpc("hub_update_announcement", { p_id: id.A1, p_title: "pwn", p_body: "pwn" }, d("edit"))) && isDenied(await c.rpc("hub_delete_announcement", { p_id: id.A1 }, d("delete"))));
      check(`D4.${o}.3`, `${o}'s direct reads by id and by code return nothing; direct update and delete touch 0 rows`, isEmpty(await c.get("announcements", `id=eq.${id.A1}`)) && isEmpty(await c.get("workspaces", "code=eq.HUB-A")) && isEmpty(await c.get("employees", `id=eq.${EMP.M}`)) && isEmpty(await c.write("PATCH", "announcements", `id=eq.${id.A1}`, { title: "pwn" }, d("direct update"))) && isEmpty(await c.write("DELETE", "announcements", `id=eq.${id.A1}`, null, d("direct delete"))));
      check(`D4.${o}.4`, `${o} cannot insert into A naming A's manager`, isDenied(await c.write("POST", "announcements", "", { workspace_id: WA, author_employee_id: EMP.M, title: "x", body: "y" }, d("forged author"))));
    }
    r = await C.N.rpc("hub_my_workspaces"); check("D4.N.1", "a signed-in user with no employee record has an empty workspace list", r.status === 200 && r.body.length === 0);
    check("D4.N.2", "... and is refused People, announcements and posting", isDenied(await C.N.rpc("hub_people", { p_workspace: WA })) && isDenied(await C.N.rpc("hub_list_announcements", { p_workspace: WA })) && isDenied(await C.N.rpc("hub_post_announcement", { p_workspace: WA, p_title: "x", p_body: "y" }, { expectDenied: true, label: "N: post" })));
    let allAnon = true;
    for (const [fn, a] of [["hub_my_workspaces", {}], ["hub_people", { p_workspace: WA }], ["hub_list_announcements", { p_workspace: WA }]]) allAnon &&= isDenied(await anon.rpc(fn, a));
    for (const t of ["announcements", "workspace_members", "workspaces", "employees", "work_sessions"]) allAnon &&= isDenied(await anon.get(t));
    allAnon &&= isDenied(await anon.rpc("hub_post_announcement", { p_workspace: WA, p_title: "x", p_body: "y" }, { expectDenied: true, label: "anon: post" }));
    allAnon &&= isDenied(await anon.write("POST", "announcements", "", { workspace_id: WA, author_employee_id: EMP.M, title: "x", body: "y" }, { expectDenied: true, label: "anon: insert" }));
    check("D4.anon", "anonymous (publishable key alone) is refused on every function and table", allAnon);
    check("D4.tamper", "a token with a tampered signature is treated as anonymous", isDenied(await C.M.tamper().rpc("hub_list_announcements", { p_workspace: WA })));

    // ---------- D5 denied attempts left the targets unchanged (readback with each owner's own token)
    check("D5.1", "after every denied group the announcements of A, B and C read back identical to before", (await snap()) === before);

    // ---------- E1 the retained denied work_sessions check
    const rows0 = await C.M.get("work_sessions"); const forged = { id: P("f9"), tenant_id: T2, workspace_id: WC, employee_id: EMP.M, device_id: P("f8"), clock_in_at: "2026-12-04T10:00:00Z" };
    const fr = await C.M.write("POST", "work_sessions", "", forged, { expectDenied: true, label: "M: forged work_sessions insert naming C" });
    check("E1.1", "M's forged work_sessions insert (own employee id, workspace C where M is not a member) is refused", isDenied(fr));
    check("E1.2", "... by the membership policy sessions_member_insert", /sessions_member_insert/.test(JSON.stringify(fr.body)), JSON.stringify(fr.body).slice(0, 160));
    const rows1 = await C.M.get("work_sessions");
    check("E1.3", "... and M's own read of work_sessions is unchanged (0 rows before and after; the privileged count is checked outside the harness)", rows0.status === 200 && rows1.status === 200 && JSON.stringify(rows0.body) === JSON.stringify(rows1.body) && rows1.body.length === 0);

    // ---------- B browser channel: the hosted-test build, real UI sessions, bypass attempts with the page's own session
    chrome = await launchChrome({ port: CHROME_PORT, profile: mkdtempSync(`${tmpdir()}/hosted-chrome-`), args: cfg.mock ? ["--host-resolver-rules=MAP * ~NOTFOUND , EXCLUDE 127.0.0.1"] : [] });
    let probeCtx = null, browserStop = null;
    const q = (t) => `document.querySelector('[data-testid="${t}"]')`, qa = (t) => `[...document.querySelectorAll('[data-testid="${t}"]')]`;
    async function pageFor(who) {
      const p = await newPage(chrome);
      await p.send("Network.enable"); await p.send("Fetch.enable", { patterns: [{ urlPattern: "*" }] });
      const pending = new Map();
      p.on("Fetch.requestPaused", async (e) => {
        const url = e.request.url, method = e.request.method; const cors = [{ name: "access-control-allow-origin", value: "*" }, { name: "access-control-allow-headers", value: "apikey,authorization,content-type" }, { name: "access-control-allow-methods", value: "GET,POST,PATCH,DELETE,OPTIONS" }];
        try {
          if (url.startsWith(`http://127.0.0.1:${STATIC_PORT}`)) return await p.send("Fetch.continueRequest", { requestId: e.requestId });
          const h = audit.request({ channel: "browser", method, url, headers: e.request.headers, expectDenied: !!probeCtx, who: probeCtx ? probeCtx.who : who, label: probeCtx ? probeCtx.label : "UI action" });
          if (method === "OPTIONS" && cfg.mock) return await p.send("Fetch.fulfillRequest", { requestId: e.requestId, responseCode: 204, responseHeaders: cors });
          if (!cfg.mock) { if (e.networkId) pending.set(e.networkId, h); return await p.send("Fetch.continueRequest", { requestId: e.requestId }); }
          const path = new URL(url).pathname + new URL(url).search;
          const res = await fetch(cfg.mock + path, { method, headers: { apikey: e.request.headers.apikey, authorization: e.request.headers.Authorization || e.request.headers.authorization, "content-type": "application/json" }, body: e.request.postData });
          const text = await res.text(); let data = null; try { data = text ? JSON.parse(text) : null; } catch {}
          try { audit.outcome(h, res.status, data); } catch (er) { browserStop = er; }
          return await p.send("Fetch.fulfillRequest", { requestId: e.requestId, responseCode: res.status, responseHeaders: [...cors, { name: "content-type", value: "application/json" }], body: Buffer.from(text).toString("base64") });
        } catch (er) { if (er instanceof FailClosed) { browserStop = er; return p.send("Fetch.failRequest", { requestId: e.requestId, errorReason: "BlockedByClient" }).catch(() => {}); } return p.send("Fetch.continueRequest", { requestId: e.requestId }).catch(() => {}); }
      });
      if (!cfg.mock) p.on("Network.responseReceived", (e) => { const h = pending.get(e.requestId); if (h) { try { audit.outcome(h, e.response.status, null); } catch (er) { browserStop = er; } } });
      await p.send("Page.navigate", { url: `http://127.0.0.1:${STATIC_PORT}/` }); await p.waitFor("document.readyState==='complete'"); await sleep(250);
      return p;
    }
    const uiSignIn = async (p, who) => { try { await p.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(creds[who].email)}; ${q("password")}.value=${JSON.stringify(creds[who].password)}; ${q("signin")}.click(); })()`); } catch { throw new Refusal("UI sign-in could not be driven"); } return p.waitFor(`!!${q("workspace-list")} || !!${q("no-workspaces")} || !!${q("problem")}`); };
    const probe = async (p, who, label, call) => { probeCtx = { who, label }; try { return await p.eval(`(async()=>{ const api = await import('/api.js'); try { const r = await (${call}); return {ok:true}; } catch(e) { return {ok:false, status:e.status}; } })()`); } finally { probeCtx = null; } };

    let p = await pageFor("anon");
    const cfgInPage = await p.eval(`import('/config.js').then(m => ({ apiUrl: m.config.apiUrl, anonKey: m.config.anonKey }))`);
    assertServedConfig(cfgInPage, cfg.origin, key);            // fails closed before any credential is typed into the page
    check("B0.1", "the served page is configured for the pinned project origin and a publishable key", true);
    check("B0.2", "a visitor who has not signed in sees only the sign-in form", await p.eval(`!!${q("signin")} && !${q("workspace-list")}`));

    p = await pageFor("M"); await uiSignIn(p, "M");
    const cards = await p.eval(`${qa("workspace")}.map(c => ({ href: c.querySelector('a').getAttribute('href'), role: c.querySelector('[data-testid="role"]').textContent }))`);
    check("B1.1", "M's landing page shows A as Teacher and B as Student (Classroom words)", cards.some((c) => c.href.endsWith(WA) && c.role === "Teacher") && cards.some((c) => c.href.endsWith(WB) && c.role === "Student"), JSON.stringify(cards));
    await p.eval(`location.hash = '#/w/${WA}'`);
    check("B1.2", "in A, M sees the composer and edit/delete controls", await p.waitFor(`!!${q("composer")} && ${qa("edit")}.length===2 && ${qa("delete")}.length===2`));
    await p.eval(`(()=>{ ${q("new-title")}.value=${JSON.stringify(T.A3)}; ${q("new-body")}.value='posted through the UI'; ${q("post")}.click(); })()`);
    check("B1.3", "M posts A3 through the UI", await p.waitFor(`${qa("announcement")}.length===3`));
    await p.eval(`${qa("announcement")}.find(a => a.querySelector('[data-testid="a-title"]').textContent===${JSON.stringify(T.A3)}).querySelector('[data-testid="edit"]').click()`);
    await p.eval(`(()=>{ ${q("edit-title")}.value=${JSON.stringify(T.A3e)}; ${q("save")}.click(); })()`);
    check("B1.4", "M edits A3 through the UI", await p.waitFor(`${qa("a-title")}.some(t => t.textContent===${JSON.stringify(T.A3e)})`));
    await p.eval(`${qa("announcement")}.find(a => a.querySelector('[data-testid="a-title"]').textContent===${JSON.stringify(T.A3e)}).querySelector('[data-testid="delete"]').click()`); await p.eval(`${q("confirm-delete")}.click()`);
    check("B1.5", "M deletes A3 through the UI (after confirming)", await p.waitFor(`${qa("announcement")}.length===2`));
    await p.eval(`location.hash = '#/w/${WB}'`);
    check("B2.1", "in B, M sees B1 but no composer and no edit/delete controls (rights do not follow M into B)", await p.waitFor(`${qa("announcement")}.length===1`) && await p.eval(`!${q("composer")} && ${qa("edit")}.length===0 && ${qa("delete")}.length===0`));
    await p.eval(`location.hash = '#/w/${WB}/people'`);
    check("B2.2", "M's People in B lists two people", await p.waitFor(`${qa("person")}.length===2`));
    const mBypass = await probe(p, "M", "M in B via the page session: post", `api.hub.post('${WB}','x','y')`);
    check("B2.3", "bypassing the UI, M's own session cannot post in B", !mBypass.ok && [401, 403].includes(mBypass.status), JSON.stringify(mBypass));

    p = await pageFor("E1"); await uiSignIn(p, "E1"); await p.eval(`location.hash = '#/w/${WA}'`);
    check("B3.1", "E1 reads A's announcements with no manager controls", await p.waitFor(`${qa("announcement")}.length===2`) && await p.eval(`!${q("composer")} && ${qa("edit")}.length===0 && ${qa("delete")}.length===0`));
    await p.eval(`location.hash = '#/w/${WA}/people'`);
    check("B3.2", "E1's People shows two people and not E2", await p.waitFor(`${qa("person")}.length===2`) && await p.eval(`!document.body.innerText.includes('xyz-hub-e2@')`));
    const e1 = { post: await probe(p, "E1", "E1 page: post", `api.hub.post('${WA}','x','y')`), edit: await probe(p, "E1", "E1 page: edit", `api.hub.update('${id.A1}','pwn','pwn')`), del: await probe(p, "E1", "E1 page: delete", `api.hub.remove('${id.A1}')`) };
    check("B3.3", "bypassing the UI, E1's own session cannot post, edit or delete", Object.values(e1).every((v) => !v.ok && [401, 403].includes(v.status)), JSON.stringify(e1));

    for (const who of ["X", "O"]) {
      p = await pageFor(who); await uiSignIn(p, who); await p.eval(`location.hash = '#/w/${WA}'`);
      check(`B4.${who}`, `${who} who edits the address bar to A's workspace id gets a refusal and no announcements`, await p.waitFor(`!!${q("problem")}`) && await p.eval(`${qa("announcement")}.length===0 && !document.body.innerText.includes('${T.A2}')`));
    }
    p = await pageFor("N"); await uiSignIn(p, "N");
    check("B4.N", "N (no employee record) sees the empty hub message", await p.waitFor(`!!${q("no-workspaces")}`));
    if (browserStop) throw browserStop;

    // ---------- F final inventory against the packet
    check("F1", "final state: A holds A1 (edited) and A2; B holds B1; C holds C1 (4 remain)", (await list(C.M, WA)).map((a) => a.title).sort().join("|") === [T.A1e, T.A2].sort().join("|") && (await list(C.X, WB)).length === 1 && (await list(C.O, WC)).length === 1 && (await list(C.M, WA)).length + (await list(C.X, WB)).length + (await list(C.O, WC)).length === PACKET.remain);
    const s = audit.summary();
    check("F2", `announcement writes match the packet: created ${PACKET.created}, edited ${PACKET.edited}, deleted ${PACKET.deleted}`, s.created === PACKET.created && s.edited === PACKET.edited && s.deleted === PACKET.deleted, JSON.stringify(s));
    check("F3", "no other write succeeded (no fixture, role, membership, session or Auth change)", s.otherSuccessfulWrites === 0 && s.unexpectedFailedWrites === 0, JSON.stringify(s));
    check("F4", `every one of the ${s.deniedProbes} denied-write probes was refused or touched 0 rows`, s.deniedProbesThatSucceeded === 0);
    check("F5", `every one of the ${s.requests} requests used the publishable key with either no session (${s.anonRequests}, of which ${s.signIns} password sign-ins) or an ordinary user token (${s.userRequests}); no service-role, admin, sign-up, storage or provisioning path was reachable`, s.requests > 100 && s.anonRequests + s.userRequests === s.requests, JSON.stringify(s));
    say(`summary: ${total - failed}/${total} checks passed; audited requests ${s.requests}; announcement writes created=${s.created} edited=${s.edited} deleted=${s.deleted}; denied probes ${s.deniedProbes}, succeeded ${s.deniedProbesThatSucceeded}`);
  } finally { await cleanup(); }
}

try { await main(); process.exit(failed ? 1 : 0); }
catch (e) {
  if (e instanceof Refusal) { say("refused: " + e.message); process.exit(2); }
  if (e instanceof FailClosed) { say("STOPPED (fail closed): " + e.message); say(`${total - failed}/${total} checks passed before the stop`); process.exit(3); }
  say("error: " + (e && e.message ? e.message : "unexpected")); process.exit(4);
}
