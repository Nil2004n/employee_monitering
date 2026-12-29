// The right-hand "Filter tasks" drawer used by the Dashboard and the Tasks page (and, with its own sections, Activity Monitoring).
import { h } from "./ui.js";
import { icon, tile } from "./shell.js";
import { drawer, checkRow, avatar, fill } from "./kit.js";
import { STATUSES, PRIORITIES, DUE, ROLE, cloneFilters, defaultFilters, facetCounts } from "./taskdata.js";

const flag = (cls) => { const s = icon("flag", "ico flag " + cls); return s; };

/** world: { workspaces, rows, me, fullName }; f: the live filter object (not modified); subtitle: second header line; onApply(newFilters). */
export function openFilterDrawer(world, f, subtitle, onApply) {
  const draft = cloneFilters(f);
  const body = h("div", { class: "fbody" }), menus = { assignees: { open: false, search: "" }, createdBy: { open: false, search: "" } };
  const counts = () => facetCounts(world.rows, draft);
  const section = (title, aside, ...kids) => h("section", { class: "fsec" }, h("div", { class: "fsechead" }, h("h3", { text: title }), aside || null), ...kids);
  const link = (text, fn, testid) => h("button", { type: "button", class: "textbtn", "data-testid": testid || null, onclick: fn, text });

  /** A people picker with search, per-person counts and a footer: used for "Assignees" and for "Created by". */
  const peopleCombo = ({ label, sel, people, countOf, state, btnTestid, rowTestid, anyText, redraw }) => {
    const shown = people.filter((p) => !state.search || (p.name + " " + p.email).toLowerCase().includes(state.search.toLowerCase()));
    const selLabel = sel.size === 0 ? anyText : sel.size === 1 && sel.has(world.me) ? "You" : sel.size === 1 ? world.fullName([...sel][0]) : `${sel.size} people`;
    return h("div", { class: "combo" },
      h("button", { type: "button", class: "combobtn" + (state.open ? " open" : ""), "aria-haspopup": "listbox", "aria-expanded": String(state.open), "data-testid": btnTestid, onclick: () => { state.open = !state.open; redraw(); } }, h("span", { class: "combolabel", text: label }), h("strong", { text: selLabel }), icon("chevron")),
      state.open ? h("div", { class: "combolist", role: "listbox" },
        h("div", { class: "combosearch" }, icon("search"), h("input", { type: "search", placeholder: "Search people", value: state.search, "aria-label": "Search people", oninput: (ev) => { state.search = ev.target.value; const pos = ev.target.selectionStart; redraw(); const n = body.querySelector(".combolist .combosearch input"); if (n) { n.focus(); n.setSelectionRange(pos, pos); } } })),
        h("div", { class: "comboitems" }, shown.map((p) => h("label", { class: "person" + (sel.has(p.email) ? " on" : ""), "data-testid": rowTestid },
          (() => { const i = h("input", { type: "checkbox", onchange: (ev) => { if (ev.target.checked) sel.add(p.email); else sel.delete(p.email); redraw(); } }); i.checked = sel.has(p.email); return i; })(),
          avatar({ name: p.name, key: p.email }), h("span", { class: "pmain" }, h("span", { class: "pname", text: (p.email === world.me ? "You · " : "") + p.name }), h("span", { class: "pws" }, [...p.workspaces.values()].slice(0, 3).map((w) => tile(w, "tile xs")), h("span", { text: p.workspaces.size === world.workspaces.length && p.workspaces.size > 1 ? `All ${p.workspaces.size} workspaces` : [...p.workspaces.values()].map((w) => w.name).join(" · ") }))),
          h("span", { class: "cnt", text: String(countOf(p.email)) }))), shown.length ? null : h("p", { class: "hint pad", text: "No one matches." })),
        h("div", { class: "combofoot" }, h("span", { class: "hint", text: `${sel.size} selected` }), link("Clear", () => { sel.clear(); redraw(); }))) : null);
  };
  const order = (list, c) => list.sort((a, b) => (a.email === world.me ? -1 : b.email === world.me ? 1 : (c(b.email) || 0) - (c(a.email) || 0) || a.name.localeCompare(b.name)));

  const draw = () => {
    const c = counts();
    const allWs = !draft.workspaces || draft.workspaces.size === world.workspaces.length;
    const assignees = new Map(), creators = new Map();
    for (const t of world.rows) {
      for (const p of t.people) { const e = assignees.get(p.email) || { email: p.email, name: p.name, workspaces: new Map() }; e.workspaces.set(t.workspace_id, t.ws); assignees.set(p.email, e); }
      const cr = t.creator; if (cr && cr.email) { const e = creators.get(cr.email) || { email: cr.email, name: cr.fullName || cr.name, workspaces: new Map() }; e.workspaces.set(t.workspace_id, t.ws); creators.set(cr.email, e); }
    }
    const peopleBox = peopleCombo({ label: "Assignees:", sel: draft.assignees, people: order([...assignees.values()], (e) => c.who.get(e)), countOf: (e) => c.who.get(e) || 0, state: menus.assignees, btnTestid: "filter-assignees", rowTestid: "filter-person", anyText: "Anyone", redraw: draw });
    const creatorBox = peopleCombo({ label: "Created by:", sel: draft.createdBy, people: order([...creators.values()], (e) => c.by.get(e)), countOf: (e) => c.by.get(e) || 0, state: menus.createdBy, btnTestid: "filter-createdby", rowTestid: "filter-creator", anyText: "Anyone", redraw: draw });

    fill(body,
      section("Workspace", link(allWs ? "Clear" : "Select all", () => { draft.workspaces = allWs ? new Set() : null; draw(); }, "filter-ws-all"),
        world.workspaces.map((w) => checkRow({ checked: !draft.workspaces || draft.workspaces.has(w.workspace_id), testid: "filter-ws", count: c.ws.get(w.workspace_id) || 0,
          label: h("span", { class: "wslabel" }, tile(w, "tile xs sq"), h("span", { text: w.name }), h("span", { class: "rolechip", text: ROLE[w.role] || "Member" })),
          onchange: (on) => { const s = draft.workspaces ? new Set(draft.workspaces) : new Set(world.workspaces.map((x) => x.workspace_id)); if (on) s.add(w.workspace_id); else s.delete(w.workspace_id); draft.workspaces = s.size === world.workspaces.length ? null : s; draw(); } }))),
      section("Status", link("Open only", () => { draft.statuses = new Set(["todo", "in_progress", "in_review", "on_hold"]); draw(); }, "filter-open-only"),
        STATUSES.map(([k, name, cls]) => checkRow({ checked: draft.statuses.has(k), testid: "filter-status", count: c.status.get(k) || 0, label: h("span", { class: "pill " + cls }, h("i", { class: "dot" }), name),
          onchange: (on) => { if (on) draft.statuses.add(k); else draft.statuses.delete(k); draw(); } }))),
      section("Priority", null, h("div", { class: "chips" }, PRIORITIES.map(([k, name, cls]) => h("button", { type: "button", class: "chip" + (draft.priorities.has(k) ? " on" : ""), "aria-pressed": String(draft.priorities.has(k)), "data-testid": "filter-priority", onclick: () => { if (draft.priorities.has(k)) draft.priorities.delete(k); else draft.priorities.add(k); draw(); } }, flag(cls), name, h("span", { class: "cnt", text: String(c.prio.get(k) || 0) })))),
        h("p", { class: "hint", text: "None selected shows all priorities" })),
      section("Due date", null, DUE.map(([k, name]) => h("label", { class: "chk radio" }, (() => { const i = h("input", { type: "radio", name: "due", "data-testid": "filter-due", onchange: () => { draft.due = k; draw(); } }); i.checked = draft.due === k; return i; })(), h("span", { class: "chkbody", text: name }), h("span", { class: "cnt", text: String(c.due.get(k) || 0) })))),
      section("People", null, creatorBox, peopleBox));
  };
  draw();
  const footer = [h("button", { type: "button", class: "ghostbtn", "data-testid": "filter-clear", onclick: () => { const d = defaultFilters(world.me); d.q = draft.q; Object.assign(draft, d); menus.assignees.open = false; menus.createdBy.open = false; draw(); }, text: "Clear" }),
    h("button", { type: "button", class: "primary wide", "data-testid": "filter-apply", onclick: () => { d.close(); onApply(draft); }, text: "Apply" })];
  const d = drawer("Filter tasks", subtitle, body, footer); d.panel.classList.add("filterdrawer");
  return d;
}
