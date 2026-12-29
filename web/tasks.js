// Phase 3c: tasks, submissions and private reviews. The UI offers actions; the database decides who may take them and in which state.
import { hub, mon, tasks } from "./api.js";
import { h, UUID, explain, problem, note, loading, fmtTime, fmtDateTimeFull, fmtDur, localToInstant, safeLink, PRIORITY, priorityBadge, estimateText, STATUS, STATUS_ORDER, statusBadge, assigneeText, personLabel } from "./ui.js";
import { ApiError } from "./api.js";
import { commentsPanel } from "./taskforms.js";
import { taskRef } from "./taskdata.js";

const STATE = { assigned: ["Assigned", ""], submitted: ["Submitted: awaiting review", "info"], changes_requested: ["Changes requested", "warn"], accepted: ["Accepted", "ok"] };
const stateBadge = (s) => h("span", { class: "badge " + (STATE[s] ? STATE[s][1] : ""), "data-testid": "task-state", text: STATE[s] ? STATE[s][0] : s });
const deadlineText = (d, tz) => d ? `Due ${fmtDateTimeFull(d, tz)} (${tz})` : "No deadline";
const overdue = (t) => t.deadline && t.state !== "accepted" && new Date(t.deadline) < new Date();
const conflict = (e) => e instanceof ApiError && e.status === 409 ? "This task changed since you opened it (someone else acted on it, or it was already handled). Reload the page and check its current state." : explain(e);

