# Phase 3a hosted-verification approval packet (prepared 2026-12-03; **nothing in it has been executed remotely**)

Checkpoints: `f5e7ad8` (migration, tests, contract) and `6c0c4b9` (web app, docs); this packet is documentation on top. Project
`peicgddznzeumuftieok`. **This task was read-only with respect to Supabase:** no migration applied, no fixture created, no role assigned,
no Auth setting changed, no deployment, no `db push`, no history repair. The only remote requests were read-only SQL, the advisors, the
public `GET /auth/v1/settings`, an anonymous `GET /rest/v1/` and one CORS preflight, all with the publishable key (not recorded here).
**Stopping for explicit approval.** Local SQL, HTTP and Chromium results (in `HUB_CONTRACT.md`) are kept separate from hosted verification:
**nothing has been verified on the hosted stack.**

## 1. Review of the migration together with HUB_CONTRACT.md
### 1.1 What happens to existing memberships when `workspace_members.role` is added
`alter table ... add column if not exists role text not null default 'employee' check (role in ('manager','employee'))`. Every existing row
takes the default `employee`. The migration contains **no INSERT, UPDATE, DELETE, GRANT or REVOKE on `workspace_members`** (grep of the file)
and no data statement of any kind, so **no existing membership can become a manager**; managers exist only after a separate, owner-run
UPDATE (section 3). Local experiment on remote-shaped data (3 employees, 5 memberships incl. one employee in two workspaces and one
cross-tenant row): after the migration `managers = 0, employees = 5, total = 5`.
Remote today (observed): **9 memberships, all same-tenant, 0 cross-tenant**:
`ACT-WS`: F, G; `ACT-WS-X`: H; `TEST-WS`: A, C, D; `TEST-WS-B`: B; `TEST-WS-E`: E (all synthetic `xyz-live-*@example.com`); `DEV-WS`:
the one real account (`it2024098@rcciit.org.in`). **Expected after apply:** 9 rows, all `employee`, 0 managers. Consequence for the real
account: its `DEV-WS` membership becomes `employee`; nobody can manage `DEV-WS` in the hub until the owner provisions a manager; it would see
only its own workspace, an empty announcement list, and itself in People. Lock: `ADD COLUMN ... NOT NULL DEFAULT` is a constant default
(no table rewrite) and 9 rows; a brief ACCESS EXCLUSIVE lock.

### 1.2 Functions: execution context, search path, grants, caller authorization
Properties of the unapplied SQL as built on a local PostgreSQL 18.4 (**expected**; to be compared with the remote after apply):
| Function | Context | search_path | EXECUTE | Caller authorization |
|---|---|---|---|---|
| `is_workspace_member(uuid)`, `is_workspace_manager(uuid)`, `workspace_employee_id(uuid)` | DEFINER | `''` | authenticated only | answer only about `auth.uid()`; reveal nothing about anyone else; tenant of employee must equal tenant of workspace |
| `hub_my_workspaces()` | DEFINER | `''` | authenticated only | rows for the caller's own memberships only |
| `hub_people(uuid)` | DEFINER | `''` | authenticated only | refuses (42501) unless the caller is a member; manager: all members, employee: managers and self |
| `hub_list_announcements(uuid)` | DEFINER | `''` | authenticated only | refuses (42501) unless the caller is a member |
| `hub_post/update/delete_announcement` | **invoker** | `''` | authenticated only | the table policies authorize; the database fills the author; 0-row update/delete raises 42501 |
| `announcements_guard()` (trigger) | invoker | unset | postgres only | stops edits from changing workspace, author, id or creation time |
All 6 DEFINER functions set an empty `search_path` (checked: 0 without); every object inside is schema-qualified. No policy or function reads
user-editable claims (`user_metadata`, `app_metadata`, `email`); the only identity input is `auth.uid()` (5 uses).
**Remote specifics (observed):** `postgres` has `BYPASSRLS` (not superuser); the older tables are owned by `postgres`, RLS on, **not forced**, so
the DEFINER functions (owned by `postgres` when applied through `apply_migration`) read across rows as intended. The default ACL for **functions** created
by `postgres` in `public` is `{postgres=X/postgres}` only (no PUBLIC, anon, authenticated or service_role), so the migration's explicit grants to
`authenticated` are what make the API work, and nothing is executable by anon unless granted. Default ACL for **tables** is `anon`/`authenticated` = `xtm`
(REFERENCES, TRIGGER, MAINTAIN), `service_role` = `Dxtm`; the migration's `revoke all ... from anon, authenticated` neutralizes that for `announcements`,
as it did for the activity tables. `public` currently holds **no functions**, so there is nothing to collide with.
**Can a client role grant itself workspace access, change its role, or bypass the intended API?** No, by construction and by test:
`anon` and `authenticated` hold no INSERT/UPDATE/DELETE on `workspace_members`, `employees`, `workspaces` or `tenants`; the only write surface is
`announcements`, gated by manager RLS; the table API and the `hub_*` API apply the same rules; the local suite refuses promote-self, add-member, join-by-code,
cross-tenant manager rows, rebinding and re-attribution (103 hub checks; seven deliberate weakenings are caught). **Pre-existing and unchanged:**
`anon` and `authenticated` hold REFERENCES, TRIGGER (and MAINTAIN, which `information_schema` does not list on 17) on `workspace_members`, `employees`,
`workspaces`, `tenants`. These are not data privileges and are not reachable through PostgREST; they are the already-tracked older-table follow-up
(separate approval, not part of this migration). Expected advisor change after apply: a WARN per `SECURITY DEFINER` function executable by
`authenticated` (6), by design (each is caller-scoped); **not observable until applied**.

