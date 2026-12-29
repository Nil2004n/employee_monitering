# Phase 3a hosted-verification approval packet, revision 2 (prepared 2026-12-03; **nothing in it has been executed remotely**)

Revises the packet at checkpoint `80cbd0c` (checkpoints under it: `f5e7ad8`, `6c0c4b9`). Revision 2 is **local code, test and documentation work only**: no migration applied, no fixture
created, no role assigned, no hosted test run, no deployment, no Auth setting changed, no `db push`, no history repair, **no live API call of any kind** (the browser checks below
disable name resolution and answer every non-loopback request locally). **Stopping for fresh explicit approval before the first remote write.**

## Revision 2a (checkpoint after `aae1644`): step 0 done, hosted-mode harness built and rehearsed locally
Only **step 0** was approved; steps A to E are **not** approved and **nothing remote was written**. Step 0 was done with read-only SQL and `list_migrations` only (no HTTP request to the live API, so the public Auth
settings were **not** re-observed; the previous observation stands, unchanged and unconfirmed).
**Step 0 result (read-only, 2026-12-03): identical to this packet.** PostgreSQL 17.12; history ends at `20261203105755`; counts 6 tenants / 6 workspaces / 9 employees / 9 memberships / 9 Auth users / 7 devices / 9 sessions / 22 events /
81 telemetry / 17 observations / 8 screenshots / 8 Storage objects / 2 analysis windows / 3 findings / 9 activity windows / 4 ratings; **no collisions** for the packet's IDs (`3a000000-…`), emails (`xyz-hub-*`), workspace codes
(`HUB-A/B/C`) or sessions; `workspace_members.role` absent, no `announcement*` relation, no function in `public`; `postgres` BYPASSRLS; no cross-tenant memberships; no duplicate employee rows.
**Proposed remote write inventory: UNCHANGED** (section 3). The harness asserts it explicitly (check F2: 6 announcements created, 2 edited, 2 deleted, 4 remain; F3: no other write succeeded).
**Harness built locally** (`web/test/`): `hosted_e2e.mjs` (steps D and the denied `work_sessions` check of E), `agent_lookup.mjs` (the membership lookup at three checkpoints), with `hosted_config.mjs` (explicit mode, project pin, credentials file, redaction),
`hosted_audit.mjs` (per-request contract), `hosted_api.mjs` (ordinary client); local rehearsal tooling in `web/dev/` (`hosted_rehearsal.sh`, `hosted_shape.sql`, `hosted_roles.sql`, `rehearsal_users.py`, `agent_lookup.sh`).
- **Explicit mode, pinned project:** no default mode (without `--hosted` it refuses; the local demo stays `web/test/e2e.mjs`); `--project` must equal `peicgddznzeumuftieok` exactly; the page's served configuration must equal the pinned origin and the publishable key before any credential is typed.
- **Credentials:** only from a local file that must be a regular file, not a link, owned by the user, mode **exactly 0600**, size 2 to 4096 bytes, JSON with exactly the six synthetic identities and their `xyz-hub-*@example.com` addresses and strong passwords; a missing file, any broader mode, a missing identity or a non-synthetic address is refused. Credentials are never accepted on the command
  line (unknown flags are refused and not echoed), never put in an environment variable (the publishable key is the only environment input), never printed (every output line is redacted of passwords, tokens and keys), and the harness takes no screenshots and no traces.
- **Ordinary sessions and a publishable key only:** every request, from the API client and from the page, is audited before it is sent: the pinned origin only; `apikey` must be the publishable key; the bearer is either that key (anonymous) or a signed-in user's token whose role is `authenticated`
  (`service_role`, admin and secret tokens are refused); only password sign-in, the six `hub_*` functions and five tables are reachable; **no admin, sign-up, user, recovery, storage, DDL or provisioning path exists**; a direct table write is allowed only as a probe declared to be denied, and a declared-denied operation that
  **succeeds stops the run** (exit 3).
