# Phase 2B live-verification approval packet (prepared 2026-12-03; **nothing in it has been executed**)

Read-only with respect to Supabase. No migration was applied, no `db push`, no history repair, no fixture created or
changed, no password reset, no privilege change, nothing pushed. Everything below marked **CONFIRMED REMOTELY** was
read with read-only queries on 2026-12-03; everything marked **EXPECTED (SQL)** comes from the migration text and the
local PostgreSQL 18 tests (145 PASS, 12 EDIT, 3 LIMIT) and has not been observed on the project.

## 1. Preflight findings
**Project:** `https://peicgddznzeumuftieok.supabase.co` (ref `peicgddznzeumuftieok`, the intended project). PostgreSQL
17.12 (aarch64). The local tests ran on 18.4.

| Check | Result |
|---|---|
| Migration history (CONFIRMED REMOTELY) | `20261130115433 phase1_min_tables`, `20261130115448 phase1_rls`, `20261130115503 phase1_evidence`, `20261130115516 phase2_observations`, `20261130121006 revoke_client_truncate`, `20261202145926 analysis_windows_findings`. The last applied is `20261202145926`; the local `20261203000000_activity_windows.sql` is **not** applied. Local files `0001`-`0004` still carry their old names (known, unchanged, not repaired). |
| Name collisions (CONFIRMED REMOTELY) | none: no relation named `activity_*`, `app_usage*`, `domain_usage*`; no policy on, no index named `activity_*`; no `activity*` function in `public`. |
| Prerequisites (CONFIRMED REMOTELY) | `auth.uid()` exists; `work_sessions`, `tenants`, `workspaces`, `employees`, `devices` exist with RLS on; `work_sessions` has `id, tenant_id, workspace_id, employee_id, device_id, clock_in_at, clock_out_at, created_at`; roles `anon`, `authenticated`, `service_role` exist. |
| Existing tables (CONFIRMED REMOTELY) | 12 public tables, all RLS on; rows: tenants 4, workspaces 4, employees 6, members 6, devices 4, sessions 5, events 16, telemetry 45, screenshots 8, observations 4, analysis_windows 2, analysis_findings 3; 8 Storage objects. This equals the totals in `FIXTURES.md`: nothing drifted. |
| Same policy pattern already live (CONFIRMED REMOTELY) | `analysis_windows` and `analysis_findings` carry exactly the pattern the new tables reuse: three permissive own-row policies each plus restrictive session/window-binding insert and update policies. |
| Effective client privileges of that pattern (CONFIRMED REMOTELY) | On `analysis_windows` and `analysis_findings`: `anon` none; `authenticated` INSERT, SELECT, UPDATE only; `service_role` MAINTAIN, REFERENCES, TRIGGER, TRUNCATE (project defaults, no table data privileges). |
| Default ACL for new tables (CONFIRMED REMOTELY) | objects created by `postgres` in `public` default to `anon` and `authenticated` = REFERENCES, TRIGGER, MAINTAIN and `service_role` = TRUNCATE, REFERENCES, TRIGGER, MAINTAIN. The migration's `revoke all ... from anon, authenticated` is therefore required, and it worked this way for the analysis tables. |
| Privileges of the NEW tables | **EXPECTED (SQL)**: same as the analysis tables (authenticated I/S/U, anon none, no DELETE/TRUNCATE/REFERENCES/TRIGGER/MAINTAIN for either client role). `service_role` keeps the default MAINTAIN/REFERENCES/TRIGGER/TRUNCATE (the migration does not touch it, as before). Must be re-read after apply. |
| Older tables | Unchanged and out of scope: `anon`/`authenticated` still hold MAINTAIN (and `anon` REFERENCES/TRIGGER, `authenticated` REFERENCES/TRIGGER) on `work_sessions` and `observations` (CONFIRMED REMOTELY). Separate, unauthorized follow-up. |
| Storage (CONFIRMED REMOTELY) | bucket `evidence`, `public=false`, no size limit; policies `evidence owner read/insert/update` on `storage.objects`. |
| Advisors (security, CONFIRMED REMOTELY) | one WARN: leaked-password protection disabled (dashboard setting; unrelated to this migration). Performance advisors were not re-run. |
| Proposed fixture names (CONFIRMED REMOTELY) | no existing `auth.users`, tenants, workspaces (including codes `ACT-WS`, `ACT-WS-X`) or employees match the proposed ids/emails below. |

