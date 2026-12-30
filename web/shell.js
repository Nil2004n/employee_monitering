// The signed-in application frame: the sidebar (account, search, main navigation, workspaces) and the "coming soon" pages for features the backend does not have yet.
// Text only, no inline styles or scripts (the CSP allows neither); colours are set through the CSSOM.
import { h, roleLabel, isAdmin } from "./ui.js";

const NS = "http://www.w3.org/2000/svg";
const ICONS = {
  home: ["M3 10.5 12 3l9 7.5V20a1 1 0 0 1-1 1h-5v-6H9v6H4a1 1 0 0 1-1-1z"],
  activity: ["M3 12h4l3-8 4 16 3-8h4"],
  task: ["M9 11l3 3 8-8", "M20 12v7a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h9"],
  briefcase: ["M3 7h18v13H3z", "M9 7V4h6v3", "M3 13h18"],
  users: ["M16 20v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2", "M9 10a4 4 0 1 0 0-8 4 4 0 0 0 0 8z", "M22 20v-2a4 4 0 0 0-3-3.9", "M16 2.1a4 4 0 0 1 0 7.8"],
  mail: ["M3 5h18v14H3z", "M3 6l9 7 9-7"],
  message: ["M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z"],
  download: ["M12 3v12", "M7 10l5 5 5-5", "M4 21h16"],
  bell: ["M18 8a6 6 0 0 0-12 0c0 7-3 9-3 9h18s-3-2-3-9", "M13.7 21a2 2 0 0 1-3.4 0"],
  search: ["M11 19a8 8 0 1 0 0-16 8 8 0 0 0 0 16z", "M21 21l-4.3-4.3"],
  plus: ["M12 5v14", "M5 12h14"],
  help: ["M12 22a10 10 0 1 0 0-20 10 10 0 0 0 0 20z", "M9.1 9a3 3 0 0 1 5.8 1c0 2-3 3-3 3", "M12 17h.01"],
  chevron: ["M6 9l6 6 6-6"],
  dots: ["M5 12h.01", "M12 12h.01", "M19 12h.01"],
  flag: ["M5 21V4", "M5 4h11l-2 4 2 4H5"],
  calendar: ["M4 6h16v14H4z", "M4 10h16", "M8 3v4", "M16 3v4"],
  filter: ["M4 6h16", "M7 12h10", "M10 18h4"],
  eye: ["M2 12s4-7 10-7 10 7 10 7-4 7-10 7S2 12 2 12z", "M12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6z"],
  pencil: ["M4 20h4L19 9l-4-4L4 16z", "M13.5 6.5l4 4"],
  trash: ["M4 7h16", "M9 7V4h6v3", "M6 7l1 13h10l1-13", "M10 11v6", "M14 11v6"],
  x: ["M6 6l12 12", "M18 6L6 18"],
  upload: ["M12 16V4", "M7 9l5-5 5 5", "M4 20h16"],
  link: ["M10 14a4 4 0 0 0 5.7 0l3-3a4 4 0 0 0-5.7-5.7l-1 1", "M14 10a4 4 0 0 0-5.7 0l-3 3a4 4 0 0 0 5.7 5.7l1-1"],
  bold: ["M7 5h6a3.5 3.5 0 0 1 0 7H7z", "M7 12h7a3.5 3.5 0 0 1 0 7H7z"],
  italic: ["M10 5h8", "M6 19h8", "M14 5l-4 14"],
  list: ["M9 6h11", "M9 12h11", "M9 18h11", "M4.5 6h.01", "M4.5 12h.01", "M4.5 18h.01"],
  olist: ["M10 6h10", "M10 12h10", "M10 18h10", "M4 5l1-1v4", "M4 14h2l-2 3h2"],
  at: ["M16 12a4 4 0 1 1-8 0 4 4 0 0 1 8 0z", "M16 8v5a2.5 2.5 0 0 0 5 0v-1a9 9 0 1 0-3.5 7.1"],
  lock: ["M5 11h14v10H5z", "M8 11V7a4 4 0 0 1 8 0v4"],
  check: ["M5 12l5 5 9-10"],
  sort: ["M8 4v16", "M5 7l3-3 3 3", "M16 20V4", "M13 17l3 3 3-3"],
  left: ["M15 6l-6 6 6 6"],
  right: ["M9 6l6 6-6 6"],
  file: ["M6 3h8l4 4v14H6z", "M14 3v4h4"],
  plusc: ["M12 5v14", "M5 12h14"],
};
export function icon(name, cls = "ico") {
  const svg = document.createElementNS(NS, "svg");
  for (const [k, v] of Object.entries({ viewBox: "0 0 24 24", width: 18, height: 18, fill: "none", stroke: "currentColor", "stroke-width": 1.8, "stroke-linecap": "round", "stroke-linejoin": "round", "aria-hidden": "true", class: cls })) svg.setAttribute(k, String(v));
  for (const d of ICONS[name] || []) { const p = document.createElementNS(NS, "path"); p.setAttribute("d", d); svg.append(p); }
  return svg;
}

