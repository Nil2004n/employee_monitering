// Phase 3d: the private work profile and the opt-in portfolio. Private by default; "public" is a separate, previewed, explicitly published projection.
import { mon, profile, portfolio, pub } from "./api.js";
import { h, UUID, explain, problem, note, loading, fmtDateTimeFull, fmtDay, localDay, safeLink } from "./ui.js";

const STATE = { assigned: "Assigned", submitted: "Submitted", changes_requested: "Changes requested", accepted: "Accepted by a manager" };

/** What an anonymous visitor would see, field by field: used for the owner's preview AND the public pages, so the preview cannot differ from the real thing. */
export function publicCard(e, { link = false } = {}) {
  const body = h("article", { class: "card", "data-testid": "public-entry", "data-id": e.id },
    h("h2", {}, link ? h("a", { href: `#/p/${e.id}`, "data-testid": "public-title", text: e.title }) : h("span", { "data-testid": "public-title", text: e.title })),
    h("p", { class: "small", text: `by ${e.display_name || "(no public name chosen yet)"}` }),
    h("p", {}, h("strong", { text: "Contribution (written by the employee): " }), h("span", { "data-testid": "public-contribution", text: e.contribution })),
    h("p", { class: "msg", "data-testid": "public-summary", text: e.summary }),
    e.public_link ? h("p", {}, "Link: ", safeLink(e.public_link)) : null,
    h("p", { class: "small", "data-testid": "public-marker", text: e.accepted_by_manager ? "Accepted by a workspace manager: derived from a recorded review, not written by the employee. This is not a code or Git verification." : "No manager acceptance is recorded for this entry." }),
    e.published_at ? h("p", { class: "small", text: `Published ${fmtDay(e.published_at.slice(0, 10))}` }) : null);
  return body;
}

export async function profilePage(ws, emp, into) {
  if (!UUID.test(emp)) { into.replaceChildren(problem("That link is not valid.")); return; }
  into.replaceChildren(loading("profile"));
  const ctx = await mon.context(ws); const tz = ctx.timezone; const own = ctx.my_employee_id === emp;
  let rows = await profile.history(ws, emp, { limit: 25 }); const histBox = h("section", { "data-testid": "history" });
  const drawHist = () => histBox.replaceChildren(h("h2", { text: "Reviewed work" }), note("Tasks assigned to this person in this workspace and what a manager decided. \"Accepted\" means a workspace manager accepted a submission. It is not a Git or code verification, and feedback text stays in the task."),
    rows.length ? h("div", { class: "scroll" }, h("table", { "data-testid": "history-table" }, h("thead", {}, h("tr", {}, ["Task", "State", "Revisions", "Accepted"].map((x) => h("th", { scope: "col", text: x })))),
      h("tbody", {}, rows.map((r) => h("tr", { "data-testid": "history-row", "data-state": r.state }, h("td", {}, h("a", { href: `#/w/${ws}/t/${r.task_id}`, text: r.title })), h("td", { text: STATE[r.state] || r.state }), h("td", { text: String(r.revision_count) }), h("td", { text: r.accepted_at ? fmtDateTimeFull(r.accepted_at, tz) : "not accepted" })))))) : h("p", { "data-testid": "history-empty", text: "No tasks in this workspace yet." }),
    rows.length === 25 ? h("button", { type: "button", "data-testid": "history-older", text: "Load older", onclick: async (ev) => { ev.target.disabled = true; rows = rows.concat(await profile.history(ws, emp, { limit: 25, before: rows[rows.length - 1].created_at })); drawHist(); } }) : null);
  drawHist();
  const parts = [h("p", { class: "crumbs" }, h("a", { href: `#/w/${ws}/time`, text: "Sessions & timesheets" }), " › Profile"), h("h1", { "data-testid": "profile-title", text: own ? "Your profile" : "Profile" }),
    note(own ? "This page is private to you and the managers of this workspace. Nothing here is public unless you publish a portfolio entry below." : "Private profile, visible to you as a manager of this workspace for its current members. Portfolio entries belong to the employee and are not shown here."), histBox];
  if (own) parts.push(await portfolioSection(ws, rows));
  into.replaceChildren(...parts);
}

