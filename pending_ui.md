# Pending UI beautification

> **Scope: frontend visual polish only.** Work in this file is limited to CSS, layout, spacing, typography, icon sizing, colour, visual states and markup whose only purpose is presentation. Do **not** change backend calls, SQL, auth, routing, data logic, feature behaviour, or invent data to fill visual gaps. Everything blocked on backend/data is listed separately at the bottom.

**Status update 2026-12-30:** §1 Shared shell, §2 Dashboard, §3 Filter drawers, §4 Tasks page and §5 Create Task flow are implemented (all P1–P3 items) in `web/style.css`, `web/dashpage.js` and `web/taskspage.js`. Verified with the local demo at 1440px; `e2e_dashboard.mjs` 40/40, `e2e_crosslists.mjs` 28/28 and `e2e_taskmgmt.mjs` 29/29 passed. Sections 6–9 remain pending.

Reference mockups: `ui/` (13 images).
Current screens: `web/` — mainly `style.css`, `index.html`, and the page modules listed per item.

Conventions:
- Preserve every existing `data-testid` and interactive accessible name; browser tests depend on them.
- No `innerHTML`, no inline `style=` attributes, no inline scripts (`style.css` + CSSOM only, as required by the CSP).
- Keep the existing design tokens (`--line`, `--muted`, `--hover`, `--fg`), Inter typeface, 1440px mockup measurements (sidebar 248px, 14px base, 60px table rows, 600px modals, 560px edit drawer, 400px filter drawer).
- Mark an item done only after checking it at 1440px wide against the named mockup and confirming existing web tests still pass.

Legend: **P1** = highest visual impact, **P2** = fidelity polish, **P3** = refinement.

---

## 1. Shared shell (sidebar, nav, header)

Mockups: all `ui/Dashboard*.jpg`, `ui/Task Management*.jpg`, `ui/Time track.png` frames
Files: `web/index.html`, `web/style.css`, `web/shell.js`

- [x] **P1** Account tile: match the mockup's dark rounded-square initial tile treatment at the top-left (currently pastel tile); keep the dropdown arrow aligned right. (`shell.js`, `style.css`)
- [x] **P2** Sidebar nav icons: align stroke weight/size and spacing with the mockup's outline icon set; active row pill weight/colour. (`shell.js`, `style.css`)
- [x] **P2** Sidebar search input: match mockup height, radius, icon inset, placeholder tone. (`index.html`, `style.css`)
- [x] **P3** Workspace list rows: refine tile size (18px), gap, hover/active background, `⋯` button alignment. (`shell.js`, `style.css`)
- [x] **P3** `Create workspace` button and bottom `Help & feedback` link spacing/height. (`shell.js`, `style.css`)
- [x] **P3** Global focus-visible ring and hover states for nav rows/buttons/menus so keyboard focus is clearly visible and consistent. (`style.css`)
- [x] **P3** Sidebar/menu scrollbars and thin scrollbar styling inside drawers/tables. (`style.css`)

Mockups: `ui/Dashboard · Main (account-level).jpg`, `ui/Dashboard · Filter drawer (open).jpg`

---

## 2. Dashboard (`#/`)

Mockup: `ui/Dashboard · Main (account-level).jpg`
Files: `web/dashpage.js`, `web/style.css`

- [x] **P1** Stat cards: verify card height (92px), internal padding (20px 21px), 20px value weight, label colour, and uniform gaps at all six cards. (`style.css`)
- [x] **P2** Working hours card: refine header block (title/subtitle weight and spacing), legend alignment, chart gridlines/labels and bar label typography; make dimmed `Flagged`/`Idle` legend states intentionally styled rather than accidental. (`dashpage.js`, `style.css`)
- [x] **P2** Tasks card: tune subtitle/search/toggle/filter toolbar alignment and heights (32px controls), table header tone, row density, assignee stack spacing, and the `View all tasks` link position. (`dashpage.js`, `style.css`)
- [x] **P2** Workspace pulse cards: match padding, tile size (32px), title/role hierarchy, avatar stack inset, `Your hours` block, progress bar height, `Next due` / `Now` footer line spacing. (`dashpage.js`, `style.css`)
- [x] **P3** Empty state for Working hours: style it as a calm empty placeholder inside the chart area instead of floating helper text above an empty axis. (`dashpage.js`, `style.css`)
- [x] **P3** Greeting/date header spacing and vertical alignment with the date-range pill. (`dashpage.js`, `style.css`)