- **It cannot provision:** it never inserts fixtures, never assigns roles, never touches Auth settings; the only writes that may succeed are the announcement API writes listed in the packet.
**Local results (all mock or local; no live call):** harness unit and CLI tests **23/23** (every refusal path: no `--hosted`, wrong project, missing or loose-mode credentials file, missing identity, non-synthetic address, credential on the command line, non-loopback mock, live disabled, a secret or `service_role` key, a served configuration that is not the pinned origin and key);
**dress rehearsal: 69/69 checks**, 143 audited requests, 47 denied probes with 0 succeeding, announcement writes created 6 / edited 2 / deleted 2 with 4 remaining; the real packaged agent's membership lookup **identical at all three checkpoints** (before the migration, after it, after the role updates; workspaces `HUB-A` and `HUB-B`); the
three role updates ran as the exact SQL of step C (3 rows; `(WB, M)` stays `employee`); the post-apply checks of step B ran on the rehearsal database; privileged counts around the harness unchanged except announcements 0 to 4, `work_sessions` unchanged and no row with the denied insert's id; no password, token or key in the harness output.
Two deliberate breaks (a manager-update policy weakened to members; `workspace_members` made updatable) each **stop the harness at the first unauthorized success**. The rehearsal uses random local passwords belonging to no hosted account; **no real fixture password has been prepared.**

## What changed in revision 2
1. **CSP fixed and tested.** The meta policy `connect-src 'self'` would have blocked a hosted site's own API calls. The policy is now generated in one place (`web/dev/render.py`) and written identically into the
   meta tag and the HTTP header; the `hosted-test` build allows only `'self'` and the exact reviewed project origin and a publishable key only. Checked in real Chromium with the served configuration (section 1).
2. **Agent smoke narrowed** to a membership-lookup comparison before and after the migration plus one explicitly listed denied-write check; **no hosted clock-in, device, session, event or sampler write** (section 3).
3. **Scope and writes reconciled**, with exact fixture IDs, the three role updates and the announcement writes (section 3). Hard delete is accepted for synthetic announcements only; retention is **unresolved before real rollout** (section 5).
4. **PostgreSQL 17 now run locally** (17.11, throwaway Supabase container): all suites pass, including the 103 hub checks (section 1). Post-apply checks on 17.12 are retained before any role is assigned.
5. Open sign-up, GitHub provider, leaked-password protection, hosting and fixture cleanup are **outside the requested approval** (section 4 and 6).

