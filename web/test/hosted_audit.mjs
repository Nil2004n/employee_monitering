// Request auditor for the hosted harness: every request the harness (or the page it drives) makes goes through here first.
// It proves, per request, that only ordinary credentials are used (the publishable key, or a signed-in user's own token whose role
// is `authenticated`), that only the pinned origin and the allow-listed paths are touched, and that the harness never provisions
// fixtures, assigns roles or alters Auth. A mutating request may only be (a) one of the three announcement API writes, or (b) a
// probe explicitly declared as expected-to-be-denied; a probe that SUCCEEDS stops the run (an operation outside the access contract).
export class FailClosed extends Error {}

// ws_deleted_list: the workspace list page also asks which of the person's own workspaces they deleted (read-only; an empty answer, or an error before that migration, draws nothing).
// The dashboard (the signed-in landing page) reads, for each workspace, mon_workspace_context, task_list and mon_timesheet; all three are read-only and refuse anyone without access.
const RPC_READ = new Set(["mon_workspace_context", "task_list", "mon_timesheet", "profile_get", "profile_names", "search_all", "notif_list", "notif_unread_count", "msg_conversations", "msg_unread_count", "dash_overview", "task_list_all", "people_all", "hub_my_workspaces", "hub_people", "hub_list_announcements", "ws_deleted_list"]);
const RPC_WRITE = { hub_post_announcement: "created", hub_update_announcement: "edited", hub_delete_announcement: "deleted" };
const TABLES = new Set(["announcements", "workspace_members", "workspaces", "employees", "work_sessions"]);

export function decodeRole(token) {
  try { const p = token.split(".")[1]; return JSON.parse(Buffer.from(p.replace(/-/g, "+").replace(/_/g, "/"), "base64").toString()).role; } catch { return null; }
}

export class Audit {
  constructor({ origin, key, staticOrigin = null }) { this.origin = origin; this.key = key; this.staticOrigin = staticOrigin; this.ledger = []; this.unauthorized = []; this.requests = 0; this.kinds = { anon: 0, user: 0 }; this.signIns = 0; }

  /** Validates one outgoing request; returns a handle for outcome(). Throws FailClosed on anything outside the contract. */
  request({ channel, method, url, headers = {}, expectDenied = false, who = "?", label = "" }) {
    const u = new URL(url); const path = u.pathname; const h = Object.fromEntries(Object.entries(headers).map(([k, v]) => [k.toLowerCase(), String(v)]));
    const fail = (why) => { throw new FailClosed(`refused ${method} ${u.origin}${path}: ${why}`); };
    if (this.staticOrigin && u.origin === this.staticOrigin && method === "GET") return { skip: true };     // the page's own files
    if (u.origin !== this.origin) fail("not the pinned project origin");
    if (method === "OPTIONS") return { skip: true };
    for (const name of Object.keys(h)) if (/service|secret|x-admin|x-client-info-admin/.test(name)) fail(`header ${name} is not an ordinary client header`);
    if (h.apikey !== this.key) fail("apikey is not the publishable key");
    const auth = h.authorization || `Bearer ${this.key}`;
    if (!auth.startsWith("Bearer ")) fail("unsupported authorization scheme");
    const tok = auth.slice(7); let kind;
    if (tok === this.key) kind = "anon"; else { if (decodeRole(tok) !== "authenticated") fail("token is not an ordinary signed-in user token (role must be authenticated)"); kind = "user"; }
    let write = null; let isAuth = false;
    if (path === "/auth/v1/token") { if (method !== "POST" || u.search !== "?grant_type=password") fail("only the password sign-in is allowed on the Auth path"); isAuth = true; }
    else if (path.startsWith("/rest/v1/rpc/")) {
      const fn = path.slice("/rest/v1/rpc/".length);
      if (method !== "POST") fail("rpc must be POST");
      if (RPC_READ.has(fn)) { /* read */ } else if (fn in RPC_WRITE) { write = RPC_WRITE[fn]; if (kind !== "user" && !expectDenied) fail("a write by an anonymous caller is only allowed as a probe declared to be denied"); } else fail("function is not on the allow-list");
    } else if (path.startsWith("/rest/v1/")) {
      const t = path.slice("/rest/v1/".length);
      if (!TABLES.has(t)) fail("table is not on the allow-list");
      if (method === "GET") { /* read */ } else if (["POST", "PATCH", "DELETE"].includes(method)) write = "table-write"; else fail("method is not allowed");
    } else fail("path is not on the allow-list (no admin, sign-up, user or storage paths)");
    if (write && !expectDenied && !(write in { created: 1, edited: 1, deleted: 1 })) fail("a direct table write is only allowed as a probe declared to be denied");
    this.requests++; this.kinds[kind]++; if (isAuth) this.signIns++;
    return { channel, method, path, kind, write, expectDenied, who, label, isAuth };
  }

  /** Records what happened. A declared-denied write that succeeded is an unauthorized success: stop. */
  outcome(handle, status, body) {
    if (!handle || handle.skip || handle.isAuth) return;
    const empty = Array.isArray(body) && body.length === 0;
    const succeeded = status >= 200 && status < 300 && !empty;
    if (handle.write) {
      this.ledger.push({ who: handle.who, channel: handle.channel, label: handle.label, kind: handle.write, expectDenied: handle.expectDenied, status, succeeded });
      if (handle.expectDenied && succeeded) { this.unauthorized.push(`${handle.who} ${handle.label}`); throw new FailClosed(`STOP: an operation outside the access contract succeeded (${handle.who}: ${handle.label})`); }
    }
  }

  /** Counts of successful, non-probe writes, to be compared with the packet inventory. */
  summary() {
    const ok = this.ledger.filter((e) => !e.expectDenied && e.succeeded);
    const count = (k) => ok.filter((e) => e.kind === k).length;
    return { created: count("created"), edited: count("edited"), deleted: count("deleted"),
             otherSuccessfulWrites: ok.filter((e) => !["created", "edited", "deleted"].includes(e.kind)).length,
             deniedProbes: this.ledger.filter((e) => e.expectDenied).length, deniedProbesThatSucceeded: this.unauthorized.length,
             unexpectedFailedWrites: this.ledger.filter((e) => !e.expectDenied && !e.succeeded).length, requests: this.requests, anonRequests: this.kinds.anon, userRequests: this.kinds.user, signIns: this.signIns };
  }
}