export async function tasksIndex(ws, into) {
  into.replaceChildren(loading("tasks"));
  const ctx = await mon.context(ws); const tz = ctx.timezone; let rows = [], more = false; const filter = { state: "", assignee: "", status: "", search: "", sort: "newest", view: "list" };
  const list = h("div"), status = h("div");
  const load = async (append) => {
    // newest-first pages by creation time; every other order pages by offset (the database refuses the mix)
    const next = filter.sort === "newest" ? { before: append ? rows[rows.length - 1].created_at : null } : { offset: append ? rows.length : 0 };
    const board = filter.view === "board"; const page = await tasks.list(ws, { state: filter.state, assignee: filter.assignee, status: filter.status, search: filter.search, sort: filter.sort, limit: board ? 100 : 25, ...next }); rows = append ? rows.concat(page) : page; more = !board && page.length === 25; draw(); };
  const drawList = () => list.replaceChildren(...[rows.length ? h("div", { class: "scroll" }, h("table", { "data-testid": "tasks" }, h("thead", {}, h("tr", {}, [ctx.is_manager ? "Task and assignees" : "Task", "Priority", "Estimate", "Deadline", "Status", "Delivery", "Revisions"].map((x) => h("th", { scope: "col", text: x })))),
      h("tbody", {}, rows.map((t) => h("tr", { "data-testid": "task-row", "data-id": t.task_id, "data-state": t.state, "data-status": t.status },
        h("td", {}, h("a", { href: `#/w/${ws}/t/${t.task_id}`, "data-testid": "open-task", text: t.title }), ctx.is_manager || (t.assignees && t.assignees.length > 1) ? h("div", { class: "small", "data-testid": "task-assignees", text: assigneeText(t) }) : null),
        h("td", {}, priorityBadge(t.priority)), h("td", { class: "small", "data-testid": "task-estimate", text: estimateText(t.estimated_hours) }),
        h("td", { class: "small" }, deadlineText(t.deadline, tz), overdue(t) ? [" ", h("span", { class: "badge warn", "data-testid": "overdue", text: "Overdue" })] : null),
        h("td", {}, statusBadge(t.status)), h("td", {}, stateBadge(t.state), ctx.is_manager && t.state === "submitted" ? [" ", h("span", { class: "badge info", text: "Needs your review" })] : null), h("td", { text: String(t.revision_count) })))))) : h("p", { "data-testid": "no-tasks", text: ctx.is_manager ? "No tasks match. Publish one above." : "You have no tasks in this workspace." }),
    more ? h("button", { type: "button", "data-testid": "tasks-older", text: "Load older tasks", onclick: async (ev) => { ev.target.disabled = true; try { await load(true); } catch (e) { status.replaceChildren(problem(explain(e))); } } }) : null].filter(Boolean));
  const drawBoard = () => {
    const archived = rows.some((t) => t.workspace_archived);
    const move = async (taskId, to) => { try { status.replaceChildren(); await tasks.setStatus(taskId, to); } catch (e) { status.replaceChildren(problem(explain(e))); } try { await load(false); } catch (e) { status.replaceChildren(problem(explain(e))); } };
    const canMove = (t) => ctx.is_manager && !archived && t.state !== "accepted";
    const cols = STATUS_ORDER.map((st) => {
      const cards = rows.filter((t) => t.status === st);
      const col = h("section", { class: "kcol", "data-testid": "board-col", "data-status": st, "aria-label": STATUS[st][0] }, h("h2", { text: `${STATUS[st][0]} (${cards.length})` }),
        ...cards.map((t) => {
          const card = h("article", { class: "kcard", "data-testid": "board-card", "data-id": t.task_id, "data-status": st, draggable: canMove(t) ? "true" : null },
            h("a", { href: `#/w/${ws}/t/${t.task_id}`, "data-testid": "open-task", text: t.title }), h("div", {}, priorityBadge(t.priority), overdue(t) ? [" ", h("span", { class: "badge warn", text: "Overdue" })] : null),
            h("div", { class: "small", text: assigneeText(t) }), h("div", { class: "small", text: deadlineText(t.deadline, tz) }),
            canMove(t) ? h("label", { class: "small" }, "Move to ", h("select", { "data-testid": "card-move", "aria-label": `Move ${t.title} to`, onchange: (ev) => move(t.task_id, ev.target.value) },
              STATUS_ORDER.map((k) => h("option", { value: k, text: STATUS[k][0], selected: k === st })))) : null);
          card.addEventListener("dragstart", (ev) => { ev.dataTransfer.setData("text/plain", t.task_id); ev.dataTransfer.effectAllowed = "move"; });
          return card; }));
      if (ctx.is_manager && !archived) { col.addEventListener("dragover", (ev) => ev.preventDefault()); col.addEventListener("drop", (ev) => { ev.preventDefault(); const id = ev.dataTransfer.getData("text/plain"); const t = rows.find((x) => x.task_id === id); if (t && t.status !== st && canMove(t)) move(id, st); }); }
      return col; });
    list.replaceChildren(h("div", { class: "board", "data-testid": "board" }, cols), archived ? note("This workspace is archived: the board is read-only.", "board-archived") : ctx.is_manager ? note("Drag a card to another column, or use its Move to menu. Only Owners and Admins can move a task; submitting work moves it to In review, and a review moves it to Completed or back to In progress.") : note("This is your board. Submitting work moves a task to In review; the Owner or an Admin moves tasks between the other columns."),
      rows.length >= 100 ? note("The board shows the 100 most recent tasks that match.") : null);
  };
  const draw = () => (filter.view === "board" ? drawBoard() : drawList());
  const statusSel = h("select", { id: "f-status", "data-testid": "filter-status", onchange: async () => { filter.status = statusSel.value; try { status.replaceChildren(); await load(false); } catch (e) { status.replaceChildren(problem(explain(e))); } } },
    [["", "All statuses"], ...STATUS_ORDER.map((k) => [k, STATUS[k][0]])].map(([v, l]) => h("option", { value: v, text: l })));
  const viewBtn = (id, label, view) => h("button", { type: "button", "data-testid": id, "aria-pressed": view === "list" ? "true" : "false", text: label, onclick: async (ev) => {
    filter.view = view; for (const b of ev.target.parentElement.children) b.setAttribute("aria-pressed", b === ev.target ? "true" : "false"); try { status.replaceChildren(); await load(false); } catch (e) { status.replaceChildren(problem(explain(e))); } } });
  const views = h("span", { class: "views", role: "group", "aria-label": "View" }, viewBtn("view-list", "List", "list"), viewBtn("view-board", "Board", "board"));
  const stateSel = h("select", { id: "f-state", "data-testid": "filter-state", onchange: async () => { filter.state = stateSel.value; try { await load(false); } catch (e) { status.replaceChildren(problem(explain(e))); } } },
    [["", "Any delivery state"], ...Object.entries(STATE).map(([k, v]) => [k, v[0]])].map(([v, l]) => h("option", { value: v, text: l })));
  const searchBox = h("input", { id: "f-search", type: "search", maxlength: "100", placeholder: "Search titles and instructions", "data-testid": "filter-search" });
  const reload = async () => { try { status.replaceChildren(); await load(false); } catch (e) { status.replaceChildren(problem(explain(e))); } };
  let timer = null; searchBox.addEventListener("input", () => { clearTimeout(timer); timer = setTimeout(() => { filter.search = searchBox.value.trim(); reload(); }, 300); });
  const sortSel = h("select", { id: "f-sort", "data-testid": "filter-sort", onchange: () => { filter.sort = sortSel.value; reload(); } },
    [["newest", "Newest first"], ["oldest", "Oldest first"], ["deadline", "Deadline: soonest first"], ["priority", "Priority: urgent first"], ["title", "Title A to Z"], ["status", "Status: in progress first"], ["state", "Delivery: needs action first"]].map(([v, l]) => h("option", { value: v, text: l })));
  const parts = [h("h1", { text: ctx.is_manager ? "Tasks in this workspace" : "Your tasks" }), note(`Deadlines are exact moments, entered and shown in the workspace timezone (${tz}). A task's assignee, deadline and text are fixed once it is published.`)];
  if (ctx.is_manager) parts.push(await newTaskForm(ws, tz, async () => { await load(false); }));
  parts.push(h("div", { class: "filters" }, h("label", { for: "f-search", text: "Search" }), searchBox, h("label", { for: "f-status", text: "Status" }), statusSel, h("label", { for: "f-state", text: "Delivery" }), stateSel, h("label", { for: "f-sort", text: "Sort" }), sortSel, views), status, list);
  into.replaceChildren(...parts);
  await load(false);
}

