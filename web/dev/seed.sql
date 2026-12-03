-- SYNTHETIC local demo data only (example.test addresses). Never run against a Supabase project.
insert into tenants(id,name) values ('00000000-0000-4000-8000-0000000000a1','Acme Synthetic'), ('00000000-0000-4000-8000-0000000000a2','Other Synthetic Co');
insert into workspaces(id,tenant_id,code,name) values
 ('00000000-0000-4000-8000-0000000000b1','00000000-0000-4000-8000-0000000000a1','DESIGN-CLOCKIN','Design Team'),
 ('00000000-0000-4000-8000-0000000000b2','00000000-0000-4000-8000-0000000000a1','SUPPORT-CLOCKIN','Support Team'),
 ('00000000-0000-4000-8000-0000000000b3','00000000-0000-4000-8000-0000000000a2','OTHER-CLOCKIN','Other Co Workspace');
-- maya: manager of Design, employee in Support. eli, ana: employees in Design. sam: Support only (same tenant, outsider to Design).
-- olive: manager at the other tenant. nina: signed-in account with no employee record.
insert into employees(id,tenant_id,auth_user_id,email) values
 ('00000000-0000-4000-8000-0000000000c1','00000000-0000-4000-8000-0000000000a1','00000000-0000-4000-8000-0000000000d1','maya@example.test'),
 ('00000000-0000-4000-8000-0000000000c2','00000000-0000-4000-8000-0000000000a1','00000000-0000-4000-8000-0000000000d2','eli@example.test'),
 ('00000000-0000-4000-8000-0000000000c3','00000000-0000-4000-8000-0000000000a1','00000000-0000-4000-8000-0000000000d3','ana@example.test'),
 ('00000000-0000-4000-8000-0000000000c4','00000000-0000-4000-8000-0000000000a1','00000000-0000-4000-8000-0000000000d4','sam@example.test'),
 ('00000000-0000-4000-8000-0000000000c5','00000000-0000-4000-8000-0000000000a2','00000000-0000-4000-8000-0000000000d5','olive@example.test');
insert into workspace_members(workspace_id,employee_id,role) values
 ('00000000-0000-4000-8000-0000000000b1','00000000-0000-4000-8000-0000000000c1','manager'),
 ('00000000-0000-4000-8000-0000000000b1','00000000-0000-4000-8000-0000000000c2','employee'),
 ('00000000-0000-4000-8000-0000000000b1','00000000-0000-4000-8000-0000000000c3','employee'),
 ('00000000-0000-4000-8000-0000000000b2','00000000-0000-4000-8000-0000000000c1','employee'),
 ('00000000-0000-4000-8000-0000000000b2','00000000-0000-4000-8000-0000000000c4','manager'),
 ('00000000-0000-4000-8000-0000000000b3','00000000-0000-4000-8000-0000000000c5','manager');
insert into announcements(id,workspace_id,author_employee_id,title,body,created_at) values
 ('00000000-0000-4000-8000-0000000000e1','00000000-0000-4000-8000-0000000000b1','00000000-0000-4000-8000-0000000000c1','Welcome to the Design Team','This is the workspace hub. Announcements from managers appear here.', now() - interval '2 days'),
 ('00000000-0000-4000-8000-0000000000e2','00000000-0000-4000-8000-0000000000b1','00000000-0000-4000-8000-0000000000c1','Sprint review on Friday','Bring your latest work. Notes: <b>plain text only</b> is shown.', now() - interval '1 day'),
 ('00000000-0000-4000-8000-0000000000e3','00000000-0000-4000-8000-0000000000b2','00000000-0000-4000-8000-0000000000c4','Support rota','Rota for next week is posted in the usual place.', now() - interval '3 hours'),
 ('00000000-0000-4000-8000-0000000000e4','00000000-0000-4000-8000-0000000000b3','00000000-0000-4000-8000-0000000000c5','Other Co private notice','This must never be visible to Acme Synthetic accounts.', now() - interval '1 hour');
