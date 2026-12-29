// The notification list: what happened to the signed-in person's tasks, reviews, invitations and workspaces. Only the database creates notifications (see
// supabase/migrations/20261220000000_notifications.sql); this page lists them and marks them read. Everything is rendered as text.
import { notifications } from "./api.js";
import { h, explain, problem, loading, fmtDateTimeFull, STATUS, roleLabel } from "./ui.js";

const PAGE = 25;
const status = (s) => (STATUS[s] ? STATUS[s][0] : String(s || "?"));

/** The sentence and the place a notification leads to (null when there is nowhere useful to go). */
export function describe(n) {
  const p = n.payload || {}, ws = n.workspace_id, title = p.title ? `"${p.title}"` : "a task";
  switch (n.kind) {
    case "task_assigned": return { text: `You were assigned the task ${title} in ${n.workspace_name}.`, href: n.task_id ? `#/w/${ws}/t/${n.task_id}` : `#/w/${ws}/tasks` };
    case "task_status": return { text: `The task ${title} in ${n.workspace_name} moved from ${status(p.from)} to ${status(p.to)}.`, href: n.task_id ? `#/w/${ws}/t/${n.task_id}` : `#/w/${ws}/tasks` };
    case "task_reviewed": return { text: p.decision === "accepted" ? `Your work on ${title} in ${n.workspace_name} was accepted.` : `Changes were requested on ${title} in ${n.workspace_name}.`, href: n.task_id ? `#/w/${ws}/t/${n.task_id}` : `#/w/${ws}/tasks` };
    case "task_updated": return { text: `The task ${title} in ${n.workspace_name} was updated (${(Array.isArray(p.fields) ? p.fields : []).map((f) => String(f).replace("_", " ")).join(", ") || "details"}).`, href: n.task_id ? `#/w/${ws}/t/${n.task_id}` : `#/w/${ws}/tasks` };
    case "task_commented": return { text: `New comment on the task ${title} in ${n.workspace_name}.`, href: n.task_id ? `#/w/${ws}/t/${n.task_id}` : `#/w/${ws}/tasks` };
    case "invitation": return { text: `You were invited to join "${p.workspace || n.workspace_name}" as ${roleLabel(p.role)}. Use the link in your invitation email to accept.`, href: null };
    case "announcement": return { text: `New announcement in ${n.workspace_name}: "${p.title || ""}".`, href: `#/w/${ws}` };
    default: return { text: `Something happened in ${n.workspace_name}.`, href: `#/w/${ws}` };
  }
}

/** `changed()` is called after anything is marked read, so the sidebar badge can follow. */
export async function notificationsPage(into, changed) {
  let rows = []; let more = false; let unreadOnly = false;
  const list = h("div", { "data-testid": "notif-list" }), foot = h("div"), msg = h("div");
  const markAll = h("button", { type: "button", "data-testid": "notif-mark-all", text: "Mark all as read", onclick: async (ev) => {
    ev.target.disabled = true; msg.replaceChildren();
    try { await notifications.markAll(); const now = new Date().toISOString(); rows.forEach((r) => { r.read_at = r.read_at || now; }); draw(); changed(); } catch (e) { msg.replaceChildren(problem(explain(e))); }
    ev.target.disabled = false;
  } });
  const only = h("input", { type: "checkbox", id: "notif-unread-only", "data-testid": "notif-unread-only", onchange: (ev) => { unreadOnly = ev.target.checked; load(true); } });
  const item = (n) => {
    const d = describe(n), unread = !n.read_at;
    const open = async () => {
      if (unread) { try { await notifications.markRead([n.id]); n.read_at = new Date().toISOString(); changed(); } catch (e) { /* the page still opens */ } }
      if (d.href) location.hash = d.href; else draw();
    };
    return h("li", { class: "notif" + (unread ? " unread" : ""), "data-testid": "notif", "data-kind": n.kind, "data-unread": String(unread) },
      d.href ? h("a", { href: d.href, "data-testid": "notif-text", text: d.text, onclick: (ev) => { ev.preventDefault(); open(); } }) : h("span", { "data-testid": "notif-text", text: d.text }),
      " ", h("span", { class: "small", text: fmtDateTimeFull(n.created_at, "UTC") + " UTC" }),
      unread ? h("button", { type: "button", class: "link", "data-testid": "notif-read", text: "Mark as read", onclick: async (ev) => { ev.target.disabled = true; try { await notifications.markRead([n.id]); n.read_at = new Date().toISOString(); draw(); changed(); } catch (e) { msg.replaceChildren(problem(explain(e))); } } }) : null);
  };
  const draw = () => {
    const shown = unreadOnly ? rows.filter((r) => !r.read_at) : rows;
    list.replaceChildren(shown.length ? h("ul", { class: "plain" }, shown.map(item)) : h("p", { "data-testid": "notif-empty", text: unreadOnly ? "Nothing unread." : "No notifications yet. You will see assignments, status changes, review results, invitations and announcements here." }));
    foot.replaceChildren(more ? h("button", { type: "button", "data-testid": "notif-older", text: "Load older", onclick: async (ev) => { ev.target.disabled = true; await load(false); } }) : "");
  };
  async function load(fresh) {
    try {
      const page = await notifications.list(PAGE, fresh || !rows.length ? null : rows[rows.length - 1].created_at, unreadOnly);
      rows = fresh ? page : rows.concat(page); more = page.length === PAGE; msg.replaceChildren(); draw();
    } catch (e) { msg.replaceChildren(problem(explain(e))); }
  }
  into.replaceChildren(h("h1", { text: "Notifications" }), loading("notifications"));
  into.replaceChildren(h("h1", { text: "Notifications" }), h("div", { class: "toolbar" }, markAll, h("label", { for: "notif-unread-only" }, only, " Unread only")), msg, list, foot);
  await load(true);
}
