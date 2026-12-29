// The "Member" page: the people a person can see across all of their workspaces. (The Dashboard is dashpage.js, Tasks is taskspage.js, Activity Monitoring is activitypage.js.)
import { peopleAll, hub } from "./api.js";
import { h, explain, problem, loading, roleLabel, isAdmin, fmtTime, personLabel } from "./ui.js";

/** replaceChildren that skips null/false (a bare null would be inserted as the text "null"). */
const fill = (el, ...kids) => el.replaceChildren(...kids.flat().filter((k) => k != null && k !== false));
const PAGE = 25;
function pager(total, page, shown, go, testid) {
  const from = total ? page * PAGE + 1 : 0, to = page * PAGE + shown;
  return h("div", { class: "pager", "data-testid": testid }, h("span", { class: "small", "data-testid": testid + "-count", text: total ? `Showing ${from} to ${to} of ${total}` : "" }),
    h("button", { type: "button", "data-testid": testid + "-prev", disabled: page === 0, onclick: () => go(page - 1), text: "Previous" }),
    h("button", { type: "button", "data-testid": testid + "-next", disabled: to >= total, onclick: () => go(page + 1), text: "Next" }));
}
const debounce = (fn, ms = 250) => { let t = null; return (...a) => { clearTimeout(t); t = setTimeout(() => fn(...a), ms); }; };

// ------------------------------------------------------------------ Member (across workspaces)
export async function membersOverviewPage(into) {
  fill(into, h("h1", { text: "Members" }), loading("members"));
  const list = await hub.workspaces();
  const f = { q: "", ws: "", page: 0 }; const body = h("div"), foot = h("div"); let ticket = 0;
  const load = async () => {
    const mine = ++ticket; body.replaceChildren(loading("members"));
    let rows; try { rows = await peopleAll.list({ search: f.q, workspace: f.ws, limit: PAGE, offset: f.page * PAGE }); } catch (e) { if (mine === ticket) { fill(body, problem(explain(e))); foot.replaceChildren(); } return; }
    if (mine !== ticket) return;
    if (!rows.length && f.page > 0) { f.page = 0; return load(); }
    const total = rows.length ? Number(rows[0].total_count) : 0;
    const titles = new Map(); await Promise.all([...new Set(rows.map((r) => r.workspace_id))].map(async (w) => { titles.set(w, await hub.jobTitles(w)); }));
    if (mine !== ticket) return;
    fill(body, rows.length ? h("div", { class: "scroll" }, h("table", { "data-testid": "members-table" }, h("thead", {}, h("tr", {}, ["Person", "Job title", "Workspace", "Role", "Joined"].map((x) => h("th", { text: x })))),
      h("tbody", {}, rows.map((r) => h("tr", { "data-testid": "member-row" }, h("td", { text: personLabel(r) }), h("td", { class: "small", "data-testid": "member-title", text: (titles.get(r.workspace_id) || new Map()).get(r.employee_id) || "—" }),
        h("td", {}, h("a", { href: `#/w/${r.workspace_id}/people`, text: r.workspace_name }), r.can_manage ? [" ", h("a", { class: "small", href: `#/w/${r.workspace_id}/settings/members`, text: "Manage" })] : null),
        h("td", {}, h("span", { class: "badge " + r.role, text: roleLabel(r.role) })), h("td", { class: "small", text: fmtTime(r.joined_at) })))))) :
      h("p", { class: "hint", "data-testid": "no-members", text: f.q || f.ws ? "Nobody matches these filters." : "No members to show." }));
    foot.replaceChildren(total > PAGE || f.page > 0 ? pager(total, f.page, rows.length, (p) => { f.page = p; load(); }, "members-pager") : "");
  };
  const reload = () => { f.page = 0; load(); };
  const q = h("input", { type: "search", class: "filterin", placeholder: "Search by name or email", maxlength: "100", "aria-label": "Search members", "data-testid": "members-search", oninput: debounce((ev) => { f.q = ev.target.value; reload(); }) });
  const wsel = h("select", { class: "pillsel", "aria-label": "Workspace", "data-testid": "members-workspace", onchange: (ev) => { f.ws = ev.target.value; reload(); } }, h("option", { value: "", text: "All workspaces" }), list.map((w) => h("option", { value: w.workspace_id, text: w.name })));
  fill(into, h("h1", { text: "Members" }), h("p", { class: "hint", text: "Owners and Admins see everyone in a workspace; Collaborators see the Owner, the Admins and themselves." }), h("div", { class: "filters" }, q, wsel), body, foot);
  await load();
}

