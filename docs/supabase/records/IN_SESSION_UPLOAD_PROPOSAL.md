# Proposal: optional in-session upload of session events (first slice)

> **Update (release candidate): slice 2 (one-minute evidence batches and optional in-session screenshots) is also implemented locally: see `docs/supabase/contracts/LIVE_EVIDENCE_CONTRACT.md`.**
>
> **Status 2026-12-05: slice 1 is IMPLEMENTED LOCALLY, not deployed.** Agent: `keyring live on|off|status` (separate opt-in, disclosure `live-events/1`, applies from the next clock-in), `sync/LiveSync.java`, `Uploader.uploadLive`. Server: `supabase/migrations/20261213000000_live_board.sql` (`mon_live_board`, read-only; NOT applied to the hosted project). Web: Live tab (`web/live.js`). Defaults I assumed for the decisions below: break reasons are withheld until the after-clock-out upload; a session with no update for 12 hours gets a neutral note and is never shown as stopped; the page polls every ~20 s while visible; no heartbeat or online status; screenshots, app/domain data, logs and telemetry stay after clock-out. Tests: `LiveSyncTest`, `LiveConsentTest`, `scripts/test-live-consent.sh`, `supabase/tests/live_board_isolation.sql`, `web/test/e2e_live.mjs`.


**Status: PROPOSAL ONLY. Nothing here is implemented, enabled or applied.** No agent change, no migration, no hosted change, no policy change. It needs the owner's decision (see "Decisions needed"), then its own implementation task, a hosted-verification packet and separate approvals.

## 1. Why, and what stays as it is
Today nothing leaves the device while a session runs: the agent sends a **finished** session as one batch after clock-out, then deletes the local evidence (`sync/Uploader`, `sync/Outbox`; every disclosure says "upload after clock-out"). So the dashboard shows a session only after it ends. Some owners want to see that a session started, is on a break, or has finished, soon after it happens.

**Slice 1 is deliberately small: only the four session events, `CLOCK_IN`, `BREAK_START`, `RESUME`, `CLOCK_OUT`** (plus the session row they hang off). **Screenshots, application and domain data, idle/activity windows, ratings, log findings, CPU/RAM telemetry and probe observations stay exactly on the current after-clock-out path.** Their disclosures, consent versions and upload behaviour do not change.
Not in slice 1 (named so nobody assumes them): a heartbeat or "online" indicator, live telemetry, live screenshots, push/realtime channels, any change to who can read what.

## 2. Consent: off by default, separate opt-in
- A new, separate feature **`live`** (`keyring live [on|off|status]`, plus a window button), **off until the person opts in**, per device and per profile. It is **not implied** by monitoring, activity, apps, domains or screenshots consent, and none of those imply it.
- Its own disclosure and version (`live-events/1`), shown before enabling, in the same style as the others (type `yes`; any other answer, no terminal without `--yes`, or an older version changes nothing). A changed disclosure asks again, as screenshots/3 now does.
- The text must say plainly: *which* data (the time and type of start, break, resume and finish; **break reasons are not sent live**, see 5), *when* (within about a minute while the session runs instead of after it ends), *who can see it* (the access rules in section 6, unchanged but earlier), *what does not change* (everything else still uploads after clock-out), and how to turn it off (stops further live sends; does not delete what was already sent).
- Takes effect at the **next clock-in** (never mid-session, so a session is entirely live or entirely not). Turning it off mid-session stops further live sends at once; events already sent remain (they would be uploaded after clock-out anyway).
- With it off, the agent behaves exactly as today and sends **zero** live requests (a test must prove that).

## 3. Offline buffering and ordering
- The local session store already records every event durably with its stable id. Slice 1 adds a small per-session **live journal** (`live/<session>.json`: the ids of events not yet acknowledged and the highest acknowledged position), written with the existing `Durable` writer **before** any network attempt. Nothing about clocking in, breaking or clocking out ever waits for the network or fails because of it.
- A background step (the existing `SyncWorker` loop) drains the journal in order, in small batches, with exponential backoff (for example 5 s doubling to a 5-minute cap, reset on success), and stops when offline. Every send is **at-least-once**; the server side (section 4) makes that safe.
- **Restart-safe:** on start the journal is re-read; an unfinished live session simply resumes sending. A missing or corrupt journal is ignored: live is a convenience copy, so the **normal after-clock-out upload is the source of truth and is unchanged**. If the device was offline all day, the day still arrives after clock-out, complete.
- Bounded: events are tiny and few; a hard cap (for example 500 per session) and a size cap on the journal, with a visible status line ("live: 2 events waiting", "live: paused, offline"), never a modal error.
- The first send needs the **session row and the device row** (`ensureDeviceId`) to exist; if offline at clock-in, the first live batch waits for connectivity.

## 4. Duplicate prevention (and the end-of-session merge)
- Event ids are **client-generated UUIDs created once, when the event happens, and persisted** (`SessionEvent`, `AgentService`). Session ids are likewise stable. Uploads are **upserts on the primary key** (`?on_conflict=id`, merge), which the hosted tables already enforce (`session_events.id`, `work_sessions.id` are primary keys; employees may insert and update their own rows under the existing RLS).
- So a retried batch, a restart, two sync passes, and the final **after-clock-out upload of the whole session** (which sends the same event ids again) all merge into the same rows. No new constraint is needed for slice 1. The web side already orders events by (`at`, `created_at`, `id`), so even a hypothetical duplicate could not change totals.
- The final upload also fills in what the live copy omitted (the break `reason` text) and sets `clock_out_at`; it must not regress anything already confirmed. A test must assert: any interleaving of live sends, failures and the final upload ends with exactly the events of the session, once each.