async function portfolioSection(ws, history) {
  const box = h("section", { "data-testid": "portfolio" }, h("h2", { text: "Portfolio (opt-in)" }));
  const list = h("div"), form = h("div"), status = h("div"); let editing = null;
  const load = async () => {
    const d = await portfolio.mine(ws, { limit: 25 });
    list.replaceChildren(...(d.entries.length ? d.entries.map((e) => entryRow(e, d.publishing_enabled)) : [h("p", { "data-testid": "no-entries", text: "No portfolio entries yet. Everything you draft stays private until you publish it." })]));
    box.querySelector('[data-testid="publish-switch"]')?.remove();
    if (!d.publishing_enabled) box.insertBefore(h("p", { class: "problem soft", "data-testid": "publish-switch", text: "Publishing is switched off on this project. You can draft and preview entries, but nothing can be made public until the owner approves publication and takedown rules." }), list);
  };
  const entryRow = (e, enabled) => {
    const pub_ = e.status === "published";
    return h("div", { class: "entry", "data-testid": "entry", "data-status": e.status },
      h("p", {}, h("span", { class: "badge " + (pub_ ? "ok" : ""), "data-testid": "entry-status", text: pub_ ? "Published" : "Draft (private)" })),
      h("p", { class: "small", text: pub_ ? "Public preview: this is exactly what an anonymous visitor sees." : "Public preview: this is exactly what would become public if you publish." }), publicCard(e.preview),
      e.blockers.length ? h("p", { class: "problem soft", text: e.blockers.join("; ") }) : null,
      h("p", { class: "actions" }, h("button", { type: "button", "data-testid": "edit-entry", text: pub_ ? "Edit (unpublishes it)" : "Edit", onclick: () => edit(e) }),
        pub_ ? h("button", { type: "button", "data-testid": "unpublish", text: "Unpublish", onclick: async () => act(() => portfolio.unpublish(e.preview.id)) })
             : h("button", { type: "button", "data-testid": "publish", disabled: !enabled || e.blockers.length > 0, text: "Publish", onclick: async () => act(() => portfolio.publish(e.preview.id)) })));
  };
  const act = async (fn) => { status.replaceChildren(); try { await fn(); await load(); } catch (e) { status.replaceChildren(problem(e.status === 409 ? "Publishing is switched off on this project." : explain(e))); } };
  const edit = (e) => { editing = e; drawForm(); form.scrollIntoView?.(); };
  const drawForm = () => {
    const e = editing && editing.preview; const v = (k) => (e && e[k]) || "";
    const f = { name: h("input", { id: "p-name", maxlength: "60", value: v("display_name"), "data-testid": "pf-name" }), title: h("input", { id: "p-title", maxlength: "100", required: true, value: v("title"), "data-testid": "pf-title" }),
      contribution: h("textarea", { id: "p-contrib", rows: "2", maxlength: "500", required: true, "data-testid": "pf-contribution" }), summary: h("textarea", { id: "p-sum", rows: "4", maxlength: "1000", required: true, "data-testid": "pf-summary" }),
      link: h("input", { id: "p-link", type: "url", maxlength: "258", value: v("public_link"), placeholder: "https://", "data-testid": "pf-link" }),
      task: h("select", { id: "p-task", "data-testid": "pf-task" }, [h("option", { value: "", text: "None" }), ...history.map((t) => h("option", { value: t.task_id, text: `${t.title} (${STATE[t.state] || t.state})` }))]) };
    f.contribution.value = v("contribution"); f.summary.value = v("summary"); if (editing && editing.task_id) f.task.value = editing.task_id;
    form.replaceChildren(h("form", { class: "card", "data-testid": "portfolio-form", onsubmit: async (ev) => {
      ev.preventDefault(); status.replaceChildren();
      const link = f.link.value.trim(); if (link && !/^https:\/\/\S{3,250}$/.test(link)) return status.replaceChildren(problem("The public link must start with https:// and contain no spaces."));
      try { await portfolio.save(ws, editing && editing.preview.id, { task: f.task.value || null, displayName: f.name.value, title: f.title.value, contribution: f.contribution.value, summary: f.summary.value, link }); editing = null; drawForm(); await load(); status.replaceChildren(h("p", { role: "status", "data-testid": "saved", text: "Saved as a private draft. Check the preview below before you publish." })); }
      catch (err) { status.replaceChildren(problem(explain(err))); } } },
      h("h3", { text: editing ? "Edit entry" : "New entry" }), note("Only what you see in the preview becomes public. Do not publish employer or client material without their permission; nothing is copied from your tasks automatically. Editing a published entry unpublishes it."),
      h("label", { for: "p-name", text: "Name to show publicly (not your email)" }), f.name, h("label", { for: "p-title", text: "Title" }), f.title, h("label", { for: "p-contrib", text: "Your contribution" }), f.contribution,
      h("label", { for: "p-sum", text: "Short summary" }), f.summary, h("label", { for: "p-link", text: "Public link (https, optional)" }), f.link,
      h("label", { for: "p-task", text: "Related reviewed task (optional; only lets the entry show \"accepted by a manager\" if a manager accepted it; the task itself stays private)" }), f.task,
      h("button", { type: "submit", "data-testid": "save-entry", text: "Save draft" }), editing ? h("button", { type: "button", class: "link", text: "Cancel", onclick: () => { editing = null; drawForm(); } }) : null));
  };
  box.append(note("Portfolio entries are written by you. They are private drafts until you explicitly publish them, and you can unpublish them at any time."), status, list, form);
  drawForm(); await load(); return box;
}

// ---- public pages: no sign-in, only the two public functions
export async function publicView(parts, into) {
  into.replaceChildren(loading("portfolio"));
  try {
    if (parts[1] && UUID.test(parts[1])) {
      const e = await pub.entry(parts[1]);
      into.replaceChildren(h("p", { class: "crumbs" }, h("a", { href: "#/p", text: "Public portfolio" })), e ? publicCard(e) : h("p", { "data-testid": "public-missing", text: "This entry is not available." }));
      return;
    }
    let items = await pub.list({ limit: 24 }); const list = h("div");
    const draw = () => list.replaceChildren(...(items.length ? items.map((e) => publicCard(e, { link: true })) : [h("p", { "data-testid": "public-empty", text: "Nothing has been published." })]));
    draw();
    into.replaceChildren(h("h1", { "data-testid": "public-heading", text: "Public portfolio" }), note("Entries written and published by employees of their own choice. Only the fields shown here are public. \"Accepted by a workspace manager\" comes from a recorded review. Local demo: public publishing is switched off in any hosted configuration until it is separately approved."), list,
      items.length === 24 ? h("button", { type: "button", "data-testid": "public-older", text: "Load more", onclick: async (ev) => { ev.target.disabled = true; items = items.concat(await pub.list({ limit: 24, before: items[items.length - 1].published_at })); draw(); } }) : null);
  } catch (e) { into.replaceChildren(problem("The public portfolio could not be loaded.")); }
}