### 1.3 The existing agent's membership lookup and clock-in authorization are preserved
The agent (`SupabaseClient.listMemberships`) calls `employees?auth_user_id=eq.…&select=id,tenant_id,email` and
`workspace_members?employee_id=eq.…&select=workspace:workspaces(id,code,name,tenant_id)`; clock-in is gated by the cached membership, and the server
authorizes the upload through the `work_sessions`/`session_events` policies. The migration changes none of: those tables' policies, their
grants, the foreign keys behind the embedding, or the agent. **Local proof (same remote-shaped database, same employee, before and after the
migration):** the lookups and the clock-in upload path (session and event upserted twice) produced **byte-identical output**, and a forged clock-in for a
workspace the employee is not in was still refused (`sessions_member_insert`). The earlier suites (same-workspace isolation, upload retries, activity, analysis)
still pass with the migration applied (305 PASS / 13 EDIT / 5 LIMIT). The new `role` column is visible to an employee only on their own membership row.
**Known pre-existing quirk (unchanged):** the agent uses the first employee row for an auth user (`rows.get(0)`); `employees.auth_user_id` is not unique.
Remote today: 0 users with more than one employee row; 0 employees without an auth user.
### 1.4 Other review findings
- **Blocker for any hosted browser use (code, local):** `web/index.html` carries a meta CSP with `connect-src 'self'`. Meta and header policies
  intersect, so a site whose `config.js` points at the project URL would block its own API calls. The meta tag must be removed (header only) or
  generated from the configuration before a hosted run. Not changed in this task.
- **Not idempotent:** policies are created without `if not exists`; the migration is meant to apply once. A failure mid-way is a stop-and-report case.
- **Applied version will differ from the file name** (the platform stamps the apply time, as with `20261203105755`): the file is renamed afterwards,
  as before; no history repair, no `db push`.
- **No refresh handling in the app:** a hosted session ends when the access token expires (lifetime not observed); the user signs in again.
- **No quotas on announcements:** a manager can post without limit inside their workspace; no cross-workspace effect.
- **Open decision, retention:** section 5.

