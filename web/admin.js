// Sign-up, email confirmation, workspace creation, invitations, and Settings (General, Members). Everything shown here is authorized by the database; the page only draws
// what the database returned (ws_my_permissions, ws_members, ws_invitations). Text is always inserted as text.
import { signUp, resendConfirmation, confirmSignup, hub, wsapi, session } from "./api.js";
import { config } from "./config.js";
import { h, UUID, explain, problem, note, loading, roleLabel, fmtDateTimeFull, nav, WS_ICONS, WS_COLORS, iconGlyph } from "./ui.js";

const EMAIL = /^[^@\s]+@[^@\s]+\.[^@\s]+$/;
const link = (href, text, testid) => h("a", { href, "data-testid": testid, text });
const msg = (text, testid) => h("p", { role: "status", class: "msg", "data-testid": testid, text });

// ---------------------------------------------------------------- sign-up and confirmation
export function signUpView() {
  const email = h("input", { id: "su-email", type: "email", autocomplete: "email", required: true, "data-testid": "su-email" });
  const pw = h("input", { id: "su-password", type: "password", autocomplete: "new-password", required: true, minlength: "8", "data-testid": "su-password" });
  const pw2 = h("input", { id: "su-password2", type: "password", autocomplete: "new-password", required: true, "data-testid": "su-password2" });
  const out = h("div"); const box = h("div");
  const pending = (addr) => box.replaceChildren(h("div", { class: "card narrow", "data-testid": "su-pending" },
    h("h1", { text: "Check your email" }),
    h("p", { text: `If ${addr} can be registered, a confirmation link has been sent to it. The link works once and expires in 24 hours. Until you confirm, you cannot sign in.` }),
    config.features && config.features.localMail ? h("p", { class: "hint", "data-testid": "su-local-mail" }, "Local build: nothing is sent. The message is in the local inbox: ", h("a", { href: `/dev/mail?to=${encodeURIComponent(addr)}`, target: "_blank", rel: "noopener", text: "open the local inbox" }), ".") : null,
    h("p", {}, h("button", { type: "button", "data-testid": "su-resend", text: "Send the link again", onclick: async () => {
      out.replaceChildren(); try { await resendConfirmation(addr); out.replaceChildren(msg("If that address is waiting for confirmation, a new link was sent.", "su-resent")); } catch (e) { out.replaceChildren(problem(e.status === 429 ? "Please wait a minute before asking again." : explain(e))); } } })),
    out, h("p", {}, link("#/", "Back to sign in", "su-to-signin"))));
  const form = h("form", { class: "card narrow", "data-testid": "su-form", onsubmit: async (ev) => {
    ev.preventDefault(); out.replaceChildren();
    const a = email.value.trim();
    if (!EMAIL.test(a)) return out.replaceChildren(problem("Enter a valid email address."));
    if (pw.value.length < 8) return out.replaceChildren(problem("The password must be at least 8 characters."));
    if (pw.value !== pw2.value) return out.replaceChildren(problem("The two passwords do not match."));
    try { const signedIn = await signUp(a, pw.value); pw.value = pw2.value = ""; if (signedIn) { const back = nav.returnTo; nav.returnTo = null; location.hash = back || "#/"; return; } pending(a); }
    catch (e) { out.replaceChildren(problem(e.status === 422 ? (e.message || "That password or address is not acceptable.") : e.status === 429 ? "Too many attempts. Try again in a minute." : explain(e))); } } },
    h("h1", { text: "Create an account" }),
    note("An account does not give access to any workspace. After you confirm your email you can create a workspace or accept an invitation."),
    h("label", { for: "su-email", text: "Email" }), email, h("label", { for: "su-password", text: "Password (at least 8 characters)" }), pw, h("label", { for: "su-password2", text: "Repeat the password" }), pw2,
    h("button", { type: "submit", "data-testid": "su-submit", text: "Create account" }), out, h("p", { class: "hint" }, "Already have an account? ", link("#/", "Sign in", "su-signin-link")));
  box.append(form); return box;
}