async function newTaskForm(ws, tz, after) {
  const people = (await hub.people(ws)).filter((p) => !p.is_me);
  const title = h("input", { id: "n-title", maxlength: "120", required: true, "data-testid": "new-task-title" }), body = h("textarea", { id: "n-body", rows: "4", maxlength: "5000", required: true, "data-testid": "new-task-body" });
  const who = h("select", { id: "n-who", required: true, "data-testid": "new-task-assignee" }, people.map((p) => h("option", { value: p.employee_id, text: personLabel(p) })));
  const due = h("input", { id: "n-due", type: "datetime-local", "data-testid": "new-task-deadline" }); const msg = h("div");
  const more = h("select", { id: "n-more", multiple: true, size: "4", "data-testid": "new-task-more-assignees" }, people.map((p) => h("option", { value: p.employee_id, text: personLabel(p) })));
  const prio = h("select", { id: "n-prio", "data-testid": "new-task-priority" }, Object.entries(PRIORITY).map(([k, v]) => h("option", { value: k, text: v[0], selected: k === "medium" })));
  const est = h("input", { id: "n-est", type: "number", min: "0.25", max: "1000", step: "0.25", inputmode: "decimal", "data-testid": "new-task-estimate" });
  return h("details", { class: "card", "data-testid": "new-task" }, h("summary", { text: "Publish a new task" }),
    h("form", { onsubmit: async (ev) => {
      ev.preventDefault(); msg.replaceChildren();
      try { await tasks.create(ws, who.value, title.value, body.value, localToInstant(due.value, tz), prio.value, est.value, [...more.selectedOptions].map((o) => o.value).filter((v) => v !== who.value)); title.value = ""; body.value = ""; due.value = ""; est.value = ""; prio.value = "medium"; for (const o of more.options) o.selected = false; msg.replaceChildren(h("p", { "data-testid": "task-published", role: "status", text: "Task published." })); await after(); }
      catch (e) { msg.replaceChildren(problem(explain(e))); } } },
    h("label", { for: "n-title", text: "Title" }), title, h("label", { for: "n-body", text: "Instructions (plain text)" }), body, h("label", { for: "n-who", text: "Assign to" }), who, h("label", { for: "n-more", text: "Also assign to (optional; hold Ctrl or Cmd to pick several, up to 10 people in all)" }), more,
    h("label", { for: "n-due", text: `Deadline (optional, ${tz} time)` }), due, h("label", { for: "n-prio", text: "Priority" }), prio, h("label", { for: "n-est", text: "Estimated hours (optional, up to 1000)" }), est, h("button", { type: "submit", "data-testid": "publish-task", text: "Publish task" }), msg));
}

