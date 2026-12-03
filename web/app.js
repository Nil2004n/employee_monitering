import { hub, session, signIn, signOut } from "./api.js";
import { config } from "./config.js";
import { h, UUID, explain, problem, roleLabel, isTeacher } from "./ui.js";
import { timeIndex, employeePage, sessionPage } from "./time.js";
import { tasksIndex, taskPage } from "./tasks.js";
import { profilePage, publicView } from "./profile.js";

const app = document.getElementById("app");
const who = document.getElementById("who");
const signoutBtn = document.getElementById("signout");
const banner = document.getElementById("banner");

const show = (...nodes) => { app.replaceChildren(...nodes); app.focus({ preventScroll: true }); };
const fmt = (iso) => new Date(iso).toLocaleString();

function chrome() {
  who.textContent = session.signedIn ? session.email : "";
  signoutBtn.hidden = !session.signedIn;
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
    try { await signIn(email.value.trim(), pw.value); pw.value = ""; await route(); }
    catch (e) { err.replaceChildren(problem(e.status === 400 ? "Email or password is not correct." : explain(e))); }
  } },
    h("h1", { text: "Sign in" }),
    h("label", { for: "email", text: "Email" }), email,
    h("label", { for: "password", text: "Password" }), pw,
    h("button", { type: "submit", "data-testid": "signin", text: "Sign in" }), err,
    h("p", { class: "hint", text: "Use the same account as the KeyRing agent. There is no sign-up here; accounts are created by your administrator." }));
  show(form);
}

async function landing() {
  show(h("p", { text: "Loading your workspaces…" }));
  let list;
  try { list = await hub.workspaces(); } catch (e) { return show(problem(explain(e))); }
  const joinBox = joinForm();
  if (!list.length) return show(h("div", { class: "card" }, h("h1", { text: "Workspaces" }),
    h("p", { "data-testid": "no-workspaces", text: "You are not a member of any workspace yet. Ask a teacher for the class code and join below." })), joinBox);
  show(h("h1", { text: "Your workspaces" }), joinBox, h("ul", { class: "cards", "data-testid": "workspace-list" }, list.map((w) =>
    h("li", { class: "card", "data-testid": "workspace" },
      h("h2", {}, h("a", { href: "#/w/" + w.workspace_id, text: w.name })),
      h("span", { class: "badge " + w.role, "data-testid": "role", "data-role": w.role, text: roleLabel(w.role) }),
      h("p", { class: "hint", text: "Clock-in code for the agent: " }, h("code", { text: w.clock_in_code }),
        " (used to start a session on your device; it is not a way to join a workspace)")))));
}

function joinForm() {
  const input = h("input", { id: "join-code", "data-testid": "join-code", maxlength: "20", autocomplete: "off", spellcheck: "false" });
  const status = h("div");
  return h("form", { class: "card", "data-testid": "join-form", onsubmit: async (ev) => {
    ev.preventDefault(); status.replaceChildren();
    try { const w = await hub.join(input.value); location.hash = "#/w/" + w; }
    catch (e) { status.replaceChildren(problem(e.status === 401 || e.status === 403 ? "That class code is not valid, or joining is turned off." : explain(e))); } } },
    h("h2", { text: "Join a class" }), h("label", { for: "join-code", text: "Class code (from a teacher). You join as a student." }), input,
    h("button", { type: "submit", "data-testid": "join-submit", text: "Join" }), status);
}

async function workspace(id, tab, extra) {
  if (!UUID.test(id)) return show(problem("That workspace link is not valid."));
  const tabs = h("nav", { class: "tabs", "aria-label": "Workspace sections" },
    h("a", { href: "#/w/" + id, class: tab === "announcements" ? "on" : "", "aria-current": tab === "announcements" ? "page" : null, "data-testid": "tab-announcements", text: "Announcements" }),
    h("a", { href: "#/w/" + id + "/people", class: tab === "people" ? "on" : "", "aria-current": tab === "people" ? "page" : null, "data-testid": "tab-people", text: "People" }),
    h("a", { href: "#/w/" + id + "/tasks", class: tab === "tasks" || tab === "task" ? "on" : "", "aria-current": tab === "tasks" ? "page" : null, "data-testid": "tab-tasks", text: "Tasks" }),
    h("a", { href: "#/w/" + id + "/profile", class: tab === "profile" || tab === "profilepage" ? "on" : "", "data-testid": "tab-profile", text: "Profile" }),
    h("a", { href: "#/w/" + id + "/time", class: tab === "time" ? "on" : "", "aria-current": tab === "time" ? "page" : null, "data-testid": "tab-time", text: "Sessions & timesheets" }),
    h("a", { href: "#/", text: "All workspaces" }));
  const body = h("section");
  show(tabs, body);
  try {
    if (tab === "people") await peopleView(id, body);
    else if (tab === "time") await timeIndex(id, body);
    else if (tab === "employee") await employeePage(id, extra, body);
    else if (tab === "session") await sessionPage(id, extra, body);
    else if (tab === "tasks") await tasksIndex(id, body);
    else if (tab === "profile") { const ctx = await (await import("./api.js")).mon.context(id); location.replace(`#/w/${id}/p/${ctx.my_employee_id}`); }
    else if (tab === "profilepage") await profilePage(id, extra, body);
    else if (tab === "task") await taskPage(id, extra, body);
    else await announcementsView(id, body);
  } catch (e) { body.replaceChildren(problem(explain(e))); }
}

