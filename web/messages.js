// Direct messages inside one workspace (see docs/supabase/contracts/MESSAGES_CONTRACT.md). Only the two people in a conversation can read it. Message text is plain text and is rendered as text.
import { messages, hub } from "./api.js";
import { h, explain, problem, loading, fmtDateTimeFull, roleLabel, isAdmin, personLabel } from "./ui.js";

const POLL_MS = 10000, THREAD_PAGE = 50;
let timers = [];
/** Stops the page's refresh timers; the router calls it whenever the address changes. */
export function leaveMessages() { for (const t of timers) clearInterval(t); timers = []; }
const every = (fn) => { timers.push(setInterval(() => { if (document.visibilityState === "visible") fn(); }, POLL_MS)); };
const who = (c) => c.other_name ? `${c.other_name} (${c.other_email})` : c.other_email;

/** The conversation list, a form to start a new one, and (when `conv` is given) that conversation. `changed()` refreshes the sidebar badge. */
export async function messagesPage(into, conv, changed) {
  leaveMessages();
  const listBox = h("div", { "data-testid": "conv-list" }), threadBox = h("div", { "data-testid": "thread-box" }), startBox = h("div");
  into.replaceChildren(h("h1", { text: "Messages" }), h("p", { class: "hint", text: "Private messages between two members of a workspace. Only the two of you can read a conversation, not even the workspace Owner. Collaborators can write to the Owner and the Admins." }),
    h("div", { class: "msglayout" }, h("div", { class: "msgside" }, startBox, listBox), threadBox));
  let convs = [];
  const drawList = () => listBox.replaceChildren(convs.length
    ? h("ul", { class: "plain" }, convs.map((c) => h("li", { class: "conv" + (c.conversation_id === conv ? " on" : ""), "data-testid": "conv", "data-unread": String(c.unread) },
        h("a", { href: `#/messages/${c.conversation_id}`, "data-testid": "conv-link" }, h("strong", { text: who(c) }), c.unread ? h("span", { class: "navbadge", "data-testid": "conv-unread", text: String(c.unread) }) : null),
        h("div", { class: "small", text: c.workspace_name + (c.workspace_archived ? " (archived)" : "") }),
        c.last_body ? h("div", { class: "small", "data-testid": "conv-preview", text: c.last_body }) : h("div", { class: "small", text: "No messages yet." }))))
    : h("p", { "data-testid": "no-convs", text: "No conversations yet. Start one above." }));
  const loadList = async () => { convs = await messages.list(); drawList(); };
  try { await loadList(); } catch (e) { listBox.replaceChildren(problem(explain(e))); }
  startForm(startBox);
  if (conv) await threadView(threadBox, conv, () => convs.find((c) => c.conversation_id === conv), async () => { await loadList(); changed(); });
  else threadBox.replaceChildren(h("p", { class: "hint", "data-testid": "thread-hint", text: "Choose a conversation, or start a new one." }));
  every(async () => { try { await loadList(); changed(); } catch (e) { /* the next tick tries again */ } });
}

/** A form to start a conversation: pick a workspace, then a person that workspace lets you write to. */
function startForm(box) {
  const ws = h("select", { id: "msg-ws", "data-testid": "start-workspace" }, h("option", { value: "", text: "Choose a workspace" }));
  const person = h("select", { id: "msg-person", "data-testid": "start-person", disabled: true }, h("option", { value: "", text: "Choose a person" }));
  const go = h("button", { type: "submit", "data-testid": "start-go", disabled: true, text: "Start" }), msg = h("div");
  const form = h("form", { class: "card", "data-testid": "start-form", onsubmit: async (ev) => {
    ev.preventDefault(); go.disabled = true; msg.replaceChildren();
    try { const id = await messages.start(ws.value, person.value); location.hash = `#/messages/${id}`; } catch (e) { msg.replaceChildren(problem(explain(e))); go.disabled = false; }
  } }, h("h2", { text: "New message" }), h("label", { for: "msg-ws", text: "Workspace" }), ws, h("label", { for: "msg-person", text: "To" }), person, go, msg);
  box.replaceChildren(form);
  hub.workspaces().then((list) => { for (const w of list.filter((x) => !x.archived_at)) ws.append(h("option", { value: w.workspace_id, text: w.name })); }).catch(() => {});
  ws.addEventListener("change", async () => {
    person.replaceChildren(h("option", { value: "", text: "Choose a person" })); person.disabled = true; go.disabled = true; msg.replaceChildren();
    if (!ws.value) return;
    try {
      const people = await hub.people(ws.value); const me = people.find((p) => p.is_me); const admin = me && isAdmin(me.role);
      for (const p of people.filter((x) => !x.is_me && (admin || isAdmin(x.role)))) person.append(h("option", { value: p.employee_id, text: `${personLabel(p)} · ${roleLabel(p.role)}` }));
      person.disabled = false;
      if (person.options.length === 1) msg.replaceChildren(h("p", { class: "hint", text: "There is nobody here you can write to yet." }));
    } catch (e) { msg.replaceChildren(problem(explain(e))); }
  });
  person.addEventListener("change", () => { go.disabled = !person.value; });
}

