// Shared interface parts for the dashboard, task and activity screens: avatars, tooltips, drawers, modals, menus, pagers, toggles, the date-range pill.
// Text only, no inline styles (the CSP forbids them); colours and widths are set through the CSSOM.
import { h } from "./ui.js";
import { icon } from "./shell.js";

/** replaceChildren that skips null/false. */
export const fill = (el, ...kids) => el.replaceChildren(...kids.flat(Infinity).filter((k) => k != null && k !== false));

// ---- people
const PAL = [["#fde2e4", "#b42343"], ["#dcfce7", "#15803d"], ["#fef3c7", "#a16207"], ["#ede9fe", "#6d28d9"], ["#dbeafe", "#1d4ed8"], ["#fce7f3", "#be185d"], ["#ccfbf1", "#0f766e"]];
const hashOf = (s) => { let n = 0; for (const c of String(s)) n = (n * 31 + c.charCodeAt(0)) >>> 0; return n; };
/** "Nilotpal Guha" -> "NG"; an email -> the first two letters of its local part. */
export function initials(name) {
  const w = String(name || "?").replace(/@.*$/, "").split(/[\s._-]+/).filter(Boolean);
  return ((w[0] || "?")[0] + (w.length > 1 ? w[w.length - 1][0] : (w[0] || "?")[1] || "")).toUpperCase();
}
/** Person = { name, key }. `key` decides the colour so the same person looks the same everywhere. */
export function avatar(person, cls = "") {
  const [bg, fg] = PAL[hashOf(person.key || person.name) % PAL.length];
  const el = h("span", { class: "av " + cls, "aria-hidden": "true", text: initials(person.name) }); el.style.background = bg; el.style.color = fg; return el;
}
/** Overlapping avatars, "+N" after `max`. */
export function avatarStack(people, max = 3, cls = "") {
  const shown = people.slice(0, max), more = people.length - shown.length;
  return h("span", { class: "avstack " + cls }, shown.map((p) => avatar(p)), more > 0 ? h("span", { class: "av more", text: "+" + more }) : null);
}

// ---- tooltip (dark card, shown on hover and keyboard focus; pure CSS)
export function withTip(trigger, content, cls = "") {
  const tip = h("span", { class: "tip " + cls, role: "tooltip" }, content);
  const wrap = h("span", { class: "tipwrap", tabindex: "0" }, trigger, tip);
  return wrap;
}

// ---- switch, chips, checkbox
export function toggle(label, on, onchange, testid) {
  const input = h("input", { type: "checkbox", role: "switch", class: "sw", checked: on || null, "data-testid": testid || null, onchange: () => onchange(input.checked) });
  input.checked = !!on;
  return h("label", { class: "swlabel" }, input, h("span", { class: "swtrack", "aria-hidden": "true" }), h("span", { text: label }));
}
export function checkRow({ checked, onchange, label, count, disabled, testid }) {
  const input = h("input", { type: "checkbox", disabled: disabled || null, "data-testid": testid || null, onchange: () => onchange(input.checked) }); input.checked = !!checked;
  return h("label", { class: "chk" + (disabled ? " off" : "") }, input, h("span", { class: "chkbody" }, label), count == null ? null : h("span", { class: "cnt", text: String(count) }));
}

// ---- overlays
let openOverlays = [];
function overlay(kind, titleNode, subNode, body, footer, onClose, wide) {
  const back = h("div", { class: "overlay " + kind + "back" });
  const title = h("h2", { class: "ovtitle", id: "ovt" + openOverlays.length + Math.random().toString(36).slice(2, 6) }, titleNode);
  const closeBtn = h("button", { type: "button", class: "iconbtn", "aria-label": "Close", onclick: () => api.close() }, icon("x"));
  const panel = h("div", { class: kind + (wide ? " wide" : ""), role: "dialog", "aria-modal": "true", "aria-labelledby": title.id },
    h("header", { class: "ovhead" }, h("div", {}, title, subNode ? h("p", { class: "ovsub" }, subNode) : null), closeBtn),
    h("div", { class: "ovbody" }, body), footer ? h("footer", { class: "ovfoot" }, footer) : null);
  back.append(panel);
  const key = (ev) => { if (ev.key === "Escape" && openOverlays[openOverlays.length - 1] === api) { ev.stopPropagation(); api.close(); } };
  const api = { el: back, panel, body: panel.querySelector(".ovbody"), close() { document.removeEventListener("keydown", key, true); back.remove(); openOverlays = openOverlays.filter((x) => x !== api); document.body.classList.toggle("noscroll", openOverlays.length > 0); if (api.opener && document.contains(api.opener)) api.opener.focus(); if (onClose) onClose(); } };
  back.addEventListener("mousedown", (ev) => { if (ev.target === back) api.close(); });
  document.addEventListener("keydown", key, true);
  api.opener = document.activeElement; openOverlays.push(api); document.body.classList.add("noscroll"); document.body.append(back);
  const first = panel.querySelector("input:not([disabled]), textarea, select, button.primary"); if (first) first.focus(); else closeBtn.focus();
  return api;
}
export const drawer = (title, sub, body, footer, onClose) => overlay("drawer", title, sub, body, footer, onClose);
export const modal = (title, sub, body, footer, onClose, wide) => overlay("modal", title, sub, body, footer, onClose, wide);
export const closeAllOverlays = () => { for (const o of [...openOverlays]) o.close(); };