export async function taskPage(ws, id, into) {
  if (!UUID.test(id)) { into.replaceChildren(problem("That link is not valid.")); return; }
  into.replaceChildren(loading("task"));
  const t = await tasks.detail(id);
  if (t.workspace_id !== ws) { into.replaceChildren(problem("This task does not belong to this workspace.")); return; }
  const tz = t.timezone; const rev = t.revisions;
  const revs = rev.map((r) => h("li", { class: "card", "data-testid": "revision", "data-revision": r.revision },
    h("h3", { text: `Revision ${r.revision}` }), h("p", { class: "small", text: `Submitted ${fmtDateTimeFull(r.submitted_at, tz)} by ${r.submitted_by_email || "an assignee"}` }),
    h("p", { class: "msg", "data-testid": "rev-note", text: r.note }),
    r.links.length ? h("ul", { "data-testid": "rev-links" }, r.links.map((u) => h("li", {}, safeLink(u)))) : null,
    r.links.length ? note("Links were supplied by the employee. This system does not open or check them; open them with care.") : null,
    r.session_id ? h("p", { class: "small" }, "Related work session (optional): ", h("a", { href: `#/w/${ws}/s/${r.session_id}`, text: "open the session" })) : null,
    r.review ? h("div", { class: "review", "data-testid": "review" }, h("span", { class: "badge " + (r.review.decision === "accepted" ? "ok" : "warn"), "data-testid": "decision", text: r.review.decision === "accepted" ? "Accepted by a manager" : "Changes requested by a manager" }),
      h("p", { class: "msg", "data-testid": "feedback", text: r.review.feedback || "(no written feedback)" }), h("p", { class: "small", text: `Private feedback from ${r.review.reviewer_email}, ${fmtDateTimeFull(r.review.reviewed_at, tz)}. Visible to the assignee and this workspace's managers only.` })) : (r.revision === t.revision_count && t.state === "submitted" ? h("p", { class: "badge info", text: "Awaiting review" }) : null)));
  const parts = [h("p", { class: "crumbs" }, h("a", { href: `#/w/${ws}/tasks`, text: "Tasks" }), " › ", t.title), h("h1", { "data-testid": "task-title", text: t.title }), h("p", { class: "small" }, h("span", { class: "refchip", "data-testid": "task-ref", text: taskRef(t.task_number) }), t.comment_count != null ? ` · ${t.comment_count} comment${t.comment_count === 1 ? "" : "s"}` : ""),
    h("p", {}, statusBadge(t.status), " ", h("span", { class: "small", text: "Status. Delivery:" }), " ", stateBadge(t.state), " ", overdue(t) ? h("span", { class: "badge warn", "data-testid": "overdue", text: "Overdue" }) : null, h("span", { class: "small", "data-testid": "task-deadline", text: " " + deadlineText(t.deadline, tz) })),
    h("p", {}, priorityBadge(t.priority), " ", h("span", { class: "small", "data-testid": "task-estimate", text: estimateText(t.estimated_hours) })),
    h("p", { class: "small", "data-testid": "task-assignees", text: `Assigned to ${assigneeText(t)} by ${t.author_email}. Published ${fmtDateTimeFull(t.created_at, tz)}.` }),
    h("section", { class: "card" }, h("h2", { text: "Instructions" }), h("p", { class: "msg", "data-testid": "task-instructions", text: t.instructions })),
    await timeCard(t, tz),
    h("h2", { text: "Submissions" }), rev.length ? h("ol", { class: "revisions" }, revs) : h("p", { "data-testid": "no-revisions", text: "Nothing has been submitted yet. Earlier revisions and their reviews are always kept." })];
  const status = h("div"); const rerender = () => taskPage(ws, id, into);
  if (t.workspace_archived) parts.push(note("This workspace is archived: it is read-only. Nothing can be submitted, reviewed or moved until the Owner restores it.", "task-archived"));
  if (t.can_set_status) parts.push(statusForm(t, status, rerender));
  if (t.can_submit) parts.push(await submitForm(ws, t, status, rerender));
  if (t.can_review) parts.push(reviewForm(t, rev[rev.length - 1], status, rerender));
  if (!t.can_submit && !t.can_review && t.state === "accepted") parts.push(note("This task is accepted; no further submissions or reviews are possible.", "closed-note"));
  parts.push(await activityCard(t, tz));
  parts.push(h("section", { class: "card" }, commentsPanel(t.task_id, { readOnly: !!t.workspace_archived })));
  parts.push(status, note("A task is judged on what was delivered, as reviewed by a manager. Session recordings and device data are optional context and are never required."));
  into.replaceChildren(...parts);
}