Two documentation corrections were made while reviewing: `ACTIVITY_CONTRACT.md` now lists `browser_apps`, and
`MIGRATION_PREFLIGHT_20261203.md` no longer says the columns *cannot* hold raw text (the database does not stop it).

## 2. Payload fields and access rules
### `activity_windows` (one row per closed window, ~1 minute)
Bindings: `id` (stable hash), `session_id`, `tenant_id`, `workspace_id`, `employee_id`, `device_id`, `window_start`,
`window_end`, `partial`, `end_reason`. Durations (ms): `below_threshold_ms`, `idle_ms`, `unknown_ms`, `unobserved_ms`,
`app_unknown_ms`, `fully_observed_ms`, `browser_domain_unavailable_ms`. Flags/labels: `idle_enabled`, `apps_enabled`,
`domains_enabled`, `source`, `source_state`, `app_source`, `app_source_state`, `idle_threshold_ms`, `sample_ms`,
`activity_version`. JSON: `app_ms`, `domain_ms` (`{id: {below_threshold_ms, idle_ms, unclassified_ms}}`), `browser_apps`
(array). Plus `created_at`, `updated_at`.

### `activity_ratings` (one row per session and formula)
Bindings: `id`, `session_id`, `tenant_id`, `workspace_id`, `employee_id`, `device_id`. `label` (fixed
`activity-based rating`), `formula_version`, `policy_version`, `policy_source`, `role`, `status` (`rated|insufficient`),
`rating` (null unless rated), `reason`, `productive_ms`, `neutral_ms`, `unproductive_ms`, `uncategorized_ms`, `idle_ms`,
`uncovered_ms`, `eligible_running_ms`, `observed_ms`, `observation_coverage`, `policy_coverage`,
`min_observation_coverage`, `min_policy_coverage`, `computed_at`, timestamps. No application, domain or policy content.

### What can reach the server
- **Application ids:** only the normalized ids the employee listed in `activity.approved-apps` (default mode
  `allowlist`); every other application is `OTHER` before storage. With the default empty list **every app is `OTHER`**.
  In the opt-in `named` mode every normalized foreground app id (`[a-z0-9._-]`, 64 characters) is sent.
- **Domains:** same rule (`activity.approved-domains`, default allowlist, else `OTHER`); in `named` mode every
  registrable domain seen in the foreground browser's active tab. Never a URL, path, query, title or port.
- `browser_apps` holds the same already-mapped application ids. `source` strings are fixed tool labels
  (for example `xprintidle`, `configured idle command`, `xprop (...)`). `policy_version`, `policy_source` are free text
  up to 60/40 characters from the local policy file, and `role` is validated locally (`[a-z0-9._-]`, 40).

### Does the database independently validate?
**Enforced by the database (EXPECTED from SQL, tested locally; same mechanism CONFIRMED live for the analysis tables):**
RLS with own-row policies; restrictive insert/update policies that force `session_id`, `employee_id`, `workspace_id`,
`tenant_id` and `device_id` to equal the referenced session's own values; foreign keys; enumerated `source_state`,
`app_source_state`, `status`; the fixed `label`; non-negative durations; observed, unknown, app-unknown, fully-observed
and domain-unavailable time each not above the window length (+1 s); `rating` 0-100 and present **iff** `status =
'rated'`; a `reason` whenever not rated; coverage values 0-1; JSON type (`app_ms`/`domain_ms` object, `browser_apps`
array) and size (6000/2000 characters); text length caps; no DELETE or TRUNCATE for clients; no anonymous access.

**Not enforced by the database (the agent alone computes or validates):**
- the *shape* of `app_ms`/`domain_ms`/`browser_apps`: keys and values can be any JSON; **a modified client could store a
  URL, title or any text there** (up to the size cap). The database cannot tell an application id from other text;
- that app and domain seconds add up to, or stay below, the window's observed time, or that domain time stays within
  browser time; that `fully_observed_ms` agrees with `below_threshold_ms + idle_ms`;