function failedNodes() {
  const email = h("input", { id: "cf-email", type: "email", required: true, "data-testid": "cf-email" }); const out = h("div");
  return [h("h1", { text: "This link cannot be used" }), h("p", { "data-testid": "confirm-failed", text: "The confirmation link is invalid, already used or has expired. Request a new one." }),
    h("form", { onsubmit: async (ev) => { ev.preventDefault(); out.replaceChildren(); try { await resendConfirmation(email.value.trim()); out.replaceChildren(msg("If that address is waiting for confirmation, a new link was sent.", "cf-resent")); } catch (er) { out.replaceChildren(problem(er.status === 429 ? "Please wait a minute before asking again." : explain(er))); } } },
      h("label", { for: "cf-email", text: "Your email address" }), email, h("button", { type: "submit", "data-testid": "cf-resend", text: "Send a new link" })), out, h("p", {}, link("#/", "Back to sign in"))];
}
/** The page for a failed or expired confirmation (also used when the Auth provider returns #error=... in the address). */
export function confirmFailedView() { return h("div", { class: "card narrow", "data-testid": "confirm" }, ...failedNodes()); }

export function confirmView(confirmToken, done) {
  const box = h("div", { class: "card narrow", "data-testid": "confirm" }, loading("confirmation"));
  (async () => {
    try { await confirmSignup(confirmToken); const back = nav.returnTo; nav.returnTo = null; location.replace(back || "#/"); box.replaceChildren(h("h1", { text: "Email confirmed" }), msg("You are signed in.", "confirm-ok")); done(); }
    catch (e) { box.replaceChildren(...failedNodes()); }
  })();
  return box;
}

// ---------------------------------------------------------------- empty state, creating a workspace, accepting an invitation
const slugify = (s) => s.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-+|-+$/g, "").slice(0, 40);

/** The four optional workspace fields (description, icon, colour, target date), for the create form and the settings page. */
function profileFields(v = {}, disabled = false) {
  const desc = h("textarea", { id: "p-desc", rows: "3", maxlength: "500", disabled, "data-testid": "p-desc", text: v.description || "" });
  const icon = h("select", { id: "p-icon", disabled, "data-testid": "p-icon" }, [h("option", { value: "", text: "No icon" }), ...Object.keys(WS_ICONS).map((k) => h("option", { value: k, text: iconGlyph(k) + " " + k, selected: v.icon === k }))]);
  const colors = { ...WS_COLORS }; if (v.color && !(v.color in colors)) colors[v.color] = v.color;
  const color = h("select", { id: "p-color", disabled, "data-testid": "p-color" }, Object.entries(colors).map(([k, l]) => h("option", { value: k, text: l, selected: (v.color || "") === k })));
  const date = h("input", { id: "p-date", type: "date", min: "2000-01-01", max: "2100-12-31", value: v.target_date || "", disabled, "data-testid": "p-date" });
  return { desc, icon, color, date, value: () => ({ description: desc.value.trim(), icon: icon.value, color: color.value, targetDate: date.value }),
    nodes: [h("label", { for: "p-desc", text: "Description (optional, plain text, up to 500 characters)" }), desc, h("label", { for: "p-icon", text: "Icon (optional)" }), icon,
      h("label", { for: "p-color", text: "Colour (optional)" }), color, h("label", { for: "p-date", text: "Target date (optional)" }), date] };
}

export function createWorkspaceView() {
  const name = h("input", { id: "ws-name", maxlength: "80", required: true, "data-testid": "ws-name" });
  const slug = h("input", { id: "ws-slug", maxlength: "40", required: true, pattern: "[a-z0-9][a-z0-9-]{1,38}[a-z0-9]", "data-testid": "ws-slug" });
  let edited = false; slug.addEventListener("input", () => { edited = true; }); name.addEventListener("input", () => { if (!edited) slug.value = slugify(name.value); });
  const out = h("div"); const prof = profileFields();
  return h("form", { class: "card narrow", "data-testid": "create-form", onsubmit: async (ev) => {
    ev.preventDefault(); out.replaceChildren();
    try { const id = await wsapi.create(name.value, slug.value.trim(), prof.value()); location.hash = `#/w/${id}/settings/members`; }
    catch (e) { out.replaceChildren(problem(e.status === 409 ? "That identifier is already taken. Choose another." : explain(e))); } } },
    h("h1", { text: "Create a workspace" }), note("You become its Owner. You can invite Admins and Collaborators afterwards. Monitoring access is a separate, explicit setting that you can grant yourself later."),
    h("label", { for: "ws-name", text: "Name" }), name, h("label", { for: "ws-slug", text: "Identifier (3 to 40 lowercase letters, digits or hyphens; also the workspace code for the desktop agent)" }), slug, ...prof.nodes,
    h("button", { type: "submit", "data-testid": "ws-create", text: "Create workspace" }), out, h("p", {}, link("#/", "Cancel")));
}

