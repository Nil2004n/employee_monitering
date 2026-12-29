# docs/history/plan.md — eight-phase plan and checklists

> **Orientation (2026-12-29):** this is the original phase plan and checklists; most of it is built. The live to-do list is `docs/pending.md`. Current architecture: `docs/ARCHITECTURE.md`.

> Phase 1 text below is historical; its live checks were largely completed in
> Phase 2 (see docs/history/status.md).
>
> **PHASE 1 CLOSED 2026-11-30: IMPLEMENTATION COMPLETE — LIVE INTEGRATION
> VERIFICATION PENDING.** All Milestone A–D work is implemented and locally
> verified (`mvn test`: 76 run, 0 failures). No live Supabase writes were made;
> no live success is claimed. Remaining Phase 1 items are human-gated live
> acceptance checks (see docs/history/status.md §C). No Phase 2 work begins here.

> Note (discrepancy record): the repo contained no prior plan/status/architecture
> docs, only `LICENSE`, `.mcp.json`, `.claude/`. This file starts the plan from the
> Phase 1 owner prompt. Java replaces C++; JavaFX UI is included from Phase 1.

## Phases (revised 2026-12-03)

| # | Phase | State |
|---|---|---|
| 1 | First working Java employee app and Supabase uploads | closed 2026-11-30 |
| 2 | Independent agent, automatic sync, recovery, protected storage, collectors; log monitoring and on-device analysis | closed (Linux; see `docs/history/status.md`) |
| 2B | Remaining endpoint features: 2B-1 work-activity evidence (F1-F6) | recorded 2026-12-03; F1-F5 implemented locally and F6 for X11 (migration prepared, not applied; Wayland, macOS, multi-display, server retention and real policies pending) |
| 3a | Workspace hub: web login, roles, join code, people, announcements | **built and verified locally on synthetic data (2026-12-03); migration prepared, not applied**; join code/invite deferred; see `docs/supabase/contracts/HUB_CONTRACT.md` and `docs/web/README.md` |
| 3b | Monitoring views: employees, devices, sessions, timesheets, telemetry, screenshots, findings | **slice 1 (sessions, breaks, daily timesheets; workspace-scoped access) built and verified locally, migration prepared, not applied**; charts, screenshots, findings, app/domain/rating views pending; see `docs/supabase/contracts/MONITORING_CONTRACT.md` |
| 3c | Tasks and review: tasks, submissions, private review feedback | planned; not started |
| 3d | Portfolio: private profile, opt-in public section | planned; boundary with Phases 4 and 5 below |
| 4 | Project and workspace administration (projects, teams, `workspace_type` settings, cohort features if chosen) | later |
| 5 | Git and project integrations (PR/commit links to tasks and portfolio) | later |
| 6 | Analytics and Bedrock reports | later |
| 7 | Super-admin console and billing | later |
| 8 | Production hardening, signing, auto-update | later |

Phase 3 is a **work-management portal for teams**, not a "dashboard": a class-hub model (workspace
with a join code, announcements, tasks, submissions, private review feedback) plus a portfolio model
(employee profile of verified, opt-in project work). Monitoring evidence from the agent is shown as
**context** next to that work, never as the measure of it.

Historical Phase 1 and Phase 2 checklists follow further down.

## Phase 2B: remaining endpoint features

### Phase 2B-1: work-activity evidence (owner-supplied 2026-12-03)

**Decision reversal (owner, 2026-12-03).** The earlier rule "no productivity score, rank or efficiency
figure" is **reversed for this feature set only** (F5 below). It still applies to the log-analysis
findings (`docs/supabase/contracts/ANALYSIS_CONTRACT.md`, `LOG-OUTPUT-NOT-AVAILABLE`), which describe the device and say
nothing about output, and to any numeric employee ranking or leaderboard (still out of scope). A rating
exists only as the transparent, versioned, coverage-gated "activity-based rating" defined in F5.

**Privacy constraints (apply to F1-F6).**
- Collect only while a session is RUNNING, bound to the signed-in employee, and not pending recovery. Stop at
  break and clock-out. No back-fill.
- Explicit consent with a disclosure listing exactly what is collected, reusing the existing monitoring
  consent pattern. Off until enabled; consent is valid only for the exact disclosure text shown.
