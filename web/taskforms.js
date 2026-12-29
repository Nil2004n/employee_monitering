// The Create task modal (with its Create workspace and Invite member sub-dialogs, Save as draft and editing a draft), the Edit task drawer (fields, assignees, comments, delete),
// the delete confirmation and the comments panel. Every rule (who may edit, what is fixed once work is handed in, what can be deleted) is the database's; this file offers the actions and shows its answer.
import { hub, wsapi, tasks, mon } from "./api.js";
import { h, explain, problem, localToInstant, localDay, fmtTime } from "./ui.js";
import { icon, tile } from "./shell.js";
import { modal, drawer, avatar, fill, dayLabelFull, toast, selectField, dateField } from "./kit.js";
import { STATUSES, PRIORITIES, STATUS_CLASS, ROLE } from "./taskdata.js";

const NEW_STATUSES = ["todo", "in_progress", "on_hold"];   // a new task cannot start In Review or Completed: those follow work

const COLORS = [["#1a1a1a", "Black"], ["#22c55e", "Green"], ["#f59e0b", "Amber"], ["#3b82f6", "Blue"], ["#8b5cf6", "Purple"], ["#ec4899", "Pink"], ["#ef4444", "Red"], ["#9ca3af", "Grey"]];
const slugify = (s) => String(s).toLowerCase().normalize("NFKD").replace(/[^a-z0-9]+/g, "-").replace(/^-+|-+$/g, "").slice(0, 34);
const field = (label, input, opts = {}) => h("div", { class: "fld" }, h("label", { class: "flabel" }, label, opts.required ? h("span", { class: "req", text: " *" }) : null, opts.optional ? h("span", { class: "opt", text: "  Optional" }) : null), input, opts.hint ? h("p", { class: "fhint", text: opts.hint }) : null);
/** The toast shown after an invitation is created. Nothing is emailed, so it carries the one-time link. */
export function inviteToast(ws, r) { toast({ title: "Invitation sent successfully.", sub: `${r.email} · ${ws.name} · ${ROLE[r.role] || "Collaborator"}`, action: { label: "Copy link", done: "Link copied", run: () => navigator.clipboard.writeText(`${location.origin}/#/invite/${r.token}`) } }); }
const soon = (text) => h("span", { class: "soonnote", text });

// ---------------------------------------------------------------- Create workspace (nested)
export function createWorkspaceModal(world, onCreated) {
  const name = h("input", { type: "text", maxlength: "80", placeholder: "e.g. Lumen Labs", "data-testid": "cw-name", "aria-label": "Workspace name" });
  const used = new Set(world.workspaces.map((w) => (w.color || "").toLowerCase()));
  let color = (COLORS.find(([c]) => !used.has(c)) || COLORS[0])[0];
  const letter = h("span", { class: "bigtile", "aria-hidden": "true" }), info = h("div", { class: "infobox" }), err = h("div"), swatches = h("div", { class: "swatches", role: "radiogroup", "aria-label": "Workspace colour" });
  const paint = () => {
    const n = name.value.trim() || "your workspace"; letter.textContent = (name.value.trim()[0] || "?").toUpperCase(); letter.style.background = color;
    info.textContent = `You'll be the Owner of ${n}. After it's created you go back to your task with ${n} selected; invite members to assign them.`;
    fill(swatches, COLORS.map(([c, label]) => { const b = h("button", { type: "button", class: "swatch" + (c === color ? " on" : ""), role: "radio", "aria-checked": String(c === color), "aria-label": label, "data-testid": "cw-color", onclick: () => { color = c; paint(); } }); b.style.background = c; return b; }));
  };
  name.addEventListener("input", paint); paint();
  const usedNames = COLORS.filter(([c]) => used.has(c)).map(([, n]) => n);
  const body = h("div", {}, field("Workspace name", name, { required: true }),
    field("Workspace icon", h("div", { class: "iconrow" }, letter, h("div", {}, h("button", { type: "button", class: "ghostbtn", disabled: true, title: "Picture upload is not available yet" }, icon("upload"), "Upload image"), h("p", { class: "fhint", text: "Uses the first letter by default" })))),
    field("Workspace color", swatches, { hint: usedNames.length ? `${usedNames.join(", ")} ${usedNames.length === 1 ? "is" : "are"} used by your other workspaces` : null }), info, err);
  const create = h("button", { type: "button", class: "primary", "data-testid": "cw-create", onclick: async () => {
    fill(err); const n = name.value.trim(); if (!n) return fill(err, problem("Give the workspace a name."));
    create.disabled = true; const base = slugify(n).padEnd(3, "x");
    try {
      let id = null;
      for (let i = 0; i < 4 && !id; i++) { const slug = i === 0 ? base : (base.slice(0, 29) + "-" + String(Math.floor(Math.random() * 9000) + 1000)); try { id = await wsapi.create(n, slug, { color }); } catch (e) { if (e.status !== 409) throw e; } }
      if (!id) throw new Error("Could not find a free identifier for that name. Try another name.");
      m.close(); onCreated(id);
    } catch (e) { create.disabled = false; fill(err, problem(explain(e))); }
  }, text: "Create workspace" });
  const m = modal("Create workspace", "Create a workspace to organize your tasks and collaborate with your team.", body, [h("button", { type: "button", class: "ghostbtn", onclick: () => m.close(), text: "Cancel" }), create]);
  return m;
}