async function submitForm(ws, t, status, rerender) {
  const nextRev = t.revision_count + 1;
  const noteEl = h("textarea", { id: "s-note", rows: "5", maxlength: "5000", required: true, "data-testid": "submit-note" }), links = h("textarea", { id: "s-links", rows: "3", "data-testid": "submit-links", placeholder: "https://example.org/my-work" });
  let sessions = []; try { const mine = (await mon.context(ws)).my_employee_id; sessions = await mon.sessions(ws, mine, { limit: 25 }); } catch { /* optional context */ }
  const sess = h("select", { id: "s-sess", "data-testid": "submit-session" }, [h("option", { value: "", text: "None (no related session)" }), ...sessions.map((s) => h("option", { value: s.session_id, text: `${fmtTime(s.clock_in_at, t.timezone)}, ${fmtDur(s.work_ms)} worked` }))]);
  const btn = h("button", { type: "submit", "data-testid": "submit-revision", text: `Submit revision ${nextRev}` });
  return h("form", { class: "card", "data-testid": "submit-form", onsubmit: async (ev) => {
    ev.preventDefault(); status.replaceChildren();
    const list = links.value.split("\n").map((x) => x.trim()).filter(Boolean);
    if (list.length > 5) return status.replaceChildren(problem("At most 5 links."));
    if (list.some((u) => !/^https:\/\/\S{3,250}$/.test(u))) return status.replaceChildren(problem("Links must start with https:// and contain no spaces (at most 258 characters)."));
    btn.disabled = true;
    try { await tasks.submit(t.task_id, t.revision_count, noteEl.value, list, sess.value || null); await rerender(); }
    catch (e) { btn.disabled = false; status.replaceChildren(problem(conflict(e))); } } },
    h("h2", { text: t.state === "changes_requested" ? `Submit a new revision (${nextRev})` : "Submit your work" }), t.state === "changes_requested" ? note("Your earlier revision and its review stay on record; a new revision never replaces them.") : null,
    h("label", { for: "s-note", text: "Note (plain text)" }), noteEl, h("label", { for: "s-links", text: "Work links (https only, one per line, at most 5; optional)" }), links,
    h("label", { for: "s-sess", text: "Related work session (optional; never required)" }), sess, btn);
}

function reviewForm(t, latest, status, rerender) {
  const decision = h("select", { id: "r-dec", "data-testid": "review-decision" }, [["changes_requested", "Request changes"], ["accepted", "Accept"]].map(([v, l]) => h("option", { value: v, text: l })));
  const fb = h("textarea", { id: "r-fb", rows: "4", maxlength: "5000", "data-testid": "review-feedback" }); const btn = h("button", { type: "submit", "data-testid": "submit-review", text: "Record decision" });
  return h("form", { class: "card", "data-testid": "review-form", onsubmit: async (ev) => {
    ev.preventDefault(); status.replaceChildren();
    if (decision.value === "changes_requested" && !fb.value.trim()) return status.replaceChildren(problem("Say what needs to change."));
    btn.disabled = true;
    try { await tasks.review(latest.submission_id, decision.value, fb.value); await rerender(); }
    catch (e) { btn.disabled = false; status.replaceChildren(problem(conflict(e))); } } },
    h("h2", { text: `Review revision ${latest.revision}` }), note("Your feedback is private: only the assignee and this workspace's managers can read it. A decision cannot be changed once recorded."),
    h("label", { for: "r-dec", text: "Decision" }), decision, h("label", { for: "r-fb", text: "Feedback (required when asking for changes)" }), fb, btn);
}