export function emptyState(joinBox) {
  return h("div", {}, h("div", { class: "card", "data-testid": "empty-state" }, h("h1", { text: "You are not in a workspace yet" }),
    h("p", { text: "You can create your own workspace, join one with a class code, or accept an invitation from someone who already has a workspace." }),
    h("p", {}, h("a", { href: "#/new", class: "button", "data-testid": "to-create", text: "Create a workspace" })),
    h("p", { class: "hint", "data-testid": "invite-hint", text: "To accept an invitation, open the invitation link you were sent while signed in with the address it was sent to. Signing up never adds you to an existing workspace." })), joinBox);
}

export function inviteView(inviteToken) {
  const box = h("div", { class: "card narrow", "data-testid": "invite" }, loading("invitation"));
  (async () => {
    try {
      const i = await wsapi.lookup(inviteToken);
      const out = h("div");
      box.replaceChildren(h("h1", { text: "Workspace invitation" }),
        h("p", {}, "You are invited to join ", h("strong", { "data-testid": "invite-ws", text: i.workspace_name }), " as ", h("strong", { "data-testid": "invite-role", text: roleLabel(i.role) }), "."),
        h("p", { class: "small", text: `For ${i.email}. Expires ${fmtDateTimeFull(i.expires_at, "UTC")} UTC. You are signed in as ${session.email}.` }),
        h("p", {}, h("button", { type: "button", "data-testid": "invite-accept", text: "Accept invitation", onclick: async (ev) => { ev.target.disabled = true; try { const w = await wsapi.accept(inviteToken); location.hash = `#/w/${w}`; } catch (e) { ev.target.disabled = false; out.replaceChildren(problem(explain(e))); } } }),
          " ", link("#/", "Not now")), out);
    } catch (e) {
      box.replaceChildren(h("h1", { text: "This invitation cannot be used" }), h("p", { "data-testid": "invite-invalid", text: `It may be expired, revoked, already used, or meant for another account. You are signed in as ${session.email}; invitations only work for the address they were sent to, with a confirmed email.` }), h("p", {}, link("#/", "Back to your workspaces")));
    }
  })();
  return box;
}

// ---------------------------------------------------------------- Settings: General and Members
export async function settingsPage(ws, section, into) {
  if (!UUID.test(ws)) { into.replaceChildren(problem("That workspace link is not valid.")); return; }
  const perms = await wsapi.permissions(ws);
  const nav = h("nav", { class: "tabs sub", "aria-label": "Settings sections" },
    h("a", { href: `#/w/${ws}/settings`, class: section === "general" ? "on" : "", "data-testid": "settings-general", text: "General" }),
    perms.can_manage_members ? h("a", { href: `#/w/${ws}/settings/members`, class: section === "members" ? "on" : "", "data-testid": "settings-members", text: "Members" }) : null);
  const body = h("div");
  into.replaceChildren(h("h1", { text: "Workspace settings" }), h("p", { class: "small", "data-testid": "my-role", "data-role": perms.role, text: `Your role: ${roleLabel(perms.role)}` }), nav, body);
  if (section === "members") {
    if (!perms.can_manage_members) body.replaceChildren(problem("Only the Owner and Admins can manage members."));
    else await membersSection(ws, perms, body, () => settingsPage(ws, section, into));
  } else await generalSection(ws, perms, body);
}

async function generalSection(ws, perms, body) {
  const s = await wsapi.settings(ws); const out = h("div");
  const name = h("input", { id: "g-name", maxlength: "80", value: s.name, disabled: !s.can_edit, "data-testid": "g-name" });
  const tz = h("input", { id: "g-tz", maxlength: "64", value: s.timezone, disabled: !s.can_edit, list: "tzlist", "data-testid": "g-tz" });
  const prof = profileFields(s, !s.can_edit);
  const zones = h("datalist", { id: "tzlist" }, ["UTC", "Europe/Berlin", "Europe/London", "America/New_York", "America/Los_Angeles", "Asia/Kolkata", "Asia/Tokyo", "Australia/Sydney"].map((z) => h("option", { value: z })));
  body.replaceChildren(h("form", { class: "card", "data-testid": "general-form", onsubmit: async (ev) => {
      ev.preventDefault(); out.replaceChildren();
      try { await wsapi.settingsUpdate(ws, name.value, tz.value.trim()); await wsapi.profileUpdate(ws, prof.value()); out.replaceChildren(msg("Saved.", "g-saved")); } catch (e) { out.replaceChildren(problem(explain(e))); } } },
    h("h2", { text: "General" }), h("label", { for: "g-name", text: "Workspace name" }), name, h("label", { for: "g-tz", text: "Timezone (days in timesheets are days in this zone)" }), tz, zones, ...prof.nodes,
    h("p", { class: "small" }, "Identifier (agent clock-in code): ", h("code", { "data-testid": "g-identifier", text: s.identifier })),
    s.can_edit ? h("button", { type: "submit", "data-testid": "g-save", text: "Save" }) : note("Only the Owner and Admins can change these settings."), out));
  if (perms.can_manage_members) body.append(await codePanel(ws));
  if (s.is_owner) body.append(lifecyclePanel(ws, s));
  else if (s.archived_at) body.append(note("This workspace is archived: it is read-only. Only the Owner can restore it.", "g-archived"));
}