- that windows lie inside the session's time range or do not overlap; that ids are the agent's hashes;
- that a `rated` row meets the 80 % thresholds, that `rating = 100 x productive / (productive + neutral +
  unproductive)`, that the denominator is the stored components, or that `eligible_running_ms` matches the session;
- **one rating per session**: there is no unique constraint on (`session_id`, `formula_version`); an owner could insert
  several rating rows (different ids) for one session;
- `policy_version`/`policy_source` content; that the policy is real.

### What an owner can update or rebind
The owner (own token) may UPDATE **any column** of their own rows that still satisfies the checks, including
`rating`, `status` (consistently), the components, coverages, `app_ms`/`domain_ms`, times and `updated_at`, and may
change `session_id` to **another session of their own** that has the same employee, workspace, tenant and device
(the restrictive policy re-checks the new session) and may change the row's `id`. An owner **cannot** move a row to
another employee's session, change the tenant/workspace/employee/device binding to values different from the session's,
read or write a peer's or another tenant's rows, or delete anything. This is **ownership enforcement**; it says
nothing about **rating integrity**: a rating row is device-reported and owner-editable and is not tamper-proof.

### Does the documentation match the code and stored fields? (checked against `RatingEngine` and the upload)
- Denominator = `productive_ms + neutral_ms + unproductive_ms` (stored); idle, uncategorized, uncovered/unknown and
  breaks are outside it: **matches** (`uncategorized_ms`, `idle_ms`, `uncovered_ms` are stored; breaks are excluded from
  `eligible_running_ms`).
- Observation coverage = `observed_ms / eligible_running_ms` (capped at 1); policy coverage = denominator / (denominator
  + `uncategorized_ms`); minimums 0.80 each stored as `min_*`; `insufficient` when either is below its minimum or the
  denominator is zero, with `rating` null and a `reason`: **matches**. Exactly 80 % passes (strict `<` fails).
- Rounding: the agent holds unrounded doubles; the server stores `rating` to 3 decimals and coverages to 4. A live
  comparison must allow 0.0005 for the rating and 0.00005 for coverage.
- Windows without both signals are not rated and count as not observed: **matches**.
Differences found: the three documentation corrections above (now fixed) and the integrity gaps listed as "not enforced"
(documented in the contracts as device-reported, but the preflight wording was too strong).

## 3. Proposed migration scope, and an open decision
Scope: exactly `20261203000000_activity_windows.sql`: tables `activity_windows` and `activity_ratings`, their indexes,
RLS, grants and policies. Nothing else (no change to older tables, privileges, Storage or Auth).

**Decision requested before applying (the file is unapplied, so it may still be edited):**
- **Option A, apply as tested.** Known gaps as listed above.
- **Option B, recommended: harden first, then re-run the local suite and re-submit.** (1) `unique (session_id,
  formula_version)` on `activity_ratings`; (2) a check that a `rated` row meets its stored minimums and has a positive
  denominator; (3) key-shape checks on `app_ms`, `domain_ms`, `browser_apps` (keys/entries match `^[A-Za-z0-9._-]{1,64}$`,
  values are objects with numeric members) using `jsonb_path_exists`, which would stop URLs, paths and titles with spaces
  or slashes from being stored by a modified client; (4) a pattern check on `policy_version`, `policy_source`. These are
  not implemented; they need a local test round first.

## 4. Proposed live test plan (separate approval; **do not reuse A-E: their passwords are gone and using them means resets**)
### Fixtures to create (three NEW synthetic users, passwords generated locally, never recorded; created the same way as C, D, E)
| Item | Ids |
|---|---|
| `auth.users` / `auth.identities` | F `f0000000-0000-4000-8000-000000000001` `xyz-live-f@example.com` (uploader); G `f1000000-0000-4000-8000-000000000001` `xyz-live-g@example.com` (same-workspace peer); H `f2000000-0000-4000-8000-000000000001` `xyz-live-h@example.com` (other tenant); 3 identities |
| `tenants` | TF `f0000000-0000-4000-8000-000000000002`; TH `f2000000-0000-4000-8000-000000000002` |
| `workspaces` | `f0000000-0000-4000-8000-000000000003` code `ACT-WS` (TF); `f2000000-0000-4000-8000-000000000003` code `ACT-WS-X` (TH) |
| `employees` | F `f0000000-...-0004`, G `f1000000-...-0004` (both TF); H `f2000000-...-0004` (TH) |
| `workspace_members` | (ACT-WS, F), (ACT-WS, G), (ACT-WS-X, H) |
Collision check: none exist (CONFIRMED REMOTELY).

