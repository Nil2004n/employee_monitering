import { hub, wsapi, account, notifications, messages, session, signIn, signOut, resendConfirmation, adoptSession, restoreSession } from "./api.js";
import { config } from "./config.js";
import { h, UUID, explain, problem, roleLabel, isAdmin, nav, accent, iconGlyph, fmtDay, personLabel } from "./ui.js";
import { teamPage } from "./team.js";
import { livePage } from "./live.js";
import { signUpView, confirmView, confirmFailedView, createWorkspaceView, emptyState, inviteView, settingsPage } from "./admin.js";
import { timeIndex, employeePage, sessionPage } from "./time.js";
import { tasksIndex, taskPage } from "./tasks.js";
import { profilePage, publicView } from "./profile.js";
import { initShell, setSignedIn, setUnread, drawSidebar, drawWorkspaces, comingSoon } from "./shell.js";
import { notificationsPage } from "./notifications.js";
import { messagesPage, leaveMessages } from "./messages.js";
import { accountPage } from "./account.js";
import { searchPage } from "./search.js";
import { membersOverviewPage } from "./dashboard.js";
import { dashboardPage } from "./dashpage.js";
import { tasksPage } from "./taskspage.js";
import { activityPage, memberPage } from "./activitypage.js";

const app = document.getElementById("app");
const signoutBtn = document.getElementById("signout");
const banner = document.getElementById("banner");

const show = (...nodes) => { app.replaceChildren(...nodes); app.focus({ preventScroll: true }); };
const fmt = (iso) => new Date(iso).toLocaleString();

let notifTimer = null;
const refreshUnread = () => { notifications.unread().then((n) => setUnread(n, "notifications")).catch(() => {}); messages.unread().then((n) => setUnread(n, "messages")).catch(() => {}); };   // optional: without the notifications migration the badge simply stays hidden
/** Keeps the Notifications badge current while someone is signed in: once now, then every minute while the tab is visible. */
function watchNotifications() {
  if (!session.signedIn) { if (notifTimer) { clearInterval(notifTimer); notifTimer = null; } setUnread(0, "notifications"); setUnread(0, "messages"); return; }
  if (notifTimer) { refreshUnread(); return; }   // every page change also refreshes the count
  refreshUnread(); notifTimer = setInterval(() => { if (document.visibilityState === "visible") refreshUnread(); }, 60000);
}
let profileFor = null, profileReady = Promise.resolve(), chosenName = null;
/** Reads the chosen name once per signed-in account; without the profile migration (or on any error) the email-derived name stays. */
function ensureProfile() {
  if (!session.signedIn) { profileFor = null; chosenName = null; return Promise.resolve(); }
  if (profileFor !== session.email) {
    profileFor = session.email;
    profileReady = account.get().then((p) => { chosenName = p.display_name || null; }).catch(() => { chosenName = null; }).then(() => setSignedIn(session.email, chosenName));
  }
  return profileReady;
}
function chrome() {
  setSignedIn(session.signedIn ? session.email : null, chosenName);
  if (config.demoNotice) { banner.hidden = false; banner.textContent = config.demoNotice; }
}

function signInView(message) {
  const email = h("input", { id: "email", type: "email", autocomplete: "username", required: true, "data-testid": "email" });
  const pw = h("input", { id: "password", type: "password", autocomplete: "current-password", required: true, "data-testid": "password" });
  const err = h("div");
  if (message) err.append(problem(message));
  const form = h("form", { class: "card narrow", onsubmit: async (ev) => {
    ev.preventDefault();
    err.replaceChildren();
    try { await signIn(email.value.trim(), pw.value); pw.value = ""; const back = nav.returnTo; nav.returnTo = null; if (back && location.hash !== back) { location.hash = back; return; } await route(); }
    catch (e) {
      if (e.code === "email_not_confirmed") err.replaceChildren(problem("Confirm your email address first: open the link we sent you."), h("button", { type: "button", "data-testid": "signin-resend", text: "Send the confirmation link again", onclick: async () => { try { await resendConfirmation(email.value.trim()); err.replaceChildren(h("p", { role: "status", "data-testid": "signin-resent", text: "If that address is waiting for confirmation, a new link was sent." })); } catch (er) { err.replaceChildren(problem(er.status === 429 ? "Please wait a minute before asking again." : explain(er))); } } }));
      else err.replaceChildren(problem(e.status === 400 ? "Email or password is not correct." : e.status === 429 ? "Too many attempts. Try again in a minute." : explain(e)));
    }
  } },
    h("h1", { text: "Sign in" }),
    h("label", { for: "email", text: "Email" }), email,
    h("label", { for: "password", text: "Password" }), pw,
    h("button", { type: "submit", "data-testid": "signin", text: "Sign in" }), err,
    h("p", { class: "hint", text: "Use the same account as the KeyRing agent." }), h("p", { class: "hint" }, "New here? ", h("a", { href: "#/signup", "data-testid": "to-signup", text: "Create an account" }), "."));
  show(form);
}

