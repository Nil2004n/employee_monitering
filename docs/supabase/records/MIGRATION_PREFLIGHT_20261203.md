# Preflight for approval: `20261203105755_activity_windows.sql (applied 2026-12-03; formerly 20261203000000)` (NOT applied, nothing run remotely)

This is a request for approval, not a record of a change. Nothing in this file was executed against the project;
`supabase db push` was not run; no fixture was created and no live policy was changed.

## What the migration adds (one file, never applied, so it may still be edited)
Tables `activity_windows` (per-minute idle, application and browser-domain aggregates) and `activity_ratings` (one
derived row per session). Data contracts: `docs/supabase/contracts/ACTIVITY_CONTRACT.md` (`activity/3`), `docs/supabase/contracts/RATING_CONTRACT.md`
(`activity-rating/1`). The agent sends no raw input, titles, URLs or policy content, and no column is meant to hold
them. **The database does not enforce this**: `app_ms`, `domain_ms` and `browser_apps` accept any JSON object or array
under their size caps, so a modified client could write arbitrary text there (see `docs/supabase/records/LIVE_VERIFICATION_PACKET_PHASE2B.md`).

## Security properties (tested on a local PostgreSQL 18; the project runs 17.12)
- RLS enabled on both tables; `revoke all ... from anon, authenticated`, then `grant select, insert, update` to
  `authenticated` only: no DELETE, TRUNCATE, REFERENCES, TRIGGER or MAINTAIN for either role on these tables.
- Permissive own-row policies (read, insert, update) via `employees.auth_user_id = (select auth.uid())`, plus
  restrictive insert and update policies: the row's session, employee, workspace, tenant **and device** must equal
  the session's own.
- Local isolation tests (`supabase/tests/activity_isolation.sql`, run by `run_local.sh`) after the Option B hardening: **202 PASS, 13 EDIT, 5 LIMIT** on PostgreSQL 18.4 (17 not run locally)
  on both local builds. They cover reads, updates, deletes, truncate, forged bindings, rebinding, upsert take-over,
  anonymous access, bounded content, and the rating rules (a number only when rated; label fixed; 0-100).
- Documented limits (EDIT notices): the owner can edit their own rows; the server cannot verify numbers or names.
  No manager read access exists (Phase 3 role model).

## Checks to run before applying (read-only, after approval)
1. `list_migrations` on the project and compare to the local files; confirm `20261202145926` is the last applied.
2. Confirm neither table exists remotely and no object of the same name exists.
3. Apply with `apply_migration` (not `db push`), under the applied version recorded by the server; rename the local
   file to that version and update the references in the docs (as was done for `20261202145926`).
4. After applying: run `get_advisors` (security, performance) and compare the 7-aspect schema fingerprint with a
   local build; verify grants with a read-only privilege query (expect no DELETE/TRUNCATE/MAINTAIN on the new tables).
5. Live checks need explicit approval of fixtures (reuse the existing C, D, E fixtures only if approved): ordinary
   user tokens only; one upload of windows and a rating; replay; denied cross-employee and anonymous access.

## Not part of this approval
Privilege changes on the older tables (MAINTAIN/REFERENCES/TRIGGER), fixture deletion, any Storage change,
server-side screenshot retention, manager policies or read access, and anything for Phase 3.


**Superseded in part by Option B (2026-12-03, local):** see `docs/supabase/records/LIVE_VERIFICATION_PACKET_PHASE2B.md` revision 2 and
`docs/supabase/records/MIGRATION_DIFF_option_b.diff`. The JSON columns now have structure checks, ratings are unique per session and formula
version with the threshold decision enforced on integers, and policy/source/version fields are constrained.
