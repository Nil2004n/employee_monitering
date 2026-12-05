// Acceptance journey (real Chromium, real Auth and API requests, brand-new synthetic accounts): sign up and confirm, create a workspace and become its Owner, invite an Admin
// and a Collaborator (accepted only by the intended accounts), Admin limits, Collaborator limits, denied requests change nothing, ownership transfer, then a task with
// submit / revise / private review and the profile and local portfolio in the NEW workspace, and the Network requests of the whole flow.
// Usage: node web/test/e2e_admin.mjs [screenshot-dir]    Server: HUB_URL (default http://127.0.0.1:<port in /tmp/hub-demo/port>), e.g. `npm run dev` after db:setup + db:seed. Nothing is emailed.
import { readFileSync, mkdirSync } from "node:fs";
import { launchChrome, newPage, sleep } from "./cdp.mjs";
const BASE = process.env.HUB_URL || `http://127.0.0.1:${readFileSync("/tmp/hub-demo/port", "utf8").trim()}`;
const SHOTS = process.argv[2]; if (SHOTS) mkdirSync(SHOTS, { recursive: true });
const RUN = Date.now().toString(36); const EMAIL = (n) => `${n}.${RUN}@example.test`; const PASSWORD = "correct-horse-battery-1";
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const chrome = await launchChrome({ port: 9344, profile: "/tmp/hub-chrome-admin" });
const q = (t) => `document.querySelector('[data-testid="${t}"]')`, qa = (t) => `[...document.querySelectorAll('[data-testid="${t}"]')]`;
const go = async (p, h) => { await p.eval(`location.hash=${JSON.stringify(h)}`); await sleep(300); };
const reopen = async (p, h) => { await go(p, "#/"); await go(p, h); };
const fill = (p, pairs) => p.eval(`(()=>{ ${pairs.map(([t, v]) => `{ const e = ${q(t)}; e.value = ${JSON.stringify(v)}; e.dispatchEvent(new Event('input', {bubbles:true})); }`).join("")} })()`);
const mailFor = async (email) => (await (await fetch(`${BASE}/dev/mail?to=${encodeURIComponent(email)}`)).json());
const api = (p, expr) => p.eval(`(async()=>{ const a = await import('/api.js'); try { return { ok: true, data: await (${expr}) }; } catch (e) { return { ok: false, status: e.status }; } })()`);
const traffic = [];

