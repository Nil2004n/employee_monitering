-- REHEARSAL ONLY (local throwaway PostgreSQL): the packet's step A rows (everything except auth.users / auth.identities, which the local
-- gateway replaces), with the packet's exact IDs. Memberships are created BEFORE the hub migration, so there is no role column yet.
-- Never run against a Supabase project; the real step A needs its own approval.
insert into tenants(id,name) values ('3a000000-0000-4000-8000-0000000000a1','SYNTHETIC hub tenant 1'), ('3a000000-0000-4000-8000-0000000000a2','SYNTHETIC hub tenant 2');
insert into workspaces(id,tenant_id,code,name) values
 ('3a000000-0000-4000-8000-0000000000b1','3a000000-0000-4000-8000-0000000000a1','HUB-A','Synthetic hub workspace A'),
 ('3a000000-0000-4000-8000-0000000000b2','3a000000-0000-4000-8000-0000000000a1','HUB-B','Synthetic hub workspace B'),
 ('3a000000-0000-4000-8000-0000000000b3','3a000000-0000-4000-8000-0000000000a2','HUB-C','Synthetic hub workspace C');
insert into employees(id,tenant_id,auth_user_id,email) values
 ('3a000000-0000-4000-8000-0000000000c1','3a000000-0000-4000-8000-0000000000a1','3a000000-0000-4000-8000-0000000000d1','xyz-hub-m@example.com'),
 ('3a000000-0000-4000-8000-0000000000c2','3a000000-0000-4000-8000-0000000000a1','3a000000-0000-4000-8000-0000000000d2','xyz-hub-e1@example.com'),
 ('3a000000-0000-4000-8000-0000000000c3','3a000000-0000-4000-8000-0000000000a1','3a000000-0000-4000-8000-0000000000d3','xyz-hub-e2@example.com'),
 ('3a000000-0000-4000-8000-0000000000c4','3a000000-0000-4000-8000-0000000000a1','3a000000-0000-4000-8000-0000000000d4','xyz-hub-x@example.com'),
 ('3a000000-0000-4000-8000-0000000000c5','3a000000-0000-4000-8000-0000000000a2','3a000000-0000-4000-8000-0000000000d5','xyz-hub-o@example.com');
insert into workspace_members(workspace_id,employee_id) values
 ('3a000000-0000-4000-8000-0000000000b1','3a000000-0000-4000-8000-0000000000c1'),   -- (WA, M)
 ('3a000000-0000-4000-8000-0000000000b1','3a000000-0000-4000-8000-0000000000c2'),   -- (WA, E1)
 ('3a000000-0000-4000-8000-0000000000b1','3a000000-0000-4000-8000-0000000000c3'),   -- (WA, E2)
 ('3a000000-0000-4000-8000-0000000000b2','3a000000-0000-4000-8000-0000000000c1'),   -- (WB, M)
 ('3a000000-0000-4000-8000-0000000000b2','3a000000-0000-4000-8000-0000000000c4'),   -- (WB, X)
 ('3a000000-0000-4000-8000-0000000000b3','3a000000-0000-4000-8000-0000000000c5');   -- (WC, O)