/** Archive and delete, for the Owner only. Archiving makes the workspace read-only and can be undone; deleting hides it everywhere and can be undone for 30 days. */
function lifecyclePanel(ws, s) {
  const out = h("div"); const archived = !!s.archived_at;
  const run = (fn, after) => async () => { out.replaceChildren(); try { await fn(); after(); } catch (e) { out.replaceChildren(problem(explain(e))); } };
  const box = h("section", { class: "card danger", "data-testid": "lifecycle" }, h("h2", { text: archived ? "This workspace is archived" : "Archive or delete this workspace" }));
  if (!archived) {
    const confirmBtn = h("button", { type: "button", hidden: true, "data-testid": "archive-confirm", text: "Yes, archive it", onclick: run(() => wsapi.archive(ws), () => location.reload()) });
    box.append(note("Archiving makes the workspace read-only for everyone: nothing new can be published, submitted, reviewed, moved on the board, announced or invited, and nobody can join. Everything already there stays readable. You can restore it at any time."),
      h("button", { type: "button", "data-testid": "archive", text: "Archive this workspace", onclick: (ev) => { confirmBtn.hidden = false; ev.target.hidden = true; } }), confirmBtn);
  } else {
    const typed = h("input", { id: "del-confirm", autocomplete: "off", "data-testid": "delete-confirm-text", placeholder: s.identifier });
    box.append(note("The workspace is read-only. Restore it to work in it again, or delete it."),
      h("button", { type: "button", "data-testid": "unarchive", text: "Restore this workspace", onclick: run(() => wsapi.unarchive(ws), () => location.reload()) }),
      h("h3", { text: "Delete" }), note(`Deleting hides the workspace, its tasks and its records from everyone. It is not erased: you can restore it for 30 days from your workspace list. Type the identifier (${s.identifier}) to confirm.`),
      h("label", { for: "del-confirm", text: "Identifier" }), typed,
      h("button", { type: "button", "data-testid": "delete", text: "Delete this workspace", onclick: run(() => wsapi.remove(ws, typed.value), () => { location.hash = "#/"; }) }));
  }
  box.append(out);
  return box;
}

// ---- class code (moved here from People): owners and Admins
async function codePanel(id) { const box = h("section", { class: "card", "data-testid": "code-panel" }); await codePanelInto(id, box); return box; }
async function codePanelInto(id, box) {
  const info = (await hub.joinInfo(id))[0]; const status = h("div");
  const act = (fn) => async () => { status.replaceChildren(); try { await fn(); await codePanelInto(id, box); } catch (e) { status.replaceChildren(problem(explain(e))); } };
  box.replaceChildren(h("h2", { text: "Class code" }),
    h("p", { class: "hint", text: "Anyone with the code who has an account can join as a Collaborator (a new account gets an employee record in this workspace's organisation). A code never gives Admin, Owner or monitoring rights. A person who already belongs to another organisation cannot use it. Turn it off or reset it at any time; resetting stops the old code at once." }),
    info ? h("p", {}, "Code: ", h("code", { "data-testid": "class-code", text: info.code }), " ", h("span", { class: "badge " + (info.enabled ? "ok" : ""), "data-testid": "code-state", text: info.enabled ? "On" : "Off" })) : h("p", { "data-testid": "no-code", text: "No class code yet." }),
    h("p", { class: "actions" }, info && info.enabled ? h("button", { type: "button", "data-testid": "code-off", text: "Turn off", onclick: act(() => hub.joinSet(id, false)) }) : h("button", { type: "button", "data-testid": "code-on", text: "Turn on", onclick: act(() => hub.joinSet(id, true)) }),
      info ? h("button", { type: "button", "data-testid": "code-reset", text: "Reset code", onclick: act(() => hub.joinSet(id, info.enabled, true)) }) : null), status);
}

