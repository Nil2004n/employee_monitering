> **Superseded locally by `docs/supabase/contracts/WORKSPACE_ADMIN.md` (migration 20261211, applied hosted 2026-12-05).** The role words are now Owner / Admin / Collaborator; Admins can no longer promote or demote; ownership moves only through a confirmed transfer. This file describes the earlier rules.

# Classroom-style roles (migration `20261210000000_classroom_roles.sql`)

| Classroom | Stored role | Can |
|---|---|---|
| Owner teacher (exactly one per workspace) | `owner` | everything a teacher can; demote or remove teachers; hand ownership to a teacher; cannot be removed or demoted, and cannot leave until ownership is handed over |
| Teacher (co-teacher) | `manager` | every existing manager right (tasks, reviews, monitoring views of the workspace); read, turn on/off and reset the class code; promote a student to teacher; remove a student; leave |
| Student | `employee` | own work and records; see the teachers and themselves; leave |

- Roles are per workspace: a teacher of one class is only a student of another unless made a teacher there.
- Joining: a teacher turns the class code on; a person with an employee record **in the same organisation (tenant)** joins as a **student** with the code (case and spaces ignored). Wrong, disabled, rotated and cross-organisation codes get the same refusal. A code never gives a teacher role. Resetting stops the old code at once.
- Memberships and roles change only through `hub_join`, `hub_join_set`, `hub_join_info`, `hub_set_role`, `hub_remove_member` (no client table privilege; `workspace_join_codes` is closed to clients; anonymous can execute none).
- Differences from Google Classroom (deliberate): no open sign-up and no cross-organisation joining (tenant isolation is kept); workspaces are still created by the project owner, not by teachers; students do not see classmates (People shows them the teachers and themselves); no email invitations (class code only).
- Tests: `supabase/tests/classroom_isolation.sql` (68 checks, six weakenings caught), `web/test/classroom_api_test.py`, `web/test/e2e_classroom.mjs` (22 checks).
