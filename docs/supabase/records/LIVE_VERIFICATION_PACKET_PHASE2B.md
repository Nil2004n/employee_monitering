> **EXECUTED 2026-12-03 (Phase A only): see `docs/supabase/records/PHASE_A_VERIFICATION_20261203.md`.** The text below is the approved plan as written.

# Phase 2B live-verification approval packet, revision 3 (Option B + clock-in fix; prepared 2026-12-03; **nothing in it has been executed remotely**)

**Revision 3 (this file, after fix commit `b9a9ea3`).** The approved step-0 dry run of revision 2 found a product defect (a
second session on one profile inherited the previous session's events; see `docs/supabase/records/CLOCKIN_EVENTS_FIX.md`). It is fixed
locally with a regression test, and the dry run was repeated: hostname `synthetic-f`, one **rated** and one
**insufficient** case, event ids disjoint, ratings agree with an independent recompute. **The earlier approval remains on
hold; no migration, fixture or remote call has happened.** The Phase A plan below is unchanged except that F's two
sessions (S1 rated, S2 insufficient) may now share one profile, and that this packet needs **fresh approval** at the
new checkpoint (the commit that contains this revision; code checkpoint `b9a9ea3`). The remote read-only check for
earlier affected rows (see the fix record) is **not** part of Phase A unless you add it.


Supersedes the checkpoint `49325a4` packet (and revision 2 at `a9f977d`). Option B (hardening of the **unapplied** migration) was authorized for local
changes only and is done locally. Still true: no migration applied, no `db push`, no history repair, no fixture created or
changed, no password reset, no privilege change, nothing pushed, no remote write of any kind.

**Local verification of the revised migration (re-run after the fix):** Maven **281 tests, 0 failures** (the previous 277 plus
payload baseline, device hostname, 80% boundary and the consecutive-sessions regression test); Node 5 tests; local PostgreSQL suite **202 PASS, 13 EDIT, 5 LIMIT** on both
local builds. **Version tested: PostgreSQL 18.4** (the only local server; PostgreSQL 17 is not installed, the project runs
17.12). The migration uses `jsonb_path_exists`, `jsonb_path_query_array` and `like_regex`, which exist in both 17 and 18,
but **17 itself was not run**; first apply on the project will be its first 17 execution (see the check list below).

## 1. Preflight findings
**Project:** `https://peicgddznzeumuftieok.supabase.co` (ref `peicgddznzeumuftieok`, the intended project). PostgreSQL
17.12 (aarch64). The local tests ran on 18.4.

| Check | Result |
|---|---|
| Migration history (CONFIRMED REMOTELY) | `20261130115433 phase1_min_tables`, `20261130115448 phase1_rls`, `20261130115503 phase1_evidence`, `20261130115516 phase2_observations`, `20261130121006 revoke_client_truncate`, `20261202145926 analysis_windows_findings`. The last applied is `20261202145926`; the local `20261203000000_activity_windows.sql` is **not** applied. Local files `0001`-`0004` still carry their old names (known, unchanged, not repaired). |
| Name collisions (CONFIRMED REMOTELY) | none: no relation named `activity_*`, `app_usage*`, `domain_usage*`; no policy on, no index named `activity_*`; no `activity*` function in `public`. |
| Prerequisites (CONFIRMED REMOTELY) | `auth.uid()` exists; `work_sessions`, `tenants`, `workspaces`, `employees`, `devices` exist with RLS on; `work_sessions` has `id, tenant_id, workspace_id, employee_id, device_id, clock_in_at, clock_out_at, created_at`; roles `anon`, `authenticated`, `service_role` exist. |
| Existing tables (CONFIRMED REMOTELY) | 12 public tables, all RLS on; rows: tenants 4, workspaces 4, employees 6, members 6, devices 4, sessions 5, events 16, telemetry 45, screenshots 8, observations 4, analysis_windows 2, analysis_findings 3; 8 Storage objects. This equals the totals in `docs/supabase/records/FIXTURES.md`: nothing drifted. |
| Same policy pattern already live (CONFIRMED REMOTELY) | `analysis_windows` and `analysis_findings` carry exactly the pattern the new tables reuse: three permissive own-row policies each plus restrictive session/window-binding insert and update policies. |
| Effective client privileges of that pattern (CONFIRMED REMOTELY) | On `analysis_windows` and `analysis_findings`: `anon` none; `authenticated` INSERT, SELECT, UPDATE only; `service_role` MAINTAIN, REFERENCES, TRIGGER, TRUNCATE (project defaults, no table data privileges). |
| Default ACL for new tables (CONFIRMED REMOTELY) | objects created by `postgres` in `public` default to `anon` and `authenticated` = REFERENCES, TRIGGER, MAINTAIN and `service_role` = TRUNCATE, REFERENCES, TRIGGER, MAINTAIN. The migration's `revoke all ... from anon, authenticated` is therefore required, and it worked this way for the analysis tables. |
| Privileges of the NEW tables | **EXPECTED (SQL)**: same as the analysis tables (authenticated I/S/U, anon none, no DELETE/TRUNCATE/REFERENCES/TRIGGER/MAINTAIN for either client role). `service_role` keeps the default MAINTAIN/REFERENCES/TRIGGER/TRUNCATE (the migration does not touch it, as before). Must be re-read after apply. |
| Older tables | Unchanged and out of scope: `anon`/`authenticated` still hold MAINTAIN (and `anon` REFERENCES/TRIGGER, `authenticated` REFERENCES/TRIGGER) on `work_sessions` and `observations` (CONFIRMED REMOTELY). Separate, unauthorized follow-up. |
| Storage (CONFIRMED REMOTELY) | bucket `evidence`, `public=false`, no size limit; policies `evidence owner read/insert/update` on `storage.objects`. |
| Advisors (security, CONFIRMED REMOTELY) | one WARN: leaked-password protection disabled (dashboard setting; unrelated to this migration). Performance advisors were not re-run. |
| Proposed fixture names (CONFIRMED REMOTELY) | no existing `auth.users`, tenants, workspaces (including codes `ACT-WS`, `ACT-WS-X`) or employees match the proposed ids/emails below. |

Two documentation corrections were made while reviewing: `docs/supabase/contracts/ACTIVITY_CONTRACT.md` now lists `browser_apps`, and
`docs/supabase/records/MIGRATION_PREFLIGHT_20261203.md` no longer says the columns *cannot* hold raw text (the database does not stop it).

## 2. Revised migration: what changed (diff in `docs/supabase/records/MIGRATION_DIFF_option_b.diff`, 110 lines against `49325a4`)
Only `supabase/migrations/20261203000000_activity_windows.sql` (unapplied) changed. Older tables, privileges and policies
are untouched.
1. **One rating per session per formula version:** `unique (session_id, formula_version)`. The agent's stable id is the
   hash of exactly that pair, so an exact replay (same id) still upserts (tested), and a second id for the same session
   and formula is rejected (tested).
2. **Rating consistency and floors (decided on integer milliseconds):** a row is `rated` **iff** denominator > 0 and
   `observed*5 >= eligible*4` and `denominator*5 >= (denominator+uncategorized)*4`; the stored rounded coverages must
   agree with the integers to 0.00005; `rating = 100 x productive / denominator` to 0.0005; `uncovered = max(0,
   eligible - observed)`; the reason is one or more of the three fixed phrases and only on `insufficient`; the minimum
   columns must equal 0.8, so a client cannot submit lower floors. Tested at exactly 80 %, and at 79,999/100,000 and
   39,999/50,000 (both **round to 0.8000 for storage but are below the floor**: refused as `rated`, accepted as
   `insufficient`).
3. **JSON structure:** `app_ms`, `domain_ms`: object, at most 21 entries, key syntax (identifier / dotted domain /
   `OTHER`), value an object with exactly three non-negative **integer** durations each within the window (+1 s);
   `browser_apps`: array of at most 8 identifiers. Tested to reject URLs, paths, ports, titles with spaces, uppercase,
   over-long keys, extra members, text, fractional and negative durations, and over-long values.
4. **Enumerations:** `source`, `app_source` (the agent's tool labels), `activity_version = activity/3`,
   `formula_version = activity-rating/1`, `policy_source in ('synthetic-local')`, `policy_version` format
   `[A-Za-z0-9][A-Za-z0-9._-]{0,59}`, `role` `[a-z0-9._-]{1,40}`. The agent now refuses a policy with another source or a
   malformed version, so it cannot upload what the database would reject.
5. **Compatibility baseline:** the real agent payload (11 windows of every realistic shape, one `rated` and one
   `insufficient` rating) is written by `ActivitySyncTest` and fed to the database suite, which accepts it, accepts an
   exact replay without duplicates, and rejects a second rating id. If the agent's payload changes, that file changes and
   the database tests must still accept it.

## 3. What the database enforces, and what stays agent-side
| Rule | Database | Agent |
|---|---|---|
| Ownership: session, employee, workspace, tenant, device bindings; own rows only; no delete or truncate | **enforced** | n/a |
| Replay without duplication; one rating per session and formula | **enforced** (ids, unique) | stable ids |
| Rating arithmetic `100 x p / (p+n+u)` | **checked for consistency with the stored integers** | computed |
| Coverage derivation | **checked**: rounded display values must agree with the stored integers | computed |
| 80 % thresholds, insufficient-data rule, no lower floors | **enforced on exact integers** | decided at clock-out |
| What counts as observed, as active, as categorized (the inputs) | **not verifiable**: only internal consistency | computed from windows and policy |
| Domain-within-app attribution; sum of app seconds vs window | **not enforced** (each value bounded, total not tied) | attribution and caps |
| Allowlist membership of app/domain keys | **not enforced**: shape only; identifier-shaped text passes | `OTHER` mapping |
| Policy provenance | **not provable**: `policy_source` is one fixed value, `policy_version` a bounded string; neither proves a manager issued the policy | synthetic local file |
| Windows inside the session's time range; no overlaps | not enforced | agent |

**Owner edits and rebinds that remain permitted:** an owner can UPDATE any column of their own rows that still passes the
checks, for example move time from neutral to productive and raise their own rating **consistently** (tested as `EDIT`),
change a window's JSON to other identifier-shaped keys, move a row to another of **their own** sessions with the same
bindings, and change a row's `id`. They cannot bind a row to anyone else's session, employee, workspace, tenant or device,
read or write a peer's or another tenant's rows, or delete. Ownership is enforced; **rating integrity is not**.

## 4. Revised live test plan (Phase A only; separate approval; no existing-account password reset; screenshots off)
### Fixtures (unchanged from the previous packet; collision-checked on 2026-12-03)
Three NEW synthetic Auth users with locally generated passwords, never recorded: F `f0000000-0000-4000-8000-000000000001`
(`xyz-live-f@example.com`, uploader), G `f1000000-0000-4000-8000-000000000001` (`-g@`, same-workspace peer), H
`f2000000-0000-4000-8000-000000000001` (`-h@`, other tenant); identities 3; tenants TF `f0000000-...-0002`, TH
`f2000000-...-0002`; workspaces `f0000000-...-0003` (`ACT-WS`, F and G) and `f2000000-...-0003` (`ACT-WS-X`, H); employees
`f0000000-...-0004`, `f1000000-...-0004`, `f2000000-...-0004`; 3 workspace_members. **Not reused:** A to E.

### Synthetic hostname for F (decided; verified locally)
The agent for F runs as `unshare --user --map-root-user --uts sh -c 'hostname synthetic-f; exec <agent command>'`. This
creates a private UTS namespace: **the real machine is not renamed and no product code or setting changes.** Verified
locally on 2026-12-03: inside that namespace `hostname` printed `synthetic-f`, the real upload path
(`ActivitySyncTest#theDeviceRowCarriesTheHostnameOfTheUploadingProcess`, with `-Dkeyring.expect.hostname=synthetic-f
-Dkeyring.real.hostname=<real>`) sent `synthetic-f` in the device payload, the real name appears nowhere in the device
rows, and `hostname` on the host afterwards was unchanged. **Now also verified (dry run on 2026-12-03, repeated after the fix):** the complete packaged agent under that
namespace against a local mock sent `synthetic-f` as the hostname and nothing else as a host name (the kernel release
string in the `os` field contains `kali`; it is sent in every device row by design). The dry run needs a private keyring
(`GNOME_KEYRING_CONTROL` unset) and a short `KEYRING_HOME`; see the fix record.
**Previously not verified:** the complete agent daemon under that
namespace (only the upload payload path). Step 0 of Phase A is therefore a dry run of the whole agent under the namespace
against a **local mock server**; if the device payload there does not carry `synthetic-f`, Phase A **stops** and nothing is
sent to the project. The real host name is never sent silently. G and H devices are created by ordinary token with
synthetic names.

### Expected writes (Phase A)
| Table | Rows |
|---|---|
| auth.users / auth.identities | 3 / 3 |
| tenants / workspaces / employees / workspace_members | 2 / 2 / 3 / 3 |
| devices | 3 (F: `synthetic-f` by the agent; G, H by ordinary token) |
| work_sessions | 4 (F: S1 rated, S2 insufficient; G 1; H 1) |
| session_events, telemetry_samples, observations | those of F's two sessions only |
| activity_windows | about 3-4 for S1, 1 for S2, 1 for G, 1 for H |
| activity_ratings | F S1 `rated`, F S2 `insufficient` (one per session and formula), optionally G 1 |
| screenshots, Storage objects, analysis_* | **0** |
Denied attempts must write **0** rows; counts are taken before and after.

### Phase A checks (ordinary client tokens and the anon key only)
1. F on a synthetic desktop (Xvfb + `xfwm4`, scripted idle command, real windows with secret-looking titles, local test web
   server with canary paths and queries, real Chromium for domains), synthetic `policy.json` (source `synthetic-local`,
   workspace `ACT-WS`); consents given through the disclosures; screenshots off.
2. After clock-out: automatic upload; read F's rows with F's token; compare every field with the local record
   (tolerance 0.0005 on `rating`, 0.00005 on coverages); the `insufficient` row has a null rating and a fixed reason;
   unlisted apps and domains appear only as `OTHER`; scan all uploaded JSON and text for the canary markers, URLs, titles,
   paths, query strings and ports (expect none).
3. Replay: re-upload the same pending data; counts unchanged.
4. Denial: **anonymous** (no token), **G** (peer: read 0 F rows; update F's window and rating 0 rows; insert bound to F's
   session, employee or device refused; rebind G's own row to F's session refused; second rating id for F's session
   refused; delete refused) and **H** (other tenant: the same). Each UPDATE counts as denied only after the target is read
   back unchanged; a privileged table hash before and after (read-only; never offered as proof of client authorization).
5. Optional, on G's **own** row, restored afterwards: confirm the documented owner edit.
6. If an attack unexpectedly succeeds: stop that sequence, inventory it, report; no silent cleanup.
**Phase B (screenshots) stays separate** and is not part of this approval. Fixture cleanup stays separate.

## 5. Approvals requested
1. Apply the revised `20261203000000_activity_windows.sql` (tables `activity_windows`, `activity_ratings` only), through
   `apply_migration` (not `db push`), then rename the local file to the server's version and run the read-only
   post-checks (advisors; grants on the new tables; policy list; a first run of the constraints on PostgreSQL 17.12).
2. Create fixtures F, G, H (exact list above).
3. Run Phase A as written; the step-0 dry run has been done (twice) and is recorded in `docs/supabase/records/CLOCKIN_EVENTS_FIX.md`.
**Unchanged and open:** the privacy, consent, retention and local-law review is **unresolved** and must be completed before
any rollout involving real employees; server-side screenshot retention is not enforced; older-table MAINTAIN/REFERENCES/
TRIGGER cleanup, fixture cleanup (including A to E), policy changes and Phase 3 are outside this packet.
**Stopping here for explicit approval before any remote write.**
**Revision 3 stops here as well: fresh explicit approval is required before any remote write.**