// ---------------------------------------------------------------- Invite member (nested)
export function inviteModal(ws, onDone, ctx_toast = true) {
  const email = h("input", { type: "email", placeholder: "Enter email address", autocomplete: "off", "data-testid": "inv-email", "aria-label": "Email address" });
  const role = h("select", { "data-testid": "inv-role", "aria-label": "Workspace role" }, h("option", { value: "employee", text: "Collaborator" }), ws.role === "owner" ? h("option", { value: "manager", text: "Admin" }) : null);
  const out = h("div");
  const send = h("button", { type: "button", class: "primary", "data-testid": "inv-send", text: "Send invitation", onclick: async () => {
    fill(out); if (!email.value.trim()) return fill(out, problem("Enter an email address."));
    send.disabled = true;
    try {
      const r = await wsapi.invite(ws.workspace_id, email.value.trim(), role.value); const url = `${location.origin}/#/invite/${r.token}`;
      if (onDone && ctx_toast) { m.close(); onDone(r); return; }
      fill(body, h("div", { class: "okbox", "data-testid": "invite-created" }, h("p", { class: "okhead" }, icon("check"), `Invitation created for ${r.email}`), h("p", { class: "fhint", text: "Nothing has been emailed. Copy this link and send it; it works once and only for that address." }), h("p", {}, h("code", { class: "linkbox", "data-testid": "invite-url", text: url }))));
      fill(foot, h("button", { type: "button", class: "primary", onclick: () => { m.close(); }, text: "Done" })); if (onDone) onDone(r);
    } catch (e) { send.disabled = false; fill(out, problem(explain(e))); }
  } });
  const body = h("div", {}, field("Workspace", h("div", { class: "lockfield" }, tile(ws, "tile xs sq"), h("span", { text: ws.name }), h("span", { class: "lockhint" }, icon("lock"), "From your task"))),
    field("Email address", email, { required: true, hint: null }), field("Workspace role", role), h("p", { class: "fhint", text: "Collaborator: tracks own time, comments and shares files on assigned tasks. Admin: can create, edit and assign tasks and see the team's activity." }), out);
  const foot = [h("button", { type: "button", class: "ghostbtn", onclick: () => m.close(), text: "Cancel" }), send];
  const m = modal("Invite member", "Invite a new member to collaborate in your workspace.", body, foot);
  return m;
}