## 2. Read-only preflight on the project (OBSERVED REMOTELY, 2026-12-03)
| Check | Result |
|---|---|
| Project | `https://peicgddznzeumuftieok.supabase.co`, ref `peicgddznzeumuftieok` (the intended project); database `postgres` |
| Server | PostgreSQL **17.12** (local tests ran on 18.4; first 17 execution happens on apply) |
| Migration history | `20261130115433 phase1_min_tables`, `…115448 phase1_rls`, `…115503 phase1_evidence`, `…115516 phase2_observations`, `20261130121006 revoke_client_truncate`, `20261202145926 analysis_windows_findings`, `20261203105755 activity_windows`. Local files `0001`-`0004` still carry their old names (known; not repaired). The local `20261204000000_workspace_hub.sql` is **not applied**. The platform will stamp a new version on apply. |
| Prerequisites | `auth.uid()` present; `tenants`, `workspaces`, `employees`, `workspace_members`, `work_sessions` exist with RLS on, owned by `postgres`, not forced; `postgres` has BYPASSRLS; `workspace_members` columns exactly `workspace_id, employee_id, created_at` (no `role`) |
| Name collisions | none: no relation `announcement*`, no function `is_workspace_*`, `workspace_employee_id`, `announcements_guard` or `hub_*` in any schema, no policy, index or trigger of those names; `public` has no functions at all |
| Existing data | 6 tenants, 6 workspaces, 9 employees, 9 memberships (all same-tenant), 9 Auth users (8 `example.com`, 1 real account); 0 duplicate employee rows per user |
| Grants (older tables) | `anon`: REFERENCES, TRIGGER; `authenticated`: REFERENCES, SELECT, TRIGGER; `service_role`: REFERENCES, TRIGGER, TRUNCATE on `workspace_members`, `employees`, `workspaces`, `tenants` (MAINTAIN not listed by `information_schema`) |
| Policies (older tables) | one read policy each: `employees_self_read`, `members_self_read`, `workspaces_member_read`, `tenants_member_read` |
| Default ACLs (`postgres`, `public`) | functions `{postgres=X}` only; tables `anon`/`authenticated` `xtm`, `service_role` `Dxtm`; sequences `postgres` |
| Advisors (security) | one WARN: leaked-password protection disabled (unchanged) |
| Auth settings (public `/auth/v1/settings`) | **`disable_signup = false` (open sign-up is enabled)**; **email provider on, GitHub provider on**; no other external provider; anonymous users off; `mailer_autoconfirm = false` (confirmation required); phone off; SAML off. Not changed. |
| Not observable with the access used | Site URL and redirect allowlist, rate limits, password minimum length, token lifetime, SMTP settings, the leaked-password setting beyond the advisor (all dashboard/management settings) |
| API exposure | anonymous `GET /rest/v1/` returns an error, no path list; a CORS preflight from a foreign origin is answered `access-control-allow-origin: *` (CORS cannot be narrowed on the API) |
**Expected, not observed:** after apply, `workspace_members.role` exists with 9 rows `employee`; `announcements` exists with the 4 policies, grants
`authenticated` S/I/U/D and none for `anon`; 10 new functions with the properties of 1.2; one trigger; 5 indexes. Nothing was changed to make a check pass.

## 3. Proposed synthetic hosted verification (separate approvals A to E below)
All identities are **new** (no existing account, no password reset): Auth users created by owner SQL with locally generated passwords stored as bcrypt hashes only
(plaintext in `0600` temporary files, deleted afterwards, never logged), as in Phase A. Real accounts, real managers, real employee records, monitoring data, Storage
writes and fixture cleanup are **out of scope**. Only the publishable key and ordinary signed-in tokens are used by the tests; no service-role credential appears in a test.
| Id | Auth user (`example.com`) | Employee | Membership and role |
|---|---|---|---|
| M | `3a000000-0000-4000-8000-0000000000d1` `xyz-hub-m@` | `…c1` (T1) | **WA manager**, **WB employee** |
| E1 | `…d2` `xyz-hub-e1@` | `…c2` (T1) | WA employee |
| E2 | `…d3` `xyz-hub-e2@` | `…c3` (T1) | WA employee |
| X | `…d4` `xyz-hub-x@` | `…c4` (T1) | WB manager (same tenant; outsider to WA) |
| O | `…d5` `xyz-hub-o@` | `…c5` (T2) | WC manager (other tenant) |
| N | `…d6` `xyz-hub-n@` | none | signed in, **no employee record** |
| anon | none | | publishable key only |
Tenants T1 `3a000000-0000-4000-8000-0000000000a1`, T2 `…a2`; workspaces WA `…b1` code `HUB-A` and WB `…b2` code `HUB-B` (T1), WC `…b3` code `HUB-C` (T2).
(IDs shown abbreviated to the final group; the full UUIDs share the prefix `3a000000-0000-4000-8000-0000000000`.) Collision check on these IDs, emails and codes is part of step 1.