### Expected writes, Phase A (screenshots explicitly off)
| Table | Rows | By |
|---|---|---|
| auth.users / identities | 3 / 3 | admin creation |
| tenants / workspaces / employees / members | 2 / 2 / 3 / 3 | fixture setup |
| devices | 3 | F by the agent (`ensureDevice`; **its hostname column will hold the test machine's host name**, as acknowledged for A and C; or run under a synthetic hostname), G and H by ordinary token |
| work_sessions | 4 (F: S1 rated, S2 insufficient; G: 1; H: 1) | agent (F), ordinary token (G, H) |
| session_events, telemetry_samples, observations | those of F's two sessions only (about 2-5, tens, 1-2) | agent |
| activity_windows | about 3-4 for F S1, 1 for F S2, 1 for G, 1 for H | agent / ordinary token |
| activity_ratings | F S1 `rated`, F S2 `insufficient`, optionally G 1 | agent / ordinary token |
| screenshots, Storage objects, analysis_* | **0** | screenshots off, log monitoring off |
Denied attempts must write **0** rows. Every count is verified before and after.

### Phase A checks (ordinary client tokens and the anon key only)
1. Agent F on a synthetic desktop (Xvfb + `xfwm4`, real windows with secret-looking titles, scripted idle command,
   local test web server with canary paths/queries/titles, real Chromium for domains), a synthetic `policy.json`
   (workspace `ACT-WS`), consents for activity, apps and domains given through the disclosures; **screenshots off**.
2. After clock-out: automatic upload; read F's rows with F's token; compare every field with the local record
   (tolerances above); `insufficient` row has a null rating and a reason; no `OTHER`-mapping violation (unlisted apps and
   domains appear only as `OTHER`); scan all uploaded JSON and text columns for the canary markers, URLs, titles, paths,
   query strings, ports (expect none).
3. Replay: re-upload the same pending data; counts unchanged (stable ids).
4. Denial: **anonymous** (no token): select/insert/update/delete on both tables; **G** (peer, same workspace): select F's
   rows (0 rows), update F's window/rating (0 rows), insert a row bound to F's session/employee/device (denied),
   rebind G's own row to F's session (denied), delete (denied); **H** (other tenant): the same. Each UPDATE counted as
   denied only after reading the target row back unchanged; a privileged table hash before and after (read-only, never
   presented as proof of client authorization).
5. Optional, on G's **own** row, restored afterwards: confirm the documented owner edit (EDIT) works.
6. If any attack unexpectedly succeeds: stop that sequence, inventory it and report; no silent cleanup.

### Phase B (only if requested): screenshots on a synthetic desktop
Separate consent for screenshots (blur 8 px), F's new session S3: expected writes 2 `screenshots` rows and 2 Storage
objects at `<F uid>/<S3>/<shot>.jpg` in the private `evidence` bucket (inventory ids). Verify: private upload, F
retrieves each object and the SHA-256 matches the stored checksum, G and H and anonymous cannot read or list F's
objects, no public URL, local copy deleted only after confirmation. **Not claimed:** server-side retention, real
lock/unlock handling, multi-monitor, Wayland, macOS.

## 5. Blockers and decisions needed
1. Approval for the migration, **and** the Option A / Option B decision (B recommended).
2. Approval to create fixtures F, G, H (exact list above) and to run Phase A; separate approval for Phase B.
3. Device hostname: accept that the real test machine's host name is written to F's device row, or arrange a synthetic
   hostname.
4. Unresolved and unchanged: privacy, consent, retention and local-law review before any real person is monitored.
Out of scope for this packet: fixture cleanup (including A-E), older-table privilege changes (MAINTAIN/REFERENCES/
TRIGGER), policy changes, Phase 3, and any push. **Stopping here for explicit approval before any remote write.**
