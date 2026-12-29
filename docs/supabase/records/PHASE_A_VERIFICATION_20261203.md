# Phase A live verification record (2026-12-03; project `peicgddznzeumuftieok`; synthetic data only)

Authorized: Phase A only, packet `docs/supabase/records/LIVE_VERIFICATION_PACKET_PHASE2B.md` revision 3, agent fix `b9a9ea3`, documentation
checkpoint `c63e3af`. **Not done (not authorized):** Phase B screenshots, Storage writes, any historical audit or repair,
fixture cleanup, other policy or privilege changes, real employee enrollment. Nothing pushed.

## 1. Preflight (read-only, before any write)
Project URL `https://peicgddznzeumuftieok.supabase.co`; PostgreSQL **17.12**; migration history ended at
`20261202145926`; no relation, policy, index or function collisions for `activity*`/`app_usage*`/`domain_usage*`; no
fixture collisions (users, tenants, workspaces incl. `ACT-WS`/`ACT-WS-X`, employees, sessions, devices); existing row
counts equal the packet (4/4/6/6/4/5/16/45/8/4/2/3, 8 Storage objects). The migration file was byte-identical to the
reviewed one (sha256 `24a3d4731dde6f5961e067bb74de51ced1ad382a4948fc8f29c0f57c7ab24585`, unchanged since `a9f977d`).
Package used for the test: rebuilt from the tree at `c63e3af`; `src/` and `pom.xml` are identical to `b9a9ea3`; jar sha256
`8b501b7231b049f5b0ec5745f189f1fda6596f7ae8b8efa25817bf896d79f3bd`; the compiled `clockIn` builds its event list with
`List.of` (no `withEvent`).

## 2. Migration
Applied with `apply_migration` (name `activity_windows`; no `db push`, no history repair): **version `20261203105755`**.
The local file was renamed to `20261203105755_activity_windows.sql` (only its two header comment lines changed).
Post-apply checks on **17.12** (all passed, before any fixture was created): both tables RLS on (not forced); grants
`authenticated` INSERT/SELECT/UPDATE, `anon` none, `service_role` REFERENCES/TRIGGER/TRUNCATE (defaults; MAINTAIN is not
shown by `information_schema`); policies 3 permissive + 2 restrictive per table; 29 and 34 constraints; unique
`(session_id, formula_version)`; 5 foreign keys per table; 13 indexes; both tables empty; older tables unchanged; the
JSON-structure predicates evaluated on 17.12 accepted a good sample and rejected 8 bad ones; security advisors: only the
existing leaked-password-protection WARN. **Result: no failure, no repair, no rollback.**