- Never record keystroke content, key identity, clipboard, passwords, cursor paths, full URLs, query strings
  or page contents. Input hooks, if ever used, count events only and discard details at once.
- Unsupported, denied and failed are reported as such. Missing data is never idleness or unproductivity.
- Pending evidence is encrypted by the existing storage; ids are stable and uploads retry-safe. No weakened
  RLS and no service-role credentials.
- No claim for Windows, macOS or Wayland until run there.
  (Update 2026-12-12: an experimental Windows implementation exists and passes CI on GitHub Actions Windows runners, but nothing is claimed for Windows until it runs on a real desktop; see `docs/platforms/cross_platform_implementation_status.md`.)
- Ratings and findings are device-reported and owner-editable, not tamper-proof.

| # | Feature | Why | Dependencies | Acceptance check | Blocks Phase 3? |
|---|---|---|---|---|---|
| F1 | Active application usage | Context for how working time was spent | Separate consent; X11 foreground source; category policy (F5) for any rating | **Slice 1 implemented locally (Linux/X11):** normalized foreground app id per minute, no titles; separate consent; naming default `allowlist` (`named` opt-in); canary tests; see `docs/supabase/contracts/ACTIVITY_CONTRACT.md` | Blocks 3b views of it; not 3a |
| F2 | Browser domain usage | Domain-level context without URLs | F1; Chromium extension with native messaging to the protected agent path; explicit extension id | **Implemented locally (Chromium 149, Linux/X11):** domain reduced inside the extension, agent re-validates, private and non-web excluded, unavailable when stale or unfocused, refines app time only; Firefox and other browsers not implemented | Blocks 3b views of it; not 3a |
| F3 | Idle time | Separate active from idle time honestly | Consent; an idle-time source | **Implemented locally (Linux/X11):** 5-minute default threshold; active, idle, unknown and unobserved kept apart; break never idle; unsupported/denied/failed reported | Blocks 3b views of it; not 3a |
| F4 | Input recency | A coarse recency signal without a hook | F3 source | **Implemented locally:** share of observed time below the idle threshold; not an input count or a measure of work; no native hook | Blocks 3b views of it; not 3a |
| F5 | Transparent productivity rating | A manager-readable, explainable rating over categorized active time | F1-F4; versioned category policy per workspace with role overrides (managers own it in Phase 3a; synthetic policies in Phase 2B) | **Implemented locally** (`docs/supabase/contracts/RATING_CONTRACT.md`, synthetic local policy only, no editor): `100 x productive / (productive + neutral + unproductive)` over observed, categorized active time; insufficient data below 80% observed and 80% categorized; formula, policy and role stored beside the result; label "activity-based rating" | Blocks 3b rating display; not 3a |
| F6 | Screenshot completion | Current capture is X11 Robot, one display | Existing screenshot pipeline | **X11 reliability implemented locally** (`docs/supabase/contracts/SCREENSHOTS.md`): own consent, display pinning and pause, honest states, frame validation, optional pixelation before encoding; Wayland, macOS, multi-display and server retention pending. Original order: validate X11 with an explicit display (changes, lock, denial, races, blank frames, recovery; pause when the display is gone, never switch silently), visible status, blur before persistence, retention record; then Wayland portal and macOS permission only where exercisable; multi-display stays pending | Does not block 3a; blocks full 3b screenshot viewer |

**Increments** (first slice done locally 2026-12-03, migration not applied; owner order now: slice 1 apps/idle/activity, then F2 domains (optional), F5 rating on synthetic policies, F6 screenshots). 1 record list and constraints (this text); 2 F3 idle and F4 activity (Linux X11); 3 F1 and F2;
4 F6; 5 F5 and its contract. Each ends with focused tests, regressions, a synthetic local demo, measured
overhead, doc update and a local commit. Migrations are prepared locally only; applying them, fixtures and
remote policy changes need separate approval; no `db push`.

**Decisions recorded for F3/F4 (increment 2).**
- *Idle source:* external, read-only command (`xprintidle`, or a configured equivalent) on X11, and the GNOME
  `org.gnome.Mutter.IdleMonitor` D-Bus interface where present. No Java dependency is added. Wayland
  `ext-idle-notify-v1` needs a native Wayland client and is **not implemented**: reported `unsupported`.
