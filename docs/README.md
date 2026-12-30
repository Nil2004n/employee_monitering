# KeyRing documentation index

The Markdown files outside `docs/` are the project `README.md` and the frontend beautification checklist `pending_ui.md`. Each part of the project has its own folder here; the matching code folder has a short `README.md` that points back.

| Section | Code | Documentation |
|---|---|---|
| **Start here** | - | `docs/ARCHITECTURE.md` (how the pieces fit, security rules, vocabulary), `docs/DEVELOPMENT.md` (setup, run, test, add a feature, release) |
| **API** | Supabase RPC + tables | `docs/api/api_doc.md` (every function, parameter, rule, error) |
| **Desktop agent** | `src/` | `docs/agent/README.md` (user guide and behaviour), `docs/agent/installation.md` |
| **Web portal** | `web/` | `docs/web/README.md` (files, pages, click-throughs, CSP, hosted harness), `docs/web/overview.md` (configuration, hosting, roles), `docs/web/installation.md` |
| **Database** | `supabase/` | `docs/supabase/README.md` (index), `docs/supabase/DATABASE.md` (tables, access, migrations and hosted status), `docs/supabase/setup.md`, `docs/supabase/applying-migrations.md`, `docs/supabase/contracts/` (rules of each feature), `docs/supabase/records/` (verification evidence and history) |
| **Tests** | `src/test`, `supabase/tests`, `web/test`, `extension/**/test` | `docs/tests/README.md` |
| **Browser extension** | `extension/` | `docs/extension/README.md`, `docs/extension/installation.md` |
| **Build, packaging, installers, scripts, config** | `Makefile`, `mk/`, `scripts/`, `installer/`, `config/`, `pom.xml` | `docs/build/README.md` |
| **Windows and macOS** | - | `docs/platforms/` (Windows installation, plans, implementation status) |
| **What to build next** | - | `docs/pending.md` (features/backend), `pending_ui.md` (frontend-only beautification backlog) |
| **History and evidence** | - | `docs/history/` (verification log, hand-over blockers and approvals, phase plan, CI report and logs) |

Rules: when you change behaviour, update `docs/api/api_doc.md` and the matching contract in the same commit, and remove the finished item from `docs/pending.md`. Paths inside the docs are written from the repository root.