// ---------------------------------------------------------------- Create task
export function createTaskModal(world, onCreated, startWs, draft) {
  const d0 = draft || {};
  const manageable = (w) => (w.role === "owner" || w.role === "manager") && !w.archived_at;
  let ws = (world.workspaces.find((w) => w.workspace_id === (draft ? draft.workspace_id : startWs) && manageable(w)) || world.workspaces.find(manageable)) || null; let people = [], chosen = new Set(d0.assignee_ids || []), tz = "UTC"; let wsOpen = false, listOpen = false, wsQuery = "", pQuery = "";
  const title = h("input", { type: "text", maxlength: "120", placeholder: "Task name", "data-testid": "ct-title", "aria-label": "Task name" }); title.value = d0.title || "";
  const desc = h("textarea", { rows: "5", maxlength: "5000", placeholder: "Describe the task", "data-testid": "ct-desc", "aria-label": "Description" }); desc.value = d0.instructions || "";
  const status = selectField({ options: STATUSES.filter(([k]) => NEW_STATUSES.includes(k)).map(([k, n]) => [k, n]), value: d0.status || "todo", testid: "ct-status", label: "Status", lead: (v) => h("i", { class: "sfdot " + STATUS_CLASS[v] }) });
  const prio = selectField({ options: PRIORITIES.map(([k, n]) => [k, n]).reverse().sort((a, b) => ["urgent", "high", "medium", "low"].indexOf(a[0]) - ["urgent", "high", "medium", "low"].indexOf(b[0])), value: d0.priority || "medium", testid: "ct-priority", label: "Priority", lead: (v) => { const f = icon("flag", "ico flag p-" + v); return f; } });
  const due = dateField({ testid: "ct-due", label: "Due date" });
  const err = h("div"), wsBox = h("div", { class: "ddwrap" }), memBox = h("div", { class: "ddwrap" });
  // persistent search boxes, so typing never loses focus
  const wsSearch = h("input", { type: "text", placeholder: "Search workspaces", "aria-label": "Search workspaces", "data-testid": "ct-ws-search", oninput: (ev) => { wsQuery = ev.target.value; drawWsItems(); } });
  const pSearch = h("input", { type: "text", placeholder: "Search members", "aria-label": "Search members", "data-testid": "ct-member-search", oninput: (ev) => { pQuery = ev.target.value; drawPeopleItems(); } });
  const wsItems = h("div", { class: "ddscroll" }), pItems = h("div", { class: "ddscroll" }), pFoot = h("p", { class: "ddfoot" });
  const wrap = (before, after) => (ev) => { const s = desc.selectionStart, e = desc.selectionEnd, v = desc.value, sel = v.slice(s, e) || ""; desc.value = v.slice(0, s) + before + sel + after + v.slice(e); desc.focus(); desc.setSelectionRange(s + before.length, s + before.length + sel.length); };
  const prefix = (pre) => () => { const s = desc.selectionStart, v = desc.value, ls = v.lastIndexOf("\n", s - 1) + 1; desc.value = v.slice(0, ls) + pre + v.slice(ls); desc.focus(); };
  const tool = (ic, label, fn) => h("button", { type: "button", class: "tbtn", "aria-label": label, title: label, onclick: fn }, icon(ic));
  const editor = h("div", { class: "rte" }, h("div", { class: "rtebar" }, tool("bold", "Bold", wrap("**", "**")), tool("italic", "Italic", wrap("_", "_")), h("span", { class: "sep" }), tool("list", "Bulleted list", prefix("• ")), tool("olist", "Numbered list", prefix("1. ")), h("span", { class: "sep" }), tool("link", "Link", wrap("[", "](https://)")), tool("at", "Mention", wrap("@", ""))), desc);

  const letterTile = (w) => tile(w, "tile md");
  const drawWsItems = () => {
    const q = wsQuery.trim().toLowerCase(); const list = world.workspaces.filter((w) => !q || w.name.toLowerCase().includes(q)).sort((a, b) => (manageable(b) ? 1 : 0) - (manageable(a) ? 1 : 0));
    fill(wsItems, list.map((w) => { const ok = manageable(w), on = ws && w.workspace_id === ws.workspace_id;
      return h("button", { type: "button", role: "option", class: "ddopt" + (on ? " on" : "") + (ok ? "" : " off"), disabled: !ok || null, "aria-selected": String(on), "data-testid": "ct-ws-option", onclick: () => pick(w) },
        letterTile(w), h("span", { class: "ddname", text: w.name }), h("span", { class: "rolechip", text: ROLE[w.role] }), ok ? (on ? icon("check", "ico okmark") : null) : h("span", { class: "cantcreate" }, icon("lock"), "Can't create tasks")); }), list.length ? null : h("p", { class: "hint pad", text: "No workspace matches." }));
  };
  const drawWs = () => {
    fill(wsBox, h("button", { type: "button", class: "ddbtn" + (wsOpen ? " open" : ""), "aria-haspopup": "listbox", "aria-expanded": String(wsOpen), "data-testid": "ct-workspace", onclick: () => { wsOpen = !wsOpen; listOpen = false; drawWs(); drawMembers(); if (wsOpen) { wsQuery = ""; wsSearch.value = ""; drawWsItems(); wsSearch.focus(); } } },
      ws ? [tile(ws, "tile xs sq"), h("span", { class: "ddname", text: ws.name }), h("span", { class: "rolechip", text: ROLE[ws.role] })] : h("span", { class: "muted", text: "No workspace where you can create tasks" }), icon("chevron", "ico chev")),
      wsOpen ? h("div", { class: "ddlist", role: "listbox" }, h("div", { class: "ddsearch" }, icon("search"), wsSearch), wsItems) : null);
  };
  const pick = async (w) => { ws = w; wsOpen = false; chosen = new Set(); people = []; drawWs(); drawMembers(); await loadPeople(); };
  const loadPeople = async () => { if (!ws) return; try { people = await hub.people(ws.workspace_id); tz = (await mon.context(ws.workspace_id)).timezone; } catch (e) { fill(err, problem(explain(e))); }
    if (draft && draft.deadline && !due.input.value) { due.input.value = localDay(draft.deadline, tz); due.input.dispatchEvent(new Event("change")); }
    drawMembers(); };
  const nm = (p) => p.display_name || p.email.split("@")[0].replace(/[._-]+/g, " ").replace(/\b\w/g, (c) => c.toUpperCase());
  const drawPeopleItems = () => {
    const q = pQuery.trim().toLowerCase(); const shown = people.filter((p) => !q || (nm(p) + " " + p.email).toLowerCase().includes(q));
    fill(pItems, shown.map((p) => { const me = !!p.is_me;
      return h("label", { class: "ddopt person" + (chosen.has(p.employee_id) ? " on" : "") + (me ? " off" : ""), "data-testid": me ? "ct-self" : "ct-person", title: me ? "A task cannot be assigned to its author" : null },
        (() => { const i = h("input", { type: "checkbox", disabled: me || null, onchange: (ev) => { if (ev.target.checked) chosen.add(p.employee_id); else chosen.delete(p.employee_id); drawMembers(); } }); i.checked = chosen.has(p.employee_id); return i; })(),
        avatar({ name: nm(p), key: p.email }, "sm"), h("span", { class: "ddname" }, nm(p), p.job_title ? h("span", { class: "jt", "data-testid": "ct-jobtitle", text: " · " + p.job_title }) : null), h("span", { class: "role", text: me ? `You · ${ROLE[p.role] || ""}` : ROLE[p.role] || "" })); }), shown.length ? null : h("p", { class: "hint pad", text: "No one matches." }));
    pFoot.textContent = `${chosen.size} of ${people.length} members selected`;
  };
  const drawMembers = () => {
    const input = h("input", { type: "text", class: "chipinput", placeholder: "Add members", "aria-label": "Add members", "data-testid": "ct-add-members", readonly: true, onfocus: () => { if (!listOpen) { listOpen = true; wsOpen = false; drawWs(); drawMembers(); pQuery = ""; pSearch.value = ""; pSearch.focus(); } }, onclick: () => { if (!listOpen) input.dispatchEvent(new Event("focus")); } });
    pSearch.placeholder = ws ? `Search ${ws.name} members` : "Search members";
    fill(memBox, h("div", { class: "chipsbox" + (listOpen ? " open" : "") }, people.filter((p) => chosen.has(p.employee_id)).map((p) => h("span", { class: "mchip", "data-testid": "ct-chip" }, avatar({ name: nm(p), key: p.email }, "sm"), nm(p), h("button", { type: "button", "aria-label": `Remove ${nm(p)}`, onclick: (ev) => { ev.stopPropagation(); chosen.delete(p.employee_id); drawMembers(); } }, icon("x")))), input),
      listOpen ? h("div", { class: "ddlist members", role: "listbox" }, h("div", { class: "ddsearch" }, icon("search"), pSearch), pItems, pFoot) : null);
    drawPeopleItems();
  };
  const closeLists = (ev) => { if (!m.el.isConnected) return document.removeEventListener("click", closeLists); const path = ev.composedPath(); if (path.includes(wsBox) || path.includes(memBox)) return; if (wsOpen || listOpen) { wsOpen = false; listOpen = false; drawWs(); drawMembers(); } };
  document.addEventListener("click", closeLists);

  const draftFields = (forPublish) => ({ title: title.value, instructions: forPublish ? (desc.value.trim() || title.value.trim()) : desc.value, deadline: due.input.value ? localToInstant(due.input.value + "T23:59", tz) : null, priority: prio.select.value, status: status.select.value, assignees: [...chosen] });
  const create = h("button", { type: "button", class: "primary", "data-testid": "ct-create", onclick: async () => {
    fill(err);
    if (!ws) return fill(err, problem("Choose a workspace where you are an Owner or Admin."));
    if (!title.value.trim()) return fill(err, problem("Give the task a name."));
    if (!chosen.size) return fill(err, problem("Assign at least one member."));
    create.disabled = true; draftBtn.disabled = true;
    try {
      const ids = [...chosen]; const text = desc.value.trim() || title.value.trim();
      if (draft) { await tasks.draftSave(ws.workspace_id, { id: draft.id, ...draftFields(true) }); await tasks.draftPublish(draft.id); }
      else await tasks.create(ws.workspace_id, ids[0], title.value.trim(), text, null, prio.select.value, "", ids.slice(1), status.select.value, due.input.value || null);
      m.close(); if (onCreated) onCreated();
    } catch (e) { create.disabled = false; draftBtn.disabled = false; fill(err, problem(explain(e))); }
  }, text: draft ? "Create task from draft" : "Create task" });
  const draftBtn = h("button", { type: "button", class: "ghostbtn", "data-testid": "ct-draft", text: draft ? "Save draft" : "Save as draft", onclick: async () => {
    fill(err); if (!ws) return fill(err, problem("Choose a workspace where you are an Owner or Admin."));
    draftBtn.disabled = true; create.disabled = true;
    try { await tasks.draftSave(ws.workspace_id, { id: draft ? draft.id : null, ...draftFields(false) }); m.close(); toast({ title: "Draft saved", sub: `${title.value.trim() || "Untitled draft"} · ${ws.name}` }); if (onCreated) onCreated(); }
    catch (e) { draftBtn.disabled = false; create.disabled = false; fill(err, problem(explain(e))); }
  } });
  const dz = h("div", { class: "dropzone off", "aria-disabled": "true", "data-testid": "ct-attach" }, icon("upload"), h("span", {}, "Drop files here or ", h("strong", { text: "browse" })), h("span", { class: "muted", text: " · up to 25 MB" }), soon("Attachments are not available yet"));
  const body = h("div", { class: "ctform" },
    field("Workspace", wsBox, { required: true }), h("button", { type: "button", class: "textbtn addlink", "data-testid": "ct-create-ws", onclick: () => createWorkspaceModal(world, async (id) => { world.workspaces = await hub.workspaces(); ws = world.workspaces.find((w) => w.workspace_id === id) || ws; wsOpen = false; chosen = new Set(); drawWs(); await loadPeople(); }) }, icon("plusc"), "Create workspace"),
    field("Task name", title, { required: true }), field("Description", editor), field("Assign members", memBox, { required: true }),
    h("button", { type: "button", class: "textbtn addlink", "data-testid": "ct-invite", disabled: !ws || null, onclick: () => ws && inviteModal(ws, (r) => inviteToast(ws, r)) }, icon("plusc"), "Invite member"),
    h("div", { class: "row3" }, field("Status", status.el), field("Priority", prio.el), field("Due date", due.el)),
    field("Attachments", dz, { optional: true }), err);
  const m = modal(draft ? "Edit draft" : "Create task", draft ? "A draft is visible only to you and sends nothing until you create the task." : "One shared task for everyone you assign. Each member tracks their own time.", body, [draftBtn, create], () => document.removeEventListener("click", closeLists), true);
  drawWs(); drawMembers(); loadPeople();
  return m;
}