/** Home: the dashboard. A person with no workspace yet gets the first-steps page instead. */
async function home() {
  show(h("p", { text: "Loading your workspaces…" }));
  let list;
  try { list = await hub.workspaces(); } catch (e) { if (!session.signedIn) return; return show(problem(explain(e))); }   // a session that just ended has already shown the sign-in form
  drawWorkspaces(list, null);
  if (!list.length) return landing(list);
  const box = h("section", { class: "dash" }); show(box);
  try { await dashboardPage(box, list); } catch (e) { box.replaceChildren(problem(explain(e))); }
}

/** "My workspace": every workspace as a card, the class-code form, and the deleted workspaces that can still be restored. */
async function landing(known) {
  let list = known;
  if (!list) { show(h("p", { text: "Loading your workspaces…" })); try { list = await hub.workspaces(); } catch (e) { if (!session.signedIn) return; return show(problem(explain(e))); } drawWorkspaces(list, null); }
  const joinBox = joinForm();
  if (!list.length) return show(h("p", { class: "visually-hidden", "data-testid": "no-workspaces", text: "You are not a member of any workspace yet." }), emptyState(joinBox));
  const deletedBox = h("div"); deletedPanel(deletedBox);
  show(h("h1", { text: "Your workspaces" }), h("p", {}, h("a", { href: "#/new", class: "button", "data-testid": "to-create", text: "Create a workspace" })), joinBox, h("ul", { class: "cards", "data-testid": "workspace-list" }, list.map((w) =>
    accent(h("li", { class: "card", "data-testid": "workspace" },
      h("h2", {}, w.icon ? h("span", { class: "wsicon", "aria-hidden": "true", text: iconGlyph(w.icon) + " " }) : null, h("a", { href: "#/w/" + w.workspace_id, text: w.name }), w.archived_at ? [" ", h("span", { class: "badge warn", "data-testid": "ws-archived", text: "Archived: read-only" })] : null),
      w.description ? h("p", { class: "wsdesc", "data-testid": "ws-description", text: w.description }) : null,
      w.target_date ? h("p", { class: "small", "data-testid": "ws-target", text: "Target date: " + fmtDay(w.target_date) }) : null,
      h("span", { class: "badge " + w.role, "data-testid": "role", "data-role": w.role, text: roleLabel(w.role) }),
      h("p", { class: "hint", text: "Clock-in code for the agent: " }, h("code", { text: w.clock_in_code }),
        " (used to start a session on your device; it is not a way to join a workspace)")), w.color))), deletedBox);
}

/** Workspaces the person owns that they deleted in the last 30 days, with Restore. Shown only when there are some. */
async function deletedPanel(box) {
  let rows = []; try { rows = await wsapi.deleted(); } catch (e) { return; }
  if (!rows.length) return;
  box.replaceChildren(h("section", { class: "card", "data-testid": "deleted-workspaces" }, h("h2", { text: "Deleted workspaces" }),
    h("p", { class: "hint", text: "Hidden from everyone. The Owner can restore a deleted workspace for 30 days; it comes back archived (read-only)." }),
    h("ul", {}, rows.map((r) => h("li", { "data-testid": "deleted-row" }, `${r.name} (${r.identifier}), deleted ${fmtDay(String(r.deleted_at).slice(0, 10))}. `,
      r.restorable ? h("button", { type: "button", "data-testid": "restore-workspace", text: "Restore", onclick: async (ev) => { ev.target.disabled = true; try { await wsapi.restore(r.workspace_id); route(); } catch (e) { ev.target.disabled = false; box.append(problem(explain(e))); } } }) : "The 30 days have passed: it can no longer be restored."))))); }

