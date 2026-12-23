// Shared UI helpers. Everything user-supplied is inserted as text, never as markup.
import { ApiError } from "./api.js";

export const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export function h(tag, attrs = {}, ...kids) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (k === "class") el.className = v;
    else if (k === "text") el.textContent = v;
    else if (k.startsWith("on")) el.addEventListener(k.slice(2), v);
    else if (v === true) el.setAttribute(k, "");
    else if (v !== false && v != null) el.setAttribute(k, v);
  }
  for (const kid of kids.flat(Infinity)) if (kid != null) el.append(kid);
  return el;
}

export function explain(e) {
  if (e instanceof ApiError) {
    if (e.status === 401 || e.status === 403) return "You do not have access to this. If you followed a link, check that it is for a workspace you belong to.";
    return e.message;
  }
  console.error("unexpected error:", e);   // visible in DevTools -> Console only
  return "Something went wrong.";
}
export const problem = (msg) => h("p", { class: "problem", role: "alert", "data-testid": "problem", text: msg });
export const note = (msg, testid) => h("p", { class: "hint", "data-testid": testid || null, text: msg });
export const loading = (what) => h("p", { class: "hint", "data-testid": "loading", role: "status", text: `Loading ${what}…` });

// ---- time formatting. A "day" is a day in the WORKSPACE timezone, never the viewer's.
const cache = new Map();
function fmtr(key, opts, tz) { const k = key + "|" + tz; if (!cache.has(k)) cache.set(k, new Intl.DateTimeFormat("en-GB", { ...opts, timeZone: tz })); return cache.get(k); }
// DISPLAY zone: every monitoring time is shown in IST (Asia/Kolkata, UTC+05:30) and labelled. Instants stay UTC everywhere else (API, storage); they are converted ONCE, here, by Intl
// (never by adding an offset to an already converted value). The WORKSPACE timezone is a different thing: it only decides which day or week a timesheet total belongs to.
export const VIEW_TZ = "Asia/Kolkata", VIEW_LABEL = "IST";
const zoneName = (tz) => tz === VIEW_TZ ? " " + VIEW_LABEL : "";
export const fmtTime = (iso, tz = VIEW_TZ) => iso ? fmtr("t", { day: "2-digit", month: "short", hour: "2-digit", minute: "2-digit", hour12: false }, tz).format(new Date(iso)) + zoneName(tz) : "not recorded";
export const fmtClock = (iso, tz = VIEW_TZ) => iso ? fmtr("c", { hour: "2-digit", minute: "2-digit", hour12: false }, tz).format(new Date(iso)) : "not recorded";
export const fmtDateTimeFull = (iso, tz = VIEW_TZ) => iso ? fmtr("f", { year: "numeric", month: "short", day: "2-digit", hour: "2-digit", minute: "2-digit", second: "2-digit", hour12: false, ...(tz === VIEW_TZ ? {} : { timeZoneName: "short" }) }, tz).format(new Date(iso)) + zoneName(tz) : "not recorded";
/** The calendar day ('YYYY-MM-DD') of an instant in the DISPLAY zone, for headings such as the minute batches. */
export const viewDay = (iso) => localDay(iso, VIEW_TZ);
/** Two zones named only when they differ, e.g. "IST (days are counted in UTC)". */
export const zoneNote = (workspaceTz) => workspaceTz && workspaceTz !== VIEW_TZ ? `Times are shown in ${VIEW_LABEL} (UTC+05:30). Day and week totals follow the workspace timezone, ${workspaceTz}.` : `Times are shown in ${VIEW_LABEL} (UTC+05:30).`;
/** 'YYYY-MM-DD' of an instant in the workspace timezone. */
export function localDay(iso, tz) { const p = Object.fromEntries(fmtr("d", { year: "numeric", month: "2-digit", day: "2-digit" }, tz).formatToParts(new Date(iso)).map((x) => [x.type, x.value])); return `${p.year}-${p.month}-${p.day}`; }
/** A local calendar day as received from the server ('YYYY-MM-DD') for display, independent of any timezone. */
export function fmtDay(ymd) { const [y, m, d] = ymd.split("-").map(Number); return fmtr("D", { weekday: "short", day: "2-digit", month: "short", year: "numeric" }, "UTC").format(new Date(Date.UTC(y, m - 1, d))); }
export function addDays(ymd, n) { const [y, m, d] = ymd.split("-").map(Number); const t = new Date(Date.UTC(y, m - 1, d + n)); return t.toISOString().slice(0, 10); }
export function fmtDur(ms) {
  ms = Number(ms); if (!(ms > 0)) return "0 min";
  const min = Math.round(ms / 60000), hh = Math.floor(min / 60), mm = min % 60;
  return hh ? (mm ? `${hh} h ${mm} min` : `${hh} h`) : `${mm} min`;
}

