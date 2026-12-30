# Live evidence: one-minute batches, IST display, receipt times (release candidate)

Status: implemented and tested locally; the migration was applied to the hosted project on 2026-12-05 with owner approval (see `docs/supabase/DATABASE.md`). Hosted behavioural verification, the portal deploy, agent rollout and synthetic pilot remain gated; see `docs/supabase/records/HOSTED_RELEASE_PACKET_LIVE_EVIDENCE.md`.

## 1. Data contract (this is not an HTTP header)
"Specific header timestamp" is interpreted as a **batch timestamp plus each record's own observation timestamp**. The repository equivalents:

| Field | Where | Meaning |
|---|---|---|
| `session_id`, `workspace_id` (and `tenant_id`, `employee_id`) | `evidence_batches` | Which session and workspace the batch belongs to. Must match the session row (RLS check). |
| `id` (stable batch id) | `evidence_batches.id` | `UUID.nameUUIDFromBytes("keyring-batch/1:<session>:<minute_start_ms>")`. The same session and minute always give the same id, so retries and the final upload write the same row. |
| `minute_start`, `minute_end` | `evidence_batches` | UTC window `[start, end)`, exactly one minute, aligned to the minute (CHECK constraints). |
| observed/captured time | each record: `telemetry_samples.at`, `observations.at`, `activity_windows.window_start`, `analysis_windows.window_start`, `screenshots.at` | When the device observed it. Never changed by a retry or a late arrival. A record belongs to the minute of its observed time (windows: of their start). |
| server receipt time | `created_at` (server default `now()`) on every row, including the batch | When the server received the row. Distinct from device time. `evidence_batches.created_at` is the first successful receipt of that minute and is never overwritten (the agent does not send it). |
| `counts`, `meta` | `evidence_batches` | Numbers per kind (`telemetry`, `probes`, `activity`, `logs`, `findings`, `screenshots`) and e.g. `screenshot_interval_sec`. Never content. |

Existing "received" semantics that were wrong and are corrected (migration `20261214`): `mon_telemetry.received_at` used to be the **session row's** `created_at`, so the page said "received by the server 09:12 (after clock-out)" while the samples had arrived at 09:15. It is now `max(created_at)` of the samples (and `first_received_at`), or null when there are none (nothing is invented). The session page's own field is relabelled "Session record first received" and says whether that was while the session ran (a live update) or after clock-out, computed from the two timestamps.

The batch minute heading is shown in IST: observations from 09:12:00 through 09:12:59 UTC are under **14:42 IST**.

## 2. Agent behaviour
* **Off by default.** Two further, separate, versioned consents (neither is implied by `live on`, by an after-clock-out screenshot opt-in, or by any collector consent): `keyring live-evidence on` (`live-evidence/1`) and `keyring live-screenshots on` (`live-screenshots/1`, also requires the existing screenshots consent). Each applies from the **next clock-in**; screenshots only if captured after that consent. `off` stops further sends at once; nothing already received is retracted.
* **What is sent:** only records that a collector the person already enabled has stored: CPU/RAM, probe summaries, activity (app/domain) windows, log-analysis windows and their findings; screenshots only with the second consent. **Not sent:** break reasons (after clock-out, unchanged), raw journal text, URLs/paths/titles, anything from a collector that is off. Lifecycle events stay on the existing `live on` path and are not delayed by the batch timer.
* **Cadence:** completed minutes are attempted about every 60 s while the session runs; the remainder (including the last partial minute) at clock-out. Never promised to the second. Offline: batches wait; backoff 5 s doubling to 5 min; at most 10 minutes per attempt (a longer backlog catches up over later attempts or goes with the final upload). Capture frequency is unchanged.
* **Durability:** evidence stays in the local encrypted store until the **final upload confirms** (then `deleteSession`, as before). A small journal (`<profile>/live/<session>.evidence.json`) records which minutes the server acknowledged; a damaged journal only causes re-sending (idempotent). Crash/restart resumes from the journal.
* **Order and partial failure:** records first, then the batch row, so a batch row means its records arrived. A screenshot object is stored before its metadata row; if the object upload fails, no metadata and no batch row are written, so the viewer can never list an unusable image. Retries re-send the same ids.
* **Reconciliation:** the final after-clock-out upload re-sends the same record ids (merge), adds break reasons, and writes batch rows for minutes not acknowledged live. A trigger (`work_sessions_keep_final`) makes a finished session immutable in `clock_in_at`/`clock_out_at`, so a delayed live update carrying an open copy cannot reopen it. The agent also skips sessions already uploaded in full.
* **Clock skew:** a record whose device time falls outside the session's minutes is not filed in any live minute; it still arrives with the final upload. Server receipt times are the server clock.
* **Old schema:** the agent probes `mon_batches_supported()` once per 10 minutes. HTTP 404 means the migration is not applied: live evidence reports `UNSUPPORTED`, sends nothing live, and the after-clock-out path is untouched. A final upload never fails because of this.
* **Old agents** keep working unchanged; they never write batch rows. The web app lists no minutes for their sessions and says so.

## 3. Server and web
* `evidence_batches` (RLS: the employee reads/writes only their own, attributed to the session's own employee/workspace/tenant; no client DELETE or TRUNCATE).
* `mon_minutes(session)` returns the batches to anyone who may read the session (same rule: the person, or an Owner/Admin **with monitoring access** of that workspace for a current member). `received_live` = received before the session finished.
* Screenshots: Storage policy unchanged (`evidence_workspace_read` via `mon_can_read_object`, plus the owner folder policy). `mon_screenshot_ref` now also returns `received_at` and `object_present`; the viewer distinguishes: no captures (with the short-session explanation), upload pending/failed, record without object ("never stored", not a permission problem), permission denied, object not found.
* Web: everything is displayed in **IST (Asia/Kolkata)** and labelled; instants stay UTC in the API. The workspace timezone only decides which day or week a timesheet total belongs to; when the two differ both are named on the page. Task deadlines keep their own (workspace) semantics. No bulk change of any workspace setting.
* Polling (Live board): one timer at most, 20 s, nothing requested while the tab is hidden, one refresh when it becomes visible, stops when the page leaves the screen or access is refused; testable with a fake clock.

## 4. Compatibility order
1. Apply `20261214` (additive; old agents and the current web keep working; the web already tolerates a missing `mon_minutes`).
2. Ship the web (handles both schemas).
3. Ship the agent (handles both schemas; stays off until each person opts in).
`20261213` (live board) is independent: apply it only if the Live tab is wanted. Neither the agent nor the web ever runs a migration.