function joinForm() {
  const input = h("input", { id: "join-code", "data-testid": "join-code", maxlength: "20", autocomplete: "off", spellcheck: "false" });
  const status = h("div");
  return h("form", { class: "card", "data-testid": "join-form", onsubmit: async (ev) => {
    ev.preventDefault(); status.replaceChildren();
    try { const w = await hub.join(input.value); location.hash = "#/w/" + w; }
    catch (e) { status.replaceChildren(problem(/another organisation|confirm your email/.test(e.message || "") ? e.message : e.status === 401 || e.status === 403 ? "That class code is not valid, or joining is turned off." : explain(e))); } } },
    h("h2", { text: "Have a class code?" }), h("label", { for: "join-code", text: "Class code (from the person who invited you). You join as a Collaborator." }), input,
    h("button", { type: "submit", "data-testid": "join-submit", text: "Join" }), status);
}

async function workspace(id, tab, extra) {
  if (!UUID.test(id)) return show(problem("That workspace link is not valid."));
  sidebar("workspaces", id);
  const head = h("div", { class: "wshead", "data-testid": "ws-header" });
  const teamTab = h("a", { href: "#/w/" + id + "/team", class: tab === "team" ? "on" : "", "aria-current": tab === "team" ? "page" : null, "data-testid": "tab-team", hidden: true, text: "Team" });
  const liveTab = h("a", { href: "#/w/" + id + "/live", class: tab === "live" ? "on" : "", "aria-current": tab === "live" ? "page" : null, "data-testid": "tab-live", hidden: true, text: "Live" });
  const tabs = h("nav", { class: "tabs", "aria-label": "Workspace sections" },
    h("a", { href: "#/w/" + id, class: tab === "announcements" ? "on" : "", "aria-current": tab === "announcements" ? "page" : null, "data-testid": "tab-announcements", text: "Announcements" }),
    h("a", { href: "#/w/" + id + "/people", class: tab === "people" ? "on" : "", "aria-current": tab === "people" ? "page" : null, "data-testid": "tab-people", text: "People" }),
    teamTab,
    liveTab,
    h("a", { href: "#/w/" + id + "/tasks", class: tab === "tasks" || tab === "task" ? "on" : "", "aria-current": tab === "tasks" ? "page" : null, "data-testid": "tab-tasks", text: "Tasks" }),
    h("a", { href: "#/w/" + id + "/profile", class: tab === "profile" || tab === "profilepage" ? "on" : "", "data-testid": "tab-profile", text: "Profile" }),
    h("a", { href: "#/w/" + id + "/settings", class: tab === "settings" ? "on" : "", "data-testid": "tab-settings", text: "Settings" }),
    h("a", { href: "#/w/" + id + "/time", class: tab === "time" ? "on" : "", "aria-current": tab === "time" ? "page" : null, "data-testid": "tab-time", text: "Sessions & timesheets" }),
    h("a", { href: "#/", text: "All workspaces" }));
  const body = h("section");
  show(head, tabs, body);
  // Which workspace this is, and your role in it, from the workspace list the page already loads (no extra request); the Team tab is shown to the Owner and Admins.
  // Display only: the Team page and every action behind it are authorized by the database. A failure here never blocks the page itself.
  hub.workspaces().then((list) => {
    const w = list.find((x) => x.workspace_id === id); if (!w) return;
    // replaceChildren turns a null argument into the TEXT "null": only real nodes are passed
    head.replaceChildren(...[w.icon ? h("span", { class: "wsicon", "aria-hidden": "true", text: iconGlyph(w.icon) + " " }) : null, h("span", { class: "wsname", "data-testid": "ws-name", text: w.name }), " ", h("span", { class: "badge " + w.role, "data-testid": "ws-role", "data-role": w.role, text: roleLabel(w.role) }),
      w.description ? h("p", { class: "wsdesc small", "data-testid": "ws-description", text: w.description }) : null, w.target_date ? h("p", { class: "small", "data-testid": "ws-target", text: "Target date: " + fmtDay(w.target_date) }) : null].filter((x) => x != null));
    if (w.archived_at) head.append(h("span", { class: "badge warn", "data-testid": "ws-archived", text: "Archived: read-only" }));
    accent(head, w.color);
    if (isAdmin(w.role)) { teamTab.hidden = false; liveTab.hidden = false; }
  }).catch(() => {});
  try {
    if (tab === "team") await teamPage(id, body);
    else if (tab === "live") await livePage(id, body);
    else if (tab === "people") await peopleView(id, body);
    else if (tab === "time") await timeIndex(id, body);
    else if (tab === "employee") await employeePage(id, extra, body);
    else if (tab === "session") await sessionPage(id, extra, body);
    else if (tab === "tasks") await tasksIndex(id, body);
    else if (tab === "settings") await settingsPage(id, extra || "general", body);
    else if (tab === "profile") { const ctx = await (await import("./api.js")).mon.context(id); location.replace(`#/w/${id}/p/${ctx.my_employee_id}`); }
    else if (tab === "profilepage") await profilePage(id, extra, body);
    else if (tab === "task") await taskPage(id, extra, body);
    else await announcementsView(id, body);
  } catch (e) { body.replaceChildren(problem(explain(e))); }
}

