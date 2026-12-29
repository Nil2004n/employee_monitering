# Profile display name and global search: contract

## Display name (`20261218000000_profile_display_name.sql`; APPLIED to the hosted project 2026-12-23)
* `employees.display_name` (1 to 80 characters, trimmed, no control characters). Set with `profile_update(name)` (a blank clears it); read with `profile_get()`. A person can have one employees row per organisation: the update writes all rows of the caller's own login, so the name is the same everywhere.
* Other people see it only through `profile_names(workspace)`, which returns exactly the people `hub_people(workspace)` already lets the caller see. The `employees` table stays self-read (RLS).
* **No avatar link.** The portal's pinned Content-Security-Policy allows images from `'self'` and `data:` only (a test asserts a foreign image is blocked), so a link could never display, and loosening it would make every viewer's browser contact a third-party host. The portal draws an initials tile from the name. Uploaded avatars would need storage and a policy decision.
* Portal: Account page (`#/account`), the greeting and the account button, member lists and assignee pickers (`name (email)`).
* Verified: `tests/profile_isolation.sql` (21 checks); `web/test/e2e_account.mjs` (14 checks).

## Global search (`20261219000000_global_search.sql`; APPLIED to the hosted project 2026-12-23)
* `search_all(text, limit)` returns workspaces (by name), tasks (by title only, never instructions) and people (by name or email), at most `limit` (1 to 25) per kind. The text must be 2 to 100 characters and is matched literally (LIKE wildcards and backslashes are escaped).
* It repeats the visibility rules of the lists it searches: workspaces are the caller's live memberships (archived ones are shown, marked); an Owner or Admin sees every task of a workspace and everyone in it, anyone else only their own tasks and the Owner, the Admins and themselves. Members with an organisation mismatch are ignored, like everywhere else.
* Portal: the sidebar box (Enter) and `#/search/<text>`.
* Verified: `tests/search_isolation.sql` (36 checks; eight deliberate weakenings, all caught); `web/test/e2e_search.mjs` (15 checks).
