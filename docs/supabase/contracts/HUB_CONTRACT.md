# Workspace hub contract (Phase 3a; **applied to the hosted project 2026-12-05**; roles superseded by WORKSPACE_ADMIN)

Migration `migrations/20261204000000_workspace_hub.sql` (hosted version `20261205050613`). Web app: `web/`. Independent of Phase 2B: no activity,
rating, telemetry, screenshot or finding data is read or shown, and the agent is unchanged. Synthetic data and local verification; hosted application recorded in `docs/supabase/DATABASE.md`.

## Roles (minimal, workspace-scoped)
A role is a property of a **membership** (`workspace_members.role`, `manager` | `employee`, default `employee`), so one person
can manage workspace A and be an employee in B. There is no tenant-wide or global role in 3a.
- **Clients have no path to change a role or a membership** (no INSERT/UPDATE/DELETE grant on `workspace_members`): roles are
  provisioned by the owner. This is why there is no "grant a role" or "promote myself" function to attack. A UI for managers to
  invite people and change roles is a later, separately approved step.
- A membership counts only when the employee's tenant equals the workspace's tenant; a mistaken cross-tenant row grants nothing (tested).

## Two different codes (kept separate)
- `workspaces.code` is the **agent's clock-in code**. Members can read it (the agent needs it). It authorizes **nothing**: no
  policy or function in this migration treats it as a credential, and knowing it lets nobody read, join or write (tested).
- Joining is **not implemented** (it would create employee records, which is enrolment, not authorized here). Design for later
  (needs its own approval): a `workspace_invites` table with a random token stored **hashed**, a fixed role of `employee`, `expires_at`,
  `max_uses`/`used_count`, `revoked_at`, `created_by`; creation only by a manager of that workspace; redemption through one function that
  checks all of those and can never mint a manager; rate limiting; no reuse of `workspaces.code`; and the privacy/consent review done first.

## Access matrix (enforced in the database)
| Actor | Read workspace announcements | Post / edit / delete | People | Other workspaces (by changing an id) | Roles |
|---|---|---|---|---|---|
| Manager of the workspace | yes | yes (author is forced to be the caller) | everyone | refused | no client path |
| Employee (member) | yes | **refused** | managers and themselves | refused | no client path; cannot promote self |
| Same-tenant non-member | refused | refused | refused | refused | n/a |
| Manager of another tenant | refused | refused | refused | refused | n/a |
| Signed in, no employee record | refused | refused | refused | empty list | n/a |
| Anonymous | refused (no privilege) | refused | refused | refused | n/a |
A workspace id that does not exist and one the caller does not belong to are answered identically (`insufficient_privilege`).
A manager in A who is only an employee in B can read B but not manage B (workspace-scoped).

## Where each rule is enforced
| Rule | Enforced by | Test |
|---|---|---|
| read announcements = member of that workspace | RLS `announcements_member_read` (+ definer helper) | `supabase/tests/hub_isolation.sql` |
| post/edit/delete = manager of that workspace | RLS `announcements_manager_*`; edits cannot change workspace, author, id or creation time (trigger) | same |
| post is attributed to the caller | RLS check `author_employee_id = workspace_employee_id(...)`; the API fills it | same |
| People: manager sees all, employee sees managers + self | `hub_people` (security definer, explicit membership check) | same |
| no client change of roles or membership | no table privilege | same, and over HTTP |
| no anonymous access, no TRUNCATE | grants (`revoke all` then select/insert/update/delete to `authenticated`); execute on functions to `authenticated` only | same, `truncate_privilege.sql` |
| input limits (title 1-120, body 1-5000) | table checks | same |
| hiding the composer and edit/delete buttons | **UI only, display, not security** | `web/test/e2e.mjs` shows the server refuses the same actions |
| plain text only (no markup) | stored verbatim; the UI inserts text nodes and sends a strict CSP | e2e |
SECURITY INVOKER functions (`hub_post/update/delete_announcement`) let the table policies authorize writes; SECURITY DEFINER is used only
for the helpers (answer only about the caller) and for the three reads that need more than a table's own-row policy, each with an
explicit check and `search_path = ''`.

## Verification (local; nothing remote)
- Local PostgreSQL **18.4**: `supabase/tests/run_local.sh` **305 PASS, 13 EDIT, 5 LIMIT** on both builds (the earlier 202 plus 103 hub checks). Seven
  deliberate weakenings of the policies/helpers/grants/trigger are each caught by the suite.
- **PostgreSQL 17.11** (Supabase image, throwaway container, non-superuser BYPASSRLS `postgres` like the hosted project): `supabase/tests/run_pg17.sh`
  **305 PASS, 13 EDIT, 5 LIMIT** on both builds, including all 103 hub checks. The project runs 17.12; the first run on 17.12 itself is the apply.
- Agent compatibility across the migration (`tests/agent_compat.sh`, both runners): the agent's exact lookups and upload path give identical output before and after
  the migration for three employees, a session naming a workspace the employee is not in is refused by `sessions_member_insert` (0 rows), and 0 of the 5
  pre-existing memberships become managers. Three deliberate breaks are caught.
- HTTP, ordinary identities through the local gateway: `web/test/access_api_test.py`, 16 tests (including forged and expired tokens, direct
  table access with changed ids, and unchanged data afterwards).
- Real Chromium, `web/test/e2e.mjs`: 32 checks (manager flows, member without manager controls, outsider changing the workspace id,
  bypass attempts using the member's own session, markup shown as text).
- Content-Security-Policy, served configuration (`web/test/csp_unit_test.py` 10 checks; `web/test/csp_browser.mjs` 28 checks in real Chromium, no live call): header and meta
  are one generated string; hosted-test `connect-src` is exactly `'self'` plus the reviewed project origin; unrelated origins and every other directive stay enforced.
- **Not verified:** the real GoTrue and PostgREST (the gateway is a local stand-in with no authorization logic), PostgreSQL 17,
  hosting, browsers other than Chromium, accessibility review, load.

## Schema and operational changes that need separate approval (none applied)
1. Apply `20261204000000_workspace_hub.sql`: adds `workspace_members.role` (the only change to an older table; existing rows become
   `employee`), three helper functions, `announcements` (RLS, grants, trigger) and six `hub_*` functions exposed over the API.
2. Provision the first manager(s) of real workspaces (owner-run; there is deliberately no client path).
3. Decisions: People visibility (managers see everyone's email; employees see managers and themselves; the alternative is a shared
   roster). **Announcement retention is unresolved:** managers' deletes are hard deletes with no archive or deletion history. That is accepted for **synthetic
   announcements only**; retention, archiving and deletion history must be decided (and, if soft delete is chosen, migrated) **before any real rollout**.
4. Hosting and framework for `web/`, the production `config.js` (publishable key only), the CSP as an HTTP header, confirming that
   open sign-up is disabled, enabling leaked-password protection (existing advisor warning).
5. A real-stack verification (GoTrue + PostgREST) after step 1, with synthetic accounts only.
6. Later migrations: invite credential (design above), `workspaces.workspace_type`, manager tools for roles/invites.
The privacy, consent, retention and local-law review remains unresolved and must precede enrolling any real person.

## Hosted verification
Not done. The review, the read-only preflight, the proposed synthetic verification, the hosting checklist and the retention decision are in `docs/supabase/records/HUB_HOSTED_VERIFICATION_PACKET.md`.