### Steps, each needing its own approval
**A. Fixtures (before the migration):** 6 `auth.users`, 6 `auth.identities`, 2 tenants, 3 workspaces, 5 employees, 6 `workspace_members` (no role column exists yet). Then, with
the **pre-migration** stack, a read-only agent smoke for E1: `keyring login` (E1) and the membership lookup show `HUB-A`; no clock-in, no collection.
**B. Apply** `20261204000000_workspace_hub.sql` through `apply_migration` (name `workspace_hub`; no `db push`, no history repair), then read-only post-checks on 17.12: column and
default; **all 15 memberships `employee`, 0 managers**; function properties (6 DEFINER, empty search_path, execute roles); policies; grants; the older tables' row hashes
unchanged; advisors diff (expect only the DEFINER warnings). Any failed check: stop and report the state; no repair or rollback without approval.
**C. Provision roles (owner SQL, exactly 3 updates):** `(WA, M)`, `(WB, X)`, `(WC, O)` to `manager`. Verify with a read-only query that M's `(WB, M)` row stays `employee`.
**D. Hosted tests** against the real Auth and PostgREST paths with ordinary credentials:
1. *Direct API* (tables and `rpc`), reusing `web/test/access_api_test.py` pointed at the project (the same assertions as the local run): M creates two announcements in WA, edits one,
   creates and deletes a temporary one; X posts in WB; O posts in WC. **M posts, edits and deletes in WB: refused (rights do not follow M into B)**, while M reads WB and sees WB's manager
   and themselves in People; E1 reads WA, is refused every mutation (post, edit, delete, promote, add member, join by `HUB-A` code); E1's People shows the manager and themselves, not E2; M's People
   shows everyone; X (same-tenant outsider) and O (other tenant) are refused reads, People and every mutation in WA by changing the workspace or record id, and direct table reads by id return nothing;
   N gets an empty workspace list and refusals; anonymous gets 401/403 on every table and function; a forged or tampered token is anonymous.
2. *Unchanged targets:* after each denied group, the target rows are read back with the owner's token and compared; a privileged read-only fingerprint of every table before and after must be identical apart from the intended writes.
3. *Browser:* the static app served from `127.0.0.1` (not deployed; a local file server that sets the hosted CSP header) with `config.js` pointing at the project and the publishable key, driven by headless Chromium
   (`web/test/e2e.mjs` adapted to read the fixture passwords from a `0600` file): the same flows as the local run, including bypass attempts with a member's own session. **Needs the CSP change in 1.4 and the small
   server/adaptation first (local work, no remote effect).**
4. *Hosted-only questions this answers:* real GoTrue sign-in and JWT claims feeding `auth.uid()`, real PostgREST status codes and `Prefer: return=representation` behaviour on hidden rows, schema-cache pickup of the new functions after DDL (retry window recorded), CORS from a localhost origin.
**E. Agent smoke after the migration (E1):** the packaged agent (fix `b9a9ea3`) under the verified `synthetic-hub` hostname setup (private UTS namespace), private keyring, short profile path, **all optional collectors off**
(`collect.processes/network/gpu=false`; activity, apps, domains, log monitoring and screenshots never enabled): login; the membership lookup must equal step A's; `keyring clock-in --workspace HUB-A`, clock-out within seconds, automatic upload.
Plus an ordinary-token forged session insert for WB by E1: refused. Writes are in the table below. If the base CPU/RAM sampler produces rows, they are counted and reported (this is a synthetic host, not an employee); **if you want zero telemetry rows, say so and the smoke stops at the membership lookup and a refused forged insert.**

### Expected writes (all synthetic; cleanup is out of scope and stays separate)
| Table | Rows |
|---|---|
| `auth.users` / `auth.identities` | 6 / 6 (plus GoTrue-managed sessions and refresh tokens from sign-ins, not counted) |
| `tenants` / `workspaces` / `employees` / `workspace_members` | 2 / 3 / 5 / 6; then 3 role updates |
| `announcements` | 6 inserted by managers (API 5, browser 1), 2 edited, 2 deleted; **4 remain** (WA two, WB one, WC one) |
| E1 agent smoke | `devices` 1 (`synthetic-hub`), `work_sessions` 1, `session_events` 2, `telemetry_samples` and `observations` only if the base sampler fires in the seconds of the session (counted) |
| Denied attempts | **0 rows** (checked by fingerprint) |
| `activity_windows`, `activity_ratings`, `screenshots`, Storage objects, `analysis_*` | **0** |
Stop rules: any unauthorized write that succeeds, any unexpected write, or any failed post-check stops the sequence; nothing is silently restored or deleted.

