import { config } from "./config.js";

// The session (access token, refresh token, expiry, user) lives in this TAB's sessionStorage: a reload keeps you signed in, closing the tab ends the session, and another tab or browser
// session starts signed out. It is renewed with the Auth refresh token shortly before the access token expires. The app's CSP (script-src 'self', no inline script) and its
// text-only rendering are what protect it from script injection; passwords are never stored.
const STORE = "keyring.session";
let token = null, refreshToken = null, expiresAt = 0, lifeSec = 3600, currentUser = null, refreshing = null;
const nowSec = () => Math.floor(Date.now() / 1000);
// Renew this long before expiry: 30 s, or a quarter of a very short lifetime (so tests with 8-second tokens behave like real use).
const margin = () => Math.min(30, Math.floor(lifeSec / 4));
const persist = () => { try { sessionStorage.setItem(STORE, JSON.stringify({ a: token, r: refreshToken, e: expiresAt, l: lifeSec, u: currentUser })); } catch { /* storage unavailable: the session then lasts until reload */ } };
function drop() { token = refreshToken = null; expiresAt = 0; currentUser = null; try { sessionStorage.removeItem(STORE); } catch { /* nothing to clear */ } }
/** Takes the Auth provider's session answer ({access_token, refresh_token, expires_in|expires_at, user}). */
function take(data) {
  token = data.access_token; refreshToken = data.refresh_token || null;
  expiresAt = Number(data.expires_at) || (data.expires_in ? nowSec() + Number(data.expires_in) : 0); currentUser = data.user || currentUser;
  if (Number(data.expires_in) > 0) lifeSec = Number(data.expires_in); else if (expiresAt) lifeSec = Math.max(1, expiresAt - nowSec());
  persist();
}

// SQLSTATEs the app treats as "someone else got there first / not in that state" (HTTP 409), as the local gateway does. PostgREST's own HTTP status for
// 40001 and 55000 can differ between versions, and the app's messages and retry behaviour must not depend on that.
const CONFLICT_CODES = new Set(["23505", "40001", "55000"]);
export class ApiError extends Error {
  constructor(status, message, code) { super(message); this.status = CONFLICT_CODES.has(code) && status !== 401 && status !== 403 ? 409 : status; this.code = code; }
}

