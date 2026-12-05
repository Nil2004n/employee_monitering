import { config } from "./config.js";

// The access token lives in memory only: reloading the page signs out (same default as the agent).
let token = null;
let currentUser = null;

// SQLSTATEs the app treats as "someone else got there first / not in that state" (HTTP 409), as the local gateway does. PostgREST's own HTTP status for
// 40001 and 55000 can differ between versions, and the app's messages and retry behaviour must not depend on that.
const CONFLICT_CODES = new Set(["23505", "40001", "55000"]);
export class ApiError extends Error {
  constructor(status, message, code) { super(message); this.status = CONFLICT_CODES.has(code) && status !== 401 && status !== 403 ? 409 : status; this.code = code; }
}

async function request(path, { method = "GET", body, keepSession = false } = {}) {
  // The publishable key identifies the PROJECT and goes in `apikey` only. It is never a user's bearer token: `Authorization` is sent only with a signed-in user's access token.
  const headers = { apikey: config.anonKey, "Content-Type": "application/json" };
  if (token) headers.Authorization = "Bearer " + token;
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
    // A 401 while signed in means the access token is no longer valid (expired). Keep nothing, and let the app ask for a new sign-in.
    if (res.status === 401 && token && !keepSession) { token = null; currentUser = null; window.dispatchEvent(new Event("keyring:session-expired")); }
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
  const data = await request("/auth/v1/token?grant_type=password", { method: "POST", body: { email, password } });
  token = data.access_token;
  currentUser = data.user;
}

export function signOut() { token = null; currentUser = null; }

/** A confirmation link from the Auth provider returns to the page with the session in the URL fragment (#access_token=...). Take it, check it with the provider, keep it in memory only. */
export async function adoptSession(accessToken) {
  const previous = token; token = accessToken;
  try { currentUser = await request("/auth/v1/user", { keepSession: true }); } catch (e) { token = previous; throw e; }
}

// Sign-up and email confirmation (the Auth provider owns passwords; this page never stores one). Real requests: see DevTools -> Network.
/** Creates the account. If the project does not require email confirmation, the Auth provider answers with a session: the person is signed in at once (returns true). Otherwise the
 *  account waits for the emailed link (returns false). Nothing else about the account is assumed. */
export async function signUp(email, password) {
  const data = await request("/auth/v1/signup", { method: "POST", body: { email, password } });
  if (data && data.access_token && data.user) { token = data.access_token; currentUser = data.user; return true; }
  return false;
}
export const resendConfirmation = (email) => request("/auth/v1/resend", { method: "POST", body: { type: "signup", email } });
export async function confirmSignup(confirmToken) {
  const data = await request("/auth/v1/verify", { method: "POST", body: { type: "signup", token: confirmToken } });
  token = data.access_token; currentUser = data.user;
}

const rpc = (name, args) => request("/rest/v1/rpc/" + name, { method: "POST", body: args || {} });

// Every call below is authorized by the database. The UI only decides what to draw.
export const hub = {
  workspaces: () => rpc("hub_my_workspaces"),
  people: (workspaceId) => rpc("hub_people", { p_workspace: workspaceId }),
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
  list: (workspaceId, o = {}) => rpc("task_list", { p_workspace: workspaceId, p_assignee: o.assignee || null, p_state: o.state || null, p_limit: o.limit || 25, p_before: o.before || null }),
  detail: (taskId) => rpc("task_detail", { p_task: taskId }),
  create: (workspaceId, assigneeId, title, instructions, deadlineIso) => rpc("task_create", { p_workspace: workspaceId, p_assignee: assigneeId, p_title: title, p_instructions: instructions, p_deadline: deadlineIso || null }),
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
  create: (name, slug) => rpc("ws_create", { p_name: name, p_slug: slug }),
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