async function threadView(box, conv, current, refreshed) {
  const log = h("div", { class: "msglog", "data-testid": "thread", role: "log", "aria-live": "polite" }), status = h("div"), older = h("div");
  let rows = []; let moreOlder = false; let loaded = false;
  const head = h("h2", { "data-testid": "thread-title", text: "Conversation" });
  const text = h("textarea", { id: "msg-body", rows: "3", maxlength: "2000", required: true, "aria-label": "Message", "data-testid": "msg-body" });
  const send = h("button", { type: "submit", "data-testid": "msg-send", text: "Send" });
  const form = h("form", { onsubmit: async (ev) => {
    ev.preventDefault(); if (!text.value.trim()) return; send.disabled = true; status.replaceChildren();
    try { await messages.send(conv, text.value); text.value = ""; await load(true); await refreshed(); } catch (e) { status.replaceChildren(problem(explain(e))); }
    send.disabled = false;
  } }, text, send);
  const draw = () => {
    const c = current();
    head.textContent = c ? `${who(c)} · ${c.workspace_name}` : "Conversation";
    form.hidden = !!(c && c.workspace_archived);
    log.replaceChildren(...(rows.length ? [...rows].reverse().map((m) => h("div", { class: "msg" + (m.mine ? " mine" : ""), "data-testid": "message", "data-mine": String(m.mine) },
      h("div", { class: "msgbody", text: m.body }), h("div", { class: "small", text: fmtDateTimeFull(m.created_at, "UTC") + " UTC" }))) : [h("p", { "data-testid": "thread-empty", text: "No messages yet. Say hello." })]));
    older.replaceChildren(moreOlder ? h("button", { type: "button", "data-testid": "msg-older", text: "Load older", onclick: async (ev) => { ev.target.disabled = true; await loadOlder(); } }) : "");
  };
  async function load(scroll) {
    const page = await messages.thread(conv, THREAD_PAGE, null);
    const known = new Set(rows.map((r) => r.id)); const fresh = page.filter((r) => !known.has(r.id)); const first = !loaded;
    if (first) { rows = page; moreOlder = page.length === THREAD_PAGE; loaded = true; } else rows = fresh.concat(rows);
    draw(); if (scroll) log.scrollTop = log.scrollHeight;
    if (first || fresh.some((r) => !r.mine)) { try { await messages.markRead(conv); } catch (e) { /* unread counts catch up on the next list refresh */ } }
  }
  async function loadOlder() {
    try { const page = await messages.thread(conv, THREAD_PAGE, rows[rows.length - 1].seq); rows = rows.concat(page); moreOlder = page.length === THREAD_PAGE; draw(); } catch (e) { status.replaceChildren(problem(explain(e))); }
  }
  box.replaceChildren(loading("conversation"));
  try { await load(true); await refreshed(); } catch (e) { box.replaceChildren(problem(explain(e))); return; }
  box.replaceChildren(head, older, log, status, form); draw(); log.scrollTop = log.scrollHeight;
  every(async () => { try { await load(false); await refreshed(); } catch (e) { /* retried on the next tick */ } });
}