- *JNativeHook evaluated, not added.* It is a global keyboard and mouse hook: X11 only on Linux, needs the
  Accessibility permission on macOS, and carries a native library, i.e. it can observe key events. An idle-time
  source suffices for a first release, so input **event counts are not collected**; "activity level" is the
  fraction of observed seconds in which input was detected (the idle counter reset), bucketed. Revisit only
  with a documented need.
- *Time semantics:* time is "idle" only after the idle counter passes the threshold; earlier quiet time counts
  as active. This is a convention, not a measurement of effort.

### Verification debt (not features; see `docs/history/status.md` "Pending")
Genuine non-`adm` account; live system-journal coverage; sign-in and a full session with the owner's real
account; Windows and macOS runtime; live forged inserts into the older tables; Storage cross-access.
Separate least-privilege follow-up, **not authorized**: MAINTAIN on the 10 older tables for `anon` and
`authenticated`, and REFERENCES and TRIGGER for `anon`.

## Constraints the web layer must respect (apply to every Phase 3 stage)
1. Analysis findings are **device-reported and owner-editable, not tamper-proof**; label them so.
2. Logs do **not** establish employee output. Reviewed submissions (3c) do. No score, rank or leaderboard is
   derived from telemetry, screenshots or log findings. The only rating is the F5 "activity-based rating"
   (Phase 2B-1), shown with its inputs, version and coverage, never as "output" or "performance".
3. Analysis and evidence upload **after clock-out**. This is not a live feed. Show observation time and
   upload time separately, and never label an employee offline or inactive because server data is stale.
4. No claim of cross-platform verification: only Linux/X11 has been exercised.
5. Authorization is enforced in database policies or an authorized server path, never only in the UI.
   No service key in a browser; screenshots only by authorized, short-lived access.
6. **Unresolved prerequisite, not done:** privacy, consent, retention and local-law review before any
   real person is monitored. Data retention, disclosure and consent are undecided.
7. Web clock-in and clock-out do not exist; sessions remain controlled by the agent.

## Phase 3: work-management portal

**Open decision (pending owner confirmation; not decided here):** primary customer is companies,
cohorts, or both via a workspace-type setting. Recommendation: **companies first, with a
`workspace_type` field reserved** (no cohort-specific behaviour until chosen).

Existing server model (read from `0001`/`0002`, not assumed): `tenants`; `workspaces` (`code` unique);
`employees` (`auth_user_id`, `email`); `workspace_members (workspace_id, employee_id)` with **no role
column**; employees read only their own rows; no manager role or manager read policy; no join code
or invite, announcements, tasks, submissions or profiles exist. `workspaces.code` is used by the agent
at clock-in; do not treat it as a secret join credential without a decision.

> **Phase 3 status (2026-12-03):** 3a to 3d are implemented and verified **locally** (synthetic data); hosted verification is drafted (`docs/supabase/records/PHASE3_HOSTED_VERIFICATION_DRAFTS.md`) and **pending approval**, after the Phase 3a packet (revision 2a, steps A to E). Git/PR verification is Phase 5, project administration Phase 4; neither is started.

> **Proposal (not started):** optional in-session upload of session events only: `docs/supabase/records/IN_SESSION_UPLOAD_PROPOSAL.md`.

### 3a Workspace hub
- **Goal:** managers and employees sign in on the web and share a workspace.
- **Deliverables:** web login (email and password, same Supabase Auth users as the agent); two roles
  (manager, employee); join by code or invite link; people list; announcements feed.
- **Data and policy changes:** a minimal role on the membership (for example a `role` column with
  check `manager|employee`, default `employee`) rather than a new table; a separate join credential
  (expiring, revocable, hashed or random) distinct from `workspaces.code`; `announcements` table;
  helper functions (`security definer`, fixed `search_path`) for "is manager of workspace"; reserved
  `workspaces.workspace_type`. Every new table gets RLS, least-privilege grants and local isolation
  tests before any remote migration, and each remote step needs approval.
- **Acceptance (allowed):** a manager reads the people list and posts an announcement in their
  workspace; an employee reads announcements; a valid join code adds the caller as employee only.
- **Acceptance (denied):** an employee cannot post, edit or delete announcements, grant a role, or see
  other workspaces; a manager of A cannot read or write B; an expired, revoked or reused code fails;
  a user cannot promote themselves; anonymous access gets nothing. Tested with ordinary tokens.