---

## 3. Filter drawers (Dashboard and Tasks)

Mockups: `ui/Dashboard · Filter drawer (open).jpg`, `ui/Task Management · Filter drawer (open).jpg`
Files: `web/filters.js`, `web/style.css`

- [x] **P1** Section rhythm: heading→first row gap, 26px section spacing, divider absence like mockup, 24px drawer body padding. (`style.css`)
- [x] **P2** Checkbox/radio rows: refine 16px box/control size, horizontal alignment with labels, count alignment right, hover row tint. (`style.css`)
- [x] **P2** Workspace rows: tile/role-chip/label spacing; role chip typography and padding. (`filters.js`, `style.css`)
- [x] **P2** Priority chips: flag icon size/alignment, active chip border/background, count spacing. (`filters.js`, `style.css`)
- [x] **P2** People pickers: combo button height/typography, expanded panel border/shadow, search row height, person row avatar/text/workspace dots/count spacing, footer padding. (`filters.js`, `style.css`)
- [x] **P3** Footer: keep sticky bottom action bar; match 16px padding, Clear button width, primary Apply fill radius/height. (`style.css`)

---

## 4. Tasks page (`#/tasks`)

Mockup: `ui/Task Management · List View.jpg`
Files: `web/taskspage.js`, `web/tasktable.js`, `web/style.css`

- [x] **P1** Page header: `Tasks` heading + `+ Create task` button vertical alignment and height (36px) matching the mockup. (`taskspage.js`, `style.css`)
- [x] **P1** Table polish: row height 60px, cell padding, header background `#faf9f7`, sort icon size/opacity, leading completion circle size/stroke, row hover/menu alignment. (`tasktable.js`, `style.css`)
- [x] **P2** Task cell hierarchy: title weight 600/14px, `TSK-` reference chip styling, workspace tile + name + role subline spacing. (`tasktable.js`, `style.css`)
- [x] **P2** Priority and Status pills: match height 26/22px, radius, flag/dot alignment, chevron spacing, dropdown-width behaviour. (`tasktable.js`, `style.css`)
- [x] **P3** Completed-row treatment: faded text/pills and green check circle consistent with mockup. (`tasktable.js`, `style.css`)
- [x] **P3** Pager: spacing, rows-per-page select height, page button size/active black state, count text alignment. (`style.css`)
- [x] **P3** Tabs (`Tasks N` / `Draft N`): underline weight/offset and tab count typography. (`taskspage.js`, `style.css`)
- [x] **P3** Empty state box: dashed border, padding, title/hint hierarchy. (`style.css`)

---

## 5. Create Task flow

Mockups: `ui/Task Management · List View-1.jpg` (actually Create Task), `ui/Create Task · 2..6*.jpg`
Files: `web/taskforms.js`, `web/style.css`

- [x] **P1** Dialog frame: 600px width, 14px radius, header padding (22px 24px 4px), 20px title, 13px subtitle, footer button alignment (Cancel ghost + primary). (`style.css`)
- [x] **P2** Form fields: consistent 36px input/select/date height, 12px horizontal padding, 8px radius, label 13px/500, required star tone, helper text 12px. (`style.css`)
- [x] **P2** Description editor: toolbar presentation matching the mockup (tool button sizing, separators, bar background, textarea padding/line-height); keep the current behaviour unchanged. (`taskforms.js`, `style.css`)
- [x] **P2** Three-column Status/Priority/Due date row: equal heights, leading dot/flag/calendar alignment, consistent chevron inset. (`taskforms.js`, `style.css`)
- [x] **P2** Assign-members chip field: 36px min-height, chip pill padding/avatar size, focus/open border, member list panel shadow, search row, row heights, footer count copy. (`taskforms.js`, `style.css`)
- [x] **P2** Attachments area: make the disabled state visually obvious and **visible** — the `.dropzone .soonnote` is currently hidden by CSS, so the inert dropzone looks active. Show the “not available yet” note (visual-only fix). (`style.css`)
- [x] **P3** Workspace dropdown: check layering/offset so the open list does not awkwardly clip/cover the Task name field; match row height 40px, tile 20px, role chip, check mark/disabled lock placement. (`taskforms.js`, `style.css`)
- [x] **P3** Nested Create Workspace modal: match backdrop level, 44px initial tile, colour swatch 26px/selected ring, Upload image disabled treatment, info box padding. (`taskforms.js`, `style.css`)
- [x] **P3** Nested Invite Member modal: locked-workspace row styling, helper copy spacing, buttons; match layering over Create Task. (`taskforms.js`, `style.css`)
- [x] **P3** Invitation toast: dark toast width/radius/padding, check circle size, title/subtitle type, action button styling, top offset. (`kit.js`, `style.css`)