/** The main navigation. `soon` items have no backend yet and open a "coming soon" page (see docs/pending.md). */
export const NAV = [
  { key: "dashboard", href: "#/", label: "Dashboard", icon: "home" },
  { key: "activity", href: "#/activity", label: "Activity Monitoring", icon: "activity" },
  { key: "tasks", href: "#/tasks", label: "Task", icon: "task" },
  { key: "workspaces", href: "#/workspaces", label: "My workspace", icon: "briefcase" },
  { key: "members", href: "#/members", label: "Member", icon: "users" },
  { key: "invitations", href: "#/invitations", label: "Invitations", icon: "mail", soon: true },
  { key: "messages", href: "#/messages", label: "Messages", icon: "message" },
  { key: "download", href: "#/download", label: "Download Tracker", icon: "download", soon: true },
  { key: "notifications", href: "#/notifications", label: "Notifications", icon: "bell" },
];

const SOON = {
  invitations: ["Invitations", "See every workspace invitation addressed to you in one place, and accept or decline it.", "Today an invitation works only through the link that was sent to you (it opens the invitation page). A list of invitations for your account needs a new database function."],
  download: ["Download Tracker", "Download the KeyRing desktop tracker for your computer and see which of your devices are connected.", "The portal does not serve the installer yet. The build and install steps are in the project's installation guide."],
  help: ["Help & feedback", "Guides, answers and a way to send feedback.", "No help centre or feedback channel is connected yet."],
};
export function comingSoon(key) {
  const [title, what, why] = SOON[key] || [key, "", ""];
  return h("section", { class: "soon", "data-testid": "coming-soon", "data-feature": key },
    h("p", { class: "crumbs" }, h("a", { href: "#/", text: "Dashboard" }), " / " + title),
    h("h1", { text: title }), h("span", { class: "pill soonpill", text: "Coming soon" }),
    h("div", { class: "card soon-card" }, h("p", { class: "soon-what", text: what }), h("p", { class: "hint", text: why })));
}

const TILES = ["#1a1a1a", "#23c55e", "#f69d0b", "#3b82f6", "#7d3aec", "#eb4899", "#f04444", "#9ca2ae"];
/** The coloured initial tile used for a workspace in the sidebar and the dashboard cards. */
export function tile(w, cls = "tile") {
  let n = 0; for (const c of String(w.workspace_id || w.name || "")) n = (n * 31 + c.charCodeAt(0)) >>> 0;
  const el = h("span", { class: cls, "aria-hidden": "true", text: (String(w.name || "?").trim()[0] || "?").toUpperCase() });
  el.style.background = typeof w.color === "string" && /^#[0-9a-f]{6}$/i.test(w.color) ? w.color : TILES[n % TILES.length];
  return el;
}

/** A person's display name. A name the person chose, else it is read from the email address: "nilotpal.guha@x" becomes "Nilotpal Guha". */
export function displayName(email, chosen) {
  if (chosen) return chosen;
  const local = String(email || "").split("@")[0].replace(/\+.*$/, "");
  const words = local.split(/[._\-\d]+/).filter(Boolean).map((x) => x[0].toUpperCase() + x.slice(1).toLowerCase());
  return words.join(" ") || String(email || "");
}

const side = () => document.getElementById("side");
let outside = null;
function closeMenus() { for (const m of document.querySelectorAll(".menu:not([hidden])")) { m.hidden = true; const b = m.previousElementSibling; if (b && b.hasAttribute("aria-expanded")) b.setAttribute("aria-expanded", "false"); } }
function toggle(btn, menu) {
  const open = menu.hidden; closeMenus(); menu.hidden = !open; btn.setAttribute("aria-expanded", String(open));
}

