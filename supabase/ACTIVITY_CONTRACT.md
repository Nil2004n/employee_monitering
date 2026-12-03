# Work-activity evidence: application usage, idle time and input recency (Phase 2B-1 first slice)

Version `activity/2` (column names distinguish below-threshold time from actual input). Migration `20261203000000_activity_windows.sql`
(**prepared locally, NOT applied**; applying needs explicit approval). Covers F1 (foreground application),
F3 (idle time) and F4 (input recency). Not yet implemented: F2 (browser domains), F5 (category policy and
rating), F6 (screenshot completion). This contract does not change what `ANALYSIS_CONTRACT.md` findings mean.

## Two separate consents
- **Activity** (`keyring activity on`): idle time and input recency. Disclosure `work-activity/2`.
- **Applications** (`keyring apps on`): the foreground application. Disclosure `app-usage/1`.
Each is off until its own disclosure is shown and accepted; consent for one is not consent for the other, and a
consent given for a different disclosure text is ignored. Each stops at break, clock-out, disablement, logout,
sign-in loss or a pending recovery, and nothing is back-filled: an interval starts at "now", and enabling
or disabling either feature mid-session closes the current partial window and starts a new interval.

## Signals (Linux/X11 only so far)
| Signal | Source | State |
|---|---|---|
| Idle time | **Shipped provider: `xprintidle` 0.3.0-1** (Debian/Kali package, a separate install, one process per sample), or `activity.idle-command`; GNOME `IdleMonitor` via `gdbus` | `xprintidle` 0.3.0-1 verified on a real Xorg session (idle rises ~2 s per sample, crosses the threshold, resets on synthetic input); **not** reliable on Xvfb, where every new client connection resets the idle timer; GNOME: fake-runner tests only |
| Foreground app | `xprop -root _NET_ACTIVE_WINDOW`, then that window's `WM_CLASS` | run on Xvfb with `xfwm4` and real windows; needs an EWMH window manager |
| Wayland (except GNOME idle), Windows, macOS | none | **not implemented**: reported `unsupported` |

No global keyboard or mouse hook is used (JNativeHook was evaluated and rejected: it can observe key events,
is X11-only on Linux, needs Accessibility permission on macOS and ships a native library). The window **title
property is never requested**, nor file names, command lines or paths.

## Semantics
- A reading covers the time since the previous reading, capped at 2.5 sample intervals (default 2 s samples).
  Longer gaps (suspend, stall) are attributed to nothing: they are **unknown (unobserved)**. A reading is never
  extended over a gap.
- **Idle threshold** default 300 s (`activity.idle-threshold-sec`, 30-3600). Reading below it: **below-threshold** (some input
  happened within the last threshold); at or above it: **idle**. Quiet time before the threshold counts as
  below-threshold: a convention, not effort, and not an amount of input.
- Idle source unsupported, denied or failed: **unknown** (`unknown_ms`), never idle.
- **Input recency** (reporting name for `below_threshold_share`) = `below_threshold_ms / (below_threshold_ms + idle_ms)`,
  the share of observed time below the idle threshold;
  null when nothing was observed. It is not a count of inputs and not a measure of work.
- **Unknown time** of a window = `unknown_ms` + `unobserved_ms` (no reading at all). Breaks are never fed to the
  engine, so a break is never idle time. Idle time is not deducted from timesheets and never clocks anyone out.
- **Applications:** the id of the foreground app is attributed to the same spans as the idle reading, once, split
  by that span's class: `below_threshold_ms`, `idle_ms`, or `unclassified_ms` (idle signal off or unknown). An unreadable
  foreground is `app_unknown_ms`. App detail never adds time; it refines the same spans. At most 20 named
  applications per window; further ones are merged into `OTHER`.
- `fully_observed_ms`: time in which every enabled signal was read successfully (denominator input to the later
  rating's observation coverage). It says nothing about input.

## Application naming (decision, owner-confirmed)
Default `activity.app-names=allowlist`: only normalized ids listed in `activity.approved-apps` are named (lowercase
window class, at most 64 characters of `[a-z0-9._-]`); **every other application is mapped to `OTHER` before
anything is stored, uploaded or shown in diagnostics.** With no list, everything is `OTHER`. `named` (every
application named) is an explicit opt-in. The consent records the exact disclosure version, which encodes the mode
and, for `allowlist`, a checksum of the approved list: switching to `named` or changing the list invalidates the
stored consent until the matching disclosure is shown and accepted (`keyring apps on`).

## Uploaded fields (`activity_windows`, one row per closed window)
`id`, `session_id`, `tenant_id`, `workspace_id`, `employee_id`, `device_id`, `window_start`, `window_end`,
`partial`, `end_reason`, `idle_enabled`, `apps_enabled`, `below_threshold_ms`, `idle_ms`, `unknown_ms`, `unobserved_ms`,
`app_unknown_ms`, `fully_observed_ms`, `app_ms` (`{"<app id>": {below_threshold_ms, idle_ms, unclassified_ms}}`), `source`,
`source_state`, `app_source`, `app_source_state` (`ok|unsupported|denied|failed|mixed|none|off`),
`idle_threshold_ms`, `sample_ms`, `activity_version`, `updated_at`. Ids are stable hashes of session, interval
and window start, so retries and replays upsert and never double-count. Missing rows mean **not observed**.
Pending windows are stored encrypted (`telemetry/<session>/activity.jsonl`, bounded by the local evidence cap),
uploaded after clock-out, and deleted locally only after the server confirmed the whole session.

## Never collected or uploaded
Key identity or content, which button, clipboard, passwords, pointer position or path, window titles, file or
document names, command lines, paths, URLs, page or screen contents. No input event is counted or stored. A
source's error text is not stored (only its fixed state).

## Trust and server enforcement
Same model as `ANALYSIS_CONTRACT.md`: a row's session, employee, workspace, tenant and device must equal the
session's own (restrictive policies, tested on a local database); enumerated states; non-negative durations;
observed times cannot exceed the window; `app_ms` must be a JSON object under 6000 characters; no DELETE or
TRUNCATE for clients. **Not enforced:** the owner can edit their own rows, and the server cannot check that
application ids are real. These rows are device-reported and not tamper-proof. Unknown or missing time must
never be presented as idleness or unproductivity. No rating, category or recommendation exists in this slice.