---

## 6. Edit Task drawer

Mockup: `ui/Edit Task · 1 · Drawer with members and pending invitations.jpg`
Files: `web/taskforms.js`, `web/style.css`

- [ ] **P1** Drawer frame: 560px width, header padding (22px 24px), 18px title, body padding, footer border/padding, button heights. (`style.css`)
- [ ] **P1** Section headers/count badges (`Assigned members`, `Pending invitations`, `Attachments`, `Comments`): consistent 14px headings, pill count badge sizing. (`taskforms.js`, `style.css`)
- [ ] **P2** Member list: row padding, avatar 28px, name/sub typography, `Remove` ghost button size; align job title/email subline neatly. (`taskforms.js`, `style.css`)
- [ ] **P2** Add-member row: select + `Add` button heights, spacing, full-width feel. (`taskforms.js`, `style.css`)
- [ ] **P2** Pending invitation rows: dashed border, mail avatar circle, email + `Pending` pill alignment, invited-date copy, Resend/Cancel ghost buttons. (`taskforms.js`, `style.css`)
- [ ] **P2** Description area: style the description box to match the mockup's editor treatment as closely as possible without changing behaviour; if a toolbar cannot be shown for a read-only/plain field, keep the frame/padding consistent with the select fields. (`taskforms.js`, `style.css`)
- [ ] **P2** Footer: align `Last saved`, Cancel, Save changes with the mockup; make the extra `Delete task` button (left side) sit calmly without crowding. (`taskforms.js`, `style.css`)
- [ ] **P3** Drawer scrollbar styling and shadow; info banner (`et-info`) tone/radius/typography. (`style.css`)
- [ ] **P3** Reference chip `TSK-0024` + `Created … by …` meta line spacing (match mockup's middle-dot separation). (`taskforms.js`, `style.css`)

---

## 7. Activity Monitoring — team page (`#/activity`)

Mockups: `ui/Time track.png` (Activity Monitoring team frame, collaborator frame, filter drawer)
Files: `web/activitypage.js`, `web/style.css`

- [ ] **P1** Three summary cards: height/padding consistency with dashboard cards, big value typography, stack-bar treatment, subcopy hierarchy. (`activitypage.js`, `style.css`)
- [ ] **P1** Team members table: header tone, row height, member cell avatar/name/email spacing, workspace cell tiles/count, task-count cell, Tracked column alignment, `View details` pill button size/hover. (`activitypage.js`, `style.css`)
- [ ] **P2** Team activity chart: label alignment, gridline/axis tick typography, bar height/radius, right-side duration labels, legend presentation, spacing around the SVG. (`activitypage.js`, `style.css`)
- [ ] **P2** Collaborator banner: lock badge size, title/copy spacing, background/border tone matching mockup. (`activitypage.js`, `style.css`)
- [ ] **P2** Locked rows: dashed bar treatment, row text tone, disabled `View details` state; make them look intentional and readable. (`activitypage.js`, `style.css`)
- [ ] **P2** Team filter drawer: header/subtitle, section spacing, checkbox/radio rows, footer Reset/Apply; align with Filter tasks styling. (`activitypage.js`, `style.css`)
- [ ] **P3** Sort select/pager alignment and toolbar spacing with search/date-range/Filter. (`activitypage.js`, `style.css`)
- [ ] **P3** Empty/no-activity states styled like other panels. (`activitypage.js`, `style.css`)

---

## 8. Activity Monitoring — member page (`#/activity/m/<email>`)

Mockup: `ui/Time track.png` (member detail frames)
Files: `web/activitypage.js`, `web/style.css`

### Header and tabs
- [ ] **P1** Header spacing: back link, avatar 44px, name/email hierarchy, date-range pill; keep alignment across breakpoints. (`activitypage.js`, `style.css`)
- [ ] **P2** Five tabs: underline/active weight and spacing matching mockup. (`style.css`)

### Overview
- [ ] **P1** Summary cards: stack-bar/legend presentation, label/date/value spacing, card height; keep placeholders (`–`) clearly styled rather than cramped. (`activitypage.js`, `style.css`)
- [ ] **P1** Activity timeline: axis labels alignment, track height/radius, work/break block colours, `In` / `Out` / `Live` pill placement and clipping (pills currently can overlap row edges), gap label positioning, legend wrapping and symbols. (`activitypage.js`, `style.css`)
- [ ] **P2** Totals row: six-column alignment at 1440 and responsive wrapping; strong value size and sub-label typography. (`activitypage.js`, `style.css`)
- [ ] **P2** Workspaces & tasks card: header badges, `Collapse all` button, day-row background/chevron, indentation of workspace rows, column widths and numeric alignment, task-time table. (`activitypage.js`, `style.css`)
- [ ] **P3** Scroll containers inside tables and card spacing consistent with Dashboard/Tasks panels. (`style.css`)

### Screenshots
- [ ] **P2** Day headings and 4-column grid spacing; card radius/shadow; thumbnail aspect ratio and placeholder state. (`activitypage.js`, `style.css`)
- [ ] **P2** Caption layout: time/workspace/delete icon alignment, truncation behaviour. (`activitypage.js`, `style.css`)
- [ ] **P2** Screenshot delete modal presentation (thumbnail row, copy hierarchy, Cancel/disabled Delete button) matching `Time track.png`. (`activitypage.js`, `style.css`)

### Websites & Apps
- [ ] **P2** Day group headers, row spacing, icon tile (initial avatar) sizing, name/type/bar/duration hierarchy, right-aligned category label width. (`activitypage.js`, `style.css`)

### System Usage
- [ ] **P1** Panel layout polish: heading/subtitle spacing, per-session blocks, telemetry chart framing/legends/axis labels so the tab visually matches the overall design system. (`activitypage.js`, `web/telemetry.js`, `style.css`)

---

## 9. Global components and states

Files: `web/kit.js`, `web/style.css`

- [ ] **P1** Modal/drawer overlay: backdrop opacity, shadow, radii, nested-overlay stacking (Create Workspace / Invite Member over Create Task). (`style.css`)
- [ ] **P2** Tooltips: dark card padding/radius/arrow-less positioning, text hierarchy, wrapping; ensure they do not overflow viewport edges. (`style.css`)
- [ ] **P2** Buttons: unify `.primary`, `.ghostbtn`, `.textbtn`, `.iconbtn`, `.danger` heights/hover/disabled states across pages. (`style.css`)
- [ ] **P2** Pills/status/priority tokens: reconcile every page's pill to one set of sizes/weights/radii. (`style.css`)
- [ ] **P3** Loading/error/empty states: consistent typography and spacing across panels. (`style.css`)
- [ ] **P3** Focus rings, disabled contrast, hover transitions and reduced-motion respect. (`style.css`)

---

## 10. Blocked — do NOT implement under frontend beautification

These differences from the mockups require backend/data or behavioural changes. Leave them as honest placeholders (`–`, dimmed legend, disabled controls with visible notes) until separately approved:

- Active / Idle / Flagged daily and per-task splits, stacked chart segments, flagged-time sublines and "M tracking" pulse counts.
- Task-linked pending invitations, pending assignee avatars/tooltips, Resend/Cancel from a task, Invitations list page.
- Rich-text formatting for task descriptions, @mentions/notifications, attachments upload/download/list, avatar image and workspace image uploads.
- Screenshot deletion backend, flagged screenshot markers, app/site categories and category pills.
- System Usage overall average/peak cards, device card, day groups and range-adaptive charts.
- Member-level Filter drawer and member-page Filter button logic; Activity filter active-dot state.
- Job titles in the Activity Monitoring team table (data source change).
- Bulk selection and bulk actions on the task table; fixing the default Tasks scope/filter behaviour; correcting stat semantics ("Task created", tracked-time `0h 00m` fallback); server-side facet counts.
- Any change to mockup-superseded `dashboard-original.jpg` screens.

---

## 11. Completion checklist

- [ ] Side-by-side check at 1440px for every listed mockup (Dashboard, Filter drawers, Tasks, Create Task 2–6, Edit Task, Time track board frames).
- [ ] Narrow-width checks (760px / 1100px) for collapsed sidebar, tables and modals.
- [ ] No visual regression in user text rendering, tooltips, menus, focus order or keyboard accessibility.
- [ ] `web/test` browser journeys still pass (all `data-testid` hooks and accessible names intact).
- [ ] CSP checks still pass (no inline styles/scripts/`innerHTML`).
- [ ] No backend, SQL, API, routing or feature-behaviour changes in the diff.
