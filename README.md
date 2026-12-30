# KeyRing

KeyRing is an employee work-monitoring and task-management system for teams:

- a **desktop agent** (Java; command line `keyring` and a small window) that records work sessions and, only with the person's consent, evidence such as CPU/RAM, screenshots, app and site usage, idle time and system-log findings, and uploads it;
- a **web portal** (`web/`, static files, no build step) for workspaces, people, tasks with private reviews, a dashboard, activity monitoring, notifications, messages and an opt-in portfolio;
- a **Supabase backend** (`supabase/`): PostgreSQL with row-level security and about 130 SQL functions. There is no server of our own: the browser and the agent talk directly to Supabase, and **every access rule lives in the database**.

Linux/X11 is the supported agent platform; Windows is experimental; macOS is unrun. The portal is not deployed yet; the hosted Supabase project (`peicgddznzeumuftieok`) holds all 27 migrations (through `20261229`).

## Documentation

All documentation except this file lives in **`docs/`**; start at **`docs/README.md`** (the index). In short:

| You want to... | Read |
|---|---|
| understand the system in 15 minutes | `docs/ARCHITECTURE.md` |
| set up, run, test, add a feature, release | `docs/DEVELOPMENT.md` |
| call or change the backend | `docs/api/api_doc.md` |
| use or install the agent | `docs/agent/README.md`, `docs/agent/installation.md` |
| work on the portal | `docs/web/README.md` |
| work on the database | `docs/supabase/README.md`, `docs/supabase/DATABASE.md` |
| run or write tests | `docs/tests/README.md` |
| build, package, installers | `docs/build/README.md` |
| see what is left to build | `docs/pending.md` (features/backend), `pending_ui.md` (frontend-only beautification) |

## Repository map

```
src/                  desktop agent (Java) and its tests
web/                  portal: static ES modules, dev/ (servers, renderers, demo), test/
supabase/             migrations/ (the schema, append-only) and tests/ (SQL isolation tests)
extension/            browser extension for domain reporting (Chromium MV3, Firefox)
installer/ scripts/ mk/ Makefile config/ pom.xml setup.exe     build, packaging, platform tasks
ui/                   design mockups the portal screens were built from
docs/                 all documentation (index: docs/README.md)
pending_ui.md         frontend-only beautification checklist (sections 1–5 done, 6–9 pending)
```
Each code folder has a short `README.md` pointing to its documentation.

## Quick start

```sh
# portal against synthetic local data (no hosted contact); needs PostgreSQL tools, Node 22+, python3 psycopg, chromium for tests
npm ci && web/dev/up.sh 8795        # http://127.0.0.1:8795/ ; passwords in /tmp/hub-demo/passwords.json ; web/dev/down.sh to stop
# all portal checks
web/dev/run_checks.sh
# SQL tests
sh supabase/tests/run_local.sh
# agent
make setup && make start && make login EMAIL=you@example.com
mvn test
```
Details and troubleshooting: `docs/DEVELOPMENT.md`.
