# Hosted release packet: live evidence + live board

**2026-12-05: `20261214000000_live_evidence.sql` was APPLIED to the hosted project on the owner's explicit approval (hosted migration name `live_evidence`).** Pre-checks passed (project id, prerequisites 20261205/06/07/11 present, migration absent, SHA-256 matched). The applied text equals the committed file except that its first header line ("PREPARED LOCALLY, NOT APPLIED.") was dropped. Read-only verification afterwards: `evidence_batches` exists with RLS on, 3 policies, authenticated INSERT/SELECT/UPDATE only, no anon privileges; trigger `work_sessions_keep_final` present; `mon_minutes`, `mon_batches_supported`, `mon_telemetry`, `mon_screenshot_ref` executable by authenticated, not by anon; Storage policies unchanged; 0 batch rows. Security advisors: no new finding beyond the existing "authenticated can execute SECURITY DEFINER" class that every `mon_*` function already has (authorization is inside each function). **Still pending and separately gated: `20261213` (live board), the web deploy, the agent rollout, the synthetic pilot (section 4), and every hosted behavioural check.** A class code was enabled at the time (unrelated to this migration; not touched).

**2026-12-05 (later): `20261213000000_live_board.sql` was also APPLIED on the owner's explicit approval (hosted name `live_board`; checksum `ddf0b839…cc57` matched; applied text equals the file minus its first header line).** Read-only verification: `mon_live_board` exists as SECURITY DEFINER with an empty search_path, executable by authenticated and not by anon, with the `analysed_windows` and `finding_count` columns. No table, policy or privilege was added. Not yet run by a real Owner/Admin against hosted data.

(Original text follows.)

Project: `peicgddznzeumuftieok`. Every step below needs separate written approval. This packet is local evidence only: **release candidate tested locally; hosted verification pending**.

## 1. Files and checksums (SHA-256 of the full file)
| Order | File | SHA-256 | Prerequisite of |
|---|---|---|---|
| 1 | `supabase/migrations/20261214000000_live_evidence.sql` | `6a9fe3c1c7a1e6760cfef4c380a6ab8e65a6c11a33de17c8400b288f776226d7` | live evidence, minute list, receipt-time fix, session finality |
| 2 (optional) | `supabase/migrations/20261213000000_live_board.sql` | `ddf0b839527309980c5965cf3ac7535d1627121e3412f1e616beaac97a69cc57` | the Live tab only |

`20261213` is **not** a prerequisite of `20261214` and vice versa (verify with `sha256sum` against the committed files before applying; re-issue this table if either file changes). Do not replay `20261210`, `20261211`, `20261212` (already applied). Prerequisites that must already be applied: `20261205`, `20261206`, `20261207`, `20261211`.

## 2. Expected schema and data effects (20261214)
* New table `public.evidence_batches` (RLS on; client privileges select/insert/update only; no TRUNCATE; the truncate test list includes it).
* New trigger `work_sessions_keep_final` on `public.work_sessions` (BEFORE UPDATE): a session with a non-null `clock_out_at` keeps its `clock_in_at` and `clock_out_at`. **Behaviour change for existing finished sessions:** later attempts to change those two columns are silently ignored. No existing row is modified by the migration.
* New functions `mon_batches_supported`, `mon_minutes`; replaced `mon_telemetry` (receipt time now from the samples; adds `first_received_at`) and `mon_screenshot_ref` (adds `received_at`, `object_present`). Same signatures, same grants (authenticated only).
* No Storage policy change, no bucket change, no Auth change, no data written or deleted. Re-runnable (`create or replace`, `if not exists`, `drop trigger if exists`); the policies are created once (re-running errors on the policy names: apply once).
* 20261213 (if chosen): one read-only function `mon_live_board`.

## 3. Rollout order and compatibility
1. Pre-checks (read-only): project id; `20261205/06/07/11` applied; `20261214` absent; checksum matches; confirm no class code is enabled that the owner has not approved (unchanged rule); confirm the current agent and web still work.
2. Apply `20261214` (approved path only). Read-only verification: table exists with RLS, 3 policies; function list; `mon_batches_supported()` returns 1 for a signed-in user and is refused anonymously; advisor check.
3. Deploy the web (handles old and new schema). 4. Ship the agent build (off by default).
5. Only then the synthetic pilot (section 4). Real employees: not before the gates in section 6.

## 4. Synthetic pilot (one workspace, synthetic accounts only)
* Create (separately approved) one throwaway workspace "PILOT-SYNTH" with: an Owner **with** monitoring access (authorized reader), an Admin **without** monitoring access (unauthorized reader), and one Collaborator (the recorded person). Synthetic addresses only; no real employee.
* Agent on a synthetic profile: `keyring live-evidence on` (and, for the image check, `keyring screenshots on` + `keyring live-screenshots on` with `screenshot.interval-sec=60`), clock in, work ~4 minutes, one break, clock out.
* **Expected writes:** 1 `work_sessions` row; 4 `session_events`; ~4-5 `evidence_batches` rows (one per minute with records); `telemetry_samples` ~ one per `collect.interval-sec` (default 5 s, so about 12 per minute); probe observations; activity/analysis windows if those collectors are on; 3-4 `screenshots` rows and as many Storage objects under `<auth uid>/<session>/…`.
* **Checks:** (a) one-minute upload: while still clocked in, the Owner's session page lists the completed minutes within about 1-2 minutes, headed in IST, with receipt times after the observation; (b) the Admin without monitoring access is refused the session and the object; (c) direct Storage check with the Owner's and the Admin's own tokens against the exact object path: 200 vs refused; and with no token: refused; (d) after clock-out the minute list is complete, no duplicate rows (`select count(*) … group by id`), `clock_out_at` unchanged by a deliberately repeated live update; (e) the timesheet total equals the events-derived total (no change from late evidence).
* **Stop conditions:** any row visible to the unauthorized reader; any duplicate id; a minute filed under the wrong UTC minute; `clock_out_at` changed after finalization; a Storage object readable without a token or by the Admin without monitoring access; an unexpected write outside the pilot workspace; any error rate above a handful of retries; unexpected advisor findings on the new objects.
* **Recovery (each separately approved; none automatic):** stop the agent consent (`keyring live-evidence off`) - immediate, no database change; revoke monitoring access in the pilot workspace; remove pilot rows/objects only by an approved, reviewed deletion script scoped to the pilot workspace id; dropping `evidence_batches`/the trigger/the functions is a reviewed rollback migration (the previous `mon_telemetry`/`mon_screenshot_ref` bodies are in `20261206`/`20261207`), not run under this packet.

## 5. Not verified yet (do not claim otherwise)
Everything hosted: the migration on the real project, real Auth tokens against Storage, the hosted PostgREST behaviour of the new functions, advisors, performance with real volume, Chrome (not installed here), Firefox beyond a throwaway profile, Windows/macOS. Local evidence: Java 300+ tests, SQL on PostgreSQL 18 and 17 (1018 checks), HTTP/Chromium suites, hosted-mode harness with mocks, real Chromium and Firefox extension/native-host journeys against a recording stub (not the agent).

## 6. Gates before any real employee is enrolled
Corrected notice and consent text approved by the owner; retention and deletion rules approved (local evidence is deleted after confirmed upload; server retention is currently **unbounded** and there is no deletion UI); access boundaries verified on the hosted project (section 4); support for the platforms actually shipped (Linux/X11 only today). Leave every feature disabled for anyone who has not opted in; never opt anyone in on their behalf.
