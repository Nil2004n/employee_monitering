// Global search: workspaces, tasks and people the signed-in person may already see. The database applies the same visibility rules as the pages it links to.
import { search } from "./api.js";
import { h, explain, problem, loading, roleLabel, statusBadge } from "./ui.js";

const KINDS = [["workspace", "Workspaces"], ["task", "Tasks"], ["person", "People"]];
const LIMIT = 10;

/** `q` is the text from the address; the page keeps its own box so the search can be changed here too. */
export async function searchPage(into, q) {
  const results = h("div", { "data-testid": "search-results" });
  const input = h("input", { id: "page-search", type: "search", maxlength: "100", value: q, "aria-label": "Search text", "data-testid": "search-input" });
  const form = h("form", { class: "searchform", role: "search", onsubmit: (ev) => { ev.preventDefault(); location.hash = "#/search/" + encodeURIComponent(input.value.trim()); } },
    input, h("button", { type: "submit", "data-testid": "search-go", text: "Search" }));
  into.replaceChildren(h("h1", { text: "Search" }), form, results);
  const side = document.getElementById("gsearch"); if (side) side.value = q;
  const text = q.trim();
  if (!text) { results.replaceChildren(h("p", { class: "hint", "data-testid": "search-hint", text: "Search the workspaces, tasks and people you can see. Type at least 2 characters." })); return; }
  if (text.length < 2) { results.replaceChildren(h("p", { class: "hint", "data-testid": "search-hint", text: "Type at least 2 characters." })); return; }
  results.replaceChildren(loading("results"));
  let rows;
  try { rows = await search.all(text, LIMIT); } catch (e) { results.replaceChildren(problem(explain(e))); return; }
  if (!rows.length) { results.replaceChildren(h("p", { "data-testid": "search-empty", text: `Nothing found for "${text}".` })); return; }
  results.replaceChildren(h("p", { class: "hint", text: `Showing up to ${LIMIT} of each kind. Narrow the search to see others.` }),
    ...KINDS.map(([kind, label]) => {
      const list = rows.filter((r) => r.kind === kind);
      if (!list.length) return null;
      return h("section", { class: "card panel", "data-testid": "search-group", "data-kind": kind },
        h("h2", { text: `${label} (${list.length}${list.length === LIMIT ? "+" : ""})` }),
        h("ul", { class: "plain" }, list.map((r) => h("li", { "data-testid": "search-hit" },
          h("a", { href: link(r), text: r.title }),
          r.kind !== "workspace" ? h("span", { class: "small", text: ` in ${r.workspace_name}` }) : null,
          " ", badge(r)))));
    }));
}

const link = (r) => r.kind === "workspace" ? `#/w/${r.workspace_id}` : r.kind === "task" ? `#/w/${r.workspace_id}/t/${r.id}` : `#/w/${r.workspace_id}/people`;
function badge(r) {
  if (r.kind === "task") return statusBadge(r.detail);
  if (r.kind === "person") return h("span", { class: "badge " + r.detail, text: roleLabel(r.detail) });
  return r.detail === "archived" ? h("span", { class: "badge", text: "Archived" }) : h("span", { class: "badge " + r.detail, text: roleLabel(r.detail) });
}
