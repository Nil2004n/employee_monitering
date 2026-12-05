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
export const roleLabel = (r) => ROLE_LABEL[r] || "Member";
export const isAdmin = (r) => r === "owner" || r === "manager";

// Where to go after signing in or signing up: an invitation link opened while signed out must survive creating an account (kept in memory only).
export const nav = { returnTo: null };