let lastNotice = null;   // a one-time confirmation shown on the next render
let lastLink = null;   // the link just created or re-issued: shown once, on the next render, and never stored anywhere
async function membersSection(ws, perms, body, reload) {
  const status = h("div"); const linkBox = h("div", { "data-testid": "invite-link-box" });
  const rerender = () => membersSection(ws, perms, body, reload);   // keep the page-reload callback across re-renders (the ownership transfer needs it)
  const act = (fn, after) => async () => { status.replaceChildren(); try { await fn(); await rerender(); } catch (e) { status.replaceChildren(problem(explain(e))); } };
  const [members, invitations, settings] = await Promise.all([wsapi.members(ws), wsapi.invitations(ws), wsapi.settings(ws)]);
  const showLink = (r, what) => linkBox.replaceChildren(h("div", { class: "card", "data-testid": "invite-created" }, h("h3", { text: what }),
    h("p", { class: "small", "data-testid": "invite-for", text: `${r.email} as ${roleLabel(r.role)}. The link works once, only for that address once confirmed, and expires ${fmtDateTimeFull(r.expires_at, "UTC")} UTC.` }),
    h("p", {}, h("code", { "data-testid": "invite-url", text: `${location.origin}/#/invite/${r.token}` })),
    note("Nothing has been emailed. The link is shown only now. If you lose it, use Resend: that makes a new link and ends this one.", "invite-note")));
  if (lastLink) { showLink(lastLink.r, lastLink.what); lastLink = null; }
  if (lastNotice) { status.replaceChildren(msg(lastNotice, "tr-done")); lastNotice = null; }
  const rows = members.map((m) => h("tr", { "data-testid": "member", "data-role": m.role, "data-email": m.email },
    h("td", { text: m.email + (m.is_me ? " (you)" : "") }),
    h("td", {}, h("span", { class: "badge " + m.role, "data-testid": "member-role", text: roleLabel(m.role) })),
    h("td", {}, m.role === "employee" ? h("span", { class: "small", text: "n/a" }) : perms.can_grant_monitoring
      ? h("button", { type: "button", "data-testid": "monitoring-toggle", "aria-pressed": String(m.monitoring), text: m.monitoring ? "Granted: withdraw" : "Not granted: grant", onclick: act(() => wsapi.setMonitoring(ws, m.employee_id, !m.monitoring)) })
      : h("span", { "data-testid": "monitoring-state", text: m.monitoring ? "Granted" : "Not granted" })),
    h("td", { class: "actions" },
      m.can_set_role && m.role === "employee" ? h("button", { type: "button", "data-testid": "make-admin", text: "Make Admin", onclick: act(() => hub.setRole(ws, m.employee_id, "manager")) }) : null,
      m.can_set_role && m.role === "manager" ? h("button", { type: "button", "data-testid": "make-collaborator", text: "Make Collaborator", onclick: act(() => hub.setRole(ws, m.employee_id, "employee")) }) : null,
      m.can_remove ? h("button", { type: "button", "data-testid": m.is_me ? "leave" : "remove", text: m.is_me ? "Leave workspace" : "Remove", onclick: act(async () => { if (!confirm(m.is_me ? "Leave this workspace?" : `Remove ${m.email} from this workspace?`)) throw new Error("cancelled"); await hub.removeMember(ws, m.employee_id); if (m.is_me) location.hash = "#/"; }) }) : null,
      h("a", { href: `#/w/${ws}/p/${m.employee_id}`, "data-testid": "member-profile", text: "Work profile" }))));
  const roleSel = h("select", { id: "iv-role", "data-testid": "iv-role" }, [h("option", { value: "employee", text: "Collaborator" }), ...(perms.can_invite_admin ? [h("option", { value: "manager", text: "Admin" })] : [])]);
  const iemail = h("input", { id: "iv-email", type: "email", required: true, autocomplete: "off", "data-testid": "iv-email" });
  const invForm = h("form", { class: "card", "data-testid": "invite-form", onsubmit: async (ev) => {
    ev.preventDefault(); status.replaceChildren(); linkBox.replaceChildren();
    try { lastLink = { r: await wsapi.invite(ws, iemail.value, roleSel.value), what: "Invitation created. Copy and send this link." }; await rerender(); }
    catch (e) { status.replaceChildren(problem(explain(e))); } } },
    h("h2", { text: "Invite someone" }), note(perms.can_invite_admin ? "As Owner you can invite Admins and Collaborators." : "As an Admin you can invite Collaborators."),
    h("label", { for: "iv-email", text: "Email address" }), iemail, h("label", { for: "iv-role", text: "Role" }), roleSel, h("button", { type: "submit", "data-testid": "iv-submit", text: "Create invitation" }));
  const invRows = invitations.map((i) => h("tr", { "data-testid": "invitation", "data-state": i.state, "data-email": i.email },
    h("td", { text: i.email }), h("td", {}, h("span", { class: "badge " + i.role, text: roleLabel(i.role) })), h("td", { text: i.state === "expired" ? "Expired" : "Pending" }),
    h("td", { text: i.invited_by_email }), h("td", { text: fmtDateTimeFull(i.expires_at, settings.timezone) }),
    h("td", { class: "actions" }, i.can_manage ? [
      h("button", { type: "button", "data-testid": "inv-resend", text: "Resend", onclick: async () => { status.replaceChildren(); try { lastLink = { r: await wsapi.resend(i.id), what: "New link created. Copy and send this link." }; await rerender(); } catch (e) { status.replaceChildren(problem(explain(e))); } } }),
      h("button", { type: "button", "data-testid": "inv-revoke", text: "Revoke", onclick: act(() => wsapi.revoke(i.id)) })] : h("span", { class: "small", text: "Owner only" }))));
  const parts = [h("section", { "data-testid": "members-section" }, h("h2", { text: "Members" }),
      note("Roles are per workspace. Admins can invite and remove Collaborators; only the Owner appoints Admins or changes roles. Monitoring access is a separate setting that only the Owner grants: being Owner or Admin does not by itself allow reading screenshots, telemetry, ratings or other people's sessions."),
      status, h("div", { class: "scroll" }, h("table", { "data-testid": "members" }, h("thead", {}, h("tr", {}, ["Person", "Role", "Monitoring access", "Actions"].map((x) => h("th", { scope: "col", text: x })))), h("tbody", {}, rows)))),
    invForm, linkBox,
    h("section", { "data-testid": "invitations-section" }, h("h2", { text: "Pending invitations" }), invitations.length ? h("div", { class: "scroll" }, h("table", { "data-testid": "invitations" }, h("thead", {}, h("tr", {}, ["Email", "Role", "State", "Invited by", "Expires", "Actions"].map((x) => h("th", { scope: "col", text: x })))), h("tbody", {}, invRows))) : h("p", { "data-testid": "no-invitations", text: "No pending invitations." }))];
  if (perms.can_transfer_ownership) parts.push(transferSection(ws, settings, members, status, reload));
  body.replaceChildren(...parts);
}