async function peopleView(id, into) {
  const rows = await hub.people(id);
  const me = rows.find((r) => r.is_me); const mine = me && me.role; const admin = isAdmin(mine);
  const status = h("div");
  const parts = [h("h1", { text: "People" }),
    h("p", { class: "hint", text: admin ? "As an Owner or Admin you see everyone in this workspace." : "You see the Owner and Admins of this workspace, and yourself." }),
    admin ? h("p", {}, h("a", { href: `#/w/${id}/settings/members`, "data-testid": "manage-members", text: "Manage members, roles and invitations" })) : null, status,
    h("table", { "data-testid": "people" },
      h("thead", {}, h("tr", {}, h("th", { text: "Email" }), h("th", { text: "Role" }), h("th", { text: "Joined" }), h("th", { text: "" }))),
      h("tbody", {}, rows.map((r) => h("tr", { "data-testid": "person", "data-role": r.role },
        h("td", { text: personLabel(r) }),
        h("td", {}, h("span", { class: "badge " + r.role, "data-testid": "person-role", text: roleLabel(r.role) })),
        h("td", { text: fmt(r.joined_at) }),
        h("td", {}, r.is_me && r.role !== "owner" ? h("button", { type: "button", "data-testid": "leave", text: "Leave workspace", onclick: async () => { status.replaceChildren(); if (!confirm("Leave this workspace?")) return; try { await hub.removeMember(id, r.employee_id); location.hash = "#/"; } catch (e) { status.replaceChildren(problem(explain(e))); } } }) : null)))))];
  into.replaceChildren(...parts.filter(Boolean));
}

async function announcementsView(id, into) {
  const [items, people] = await Promise.all([hub.announcements(id), hub.people(id)]);
  const canManage = people.some((p) => p.is_me && isAdmin(p.role));   // display only; the database decides
  const feed = h("div", { "data-testid": "feed" });
  const status = h("div");
  const render = (list) => {
    if (!list.length) return feed.replaceChildren(h("p", { "data-testid": "empty", text: "No announcements yet." }));
    feed.replaceChildren(...list.map((a) => item(a, status, refresh)));
  };
  const refresh = async () => { try { render(await hub.announcements(id)); } catch (e) { feed.replaceChildren(problem(explain(e))); } };
  const nodes = [h("h1", { text: "Announcements" })];
  if (canManage) nodes.push(composer(id, status, refresh));
  nodes.push(status, feed);
  into.replaceChildren(...nodes);
  render(items);
}

