// Team overview for the Owner and Admins of ONE workspace: every member with their role and what has happened to the tasks assigned to them, with links to the work profile
// (reviewed work) and, only when the Owner has granted monitoring access, to sessions. It reads existing data only (ws_members, task_list); the database decides what is returned.
import { wsapi, tasks } from "./api.js";
import { h, explain, problem, note, loading, roleLabel } from "./ui.js";

export async function teamPage(ws, into) {
  into.replaceChildren(loading("team"));
  const perms = await wsapi.permissions(ws);
  if (!perms.can_manage_members) { into.replaceChildren(problem("Only the Owner and Admins can see the team overview.")); return; }
  const [members, list] = await Promise.all([wsapi.members(ws), tasks.list(ws, { limit: 100 })]);
  const by = new Map();
  // a task counts for EVERY one of its assignees
  for (const t of list) for (const a of (t.assignees && t.assignees.length ? t.assignees.map((x) => x.id) : [t.assignee_id])) { const c = by.get(a) || { assigned: 0, submitted: 0, changes_requested: 0, accepted: 0 }; c[t.state] = (c[t.state] || 0) + 1; by.set(a, c); }
  const n = (m, k) => (by.get(m.employee_id) || {})[k] || 0;
  const th = (x) => h("th", { scope: "col", text: x });
  const rows = members.map((m) => h("tr", { "data-testid": "team-row", "data-email": m.email, "data-role": m.role },
    h("td", { text: m.email + (m.is_me ? " (you)" : "") }), h("td", {}, h("span", { class: "badge " + m.role, text: roleLabel(m.role) })),
    h("td", { "data-testid": "t-assigned", text: String(n(m, "assigned")) }), h("td", { "data-testid": "t-submitted", text: String(n(m, "submitted")) }),
    h("td", { "data-testid": "t-changes", text: String(n(m, "changes_requested")) }), h("td", { "data-testid": "t-accepted", text: String(n(m, "accepted")) }),
    h("td", { class: "actions" }, h("a", { href: `#/w/${ws}/p/${m.employee_id}`, "data-testid": "team-profile", text: "Reviewed work" }),
      perms.can_monitor ? h("a", { href: `#/w/${ws}/e/${m.employee_id}`, "data-testid": "team-sessions", text: "Sessions" }) : null)));
  const waiting = list.filter((t) => t.state === "submitted").length;
  into.replaceChildren(h("h1", { text: "Team" }),
    note("Everyone in this workspace, and where their assigned tasks stand. \"Awaiting review\" means a revision was submitted and no one has decided yet. Open a person's reviewed work for the history; feedback text stays inside each task."),
    waiting ? h("p", { class: "msg", "data-testid": "team-waiting" }, `${waiting} submission${waiting === 1 ? "" : "s"} waiting for review: `, h("a", { href: `#/w/${ws}/tasks`, text: "open Tasks" })) : h("p", { class: "hint", "data-testid": "team-waiting", text: "Nothing is waiting for review." }),
    h("div", { class: "scroll" }, h("table", { "data-testid": "team" }, h("thead", {}, h("tr", {}, ["Person", "Role", "Assigned", "Awaiting review", "Changes requested", "Accepted", ""].map(th))), h("tbody", {}, rows))),
    list.length >= 100 ? note("Counts cover the 100 most recent tasks.") : "",
    note(perms.can_monitor ? "You have monitoring access, so each person also has a Sessions link (device-reported, read-only)." : "Sessions, screenshots, telemetry and ratings of other people need monitoring access, which only the Owner can grant (Settings, Members). Without it you see tasks and reviewed work only."));
}
