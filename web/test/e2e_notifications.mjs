// Browser journey for notifications: the sidebar badge, the list, opening and marking read, who is (not) told. Real Chromium against the local demo gateway; synthetic data only.
// Usage: node test/e2e_notifications.mjs [screenshotDir]
import { readFileSync, mkdirSync } from "node:fs";
import { launchChrome, newPage, sleep } from "./cdp.mjs";
const D = "/tmp/hub-demo"; const BASE = `http://127.0.0.1:${readFileSync(`${D}/port`, "utf8").trim()}`; const PW = JSON.parse(readFileSync(`${D}/passwords.json`, "utf8"));
const SHOTS = process.argv[2]; if (SHOTS) mkdirSync(SHOTS, { recursive: true });
let total = 0, failed = 0; const check = (n, ok, d = "") => { total++; if (!ok) failed++; console.log((ok ? "PASS " : "FAIL ") + n + (ok ? "" : "  <- " + d)); return ok; };
const chrome = await launchChrome({ port: 9349, profile: "/tmp/hub-chrome-notif" });
const q = (t) => `document.querySelector('[data-testid="${t}"]')`, qa = (t) => `[...document.querySelectorAll('[data-testid="${t}"]')]`;
async function login(who) { const p = await newPage(chrome); await p.send("Page.navigate", { url: BASE + "/" }); await p.waitFor(`!!${q("email")}`);
  await p.eval(`(()=>{ ${q("email")}.value=${JSON.stringify(who + "@example.test")}; ${q("password")}.value=${JSON.stringify(PW[who + "@example.test"])}; ${q("signin")}.click(); })()`); return p; }
const go = async (p, h) => { await p.eval(`location.hash=${JSON.stringify(h)}`); await sleep(300); };
const badge = (p) => p.eval(`(() => { const b = ${q("notif-badge")}; return !b || b.hidden ? 0 : Number(b.textContent); })()`);
const texts = (p) => p.eval(`${qa("notif-text")}.map((e) => e.textContent)`);
try {
  // maya (Owner) posts an announcement into a workspace that ana belongs to
  const m = await login("maya"); await m.waitFor(`!!${q("nav-dashboard")}`);
  const target = await m.eval(`(async () => { const { hub } = await import("/api.js"); for (const w of await hub.workspaces()) { if (w.role === "collaborator") continue; const people = await hub.people(w.workspace_id); if (people.some((x) => x.email === "ana@example.test")) { await hub.post(w.workspace_id, "Roster update", "text"); return { id: w.workspace_id, name: w.name }; } } return null; })()`);
  check("N0 set-up: the Owner posted an announcement in a workspace that Ana belongs to", !!target, JSON.stringify(target));
  let p = await login("ana"); await p.waitFor(`!!${q("nav-dashboard")}`);
  check("N1 the Notifications item shows an unread count", await p.waitFor(`${q("notif-badge")} && !${q("notif-badge")}.hidden`));
  const b0 = await badge(p);
  check("N2 the count is a positive whole number", Number.isInteger(b0) && b0 > 0, String(b0));
  await go(p, "#/notifications");
  check("N3 the page lists notifications (not a Coming soon page)", await p.waitFor(`${qa("notif").length}>0`) && await p.eval(`!${q("coming-soon")}`));
  check("N4 the announcement is listed, as text, with its workspace", (await texts(p)).includes(`New announcement in ${target.name}: "Roster update".`), JSON.stringify(await texts(p)));
  check("N5 unread rows are marked and number as many as the badge says", await p.eval(`${qa("notif")}.filter((e) => e.dataset.unread==='true').length`) === b0);
  check("N6 task assignments are listed too, linking to the task", await p.eval(`${qa("notif")}.some((e) => e.dataset.kind==='task_assigned' && /#\\/w\\/[0-9a-f-]{36}\\/t\\/[0-9a-f-]{36}$/.test(e.querySelector('a').getAttribute('href')))`));
  await p.shot(SHOTS, "n1-notifications");
  // mark one read with its button
  await p.eval(`${qa("notif-read")}[0].click()`);
  check("N7 Mark as read lowers the badge by one at once", await p.waitFor(`(() => { const b = ${q("notif-badge")}; return (b.hidden ? 0 : Number(b.textContent)) === ${b0 - 1}; })()`));
  // open the announcement: it is marked read and the workspace opens
  const idx = await p.eval(`${qa("notif")}.findIndex((e) => e.dataset.kind==='announcement' && e.dataset.unread==='true')`);
  if (idx >= 0) {
    await p.eval(`${qa("notif")}[${idx}].querySelector('a').click()`);
    check("N8 opening an announcement notice opens its workspace", await p.waitFor(`location.hash==='#/w/${target.id}'`));
    await go(p, "#/notifications"); await p.waitFor(`${qa("notif").length}>0`);
    check("N9 ... and the notice is now read", await p.eval(`${qa("notif")}.some((e) => e.dataset.kind==='announcement' && e.textContent.includes('Roster update') && e.dataset.unread==='false')`));
  } else check("N8 the announcement notice was already read before it could be opened", false, "no unread announcement");
  await p.eval(`${q("notif-unread-only")}.click()`);
  check("N10 'Unread only' hides the read ones", await p.waitFor(`${qa("notif")}.every((e) => e.dataset.unread==='true')`));
  await p.eval(`${q("notif-mark-all")}.click()`);
  check("N11 Mark all as read clears the badge and the unread list", await p.waitFor(`(() => { const b = ${q("notif-badge")}; return b.hidden; })()`) && await p.waitFor(`!!${q("notif-empty")}`));
  await p.eval(`${q("notif-unread-only")}.click()`);
  check("N12 the full list still has them, all read", await p.waitFor(`${qa("notif").length}>0 && ${qa("notif")}.every((e) => e.dataset.unread==='false')`));
  await go(p, "#/"); await sleep(400);
  check("N13 the badge stays hidden after moving to another page", await badge(p) === 0);
  check("N14 no placeholder text leaks into the notifications page", await (async () => { await go(p, "#/notifications"); await p.waitFor(`${qa("notif").length}>0`); return p.eval(`!/\\bnull\\b|undefined|NaN/.test(document.getElementById('app').innerText)`); })());
  // the author was not told about their own announcement
  await go(m, "#/notifications"); await m.waitFor(`!!${q("notif-list")}`); await sleep(300);
  check("N15 the Owner who posted it has no notice about it", !(await texts(m)).some((t) => t.includes("Roster update")), JSON.stringify(await texts(m)));
} finally { await chrome.close(); }
console.log(`${total - failed}/${total} passed`); process.exit(failed ? 1 : 0);