function composer(id, status, refresh) {
  const title = h("input", { id: "ptitle", maxlength: "120", required: true, "data-testid": "new-title" });
  const text = h("textarea", { id: "pbody", rows: "4", maxlength: "5000", required: true, "data-testid": "new-body" });
  return h("form", { class: "card", "data-testid": "composer", onsubmit: async (ev) => {
    ev.preventDefault(); status.replaceChildren();
    try { await hub.post(id, title.value, text.value); title.value = ""; text.value = ""; await refresh(); }
    catch (e) { status.replaceChildren(problem(explain(e))); }
  } },
    h("h2", { text: "New announcement" }),
    h("label", { for: "ptitle", text: "Title" }), title,
    h("label", { for: "pbody", text: "Message (plain text)" }), text,
    h("button", { type: "submit", "data-testid": "post", text: "Post" }));
}

function item(a, status, refresh) {
  const view = h("article", { class: "card", "data-testid": "announcement", "data-id": a.id });
  const draw = () => {
    const edited = a.updated_at !== a.created_at && new Date(a.updated_at) - new Date(a.created_at) > 1000;
    view.replaceChildren(
      h("h2", { "data-testid": "a-title", text: a.title }),
      h("p", { class: "msg", "data-testid": "a-body", text: a.body }),
      h("p", { class: "hint", text: a.author_email + " · " + fmt(a.created_at) + (edited ? " · edited" : "") }),
      a.can_manage ? h("p", { class: "actions" },
        h("button", { class: "link", "data-testid": "edit", onclick: edit, text: "Edit" }),
        h("button", { class: "link danger", "data-testid": "delete", onclick: confirmDelete, text: "Delete" })) : null);
  };
  const edit = () => {
    const t = h("input", { maxlength: "120", value: a.title, "data-testid": "edit-title" });
    const b = h("textarea", { rows: "4", maxlength: "5000", "data-testid": "edit-body" }); b.value = a.body;
    view.replaceChildren(t, b, h("p", { class: "actions" },
      h("button", { "data-testid": "save", text: "Save", onclick: async () => {
        status.replaceChildren();
        try { await hub.update(a.id, t.value, b.value); await refresh(); } catch (e) { status.replaceChildren(problem(explain(e))); }
      } }),
      h("button", { class: "link", text: "Cancel", onclick: draw })));
  };
  const confirmDelete = () => {
    view.replaceChildren(h("p", { text: "Delete this announcement? This cannot be undone." }),
      h("p", { class: "actions" },
        h("button", { class: "danger", "data-testid": "confirm-delete", text: "Delete", onclick: async () => {
          status.replaceChildren();
          try { await hub.remove(a.id); await refresh(); } catch (e) { status.replaceChildren(problem(explain(e))); }
        } }),
        h("button", { class: "link", text: "Cancel", onclick: draw })));
  };
  draw();
  return view;
}

// The Auth provider sends people back from a confirmation email with the result in the fragment: #access_token=... (success) or #error=... (expired, used).
async function authFragment() {
  const f = new URLSearchParams(location.hash.slice(1));
  history.replaceState(null, "", location.pathname + location.search);          // the token never stays in the address bar or the history
  if (f.get("access_token")) { try { await adoptSession(f.get("access_token"), f.get("refresh_token"), Number(f.get("expires_in")) || undefined); } catch (e) { show(confirmFailedView()); return; } location.hash = "#/"; return route(); }
  show(confirmFailedView());
}