- **Dependencies:** owner decisions (hosting, framework, company vs cohort); consent prerequisite
  (constraint 6) before real people are enrolled; agent sign-in unchanged.

**3a status (2026-12-03, local only).** Built: `web/` (sign-in, workspace landing page, People, announcements; plain ES modules, no
build step), migration `20261204000000_workspace_hub.sql` (prepared, **not applied**: role on memberships, helper functions,
`announcements`, `hub_*` functions) and tests (local SQL 305 PASS incl. 103 hub checks, 16 HTTP checks, 32 real-browser checks).
Roles are workspace-scoped and provisioned by the owner (no client path to roles or membership). The clock-in code is not a
credential; joining/invites are **designed but not built** (needs approval and the consent review). Not done: any remote step,
real GoTrue/PostgREST verification, hosting/framework decision, `workspace_type`. Open: see "Schema and operational changes that need
separate approval" in `docs/supabase/contracts/HUB_CONTRACT.md`.

### 3b Monitoring views
- **Goal:** managers see, as context, what the agent reported.
- **Deliverables:** employee list and detail; devices; sessions and breaks; basic timesheets (from
  `session_events`); CPU/RAM and probe views with explicit unavailable, denied and unsupported states;
  a private screenshot viewer; analysis findings with evidence quality, coverage and limitations as in
  `docs/supabase/contracts/ANALYSIS_CONTRACT.md` (device observations, monitoring gaps and employee output kept apart).
- **Data and policy changes:** manager **read** policies on `work_sessions`, `session_events`,
  `telemetry_samples`, `observations`, `screenshots`, `devices`, `analysis_*` scoped to workspaces they
  manage; screenshot access through a server path that issues short-lived signed access after checking
  role, workspace, and that `object_path` starts with the owner's auth UID and session (an employee
  can currently point a row at a colleague's object); no write access for managers.
- **Display rules:** show observation time and upload time separately; "last uploaded" never means
  "offline"; a gap is "not observed", never zero or idle; label every figure device-reported.
- **Acceptance (allowed):** a manager sees a managed employee's finished session, telemetry, a
  screenshot and findings with coverage; an employee still sees only their own.
- **Acceptance (denied):** a manager of another workspace and an employee peer get no rows and no
  screenshot bytes; a forged `object_path` is rejected; an expired signed link fails; there is no
  ranking or score anywhere.
- **Dependencies:** 3a roles; Phase 2 evidence formats; consent prerequisite.

### 3c Tasks and review
- **Goal:** work is judged by reviewed submissions, not telemetry.
- **Deliverables:** managers create tasks with deadlines and assign them; employees submit notes,
  links and files per task; managers review with a status (`submitted`, `needs_changes`, `accepted`) and
  private written feedback.
- **Data and policy changes:** `tasks`, `task_assignments`, `submissions` (with private storage for
  files), `reviews`; the review state and feedback are written only by managers of that workspace;
  the submitter can read feedback addressed to them; peers cannot.
- **Acceptance (allowed):** manager creates and assigns; assignee submits and sees their feedback;
  manager changes status.
- **Acceptance (denied):** a non-assignee cannot submit or read another's submission or feedback;
  an employee cannot change review status or edit feedback; no cross-workspace access; no numeric
  ranking, score or leaderboard exists in schema or UI.
- **Dependencies:** 3a roles; storage policy design for submission files.

### 3d Portfolio and Git (boundary stated)
- **Goal:** an employee profile showing verified, opt-in project work.
- **Deliverables (Phase 3):** a private profile section; an opt-in public section limited to
  **accepted** submissions the employee chooses to publish. Telemetry, screenshots and findings are
  never public by default and are not part of the public section.
- **Data and policy changes:** `profiles`, per-item visibility (default private), public read policy
  limited to opted-in accepted items.
- **Acceptance (allowed):** an employee publishes an accepted item and an anonymous reader sees only it.
- **Acceptance (denied):** anonymous and peers see no private item, no monitoring evidence, no
  unaccepted work; withdrawing consent removes it from the public view.
- **Boundary:** Git and PR linking to tasks is **Phase 5**. 3d may reserve a link field but must not
  claim verified code contributions until Phase 5 provides them. Project-level administration belongs
  to Phase 4.
- **Dependencies:** 3c accepted submissions; Phase 5 for Git verification.

