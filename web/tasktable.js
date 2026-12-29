// The task table used on the Dashboard and the Tasks page: one row per task with avatars, priority, status, due date and a row menu.
// An Owner or Admin changes the status and the priority inline, and edits or deletes from the row menu (the database decides who may, and refuses an accepted task).
import { tasks } from "./api.js";
import { h, explain } from "./ui.js";
import { icon, tile } from "./shell.js";
import { avatar, avatarStack, withTip, menuButton, hm } from "./kit.js";
import { STATUSES, STATUS_NAME, STATUS_CLASS, PRIORITIES, PRIO_NAME, PRIO_CLASS, ROLE, isOverdue, dueLabel } from "./taskdata.js";

export const statusPillStatic = (s) => h("span", { class: "pill " + (STATUS_CLASS[s] || ""), "data-testid": "task-status", "data-status": s }, h("i", { class: "dot", "aria-hidden": "true" }), STATUS_NAME[s] || s);
export const priorityPill = (p, chevron) => h("span", { class: "prio " + (PRIO_CLASS[p] || ""), "data-testid": "task-priority", "data-priority": p }, icon("flag", "ico flag"), PRIO_NAME[p] || p, chevron ? icon("chevron", "ico chev") : null);

/** A status dropdown (a pill that is a <select>) for people who may change it; the plain pill for everyone else. `after(t)` runs after a successful change. */
export function statusCell(t, after, onError) {
  if (!t.mgr || t.locked) return statusPillStatic(t.status);
  const wrap = h("span", { class: "pill pillselect " + STATUS_CLASS[t.status], "data-testid": "task-status-control" }, h("i", { class: "dot", "aria-hidden": "true" }));
  const sel = h("select", { "aria-label": `Status of ${t.title}`, onchange: async () => {
    const to = sel.value, was = t.status; wrap.className = "pill pillselect " + STATUS_CLASS[to];
    try { await tasks.setStatus(t.task_id, to); t.status = to; t.open = to !== "completed"; if (to === "completed") t.completed_at = new Date().toISOString(); if (after) after(t); }
    catch (e) { sel.value = was; wrap.className = "pill pillselect " + STATUS_CLASS[was]; if (onError) onError(explain(e)); }
  } }, STATUSES.map(([k, name]) => h("option", { value: k, text: name, selected: k === t.status })));
  wrap.append(sel); return wrap;
}

/** A priority dropdown (a pill that is a <select>) for people who may edit the task; the plain pill for everyone else. */
export function priorityCell(t, after, onError) {
  if (!t.mgr || t.locked) return priorityPill(t.priority);
  const wrap = h("span", { class: "prio prioselect " + PRIO_CLASS[t.priority], "data-testid": "task-priority-control" }, icon("flag", "ico flag"));
  const sel = h("select", { "aria-label": `Priority of ${t.title}`, onchange: async () => {
    const to = sel.value, was = t.priority; wrap.className = "prio prioselect " + PRIO_CLASS[to];
    try { await tasks.update(t.task_id, { priority: to }); t.priority = to; if (after) after(t); }
    catch (e) { sel.value = was; wrap.className = "prio prioselect " + PRIO_CLASS[was]; if (onError) onError(explain(e)); }
  } }, PRIORITIES.map(([k, name]) => h("option", { value: k, text: name, selected: k === t.priority })));
  wrap.append(sel); return wrap;
}

function assigneeCell(t) {
  const list = h("div", { class: "tipcard" }, h("p", { class: "tiphead", text: `${t.people.length} assigned member${t.people.length === 1 ? "" : "s"}` }),
    t.people.map((p) => h("p", { class: "tiprow" }, avatar(p, "sm"), h("span", { text: p.name }))));
  return withTip(avatarStack(t.people, 2), list);
}

/** opts: { world, rows, tracked: Map|null, columns: "dashboard"|"tasks", onStatus(t), onEdit(t), onDelete(t), onError(msg), sort: {key, dir}, onSort(key), selectable }.
 *  Returns the table element (a wrapper that scrolls sideways on narrow screens). */