## 3. Fixtures created (exact; all synthetic, `example.com`)
Passwords: three random values generated locally, stored only as bcrypt hashes in the database; plaintext was in
`0600` temporary files, now deleted; never logged or reported. No existing user's password was touched.
| | F (uploader) | G (same workspace) | H (other tenant) |
|---|---|---|---|
| `auth.users` | `f0000000-0000-4000-8000-000000000001` (`xyz-live-f@`) | `f1000000-…0001` (`-g@`) | `f2000000-…0001` (`-h@`) |
| `auth.identities` | `0ecbccb5-9c2d-4aff-b9bb-49b3773943ae` | `0f5c07d7-9517-42cd-b3e6-a440b4c72662` | `67f7f1b9-6318-4506-974d-551f1195e7b0` |
| tenant | `f0000000-…0002` | same (F's) | `f2000000-…0002` |
| workspace | `f0000000-…0003` (`ACT-WS`) | same | `f2000000-…0003` (`ACT-WS-X`) |
| employee | `f0000000-…0004` | `f1000000-…0004` | `f2000000-…0004` |
| device | `e9abea19-e2fb-4393-ad28-fb937d010ad7` (`synthetic-f`, created by the agent) | `f1000000-…0005` (`synthetic-g`, ordinary token) | `f2000000-…0005` (`synthetic-h`) |
| session | S1 `0fc2d394-31f5-4fc9-ab02-f430a07e182f`, S2 `9f3965fb-c96e-46c8-8b03-42b73592747a` | `f1000000-…0006` | `f2000000-…0006` |
| window / rating | 4 + 3 windows (below); 2 ratings | `f1000000-…0007` / `f1000000-…0008` | `f2000000-…0007` / `f2000000-…0008` |
3 `workspace_members` (F and G in `ACT-WS`, H in `ACT-WS-X`). First fixture attempt failed atomically (`confirmed_at` is a
generated column; nothing was written; verified), the second succeeded.
F windows S1: `0101fd11-92d4-39c3-b12d-6598e78bfe2d` `ad69b06a-b0fd-39ba-890d-cd9d0bbb81a3`
`78d40eb3-c0ec-3015-92b2-e15135b3095d` `a9c0365e-93b3-3324-a332-691e52e203ff`; S2: `44ce1a7a-0173-3962-bfa2-78676c15731a`
`ff1082dd-969b-3143-85de-13d50be9f20f` `8a615e9a-2dd8-3a0e-8d17-4ea1bbcd4dda`. F ratings: S1 `9ef5a224-094d-3b15-a9b4-4c3698547da9`
(rated), S2 `57b19bb4-2984-3ffa-bffc-424846a30ca2` (insufficient).
F events:
  - `6769f0d2-aae3-407d-b9b9-353bed4728ad` (0fc2d394…, CLOCK_IN)
  - `c014e7d4-ab6e-44bf-8964-3b6e53485c5f` (0fc2d394…, BREAK_START)
  - `793738e8-8c14-4b46-b2e5-4b1bef795ec7` (0fc2d394…, RESUME)
  - `d0b7b046-8bd2-4797-bdee-44e708dd9072` (0fc2d394…, CLOCK_OUT)
  - `5119bd76-2365-403d-992c-835ccb053141` (9f3965fb…, CLOCK_IN)
  - `54799d11-de45-4202-8db2-b8744f27662d` (9f3965fb…, CLOCK_OUT)
F telemetry (36: S1 20, S2 16): `65197816-8e5e-46cf-9580-a2256e178cd4` `3fdb2d86-f40f-4aff-993f-150e0da15e56` `a5c3e25c-ac32-4a01-903f-eaecbdb414c0` `0f80b22f-b35f-421d-8b61-a5f674572fa8` `8477fed2-f1bb-4b7b-a81c-55eb99650830` `12332cc3-12ca-45f9-a1b3-05dace760213` `a93778aa-8413-41a5-bf56-ab0022af7c99` `5e39a573-8622-4a6a-a721-75221f59fa6c` `282f559c-1718-4152-9823-1c6e21d8322a` `4028fa02-8bae-4028-959b-3e8892003afc` `a25b4465-da3f-4661-8762-8b0c635ce953` `399164c4-13b6-4a99-9614-1dadd655b75b` `e01f7e41-10c4-4679-99ba-e98a382625cd` `9d2a967e-1487-48a2-bbb8-2e854ecee7c4` `b75c3047-fc37-4664-b062-3862314037bb` `b3097750-a8c5-4094-aac1-f65fb5fb73f8` `b2d703da-ee25-4bed-8084-5bbb2a63dfc8` `6917bd96-fe91-4ff8-840a-e4d807230d96` `aa4342ff-cbd8-409a-9a0b-6358be8cd2d5` `525ea037-1e56-4c59-a4a1-20578eb3cf8a` `cb04704d-1a9e-499d-a011-2696e47419e1` `de385abb-dca9-4c5d-9b49-42f8b8acf6da` `0905cca6-85e9-4ae9-9e27-50d72dd98cb7` `49f26989-3626-477c-b898-f0a04e62868b` `d67f9282-e4c2-4058-af47-86a9315b8e90` `8de9f54c-e71e-4f10-8075-2193f3c82bef` `5646f8f4-84a5-4155-8a38-e57fbf4bfc45` `313588f9-be2f-4cf3-82a5-aa5fdbea304c` `e01cb4cb-8fe8-4927-bc2d-6fbeb7c084cd` `9fe1800e-90cc-4990-9184-d74944e96925` `bf04b6a0-b1df-49cd-b5d4-f1f6c7b130dc` `a8cfef24-96a7-4216-9b9f-62c8d8c83c3b` `463ee135-6a4c-455d-8c79-824e0c13e684` `b9650da6-729e-4c6c-ba85-6172cba43f8b` `670a9b50-a6a1-4279-902f-129a439d2145` `aca7ebba-a933-45e6-ac2f-1eef3b8bd460`
F observations (13: S1 7, S2 6): `8c99c64e-3a5f-45af-a0f7-65964b640e05` `d74b3090-753f-4ce6-a50f-8962d965f96c` `258a3eaf-8d35-4155-a421-c323af9d8a55` `9134de7a-2d88-4758-9b1f-eb5ed711fcd7` `d7c6c9a0-4437-429f-83c0-38efefc54e52` `eb435c0d-9950-47fb-8531-9350cb604682` `ae7be0ad-f773-4441-8700-735b24a2c378` `9cbc9d6d-dcb3-40f1-a9b8-7362406ef879` `7972758c-b572-4b89-af0d-2b90da7d9089` `3ee94212-08f9-4f4d-acbb-faec9c3ff46a` `4af1181d-4a9e-4dd0-ac0a-809cb1e9f977` `19dd27dd-3b92-4fcb-83ed-070ef5b8fd91` `c076eeea-e2a2-432b-bb8d-c78c1ca26eb2`
**Totals after Phase A:** 9 users, 6 tenants, 6 workspaces, 9 employees, 9 members, 7 devices, 9 sessions, 22 events,
81 telemetry, 17 observations, 8 screenshots, 8 Storage objects, 2 analysis windows, 3 findings, **9 activity windows,
4 activity ratings**. Screenshots and Storage objects: **0 added**. Matches the packet's expected writes.

## 4. F run (packaged agent, one profile, two sessions)
Setup: private user+UTS namespace (`hostname synthetic-f`; the host name was not changed), **private session bus and private
gnome-keyring** (own control and data directories; the real keyring was not used), short temporary `KEYRING_HOME`, synthetic
Xvfb desktop with `xfwm4`, three windows with secret-looking titles, scripted idle source, synthetic policy
`live-a-1` (`synthetic-local`, workspace `ACT-WS`; `notepad` productive, `chatapp` neutral, `hiddenapp` unlisted),
**screenshots explicitly off** (`keyring screenshots off`: "screenshots are OFF"), activity and apps on. Sign-in with F's
own password; the sign-in lasts only in memory.
| | S1 (break in the middle) | S2 |
|---|---|---|
| clock in to clock out | 11:00:35 to 11:02:24 UTC | 11:02:41 to 11:04:02 UTC |
| events (own only) | CLOCK_IN, BREAK_START, RESUME, CLOCK_OUT | CLOCK_IN, CLOCK_OUT |
| `eligible_running_ms` | **98,822** (from its own events, break excluded; the whole span incl. break is 109,578) | **81,633** (own events; session 1 is not counted) |
| observed / coverage | 96,627 ms / 0.9778 | 80,545 ms / 0.9867 |
| productive / neutral / uncategorized | 72,450 / 24,177 / 0 | 24,135 / 8 / 56,402 |
| policy coverage | 1.0000 | 0.2997 |
| result | **rated, 74.979** | **insufficient** (null; "less than 80% of observed active time is categorized by the policy") |
| local display (`keyring rating`) | 75 / 100, coverage 97.8% / 100.0% | insufficient, coverage 98.7% / 30.0% |
Agreement: an independent recompute from the live rows (events to running time; windows to productive, neutral,
uncategorized; integer threshold decision) equals every stored value exactly (rating 74.979 = 74.979; coverages to four
decimals); the local display agrees within its rounding (75 vs 74.979; 30.0% vs 0.2997).
**Post-clock-out upload:** automatic, confirmed by the server for both sessions; one device, `synthetic-f`.
**Prohibited-data scan** of every persisted F row (devices, sessions, events, windows, ratings, 36 telemetry, 13
observations; 36.9 kB): no `SECRET`, `bank-statement`, `private-chat`, `hiddenapp`, `http`, `://`, `/home`, `/tmp`, `?`,
`token`, `password`; neither F's password nor its access token appears. The only occurrence of the real host name string is
`kali` inside the `os` field (`Linux 6.19.14+kali-amd64`, the kernel release the agent sends in every device row by
design); it never appears as a host name. The unlisted window appears only as `OTHER` (it is in `app_ms` as an uncategorized
bucket, never by name).

## 5. Replay of session 2
Before replay and after replay, F's rows were read back with F's token. The S2 evidence copy kept during the run was
restored, the S2 outbox snapshot returned to pending, and `keyring upload` re-sent S2 through the agent (which still holds
`synthetic-f`: no new device). Result: row counts unchanged in every table (events 6, windows 7, ratings 2, sessions 2,
devices 1, telemetry 36, observations 13); **event ids and their session bindings identical; session bindings
identical; every session-1 row byte-identical**; the only change anywhere was `updated_at` on S2's own 3 windows and 1
rating (the upsert rewrites it). No duplicates.

## 6. Access checks (ordinary client contexts: publishable key only for anonymous; G and H signed in as themselves)
50 attempts, **0 unauthorized successes**; the run stops on the first one and none occurred.
- **Anonymous (12):** every read, update, insert, upsert and delete refused, HTTP 401 `permission denied for table …`.
- **G, same workspace (19) and H, other tenant (19):** reads of F's windows, ratings, session and events return 0 rows; updates
  of F's two windows and rating affect 0 rows; inserts bound to F's session, employee or device are refused by RLS
  (403, including the restrictive `*_session_insert` policies); rebinding their own window or rating to F's session or device
  is refused (`*_session_update`); a second rating id for F's session refused; an upsert (merge-duplicates) over F's window id
  refused; deletes of F's rows and of their own rows refused (`permission denied`, no DELETE privilege).
- **Targets unchanged:** a privileged read-only fingerprint (per table count and md5) before and after the attack run is
  identical for all 13 tables, and F's own readback equals the pre-attack snapshot. (The fingerprint is a check, not a proof of client
  authorization.)