// ---- small menus (a "⋯" button): items = [{ label, icon, href, onclick, danger, disabled, title }]
export function menuButton(label, items, testid) {
  const menu = h("div", { class: "menu rowmenu", hidden: true, role: "menu" }, items.map((it) => it.href
    ? h("a", { href: it.href, role: "menuitem", class: it.danger ? "danger" : "" }, it.icon ? icon(it.icon) : null, it.label)
    : h("button", { type: "button", role: "menuitem", class: (it.danger ? "danger " : "") + "mi", disabled: it.disabled || null, title: it.title || null, onclick: () => { menu.hidden = true; if (it.onclick) it.onclick(); } }, it.icon ? icon(it.icon) : null, it.label)));
  const btn = h("button", { type: "button", class: "menubtn kebab", "aria-label": label, "aria-haspopup": "menu", "aria-expanded": "false", "data-testid": testid || null, onclick: (ev) => {
    ev.stopPropagation(); const open = menu.hidden; for (const m of document.querySelectorAll(".menu:not([hidden])")) m.hidden = true; menu.hidden = !open; btn.setAttribute("aria-expanded", String(open)); } }, icon("dots"));
  return h("span", { class: "menuwrap" }, btn, menu);
}

// ---- dates
export const ymd = (d) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
const MON = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
export const dayLabel = (s, withYear) => { const [y, m, d] = s.split("-").map(Number); return `${MON[m - 1]} ${d}` + (withYear ? `, ${y}` : ""); };
export const dayLabelFull = (s) => dayLabel(s, true);
export const dowShort = (s) => ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"][new Date(s + "T12:00:00").getDay()];
export const dowLong = (s) => ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"][new Date(s + "T12:00:00").getDay()];
export const addDay = (s, n) => { const d = new Date(s + "T12:00:00"); d.setDate(d.getDate() + n); return ymd(d); };
export const daysBetween = (a, b) => Math.round((new Date(b + "T12:00:00") - new Date(a + "T12:00:00")) / 864e5) + 1;
export const eachDay = (a, b) => { const out = []; for (let d = a; d <= b; d = addDay(d, 1)) out.push(d); return out; };

/** The "Dec 21, 2026 – Dec 26, 2026" pill. Opens a small panel with two date fields and quick ranges; `onchange(from, to)`. */
export function dateRange(from, to, onchange, { max, testid } = {}) {
  let f = from, t = to;
  const label = h("span", { class: "drl", "data-testid": (testid || "range") + "-label" });
  const paint = () => { label.textContent = `${dayLabelFull(f)}  –  ${dayLabelFull(t)}`; };
  paint();
  const fi = h("input", { type: "date", value: f, max: max || null, "aria-label": "From", "data-testid": (testid || "range") + "-from" }), ti = h("input", { type: "date", value: t, max: max || null, "aria-label": "To", "data-testid": (testid || "range") + "-to" });
  const err = h("p", { class: "problem small", hidden: true, role: "alert" });
  const apply = (a, b) => {
    if (!a || !b) return; if (b < a) { err.textContent = "The end date is before the start date."; err.hidden = false; return; }
    if (daysBetween(a, b) > 62) { err.textContent = "Choose a range of at most 62 days."; err.hidden = false; return; }
    err.hidden = true; f = a; t = b; fi.value = a; ti.value = b; paint(); panel.hidden = true; btn.setAttribute("aria-expanded", "false"); onchange(a, b);
  };
  const today = max || ymd(new Date());
  const quick = [["Last 7 days", () => apply(addDay(today, -6), today)], ["Last 14 days", () => apply(addDay(today, -13), today)], ["Last 30 days", () => apply(addDay(today, -29), today)]];
  const panel = h("div", { class: "menu rangepanel", hidden: true }, h("div", { class: "rangefields" }, h("label", {}, h("span", { text: "From" }), fi), h("label", {}, h("span", { text: "To" }), ti)), err,
    h("div", { class: "rangequick" }, quick.map(([l, fn]) => h("button", { type: "button", class: "ghostbtn", onclick: fn, text: l }))),
    h("div", { class: "rangeact" }, h("button", { type: "button", class: "primary", "data-testid": (testid || "range") + "-apply", onclick: () => apply(fi.value, ti.value), text: "Apply" })));
  const btn = h("button", { type: "button", class: "rangebtn", "aria-haspopup": "dialog", "aria-expanded": "false", "data-testid": testid || "range", onclick: (ev) => { ev.stopPropagation(); const open = panel.hidden; for (const m of document.querySelectorAll(".menu:not([hidden])")) m.hidden = true; panel.hidden = !open; btn.setAttribute("aria-expanded", String(open)); } }, icon("calendar"), label);
  return h("div", { class: "rangewrap" }, btn, panel);
}

