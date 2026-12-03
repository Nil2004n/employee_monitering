import { config } from "./config.js";

// The access token lives in memory only: reloading the page signs out (same default as the agent).
let token = null;
let currentUser = null;

export class ApiError extends Error {
  constructor(status, message, code) { super(message); this.status = status; this.code = code; }
}

async function request(path, { method = "GET", body } = {}) {
  const headers = { apikey: config.anonKey, "Content-Type": "application/json",
                    Authorization: "Bearer " + (token || config.anonKey) };
  let res;
  try {
    res = await fetch(config.apiUrl + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  } catch (e) {
    throw new ApiError(0, "Cannot reach the service.");
  }
  const text = await res.text();
  let data = null;
  try { data = text ? JSON.parse(text) : null; } catch (e) { data = null; }
  if (!res.ok) throw new ApiError(res.status, (data && (data.message || data.msg)) || "Request failed.", data && (data.code || data.error_code));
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

const rpc = (name, args) => request("/rest/v1/rpc/" + name, { method: "POST", body: args || {} });

// Every call below is authorized by the database. The UI only decides what to draw.
export const hub = {
  workspaces: () => rpc("hub_my_workspaces"),
  people: (workspaceId) => rpc("hub_people", { p_workspace: workspaceId }),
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
  telemetry: (sessionId, buckets = 96) => rpc("mon_telemetry", { p_session: sessionId, p_buckets: buckets }),
  observations: (sessionId, o = {}) => rpc("mon_observations", { p_session: sessionId, p_limit: o.limit || 25, p_before: o.before || null }),
  probes: (sessionId) => rpc("mon_probe_summary", { p_session: sessionId }),
  devices: (workspaceId, employeeId) => rpc("mon_devices", { p_workspace: workspaceId, p_employee: employeeId }),
  timesheet: (workspaceId, employeeId, from, to) => rpc("mon_timesheet", { p_workspace: workspaceId, p_employee: employeeId, p_from: from, p_to: to }),
};
