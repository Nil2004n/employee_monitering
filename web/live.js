// Live board for the Owner and Admins of ONE workspace: who is working, on a break or finished, as REPORTED by each person's agent, if they enabled live updates.
// Read-only. One RPC (mon_live_board); the database decides who may call it (Owner/Admin with monitoring access) and what each row contains (no break reasons).
// Honesty rules: this is not surveillance of silence. A person with no newer update is NOT shown as stopped, offline or idle; open time is not counted as work until clock-out.
import { api } from "./api.js";
import { h, explain, problem, note, loading, roleLabel, fmtTime, fmtClock, zoneNote } from "./ui.js";

const POLL_MS = 20000;          // about every 20 s; paused while the tab is hidden
const LONG_SILENT_MS = 12 * 3600 * 1000;
const STATE = { working: "Working", on_break: "On a break", finished: "Finished", no_recent_session: "No recent session" };

export const ago = (iso, now = Date.now()) => {
  const s = Math.max(0, Math.round((now - new Date(iso).getTime()) / 1000));
  if (s < 60) return "just now";
  if (s < 3600) return Math.floor(s / 60) + " min ago";
  if (s < 86400) return Math.floor(s / 3600) + " h ago";
  return Math.floor(s / 86400) + " d ago";
};

export function boardRow(ws, r, now = Date.now()) {
  const open = r.is_open, silent = open && r.last_event_at && now - new Date(r.last_event_at).getTime() > LONG_SILENT_MS;
  const since = r.state_since ? fmtTime(r.state_since) : "";
  const source = r.session_id ? (r.received_live ? "live" : "after clock-out") : "";
  return h("tr", { "data-testid": "live-row", "data-email": r.email, "data-state": r.state },
    h("td", { text: r.email }), h("td", {}, h("span", { class: "badge " + r.role, text: roleLabel(r.role) })),
    h("td", {}, h("span", { class: "livestate " + r.state, "data-testid": "live-state", text: STATE[r.state] || r.state }),
      silent ? h("div", { class: "muted", "data-testid": "live-silent", text: "No update for over 12 hours. This does not mean the session stopped." }) : null),
    h("td", { text: since }),
    h("td", { "data-testid": "live-last" }, r.last_event_at ? `${fmtClock(r.last_event_at)} device time` : "", r.last_received_at ? h("div", { class: "muted", text: "received " + ago(r.last_received_at, now) }) : null),
    h("td", { "data-testid": "live-source", text: source }),
    h("td", { "data-testid": "live-logs" }, !r.session_id ? "" : r.analysed_windows > 0 || r.finding_count > 0
      ? h("a", { href: `#/w/${ws}/s/${r.session_id}`, text: `${r.finding_count} finding${r.finding_count === 1 ? "" : "s"}, ${r.analysed_windows} window${r.analysed_windows === 1 ? "" : "s"}` })
      : h("span", { class: "muted", text: open ? "after clock-out" : "none uploaded" })),
    h("td", { class: "actions" }, r.session_id ? h("a", { href: `#/w/${ws}/s/${r.session_id}`, "data-testid": "live-session", text: "Session" }) : null));
}

/**
 * The Live page. `env` exists so the polling rules can be tested with a fake clock: pollMs (default 20 s), hidden() (default: the browser tab is hidden), setTimer/clearTimer (default
 * setInterval/clearInterval), onVisible(fn) to be told when the tab becomes visible again. Rules: one timer at most; it is stopped when the page leaves the screen, when a load is refused,
 * and nothing is requested while the tab is hidden; when the tab becomes visible again the board refreshes once at once.
 */
export async function livePage(ws, into, env = {}) {
  const pollMs = env.pollMs || POLL_MS, hidden = env.hidden || (() => document.hidden), setTimer = env.setTimer || ((f, ms) => setInterval(f, ms)), clearTimer = env.clearTimer || ((t) => clearInterval(t));
  const onVisible = env.onVisible || ((fn) => { document.addEventListener("visibilitychange", fn); return () => document.removeEventListener("visibilitychange", fn); });
  into.replaceChildren(loading("live board"));
  const stamp = h("span", { "data-testid": "live-updated", class: "muted" });
  const body = h("div", { "data-testid": "live-body" });
  const refresh = h("button", { type: "button", "data-testid": "live-refresh", text: "Refresh" });
  let timer = null, busy = false;
  let unsub = null;
  const stop = () => { if (timer) { clearTimer(timer); timer = null; } if (unsub) { unsub(); unsub = null; } };
  async function load() {
    if (busy) return true; busy = true;
    try {
      const rows = await api.live(ws);
      const now = Date.now();
      body.replaceChildren(h("div", { class: "scroll" }, h("table", { "data-testid": "live" },
        h("thead", {}, h("tr", {}, ["Person", "Role", "Status", "Since", "Last update", "Source", "Logs", ""].map((x) => h("th", { scope: "col", text: x })))),
        h("tbody", {}, rows.map((r) => boardRow(ws, r, now))))));
      stamp.textContent = "Updated " + fmtClock(new Date(now).toISOString());
      return true;
    } catch (e) {
      const denied = e && (e.status === 403 || e.status === 401 || /no access/i.test(String(e.message)));
      if (denied) stop();
      body.replaceChildren(problem(denied ? "You do not have monitoring access to this workspace, so the live board is not available. The workspace Owner decides who has it." : explain(e)));
      stamp.textContent = "";
      return false;
    } finally { busy = false; }
  }
  refresh.addEventListener("click", load);
  into.replaceChildren(h("h1", { text: "Live" }), note(zoneNote(null), "zone-note"),
    note("What each person's agent has reported for their latest session, if they turned on live updates (only start, break, resume and finish are sent live, never a break reason). Everyone else's session appears after they clock out. Log analysis is uploaded after clock-out too, so the Logs column shows what the latest uploaded session found (open it for the details); it is about the device, not about the person's work. No newer update does not mean a session stopped: it may be a lost connection or a closed laptop, and open time is not counted as work until the person clocks out."),
    h("p", {}, refresh, " ", stamp), body);
  const ok = await load();
  // Poll only while this page is on screen and the browser tab is visible; leaving the page stops it.
  if (ok && !timer) {
    timer = setTimer(() => { if (!into.isConnected) return stop(); if (!hidden()) load(); }, pollMs);
    unsub = onVisible(() => { if (!into.isConnected) return stop(); if (!hidden()) load(); });
  }
}
