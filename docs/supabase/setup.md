# Supabase project setup (first employee, agent settings)

State: every migration through `20261229` (all 27) is **applied** to the hosted project (list and dates: `docs/supabase/DATABASE.md`); private `evidence` bucket;
synthetic test data kept (`docs/supabase/records/FIXTURES.md`). Sign-in is **email and
password only**; there is no browser or OAuth sign-in. Do not run
`supabase db push`: repository filenames do not yet match the recorded
migration versions (`docs/history/status.md`).

## Create an employee (human actions)
1. Dashboard → Authentication → Users → **Add user** → *Create new user*: enter
   an email and a password and tick **Auto Confirm User**.
2. Authentication → Sign In / Providers: switch off every provider except
   Email (GitHub in particular; also delete the GitHub OAuth app and clear its
   secret in Supabase). **Sign-up is deliberately left as it is**: people register in the
   web portal (`#/signup`). This tool only signs in and clocks in; it has no registration. Until that
   page exists, an account someone self-registers has no workspace and so sees
   no data, but it is clutter; turn "Allow new users to sign up" off if you do
   not want any, and create employees in the dashboard (step 1).
3. Give that user a workspace (SQL Editor; change the email, run once):
   ```sql
   with t as (insert into tenants(name) values ('Dev') returning id),
   w as (insert into workspaces(tenant_id, code, name)
         select id, 'DEV-WS', 'Dev' from t returning id, tenant_id),
   e as (insert into employees(tenant_id, auth_user_id, email)
         select w.tenant_id, u.id, u.email from w, auth.users u
         where u.email = 'you@example.com' returning id)
   insert into workspace_members(workspace_id, employee_id)
   select w.id, e.id from w, e;
   ```
   For another user in the existing workspace (not yet tested):
   ```sql
   with w as (select id, tenant_id from workspaces where code = 'DEV-WS'),
   e as (insert into employees(tenant_id, auth_user_id, email)
         select w.tenant_id, u.id, u.email from w, auth.users u
         where u.email = 'second@example.com' returning id)
   insert into workspace_members(workspace_id, employee_id)
   select w.id, e.id from w, e;
   ```
4. On the machine: `~/.keyring-agent/keyring.properties` from
   `config/keyring.sample.properties` with the project URL and the
   **publishable** key (`make config SUPABASE_URL=... SUPABASE_KEY=...`).

An account that was created earlier through GitHub or Google has no password,
and once that provider is off it cannot sign in again.
Either create a new user as above, or open that user in the dashboard and use
*Send password recovery*. A sign-in already stored on a machine keeps working.

## Verify with the real application
5. `keyring start`, then `keyring login you@example.com` and type the password
   (hidden). The window offers the same email and password form.
6. `keyring status` shows the workspace. Clock in, wait for a screenshot of a
   non-sensitive screen, clock out, confirm `upload: confirmed by server`, and
   `keyring fetch-shot <id>`.
7. Refresh: with `auth.persist-tokens=true`, leave the agent signed in for more
   than the token lifetime (default 1 hour), record another session and confirm
   it uploads without signing in again.

For a new project, apply the migrations in numeric order first. Never apply
`0001`–`0003` without the rest. Local database tests:
`sh supabase/tests/run_local.sh`.