## 1. Local verification (kept separate from hosted verification; **none of this touched Supabase**)
| Check | Command | Result |
|---|---|---|
| SQL suites, PostgreSQL **18.4** | `supabase/tests/run_local.sh` | 305 PASS, 13 EDIT, 5 LIMIT on both builds (202 earlier + 103 hub) |
| SQL suites, PostgreSQL **17.11** (Supabase image in a throwaway container; `postgres` non-superuser with BYPASSRLS like the project; the other project's containers were not touched) | `supabase/tests/run_pg17.sh` | **305 PASS, 13 EDIT, 5 LIMIT on both builds; 103 hub checks**. Project is 17.12: its first run is the apply |
| Agent compatibility across the migration (both runners) | `supabase/tests/agent_compat.sh` | the agent's exact lookups and upload path **identical** before and after the migration for 3 employees; a session naming a workspace the employee is not in is refused by `sessions_member_insert`, 0 rows; **0 of 5** pre-existing memberships become managers. Three deliberate breaks (dropped `members_self_read`, an implicit manager, dropped `sessions_member_insert`) are each caught |
| HTTP access tests, ordinary identities through the local gateway | `web/test/access_api_test.py` | 16 OK |
| Browser end-to-end, demo configuration | `web/test/e2e.mjs` | 32/32 |
| CSP generator unit checks | `web/test/csp_unit_test.py` | 10 OK |
| **CSP, served configuration, real Chromium, no live call** | `web/test/csp_browser.mjs` | **28/28** |
| Maven / extension tests | not re-run (no Java or extension change since the last run: 281 / 5) | |
**Browser CSP checks (all local).** Builds: `demo`, `hosted-test` (publishable placeholder, not a real key) and a deliberate `regress` build (hosted config plus the old self-only meta). Each served by a static server
with the CSP header; Chromium launched with `--host-resolver-rules="MAP * ~NOTFOUND , EXCLUDE 127.0.0.1"` and every non-loopback request intercepted and fulfilled locally, so nothing can reach the network.
- *Every enforced policy:* exactly one meta policy and the HTTP header; each equals the generated string; header and meta agree on every directive except the header-only `frame-ancestors`; `connect-src` is exactly `'self'` (demo) or `'self' https://peicgddznzeumuftieok.supabase.co` (hosted-test). Every other directive is identical in both modes (`default-src 'none'`, `script-src 'self'`, `style-src 'self'`, `img-src 'self' data:`, `base-uri 'none'`, `form-action 'none'`), with no `unsafe-*`, wildcard or scheme source.
- *Allowed and blocked:* the configured project origin is **allowed** (the request left the page and was intercepted locally) and same origin is allowed; **blocked** by `connect-src`: an unrelated origin, another `supabase.co` project, a look-alike host starting with the project origin, the project host over plain http, the project host on another port, another loopback port. The demo build blocks the project origin (self-contained).
- *Not weakened:* in the hosted-test page, `eval`, inline script, a script from a foreign origin and an image from a foreign origin are all refused.
- *The app's own request:* signing in through the UI sends `POST https://peicgddznzeumuftieok.supabase.co/auth/v1/token` with `apikey` and `Authorization: Bearer` both equal to the publishable placeholder and no other credential; every request the page made went to the configured origin.
- *Regression:* with the old self-only meta and the hosted header the same request is **blocked** (`connect-src` violation for the project origin, no request leaves), which is the defect now removed.
- *Build guards (unit):* only the exact reviewed origin is accepted (not `http`, not another port, not a trailing slash, not a look-alike, not a wildcard); only `sb_publishable_...` or a legacy JWT whose role is exactly `anon` is accepted as a key (secret, `service_role`, `authenticated`, empty or padded keys are refused); a refused build leaves nothing behind; the app sources contain no key or project origin.

## 2. Review of the migration (unchanged from revision 1, abbreviated; full text in `docs/supabase/contracts/HUB_CONTRACT.md`)
- **Existing memberships:** `add column role ... not null default 'employee'`; the migration has no INSERT, UPDATE, DELETE, GRANT or REVOKE on `workspace_members`, so **no existing membership can become a manager**.
  Remote (observed in the previous pass) 9 memberships, all same-tenant: `ACT-WS` F, G; `ACT-WS-X` H; `TEST-WS` A, C, D; `TEST-WS-B` B; `TEST-WS-E` E (synthetic) and `DEV-WS` the one real account. Expected after apply: 9 rows `employee`, 0 managers; the real account's membership becomes `employee` and nobody can manage `DEV-WS` until the owner provisions a manager.
- **Functions:** 6 `SECURITY DEFINER` functions, all with `search_path = ''`, executable by `authenticated` only (project default ACL for functions grants nothing to anon or PUBLIC, so the explicit grants are what make the API work); the three write functions are `SECURITY INVOKER` so the table policies authorize them; identity comes only from `auth.uid()`.
- **No client path** to join, change a role or add a membership (no write grant on `workspace_members`, `employees`, `workspaces`, `tenants`); 103 hub checks and seven deliberate weakenings (each caught) on 18.4 and now 17.11.
- **Agent:** `listMemberships` and the upload path are unchanged and proven identical locally (section 1). Pre-existing, unchanged: anon/authenticated hold REFERENCES, TRIGGER and MAINTAIN on the older tables (not data privileges, not reachable through PostgREST; older-table follow-up, separate approval).
- **Not idempotent** (policies without `if not exists`): meant to apply once; the applied version will be a platform timestamp, and the file is renamed afterwards; no history repair.

## 3. Proposed synthetic hosted verification (each step needs approval; nothing is approved by this packet)
**Preflight, observed remotely in the previous pass (2026-12-03) and to be re-confirmed read-only as step 0:** project `peicgddznzeumuftieok`, PostgreSQL 17.12, history ends at `20261203105755`, no name collisions, `postgres` has BYPASSRLS, 6 tenants / 6 workspaces / 9 employees / 9 memberships / 9 Auth users, 7 devices, 9 sessions, 22 events, 81 telemetry, 17 observations, 8 screenshots, 8 Storage objects, 2 analysis windows, 3 findings, 9 activity windows, 4 ratings. Auth (public settings, observed, **not to be changed**): sign-up enabled, GitHub provider on, email confirmation required; advisors: leaked-password protection disabled. If anything differs materially: stop and ask.

### Exact fixture scope (new identities only; no existing account, no password reset; `example.com`)
Passwords: locally generated, stored only as bcrypt hashes, plaintext in `0600` temporary files deleted afterwards, never logged. No real manager, employee or monitoring data. IDs share the prefix `3a000000-0000-4000-8000-0000000000`:
| Object | ID |
|---|---|
| Tenant T1 / T2 | `3a000000-0000-4000-8000-0000000000a1` / `3a000000-0000-4000-8000-0000000000a2` |
| Workspace WA (`HUB-A`, T1) / WB (`HUB-B`, T1) / WC (`HUB-C`, T2) | `…b1` / `…b2` / `…b3` |
| Auth user M `xyz-hub-m@example.com`, employee | `…d1`, `…c1` |
| Auth user E1 `xyz-hub-e1@example.com`, employee | `…d2`, `…c2` |
| Auth user E2 `xyz-hub-e2@example.com`, employee | `…d3`, `…c3` |
| Auth user X `xyz-hub-x@example.com`, employee | `…d4`, `…c4` |
| Auth user O `xyz-hub-o@example.com`, employee | `…d5`, `…c5` |
| Auth user N `xyz-hub-n@example.com` (**no employee record**) | `…d6` |
| Auth identities (6) | generated at creation and recorded |
| Memberships (6, created **before** the migration, so no role column) | (WA,M) (WA,E1) (WA,E2) (WB,M) (WB,X) (WC,O) |
Anonymous = the publishable key alone. M is manager in WA and employee in WB; X is a same-tenant outsider to WA (manager of WB); O is the other-tenant manager (WC).

### Steps
**0. Read-only recheck** of the preflight and of collisions for the IDs, emails and codes above.
**A. Fixtures** (step 0 passes): the rows above. Then the **pre-migration agent membership lookup** for M (below).
**B. Apply** `20261204000000_workspace_hub.sql` through `apply_migration` (name `workspace_hub`; no `db push`, no history repair). Read-only **post-apply checks on 17.12 before any role is assigned:** `role` column and default; **all 15 memberships `employee`, 0 managers**;
6 DEFINER functions with `search_path ''` and EXECUTE for `authenticated` only; 4 policies and grants on `announcements` (authenticated S/I/U/D, anon none); trigger; the older tables' fingerprints unchanged; advisors (expect only the DEFINER warnings plus the existing one). Any failed check: **stop and report the state; no repair or rollback without approval.**
**C. Role provisioning (owner SQL; exactly three updates, 3 rows expected):** `update workspace_members set role='manager' where (workspace_id, employee_id) in (('3a…b1','3a…c1'), ('3a…b2','3a…c4'), ('3a…b3','3a…c5'))`. Verify with a read-only query that `(WB, M)` is still `employee` and that exactly 3 of 15 rows are managers (all synthetic). **No real manager is provisioned.**
**D. Hosted tests, direct API and browser, with ordinary credentials (publishable key + the user's own token only):**
1. Direct API (`web/test/access_api_test.py` adapted to the project and the fixture accounts): M creates two announcements in WA (A1, A2) and a temporary one (Atmp), edits A1, deletes Atmp; X creates one in WB (B1); O creates one in WC (C1). **M posts, edits and deletes in WB: refused (manager rights do not follow M into B)**; M still reads WB and sees WB's manager and themselves in People. E1 reads WA and is refused post, edit, delete, promote, add member and join-by-`HUB-A`-code; E1's People shows the manager and themselves, not E2; M's People in WA shows all three. X and O are refused reads, People and every mutation in WA by changing the workspace or record id, and direct table reads by id return nothing; N has an empty workspace list and is refused; anonymous is refused on every table and function; a forged or tampered token is anonymous.
2. After each denied group the target rows are read back with the owner's token and compared; a privileged read-only fingerprint of every table before and after must be identical apart from the listed writes.
3. Browser: the `hosted-test` build from `web/dev/render.py` (publishable key supplied at run time, never recorded) served from `127.0.0.1` by `web/dev/serve_static.py` with the CSP header, driven by headless Chromium against the **real** Auth and PostgREST: M signs in, posts A3 in WA through the UI, edits and deletes it; E1 sees no manager controls; the outsiders are refused; bypass attempts with a member's own session are refused. Harness: `web/test/hosted_e2e.mjs` (built and rehearsed locally, revision 2a); it reads the fixture passwords from a `0600` file and refuses anything else.
4. Hosted-only questions answered: real GoTrue sign-in and `auth.uid()` from the real claims, real PostgREST status codes and `return=representation` behaviour on hidden rows, schema-cache pickup of the new functions after DDL (retry window recorded), CORS from a localhost origin.
**E. Agent smoke, narrowed (identity M; the packaged agent `b9a9ea3`; private keyring, short profile path, no consents of any kind, screenshots and activity never enabled).**
- *Membership lookup comparison:* `web/test/agent_lookup.mjs` (the packaged agent; password handed over on stdin from the `0600` file; no clock-in): `keyring login` as M and read the membership list **before** the migration (step A), **after** the migration (after B) and **after** the role updates (after C). The three lookups must be identical (workspaces `HUB-A` and `HUB-B`, with their codes, names, tenant and employee id): the agent's lookup does not carry a role.
- *No hosted clock-in:* no `keyring clock-in`, no device creation, no session, no events, no sampler. The agent starts, signs in and reads memberships only. After the lookups a privileged read-only count must show **devices 7, work_sessions 9, session_events 22, telemetry_samples 81, observations 17 unchanged**.
- *Retained denied-write authorization check (explicit):* with M's own token, one `POST /rest/v1/work_sessions` with a new session id, `employee_id` = M's employee (`…c1`), `workspace_id` = WC (`…b3`, M is not a member), `tenant_id` = T2, any device id. **Expected:** refused with `new row violates row-level security policy "sessions_member_insert"` (the permissive policy checks only the employee binding, so this isolates the membership clause), **0 rows written**. Verified afterwards by a privileged count: `work_sessions` still 9 and no row with that id; M's own read of `work_sessions` returns 0.
- **Full hosted agent clock-in compatibility (device creation, session and event upload, sampler) is recorded as UNVERIFIED, not failed.** The local evidence stays: byte-identical lookup and upload path before and after the migration (3 employees, PostgreSQL 18.4 and 17.11), the earlier upload-retry suites, and the Phase A live run of the same agent against the previous schema.

### Reconciled write inventory (all synthetic; cleanup is out of scope and stays separate)
| Table | Change | Rows |
|---|---|---|
| `auth.users` / `auth.identities` | create | 6 / 6 (plus GoTrue sessions and refresh tokens from sign-ins, not counted) |
| `tenants` | create | 2 (T1, T2): 6 to 8 |
| `workspaces` | create | 3 (WA, WB, WC): 6 to 9 |
| `employees` | create | 5 (M, E1, E2, X, O; **N has none**): 9 to 14 |
| `workspace_members` | create 6, then **3 role updates** | 9 to 15; 3 managers, all synthetic |
| `announcements` | API: create A1, A2, Atmp (WA, by M), B1 (WB, by X), C1 (WC, by O); edit A1; delete Atmp. Browser: create A3 (WA, by M), edit A3, delete A3 | **6 created, 2 edited, 2 deleted, 4 remain (A1 edited, A2, B1, C1)** |
| `devices`, `work_sessions`, `session_events`, `telemetry_samples`, `observations` | **none** (agent smoke does not upload; the one denied insert writes nothing) | unchanged: 7 / 9 / 22 / 81 / 17 |
| `screenshots`, Storage objects, `activity_*`, `analysis_*` | none | unchanged |
| Every denied attempt | none | **0 rows** (checked by fingerprint) |
Totals after: 15 Auth users, 8 tenants, 9 workspaces, 14 employees, 15 memberships, 4 announcements.
Stop rules: an unauthorized write that succeeds, an unexpected write, or a failed post-check stops the sequence; nothing is silently restored or deleted.

## 4. Hosting and configuration checklist (no deployment; no credentials in this file)
| # | Item | State | In the requested approval? |
|---|---|---|---|
| 1 | Hosting target and framework for `web/` | undecided | **no** |
| 2 | Public configuration: generated `config.js` with `apiUrl` = the reviewed project origin and the **publishable** key fetched at run time (never a service-role key); `render.py` refuses anything else | **tooling done and tested locally** | publication: no |
| 3 | CSP: one generated string in the meta tag and the HTTP header (`connect-src 'self' https://peicgddznzeumuftieok.supabase.co`, header adds `frame-ancestors 'none'`) | **fixed and tested locally** (section 1) | no |
| 4 | Other headers at a host: `Strict-Transport-Security`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`, a restrictive `Permissions-Policy`, `Cache-Control: no-store` for `index.html` and `config.js` | to do at the host | **no** |
| 5 | Allowed origins: API CORS is `*` (observed, not adjustable); origin control is the CSP and the host | observed | no |
| 6 | Auth Site URL and redirect allowlist | not observable | **no** |
| 7 | **Open sign-up enabled; GitHub provider on** (observed) | observed, **unchanged** | **no, left for a separate approval** |
| 8 | Leaked-password protection disabled (advisor); password minimum length not observable | observed, **unchanged** | **no, left for a separate approval** |
| 9 | Token lifetime and refresh (the app has none: sign in again when the token expires) | not observable | no |
| 10 | Fixture cleanup (Phase A fixtures and the new ones) | not requested | **no** |

## 5. Announcement retention (unresolved before any real rollout)
Managers' deletes are **hard deletes**: nothing is archived and there is no deletion history. This is **accepted for synthetic announcements only**, so the verification can proceed on it. Before any real rollout it must be decided
whether announcements are retained, archived (for example `archived_at` and `archived_by`, hidden from the feed, purged after a stated period), expire, keep edit history, and who may recover a deleted one, as part of the privacy, consent, retention and local-law review. A change away from hard delete is a later migration
(a column, policies and a purge rule). Recorded in `docs/supabase/contracts/HUB_CONTRACT.md` and `docs/history/status.md`.

## 6. Status, blockers, and what is NOT being approved
Proposed migration: `supabase/migrations/20261204000000_workspace_hub.sql` (sha256 `b6acafe469e7e7c8095a46f44082915e9397fdbd2b47f76ab3dd67f9d88667ee`, unchanged).
**Blockers:** none remote, and no remaining local prerequisite (the hosted-mode harness exists and is rehearsed, revision 2a). **Unverified:** the real GoTrue and PostgREST behaviour, PostgreSQL 17.12 itself, a hosted agent clock-in, hosting. **Open:** the privacy, consent, retention and local-law review precedes any real person; announcement retention (section 5).
**Approval requested (fresh, before the first remote write), as separate steps:** 0 and A (read-only recheck, fixtures, pre-migration lookup); B (apply and post-checks); C (three synthetic role updates); D (hosted API and browser tests); E (membership-lookup comparison and the one denied write).
**Not part of any approval here:** real managers or employees, monitoring data, a hosted clock-in or any device/session/event/sampler write, Storage writes, fixture cleanup, older-table privilege or policy changes, open sign-up, the GitHub provider, leaked-password protection or any other Auth setting, hosting or deployment, invites or joining, `workspace_type`, `db push`, history repair.
