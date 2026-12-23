// Browser journey for direct messages: start a conversation, send, read, unread badges, who can and cannot read. Real Chromium against the local demo gateway; synthetic data only.
// Usage: node test/e2e_messages.mjs [screenshotDir]
import { readFileSync, mkdirSync } from "node:fs";
import { launchChrome, newPage, sleep } from "./cdp.mjs";
const D = "/tmp/hub-demo"; const BASE = `http://127.0.0.1:${readFileSync(`${D}/port`, "utf8").trim()}`; const PW = JSON.parse(readFileSync(`${D}/passwords.json`, "utf8"));
const SHOTS = process.argv[2]; if (SHOTS) mkdirSync(SHOTS, { recursive: true });
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const chrome = await launchChrome({ port: 9350, profile: "/tmp/hub-chrome-msg" });
const q = (t) => `document.querySelector('[data-testid="${t}"]')`, qa = (t) => `[...document.querySelectorAll('[data-testid="${t}"]')]`;
async function login(who) { const p = await newPage(chrome); await p.send("Page.navigate", { url: BASE + "/" }); await p.waitFor(`!!${q("email")}`);
  await p.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(who + "@example.test")}; ${q("password")}.value=${JSON.stringify(PW[who + "@example.test"])}; ${q("signin")}.click(); })()`); return p; }
const go = async (p, h) => { await p.eval(`location.hash=${JSON.stringify(h)}`); await sleep(350); };
const badge = (p) => p.eval(`(() => { const b = ${q("msg-badge")}; return !b || b.hidden ? 0 : Number(b.textContent); })()`);
const compose = async (p, text) => { await p.eval(`(()=>{ ${q("msg-body")}.value=${JSON.stringify(text)}; ${q("msg-body")}.form.requestSubmit(); })()`); };
try {
  const m = await login("maya"); await m.waitFor(`!!${q("nav-dashboard")}`);
  const target = await m.eval(`(async () => { const { hub } = await import("/api.js"); for (const w of await hub.workspaces()) { if (w.role === "collaborator") continue; const people = await hub.people(w.workspace_id); if (people.some((x) => x.email === "ana@example.test")) return { id: w.workspace_id, name: w.name }; } return null; })()`);
  check("M0 set-up: the Owner and Ana share a workspace", !!target, JSON.stringify(target));
  const p = await login("ana"); await p.waitFor(`!!${q("nav-dashboard")}`);
  check("M1 the Messages item is a real page now, with no unread badge before anything is sent", await badge(p) === 0 && await p.eval(`!${q("msg-badge")} || ${q("msg-badge")}.hidden`));
  await go(p, "#/messages");
  check("M2 the page shows the start form and says there are no conversations", await p.waitFor(`!!${q("start-form")} && !!${q("no-convs")}`) && await p.eval(`!${q("coming-soon")}`));
  await p.eval(`(()=>{ const s=${q("start-workspace")}; s.value=[...s.options].find((o) => o.text===${JSON.stringify(target.name)}).value; s.dispatchEvent(new Event('change')); })()`);
  check("M3 a Collaborator can pick only the Owner and Admins of the workspace", await p.waitFor(`${q("start-person")}.options.length>1`) && await p.eval(`[...${q("start-person")}.options].slice(1).every((o) => /Owner|Admin/.test(o.text))`));
  await p.eval(`(()=>{ const s=${q("start-person")}; s.value=[...s.options].find((o) => o.text.includes('maya@')).value; s.dispatchEvent(new Event('change')); ${q("start-go")}.click(); })()`);
  check("M4 starting opens the conversation, empty", await p.waitFor(`/^#\\/messages\\/[0-9a-f-]{36}$/.test(location.hash) && !!${q("thread-empty")}`));
  const conv = await p.eval(`location.hash.split('/').pop()`);
  await compose(p, "Hello <b>Maya</b>\nsecond line");
  check("M5 a sent message appears as plain text, marked as mine", await p.waitFor(`${qa("message")}.length===1`) && await p.eval(`${qa("message")}[0].dataset.mine==='true' && ${qa("message")}[0].textContent.includes('Hello <b>Maya</b>') && !document.querySelector('#app b')`));
  await compose(p, "   ");
  await sleep(300);
  check("M6 a blank message is not sent", await p.eval(`${qa("message")}.length===1`));
  await p.shot(SHOTS, "m1-thread");
  await go(m, "#/messages");
  check("M7 the Owner sees an unread badge of 1 and the conversation with a preview", await m.waitFor(`${qa("conv")}.length===1`) && await m.eval(`${q("msg-badge")} && ${q("msg-badge")}.textContent==='1' && ${qa("conv-preview")}[0].textContent.startsWith('Hello <b>Maya</b>') && ${qa("conv")}[0].dataset.unread==='1'`));
  await m.eval(`${qa("conv-link")}[0].click()`);
  check("M8 opening it shows the message, not as theirs, and clears the unread badge", await m.waitFor(`${qa("message")}.length===1`) && await m.eval(`${qa("message")}[0].dataset.mine==='false'`) && await m.waitFor(`${q("msg-badge")}.hidden`));
  await compose(m, "Hi Ana");
  check("M9 the Owner replies", await m.waitFor(`${qa("message")}.length===2`));
  await go(p, "#/"); await sleep(300);
  check("M10 Ana sees the unread badge on Messages", await badge(p) === 1);
  await go(p, "#/messages/" + conv);
  check("M11 she reads the reply and the badge clears", await p.waitFor(`${qa("message")}.length===2`) && await p.waitFor(`${q("msg-badge")}.hidden`) && await p.eval(`${qa("message")}[1].dataset.mine==='false' && ${qa("message")}[1].textContent.includes('Hi Ana')`));
  // someone else cannot read it
  const e = await login("eli"); await e.waitFor(`!!${q("nav-dashboard")}`);
  await go(e, "#/messages/" + conv);
  check("M12 a third person gets a refusal and sees no messages", await e.waitFor(`!!document.querySelector('#app .problem, #app [role=alert]') || !!${q("thread-box")}`) && await e.eval(`${qa("message")}.length===0 && !document.getElementById('app').innerText.includes('Hi Ana')`));
  check("M13 ... and no conversation list entry for it", await e.eval(`${qa("conv-link")}.every((a) => !a.getAttribute('href').endsWith('${conv}'))`));
  check("M14 no placeholder text leaks into the messages page", await p.eval(`!/\\bnull\\b|undefined|NaN/.test(document.getElementById('app').innerText)`));
} finally { await chrome.close(); }
console.log(`${total - failed}/${total} passed`); process.exit(failed ? 1 : 0);