## 5. What is sent, and what is not
- Sent: for each event, its id, session id, type and device time (`at`); for the session, its stable id, tenant/workspace/employee/device binding, `clock_in_at`, and `clock_out_at` when known.
- **Not sent live: the free-text break `reason`.** It stays on the device until the after-clock-out upload (today's behaviour), because the web app already limits reasons to the employee (`mon_session_detail` hides them from others) and sending them early adds exposure for no benefit. Recovery acknowledgments (`RECOVERY_ACK`) are not part of slice 1 and follow the normal path.
- No screenshots, no app, domain, idle or log data, no telemetry.

## 6. Access scope (no change in who; a change in when)
- **No new table, column, function or policy is required on the server for the agent side of slice 1.** The employee writes their own rows under the existing RLS (`sessions_self_insert/update`, `events_parent_insert/update`).
- **Who can read** is the existing rule, unchanged (`mon_can_read`): the employee; an **Owner or Admin with monitoring access** of the workspace the session is recorded in, for a current member; nobody else (not Collaborators or peers, not other workspaces or organisations, not anonymous). Collaborators never read others' sessions.
- What changes is **timing**: those readers can see an open session's events minutes after they happen rather than after clock-out. That is the reason for a separate, explicit opt-in and for saying so in the disclosure.
- A live-opted-in session is visible to those readers only if they already have monitoring access; the opt-in never grants access.

## 7. How the dashboard tells a delayed update from a stopped session
Principle already in the product: **no inference from silence**. An open session never gets an invented clock-out, its open time is not counted, and "offline" is never concluded from stale data. A session is **finished only when a `CLOCK_OUT` event has been received** (or, for an interrupted session, when a recovery acknowledgment says when collection stopped).
Slice 1 has **no heartbeat**, so a running session and a dead device look the same between events. The page must say what it actually knows:
- **State from the newest event received** and **how old that information is**, with both times shown (device time `at`, server receipt time `created_at`): "Running since 09:02 · last update received 09:02", "On a break since 10:30 · received 10:30", "Finished 17:05".
- A fixed sentence on every open session: *"Updates arrive only when the status changes (start, break, resume, finish). No newer update does not mean the session stopped; it finishes when the device reports clock-out."*
- For a session still open after a long time (for example 12 hours without a new event), a neutral note, **not** a state change: "No update for 12 h: the device may be offline or off, or the session may have been interrupted. The record completes when the device uploads. This session is not counted as finished and its open time is not counted."
- **Provenance label per event:** "live" (received before the session's `clock_out_at`) versus "uploaded after clock-out". Sessions of agents that did not opt in simply have no live events and look exactly as today.
- The Sessions pages gain a light, polite refresh while an open session is on screen (for example every 30–60 s, paused while the tab is hidden, with "Updated hh:mm:ss" and a Refresh button; no websockets in slice 1). This needs a **small read-side addition** (the newest event's receipt time per open session; an RPC or an extra column in `mon_sessions`), which is a **migration of its own** and is **not** part of the agent slice: list it separately and approve it separately.
- **A later slice may add a heartbeat** (its own disclosure: "this device reports that it is running every few minutes") to show "last seen" and to distinguish a delayed device from a stopped one more usefully. It is out of scope here.

## 8. Failure and abuse cases to design tests for
Offline at clock-in; offline for hours and online again; restart or crash mid-session (including in the middle of a batch); a corrupt or deleted journal; token expiry mid-session (existing refresh path); clock skew (device `at` versus server `created_at`); the person opts out mid-session; the workspace membership is removed mid-session (the live path must stop and the final upload must fail closed as today); an opted-in agent sending far more events than possible (client cap plus, if wanted later, a server-side cap per session); two syncs racing; live off sends nothing.

## 9. Test and rollout plan (all local first)
1. Java unit tests with the existing `FakeSupabase`: off means zero requests; on sends only the four event types and no reasons; offline buffering and ordered drain; restart resume; duplicate-free interleavings with the final upload; consent renewal and decline leave all other collectors' files byte-identical.
2. Local PostgreSQL-backed checks that merge-upserts under the real RLS yield one row per event and that other roles still cannot read or write them.
3. Web: states and wording for open, break, finished, long-silent and mixed live/after-clock-out sessions; refresh behaviour; no change for non-opted-in sessions.
4. A separate **hosted-verification packet** (synthetic account and designated test workspace, expected rows, stop conditions), approved before any live contact. Nothing in this proposal authorises applying a migration, changing Auth, roles or policies, or enabling anything for real people.

## Decisions needed from the owner
1. Is slice 1 (events only, break reasons withheld until after clock-out) the right first step, or should reasons be sent live too?
2. Thresholds and wording: refresh interval, the "long silent" threshold (12 h?), and whether to show live/after-clock-out provenance to everyone who can read the session.
3. Whether a heartbeat (slice 2) is wanted at all, given that it is effectively an online-status indicator.
4. Legal and policy review of showing session state to Owners and Admins in near real time (consent, notice, works-council or local-law rules). That review is an open prerequisite for monitoring real people and is not decided here.
5. Whether the web side's read addition (7) should be a separate migration or part of a later live telemetry design.