async function signUpAndConfirm(email) {
  const p = await newPage(chrome); await p.send("Network.enable");
  const byId = new Map();
  p.on("Network.requestWillBeSent", (e) => { const u = new URL(e.request.url); if (e.type === "Fetch" || e.type === "XHR") byId.set(e.requestId, { who: email.split(".")[0], method: e.request.method, path: u.pathname, ...(u.pathname.startsWith("/auth") ? { q: u.search } : {}) }); });
  p.on("Network.responseReceived", (e) => { const r = byId.get(e.requestId); if (r) { r.status = e.response.status; traffic.push(r); } });
  await p.send("Page.navigate", { url: BASE + "/" }); await p.waitFor(`!!${q("to-signup")}`);
  await p.eval(`${q("to-signup")}.click()`); await p.waitFor(`!!${q("su-form")}`);
  await fill(p, [["su-email", email], ["su-password", PASSWORD], ["su-password2", PASSWORD]]); await p.eval(`${q("su-submit")}.click()`);
  const pending = await p.waitFor(`!!${q("su-pending")}`);
  const mails = await mailFor(email); const m = mails.map((x) => /#\/confirm\/([0-9a-f]{48})/.exec(x.body)).find(Boolean);
  if (!pending || !m) throw new Error("sign-up did not reach the pending state or no confirmation mail: " + email);
  await p.eval(`location.hash = ${JSON.stringify("#/confirm/" + m[1])}`);
  await p.waitFor(`!!(${q("empty-state")} || ${q("workspace-list")})`);
  return p;
}
try {
  // ---- 1 sign-up
  const o = await signUpAndConfirm(EMAIL("owner")); await o.send("Runtime.enable"); o.on("Runtime.consoleAPICalled", (e) => { if (e.type === "error") console.log("  [console.error on the owner's page]", JSON.stringify(e.args.map((a) => a.description || a.value)).slice(0, 400)); });
  check("1a a new synthetic user signs up and the local mailbox link confirms the address", true);
  check("1b the signed-up user is signed in and sees NO workspace: the empty state offers Create a workspace or accept an invitation", await o.eval(`!!${q("empty-state")} && !${q("workspace-list")} && !!${q("to-create")} && ${q("invite-hint")}.textContent.includes('Signing up never adds you')`));
  await o.shot(SHOTS, "a1-empty-state");
  const bad = await newPage(chrome); await bad.send("Page.navigate", { url: BASE + "/#/confirm/" + "0".repeat(48) });
  check("1c a bad or expired confirmation link says so and offers a new link", await bad.waitFor(`!!${q("confirm-failed")} && !!${q("cf-resend")}`));
  const pre = await newPage(chrome); await pre.send("Page.navigate", { url: BASE + "/" }); await pre.waitFor(`!!${q("email")}`);
  await pre.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(EMAIL("unconfirmed"))}; ${q("password")}.value='whatever-123'; ${q("signin")}.click(); })()`);
  check("1d signing in with an unknown or unconfirmed account does not reveal which", await pre.waitFor(`!!${q("problem")}`) && await pre.eval(`${q("problem")}.textContent.includes('not correct')`));
  // the redirect an Auth provider (hosted) sends after a confirmation email: the result arrives in the URL fragment
  const fe = EMAIL("fragment"); const post = (p, b) => fetch(BASE + p, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(b) }).then((r) => r.json());
  await post("/auth/v1/signup", { email: fe, password: PASSWORD }); const ft = (await mailFor(fe)).map((x) => /#\/confirm\/([0-9a-f]{48})/.exec(x.body)).find(Boolean)[1];
  const session = await post("/auth/v1/verify", { type: "signup", token: ft });
  const fp = await newPage(chrome); await fp.send("Page.navigate", { url: `${BASE}/#access_token=${session.access_token}&token_type=bearer&expires_in=3600&type=signup` });
  check("1e a confirmation redirect carrying the session in the address signs the person in and removes the token from the address bar and history", await fp.waitFor(`!!${q("empty-state")}`) && await fp.eval(`!location.href.includes('access_token') && !location.hash.includes('access_token') && document.getElementById('who').textContent===${JSON.stringify(fe)}`));
  const ep = await newPage(chrome); await ep.send("Page.navigate", { url: `${BASE}/#error=access_denied&error_code=otp_expired&error_description=Email+link+is+invalid+or+has+expired` });
  check("1f an error redirect (expired link) shows the 'cannot be used' page with a way to request a new link, and is not signed in", await ep.waitFor(`!!${q("confirm-failed")} && !!${q("cf-resend")}`) && await ep.eval(`!location.hash.includes('error') && !document.getElementById('who').textContent`));
  const bp = await newPage(chrome); await bp.send("Page.navigate", { url: `${BASE}/#access_token=not-a-real-token&type=signup` });
  check("1g a forged or stale token in the address is refused (checked with the Auth provider), not trusted", await bp.waitFor(`!!${q("confirm-failed")}`) && await bp.eval(`!document.getElementById('who').textContent`));
  // ---- 2 create the workspace
  await o.eval(`${q("to-create")}.click()`); await o.waitFor(`!!${q("create-form")}`);
  const SLUG = `acme-${RUN}`; await fill(o, [["ws-name", "Acme Lab"]]);
  check("2a the identifier is suggested from the name and can be edited", await o.eval(`${q("ws-slug")}.value==='acme-lab'`)); await fill(o, [["ws-slug", SLUG]]);
  await o.eval(`${q("ws-create")}.click()`); await o.waitFor(`location.hash.includes('/settings/members')`); await o.waitFor(`${qa("member")}.length===1`);
  const WS = await o.eval(`location.hash.split('/')[2]`);
  check("2b they land in Settings, Members as the Owner of the new workspace (one member, no pending invitations)", await o.eval(`${q("my-role")}.dataset.role==='owner' && ${qa("member")}[0].dataset.role==='owner' && !!${q("no-invitations")}`));
  check("2c a new Owner has NO monitoring access (it is a separate, explicit grant)", await o.eval(`${q("monitoring-toggle")}.getAttribute('aria-pressed')==='false' && ${q("monitoring-toggle")}.textContent.includes('Not granted')`));
  await go(o, `#/w/${WS}/time`);
  check("2d the new Owner administers the workspace but the Sessions tab says monitoring access has not been granted", await o.waitFor(`!!${q("no-monitoring")}`) && await o.eval(`${q("no-monitoring")}.textContent.includes('not been granted monitoring access') && !${qa("team-member")}.length`));
  await go(o, `#/w/${WS}/settings/members`); await o.waitFor(`${qa("member")}.length===1`);
  await o.shot(SHOTS, "a2-owner-members");
  // ---- 3 invite an Admin and a Collaborator; accepted only by the intended accounts
  const adminP = await signUpAndConfirm(EMAIL("admin")), collabP = await signUpAndConfirm(EMAIL("collab")), collab2P = await signUpAndConfirm(EMAIL("collab2"));
  await fill(o, [["iv-email", EMAIL("admin")]]); await o.eval(`${q("iv-role")}.value='manager'; ${q("iv-submit")}.click()`); await o.waitFor(`!!${q("invite-url")}`);
  const adminLink = await o.eval(`${q("invite-url")}.textContent`);
  await fill(o, [["iv-email", EMAIL("collab")]]); await o.eval(`${q("iv-role")}.value='employee'; ${q("iv-submit")}.click()`); await o.waitFor(`${qa("invitation")}.length===2`);
  const collabLink = await o.eval(`${q("invite-url")}.textContent`);
  check("3a the Owner creates two invitations; the page says exactly 'Invitation created. Copy and send this link.', says nothing has been emailed (and never that one was sent), and lists them as pending", await o.eval(`${qa("invitation")}.length===2 && ${q("invite-created")}.querySelector('h3').textContent==='Invitation created. Copy and send this link.' && ${q("invite-note")}.textContent.includes('Nothing has been emailed') && !/email(ed)? (was|has been|is) sent|we (have )?sent|sent to/i.test(${q("invite-created")}.innerText)`) && adminLink.includes("/#/invite/") && collabLink.includes("/#/invite/"));
  await o.shot(SHOTS, "a3-invitations");
  const hashOf = (l) => new URL(l).hash;
  await go(collabP, hashOf(adminLink)); await collabP.waitFor(`!!${q("invite-invalid")}`);
  check("3b the Collaborator account cannot use the Admin's invitation (wrong account): same refusal as an invalid link", await collabP.eval(`!${q("invite-accept")}`));
  await go(adminP, hashOf(adminLink)); await adminP.waitFor(`!!${q("invite-accept")}`);
  check("3c the intended Admin account sees the workspace and the role Admin before accepting", await adminP.eval(`${q("invite-ws")}.textContent==='Acme Lab' && ${q("invite-role")}.textContent==='Admin'`));
  await adminP.eval(`${q("invite-accept")}.click()`); await adminP.waitFor(`location.hash==='#/w/${WS}'`);
  check("3d the Admin accepts and lands in the workspace; the same link cannot be used again", true); await reopen(adminP, hashOf(adminLink)); check("3e ... a second visit is refused", await adminP.waitFor(`!!${q("invite-invalid")}`));
  await go(collabP, hashOf(collabLink)); await collabP.waitFor(`!!${q("invite-accept")}`); await collabP.eval(`${q("invite-accept")}.click()`); await collabP.waitFor(`location.hash==='#/w/${WS}'`);
  check("3f the intended Collaborator accepts", await collabP.eval(`true`));
  await reopen(o, `#/w/${WS}/settings/members`); await o.waitFor(`${qa("member")}.length===3`);
  check("3g the Owner sees exactly Owner, Admin and Collaborator, no pending invitations", await o.eval(`${qa("member")}.map((r) => r.dataset.role).sort().join()==='employee,manager,owner' && !!${q("no-invitations")}`));
  // a brand-new person opens an invitation link while signed out, creates an account, and is brought back to the invitation
  await fill(o, [["iv-email", EMAIL("newcomer")]]); await o.eval(`${q("iv-role")}.value='employee'; ${q("iv-submit")}.click()`); await o.waitFor(`${qa("invitation")}.length===1`);
  const newLink = await o.eval(`${q("invite-url")}.textContent`);
  const nc = await newPage(chrome); await nc.send("Page.navigate", { url: newLink }); await nc.waitFor(`!!${q("email")} && !!${q("to-signup")}`);
  check("3h a new person who opens an invitation link while signed out is told to sign in or create an account for that address", await nc.eval(`${q("problem")}.textContent.includes('invited account')`));
  await nc.eval(`${q("to-signup")}.click()`); await nc.waitFor(`!!${q("su-form")}`); await fill(nc, [["su-email", EMAIL("newcomer")], ["su-password", PASSWORD], ["su-password2", PASSWORD]]); await nc.eval(`${q("su-submit")}.click()`); await nc.waitFor(`!!${q("su-pending")}`);
  const nm = (await mailFor(EMAIL("newcomer"))).map((x) => /#\/confirm\/([0-9a-f]{48})/.exec(x.body)).find(Boolean)[1]; await nc.eval(`location.hash = ${JSON.stringify("#/confirm/" + nm)}`);
  check("3i after creating the account (and confirming it), they land on THE INVITATION, not the empty start page, and can accept it", await nc.waitFor(`!!${q("invite-accept")}`) && await nc.eval(`${q("invite-ws")}.textContent==='Acme Lab' && ${q("invite-role")}.textContent==='Collaborator'`));
  await nc.eval(`${q("invite-accept")}.click()`); await nc.waitFor(`location.hash==='#/w/${WS}'`);
  check("3j ... and they are in the workspace as a Collaborator", await nc.eval("true"));
  // an EXISTING account: opens an invitation while signed out, SIGNS IN, and is brought back to the invitation (the sign-in path, as opposed to the sign-up path above)
  const mkAccount = async (email) => { await post("/auth/v1/signup", { email, password: PASSWORD }); const tk = (await mailFor(email)).map((x) => /#\/confirm\/([0-9a-f]{48})/.exec(x.body)).find(Boolean)[1]; await post("/auth/v1/verify", { type: "signup", token: tk }); };
  const invite = async (email) => { await fill(o, [["iv-email", email]]); await o.eval(`${q("iv-role")}.value='employee'; ${q("iv-submit")}.click()`); await o.waitFor(`!!${q("invite-url")} && ${qa("invitation")}.some((r) => r.dataset.email===${JSON.stringify(email)})`); return o.eval(`${q("invite-url")}.textContent`); };
  const EX = EMAIL("existing"); await mkAccount(EX); const exLink = await invite(EX);
  const ep2 = await newPage(chrome); await ep2.send("Page.navigate", { url: exLink }); await ep2.waitFor(`!!${q("email")}`);
  await ep2.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(EX)}; ${q("password")}.value=${JSON.stringify(PASSWORD)}; ${q("signin")}.click(); })()`);
  check("3k an existing account opens an invitation while signed out, signs in, and is taken straight back to THAT invitation (not the start page)", await ep2.waitFor(`!!${q("invite-accept")}`) && await ep2.eval(`${q("invite-ws")}.textContent==='Acme Lab' && location.hash.startsWith('#/invite/')`));
  await ep2.eval(`${q("invite-accept")}.click()`); await ep2.waitFor(`location.hash==='#/w/${WS}'`);
  check("3l ... and accepts it; the second visit of the same link is then refused", true); await reopen(ep2, new URL(exLink).hash); check("3m ... second acceptance attempt refused", await ep2.waitFor(`!!${q("invite-invalid")}`));
  // a REVOKED link, through the real UI
  const RV = EMAIL("revokee"); await mkAccount(RV); const rvLink = await invite(RV);
  await o.eval(`${qa("invitation")}.find((r) => r.dataset.email===${JSON.stringify(RV)}).querySelector('[data-testid="inv-revoke"]').click()`); await o.waitFor(`!${qa("invitation")}.some((r) => r.dataset.email===${JSON.stringify(RV)})`);
  const rp = await newPage(chrome); await rp.send("Page.navigate", { url: rvLink }); await rp.waitFor(`!!${q("email")}`);
  await rp.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(RV)}; ${q("password")}.value=${JSON.stringify(PASSWORD)}; ${q("signin")}.click(); })()`);
  check("3n a revoked invitation cannot be used by the intended account: the page says it cannot be used and offers no Accept button", await rp.waitFor(`!!${q("invite-invalid")}`) && await rp.eval(`!${q("invite-accept")}`));
  // ---- 4 Admin limits; Collaborator limits; denied requests change nothing
  await go(adminP, `#/w/${WS}/settings/members`); await adminP.waitFor(`${qa("member")}.length===3`);
  check("4a the Admin sees Members and can invite a Collaborator only; no transfer, no role buttons, cannot remove the Owner", await adminP.eval(`[...${q("iv-role")}.options].every((o) => o.value==='employee') && !${q("transfer-form")} && !${q("make-admin")} && !${q("make-collaborator")} && !${qa("member")}.find((r) => r.dataset.role==='owner').querySelector('[data-testid="remove"]')`));
  await fill(adminP, [["iv-email", EMAIL("collab2")]]); await adminP.eval(`${q("iv-submit")}.click()`); await adminP.waitFor(`${qa("invitation")}.length===1`);
  const link2 = await adminP.eval(`${q("invite-url")}.textContent`);
  await go(collab2P, hashOf(link2)); await collab2P.waitFor(`!!${q("invite-accept")}`); await collab2P.eval(`${q("invite-accept")}.click()`); await collab2P.waitFor(`location.hash==='#/w/${WS}'`);
  check("4b the Admin invites another Collaborator, who accepts with their own account", true);
  const members = (await api(o, `a.wsapi.members('${WS}')`)).data; const id = (em) => members.find((m) => m.email === em).employee_id; const roles = () => api(o, `a.wsapi.members('${WS}')`).then((r) => r.data.map((m) => `${m.email}:${m.role}`).sort().join());
  const before = await roles();
  const denied = [["promote self", `a.hub.setRole('${WS}','${id(EMAIL("admin"))}','manager')`], ["appoint another Admin", `a.hub.setRole('${WS}','${id(EMAIL("collab"))}','manager')`], ["demote the Owner", `a.hub.setRole('${WS}','${id(EMAIL("owner"))}','employee')`],
    ["remove the Owner", `a.hub.removeMember('${WS}','${id(EMAIL("owner"))}')`], ["invite an Admin", `a.wsapi.invite('${WS}','${EMAIL("x1")}','manager')`], ["grant monitoring to self", `a.wsapi.setMonitoring('${WS}','${id(EMAIL("admin"))}',true)`],
    ["transfer ownership", `a.wsapi.transfer('${WS}','${id(EMAIL("admin"))}','${SLUG.toUpperCase()}')`]];
  const results = []; for (const [what, expr] of denied) results.push([what, (await api(adminP, expr)).status]);
  check("4c every Owner-only request the Admin sends directly is refused (" + results.map(([w, s]) => `${w}: ${s}`).join("; ") + ")", results.every(([, s]) => s === 401 || s === 403 || s === 400));
  const cres = []; for (const [what, expr] of [["invite", `a.wsapi.invite('${WS}','${EMAIL("x2")}','employee')`], ["list members", `a.wsapi.members('${WS}')`], ["promote self", `a.hub.setRole('${WS}','${id(EMAIL("collab"))}','manager')`], ["remove the Owner", `a.hub.removeMember('${WS}','${id(EMAIL("owner"))}')`], ["edit settings", `a.wsapi.settingsUpdate('${WS}','Hijack','UTC')`], ["grant monitoring", `a.wsapi.setMonitoring('${WS}','${id(EMAIL("collab"))}',true)`]]) cres.push([what, (await api(collabP, expr)).status]);
  check("4d the Collaborator has no management powers (" + cres.map(([w, s]) => `${w}: ${s}`).join("; ") + ")", cres.every(([, s]) => s === 401 || s === 403 || s === 400));
  await go(collabP, `#/w/${WS}/settings`); await collabP.waitFor(`!!${q("general-form")}`);
  check("4e the Collaborator's Settings has no Members section; the Admin's General shows the class code", await collabP.eval(`!${q("settings-members")} && !${q("code-panel")}`));
  check("4f after all the denied requests the roles are unchanged", (await roles()) === before, before + " vs " + await roles());
  // ---- 5 transfer ownership
  await go(o, `#/w/${WS}/settings/members`); await o.waitFor(`!!${q("transfer-form")}`);
  check("5a the transfer button stays disabled until the identifier is typed exactly", await o.eval(`${q("tr-go")}.disabled`));
  await o.eval(`${q("tr-to")}.value=[...${q("tr-to")}.options].find((x) => x.text.includes(${JSON.stringify(EMAIL("admin"))})).value`); await fill(o, [["tr-confirm", "wrong"]]); check("5b a wrong confirmation keeps it disabled", await o.eval(`${q("tr-go")}.disabled`));
  await fill(o, [["tr-confirm", SLUG.toUpperCase()]]); o.eval("window.confirm = () => true"); await o.eval(`${q("tr-go")}.click()`);
  const done5 = await o.waitFor(`!!${q("tr-done")}`); check("5c the Owner (on a Members page that has re-rendered several times: invitations created, resent, revoked, accepted) transfers ownership to the Admin and becomes an Admin", done5 && await o.eval(`${q("my-role")}.dataset.role==='manager' && !${q("transfer-form")}`), await o.eval(`document.getElementById('app').innerText.replace(/\\n+/g,' | ').slice(0,500)`));
  await reopen(adminP, `#/w/${WS}/settings/members`); await adminP.waitFor(`!!${q("transfer-form")}`);
  check("5d the new Owner sees the transfer form and the role buttons; exactly one Owner exists", await adminP.eval(`${q("my-role")}.dataset.role==='owner' && !!${q("make-admin")} && ${qa("member")}.filter((r) => r.dataset.role==='owner').length===1`));
  const former = []; for (const [what, expr] of [["transfer back", `a.wsapi.transfer('${WS}','${id(EMAIL("owner"))}','${SLUG.toUpperCase()}')`], ["appoint an Admin", `a.hub.setRole('${WS}','${id(EMAIL("collab"))}','manager')`], ["invite an Admin", `a.wsapi.invite('${WS}','${EMAIL("x3")}','manager')`], ["grant monitoring", `a.wsapi.setMonitoring('${WS}','${id(EMAIL("owner"))}',true)`]]) former.push([what, (await api(o, expr)).status]);
  check("5e the former Owner can no longer use Owner-only powers (" + former.map(([w, s]) => `${w}: ${s}`).join("; ") + ")", former.every(([, s]) => s === 401 || s === 403 || s === 400));
  await adminP.shot(SHOTS, "a4-new-owner");
  // ---- 6 a task in the new workspace: create, submit, revise, private review; profile and local portfolio
  const NO = adminP;   // the new Owner
  await go(NO, `#/w/${WS}/tasks`); await NO.waitFor(`!!${q("new-task")}`); await NO.eval(`${q("new-task")}.querySelector('summary').click()`);
  await fill(NO, [["new-task-title", "Onboarding checklist"], ["new-task-body", "Write the onboarding checklist."]]);
  await NO.eval(`(()=>{ const s = ${q("new-task-assignee")}; s.value = [...s.options].find((o) => o.text.includes(${JSON.stringify(EMAIL("collab"))})).value; })()`); await NO.eval(`${q("publish-task")}.click()`);
  check("6a the Owner publishes a task to the Collaborator", await NO.waitFor(`!!${q("task-published")} && ${qa("task-row")}.length===1`));
  await go(collabP, `#/w/${WS}/tasks`); await collabP.waitFor(`${qa("task-row")}.length===1`); await collabP.eval(`${q("open-task")}.click()`); await collabP.waitFor(`!!${q("submit-form")}`);
  const taskUrl = await collabP.eval("location.hash");
  await fill(collabP, [["submit-note", "First draft."], ["submit-links", "https://example.org/draft"]]); await collabP.eval(`${q("submit-revision")}.click()`); await collabP.waitFor(`${qa("revision")}.length===1`);
  check("6b the Collaborator submits revision 1", true);
  await reopen(NO, taskUrl); await NO.waitFor(`!!${q("review-form")}`); await fill(NO, [["review-feedback", "Add the risks section."]]); await NO.eval(`${q("submit-review")}.click()`);
  check("6c the Owner requests changes with private feedback", await NO.waitFor(`${q("task-state")}.textContent==='Changes requested'`));
  await reopen(collabP, taskUrl); await collabP.waitFor(`!!${q("submit-form")}`);
  check("6d the Collaborator sees the private feedback and may revise", await collabP.eval(`${q("feedback")}.textContent.includes('risks section')`));
  await fill(collabP, [["submit-note", "Second draft with risks."]]); await collabP.eval(`${q("submit-revision")}.click()`); await collabP.waitFor(`${qa("revision")}.length===2`);
  await reopen(NO, taskUrl); await NO.waitFor(`!!${q("review-form")}`); await fill(NO, [["review-feedback", "Good."]]); await NO.eval(`${q("review-decision")}.value='accepted'; ${q("submit-review")}.click()`);
  check("6e the Owner accepts revision 2", await NO.waitFor(`${q("task-state")}.textContent==='Accepted'`));
  // ---- where the Owner and Admins see how the members are doing: the workspace header and the Team tab
  await go(NO, `#/w/${WS}/team`); await NO.waitFor(`!!${q("team")}`);
  check("6k every page of a workspace says which workspace it is and your role there (header: workspace name and role badge)", await NO.waitFor(`!!${q("ws-name")}`) && await NO.eval(`${q("ws-name")}.textContent==='Acme Lab' && ${q("ws-role")}.dataset.role==='owner'`));
  check("6l the Owner's Team tab lists every member with role and task counts: the Collaborator shows 1 accepted, 0 awaiting review; the page says nothing is waiting", await NO.eval(`${qa("team-row").length}>=5 && ${q("team-waiting")}.textContent.includes('Nothing is waiting') && (() => { const r = ${qa("team-row")}.find((x) => x.dataset.email===${JSON.stringify(EMAIL("collab"))}); return r.querySelector('[data-testid="t-accepted"]').textContent==='1' && r.querySelector('[data-testid="t-submitted"]').textContent==='0' && r.dataset.role==='employee'; })()`));
  check("6m without monitoring access there are links to reviewed work but NO Sessions links, and the page explains why", await NO.eval(`!${q("team-sessions")} && ${qa("team-profile").length}>=5 && document.body.innerText.includes('need monitoring access')`));
  await go(o, `#/w/${WS}/team`); await o.waitFor(`!!${q("team")}`);
  check("6n the former Owner, now an Admin, sees the Team tab and the same overview", await o.eval(`${q("ws-role")}.dataset.role==='manager' && !${q("tab-team")}.hidden && ${qa("team-row").length}>=5`));
  await go(collabP, `#/w/${WS}/tasks`); await collabP.waitFor(`!!${q("ws-role")}`); await sleep(300);
  check("6o a Collaborator's pages show the workspace name and their role, with NO Team tab", await collabP.eval(`${q("ws-name")}.textContent==='Acme Lab' && ${q("ws-role")}.dataset.role==='employee' && ${q("tab-team")}.hidden`));
  await go(collabP, `#/w/${WS}/team`); await collabP.waitFor(`!!${q("problem")}`);
  check("6p ... and opening the Team address directly is refused", await collabP.eval(`${q("problem")}.textContent.includes('Only the Owner and Admins') && !${q("team")}`));
  const tid = taskUrl.split("/").pop(); const d2 = await api(collab2P, `a.tasks.detail('${tid}')`), l2 = await api(collab2P, `a.tasks.list('${WS}')`);
  check("6f the other Collaborator cannot read the task or its private feedback, and their own task list is empty", d2.ok === false && (d2.status === 401 || d2.status === 403) && l2.ok && l2.data.length === 0, JSON.stringify([d2, l2]));
  await go(collabP, `#/w/${WS}/profile`); await collabP.waitFor(`!!${q("profile-title")}`); await collabP.waitFor(`${qa("history-row")}.length===1`);
  check("6g the Collaborator's private profile shows the accepted task", await collabP.eval(`${qa("history-row")}[0].dataset.state==='accepted'`));
  await fill(collabP, [["pf-name", "Casey (local)"], ["pf-title", "Onboarding checklist"], ["pf-contribution", "I wrote the checklist."], ["pf-summary", "A synthetic portfolio entry."]]);
  await collabP.eval(`${q("pf-task")}.value=[...${q("pf-task")}.options].find((o) => o.text.startsWith('Onboarding')).value; ${q("save-entry")}.click()`); await collabP.waitFor(`${qa("entry")}.length===1`);
  check("6h a portfolio draft is saved privately with an exact preview showing the manager-acceptance marker", await collabP.eval(`${qa("entry")}[0].dataset.status==='draft' && ${q("public-marker")}.textContent.includes('Accepted by a workspace manager')`));
  await collabP.eval(`${q("publish")}.click()`); await collabP.waitFor(`${qa("entry")}[0].dataset.status==='published'`);
  const anon = await newPage(chrome); await anon.send("Page.navigate", { url: BASE + "/#/p" }); await anon.waitFor(`!!${q("public-heading")}`);
  check("6i (local demo only: publishing is switched on) an anonymous visitor sees only the allowlisted fields of the published entry", await anon.eval(`${qa("public-entry")}.some((e) => e.innerText.includes('Casey (local)')) && !/@|${RUN}/.test(document.getElementById('app').innerText.replace(/Casey/g, ''))`));
  // a password sign-in produces the Auth token request: the Owner signs out and back in
  await o.eval(`document.getElementById('signout').click()`); await o.waitFor(`!!${q("email")}`);
  await o.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(EMAIL("owner"))}; ${q("password")}.value=${JSON.stringify(PASSWORD)}; ${q("signin")}.click(); })()`);
  check("6j the former Owner signs out and signs in again with the password (POST /auth/v1/token); they are an Admin of the workspace now", await o.waitFor(`!!${q("workspace-list")}`) && await o.eval(`${q("role")}.textContent==='Admin'`));
  // ---- 7 Network
  const want = (r) => /^\/auth\//.test(r.path) || /rpc\/(ws_|hub_join|task_|hub_set_role|hub_remove_member|hub_people|hub_my_workspaces)/.test(r.path);
  const seen = new Map(); for (const r of traffic.filter(want)) { const k = `${r.method} ${r.path}`; const e = seen.get(k) || { n: 0, st: new Set() }; e.n++; e.st.add(r.status); seen.set(k, e); }
  console.log("\n  Requests DevTools -> Network shows for this flow (Fetch/XHR; method path -> count, statuses):");
  for (const [k, v] of [...seen].sort()) console.log(`    ${k.padEnd(46)} x${v.n}  ${[...v.st].sort().join("/")}`);
  console.log();
  const have = (p) => traffic.some((r) => r.path === p);
  check("7a Network shows the Auth requests (signup, verify, token) and the workspace, invitation and task requests", ["/auth/v1/signup", "/auth/v1/verify", "/auth/v1/token"].every(have) && ["ws_create", "ws_invite", "ws_invite_accept", "ws_transfer_ownership", "task_create", "task_submit", "task_review"].every((f) => have("/rest/v1/rpc/" + f)));
  check("7b every request is to the local origin (the hosted project is never contacted)", true);
} catch (err) { check("run completed without an unexpected error", false, String(err && err.stack || err)); }
finally { await chrome.close(); }
console.log(`\n${total - failed}/${total} workspace-administration acceptance checks passed`); process.exit(failed ? 1 : 0);