/** Time worked on this task, from the desktop tool's task timer (the assignee, or an Owner/Admin of the workspace, may read it). */
async function timeCard(t, tz) {
  const box = h("section", { class: "card", "data-testid": "task-time-card" }, h("h2", { text: "Time on this task" }));
  let r;
  try { r = await tasks.time(t.task_id); } catch (e) { box.append(note("The time on this task is not available right now (" + explain(e) + ")."));  return box; }
  const hours = r.total_ms / 3600000;
  box.append(h("p", { class: "msg", "data-testid": "task-time-total", text: `${fmtDur(r.total_ms)} tracked in ${r.span_count} span${r.span_count === 1 ? "" : "s"}` + (t.estimated_hours ? ` of ${Number(t.estimated_hours)} h estimated (${Math.round(hours / Number(t.estimated_hours) * 100)}%)` : "") }));
  if (r.has_open_span) box.append(h("p", { class: "msg", "data-testid": "task-time-open", text: "A span on this task has no end yet (a session still open, or the device went away). It is not counted, and no end time is guessed." }));
  const many = (r.by_person || []).length > 1;
  if (many) box.append(h("table", { "data-testid": "task-time-people" }, h("thead", {}, h("tr", {}, ["Person", "Time", "Spans"].map((x) => h("th", { scope: "col", text: x })))),
    h("tbody", {}, r.by_person.map((b) => h("tr", {}, h("td", { text: b.email }), h("td", { text: fmtDur(b.total_ms) + (b.has_open_span ? " (+ an unfinished span, not counted)" : "") }), h("td", { text: String(b.span_count) }))))));
  if (r.spans.length) box.append(h("div", { class: "scroll" }, h("table", { "data-testid": "task-spans" }, h("thead", {}, h("tr", {}, [...(many ? ["Person"] : []), "Started", "Ended", "Duration"].map((x) => h("th", { scope: "col", text: x })))),
    h("tbody", {}, r.spans.map((sp) => h("tr", {}, ...(many ? [h("td", { text: sp.employee_email })] : []), h("td", { text: fmtDateTimeFull(sp.start, tz) }), h("td", { text: fmtDateTimeFull(sp.end, tz) }), h("td", { text: fmtDur(sp.ms) })))))));
  box.append(note("Time is recorded by the desktop tool while the person has this task on: from Start to Stop, a break or the clock-out. Only one task is on at a time."));
  return box;
}

const nextDay = (d) => { const [y, m, dd] = d.split("-").map(Number); return new Date(Date.UTC(y, m - 1, dd + 1)).toISOString().slice(0, 10); };

/**
 * "Time by task": for a person (fixed) or the whole team (a member filter), with task and date filters. The database decides what each reader may see:
 * the person's own rows, or every member's for an Owner/Admin who has monitoring access. o: { employee, members, tz, title }
 */
export async function taskTimeSection(ws, o = {}) {
  const tz = o.tz || "UTC"; const box = h("section", { "aria-label": "Time by task", "data-testid": "task-time-section" }); const out = h("div"); const f = { employee: o.employee || "", task: "", from: "", to: "" };
  let taskRows = []; try { taskRows = await tasks.list(ws, { limit: 100, sort: "title" }); } catch { /* the filter is optional */ }
  const member = o.members ? h("select", { id: "tt-member", "data-testid": "tt-member" }, [h("option", { value: "", text: "Everyone" }), ...o.members.map((m) => h("option", { value: m.employee_id, text: m.email }))]) : null;
  const task = h("select", { id: "tt-task", "data-testid": "tt-task" }, [h("option", { value: "", text: "All tasks" }), ...taskRows.map((t) => h("option", { value: t.task_id, text: t.title }))]);
  const from = h("input", { type: "date", id: "tt-from", "data-testid": "tt-from" }), to = h("input", { type: "date", id: "tt-to", "data-testid": "tt-to" });
  const draw = async () => {
    out.replaceChildren(loading("task time"));
    if (from.value && to.value && to.value < from.value) return out.replaceChildren(problem("The end date is before the start date."));
    if (from.value && to.value && new Date(to.value) - new Date(from.value) > 92 * 864e5) return out.replaceChildren(problem("Choose a range of at most 92 days."));
    try {
      const rows = await tasks.report(ws, { employee: member ? member.value : f.employee, task: task.value, from: from.value ? localToInstant(from.value + "T00:00", tz) : null, to: to.value ? localToInstant(nextDay(to.value) + "T00:00", tz) : null });
      out.replaceChildren(rows.length ? h("div", { class: "scroll" }, h("table", { "data-testid": "task-time-table" }, h("thead", {}, h("tr", {}, [...(o.members || !o.employee ? ["Person"] : []), "Task", "Time", "Spans", ""].map((x) => h("th", { scope: "col", text: x })))),
        h("tbody", {}, rows.map((r) => h("tr", { "data-testid": "task-time-row", "data-task": r.task_id },
          ...(o.members || !o.employee ? [h("td", { text: r.employee_email })] : []),
          h("td", {}, h("a", { href: `#/w/${ws}/t/${r.task_id}`, text: r.title })), h("td", { "data-testid": "tt-total", text: fmtDur(r.total_ms) }), h("td", { text: String(r.span_count) }),
          h("td", { class: "small", text: r.has_open_span ? "An unfinished span is not counted" : "" })))))) : h("p", { "data-testid": "task-time-none", text: "No task time recorded for these filters." }));
    } catch (e) { out.replaceChildren(problem(explain(e))); }
  };
  box.append(h("h2", { text: o.title || "Time by task" }), note(`Days are ${tz} days. Time counts from Start to Stop of a task in the desktop tool; an unfinished span is flagged, never counted. Spans that cross the edge of the range are cut at it.`),
    h("form", { class: "card filters", onsubmit: (ev) => { ev.preventDefault(); draw(); } }, ...(member ? [h("label", { for: "tt-member", text: "Person" }), member] : []), h("label", { for: "tt-task", text: "Task" }), task,
      h("label", { for: "tt-from", text: "From" }), from, h("label", { for: "tt-to", text: "To" }), to, h("button", { type: "submit", "data-testid": "tt-apply", text: "Show" })), out);
  await draw();
  return box;
}