async function route() {
  if (/^#(access_token|error)=/.test(location.hash)) return authFragment();
  leaveMessages();
  chrome();
  await ensureProfile();
  watchNotifications();
  const parts = location.hash.replace(/^#\/?/, "").split("/").filter(Boolean);
  if (parts[0] === "p") { const box = h("section"); show(h("p", { class: "crumbs" }, session.signedIn ? h("a", { href: "#/", text: "Back to your workspaces" }) : h("a", { href: "#/signin", text: "Sign in" })), box); return publicView(parts, box); }
  if (parts[0] === "signup") return show(signUpView());
  if (parts[0] === "confirm" && parts[1]) return show(confirmView(parts[1], () => route()));
  if (!session.signedIn && parts[0] === "invite") nav.returnTo = location.hash;   // come back to this invitation after signing in or creating an account
  if (!session.signedIn) { const m = pendingNotice; pendingNotice = null; return signInView(m || (parts[0] === "invite" ? "Sign in with the invited account to see this invitation." : undefined)); }
  if (parts[0] === "new") { sidebar("workspaces"); return show(createWorkspaceView()); }
  if (parts[0] === "invite" && parts[1]) { sidebar("invitations"); return show(inviteView(parts[1])); }
  if (parts[0] === "w" && parts[1]) {
    const sec = parts[2];
    if (sec === "settings") return workspace(parts[1], "settings", parts[3] === "members" ? "members" : "general");
    if (sec === "team") return workspace(parts[1], "team");
    if (sec === "live") return workspace(parts[1], "live");
    if (sec === "people") return workspace(parts[1], "people");
    if (sec === "time") return workspace(parts[1], "time");
    if (sec === "tasks") return workspace(parts[1], "tasks");
    if (sec === "profile") return workspace(parts[1], "profile");
    if (sec === "p" && parts[3]) return workspace(parts[1], "profilepage", parts[3]);
    if (sec === "t" && parts[3]) return workspace(parts[1], "task", parts[3]);
    if (sec === "e" && parts[3]) return workspace(parts[1], "employee", parts[3]);
    if (sec === "s" && parts[3]) return workspace(parts[1], "session", parts[3]);
    return workspace(parts[1], "announcements");
  }
  if (parts[0] === "account") return section("account", (box) => accountPage(box, session.email, (n) => { chosenName = n; setSignedIn(session.email, n); }), true);
  if (parts[0] === "search") { let q = ""; try { q = decodeURIComponent(parts[1] || ""); } catch { /* a broken escape is treated as no text */ } return section("search", (box) => searchPage(box, q), true); }
  if (parts[0] === "messages") { const c = UUID.test(parts[1] || "") ? parts[1] : null; return section("messages", (box) => messagesPage(box, c, refreshUnread), true); }
  if (parts[0] === "notifications") return section("notifications", (box) => notificationsPage(box, refreshUnread), true);
  if (parts[0] === "workspaces") return section("workspaces", landing);
  if (parts[0] === "tasks") return section("tasks", tasksPage, true);
  if (parts[0] === "members") return section("members", membersOverviewPage, true);
  if (parts[0] === "activity") { if (parts[1] === "m" && parts[2]) { let em = ""; try { em = decodeURIComponent(parts[2]); } catch { /* a broken escape is treated as no one */ } return section("activity", (box) => memberPage(box, em), true); } return section("activity", activityPage, true); }
  if (["invitations", "download", "help"].includes(parts[0])) { sidebar(NAV_FOR[parts[0]] || null); return show(comingSoon(parts[0])); }
  sidebar("dashboard");
  return home();
}

const NAV_FOR = { invitations: "invitations", messages: "messages", download: "download", notifications: "notifications" };
/** The sidebar for this page; the workspace list is fetched in the background and never holds the page up. */
function sidebar(active, wsId) { drawSidebar(active, lastList, wsId || null); hub.workspaces().then((l) => { lastList = l; drawWorkspaces(l, wsId || null); }).catch(() => {}); }
let lastList = [];
/** A cross-workspace page in the new frame. `fill` receives the page element. */
async function section(key, fn, withBox) {
  sidebar(key);
  if (!withBox) return fn();
  const box = h("section", { class: "dash" }); show(box);
  try { await fn(box); } catch (e) { box.replaceChildren(problem(explain(e))); }
}

let pendingNotice = null;   // shown once on the next sign-in page (the route pass that follows a hash change would otherwise wipe it)
window.addEventListener("keyring:session-expired", () => { pendingNotice = "Your session has expired. Sign in again."; if (location.hash !== "#/") location.hash = "#/"; else route(); });
signoutBtn.addEventListener("click", () => { signOut(); location.hash = "#/"; route(); });
window.addEventListener("hashchange", route);
initShell();
restoreSession().catch(() => false).then(() => route());   // pick up this tab's session first, so a reload does not sign you out