function transferSection(ws, settings, members, status, rerender) {   // rerender = reload the whole Settings page (the caller's own role changes)
  const eligible = members.filter((m) => m.can_receive_ownership);
  const target = h("select", { id: "tr-to", "data-testid": "tr-to" }, eligible.map((m) => h("option", { value: m.employee_id, text: `${m.email} (${roleLabel(m.role)})` })));
  const typed = h("input", { id: "tr-confirm", autocomplete: "off", "data-testid": "tr-confirm" });
  const go = h("button", { type: "submit", disabled: true, "data-testid": "tr-go", text: "Transfer ownership" });
  typed.addEventListener("input", () => { go.disabled = typed.value !== settings.identifier || !eligible.length; });
  return h("form", { class: "card danger", "data-testid": "transfer-form", onsubmit: async (ev) => {
    ev.preventDefault(); status.replaceChildren();
    if (!confirm("Transfer ownership? You become an Admin and lose Owner-only powers.")) return;
    try { await wsapi.transfer(ws, target.value, typed.value); lastNotice = "Ownership transferred. You are now an Admin."; await rerender(); } catch (e) { status.replaceChildren(problem(explain(e))); } } },
    h("h2", { text: "Transfer ownership" }), note("There is exactly one Owner. The new Owner can be any current member; you become an Admin. This takes effect immediately and cannot be undone by you."),
    eligible.length ? [h("label", { for: "tr-to", text: "New Owner" }), target, h("label", { for: "tr-confirm", text: `Type the workspace identifier (${settings.identifier}) to confirm` }), typed, go] : note("There is no other member to transfer to. Invite someone first."));
}
