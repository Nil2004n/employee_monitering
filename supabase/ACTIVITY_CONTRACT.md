# Work-activity evidence: idle time and input level (Phase 2B-1, F3 and F4)

Version `activity/1`. Migration `20261203000000_activity_windows.sql`
(**prepared locally, NOT applied**; applying needs explicit approval). F1/F2 (applications, domains), F5 (rating)
and F6 (screenshots) extend this contract in later increments; none is implemented here.

## What it measures
While a work session is **RUNNING**, bound to the signed-in employee, not pending recovery, and the employee
enabled it for the current disclosure text (`keyring activity on`), the agent reads one number about once
every 2 s: **milliseconds since the last keyboard or pointer input**, from an idle-time source. It classifies
each span of observed time and uploads per-minute totals after clock-out.

## Idle-time sources (Linux only so far)
| Desktop | Source | State |
|---|---|---|
| X11 | `xprintidle` (separate install), or `activity.idle-command` (any command printing idle milliseconds) | implemented; tool absent on the development machine, see "Verified" |
| GNOME (X11 or Wayland) | `org.gnome.Mutter.IdleMonitor.GetIdletime` via `gdbus` | implemented, tested with a fake runner only; **not run on GNOME** |
| Other Wayland | `ext-idle-notify-v1` needs a native Wayland client | **not implemented**: reported `unsupported` |
| Windows, macOS | none | **not implemented**: reported `unsupported` |

No input hook is used. JNativeHook was evaluated and not added: it is a global key and mouse hook (X11 only on
Linux, Accessibility permission on macOS, native library) and could observe key events. **Input event counts
are not collected**: the "activity level" is derived from the idle counter alone.

## Semantics
- A reading covers the time since the previous reading, capped at 2.5 sample intervals. A longer gap
  (suspend, stall) is **unobserved**: not active, not idle.
- Reading OK and idle counter >= threshold (default 300 s, `activity.idle-threshold-sec`): **idle**. Otherwise
  **active**. Quiet time before the threshold counts as active: a convention, not a measure of effort.
- **Input detected** in a span when the idle counter is smaller than the span (it was reset inside it).
- Source unsupported, denied or failed: **unknown**. Never idle.
- Breaks, clock-out, a pending recovery, a lost sign-in and disabling all stop measuring at once. Each interval
  starts at "now": nothing is back-filled. A crash loses at most the unfinalized minute (it stays unobserved).
- `activity_level` is the share of observed time with input: `none`, `low` (<25 %), `moderate` (<75 %), `high`;
  **null** when less than half of the window was observed. It is a coarse presence indicator, not a score.

## Uploaded fields (`activity_windows`, one row per closed minute window)
`id`, `session_id`, `tenant_id`, `workspace_id`, `employee_id`, `device_id`, `window_start`, `window_end`,
`partial`, `end_reason`, `active_ms`, `idle_ms`, `unknown_ms`, `unobserved_ms`, `input_ms`, `activity_level`,
`source` (tool name), `source_state` (`ok|unsupported|denied|failed|mixed|none`), `idle_threshold_ms`,
`sample_ms`, `activity_version`, `updated_at`. Ids are stable hashes of session, interval and window start, so a
retry or replay upserts and never double-counts. Rows missing for a time range mean **not observed**.

## Never collected or uploaded
Key identity or content, which button, clipboard, passwords, pointer position or path, application or window
names, URLs, page or screen contents. No input event is counted or stored. The idle source's error text is not
kept (only its fixed state).

## Trust and server enforcement
Same model as `ANALYSIS_CONTRACT.md`: a row's session, employee, workspace, tenant and device must equal the
session's own (restrictive policies, tested on a local database); enumerated level and state; non-negative
durations; `input_ms <= active_ms`; observed time cannot exceed the window; no DELETE or TRUNCATE for clients.
**Not enforced:** the owner can edit their own rows. These rows are device-reported and not tamper-proof.
Unknown or missing time must never be shown as idleness or unproductivity.
