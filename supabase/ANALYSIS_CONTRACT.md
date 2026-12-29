# Log analysis: result schema and data contract

Version `log-rules/1`. Migration `20261202145926_analysis_windows_findings.sql`
(**applied 2026-12-02 to project `peicgddznzeumuftieok`; verified locally and live as recorded in `docs/history/status.md`**).

## What this is
While a work session is **RUNNING** and the employee has turned log monitoring
on, the agent reads approved system logs, combines them with its own telemetry,
analyses them **on the device** with fixed rules (no model, no cloud inference),
and uploads only the derived results below. No manager web portal exists yet; this
document is the contract for the monitoring views (Phase 3b).

## Linux journal source (the only implemented source)
- `journalctl` run as the employee, as a bounded subprocess (argument list, no
  shell; time, line and byte limits; locale pinned). It can read only what the
  employee's account may read: the user journal always, the system journal only if
  the account is in `adm`/`systemd-journal`. No privilege escalation.
- Selected entries only: systemd message IDs for coredumps, abnormal exits, unit
  failures, restarts, sleep/resume, OOM kills; priority 0-3; NetworkManager and
  systemd-networkd connectivity messages. Nothing else is requested.
- Windows and macOS: reported `unavailable: not supported on this operating
  system yet`. No claim is made about them.

## Boundaries (enforced, tested)
Nothing is read before the employee enables monitoring **and** a session is
running. Reading stops at a break and at clock-out (final drain bounded by the
boundary time). Nothing is back-filled after a break, resume, restart, recovery
or reconnect: each interval starts at "now". A pending recovery notice blocks it.
Disabling takes effect at once.

## Never read or kept
Keystrokes, clipboard, passwords, shell history, terminal contents, messages,
email, document or browser contents, URLs and query strings, command-line
arguments, tokens, cookies, environment. Only an allowlist of journal fields is
requested. The message text is used on the device for classification by fixed
patterns and is then discarded. **Application names are uploaded only if the
employee listed them** (`logs.approved-apps`, exact lowercase match); anything
else is counted as `OTHER_ERROR` with no name. Limitation: exact match means an
approved name that is itself a username or a path-like label would be uploaded.

## Uploaded tables
`analysis_windows` (one row per closed window, plus one `session` summary row) and
`analysis_findings` (children of a window). Written by the employee's device with
the employee's own sign-in; the server binds each row to the session's employee,
workspace, tenant and device. Rows are upserted by stable id, so a retry never
duplicates and a replay never double-counts.

| Window field | Meaning |
|---|---|
| `id`, `session_id` | stable id (hash of session, interval, window start); session |
| `scope` | `window` (about 60 s, wall-minute aligned) or `session` (summary) |
| `window_start`, `window_end` | UTC instants |
| `analysis_version` | `log-rules/1` |
| `partial`, `end_reason` | ended early: break, clock-out, agent stop, interruption |
| `measurements` | counts per category, approved-app counts, resource samples, blocker time (union of overlapping intervals; never double-counted), late/duplicate/filtered/malformed/oversize/stale/dropped counts, clock-skew notes |
| `coverage` | observed time (monotonic), ratio 0-1, per-source state, wall-vs-monotonic gaps |

| Finding field | Meaning |
|---|---|
| `id`, `window_id`, `session_id` | stable ids |
| `rule_id` | `LOG-CRASH-REPEAT`, `LOG-RESTART-LOOP`, `LOG-APP-ERROR-BURST`, `LOG-RESOURCE-PRESSURE`, `LOG-PRESSURE-WITH-ERRORS`, `LOG-CONNECTIVITY-INTERRUPTION`, `LOG-SYSTEM-SUSPEND`, `LOG-COVERAGE-INCOMPLETE`, `LOG-SOURCE-UNAVAILABLE`, `LOG-DROPPED-EVENTS`, `LOG-OUTPUT-NOT-AVAILABLE`, `LOG-COVERAGE-SESSION` |
| `kind` | `observation` (counted fact) or `interpretation` (worded as coincidence, never cause) |
| `dimension` | `device_efficiency`, `work_pattern`, `monitoring_quality`, `output` |
| `severity` | `info`, `notice`, `warning` |
| `identifier` | an approved application name, or null |
| `evidence_quality` | `sufficient` (coverage >= 0.9 and complete), `limited` (>= 0.5), `insufficient`. Rule-based; **not a probability** |
| `evidence`, `coverage` | the supporting counts/values and the input coverage |
| `explanation`, `limitations` | fixed-template plain language; at most 1000 characters each |

## What the server enforces, and what the owner may still edit
Enforced for every insert and update (restrictive policies, tested live with ordinary client tokens): the
window's session, employee, workspace, tenant **and device** must equal the session's own; a finding's
window must have the same session, employee, workspace and tenant as the finding; `scope`, `kind`,
`dimension`, `severity`, `evidence_quality` take only the listed values; rule ids look like `LOG-...`;
text and JSON sizes are capped; clients can neither delete nor truncate.
**Not enforced, and owner-editable:** the employee can rewrite any column of their own rows that still
satisfies the above, including `measurements`, `coverage`, `explanation` and `severity`, and can attach a
finding to another window of the same session (observed and classified as permitted on 2026-12-02). The
server does not tie a rule to a scope, a finding's time range to its window's, or counts to events. These
rows are **device-reported and owner-editable: they are not immutable and not tamper-proof**, and no claim of
integrity is made.

## What is deliberately absent
No productivity score, rank, or "efficiency %". Low CPU, idle time or missing logs
never produce a finding about the employee's work. Task efficiency is reported as
`LOG-OUTPUT-NOT-AVAILABLE`: insufficient evidence, because logs say nothing about
output. Findings describe the **device**: crashes, restarts, pressure, outages,
suspends, and how complete the observation was.

## Upload timing (decision)
**Delayed**: analysis uploads after clock-out with the rest of the session, through
the existing outbox and uploader (closed sessions only). Open-session upload
would need an uploader that handles open sessions; not built. Until then the
latest findings are visible on the device (`keyring findings`, the window) during
the session. Results wait encrypted locally (AES-GCM, `telemetry/<session>/analysis.jsonl`;
the open-window snapshot is `analysis-open.json`) and are deleted only after the
server confirms the whole session. Storage is capped; a full store drops new
windows and says so in the status.

## Trust
Log entries can be produced by the employee's own processes (`logger`) and the
rows are written with the employee's own credentials. This data is a **record
from the device, not proof**. It is not tamper-proof and must not be used alone
for a consequential decision. Coverage and dropped counts are included so a
reader can see what the rules did not see.

## For anyone presenting these results (Phase 3b)
Keep three things apart on every screen and export:
1. **Technical device and application observations**: counted facts (`kind=observation`) and
   coincidence-worded interpretations (`kind=interpretation`), each with its `evidence_quality`,
   `evidence` and `limitations`.
2. **Monitoring gaps and unavailable sources**: `coverage` below 1, partial windows, `LOG-COVERAGE-*`,
   `LOG-SOURCE-UNAVAILABLE`, `LOG-DROPPED-EVENTS`. Show them as "not observed", never as zero events.
3. **Employee output**, which these logs do not establish. `LOG-OUTPUT-NOT-AVAILABLE` marks this. Do not
   compute or display a productivity score, a ranking or an efficiency figure from this data.
Results reach the server only after clock-out, so a viewer sees finished sessions, not live status.
