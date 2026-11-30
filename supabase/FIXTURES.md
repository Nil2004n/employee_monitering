# Synthetic test data in the Supabase project (kept, not deleted)

Inventory taken read-only on 2026-11-30. All identities are synthetic
(`example.com`). No passwords, tokens or keys are recorded anywhere in the
repository; the passwords were deleted locally after the checks.
"A" and "B" are the employees of two different tenants.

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
| `auth.sessions` at inventory time | 0 (signed out) | 1 |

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

## Storage objects (bucket `evidence`, private)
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
