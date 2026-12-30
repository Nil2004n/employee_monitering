# Monitoring read contract: sessions, breaks and timesheets (Phase 3b slice 1; **applied to the hosted project 2026-12-05**)

Migration `migrations/20261205000000_monitoring_sessions.sql` (hosted version `20261205050657`; depends on `20261204000000_workspace_hub.sql`). Web: `web/time.js`. Synthetic data and local verification; hosted application recorded in `docs/supabase/DATABASE.md`.
No endpoint change: the agent and its data contracts are untouched. **Hub membership and announcement rights grant no monitoring access**; this contract defines it separately.

## Who may read what
| Reader | Sessions, breaks, timesheets |
|---|---|
| The employee | their **own** sessions (any workspace they recorded in) |
| A manager of workspace W | sessions that **record workspace W** (`work_sessions.workspace_id = W`) for employees who are **current members of W** |
| A manager, for the same employee's sessions recorded in another workspace | **nothing**: the rule follows the record's workspace, not the person |
| A manager in A who is only an employee in B | own records in B; no manager reads in B |
| A same-workspace peer, a same-tenant outsider, another tenant, a signed-in user with no employee record, anonymous | nothing |
A workspace or session id that does not exist is answered like one the caller may not read (`insufficient_privilege`). Offboarding: once an employee is no longer a member of W, W's manager can no longer read their W sessions; the employee keeps their own.
**One rule** (`mon_can_read(workspace, employee)`): the caller is that employee, **or** the caller is a manager of the workspace **and** the employee is a current member of it; the employee's tenant must equal the workspace's. Everything below calls it.
**Smallest exposure:** no table policy on an older table changed and no client privilege added (a manager still cannot `select` a peer's `work_sessions`, `session_events`, `telemetry_samples` or `devices`; tested). Reads go through `SECURITY DEFINER` functions with an empty `search_path`
and an explicit caller check, returning only what a page needs: no device or storage ids, no object paths. **Decisions:** the device **hostname** is shown as a label to the employee and their manager; the employee's **break note** (free text they typed) is shown only to the employee (managers see that a break happened);
the agent's own interruption note is shown to both; the employee's email is shown to those allowed to read the record.

## API (all read-only; signed-in users only)
`mon_workspace_context(ws)` timezone, manager flag, own employee id (members only) · `mon_sessions(ws, employee, from?, to?, limit=25, before?)` newest first, keyset pagination, `limit` 1 to 100, a date range of at most 92 days ·
`mon_session_detail(session)` events, segments, totals, daily split, coverage · `mon_timesheet(ws, employee, from, to)` daily rows for at most 62 days; **only days with records are returned**: a missing day means "no records", never zero work.
Internal helpers (`mon_can_read`, `mon_session_segments`, `mon_day_split`, ...) are executable by nobody but the definer functions. `workspace_settings` is owner-provisioned and unreadable by clients. Nothing here starts, stops, resumes or recovers a session.

## What the numbers mean
From the session's own events only (device-reported, owner-editable, not tamper-proof):
- **Work** = clock-in or resume until break start or clock-out. **Break** = break start until resume (or clock-out): never work.
- **Known interruption:** the agent writes `RECOVERY_ACK` with a note `collection interrupted after <instant>; the gap was not recorded`. The work segment ends at that instant; the gap until the acknowledgement is an *interruption* and is **not work**.
- **Interruption of unknown length** (`... after an unknown time ...`): the work segment is left as recorded and **flagged**, not deducted (a guess would be an invention). The page says the total may include time not worked.
- **No clock-out:** the session is `open`. Its end is **never invented**; the open time is **not counted**, and the page says the session may still be running or its upload may be pending.
- A clock-out column that disagrees with the events is shown as `inconsistent`; totals use the events.
- **Difference from the rating:** `RatingEngine.runningMs` (the *eligible running time* behind the activity-based rating's coverage) ignores `RECOVERY_ACK`, so it treats an interruption as running. That quantity is a coverage denominator, not a timesheet, and is unchanged; the timesheet here subtracts known gaps as the brief requires.
**Recorded time vs monitoring coverage.** Coverage = work minutes that contain at least one device sample (`sampled_minutes` of `work_minutes`) and the sample count. It is shown apart from time and **never** changes a total: missing samples are not zero activity, and a thin record keeps its full recorded time. Coverage is not output.
**Observation vs receipt.** Clock and event times are device time; `received_at` is when the server first stored the record (uploads happen after clock-out). The pages say they are not a live feed and show nobody as offline because data is late.

## Workspace timezone and day boundaries
`workspace_settings.timezone` (an IANA name validated by the database; default `UTC`; **owner-provisioned**, no client write). A "day" is a local day in that zone, computed in SQL so daylight saving is handled by the database: a segment is cut at local midnights, and a 23- or 25-hour day is exactly that long. Tested: a session across midnight splits 1 h 30 min / 1 h 15 min; a 4 h session across the 2026-03-29
Europe/Berlin change is 4 h of real time on one 23-hour day (clock times show CET then CEST). Pages format every time in the workspace zone, never the viewer's. Daily totals are computed on read, so changing a workspace's timezone re-buckets history; nothing is stored per day.

## States shown, and not shown
Distinct: *no sessions yet* / *no sessions in this range* (nothing uploaded, not zero work) / *day with no records* (absent) / *open: no clock-out recorded* / *interruption excluded* / *interruption of unknown length* / *no samples recorded* / *access refused* / *loading* / *error*.
Not shown: online or offline or inactive labels, scores, rankings, or any "performance" or "output" language.

## Not in this slice (later 3b increments, each with its own access rule and tests)
CPU/RAM charts and probe observations, the private screenshot timeline and viewer, log findings, app/domain/idle durations and the app-category rating, weekly timesheets. **Chromium domain upload was not verified live in Phase A.** Endpoint follow-up (separate, not bundled): the interruption's start is only in the `RECOVERY_ACK` note text; a structured interruption event would remove that parsing.

## Verification and approvals
Local only: SQL `monitoring_isolation.sql` 95 checks (exact figures for each hard time case; five deliberate weakenings caught) on PostgreSQL 18.4 and **17.11**, all suites 400 PASS; HTTP 12 tests through the local gateway; real Chromium 41 checks (manager and employee journeys, address-bar tampering, keyboard focus, 1280 px and 390 px layouts). **Not hosted-verified.**
Needs separate approval (nothing applied): applying this migration (adds `workspace_settings` and 11 functions; no older table or policy changes); provisioning workspace timezones; a hosted-verification packet for Phase 3b (the Phase 3a packet, steps A to E, is untouched and still pending). The privacy, consent, retention and local-law review precedes any real person.

## Increment B and C: CPU/RAM series, probe observations, weekly timesheets, device context (migration `20261206000000_monitoring_telemetry.sql`, **prepared, not applied**)
Same caller rule as above, applied through the session: `mon_telemetry`, `mon_observations`, `mon_probe_summary` (a session the caller may not read yields nothing); `mon_devices(workspace, employee)`.
- **Series:** at most 240 buckets (default 96) of at least 1 minute; per bucket the sample count, CPU average and maximum (system CPU, %), memory average and total (bytes). **A bucket without samples is absent** (drawn as a hatched gap); a CPU or memory value that is null is *unavailable* and is never averaged in as zero
  (a bucket whose CPU values are all unavailable has a null average). `head_gap_ms` and `tail_gap_ms` show the stretch before the first and after the last sample (the **stale tail**; an open session has none and ends at its last sample, no clock-out invented). Breaks and interruptions are shaded bands. No samples at all is `no_records`, not a zero chart.
- **Probes:** kinds `processes`, `network`, `gpu`, `location`; statuses `OK`, `UNSUPPORTED`, `DENIED`, `FAILED` are shown apart. **Managers get aggregates only:** process count and CPU values (no process names), interface byte counters (cumulative; no per-process connections), GPU utilisation and VRAM, and for **location only the fact that a reading exists, never coordinates**. The employee sees their own full readings.
  `detail` is truncated to 200 characters. "Stale" is derived: the last OK reading of a probe ended more than 10 minutes before clock-out.
- **Weekly timesheet:** weeks run **Monday to Sunday** of workspace-local days; the week table and total are the **same `mon_timesheet` figures** summed (no second calculation), so every rule above holds (no invented clock-out, open time not counted, breaks and known interruptions excluded, unknown-length interruptions flagged, coverage never changes time). Tested across a Sunday-night session split at local midnight during daylight saving.
- **Device context:** only devices that recorded sessions **in this workspace** (hostname, OS, session count, first and last use). A person's other devices and other workspaces are never listed; the device table itself stays own-only.
- Verification: `monitoring_telemetry_isolation.sql` 50 checks (three deliberate weakenings caught), HTTP 7 tests, real Chromium 27 checks. Local only; not hosted-verified.

## Increments D, E, F: screenshots, log findings, app/domain activity and rating (migration `20261207000000_monitoring_evidence.sql`, applied to the hosted project on 2026-12-05)
**One caller rule** (the session rule above) for all of it, and **attribution fails closed**: these tables carry their own tenant, workspace and employee columns; a row is shown only if every one equals the session's. A row with a missing or different binding is excluded, **counted** (`excluded_*`) and the page says
so as a limitation; it never grants access to anything else.
- **Screenshots, metadata and object authorized separately.** `mon_screenshots` lists attributed screenshots (time, size, state; at most 48 per page, keyset) with **no storage path**. `mon_screenshot_ref` returns the path of **one** screenshot only after the same check. The bytes sit behind an added `storage.objects` SELECT policy (`evidence_workspace_read`) that runs
  `mon_can_read_object(name)` on the object **name itself**, so a request that never calls the metadata API is still authorized (tested both ways). The `evidence` bucket stays private; no signed link is issued: the viewer fetches each image with the user's own token, so **every view is re-authorized and revocation applies to the next request** (an image already displayed stays in the page
  until it is closed or reloaded; a signed link, if adopted later, would stay valid until it expires regardless of revocation, so it would need a lifetime of about a minute). The employee's own folder keeps the existing owner policy, so an employee can still read their own objects, attributed or not. **Retention is not enforced server-side** (unchanged from `docs/supabase/contracts/SCREENSHOTS.md`).
  The **hosted screenshot viewer is enabled** (owner decision 2026-12-05): the generated `hosted-test` configuration sets `features.screenshots = true`, and the viewer fetches an image only when the database already allows that reader (same storage policy, with the user's own sign-in, per-image on demand). Displaying the viewer adds no access: the storage policy `evidence_workspace_read` (applied hosted) lets the Owner and Admins who have monitoring access, of the workspace a session was recorded in, read a current member's images through the API. The current agent screenshot disclosure (`screenshots/4`, see `docs/supabase/contracts/SCREENSHOTS.md`) states this, and an opt-in under an earlier wording must be renewed.
- **Log findings** (`mon_findings`): per finding its rule, kind (**observed** vs **inferred**, the latter worded as coincidence), dimension, severity, evidence quality (`sufficient`, `limited`, `insufficient`), supporting counts, input coverage, limitations and server receipt time; a summary of the analysed windows (count, observed against window time, average and lowest coverage, complete windows, **source availability** per source).
  States are distinct: `no_records` (nothing was analysed or uploaded) is not `no_findings` (analysis ran, nothing found, shown with its coverage) and not `insufficient`. Output is `LOG-OUTPUT-NOT-AVAILABLE`: logs do not establish output.
- **Activity** (`mon_activity`): the four classes of observed time (below the idle threshold, idle, unknown, unobserved), the time observed with every enabled signal, top 20 applications and top 20 domains by observed time with durations by class, sources, threshold and what was enabled. Domain detail refines browser time and adds none. **Chromium domain upload was not verified live (Phase A); the page says so.**
- **Rating** (`mon_rating`): the app-category rating of `activity-rating/1` with formula and policy versions, policy source, role, **both coverage figures with their minimums**, and the durations behind it. **No rating is `no_rating` (never zero)**; an insufficient one has a null number and its reason. No ranking, score of performance or recommendation; no policy editor or delivery. Device-reported, owner-editable, not tamper-proof.
- Direct table access is unchanged (own-only). Verification: `monitoring_evidence_isolation.sql` 77 checks (attribution, object policy, revocation; four deliberate weakenings caught), HTTP 7 tests (including direct object requests), real Chromium 27 checks. The object tests use the **local Storage emulation** of the demo gateway (the database's own row-level security on `storage.objects`, as Storage uses); that is not the hosted Storage service. Not hosted-verified.


## Related contracts
Tasks and private reviews: `docs/supabase/contracts/TASKS_CONTRACT.md`. Profile and portfolio: `docs/supabase/contracts/PORTFOLIO_CONTRACT.md`. Hosted-verification drafts for 3b, 3c, 3d (not approved): `docs/supabase/records/PHASE3_HOSTED_VERIFICATION_DRAFTS.md`.

## Live evidence, minute batches, IST display, receipt times (release candidate; migration `20261214000000_live_evidence.sql`, **prepared, not applied**)
Full contract: `docs/supabase/contracts/LIVE_EVIDENCE_CONTRACT.md`. Rollout gate: `docs/supabase/records/HOSTED_RELEASE_PACKET_LIVE_EVIDENCE.md`. In short: opt-in (separate versioned consents `live-evidence/1`, `live-screenshots/1`), evidence filed by the UTC minute it was **observed**, server receipt time shown separately, finished sessions immutable, `mon_telemetry.received_at` corrected to the samples' real arrival, readers unchanged (the person; Owner/Admin with monitoring access), all times displayed in IST while stored in UTC.