/** One-time wiring of the parts of the frame that never change (called once, at start-up). */
export function initShell() {
  const btn = document.getElementById("usermenu-btn"), menu = document.getElementById("usermenu");
  btn.addEventListener("click", (ev) => { ev.stopPropagation(); toggle(btn, menu); });
  if (!outside) { outside = (ev) => { if (!ev.target.closest(".menu, .menubtn, .userbtn")) closeMenus(); }; document.addEventListener("click", outside); document.addEventListener("keydown", (ev) => { if (ev.key === "Escape") closeMenus(); }); }
  document.getElementById("searchico").append(icon("search"));
  const gs = document.getElementById("gsearch");
  gs.addEventListener("keydown", (ev) => { if (ev.key === "Enter") { ev.preventDefault(); location.hash = "#/search/" + encodeURIComponent(gs.value.trim()); } });
  const help = document.getElementById("helplink"); help.prepend(icon("help")); help.addEventListener("click", () => { location.hash = "#/help"; });
}

/** Shows or hides the frame, and fills in the signed-in person. */
let chosenName = null;
/** The name the person chose (null when none), for the greeting and the account button. */
export const myName = (email) => displayName(email, chosenName);
export function setSignedIn(email, chosen = null) {
  chosenName = email ? chosen : null;
  const on = !!email;
  side().hidden = !on; document.body.classList.toggle("anon", !on); document.getElementById("top").hidden = on;
  document.getElementById("who").textContent = on ? email : "";
  const name = displayName(email, chosenName);
  document.getElementById("uname").textContent = on ? name : "";
  document.getElementById("avatar").textContent = on ? (name[0] || "?").toUpperCase() : "";
  if (!on) closeMenus();
}

const unread = { notifications: 0, messages: 0 };
const BADGE_ID = { notifications: "notif-badge", messages: "msg-badge" };
function unreadBadge(key) {
  const b = h("span", { class: "navbadge", "data-testid": BADGE_ID[key], "aria-label": "unread " + key }); paintBadge(b, key); return b;
}
function paintBadge(b, key) { const n = unread[key]; b.hidden = n < 1; b.textContent = n > 99 ? "99+" : String(n); }
/** The unread count shown on the Notifications or Messages item (0 hides it). */
export function setUnread(n, key = "notifications") { unread[key] = Math.max(0, Number(n) || 0); const b = document.querySelector(`[data-testid="${BADGE_ID[key]}"]`); if (b) paintBadge(b, key); }

/** The navigation and the workspace list. `active` = a NAV key or null; `wsId` = the open workspace. */
export function drawSidebar(active, workspaces, wsId) {
  closeMenus();
  const nav = document.getElementById("sidenav");
  nav.replaceChildren(...NAV.map((n) => h("a", { href: n.href, class: "navitem" + (n.key === active ? " on" : ""), "aria-current": n.key === active ? "page" : null, "data-testid": "nav-" + n.key }, icon(n.icon), h("span", { text: n.label }), BADGE_ID[n.key] ? unreadBadge(n.key) : null)));
  drawWorkspaces(workspaces, wsId);
}

export function drawWorkspaces(list, wsId) {
  const box = document.getElementById("sidews");
  const items = (list || []).map((w) => {
    const menu = h("div", { class: "menu wsmenu", hidden: true, role: "menu" },
      h("a", { href: "#/w/" + w.workspace_id, role: "menuitem", text: "Open" }),
      h("a", { href: "#/w/" + w.workspace_id + "/tasks", role: "menuitem", text: "Tasks" }),
      h("a", { href: "#/w/" + w.workspace_id + "/time", role: "menuitem", text: "Sessions & timesheets" }),
      isAdmin(w.role) ? h("a", { href: "#/w/" + w.workspace_id + "/settings", role: "menuitem", text: "Settings" }) : null);
    const btn = h("button", { type: "button", class: "menubtn", "aria-label": `Options for ${w.name}`, "aria-haspopup": "menu", "aria-expanded": "false", onclick: (ev) => { ev.stopPropagation(); toggle(btn, menu); } }, icon("dots"));
    return h("div", { class: "wsitem" + (w.workspace_id === wsId ? " on" : ""), "data-testid": "side-workspace", title: `${w.name} · ${roleLabel(w.role)}` },
      h("a", { class: "wslink", href: "#/w/" + w.workspace_id }, tile(w, "tile sm"), h("span", { class: "wsn", text: w.name })), btn, menu);
  });
  box.replaceChildren(...(items.length ? items : [h("p", { class: "hint side-empty", text: "No workspaces yet." })]),
    h("a", { class: "createws", href: "#/new", "data-testid": "side-create" }, icon("plus"), h("span", { text: "Create workspace" })));
}