// ---------------------------------------------------------------- Delete task (confirmation)
/** Asks, then deletes. The database refuses a task with handed-in work or tracked time and says so; that message is shown here. */
export function confirmDeleteTask(t, onDone) {
  const err = h("div");
  const del = h("button", { type: "button", class: "primary danger", "data-testid": "del-confirm", text: "Delete task", onclick: async () => {
    del.disabled = true;
    try { await tasks.remove(t.task_id); m.close(); toast({ title: "Task deleted", sub: `${t.ref || ""} ${t.title}`.trim() }); if (onDone) onDone(t); }
    catch (e) { del.disabled = false; fill(err, problem(explain(e))); }
  } });
  const m = modal("Delete this task?", `${t.ref || ""} · ${t.title}`.replace(/^ · /, ""), h("div", { "data-testid": "del-dialog" },
    h("p", { text: "This removes the task, its history, its comments and its notifications. It cannot be undone." }),
    h("p", { class: "fhint", text: "A task that has handed-in work or tracked time cannot be deleted. Put it On Hold or finish it instead." }), err),
    [h("button", { type: "button", class: "ghostbtn", onclick: () => m.close(), text: "Cancel" }), del]);
  return m;
}

// ---------------------------------------------------------------- Comments (the Edit task drawer and the task page)
/** Comments on one task, newest first. Everyone who can see the task can read and write (plain text, up to 2000 characters). `readOnly` hides the box. */
export function commentsPanel(taskId, { readOnly = false } = {}) {
  const list = h("div", { class: "cmlist", "data-testid": "comments" }), err = h("div"), foot = h("div", { class: "cmform" });
  let rows = [], more = false;
  const draw = () => fill(list, rows.length ? rows.map((c) => h("div", { class: "cmrow", "data-testid": "comment" }, avatar({ name: c.author_name || c.author_email, key: c.author_email }, "sm"),
      h("div", { class: "cmmain" }, h("div", { class: "cmhead" }, h("strong", { text: c.mine ? "You" : c.author_name || c.author_email }), h("span", { class: "muted", text: fmtTime(c.created_at) })), h("p", { class: "cmbody", "data-testid": "comment-body", text: c.body })))) : h("p", { class: "hint", "data-testid": "no-comments", text: "No comments yet." }),
    more ? h("button", { type: "button", class: "textbtn", "data-testid": "comments-older", text: "Show older comments", onclick: async (ev) => { ev.target.disabled = true; try { const r = await tasks.comments(taskId, 20, rows[rows.length - 1].seq); rows = rows.concat(r); more = r.length === 20; draw(); } catch (e) { fill(err, problem(explain(e))); ev.target.disabled = false; } } }) : null);
  const load = async () => { try { rows = await tasks.comments(taskId, 20); more = rows.length === 20; draw(); } catch (e) { fill(err, problem(explain(e))); } };
  const box = h("textarea", { rows: "2", maxlength: "2000", placeholder: "Write a comment", "aria-label": "Write a comment", "data-testid": "comment-input" });
  const post = h("button", { type: "button", class: "primary", "data-testid": "comment-post", text: "Post comment", onclick: async () => {
    fill(err); if (!box.value.trim()) return fill(err, problem("Write something first."));
    post.disabled = true;
    try { await tasks.comment(taskId, box.value); box.value = ""; await load(); } catch (e) { fill(err, problem(explain(e))); }
    post.disabled = false;
  } });
  fill(foot, readOnly ? h("p", { class: "hint", text: "Comments are closed." }) : [box, post]);
  load();
  return h("section", { class: "comments", "data-testid": "comments-panel" }, h("div", { class: "sechead" }, h("h3", { text: "Comments" })),
    h("p", { class: "fhint", text: "Everyone who can see this task can read its comments. They are not private like review feedback." }), foot, err, list);
}

