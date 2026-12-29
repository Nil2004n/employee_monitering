# Synthetic test data in the Supabase project (kept, not deleted)

Inventory taken read-only on 2026-11-30, extended after the post-`0005` re-run. All identities are synthetic
(`example.com`). No passwords, tokens or keys are recorded anywhere in the
repository; the passwords were deleted locally after the checks.
"A" and "B" are the employees of two different tenants.

## Not a fixture
Auth user `5bf8293b-77bf-4c6c-ab6a-bb86f83f8824` (created 2026-11-30 through
GitHub sign-in, no password, no employee row) is a real account. It is not
listed below and must be excluded from any cleanup. On 2026-12-02 it was given
(at the owner's request) a tenant `Dev` `4cc9b38e-9698-4394-9682-d1acce620a5c`,
workspace `DEV-WS` `cadc8963-de19-4b97-a6a5-28af363cf42d`, employee
`37176b78-0ec9-4c18-a57f-806ac3b50b57` and the membership linking them. These are
real records, not fixtures. A password was set on the account on 2026-12-02 (not
recorded here).

## Identity and organization rows
| Table | A | B |
|---|---|---|
| `auth.users` (`xyz-live-a@` / `xyz-live-b@example.com`) | `a0000000-0000-4000-8000-000000000001` | `b0000000-0000-4000-8000-000000000001` |
| `auth.identities` (email) | `4773fe3b-22b3-4c4e-a70f-ce5fbcf6c2ca` | `d203332d-3572-4092-b5e6-6ecdf6a731a1` |
| `tenants` | `a0000000-0000-4000-8000-000000000002` | `b0000000-0000-4000-8000-000000000002` |
| `workspaces` | `a0000000-0000-4000-8000-000000000003` (`TEST-WS`) | `b0000000-0000-4000-8000-000000000003` (`TEST-WS-B`) |
| `employees` | `a0000000-0000-4000-8000-000000000004` | `b0000000-0000-4000-8000-000000000004` |
| `workspace_members` (workspace, employee) | `…a…0003`, `…a…0004` | `…b…0003`, `…b…0004` |
| `devices` | `af292e3b-0206-4099-9489-8b825cd62170` (real test machine's host name and OS string) | `8e60f0d0-a1ff-4dea-b20e-1794675563c5` (synthetic) |
| `auth.sessions` after the re-run | 3 | 2 |

## Records (all belong to A)
| | Session `b00c7914-cafc-45c1-9e22-95275e6b8fe8` (packaged agent) | Session `a15e7a83-6a46-42a9-9336-96f83e0e18f1` (replay test) |
|---|---|---|
| `session_events` | `ae0260b8-e655-442f-b32f-e491351184c0`, `04e6ff90-cdde-4963-b06e-dd4cdbd67fec`, `c1275072-4d8a-4c1f-b4b1-916dbca5f9ff`, `61b63c9c-4aa3-4523-b2e8-df85b274002b`, `cff6c049-10fb-407a-8d65-37828638e005` | `23052288-0180-490c-960b-0d3987887e72`, `025e04c8-79e8-4f41-8722-81460e6b65a7` |
| `observations` | `dac3abaa-b57b-40b5-8150-c8f9f8072c7a` | `9bf8e798-531c-4717-8131-9dffe1611ba5` |
| `screenshots` | `d731e158-9059-4280-b3a4-d5b86b059358`, `e9aa775b-d88e-4945-bf20-7e8d1265a546`, `49ebc079-fdfd-4f03-a73d-a2c29281a71c` | `53739610-da4a-4594-ad89-6e819016381e` |
| `telemetry_samples` | 19 rows, below | `803b1f0e-ce9f-4126-b5dd-914039bcf8d7` |

Telemetry of `b00c7914…`:
`a58fec6e-34b0-4fbe-82e7-f8f1f87fb99a` `9aa47295-c7df-4f94-bee2-c2b162e7b3cd`
`f0395c93-3caa-4eae-bfa3-96ce207b70b9` `4343b012-5602-4d77-9c1d-43c80c13f9c7`
`1de970a7-c029-4bc4-8fc0-3a7e85223155` `9dc629f6-4f2d-4ce4-932b-3e5e4989c3e9`
`95678a7f-45d9-4085-9c1b-8432adabefdc` `8466655b-43ab-4da3-adac-96af71d6e64c`
`b87d7335-4d99-4556-b1bf-74d7a252d8ba` `f8b95aa3-8456-43c4-a8c1-626b09dbbf84`
`08ecaf37-7a56-492f-b09b-04cd58139a6a` `7ed29b63-ef29-46c4-881a-e63c9dfd8c34`
`c8306f67-cd05-4edd-a7ec-831f1e118419` `ede3bdd7-d63b-40d4-8022-5dbfe98e9015`
`ccb3b285-d6af-4e39-bbdf-9df0f37420a3` `c9df25ef-4cba-40f6-a835-739274d2384d`
`d96b4eb9-6852-477f-9ff6-e82a511be9b6` `3ad1d5c5-48df-4f18-84a7-e39a1baba649`
`40b34f19-ee39-429e-88c8-ff1118f9364f`

## Added by the post-`0005` re-run
Both test passwords were replaced for this run and deleted locally afterwards.
One further synthetic device for B: `d51be807-17d0-429c-a6dd-e659bd39fcb2`.

Session `49cf6343-709c-4a4f-9954-9a05e7990ec1` (packaged agent, A):
- events `c9c8d9c0-ae5e-450d-867e-1dc940438b64` `e913c970-7bb6-4847-80d8-c1c7dce58c1b`
  `aeb8f774-952f-4da1-9d19-1fd1bf3a7a69` `a812bd5a-d240-4d51-be8e-558e75eaefef`
  `a3deb5df-2f5a-4452-aad3-56161eee25c5`
- observation `cceaa060-baca-41fc-be07-f9c10766c635`
- screenshot → object id: `1dd5a824-73a0-4016-ac9f-da2f4dedceda` → `100f0618-ad3f-4a1f-bb21-a2bf8d4243c3`;
  `b368f361-665e-47e6-9331-662b2de7dcb7` → `439452da-6743-4691-973e-fcbce54e7eb2`;
  `46472a9d-7d38-4eaa-827c-c4866f9a189c` → `7b07ef7b-3769-49b1-89ba-34897a1505fa`
  (object path `<A auth uid>/<session>/<screenshot>.jpg`)
- telemetry (19): `0a94d765-e307-4e47-9ecf-89bbc86b3f0c` `96b16d59-952e-4650-a7bf-0b683a21cbc9` `f65b8b52-639c-4159-94f0-8009ce1ffabc` `31cbe8fb-1bdb-442e-8d36-50806ce3271e` `7d5cc377-9965-4fbb-a317-d43361a5fbd1` `d930b908-0569-49f1-9bf8-39caeaf1c88d` `3ed0b394-6667-416c-b514-274d4b8db65f` `0b521155-8727-4b0f-929b-93887a72ef2e` `9d0764f2-47eb-4fe3-8587-f66e6c776af6` `c2d56076-77d4-46b9-bc57-bb0d140a4a51` `55682e1b-e38d-42a4-bcac-f574b4b3870e` `a358d8cf-aaa5-44ae-bef0-144cf0ce4ee1` `ec727854-2367-4687-b463-c1ac1e0e74c5` `2eb9c45f-cb8a-4ef6-87f5-4818d5b42124` `aeb1b3d9-02db-4583-a175-3eba31326454` `b163c8de-dd9b-4b6b-8855-f4229f0ffdd9` `73b48250-6372-4abb-95ce-0977f7753c53` `ed419821-c132-47e4-9892-ec9bc2c0302d` `2deb8aee-7832-4941-be80-ea423cf2acd4`

Session `4689a30b-41ee-434c-8516-69057f261863` (replay test, A):
- events `d6709338-5288-4183-bc7c-20813033ef4e` `8579aa11-7f62-4ebf-b07a-0a7540f9d8c8`
- telemetry `a07a499d-9804-4a55-9f9f-0f416e3f59c1`; observation `04c8edb8-f318-4b0e-ba97-72b577bcbc30`
- screenshot `0a76718d-5100-4441-89f0-92ea14a36e6b` → object id `a7dfbdaf-3226-4e8f-a512-7498b844ae19`

Totals now: 2 users, 3 devices, 4 sessions, 14 events, 40 telemetry rows,
8 screenshots, 4 observations, 8 Storage objects.

## Storage objects of the first run (bucket `evidence`, private)
Prefix `a0000000-0000-4000-8000-000000000001/`:

| Object path after the prefix | `storage.objects.id` |
|---|---|
| `a15e7a83-6a46-42a9-9336-96f83e0e18f1/53739610-da4a-4594-ad89-6e819016381e.jpg` | `979a947b-de45-4700-8cf1-45404343d591` |
| `b00c7914-cafc-45c1-9e22-95275e6b8fe8/49ebc079-fdfd-4f03-a73d-a2c29281a71c.jpg` | `4bb4929a-ee9d-420d-b12d-66eb79b90062` |
| `b00c7914-cafc-45c1-9e22-95275e6b8fe8/d731e158-9059-4280-b3a4-d5b86b059358.jpg` | `a8a3175e-cab2-439a-879a-3ebae3c7d741` |
| `b00c7914-cafc-45c1-9e22-95275e6b8fe8/e9aa775b-d88e-4945-bf20-7e8d1265a546.jpg` | `4939b1ed-d17e-41a3-8a34-104fb4e278ef` |

## Later cleanup (only with approval; nothing here has been run)
Scope every delete to the IDs above, never by table. Order: Storage objects
through the Storage API (not SQL) → observations, screenshots,
telemetry_samples, session_events → work_sessions → devices →
workspace_members → employees → workspaces → tenants → the two Auth users
(through the Auth admin interface, which removes identities and sessions).
Re-take the inventory first: anything added later is not listed here.

## Added for the analysis check (2026-12-02; kept, not deleted)
Synthetic, `example.com`. Passwords were generated locally for this run and deleted afterwards; existing
users' passwords were not changed. Migration `20261202145926` created the empty tables `analysis_windows` and
`analysis_findings`.

| Table | IDs |
|---|---|
| `auth.users` | C `c0000000-0000-4000-8000-000000000001`, D `d0000000-0000-4000-8000-000000000001`, E `e0000000-0000-4000-8000-000000000001` (`xyz-live-c@`, `-d@`, `-e@example.com`) |
| `auth.identities` (email) | C `11d97bc6-73fc-4ad3-a8cb-84402c3aef92`, D `4ccc69da-dcec-445c-83e6-ee044a9bbcf9`, E `43f25c68-ecc9-4cc6-9a68-552c4e002872` |
| `tenants` | E `e0000000-0000-4000-8000-000000000002` |
| `workspaces` | E `e0000000-0000-4000-8000-000000000003` (`TEST-WS-E`) |
| `employees` | C `c0000000-0000-4000-8000-000000000004`, D `d0000000-0000-4000-8000-000000000004` (both in tenant A / `TEST-WS`), E `e0000000-0000-4000-8000-000000000004` |
| `workspace_members` | (`a0000000-0000-4000-8000-000000000003`, C), (same, D), (`e0000000-0000-4000-8000-000000000003`, E) |
| `devices` | `478ec26d-2878-42ba-a08f-37f86356493f` (C; hostname column holds the test machine's host name) |
| `work_sessions` | `999db37a-3f09-400f-a886-65953b4f125e` (C, `TEST-WS`) |
| `session_events` | `f4f69208-9daf-4c3c-ae90-6c3d4c95854b`, `226d553d-663a-4c7f-94dc-934cb999f5dc` |
| `telemetry_samples` | `0488a2d2-065a-4238-acaa-5dc251707a23` `3504870e-f30e-4b8b-b178-8df7b9f4df98` `6d469739-3d87-4081-9b31-8dd8d6ae024f` `713ff587-ed3a-43da-9aab-c9da48726f05` `99098af2-7fce-477b-8cfc-c81a45d12c26` |
| `analysis_windows` | `4e9d1eec-4565-5162-8bc3-e07aaf0158d2`, `ea83a2a5-2aee-5f72-802a-02b1a94ef4db` |
| `analysis_findings` | `27591916-2dce-544c-a844-9883fada6fec`, `c22f40e3-c56a-5f42-bfa1-8784eaeac64d`, `ec5ea49d-2740-52a6-ae65-776159e0e7da` |

No observations, no screenshots, no Storage objects. Totals now: 5 users (plus the real account), 4 devices,
5 sessions, 16 events, 45 telemetry rows, 8 screenshots, 4 observations, 8 Storage objects, 2 analysis
windows, 3 findings.

Cleanup of this set (only with approval, scoped to the IDs above, never by table): `analysis_findings` →
`analysis_windows` → telemetry, events → session → device → `workspace_members` → employees → workspace E →
tenant E → the three Auth users through the Auth admin interface. Re-take the inventory first.

Closure record for the analysis verification: the agent and test processes were stopped; only the private
test keyring session and the Xvfb display created for it were terminated; the temporary plaintext credential
files were deleted; all database rows above remain; this verification created no Storage objects (the
Storage objects listed earlier in this file belong to earlier runs and were not touched).

## Added by Phase A (2026-12-03; kept, not deleted) — full inventory in `docs/supabase/records/PHASE_A_VERIFICATION_20261203.md`
Synthetic, `example.com`. Migration `20261203105755` created the tables `activity_windows` and `activity_ratings`.
Passwords were generated locally, stored only as bcrypt hashes, and the plaintext files were deleted; no existing
password was changed. Users F `f0000000-0000-4000-8000-000000000001`, G `f1000000-0000-4000-8000-000000000001`,
H `f2000000-0000-4000-8000-000000000001` (`xyz-live-f@`, `-g@`, `-h@`); identities `0ecbccb5-9c2d-4aff-b9bb-49b3773943ae`,
`0f5c07d7-9517-42cd-b3e6-a440b4c72662`, `67f7f1b9-6318-4506-974d-551f1195e7b0`; tenants `f0000000-…0002` (F and G) and
`f2000000-…0002` (H); workspaces `f0000000-…0003` (`ACT-WS`) and `f2000000-…0003` (`ACT-WS-X`); employees
`f0000000-…0004`, `f1000000-…0004`, `f2000000-…0004`; 3 workspace_members; devices `e9abea19-e2fb-4393-ad28-fb937d010ad7`
(`synthetic-f`), `f1000000-…0005`, `f2000000-…0005`; sessions `0fc2d394-31f5-4fc9-ab02-f430a07e182f`,
`9f3965fb-c96e-46c8-8b03-42b73592747a`, `f1000000-…0006`, `f2000000-…0006`; 6 events, 36 telemetry rows, 13 observations (all F's);
9 activity windows; 4 activity ratings. Totals now: 9 users, 7 devices, 9 sessions, 22 events, 81 telemetry, 17 observations,
8 screenshots, 8 Storage objects, 2 analysis windows, 3 findings, 9 activity windows, 4 activity ratings.
Cleanup of this set is a separate approval, scoped to these IDs (Storage objects through the Storage API, if any appear).