export function taskTable(opts) {
  const { world, rows, columns, now = new Date() } = opts; const tasksPage = columns === "tasks";
  const sortable = (key, label) => h("th", { scope: "col", "aria-sort": opts.sort && opts.sort.key === key ? (opts.sort.dir === 1 ? "ascending" : "descending") : "none" },
    opts.onSort ? h("button", { type: "button", class: "thsort", "data-testid": "sort-" + key, onclick: () => opts.onSort(key) }, label, icon("sort", "ico sortico")) : label);
  const head = h("tr", {}, h("th", { class: "tcheck", scope: "col" }, tasksPage ? h("span", { class: "circle", "aria-hidden": "true" }) : null),
    tasksPage ? sortable("title", "Task") : h("th", { scope: "col", text: "Task · workspace" }), h("th", { scope: "col", text: "Created by" }), h("th", { scope: "col", text: tasksPage ? "Assigned to" : "Assignees" }),
    ...(tasksPage ? [sortable("priority", "Priority"), sortable("status", "Status"), sortable("due", "Due date"), sortable("tracked", "Tracked")] : [h("th", { scope: "col", text: "Due" }), h("th", { scope: "col", text: "Priority" }), h("th", { scope: "col", text: "Status" })]),
    h("th", { scope: "col", class: "tact" }, h("span", { class: "visually-hidden", text: "Actions" })));
  const body = rows.map((t) => {
    const done = !t.open, late = isOverdue(t, now), canComplete = t.mgr && !t.locked;
    const check = h("button", { type: "button", class: "circle" + (done ? " done" : ""), "aria-label": done ? `${t.title} is completed` : `Mark ${t.title} completed`, "aria-pressed": String(done), disabled: !canComplete || done || null, title: canComplete ? null : "Only an Owner or Admin changes a task's status", "data-testid": "task-check",
      onclick: async (ev) => { try { await tasks.setStatus(t.task_id, "completed"); t.status = "completed"; t.open = false; t.completed_at = new Date().toISOString(); if (opts.onStatus) opts.onStatus(t); } catch (e) { if (opts.onError) opts.onError(explain(e)); ev.target.blur(); } } }, done ? icon("check") : null);
    const due = h("td", { class: "tdue" + (late ? " late" : ""), "data-testid": "task-due", text: t.deadline ? dueLabel(t) : "—" });
    const cells = [h("td", { class: "tcheck" }, check),
      h("td", { class: "ttask" }, h("a", { class: "ttl", href: `#/w/${t.workspace_id}/t/${t.task_id}`, "data-testid": "open-task", text: t.title }), h("span", { class: "tref", "data-testid": "task-ref", text: t.ref }), h("span", { class: "tws" }, tile(t.ws, "tile xs sq"), h("span", { text: t.ws.name }), h("span", { class: "trole", text: "· " + (ROLE[t.workspace_role] || "") }))),
      h("td", { class: "tcreator", "data-testid": "task-creator" }, avatar({ name: t.creator.fullName, key: t.creator.email }, "sm"), h("span", { class: "cname", text: t.creator.name })),
      h("td", {}, assigneeCell(t))];
    if (tasksPage) cells.push(h("td", {}, priorityCell(t, opts.onStatus, opts.onError)), h("td", {}, statusCell(t, opts.onStatus, opts.onError)), due, h("td", { class: "ttracked", "data-testid": "task-tracked", text: opts.tracked ? (opts.tracked.get(t.task_id) ? hm(opts.tracked.get(t.task_id)) : "0h 00m") : "" }));
    else cells.push(due, h("td", {}, priorityCell(t, opts.onStatus, opts.onError)), h("td", {}, statusCell(t, opts.onStatus, opts.onError)));
    const items = [{ label: "View details", icon: "eye", href: `#/w/${t.workspace_id}/t/${t.task_id}` }];
    if (t.mgr && !t.locked) items.push({ label: "Edit task", icon: "pencil", onclick: () => opts.onEdit && opts.onEdit(t) }, { label: "Delete task", icon: "trash", danger: true, onclick: () => opts.onDelete && opts.onDelete(t) });
    cells.push(h("td", { class: "tact" }, t.mgr && !t.locked ? menuButton(`Actions for ${t.title}`, items, "row-menu") : h("a", { class: "iconbtn", href: `#/w/${t.workspace_id}/t/${t.task_id}`, "aria-label": `View ${t.title}`, title: "View details" }, icon("eye"))));
    return h("tr", { class: "trow" + (done ? " done" : ""), "data-testid": "task-row", "data-id": t.task_id, "data-status": t.status }, cells);
  });
  return h("div", { class: "scroll tablewrap" }, h("table", { class: "tt " + columns, "data-testid": "all-tasks" }, h("thead", {}, head), h("tbody", {}, body)));
}