**Owner edits and database constraints, reported separately from access control** (on G's own rows only; restored; G's
rows equal the originals apart from `updated_at`):
- *Permitted (accepted, `EDIT`):* G raised its own rating 80 to 90 consistently; G rewrote its own window's JSON keys to
  another identifier-shaped key (`bank-statement-2026`). Ownership is enforced, rating integrity and key provenance are not.
- *Rejected by the 17.12 constraints (10):* rated with policy coverage below 80% on integers; rated at 7,999/10,000 observed;
  lowering the floors to 0.5; rating inconsistent with the stored milliseconds; app key that is a URL; key with a space; fractional
  duration; extra member in a duration object; a second rating id for the same session (unique violation); `policy_source`
  outside the allowed value.

## 7. Gaps and limits (unchanged unless stated)
- **Domains via Chromium were not exercised live** (packet check 1 mentions them; the authorized list for this run did not
  require them, and domain rows were not part of the expected writes). Domain keys are covered by the local suites and the
  F2 verification only.
- Screenshots and Storage: not touched (Phase B stays separate). Server-side screenshot retention is still not enforced.
- Real multi-monitor layouts, lock/unlock, Wayland, macOS, Windows, non-Chromium browsers, a non-`adm` account: not verified.
- Local PostgreSQL tests ran on 18.4; the live 17.12 results above are the first 17 execution of the constraints.
- No historical-data audit was made (the question of earlier rows affected by the pre-`b9a9ea3` event bug stays open).
- G's and H's rows were created by ordinary REST calls shaped from F's payload (the stand-in for "created by ordinary token");
  they are not agent output.
- The privacy, consent, retention and local-law review is **unresolved** and must be completed before any rollout to real
  employees.

## 8. Closure
The agent, namespace, Xvfb, `xfwm4` (mine), test windows and helper processes were stopped; the private keyring, the
temporary profile, the F/G/H plaintext credential files and the S2 evidence copy were removed. The user's own `xfwm4` and
keyring daemon were untouched. **The unidentified entry in the real keyring (7 `keyring-agent` entries; file unchanged since
16:00) was left in place.** All remote fixtures were left intact; nothing was deleted, restored or repaired remotely.
Scratch evidence (attack and owner-edit logs, id lists) is in the session scratchpad, not in the repository.
