# Web portal: configuration, hosting and roles

`web/` is a static ES-module app (no build step). Needs Node 22+. **Plain `npm run dev` serves the frontend and the browser talks directly to our hosted Supabase project.** No local database, Docker, shell wrapper or environment variable is needed.

```sh
npm ci
npm run dev        # Frontend: http://127.0.0.1:8787/   Backend: https://peicgddznzeumuftieok.supabase.co   (Ctrl+C stops it)
```

**The public Supabase config (no setup needed).** The single checked-in source of truth is **`web/supabase.public.js`**:
- `SUPABASE_URL`: pinned to `https://peicgddznzeumuftieok.supabase.co` (any other value is refused).
- **`SUPABASE_PUBLISHABLE_KEY`**: the project's *publishable* key (`sb_publishable_...`; Supabase dashboard, Project Settings, API Keys). **It holds the project's real publishable key.** If it is ever missing or replaced by a placeholder, `npm run dev` stops with a setup error naming this file and field. The key is public by design, but the server refuses a secret key (`sb_secret_...`), a service-role or legacy JWT key, a database password or a connection string, a wrong URL, and a missing or placeholder value. Nothing reads the key from the environment, and nothing fetches it for you.

**This is the real project.** Sign-up creates real accounts. Whether it also sends a confirmation email depends on the project's Auth setting *Confirm email*, a hosted setting this repository does not change. If the project does not require confirmation, sign-up signs the person straight in with no email step. If it does, the app shows a "check your email" page; after the link is opened you sign in with your password (the link may land on the project's Site URL, which can show "site can't be reached": the address is still confirmed). Other points: the screenshot viewer is enabled (owner decision 2026-12-05; it fetches an image only if the database already allows that reader, with the viewer's own sign-in — see `docs/supabase/contracts/SCREENSHOTS.md`); there is no local inbox. The page uses the key in the `apikey` header only; once someone signs in, requests also carry that user's access token as the bearer (the publishable key is never a user bearer token). A confirmation email returns to the page with the session in the address (`#access_token=...`): the app takes it, checks it with the provider and removes it from the address bar (the project's Auth *Site URL* / redirect list must include the origin you use for the redirect to land here; otherwise confirm, then sign in with the password). **Staying signed in:** the session (tokens, expiry, user; never the password) is kept in the tab's `sessionStorage`, so a reload keeps you signed in and closing the tab ends it; another tab starts signed out. It is renewed with the Auth refresh token shortly before the access token expires; sign-out clears it and revokes only that session at the provider (`/auth/v1/logout?scope=local`). A 401 that cannot be renewed ends the session with a message.

**What to look for in DevTools -> Network** (filter by `supabase`): every Auth call (`POST .../auth/v1/token?grant_type=password`, `.../auth/v1/signup`) and every screen's data call (`POST .../rest/v1/rpc/<function>`, e.g. `hub_my_workspaces`) goes **straight from the browser to `peicgddznzeumuftieok.supabase.co`**. The request headers show `apikey` (the public publishable key) and, after sign-in, `Authorization: Bearer <the user's access token>`. These requests **do not appear in the Node terminal**, which logs only the static files it serves (method, path, status, time; never keys or tokens). Do not commit HAR files or captures.

CSP: the HTML `<meta>` and the HTTP header carry the same policy; `connect-src` is `'self'` plus exactly `https://peicgddznzeumuftieok.supabase.co`; no other directive is loosened.

**Local database demo (explicit opt-in, synthetic data, no hosted contact): `npm run dev:local`.** One-time: `npm run db:start && npm run db:setup && npm run db:seed` (local PostgreSQL on 127.0.0.1:54329), then `npm run dev:local`; after a reboot only `npm run db:start`. `npm run db:stop` stops the database (data kept); `npm run db:reset` deletes `.local/`. Needs PostgreSQL server binaries (set `PGBIN` if not under `/usr/lib/postgresql/<version>/bin`); `PORT` / `LOCAL_DB_PORT` change ports. Its Auth endpoints are a **local stand-in for Supabase Auth, not GoTrue**, with a local mail outbox at `/dev/mail`; the data path is a transparent pass-through that holds no authorization logic. Synthetic accounts (`maya`, `eli`, `ana`, `sam`, `olive`, `nina`, `newt` @example.test) have random passwords in `.local/passwords.json` (mode 0600). `npm run build:hosted-test` renders the hosted configuration into `.local/hosted-test`. Details, click-through and tests: `docs/web/README.md`; contracts: `supabase/`. The older shell demo (`web/dev/up.sh`, `down.sh`, `run_checks.sh`) is optional and legacy: it starts a throwaway database and the local-database server for the test suites.

**Workspace roles** (per workspace; enforced by the database, not the page): [details and the separately approved backfill: `docs/supabase/contracts/WORKSPACE_ADMIN.md`]

| | Owner (one) | Admin | Collaborator |
|---|---|---|---|
| Workspace name, timezone, class code | yes | yes | read only |
| Invite Collaborators / remove Collaborators | yes | yes | no |
| Invite, appoint, demote or remove Admins | yes | no | no |
| Change roles, transfer ownership (typed confirmation) | yes | no | no |
| Remove or alter the Owner | no (transfer first) | no | no |
| Tasks, reviews, announcements | yes | yes | own tasks only; submit revisions |
| Read a member's task history | yes | yes | own only |
| Team overview tab (every member, role, task counts) | yes | yes | no (tab hidden, address refused) |
| Monitoring records of others (sessions, timesheets, telemetry, screenshots, ratings) | **only if the Owner granted it** (explicit, separate) | **only if the Owner granted it** | never |
| Leave the workspace | no (transfer first) | yes | yes |

**Sign-up:** `Create an account` on the sign-in page; confirm the address with the emailed link (locally nothing is sent: open `http://127.0.0.1:8787/dev/mail`). A new account has no workspace: create one (you become its Owner) or open an invitation link while signed in with the invited address. Invitations are single-use, expire after 7 days, can be revoked or resent, and work only for the confirmed address they were sent to. **Nothing is emailed:** after *Create invitation* the page shows "Invitation created. Copy and send this link." once; copy it and send it yourself (*Resend* makes a new link and ends the old one). A person who opens an invitation while signed out can sign in or create an account and is returned to the invitation.