### Out of scope for Phase 3
Billing, a super-admin console, AI reports, payroll, mobile apps, real-time dashboards, and web
clock-in and clock-out.

### Order of work
Resolve open decisions and the consent prerequisite → 3a → 3b → 3c → 3d. Each stage lands with local
isolation tests first; any remote migration, fixture or privilege change needs separate approval.

## Endpoint milestone — local log monitoring and on-device analysis (2026-12-02) — CLOSED
Implementation complete; Linux local/mock tests and executed live upload, isolation and replay checks
passed; remaining verification gaps are listed in `docs/history/status.md`. Next: resolve Phase 2B input, then Phase 3 (not started).
- [x] A: Linux journal adapter, cursors, rotation, boot change, oversize/malformed, bounded queues, RUNNING-only gating.
- [x] B: deterministic rules, windows (5 s refresh, 60 s final, partial at break/clock-out/stop), explainable findings, no score.
- [x] C: encrypted local persistence, outbox upload (delayed until clock-out), migration and RLS tests (local, then live).
- [x] D: `keyring monitor` / `keyring findings`, window controls, docs.
- [x] Apply the migration remotely (`20261202145926`) and verify a live upload and isolation (partly: see `docs/history/status.md` for what was not run).
- [ ] Open-session upload (needs an uploader for open sessions).
- [ ] Windows Event Log and macOS unified-log adapters.
- [ ] Manager view of these results (Phase 3b; see `docs/history/handover.md` for what the views must keep apart).
- [ ] Open verification: genuine non-`adm` account; live system-journal coverage; Windows/macOS; live inserts into older tables by a peer.

## Phase 2 checklist — closed out 2026-11-30 with verification pending

- [x] E: independent agent, clients, recovery, startup adapters (Linux).
- [x] F: automatic sync, backoff, partial state, offline authorization.
- [x] G: durable writes, encryption, migration, interruption handling (Linux).
- [x] H: collectors, screenshot checks, bundled packaging (Linux).
- [x] Live: migrations applied; upload, retrieval, replay, refresh, revocation,
      cross-tenant isolation.
- [x] Closeout: schema/history compared; same-workspace isolation (local);
      TRUNCATE fix prepared; fixtures inventoried.

- [x] `0005` applied; live upload and cross-tenant checks re-passed.

Blockers (pending)
- [x] Renamed to KeyRing; `keyring` command, `make` tasks, `make link`/`install`.
- [x] Sign-in is email and password only (browser OAuth removed 2026-12-02; it
      was exercised once live by the owner with GitHub on 2026-11-30).
- [ ] Real (non-test) employee account created, linked and used end to end.
- [ ] Live same-workspace isolation (needs approval).
- [ ] Windows and macOS runtime.
- [ ] Migration filename reconciliation for `0001`–`0004` (needs approval).

Deferred: performance advisor items, extra privilege revokes, Wayland, further
collectors, real login/reboot and suspend checks, signing (Phase 8).

## Phase 1 checklist

### Milestone A — buildable project, window, shared agent, local clock in/out
- [x] Maven project builds on dev OS (`mvn test`, `mvn package`).
- [x] Shared `AgentService` owns session state (`src/main/java/com/keyring/agent/`).
- [x] JavaFX window: sign-in stub, workspace field, clock in/out, break/resume,
      state + elapsed, collection/screenshot/connection/upload indicators, errors.
- [x] CLI (`keyring status|login|clock-in|break|resume|clock-out`) on same logic.
- [x] Local persistence (`~/.keyring-agent/session.json`, 0600) + file-lock coordination.
- [x] Duplicate clock-in rejected; clock-out idempotent; invalid break/resume rejected.
- [x] Restart reloads open session honestly (no invented stop time).
- [x] Window close explains background continuation; never auto clock-out.
- [x] UI + CLI same-session proven (screenshot test under Xvfb).

### Milestone B — auth + provisioned workspace/device + session upload
- [x] Supabase browser sign-in (GitHub PKCE; removed 2026-12-02, email and password only) with state validation; memory-only
      tokens by default, explicit opt-in 0600 file mode (keyring = later hardening).
- [x] Membership fetch/cache; workspace validation at clock-in; pre-login sessions
      stay local-only and are never attributed on later login.