## 4. Hosting checklist (no deployment; no credentials in this file)
| # | Item | State | Needs separate owner approval |
|---|---|---|---|
| 1 | Hosting target and framework for `web/` (static, no build) | undecided | yes |
| 2 | Public `config.js`: `apiUrl` = the project URL; `anonKey` = the **publishable** key fetched at deploy time (public by design, still not stored in this repository); `demoNotice` emptied; **never a service-role key** | to do | yes (publication) |
| 3 | CSP **as an HTTP header**: `default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self' https://peicgddznzeumuftieok.supabase.co; img-src 'self' data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'`; **remove or generate the meta CSP first (1.4)** | code change needed | no (local code) |
| 4 | Other headers: `Strict-Transport-Security`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`, a restrictive `Permissions-Policy`, `Cache-Control: no-store` for `index.html` and `config.js` | to do at the host | with 1 |
| 5 | Allowed origins: API CORS is `*` (observed, not adjustable); origin control is therefore the CSP and the host; the token is in memory only, so XSS is the risk (text-only rendering, strict CSP) | observed | no |
| 6 | Auth Site URL and redirect allowlist set to the hosted origin only (matters for recovery and confirmation emails; password sign-in itself does not redirect) | not observable | **yes** |
| 7 | **Open sign-up is enabled** and the **GitHub provider is on** (observed). The hub grants nothing without an owner-created `employees` row, but sign-up allows junk accounts and confirmation emails. Disable sign-up (an existing handover item) and the unused provider | observed, unchanged | **yes** |
| 8 | Password protection: leaked-password protection is **disabled** (advisor WARN; availability may depend on the plan); password minimum length not observable | observed, unchanged | **yes** |
| 9 | Email confirmation required (`mailer_autoconfirm = false`) | observed | no |
| 10 | Token lifetime and refresh (the app has none) | not observable | decision |
| 11 | Rate limits, SMTP, logging, backups | not observable | owner |
| 12 | Rollback of a deployment: unpublish the static site (no data effect); database rollback is separate and unapproved | n/a | n/a |

## 5. Decision still needed: announcement retention
Today a manager's delete is a **hard delete** and nothing is kept. Options: (1) keep as is (simplest; no history; an erroneous or malicious manager delete is unrecoverable);
(2) **soft delete** (`archived_at`, `archived_by`, hidden from the feed, purge after a stated period) with the retention period decided by the privacy review; (3) expiry per announcement;
(4) edit history. Announcements carry the author's work email and text written by managers; once real people are involved their retention is a data-protection question.
**Recommendation:** decide before applying, because choosing (2) changes the migration (a column, policies and a purge rule) and applying then altering costs a second migration. Until decided, the
verification can proceed with (1) on synthetic data only.

## 6. Status, blockers, and what is NOT being approved
Proposed migration: `supabase/migrations/20261204000000_workspace_hub.sql` (sha256 `b6acafe469e7e7c8095a46f44082915e9397fdbd2b47f76ab3dd67f9d88667ee`).
Blockers or prerequisites found: (a) the meta CSP (code) before any hosted browser run; (b) the retention decision (recommended before apply); (c) the small local tooling for step D3
(file server with the header, hosted-mode test configuration); (d) owner approvals for A to E and for the Auth/hosting items; (e) PostgreSQL 17 has not run these constraints or functions
(first run is the apply); (f) the privacy, consent, retention and local-law review remains **unresolved** and precedes any real person. **No remote blocker was found:** prerequisites hold, no collisions, no cross-tenant memberships, no duplicate employee rows.
Not part of any approval here: real managers or employees, monitoring data, Storage writes, fixture cleanup (including Phase A fixtures), older-table privilege or policy changes, Auth-setting changes, deployment, invites/joining, `workspace_type`.