async function request(path, { method = "GET", body, keepSession = false, noAuth = false, retried = false } = {}) {
  // Renew the access token shortly before it expires, so a person who keeps working never sees an interruption.
  if (token && !noAuth && !keepSession && refreshToken && expiresAt && expiresAt - nowSec() < margin()) await refresh();
  // The publishable key identifies the PROJECT and goes in `apikey` only. It is never a user's bearer token: `Authorization` is sent only with a signed-in user's access token.
  const headers = { apikey: config.anonKey, "Content-Type": "application/json" };
  if (token && !noAuth) headers.Authorization = "Bearer " + token;
  let res;
  try {
    res = await fetch(config.apiUrl + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  } catch (e) {
    throw new ApiError(0, "Cannot reach the service.");
  }
  const text = await res.text();
  let data = null;
  try { data = text ? JSON.parse(text) : null; } catch (e) { data = null; }
  if (!res.ok) {
    // A 401 while signed in means the access token is no longer valid: renew it once and retry; if that fails the session is over (keep nothing, ask for a new sign-in).
    if (res.status === 401 && token && !keepSession && !noAuth) {
      if (!retried && refreshToken && await refresh()) return request(path, { method, body, retried: true });
      drop(); window.dispatchEvent(new Event("keyring:session-expired"));
    }
    // Auth (GoTrue) reports a machine code in `error_code` (its `code` is the HTTP status); PostgREST reports the SQLSTATE in `code`.
    throw new ApiError(res.status, (data && (data.message || data.msg || data.error_description)) || "Request failed.", data && (data.error_code || data.code));
  }
  return data;
}

export const session = {
  get signedIn() { return token !== null; },
  get email() { return currentUser ? currentUser.email : null; },
};

export async function signIn(email, password) {
  take(await request("/auth/v1/token?grant_type=password", { method: "POST", body: { email, password } }));
}

/** One renewal at a time. Returns true when a fresh session was obtained; on any failure the stored session is dropped by the caller. */
function refresh() {
  if (!refreshToken) return Promise.resolve(false);
  if (!refreshing) refreshing = request("/auth/v1/token?grant_type=refresh_token", { method: "POST", body: { refresh_token: refreshToken }, keepSession: true, noAuth: true })
    .then((data) => { take(data); return true; }).catch(() => false).finally(() => { refreshing = null; });
  return refreshing;
}

/** At page load: pick up this tab's stored session (renewing it if it has expired). Returns true if someone is signed in. A damaged or stale entry is discarded. */
export async function restoreSession() {
  let s = null; try { s = JSON.parse(sessionStorage.getItem(STORE) || "null"); } catch { s = null; }
  if (!s || typeof s.a !== "string" || !s.a || !s.u || typeof s.u.email !== "string") { drop(); return false; }
  token = s.a; refreshToken = typeof s.r === "string" ? s.r : null; expiresAt = Number(s.e) || 0; lifeSec = Number(s.l) > 0 ? Number(s.l) : 3600; currentUser = s.u;
  if (expiresAt && expiresAt - nowSec() < margin() && !(await refresh())) { drop(); return false; }
  return true;
}

/** Ends this tab's session: revokes only THIS session at the provider (best effort) and forgets it. Other devices and tabs stay signed in. */
export function signOut() {
  const t = token; drop();
  if (t) fetch(config.apiUrl + "/auth/v1/logout?scope=local", { method: "POST", headers: { apikey: config.anonKey, Authorization: "Bearer " + t } }).catch(() => {});
}

/** A confirmation link from the Auth provider returns to the page with the session in the URL fragment (#access_token=...). Take it, check it with the provider, keep it in memory only. */
export async function adoptSession(accessToken, refresh_token, expiresIn) {
  const saved = { token, refreshToken, expiresAt, currentUser }; token = accessToken;
  try { const user = await request("/auth/v1/user", { keepSession: true }); take({ access_token: accessToken, refresh_token, expires_in: expiresIn, user }); }
  catch (e) { ({ token, refreshToken, expiresAt, currentUser } = saved); throw e; }
}

// Sign-up and email confirmation (the Auth provider owns passwords; this page never stores one). Real requests: see DevTools -> Network.
/** Creates the account. If the project does not require email confirmation, the Auth provider answers with a session: the person is signed in at once (returns true). Otherwise the
 *  account waits for the emailed link (returns false). Nothing else about the account is assumed. */
export async function signUp(email, password) {
  const data = await request("/auth/v1/signup", { method: "POST", body: { email, password } });
  if (data && data.access_token && data.user) { take(data); return true; }
  return false;
}
export const resendConfirmation = (email) => request("/auth/v1/resend", { method: "POST", body: { type: "signup", email } });
export async function confirmSignup(confirmToken) {
  const data = await request("/auth/v1/verify", { method: "POST", body: { type: "signup", token: confirmToken } });
  take(data);
}

const rpc = (name, args) => request("/rest/v1/rpc/" + name, { method: "POST", body: args || {} });

// Every call below is authorized by the database. The UI only decides what to draw.
export const dash = {
  overview: (months = 6) => rpc("dash_overview", { p_months: months }),
};
export const taskAll = {
  list: (o = {}) => rpc("task_list_all", { p_scope: o.scope || "assigned", p_workspace: o.workspace || null, p_status: o.status || null, p_search: o.search || null, p_sort: o.sort || "deadline", p_limit: o.limit || 25, p_offset: o.offset || 0 }),
};
export const peopleAll = {
  list: (o = {}) => rpc("people_all", { p_search: o.search || null, p_workspace: o.workspace || null, p_limit: o.limit || 25, p_offset: o.offset || 0 }),
};

export const messages = {
  start: (workspaceId, employeeId) => rpc("msg_start", { p_workspace: workspaceId, p_with: employeeId }),
  list: () => rpc("msg_conversations"),
  thread: (conversationId, limit = 50, beforeSeq = null) => rpc("msg_thread", { p_conversation: conversationId, p_limit: limit, p_before_seq: beforeSeq }),
  send: (conversationId, body) => rpc("msg_send", { p_conversation: conversationId, p_body: body }),
  markRead: (conversationId) => rpc("msg_mark_read", { p_conversation: conversationId }),
  unread: () => rpc("msg_unread_count"),
};

export const notifications = {
  list: (limit = 25, before = null, unreadOnly = false) => rpc("notif_list", { p_limit: limit, p_before: before, p_unread_only: unreadOnly }),
  unread: () => rpc("notif_unread_count"),
  markRead: (ids) => rpc("notif_mark_read", { p_ids: ids }),
  markAll: () => rpc("notif_mark_all_read"),
};

export const search = {
  all: (text, limit = 10) => rpc("search_all", { p_query: text, p_limit: limit }),
};

export const account = {
  get: () => rpc("profile_get"),
  setJobTitle: (jobTitle) => rpc("profile_set_job_title", { p_job_title: jobTitle }),
  update: (displayName) => rpc("profile_update", { p_display_name: displayName }),
};

export const hub = {
  workspaces: () => rpc("hub_my_workspaces"),
  // The people the caller may see, each with the display name they chose (null if none, or if the profile migration is not applied yet).
  people: async (workspaceId) => {
    const rows = await rpc("hub_people", { p_workspace: workspaceId });
    try {
      const names = new Map((await rpc("profile_names", { p_workspace: workspaceId })).map((n) => [n.employee_id, n]));
      for (const r of rows) { const n = names.get(r.employee_id); r.display_name = (n && n.display_name) || null; r.job_title = (n && n.job_title) || null; }
    } catch (e) { /* names are optional: without them the email is shown */ }
    return rows;
  },
  /** employee id -> job title for the people the caller may see in one workspace (empty if none is set, or without the task-management migration). */
  jobTitles: async (workspaceId) => { try { return new Map((await rpc("profile_names", { p_workspace: workspaceId })).filter((n) => n.job_title).map((n) => [n.employee_id, n.job_title])); } catch (e) { return new Map(); } },
  join: (code) => rpc("hub_join", { p_code: code }),
  joinInfo: (workspaceId) => rpc("hub_join_info", { p_workspace: workspaceId }),
  joinSet: (workspaceId, enabled, rotate = false) => rpc("hub_join_set", { p_workspace: workspaceId, p_enabled: enabled, p_rotate: rotate }),
  setRole: (workspaceId, employeeId, role) => rpc("hub_set_role", { p_workspace: workspaceId, p_employee: employeeId, p_role: role }),
  removeMember: (workspaceId, employeeId) => rpc("hub_remove_member", { p_workspace: workspaceId, p_employee: employeeId }),
  announcements: (workspaceId) => rpc("hub_list_announcements", { p_workspace: workspaceId }),
  post: (workspaceId, title, body) => rpc("hub_post_announcement", { p_workspace: workspaceId, p_title: title, p_body: body }),
  update: (id, title, body) => rpc("hub_update_announcement", { p_id: id, p_title: title, p_body: body }),
  remove: (id) => rpc("hub_delete_announcement", { p_id: id }),
};

// Sessions and timesheets (Phase 3b). Read-only; the database decides who may read what.
export const api = { live: (workspaceId) => rpc("mon_live_board", { p_workspace: workspaceId }), minutes: (sessionId) => rpc("mon_minutes", { p_session: sessionId }) };

export const mon = {
  context: (workspaceId) => rpc("mon_workspace_context", { p_workspace: workspaceId }).then((r) => r[0]),
  sessions: (workspaceId, employeeId, o = {}) => rpc("mon_sessions", { p_workspace: workspaceId, p_employee: employeeId, p_from: o.from || null, p_to: o.to || null, p_limit: o.limit || 25, p_before: o.before || null }),
  session: (sessionId) => rpc("mon_session_detail", { p_session: sessionId }),
  screenshots: (sessionId, o = {}) => rpc("mon_screenshots", { p_session: sessionId, p_limit: o.limit || 24, p_before: o.before || null }),
  screenshotRef: (shotId) => rpc("mon_screenshot_ref", { p_screenshot: shotId }),
  findings: (sessionId, limit = 50) => rpc("mon_findings", { p_session: sessionId, p_limit: limit }),
  activity: (sessionId) => rpc("mon_activity", { p_session: sessionId }),
  rating: (sessionId) => rpc("mon_rating", { p_session: sessionId }),
  telemetry: (sessionId, buckets = 96) => rpc("mon_telemetry", { p_session: sessionId, p_buckets: buckets }),
  observations: (sessionId, o = {}) => rpc("mon_observations", { p_session: sessionId, p_limit: o.limit || 25, p_before: o.before || null }),
  probes: (sessionId) => rpc("mon_probe_summary", { p_session: sessionId }),
  devices: (workspaceId, employeeId) => rpc("mon_devices", { p_workspace: workspaceId, p_employee: employeeId }),
  timesheet: (workspaceId, employeeId, from, to) => rpc("mon_timesheet", { p_workspace: workspaceId, p_employee: employeeId, p_from: from, p_to: to }),
};

/** One private evidence image, fetched with the signed-in user's own token (Storage re-authorizes every request; no link is issued). Returns a data: URL. */
export async function fetchEvidenceImage(path) {
  if (!/^[0-9a-f-]{36}\/[0-9a-f-]{36}\/[0-9a-f-]{36}\.(png|jpg)$/.test(path)) throw new ApiError(0, "Unexpected image reference.");
  const res = await fetch(`${config.apiUrl}/storage/v1/object/authenticated/evidence/${path}`, { headers: { apikey: config.anonKey, Authorization: "Bearer " + (token || config.anonKey) } });
  if (!res.ok) throw new ApiError(res.status, "Image not available.");
  const type = (res.headers.get("content-type") || "").split(";")[0];
  if (!["image/png", "image/jpeg"].includes(type)) throw new ApiError(0, "Unexpected image type.");
  const buf = await res.arrayBuffer(); if (buf.byteLength > 4 * 1024 * 1024) throw new ApiError(0, "Image is too large.");
  let bin = ""; const bytes = new Uint8Array(buf); for (let i = 0; i < bytes.length; i += 0x8000) bin += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return `data:${type};base64,${btoa(bin)}`;
}

// Tasks, submissions and private reviews (Phase 3c). Every transition is a database function; the UI only calls them.
export const tasks = {
  list: (workspaceId, o = {}) => rpc("task_list", { p_workspace: workspaceId, p_assignee: o.assignee || null, p_state: o.state || null, p_limit: o.limit || 25, p_before: o.before || null,
    p_search: o.search || null, p_sort: o.sort || "newest", p_offset: o.offset || 0, p_status: o.status || null }),
  detail: (taskId) => rpc("task_detail", { p_task: taskId }),
  create: (workspaceId, assigneeId, title, instructions, deadlineIso, priority, estimatedHours, moreAssignees, status, dueDate) => rpc("task_create", { p_workspace: workspaceId, p_assignee: assigneeId, p_title: title, p_instructions: instructions, p_deadline: deadlineIso || null,
    p_priority: priority || "medium", p_estimated_hours: estimatedHours === "" || estimatedHours == null ? null : Number(estimatedHours), p_more_assignees: moreAssignees || [], p_status: status || "todo", p_due_date: dueDate || null }),
  /** Edit (Owner/Admin). Every field is optional: leave it out to keep it. Returns {changed: [field names]}. Title and instructions are fixed once work has been handed in; an accepted task is final. */
  update: (taskId, f = {}) => rpc("task_update", { p_task: taskId, p_title: f.title ?? null, p_instructions: f.instructions ?? null, p_deadline: f.deadline ?? null, p_due_date: f.dueDate ?? null,
    p_clear_deadline: !!f.clearDeadline, p_priority: f.priority ?? null, p_estimated_hours: f.estimatedHours ?? null, p_clear_estimate: !!f.clearEstimate }),
  /** Delete a task nobody has worked on (no submission, no tracked time). */
  remove: (taskId) => rpc("task_delete", { p_task: taskId }),
  addAssignee: (taskId, employeeId) => rpc("task_assignee_add", { p_task: taskId, p_employee: employeeId }),
  removeAssignee: (taskId, employeeId) => rpc("task_assignee_remove", { p_task: taskId, p_employee: employeeId }),
  /** Comments: visible to everyone who can see the task. Newest first; page backwards with beforeSeq. */
  comments: (taskId, limit = 50, beforeSeq = null) => rpc("task_comment_list", { p_task: taskId, p_limit: limit, p_before_seq: beforeSeq }),
  comment: (taskId, body) => rpc("task_comment_add", { p_task: taskId, p_body: body }),
  /** Drafts belong to the Owner/Admin who saved them; they are not tasks (no number, no notification, in no count). */
  draftSave: (workspaceId, d = {}) => rpc("task_draft_save", { p_workspace: workspaceId, p_id: d.id || null, p_title: d.title || "", p_instructions: d.instructions || "", p_deadline: d.deadline || null,
    p_priority: d.priority || "medium", p_estimated_hours: d.estimatedHours === "" || d.estimatedHours == null ? null : Number(d.estimatedHours), p_status: d.status || "todo", p_assignees: d.assignees || [] }),
  drafts: (workspaceId = null) => rpc("task_draft_list", { p_workspace: workspaceId }),
  draftDelete: (draftId) => rpc("task_draft_delete", { p_id: draftId }),
  draftPublish: (draftId) => rpc("task_draft_publish", { p_id: draftId }),
  /** Owners and Admins move a task between the board's columns (status: todo | in_progress | in_review | on_hold | completed). */
  setStatus: (taskId, status, noteText) => rpc("task_set_status", { p_task: taskId, p_status: status, p_note: noteText || null }),
  /** The task's history, newest first (assignees and the workspace's Owner and Admins). */
  activity: (taskId, limit = 50, before = null) => rpc("task_activity", { p_task: taskId, p_limit: limit, p_before: before }),
  /** Time worked on one task (the assignee, or an Owner/Admin of its workspace): total, spans, and whether a span is still open (never counted). */
  time: (taskId) => rpc("task_time_summary", { p_task: taskId }),
  /** Time per task and person in a workspace, optionally for one person, one task and a range of instants. */
  report: (workspaceId, o = {}) => rpc("task_time_report", { p_workspace: workspaceId, p_employee: o.employee || null, p_task: o.task || null, p_from: o.from || null, p_to: o.to || null }),
  submit: (taskId, expectedRevision, note, links, sessionId) => rpc("task_submit", { p_task: taskId, p_expected_revision: expectedRevision, p_note: note, p_links: links, p_session: sessionId || null }),
  review: (submissionId, decision, feedback) => rpc("task_review", { p_submission: submissionId, p_decision: decision, p_feedback: feedback || null }),
};

// Private profile and portfolio (Phase 3d). The public pages use the publishable key alone (no session) and only the two public functions.
export const portfolio = {
  status: () => rpc("portfolio_status"),
  mine: (workspaceId, o = {}) => rpc("portfolio_mine", { p_workspace: workspaceId, p_limit: o.limit || 25, p_before: o.before || null }),
  save: (workspaceId, id, e) => rpc("portfolio_save", { p_workspace: workspaceId, p_id: id || null, p_task: e.task || null, p_display_name: e.displayName || null, p_title: e.title, p_contribution: e.contribution, p_summary: e.summary, p_public_link: e.link || null }),
  publish: (id) => rpc("portfolio_publish", { p_entry: id }),
  unpublish: (id) => rpc("portfolio_unpublish", { p_entry: id }),
};
export const profile = { history: (workspaceId, employeeId, o = {}) => rpc("profile_history", { p_workspace: workspaceId, p_employee: employeeId, p_limit: o.limit || 25, p_before: o.before || null }) };
async function anonRpc(name, args) {
  const headers = { apikey: config.anonKey, "Content-Type": "application/json" };    // anonymous: the publishable key in apikey only, no Authorization header
  const res = await fetch(config.apiUrl + "/rest/v1/rpc/" + name, { method: "POST", headers, body: JSON.stringify(args || {}) });
  const text = await res.text(); let data = null; try { data = text ? JSON.parse(text) : null; } catch { data = null; }
  if (!res.ok) throw new ApiError(res.status, (data && (data.message || data.msg)) || "Request failed.", data && (data.error_code || data.code));
  return data;
}
export const pub = { list: (o = {}) => anonRpc("public_portfolio_list", { p_limit: o.limit || 24, p_before: o.before || null }), entry: (id) => anonRpc("public_portfolio_entry", { p_id: id }) };

// Workspace administration (Owner / Admin / Collaborator). Every call is authorized by the database; the page only draws what these return.
export const wsapi = {
  create: (name, slug, d = {}) => rpc("ws_create", { p_name: name, p_slug: slug, p_description: d.description || null, p_icon: d.icon || null, p_color: d.color || null, p_target_date: d.targetDate || null }),
  archive: (workspaceId) => rpc("ws_archive", { p_workspace: workspaceId }),
  unarchive: (workspaceId) => rpc("ws_unarchive", { p_workspace: workspaceId }),
  remove: (workspaceId, confirmation) => rpc("ws_delete", { p_workspace: workspaceId, p_confirm: confirmation }),
  restore: (workspaceId) => rpc("ws_restore", { p_workspace: workspaceId }),
  deleted: () => rpc("ws_deleted_list", {}),
  profileUpdate: (workspaceId, d = {}) => rpc("ws_profile_update", { p_workspace: workspaceId, p_description: d.description || null, p_icon: d.icon || null, p_color: d.color || null, p_target_date: d.targetDate || null }),
  permissions: (workspaceId) => rpc("ws_my_permissions", { p_workspace: workspaceId }),
  members: (workspaceId) => rpc("ws_members", { p_workspace: workspaceId }),
  invitations: (workspaceId) => rpc("ws_invitations", { p_workspace: workspaceId }),
  invite: (workspaceId, email, role) => rpc("ws_invite", { p_workspace: workspaceId, p_email: email, p_role: role }),
  revoke: (id) => rpc("ws_invite_revoke", { p_invitation: id }),
  resend: (id) => rpc("ws_invite_resend", { p_invitation: id }),
  lookup: (inviteToken) => rpc("ws_invite_lookup", { p_token: inviteToken }),
  accept: (inviteToken) => rpc("ws_invite_accept", { p_token: inviteToken }),
  settings: (workspaceId) => rpc("ws_settings", { p_workspace: workspaceId }),
  settingsUpdate: (workspaceId, name, timezone) => rpc("ws_settings_update", { p_workspace: workspaceId, p_name: name, p_timezone: timezone }),
  transfer: (workspaceId, toEmployee, confirmation) => rpc("ws_transfer_ownership", { p_workspace: workspaceId, p_to: toEmployee, p_confirm: confirmation }),
  setMonitoring: (workspaceId, employeeId, enabled) => rpc("ws_set_monitoring", { p_workspace: workspaceId, p_employee: employeeId, p_enabled: enabled }),
};