- [x] Migrations `0001` (tables) + `0002` (RLS least-privilege + grants) written,
      NOT applied (awaiting explicit authorization).
- [x] Upload path: authenticated PostgREST upserts (no second backend); stable
      client IDs; session boundaries + break events; retry-safe; failure keeps
      pending; local clock-out never waits; last upload tracked.
- [x] Mocked tests: config/auth/cancel/failure, unauthorized workspace, payload
      fields, duplicate retry, failure-then-retry, offline clock-out, multiple
      pending, pre-login skip, other-user denial mapping.
- [ ] LIVE (blocked on human setup): enable provider, apply migrations, provision
      tenant/workspace/employee/device, real browser login, one uploaded session,
      retry-no-dup, other-user RLS denial.

### Milestone C — CPU/RAM + screenshots
- [x] CPU/RAM sampler (JDK MXBean; fraction 0-1 + bytes; unavailable=null, never
      zero; 5s default) behind a `Sensor` interface; single-thread engine.
- [x] Screenshot boundary + Robot provider (display enum/selection, JPEG 0.7,
      sha256, DENIED/UNSUPPORTED/FAILED states, one capture at a time);
      300s RUNNING-time default; Linux/Xvfb tested, others explicitly pending.
- [x] Boundaries: RUNNING-only; break pauses + resets shot clock; clock-out
      stops; stale/post-cutoff captures discarded; no blank images as evidence.
- [x] Local evidence: per-session jsonl + JPEGs under home dir (0600/0700),
      storage cap with visible error, survives restart, cleared only on
      confirmed full upload.
- [x] Upload: telemetry batch + object (x-upsert) + metadata upserts; partial
      failures keep pending; retry dedups; only confirmed shots shown available.
- [x] Migration `0003` (telemetry/screenshot RLS, screenshot bindings, private
      `evidence` bucket + storage policies) written, NOT applied.
- [x] Mocked tests (31 new): sampling boundaries, stale rejection, unavailable
      sensors, denial states, bindings/units, restart persistence, dup retry,
      partial failures, 403 mapping. Local demo: real sensor + real Xvfb
      captures (7+6 samples, 2 JPEGs verified, 0 during break/clock-out).
- [ ] LIVE (blocked on human setup): apply `0003`, upload telemetry + shots,
      verify metadata + authorized retrieval + isolation with a second identity.

### Milestone D — resilience + package
- [x] Upload status: idle/in-progress/failed/ok, last failure + next action,
      per-session confirmed-vs-pending; no total success after partial failure.
- [x] Overlapping uploads refused via `upload.lock` (stale-safe, OS-released).
- [x] Restart/recovery: unfinished sessions keep real start, no invented end;
      collection pauses until explicit `KeyRing recover`/UI acknowledgement; gap
      explicitly not coverage; clock-out clears; corrupt snapshots/state kept
      and reported, never silently deleted.
- [x] Close dialogs match reality (own collector stops / separate continues /
      no-collector warning) with Cancel; RUNNING-without-collector warning.
- [x] Runnable dev distribution `dist/keyring-agent-<v>-linux-x86_64/` (launchers
      forward args, work outside repo, Java 21+ check, no secrets).
- [x] Tests: 76 run, 0 failures (18 new D tests); controlled local demo
      (failure → restart → retained pending → truthful status → recover).
- [ ] LIVE (blocked on human setup): browser auth, session + telemetry +
      screenshot upload, authorized retrieval/checksum, retry-no-dup,
      cross-user RLS denial against deployed policies.

### Out of scope for Phase 1
Manager web portal, workspace admin UI, git/PM integrations, ML/anomaly reports, billing,
super-admin, full telemetry, auto-update, K8s/Kafka/multi-service backends.

## Phase 1 close-out (2026-11-30)
- Implementation: COMPLETE (Milestones A–D, 76/76 tests, dev package built).
- Live integration verification: PENDING (human-gated; checklist in docs/history/status.md §C).
- Pending live acceptance checks (Phase 1, not Phase 2): real login;
  session/event upload; telemetry upload; screenshot upload + authorized
  retrieval; retry without duplication; cross-user access rejection.
- Phase 2 owns: background daemon/service, auto-reconnect sync, crash-safe
  storage, keyring, remaining collectors/platforms, signing/updates,
  the manager web portal (Phase 3; see docs/history/handover.md). Phase 2 has not begun.