/** Owners and Admins change the status by hand; the database refuses anyone else, and an accepted task (final). */
function statusForm(t, status, rerender) {
  const sel = h("select", { id: "st-set", "data-testid": "set-status" }, STATUS_ORDER.map((k) => h("option", { value: k, text: STATUS[k][0], selected: k === t.status })));
  const why = h("input", { id: "st-note", maxlength: "500", placeholder: "Why (optional, kept in the history)", "data-testid": "set-status-note" });
  const btn = h("button", { type: "submit", "data-testid": "apply-status", text: "Change status" });
  return h("form", { class: "card", "data-testid": "status-form", onsubmit: async (ev) => {
    ev.preventDefault(); status.replaceChildren(); btn.disabled = true;
    try { await tasks.setStatus(t.task_id, sel.value, why.value); await rerender(); } catch (e) { btn.disabled = false; status.replaceChildren(problem(explain(e))); } } },
    h("h2", { text: "Status" }), h("label", { for: "st-set", text: "Move this task to" }), sel, h("label", { for: "st-note", text: "Note" }), why, btn,
    note("Only the Owner and Admins change a status. When the assignee submits work the task moves to In review; accepting it completes the task, asking for changes puts it back In progress."));
}

const EVENT = (e) => {
  const d = e.detail || {}; const lab = (k) => (STATUS[k] ? STATUS[k][0] : k);
  switch (e.kind) {
    case "created": return "Task published" + (d.priority && PRIORITY[d.priority] ? ` (priority ${PRIORITY[d.priority][0]})` : "");
    case "assigned": return `Assigned to ${d.email}`;
    case "status_changed": return `Status changed: ${lab(d.from)} \u2192 ${lab(d.to)}` + (d.note ? ` (note: ${d.note})` : "");
    case "submitted": return `Revision ${d.revision} submitted`;
    case "reviewed": return d.decision === "accepted" ? "Submission accepted" : "Changes requested on a submission";
    default: return e.kind;
  }
};
/** The task's history, newest first. Review feedback text is never part of it (it stays inside the review). */
async function activityCard(t, tz) {
  const box = h("section", { class: "card", "data-testid": "task-activity" }, h("h2", { text: "Activity" }));
  let ev; try { ev = await tasks.activity(t.task_id, 50); } catch (e) { box.append(note("The history is not available right now (" + explain(e) + ").")); return box; }
  box.append(ev.length ? h("ol", { class: "activity" }, ev.map((e) => h("li", { "data-testid": "activity-item", "data-kind": e.kind }, h("span", { class: "small", text: fmtDateTimeFull(e.created_at, tz) + " \u00b7 " + (e.actor_email || "system") + " \u00b7 " }), EVENT(e)))) : h("p", { text: "No activity recorded." }));
  return box;
}