/** A date and time typed as workspace-local ('YYYY-MM-DDTHH:MM') to the exact UTC instant (ISO), using the workspace timezone (daylight saving included). */
export function localToInstant(local, tz) {
  const m = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})$/.exec(local || ""); if (!m) return null;
  const want = Date.UTC(+m[1], +m[2] - 1, +m[3], +m[4], +m[5]);
  const off = (ms) => { const p = Object.fromEntries(fmtr("o", { year: "numeric", month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit", second: "2-digit", hour12: false }, tz).formatToParts(new Date(ms)).map((x) => [x.type, x.value])); return Date.UTC(+p.year, +p.month - 1, +p.day, +p.hour % 24, +p.minute, +p.second) - ms; };
  let t = want - off(want); t = want - off(t); return new Date(t).toISOString();
}
/** A user-supplied link as an anchor, only for https; anything else is shown as plain text. Never fetched, never followed automatically. */
export function safeLink(url) {
  let u; try { u = new URL(url); } catch { return h("span", { text: String(url) }); }
  if (u.protocol !== "https:" || /\s/.test(url)) return h("span", { text: String(url) });
  const shown = u.host + (u.pathname + u.search).slice(0, 80);
  return h("a", { href: u.href, target: "_blank", rel: "noopener noreferrer nofollow", "data-testid": "work-link", text: shown });
}

// Words for the stored roles (owner = Owner, manager = Admin, employee = Collaborator). Display only: the database decides what each may do.
export const ROLE_LABEL = { owner: "Owner", manager: "Admin", employee: "Collaborator" };
/** How a person is written in a list: the name they chose with their email, or the email alone. `p` is a row from hub.people. */
export const personLabel = (p) => (p.display_name ? `${p.display_name} (${p.email})` : p.email) + (p.is_me ? " (you)" : "");
export const roleLabel = (r) => ROLE_LABEL[r] || "Member";
export const isAdmin = (r) => r === "owner" || r === "manager";

// Where to go after signing in or signing up: an invitation link opened while signed out must survive creating an account (kept in memory only).
export const nav = { returnTo: null };


// ---- task priority and workspace look (labels and glyphs live here; the database stores only the keys) ----
export const PRIORITY = { urgent: ["Urgent", "warn"], high: ["High", "info"], medium: ["Medium", ""], low: ["Low", ""] };
export const priorityBadge = (p) => h("span", { class: "badge " + (PRIORITY[p] ? PRIORITY[p][1] : ""), "data-testid": "task-priority", "data-priority": p, text: PRIORITY[p] ? PRIORITY[p][0] : String(p) });
export const estimateText = (hours) => hours == null || hours === "" ? "No estimate" : `${Number(hours)} h estimated`;

export const WS_ICONS = { folder: "\u{1F4C1}", rocket: "\u{1F680}", book: "\u{1F4DA}", chart: "\u{1F4C8}", code: "\u{1F4BB}", people: "\u{1F465}", star: "\u2B50", flag: "\u{1F6A9}", bolt: "\u26A1", leaf: "\u{1F343}", shield: "\u{1F6E1}", globe: "\u{1F310}" };
export const WS_COLORS = { "": "No colour", "#2563eb": "Blue", "#16a34a": "Green", "#dc2626": "Red", "#ea580c": "Orange", "#7c3aed": "Purple", "#0d9488": "Teal", "#64748b": "Grey" };
export const iconGlyph = (name) => WS_ICONS[name] || "";
/** Colours are set through the style object (allowed by the page's CSP), and only when they are exactly #rrggbb. */
export function accent(el, color, side = "borderLeft") {
  if (typeof color === "string" && /^#[0-9a-f]{6}$/i.test(color)) { el.style[side + "Color"] = color; el.style[side + "Style"] = "solid"; el.style[side + "Width"] = "6px"; }
  return el;
}
/** The workspace's own face: icon, name, description and target date, as text. */
export function workspaceFace(w, tag = "h2", fmtDay) {
  const day = w.target_date && fmtDay ? fmtDay(w.target_date) : w.target_date;
  return [h(tag, {}, w.icon ? h("span", { class: "wsicon", "aria-hidden": "true", text: iconGlyph(w.icon) + " " }) : null, w.name),
    w.description ? h("p", { class: "wsdesc", "data-testid": "ws-description", text: w.description }) : null,
    w.target_date ? h("p", { class: "small", "data-testid": "ws-target", text: "Target date: " + day }) : null];
}

// ---- task status (the board's columns). The database stores the keys; labels live here. ----
export const STATUS = { todo: ["To do", ""], in_progress: ["In progress", "info"], in_review: ["In review", "info"], on_hold: ["On hold", "warn"], completed: ["Completed", "ok"] };
export const STATUS_ORDER = ["todo", "in_progress", "in_review", "on_hold", "completed"];
export const statusBadge = (s) => h("span", { class: "badge " + (STATUS[s] ? STATUS[s][1] : ""), "data-testid": "task-status", "data-status": s, text: STATUS[s] ? STATUS[s][0] : String(s) });
/** The people a task is assigned to, as text (the first assignee is the one the list used to show alone). */
export const assigneeText = (t) => (t.assignees && t.assignees.length ? t.assignees.map((a) => a.email).join(", ") : t.assignee_email);
