# KeyRing workspace hub (Phase 3a)

A small static web app: **sign in, workspace landing page, People, announcements**, with minimal workspace-scoped roles.
Plain ES modules, no build step, no dependencies. Synthetic data and local verification only; **nothing here is
deployed, and no live monitoring data is read.** The agent (`src/`) is untouched.

| File | Purpose |
|---|---|
| `index.html`, `app.js`, `api.js`, `config.js`, `style.css` | the app. All user text is inserted as text (never markup); a strict CSP; the access token lives in memory only |
| `../supabase/migrations/20261204000000_workspace_hub.sql` | **prepared, not applied**: role on memberships, helper functions, `announcements`, the `hub_*` functions |
| `../supabase/HUB_CONTRACT.md` | roles, access matrix, where each rule is enforced, deferred items, changes needing approval |
| `dev/` | local demo only: `up.sh`, `down.sh`, `gateway.py`, `seed.sql`, `run_checks.sh` |
| `test/` | `access_api_test.py` (HTTP, ordinary identities) and `e2e.mjs` (real Chromium, over the DevTools protocol) |

## Run the local demo
```sh
web/dev/up.sh            # throwaway local PostgreSQL + synthetic data + gateway on http://127.0.0.1:8787/
cat /tmp/hub-demo/passwords.json   # random synthetic passwords for maya (manager), eli, ana, sam, olive, nina
web/dev/down.sh          # stop and delete everything
web/dev/run_checks.sh [screenshot-dir]   # up, run all web checks, down
```
Needs PostgreSQL server tools (default `/usr/lib/postgresql/18/bin`), Python 3 with `psycopg`, Node 22+, and Chromium for the
browser test. The local SQL access suite is `supabase/tests/run_local.sh` (includes `hub_isolation.sql`).

## What the local gateway is, and is not
The hosted project would serve sign-in (GoTrue) and table/rpc access (PostgREST). Neither is installed here, so
`dev/gateway.py` offers the small subset the hub uses against a local PostgreSQL. It **contains no authorization logic**: each
request runs in a transaction as the role the token names, with `request.jwt.sub` set, as PostgREST does, so RLS, grants and
function checks decide. It does **not** prove PostgREST or GoTrue behaviour; that needs a run against the real stack after a
migration is separately approved. **Never deploy or point it at a real project.**

## Production configuration (not done)
Replace `config.js` (`apiUrl` = project URL, `anonKey` = the **publishable** key; never a service key). Serve with the CSP as
an HTTP header (including `frame-ancestors 'none'`). Hosting and framework are still an owner decision; this app has no build
step so it can move to any static host.