// ---- table paging
export function pager({ total, page, size, onpage, onsize, noun = "tasks" }) {
  const pages = Math.max(1, Math.ceil(total / size)), from = total ? page * size + 1 : 0, to = Math.min(total, (page + 1) * size);
  const sizeSel = h("select", { class: "pillsel", "aria-label": "Rows per page", "data-testid": "page-size", onchange: (ev) => onsize(Number(ev.target.value)) }, [10, 25, 50].map((n) => h("option", { value: n, text: String(n), selected: n === size })));
  const nums = []; for (let i = 0; i < pages && i < 7; i++) nums.push(h("button", { type: "button", class: "pgbtn" + (i === page ? " on" : ""), "aria-current": i === page ? "page" : null, onclick: () => onpage(i), text: String(i + 1) }));
  return h("div", { class: "pager", "data-testid": "pager" }, h("span", { class: "hint", "data-testid": "showing", text: `Showing ${from}–${to} of ${total} ${noun}` }),
    h("span", { class: "pgright" }, h("span", { class: "hint", text: "Rows per page" }), sizeSel,
      h("button", { type: "button", class: "pgbtn", "data-testid": "pg-prev", "aria-label": "Previous page", disabled: page === 0 || null, onclick: () => onpage(page - 1) }, icon("left")), nums,
      h("button", { type: "button", class: "pgbtn", "data-testid": "pg-next", "aria-label": "Next page", disabled: page >= pages - 1 || null, onclick: () => onpage(page + 1) }, icon("right"))));
}

// ---- time text
export const hm = (ms) => { const m = Math.round(ms / 60000); return `${Math.floor(m / 60)}h ${String(m % 60).padStart(2, "0")}m`; };
export const hmShort = (ms) => { const m = Math.round(ms / 60000); const hh = Math.floor(m / 60), mm = m % 60; return hh ? (mm ? `${hh}h ${mm}m` : `${hh}h`) : `${mm}m`; };
export const hmDot = (ms) => { const m = Math.round(ms / 60000); return `${Math.floor(m / 60)}h ${String(m % 60).padStart(2, "0")}m`; };

// ---- toast (top centre, dark): { title, sub, action: { label, run }, ms }
export function toast({ title, sub, action, ms = 9000 }) {
  let host = document.getElementById("toasts"); if (!host) { host = h("div", { id: "toasts", class: "toasts", "aria-live": "polite" }); document.body.append(host); }
  const el = h("div", { class: "toast", role: "status", "data-testid": "toast" }, h("span", { class: "toastok" }, icon("check")), h("div", { class: "toastmain" }, h("strong", { text: title }), sub ? h("span", { text: sub }) : null),
    action ? h("button", { type: "button", class: "toastact", onclick: async (ev) => { try { await action.run(); ev.target.textContent = action.done || "Done"; } catch (e) { ev.target.textContent = "Could not copy"; } }, text: action.label }) : null,
    h("button", { type: "button", class: "toastx", "aria-label": "Dismiss", onclick: () => el.remove() }, icon("x")));
  host.append(el); if (ms) setTimeout(() => el.remove(), ms); return el;
}

// ---- a select with a leading mark (status dot, priority flag) and our own chevron. The native <select> stays underneath for keyboard and screen readers.
export function selectField({ options, value, lead, testid, label, onchange }) {
  const sel = h("select", { "data-testid": testid || null, "aria-label": label || null, onchange: () => { paint(); if (onchange) onchange(sel.value); } }, options.map(([v, t]) => h("option", { value: v, text: t, selected: v === value })));
  const leadBox = h("span", { class: "sflead", "aria-hidden": "true" }); const el = h("span", { class: "selfield" }, leadBox, sel, icon("chevron", "ico chev"));
  const paint = () => fill(leadBox, lead ? lead(sel.value) : null); paint(); return { el, select: sel };
}
// ---- a date field that shows "Jan 12, 2027" with the calendar icon on the left; the native date input sits invisibly on top (so the browser's picker and keyboard entry still work)
export function dateField({ testid, label, onchange }) {
  const text = h("span", { class: "dftext muted", text: "Select date" }); const input = h("input", { type: "date", "data-testid": testid || null, "aria-label": label || "Due date", onchange: () => { text.textContent = input.value ? dayLabelFull(input.value) : "Select date"; text.classList.toggle("muted", !input.value); if (onchange) onchange(input.value); } });
  input.addEventListener("click", () => { try { input.showPicker(); } catch (e) { /* older browsers open it from the field itself */ } });
  return { el: h("span", { class: "datefield" }, icon("calendar"), text, input), input };
}
