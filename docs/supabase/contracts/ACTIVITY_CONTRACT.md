# Work-activity evidence: application usage, idle time and input recency (Phase 2B-1 first slice)

Version `activity/3` (column names distinguish below-threshold time from actual input). Migration `20261203105755_activity_windows.sql (applied 2026-12-03; formerly 20261203000000)`
(**prepared locally, NOT applied**; applying needs explicit approval). Covers F1 (foreground application),
F2 (browser domains, Chromium), F3 (idle time) and F4 (input recency). Not yet implemented: F5 (category policy and
rating), F6 (screenshot completion). This contract does not change what `docs/supabase/contracts/ANALYSIS_CONTRACT.md` findings mean.

## Three separate consents
- **Activity** (`keyring activity on`): idle time and input recency. Disclosure `work-activity/2`.
- **Applications** (`keyring apps on`): the foreground application. Disclosure `app-usage/2:<mode>[:<list checksum>]`.
- **Browser domains** (`keyring domains on`): the registrable domain of the foreground browser's active tab.
  Disclosure `domain-usage/1:<mode>[:<list checksum>]`. Needs application monitoring on as well.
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
`app_unknown_ms`, `fully_observed_ms`, `app_ms` (`{"<app id>": {below_threshold_ms, idle_ms, unclassified_ms}}`), `domains_enabled`,
`browser_domain_unavailable_ms`, `domain_ms` (same shape, keyed by domain), `browser_apps` (the already-mapped ids of
applications that were browsers in the window, used for the domain-over-app rule in the rating), `source`,
`source_state`, `app_source`, `app_source_state` (`ok|unsupported|denied|failed|mixed|none|off`),
`idle_threshold_ms`, `sample_ms`, `activity_version`, `updated_at`. Ids are stable hashes of session, interval
and window start, so retries and replays upsert and never double-count. Missing rows mean **not observed**.
Pending windows are stored encrypted (`telemetry/<session>/activity.jsonl`, bounded by the local evidence cap),
uploaded after clock-out, and deleted locally only after the server confirmed the whole session.

## Browser domains (F2)
- **Path:** a Chromium extension (`extension/chromium/`) that the employee loads and registers
  (`keyring browser install --extension-id ID`, one explicit id) reduces the active tab's address to its
  registrable domain **inside the browser** (bundled Public Suffix List, ICANN section) and sends only
  `{focused, domain, reason}` through native messaging to the `com.keyring.domain` host, which forwards over the
  agent's private socket (`SO_PEERCRED`-checked). No port is opened. The agent **re-validates** and refuses anything
  that is not a bare domain (URLs, paths, ports, IPs, credentials); only the last report is kept, in memory.
- **Eligibility:** private windows (extension not allowed there), non-web pages, IPs and single-label hosts yield no
  domain. A report is attributed only while measuring is running, the foreground app (raw id, internal) is in
  `activity.browsers` (default `google-chrome,chromium,chromium-browser`), the report says the browser window is
  focused, and it is at most **15 s old**. Otherwise the span counts as `browser_domain_unavailable_ms` and application
  tracking continues unchanged. Reports outside a measured interval are discarded (no back-fill).
- **Attribution:** domain detail **refines** the browser's app time of the same span (`domain_ms` per domain, same
  three classes as `app_ms`); it never adds time: the sum of `domain_ms` plus `browser_domain_unavailable_ms` never
  exceeds the browser's `app_ms`.
- **Naming:** like applications, default `activity.domain-names=allowlist` (`activity.approved-domains`; others `OTHER`
  before storage), `named` is an explicit opt-in with a matching disclosure and consent.
- **Trust:** any process of the same user can talk to the agent socket, so a domain report is device-reported like
  every other field here; it is not authenticated beyond the OS user.

## Never collected or uploaded
Key identity or content, which button, clipboard, passwords, pointer position or path, window titles, file or
document names, command lines, paths, URLs, page or screen contents. No input event is counted or stored. A
source's error text is not stored (only its fixed state).

## Database structure checks (Option B, local-tested)
`app_ms` and `domain_ms` must be JSON objects of at most 21 entries whose keys are `OTHER` or an identifier (apps:
`[a-z0-9][a-z0-9._-]{0,63}`) or a dotted domain (`label.label...`, lowercase, at most 11 labels), and whose values are
objects with exactly `below_threshold_ms`, `idle_ms`, `unclassified_ms`, each a non-negative **integer** not above the
window's length (+1 s). `browser_apps` is an array of at most 8 such identifiers. `source` and `app_source` must be one
of the agent's tool labels (or `none`/`off`); `activity_version` must be `activity/3`. Therefore URLs, paths, ports, titles
with spaces, fractional, negative or text durations, and extra members are rejected. **Limits:** these are shape checks;
they do not prove a key is an approved application or domain, and identifier-shaped free text (for example
`bank-statement-2026-march`) passes. The total of the per-application seconds is not tied to the window.

## Trust and server enforcement
Same model as `docs/supabase/contracts/ANALYSIS_CONTRACT.md`: a row's session, employee, workspace, tenant and device must equal the
session's own (restrictive policies, tested on a local database); enumerated states; non-negative durations;
observed times cannot exceed the window; `app_ms` and `domain_ms` must be JSON objects under 6000 characters; no DELETE or
TRUNCATE for clients. **Owner edits and rebinds that remain permitted:** the owner can edit any column of their own rows that still satisfies
the checks (durations, ids, flags, times), can move a row to another of their **own** sessions with the same bindings, and
can change the row `id`; they cannot bind a row to anyone else's session, employee, workspace, tenant or device. **Not
enforced:** that application ids are real or approved. These rows are device-reported and not tamper-proof. Unknown or missing time must
never be presented as idleness or unproductivity. No rating, category or recommendation exists in this slice.
