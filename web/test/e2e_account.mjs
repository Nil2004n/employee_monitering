// Browser journey for the account page and the chosen display name: set, shown in the frame and the greeting, kept after a reload, shown to a workspace manager next to the email,
// rendered as text, cleared. Real Chromium against the local demo gateway; synthetic data only. Usage: node test/e2e_account.mjs [screenshotDir]
import { readFileSync, mkdirSync } from "node:fs";
import { launchChrome, newPage, sleep } from "./cdp.mjs";
const D = "/tmp/hub-demo"; const BASE = `http://127.0.0.1:${readFileSync(`${D}/port`, "utf8").trim()}`; const PW = JSON.parse(readFileSync(`${D}/passwords.json`, "utf8"));
const SHOTS = process.argv[2]; if (SHOTS) mkdirSync(SHOTS, { recursive: true });
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const chrome = await launchChrome({ port: 9347, profile: "/tmp/hub-chrome-acct" });
const q = (t) => `document.querySelector('[data-testid="${t}"]')`, qa = (t) => `[...document.querySelectorAll('[data-testid="${t}"]')]`;
async function login(who) { const p = await newPage(chrome); await p.send("Page.navigate", { url: BASE + "/" }); await p.waitFor(`!!${q("email")}`);
  await p.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(who + "@example.test")}; ${q("password")}.value=${JSON.stringify(PW[who + "@example.test"])}; ${q("signin")}.click(); })()`); return p; }
const go = async (p, h) => { await p.eval(`location.hash=${JSON.stringify(h)}`); await sleep(300); };
const setName = async (p, name) => { await p.eval(`(()=>{ const i=${q("account-name")}; i.value=${JSON.stringify(name)}; ${q("account-form")}.requestSubmit(); })()`); };
try {
  let p = await login("ana");
  check("A1 before choosing a name the button shows the name read from the email", await p.waitFor(`!!${q("nav-dashboard")} && document.getElementById('uname').textContent==='Ana'`));
  await p.eval(`${q("usermenu")}.click()`);
  check("A2 the account menu has an Account link", await p.eval(`${q("account-link")}.getAttribute('href')==='#/account'`));
  await go(p, "#/account");
  check("A3 the account page shows the email and an empty name field", await p.waitFor(`!!${q("account-form")}`) && await p.eval(`${q("account-email")}.textContent==='ana@example.test' && ${q("account-name")}.value===''`));
  await setName(p, "  Annabel <b>Test</b>  ");
  check("A4 saving shows a confirmation, and the name is trimmed and shown as plain text", await p.waitFor(`!!${q("account-saved")}`) && await p.eval(`${q("account-name")}.value==='Annabel <b>Test</b>' && !document.querySelector('#app b')`));
  check("A5 the account button follows at once", await p.eval(`document.getElementById('uname').textContent==='Annabel <b>Test</b>' && document.getElementById('avatar').textContent==='A'`));
  await setName(p, "Annabel Test");
  await p.waitFor(`!!${q("account-saved")}`); await sleep(200);
  await go(p, "#/");
  check("A6 the dashboard greets by the chosen first name", await p.waitFor(`!!${q("greeting")} && ${q("greeting")}.textContent.endsWith('Annabel.')`));
  await p.eval(`location.reload()`);
  check("A7 after a reload the name is still there", await p.waitFor(`!!${q("greeting")} && ${q("greeting")}.textContent.endsWith('Annabel.') && document.getElementById('uname').textContent==='Annabel Test'`));
  await go(p, "#/members");
  check("A8 her own member rows show the name, the email and (you)", await p.waitFor(`${qa("member-row")}.length>=2`) && await p.eval(`${qa("member-row")}.some((r) => r.cells[0].textContent==='Annabel Test (ana@example.test) (you)')`));
  await go(p, "#/account"); await p.waitFor(`!!${q("account-form")}`);
  await p.eval(`(()=>{ const i=${q("account-name")}; i.removeAttribute('maxlength'); })()`);
  await setName(p, "x".repeat(81));
  check("A9 a name of 81 characters is refused by the database with a message and nothing changes", await p.waitFor(`!!document.querySelector('#app .problem, #app [role=alert]')`) && await p.eval(`document.getElementById('uname').textContent==='Annabel Test'`));
  await p.shot(SHOTS, "a1-account");
  // a workspace Owner sees the name next to the email; someone outside the workspace does not get it
  const m = await login("maya");
  await m.waitFor(`!!${q("nav-dashboard")}`); await go(m, "#/members");
  check("A10 an Owner sees the chosen name next to the email in the member list", await m.waitFor(`${qa("member-row")}.length>=2`) && await m.eval(`${qa("member-row")}.some((r) => r.cells[0].textContent==='Annabel Test (ana@example.test)')`));
  check("A11 people without a chosen name still show the email alone", await m.eval(`${qa("member-row")}.some((r) => /^[a-z]+@example\\.test( \\(you\\))?$/.test(r.cells[0].textContent))`));
  // clearing
  await go(p, "#/account"); await p.waitFor(`!!${q("account-form")}`); await setName(p, "   ");
  check("A12 an empty name clears it and the email-derived name returns", await p.waitFor(`!!${q("account-saved")} && ${q("account-saved")}.textContent.includes('cleared')`) && await p.eval(`document.getElementById('uname').textContent==='Ana'`));
  await go(m, "#/"); await go(m, "#/members");
  check("A13 the Owner then sees the email alone again", await m.waitFor(`${qa("member-row")}.length>=2`) && await m.eval(`!${qa("member-row")}.some((r) => r.cells[0].textContent.includes('Annabel'))`));
  check("A14 no placeholder text leaks into the account page", await p.eval(`!/\\bnull\\b|undefined|NaN/.test(document.getElementById('app').innerText)`));
} finally { await chrome.close(); }
console.log(`${total - failed}/${total} passed`); process.exit(failed ? 1 : 0);