// ---------------------------------------------------------------- Edit task (drawer)
export async function editTaskDrawer(world, t, onSaved) {
  let detail = null; try { detail = await tasks.detail(t.task_id); } catch (e) { /* the list row is enough, but nothing can be edited without the detail */ }
  const canEdit = !!(detail && detail.can_edit), canText = !!(detail && detail.can_edit_text), canStatus = !!(detail && detail.can_set_status);
  const ws = world.workspaces.find((w) => w.workspace_id === t.workspace_id) || t.ws;
  const tz = (detail && detail.timezone) || t.workspace_timezone || "UTC";
  const lock = (node, why) => h("div", { class: "lockfield" }, node, h("span", { class: "lockhint", title: why }, icon("lock")));
  const err = h("div"), invBox = h("div"), memberBox = h("div"), addBox = h("div");
  const titleIn = h("input", { type: "text", maxlength: "120", "data-testid": "et-title", "aria-label": "Task name", disabled: !canText || null }); titleIn.value = t.title;
  const descIn = h("textarea", { rows: "5", maxlength: "5000", "data-testid": "et-desc", "aria-label": "Description", disabled: !canText || null }); descIn.value = (detail && detail.instructions) || "";
  const statusF = selectField({ options: STATUSES.map(([k, n]) => [k, n]), value: t.status, testid: "et-status", label: "Status", lead: (v) => h("i", { class: "sfdot " + STATUS_CLASS[v] }) }); const status = statusF.select; status.disabled = !canStatus;
  const prioF = selectField({ options: PRIORITIES.map(([k, n]) => [k, n]), value: t.priority, testid: "et-priority", label: "Priority", lead: (v) => icon("flag", "ico flag p-" + v) }); prioF.select.disabled = !canEdit;
  const origDay = t.deadline ? localDay(t.deadline, tz) : "";
  const dueF = dateField({ testid: "et-due", label: "Due date" }); dueF.input.disabled = !canEdit;
  if (origDay) { dueF.input.value = origDay; dueF.input.dispatchEvent(new Event("change")); }
  const clearDue = h("button", { type: "button", class: "textbtn", "data-testid": "et-due-clear", disabled: !canEdit || null, text: "Clear date", onclick: () => { dueF.input.value = ""; dueF.input.dispatchEvent(new Event("change")); } });
  const longDay = (dd) => { const [y, mo, da] = dd.split("-").map(Number); return ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"][mo - 1] + " " + da + ", " + y; };
  const created = longDay(String(detail && detail.created_at ? detail.created_at : t.created_at).slice(0, 10));

  let people = t.people.slice();
  const drawMembers = () => fill(memberBox, h("div", { class: "sechead" }, h("h3", { text: "Assigned members" }), h("span", { class: "countbadge", "data-testid": "et-member-count", text: String(people.length) })),
    h("div", { class: "memlist", "data-testid": "et-members" }, people.map((p) => h("div", { class: "memrow", "data-testid": "et-member" }, avatar(p), h("div", { class: "memmain" }, h("span", { class: "memname", text: p.name + (p.email === world.me ? " (you)" : "") }), h("span", { class: "memsub", "data-testid": "et-member-sub", text: p.title || p.email })),
      h("button", { type: "button", class: "ghostbtn sm", "data-testid": "et-remove", disabled: !canEdit || people.length <= 1 || null, title: !canEdit ? "This task can no longer be changed" : people.length <= 1 ? "A task needs at least one assignee" : null, text: "Remove",
        onclick: async (ev) => { ev.target.disabled = true; try { fill(err); await tasks.removeAssignee(t.task_id, p.id); await refreshPeople(); } catch (e) { fill(err, problem(explain(e))); ev.target.disabled = false; } } })))));
  const refreshPeople = async () => {
    detail = await tasks.detail(t.task_id);
    people = detail.assignees.map((a) => ({ id: a.id, email: a.email, name: world.fullName(a.email), key: a.email, title: world.jobTitle ? world.jobTitle(a.id) : null })); t.people = people;
    drawMembers(); await drawAdd();
  };
  const drawAdd = async () => {
    if (!canEdit) return fill(addBox);
    let cand = []; try { const all = await hub.people(t.workspace_id); const have = new Set(people.map((p) => p.id)); cand = all.filter((p) => !have.has(p.employee_id) && p.employee_id !== (detail && detail.created_by_id)); } catch (e) { /* the picker stays empty */ }
    const sel = h("select", { "aria-label": "Add a member", "data-testid": "et-add-select" }, h("option", { value: "", text: cand.length ? "Add a member…" : "Everyone eligible is already assigned" }), cand.map((p) => h("option", { value: p.employee_id, text: world.fullName(p.email) + (p.job_title ? " · " + p.job_title : "") })));
    const btn = h("button", { type: "button", class: "ghostbtn sm", "data-testid": "et-add", disabled: !cand.length || null, text: "Add", onclick: async () => {
      if (!sel.value) return; btn.disabled = true; try { fill(err); await tasks.addAssignee(t.task_id, sel.value); await refreshPeople(); } catch (e) { fill(err, problem(explain(e))); btn.disabled = false; } } });
    fill(addBox, h("div", { class: "addrow" }, sel, btn));
  };
  const drawInv = async () => {
    let list = []; try { list = (await wsapi.invitations(t.workspace_id)).filter((i) => i.state !== "expired"); } catch (e) { /* needs Owner/Admin; shown empty */ }
    fill(invBox, h("div", { class: "sechead" }, h("h3", { text: "Pending invitations" }), h("span", { class: "countbadge", text: String(list.length) })),
      list.length ? list.map((i) => h("div", { class: "invrow", "data-testid": "et-invite" }, h("span", { class: "invav" }, icon("mail")), h("div", { class: "memmain" }, h("span", { class: "memname" }, i.email, h("span", { class: "pendingtag", text: "Pending" })), h("span", { class: "memsub", text: `Invited ${dayLabelFull(String(i.created_at).slice(0, 10))}` })),
        i.can_manage ? [h("button", { type: "button", class: "ghostbtn sm", onclick: async (ev) => { ev.target.disabled = true; try { const r = await wsapi.resend(i.id); fill(err, h("p", { class: "okbox", "data-testid": "et-resent" }, `New link for ${r.email}: `, h("code", { class: "linkbox", text: `${location.origin}/#/invite/${r.token}` }))); } catch (e) { fill(err, problem(explain(e))); } ev.target.disabled = false; }, text: "Resend" }),
          h("button", { type: "button", class: "ghostbtn sm", onclick: async (ev) => { ev.target.disabled = true; try { await wsapi.revoke(i.id); await drawInv(); } catch (e) { fill(err, problem(explain(e))); ev.target.disabled = false; } }, text: "Cancel invite" })] : null)) : h("p", { class: "hint", text: "No pending invitations in this workspace." }),
      h("p", { class: "fhint", text: "These are invitations to the workspace. Task access cannot be tied to an invitation yet, so assign a member once they have joined." }));
  };
  const info = !detail ? "This task could not be loaded, so it cannot be edited." : detail.state === "accepted" ? "This task is accepted: it is final and can no longer be changed." : detail.workspace_archived ? "This workspace is archived: nothing can be changed until the Owner restores it."
    : !canText ? "Work has been handed in on this task, so its name and description are fixed. Priority, due date and members can still change." : null;
  const body = h("div", { class: "ctform" }, info ? h("p", { class: "infobox", "data-testid": "et-info", text: info }) : null,
    field("Workspace", lock(h("span", { class: "lockinner" }, tile(ws, "tile xs sq"), h("span", { text: ws.name }), h("span", { class: "rolechip", text: ROLE[ws.role] })), "A task cannot move to another workspace"), { required: true, hint: "Can't be changed — this task already has tracked sessions, screenshots and comments." }),
    field("Task name", titleIn, { required: true }), field("Description", descIn),
    field("Status", statusF.el), field("Priority", prioF.el), field("Due date", h("div", { class: "duerow" }, dueF.el, clearDue)),
    memberBox, addBox,
    h("button", { type: "button", class: "textbtn addlink", "data-testid": "et-invite-btn", onclick: () => inviteModal(ws, (r) => { inviteToast(ws, r); drawInv(); }), disabled: !(ws.role === "owner" || ws.role === "manager") || null }, icon("plusc"), "Invite someone to the workspace"),
    invBox, commentsPanel(t.task_id, { readOnly: !detail || !!detail.workspace_archived }),
    h("div", { class: "sechead" }, h("h3", { text: "Attachments" })), h("div", { class: "dropzone off", "aria-disabled": "true" }, icon("upload"), h("span", {}, "Drop files here or ", h("strong", { text: "browse" })), soon("Attachments are not available yet")), err);
  const save = h("button", { type: "button", class: "primary", "data-testid": "et-save", text: "Save changes", disabled: !detail || null, onclick: async () => {
    fill(err); save.disabled = true;
    try {
      const ch = {};
      if (canText && titleIn.value.trim() !== t.title) ch.title = titleIn.value.trim();
      if (canText && descIn.value.trim() !== ((detail && detail.instructions) || "").trim()) ch.instructions = descIn.value.trim();
      if (canEdit && prioF.select.value !== t.priority) ch.priority = prioF.select.value;
      if (canEdit && dueF.input.value !== origDay) { if (dueF.input.value) ch.dueDate = dueF.input.value; else ch.clearDeadline = true; }
      if (Object.keys(ch).length) await tasks.update(t.task_id, ch);
      if (canStatus && status.value !== t.status) await tasks.setStatus(t.task_id, status.value);
      d.close(); if (onSaved) onSaved(t);
    } catch (e) { save.disabled = false; fill(err, problem(explain(e))); }
  } });
  const del = detail && detail.can_delete ? h("button", { type: "button", class: "ghostbtn danger", "data-testid": "et-delete", text: "Delete task", onclick: () => confirmDeleteTask(t, () => { d.close(); if (onSaved) onSaved(t); }) }) : null;
  const sub = h("span", {}, h("span", { class: "refchip", "data-testid": "et-ref", title: "The task's number in this workspace", text: t.ref || "" }), ` Created ${created}${t.creator ? " by " + t.creator.name : ""}`);
  const d = drawer("Edit task", "Update task information and assigned members.", h("div", {}, h("p", { class: "metaline" }, sub), body), [del, h("span", { class: "savedat", text: detail && detail.updated_at ? `Last saved ${dayLabelFull(String(detail.updated_at).slice(0, 10))}` : "" }), h("span", { class: "spacer" }), h("button", { type: "button", class: "ghostbtn", onclick: () => d.close(), text: "Cancel" }), save].filter(Boolean));
  drawMembers(); drawAdd(); drawInv();
  return d;
}