async function peopleView(id, into) {
  const rows = await hub.people(id);
  const me = rows.find((r) => r.is_me); const mine = me && me.role; const teacher = isTeacher(mine); const owner = mine === "owner";
  const status = h("div"); const redraw = () => peopleView(id, into);
  const act = (fn) => async () => { status.replaceChildren(); try { await fn(); await redraw(); } catch (e) { status.replaceChildren(problem(explain(e))); } };
  const controls = (r) => {
    const out = [];
    if (r.role === "employee" && teacher) out.push(h("button", { type: "button", "data-testid": "make-teacher", text: "Make teacher", onclick: act(() => hub.setRole(id, r.employee_id, "manager")) }));
    if (r.role === "manager" && owner) out.push(h("button", { type: "button", "data-testid": "make-student", text: "Make student", onclick: act(() => hub.setRole(id, r.employee_id, "employee")) }),
      h("button", { type: "button", "data-testid": "make-owner", text: "Make owner", onclick: act(() => { if (confirm("Hand ownership of this class to this teacher? You become a teacher.")) return hub.setRole(id, r.employee_id, "owner"); }) }));
    if (r.role !== "owner" && (r.is_me || (r.role === "employee" && teacher) || (r.role === "manager" && owner)))
      out.push(h("button", { type: "button", "data-testid": r.is_me ? "leave" : "remove", text: r.is_me ? "Leave class" : "Remove", onclick: act(() => { if (confirm(r.is_me ? "Leave this class?" : "Remove this person from the class?")) return hub.removeMember(id, r.employee_id).then(() => { if (r.is_me) location.hash = "#/"; }); }) }));
    return out;
  };
  const parts = [h("h1", { text: "People" }),
    h("p", { class: "hint", text: teacher ? "As a teacher you see everyone in this class." : "You see the teachers of this class and yourself." }), status,
    h("table", { "data-testid": "people" },
      h("thead", {}, h("tr", {}, h("th", { text: "Email" }), h("th", { text: "Role" }), h("th", { text: "Joined" }), h("th", { text: "Actions" }))),
      h("tbody", {}, rows.map((r) => h("tr", { "data-testid": "person", "data-role": r.role },
        h("td", { text: r.email + (r.is_me ? " (you)" : "") }),
        h("td", {}, h("span", { class: "badge " + r.role, "data-testid": "person-role", text: roleLabel(r.role) })),
        h("td", { text: fmt(r.joined_at) }), h("td", {}, controls(r))))))];
  if (teacher) parts.push(await codePanel(id));
  into.replaceChildren(...parts);
}

async function codePanel(id) { const box = h("section", { class: "card", "data-testid": "code-panel" }); await codePanelInto(id, box); return box; }
async function codePanelInto(id, box, known) {
  const info = known || (await hub.joinInfo(id))[0]; const status = h("div");
  const act = (fn) => async () => { status.replaceChildren(); try { await fn(); await codePanelInto(id, box); } catch (e) { status.replaceChildren(problem(explain(e))); } };
  box.replaceChildren(h("h2", { text: "Class code" }),
    h("p", { class: "hint", text: "Anyone in your organisation who has the code can join as a student. A code never gives a teacher role. Turn it off or reset it at any time; resetting stops the old code at once." }),
    info ? h("p", {}, "Code: ", h("code", { "data-testid": "class-code", text: info.code }), " ", h("span", { class: "badge " + (info.enabled ? "ok" : ""), "data-testid": "code-state", text: info.enabled ? "On" : "Off" })) : h("p", { "data-testid": "no-code", text: "No class code yet." }),
    h("p", { class: "actions" }, info && info.enabled ? h("button", { type: "button", "data-testid": "code-off", text: "Turn off", onclick: act(() => hub.joinSet(id, false)) }) : h("button", { type: "button", "data-testid": "code-on", text: "Turn on", onclick: act(() => hub.joinSet(id, true)) }),
      info ? h("button", { type: "button", "data-testid": "code-reset", text: "Reset code", onclick: act(() => hub.joinSet(id, info.enabled, true)) }) : null), status);
}

async function announcementsView(id, into) {
  const [items, people] = await Promise.all([hub.announcements(id), hub.people(id)]);
  const canManage = people.some((p) => p.is_me && isTeacher(p.role));   // display only; the database decides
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

async function route() {
  chrome();
  const parts = location.hash.replace(/^#\/?/, "").split("/").filter(Boolean);
  if (parts[0] === "p") { const box = h("section"); show(h("p", { class: "crumbs" }, session.signedIn ? h("a", { href: "#/", text: "Back to your workspaces" }) : h("a", { href: "#/signin", text: "Sign in" })), box); return publicView(parts, box); }
  if (!session.signedIn) return signInView();
  if (parts[0] === "w" && parts[1]) {
    const sec = parts[2];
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
  return landing();
}

signoutBtn.addEventListener("click", () => { signOut(); location.hash = "#/"; route(); });
window.addEventListener("hashchange", route);
route();
