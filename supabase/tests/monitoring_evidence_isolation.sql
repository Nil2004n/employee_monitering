-- Phase 3b increments D, E, F: screenshots (metadata AND storage object), log findings, app/domain activity, rating. Ordinary roles only for checked statements.
-- Attribution fails closed: rows whose tenant/workspace/employee binding is missing or different are excluded and counted. Any mismatch aborts.
\set ON_ERROR_STOP 1
\set QUIET 1
set client_min_messages = notice;
create schema if not exists t;
grant usage on schema t to anon, authenticated;
create or replace function t.rows(label text, q text, expected int) returns void language plpgsql as $$
declare n int; begin execute q; get diagnostics n = row_count; if n <> expected then raise exception 'FAIL %: % rows, expected %', label, n, expected; end if; raise notice '%', label; end $$;
create or replace function t.denied(label text, q text) returns void language plpgsql as $$
begin execute q; raise exception 'FAIL %: statement was allowed', label;
exception when insufficient_privilege or check_violation or unique_violation or not_null_violation or invalid_parameter_value then raise notice '%', label; end $$;
create or replace function t.val(label text, q text, expected text) returns void language plpgsql as $$
declare v text; begin execute q into v; if v is distinct from expected then raise exception 'FAIL %: got %, expected %', label, v, expected; end if; raise notice '%', label; end $$;
create or replace function t.as_user(u text) returns void language plpgsql as $$ begin perform set_config('request.jwt.sub', u, false); end $$;

-- T1: WA (manager M; employees E1, E2), WB (manager X; employees M, E1). T2: WC (O). E1 owns the evidence in these sessions.
insert into tenants(id,name) values ('16000000-0000-0000-0000-000000000001','T1'),('16000000-0000-0000-0000-000000000002','T2');
insert into workspaces(id,tenant_id,code,name) values ('26000000-0000-0000-0000-00000000000a','16000000-0000-0000-0000-000000000001','EA','A'),
 ('26000000-0000-0000-0000-00000000000b','16000000-0000-0000-0000-000000000001','EB','B'),('26000000-0000-0000-0000-00000000000c','16000000-0000-0000-0000-000000000002','EC','C');
insert into employees(id,tenant_id,auth_user_id,email) values
 ('e6000000-0000-0000-0000-00000000000a','16000000-0000-0000-0000-000000000001','a6000000-0000-0000-0000-00000000000a','m@example.test'),
 ('e6000000-0000-0000-0000-000000000001','16000000-0000-0000-0000-000000000001','a6000000-0000-0000-0000-000000000001','e1@example.test'),
 ('e6000000-0000-0000-0000-000000000002','16000000-0000-0000-0000-000000000001','a6000000-0000-0000-0000-000000000002','e2@example.test'),
 ('e6000000-0000-0000-0000-00000000000d','16000000-0000-0000-0000-000000000001','a6000000-0000-0000-0000-00000000000d','x@example.test'),
 ('e6000000-0000-0000-0000-00000000000e','16000000-0000-0000-0000-000000000002','a6000000-0000-0000-0000-00000000000e','o@example.test');
insert into workspace_members(workspace_id,employee_id,role) values
 ('26000000-0000-0000-0000-00000000000a','e6000000-0000-0000-0000-00000000000a','manager'),('26000000-0000-0000-0000-00000000000a','e6000000-0000-0000-0000-000000000001','employee'),
 ('26000000-0000-0000-0000-00000000000a','e6000000-0000-0000-0000-000000000002','employee'),('26000000-0000-0000-0000-00000000000b','e6000000-0000-0000-0000-00000000000a','employee'),
 ('26000000-0000-0000-0000-00000000000b','e6000000-0000-0000-0000-000000000001','employee'),('26000000-0000-0000-0000-00000000000b','e6000000-0000-0000-0000-00000000000d','manager'),
 ('26000000-0000-0000-0000-00000000000c','e6000000-0000-0000-0000-00000000000e','manager');
insert into devices(id,tenant_id,employee_id,hostname) values ('d6000000-0000-0000-0000-000000000001','16000000-0000-0000-0000-000000000001','e6000000-0000-0000-0000-000000000001','d1'),
 ('d6000000-0000-0000-0000-000000000002','16000000-0000-0000-0000-000000000001','e6000000-0000-0000-0000-000000000002','d2');
insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at,clock_out_at) values
 ('5c000000-0000-0000-0000-000000000001','16000000-0000-0000-0000-000000000001','26000000-0000-0000-0000-00000000000a','e6000000-0000-0000-0000-000000000001','d6000000-0000-0000-0000-000000000001','2026-04-09 08:00+00','2026-04-09 12:00+00'),
 ('5c000000-0000-0000-0000-000000000002','16000000-0000-0000-0000-000000000001','26000000-0000-0000-0000-00000000000b','e6000000-0000-0000-0000-000000000001','d6000000-0000-0000-0000-000000000001','2026-04-09 08:00+00','2026-04-09 09:00+00'),
 ('5c000000-0000-0000-0000-000000000003','16000000-0000-0000-0000-000000000001','26000000-0000-0000-0000-00000000000a','e6000000-0000-0000-0000-000000000002','d6000000-0000-0000-0000-000000000002','2026-04-09 08:00+00','2026-04-09 10:00+00');
insert into session_events(id,session_id,type,at) select gen_random_uuid(), s.id, 'CLOCK_IN', s.clock_in_at from work_sessions s where s.id::text like '5c%' union all select gen_random_uuid(), s.id, 'CLOCK_OUT', s.clock_out_at from work_sessions s where s.id::text like '5c%';
-- screenshots of s1: 3 attributed; one with NO workspace; one naming workspace B; one naming another employee. s2 (workspace B): 1 attributed.
create or replace function t.shot(n int, sess int, emp text, ws text, at timestamptz) returns void language sql as $$
  insert into screenshots(id,session_id,at,object_path,width_px,height_px,bytes,upload_state,tenant_id,workspace_id,employee_id,device_id,mime_type,sha256)
  values (('5d000000-0000-0000-0000-0000000000'||lpad(n::text,2,'0'))::uuid, ('5c000000-0000-0000-0000-00000000000'||sess)::uuid, at,
          'a6000000-0000-0000-0000-000000000001/5c000000-0000-0000-0000-00000000000'||sess||'/5d000000-0000-0000-0000-0000000000'||lpad(n::text,2,'0')||'.jpg', 320, 180, 1000+n, 'done',
          '16000000-0000-0000-0000-000000000001', case when ws is null then null else ('26000000-0000-0000-0000-00000000000'||ws)::uuid end, case when emp is null then null else ('e6000000-0000-0000-0000-'||emp)::uuid end,
          'd6000000-0000-0000-0000-000000000001', 'image/jpeg', 'x') $$;
select t.shot(1,1,'000000000001','a','2026-04-09 08:05+00'); select t.shot(2,1,'000000000001','a','2026-04-09 08:10+00'); select t.shot(3,1,'000000000001','a','2026-04-09 08:15+00');
select t.shot(4,1,'000000000001',null,'2026-04-09 08:20+00'); select t.shot(5,1,'000000000001','b','2026-04-09 08:25+00'); select t.shot(6,1,'000000000002','a','2026-04-09 08:30+00');
select t.shot(7,2,'000000000001','b','2026-04-09 08:10+00');
insert into storage.objects(bucket_id,name,size) select 'evidence', object_path, bytes from screenshots where id::text like '5d%';
-- E2's own evidence in E2's own folder (a6...02), session s3 in workspace A
insert into screenshots(id,session_id,at,object_path,width_px,height_px,bytes,upload_state,tenant_id,workspace_id,employee_id,device_id,mime_type,sha256) values
 ('5d000000-0000-0000-0000-000000000020','5c000000-0000-0000-0000-000000000003','2026-04-09 08:30+00','a6000000-0000-0000-0000-000000000002/5c000000-0000-0000-0000-000000000003/5d000000-0000-0000-0000-000000000020.jpg',320,180,1,'done',
  '16000000-0000-0000-0000-000000000001','26000000-0000-0000-0000-00000000000a','e6000000-0000-0000-0000-000000000002','d6000000-0000-0000-0000-000000000002','image/jpeg','x');
insert into storage.objects(bucket_id,name,size) values ('evidence','a6000000-0000-0000-0000-000000000002/5c000000-0000-0000-0000-000000000003/5d000000-0000-0000-0000-000000000020.jpg',1);
-- analysis (log findings): s1 has two attributed windows (one thin), one window naming workspace B (excluded); s2 has a window and NO findings; s3 has none
create or replace function t.aw(n int, sess int, ws text, st timestamptz, ratio numeric, complete boolean, src_state text) returns void language sql as $$
  insert into analysis_windows(id,session_id,tenant_id,workspace_id,employee_id,device_id,scope,window_start,window_end,analysis_version,partial,measurements,coverage)
  values (('5e000000-0000-0000-0000-0000000000'||lpad(n::text,2,'0'))::uuid, ('5c000000-0000-0000-0000-00000000000'||sess)::uuid, '16000000-0000-0000-0000-000000000001', ('26000000-0000-0000-0000-00000000000'||ws)::uuid,
          'e6000000-0000-0000-0000-000000000001', 'd6000000-0000-0000-0000-000000000001', 'window', st, st + interval '60 seconds', 'log-rules/1', false, '{}',
          jsonb_build_object('window_ms',60000,'observed_ms',(60000*ratio)::int,'ratio',ratio,'complete',complete,'sources',jsonb_build_object('user-journal',jsonb_build_object('state',src_state,'observed_ms',(60000*ratio)::int)))) $$;
select t.aw(1,1,'a','2026-04-09 08:00+00',0.95,true,'AVAILABLE'); select t.aw(2,1,'a','2026-04-09 08:01+00',0.4,false,'UNAVAILABLE'); select t.aw(3,1,'b','2026-04-09 08:02+00',1,true,'AVAILABLE'); select t.aw(4,2,'b','2026-04-09 08:00+00',0.9,true,'AVAILABLE');
create or replace function t.fd(n int, win int, sess int, emp text, ws text, rule text, kind text, dim text, sev text, q text) returns void language sql as $$
  insert into analysis_findings(id,window_id,session_id,tenant_id,workspace_id,employee_id,rule_id,kind,dimension,severity,analysis_version,window_start,window_end,evidence_quality,evidence,coverage,explanation,limitations)
  values (('5f000000-0000-0000-0000-0000000000'||lpad(n::text,2,'0'))::uuid, ('5e000000-0000-0000-0000-0000000000'||lpad(win::text,2,'0'))::uuid, ('5c000000-0000-0000-0000-00000000000'||sess)::uuid, '16000000-0000-0000-0000-000000000001',
          ('26000000-0000-0000-0000-00000000000'||ws)::uuid, ('e6000000-0000-0000-0000-'||emp)::uuid, rule, kind, dim, sev, 'log-rules/1', '2026-04-09 08:00+00', '2026-04-09 08:01+00', q, '{"crashes":2}', '{"ratio":0.95}', 'fixed explanation', 'fixed limitations') $$;
select t.fd(1,1,1,'000000000001','a','LOG-CRASH-REPEAT','observation','device_efficiency','warning','sufficient'); select t.fd(2,1,1,'000000000001','a','LOG-PRESSURE-WITH-ERRORS','interpretation','device_efficiency','notice','limited');
select t.fd(3,2,1,'000000000001','a','LOG-COVERAGE-INCOMPLETE','observation','monitoring_quality','info','insufficient'); select t.fd(4,2,1,'000000000001','a','LOG-OUTPUT-NOT-AVAILABLE','interpretation','output','info','insufficient');
select t.fd(5,1,1,'000000000002','a','LOG-CRASH-REPEAT','observation','device_efficiency','warning','sufficient');         -- another employee's binding: excluded
-- app/domain activity windows for s1: three attributed windows and one naming workspace B (excluded)
create or replace function t.act(n int, sess int, ws text, st timestamptz) returns void language sql as $$
  insert into activity_windows(id,session_id,tenant_id,workspace_id,employee_id,device_id,window_start,window_end,partial,idle_enabled,apps_enabled,below_threshold_ms,idle_ms,unknown_ms,unobserved_ms,app_unknown_ms,fully_observed_ms,app_ms,domains_enabled,browser_domain_unavailable_ms,domain_ms,browser_apps,source,source_state,app_source,app_source_state,idle_threshold_ms,sample_ms,activity_version)
  values (('60000000-0000-0000-0000-0000000000'||lpad(n::text,2,'0'))::uuid, ('5c000000-0000-0000-0000-00000000000'||sess)::uuid, '16000000-0000-0000-0000-000000000001', ('26000000-0000-0000-0000-00000000000'||ws)::uuid,
    'e6000000-0000-0000-0000-000000000001','d6000000-0000-0000-0000-000000000001', st, st + interval '60 seconds', false, true, true, 55000, 5000, 0, 0, 0, 60000,
    '{"notepad":{"below_threshold_ms":30000,"idle_ms":0,"unclassified_ms":0},"firefox":{"below_threshold_ms":15000,"idle_ms":0,"unclassified_ms":0},"OTHER":{"below_threshold_ms":10000,"idle_ms":5000,"unclassified_ms":0}}',
    true, 2000, '{"example.com":{"below_threshold_ms":10000,"idle_ms":0,"unclassified_ms":0}}', '["firefox"]', 'xprintidle','ok','xprop (_NET_ACTIVE_WINDOW, WM_CLASS)','ok', 300000, 2000, 'activity/3') $$;
select t.act(1,1,'a','2026-04-09 08:00+00'); select t.act(2,1,'a','2026-04-09 08:01+00'); select t.act(3,1,'a','2026-04-09 08:02+00'); select t.act(4,1,'b','2026-04-09 08:03+00');
-- ratings: s1 rated; s2 insufficient; s3 only a rating naming workspace B (excluded) so the session has NO rating
create or replace function t.rat(n int, sess int, ws text, st text, rating numeric, reason text, eligible bigint, obs bigint, prod bigint, neu bigint, unc bigint, oc numeric, pc numeric) returns void language sql as $$
  insert into activity_ratings(id,session_id,tenant_id,workspace_id,employee_id,device_id,formula_version,policy_version,policy_source,role,status,rating,reason,productive_ms,neutral_ms,unproductive_ms,uncategorized_ms,idle_ms,uncovered_ms,eligible_running_ms,observed_ms,observation_coverage,policy_coverage,min_observation_coverage,min_policy_coverage,computed_at)
  values (('61000000-0000-0000-0000-0000000000'||lpad(n::text,2,'0'))::uuid, ('5c000000-0000-0000-0000-00000000000'||sess)::uuid, '16000000-0000-0000-0000-000000000001', ('26000000-0000-0000-0000-00000000000'||ws)::uuid,
    'e6000000-0000-0000-0000-000000000001','d6000000-0000-0000-0000-000000000001','activity-rating/1','demo-policy-1','synthetic-local','employee',st,rating,reason,prod,neu,0,unc,1200000,greatest(0,eligible-obs),eligible,obs,oc,pc,0.8,0.8,'2026-04-09 12:01+00') $$;
select t.rat(1,1,'a','rated',66.667,null,14400000,14400000,7200000,3600000,2400000,1.0,0.8182);
select t.rat(2,2,'b','insufficient',null,'less than 80% of eligible running time was observed with both signals',3600000,1800000,600000,300000,0,0.5,1.0);
select t.rat(3,3,'b','rated',50.0,null,7200000,7200000,500000,500000,0,1.0,1.0);
\set WA '''26000000-0000-0000-0000-00000000000a'''
\set S '5c000000-0000-0000-0000-00000000000'
\set SH '5d000000-0000-0000-0000-0000000000'
\echo '== every function refuses anonymous callers and a signed-in user with no employee record'
set role anon; select t.as_user('');
select t.denied('PASS anonymous: '||fn, format('select %s(%L)', fn, :'S'||'1')) from unnest(array['mon_screenshots','mon_findings','mon_activity','mon_rating']) fn;
select t.denied('PASS anonymous: screenshot ref', format('select mon_screenshot_ref(%L)', :'SH'||'01'));
select t.denied('PASS anonymous: object rule', $q$select mon_can_read_object('x')$q$);
select t.denied('PASS anonymous cannot read storage.objects', 'select * from storage.objects');
reset role;
set role authenticated; select t.as_user('a6000000-0000-0000-0000-0000000000ff');
select t.denied('PASS N: '||fn, format('select %s(%L)', fn, :'S'||'1')) from unnest(array['mon_screenshots','mon_findings','mon_activity','mon_rating']) fn;
select t.rows('PASS N sees no storage object', 'select * from storage.objects', 0);
reset role;
\echo '== screenshots: manager M of A reads the metadata and the objects of workspace A only, and only attributed ones'
set role authenticated; select t.as_user('a6000000-0000-0000-0000-00000000000a');
select t.val('PASS the list holds the 3 attributed screenshots; 3 more are excluded and counted (null workspace, other workspace, other employee)', format($q$select jsonb_array_length(mon_screenshots(%L)->'items')||'/'||(mon_screenshots(%L)->>'excluded_unattributed')||'/'||(mon_screenshots(%L)->>'more')$q$, :'S'||'1', :'S'||'1', :'S'||'1'), '3/3/false');
select t.val('PASS the list never contains a storage path or the employee''s auth id', format($q$select (mon_screenshots(%L)::text like '%%object_path%%' or mon_screenshots(%L)::text like '%%a6000000%%')::text$q$, :'S'||'1', :'S'||'1'), 'false');
select t.val('PASS paging: 2 items and more=true, then the rest by keyset', format($q$select jsonb_array_length(mon_screenshots(%L,2)->'items')||'/'||(mon_screenshots(%L,2)->>'more')||'/'||jsonb_array_length(mon_screenshots(%L,2,'2026-04-09 08:10+00')->'items')$q$, :'S'||'1', :'S'||'1', :'S'||'1'), '2/true/1');
select t.denied('PASS limit 0 refused', format('select mon_screenshots(%L,0)', :'S'||'1')); select t.denied('PASS limit 49 refused', format('select mon_screenshots(%L,49)', :'S'||'1'));
select t.denied('PASS the session recorded in B is refused to M', format('select mon_screenshots(%L)', :'S'||'2'));
select t.val('PASS the reference of an attributed screenshot names its object (needed to request the bytes)', format($q$select (mon_screenshot_ref(%L)->>'object_path') like 'a6000000-0000-0000-0000-000000000001/%%'$q$, :'SH'||'01'), 'true');
select t.denied('PASS no reference for a screenshot with no workspace binding', format('select mon_screenshot_ref(%L)', :'SH'||'04'));
select t.denied('PASS no reference for one naming another workspace', format('select mon_screenshot_ref(%L)', :'SH'||'05'));
select t.denied('PASS no reference for one naming another employee', format('select mon_screenshot_ref(%L)', :'SH'||'06'));
select t.denied('PASS no reference for the workspace-B screenshot', format('select mon_screenshot_ref(%L)', :'SH'||'07'));
select t.denied('PASS no reference for a nonexistent screenshot', $q$select mon_screenshot_ref('99999999-9999-9999-9999-999999999999')$q$);
\echo '== the object itself is authorized separately from its metadata'
select t.rows('PASS M can read exactly the 3 attributed objects of E1', $q$select * from storage.objects where bucket_id='evidence' and name like 'a6000000-0000-0000-0000-000000000001/%'$q$, 3);
select t.val('PASS M cannot read the object of a screenshot with no workspace binding, by its exact name', $q$select count(*)::text from storage.objects where name like '%/5d000000-0000-0000-0000-000000000004.jpg'$q$, '0');
select t.val('PASS ... nor the object of the workspace-B screenshot', $q$select count(*)::text from storage.objects where name like '%/5d000000-0000-0000-0000-000000000007.jpg'$q$, '0');
select t.val('PASS ... but can read an attributed one by its exact name', $q$select count(*)::text from storage.objects where name like '%/5d000000-0000-0000-0000-000000000001.jpg'$q$, '1');
select t.denied('PASS M cannot write into E1''s evidence folder', $q$insert into storage.objects(bucket_id,name,size) values ('evidence','a6000000-0000-0000-0000-000000000001/x/y.jpg',1)$q$);
select t.rows('PASS M cannot overwrite or delete an object (0 rows)', $q$delete from storage.objects where bucket_id='evidence'$q$, 0);
reset role;
select t.val('PASS the evidence bucket is still private (this migration does not touch it)', $q$select (select public::text from storage.buckets where id='evidence')$q$, 'false');
\echo '== the other readers: employee (own), peer, same-tenant outsider, other tenant'
set role authenticated; select t.as_user('a6000000-0000-0000-0000-000000000001');
-- THE ATTACK: E1 registers a screenshot row of their own session whose object_path points at E2's object (employees may insert their own screenshot rows)
select t.rows('PASS E1 can register such a row (own session and employee: the existing insert policy allows it)', $q$insert into screenshots(id,session_id,at,object_path,width_px,height_px,bytes,upload_state,tenant_id,workspace_id,employee_id,device_id,mime_type,sha256)
  values ('5d000000-0000-0000-0000-000000000030','5c000000-0000-0000-0000-000000000001','2026-04-09 08:50+00','a6000000-0000-0000-0000-000000000002/5c000000-0000-0000-0000-000000000003/5d000000-0000-0000-0000-000000000020.jpg',1,1,1,'done',
  '16000000-0000-0000-0000-000000000001','26000000-0000-0000-0000-00000000000a','e6000000-0000-0000-0000-000000000001','d6000000-0000-0000-0000-000000000001','image/jpeg','x')$q$, 1);
select t.rows('PASS ... but it does not make E2''s object readable to E1', $q$select * from storage.objects where bucket_id='evidence' and name like 'a6000000-0000-0000-0000-000000000002/%'$q$, 0);
select t.val('PASS ... and the forged row is excluded from E1''s own list and counted (4 excluded)', format($q$select (mon_screenshots(%L)->>'excluded_unattributed')$q$, :'S'||'1'), '4');
select t.denied('PASS ... and has no reference', format('select mon_screenshot_ref(%L)', :'SH'||'30'));
reset role;
set role authenticated; select t.as_user('a6000000-0000-0000-0000-00000000000a');
select t.rows('PASS the manager of A cannot read E2''s object through E1''s forged row either (only E2''s own attributed row opens it)', $q$select * from storage.objects where bucket_id='evidence' and name like 'a6000000-0000-0000-0000-000000000002/%'$q$, 1);
reset role;
set role authenticated; select t.as_user('a6000000-0000-0000-0000-000000000001');
select t.val('PASS E1 sees the 3 attributed items in their own list and 4 excluded (the forged row included)', format($q$select jsonb_array_length(mon_screenshots(%L)->'items')||'/'||(mon_screenshots(%L)->>'excluded_unattributed')||'/'||(mon_screenshots(%L)->>'is_own')$q$, :'S'||'1', :'S'||'1', :'S'||'1'), '3/4/true');
select t.rows('PASS E1 reads their own objects through the owner policy (all 7, their own folder)', $q$select * from storage.objects where bucket_id='evidence'$q$, 7);
reset role;
set role authenticated; select t.as_user('a6000000-0000-0000-0000-000000000002');
select t.denied('PASS the same-workspace peer E2 cannot list E1''s screenshots', format('select mon_screenshots(%L)', :'S'||'1')); select t.denied('PASS ... nor get a reference', format('select mon_screenshot_ref(%L)', :'SH'||'01'));
select t.rows('PASS ... nor read any of E1''s objects', $q$select * from storage.objects where bucket_id='evidence' and name like 'a6000000-0000-0000-0000-000000000001/%'$q$, 0);
reset role;
set role authenticated; select t.as_user('a6000000-0000-0000-0000-00000000000d');
select t.denied('PASS X (manager of B) cannot list A''s screenshots', format('select mon_screenshots(%L)', :'S'||'1')); select t.rows('PASS X can read only the one attributed workspace-B object', $q$select * from storage.objects where bucket_id='evidence'$q$, 1);
select t.val('PASS X can get the reference of the B screenshot', format($q$select (mon_screenshot_ref(%L)->>'at') is not null$q$, :'SH'||'07'), 'true');
reset role;
set role authenticated; select t.as_user('a6000000-0000-0000-0000-00000000000e');
select t.denied('PASS the other tenant cannot list screenshots', format('select mon_screenshots(%L)', :'S'||'1')); select t.rows('PASS ... nor read any object', $q$select * from storage.objects where bucket_id='evidence'$q$, 0);
reset role;
\echo '== log findings'
set role authenticated; select t.as_user('a6000000-0000-0000-0000-00000000000a');
select t.val('PASS findings state, counts and the attributed windows only', format($q$select (mon_findings(%L)->>'state')||'/'||jsonb_array_length(mon_findings(%L)->'findings')||'/'||(mon_findings(%L)->'windows'->>'window_count')||'/'||(mon_findings(%L)->>'excluded_windows')||'/'||(mon_findings(%L)->>'excluded_findings')$q$, :'S'||'1', :'S'||'1', :'S'||'1', :'S'||'1', :'S'||'1'), 'findings/4/2/1/1');
select t.val('PASS coverage is reported: min 0.4, 1 of 2 windows complete, source states counted', format($q$select (mon_findings(%L)->'windows'->>'coverage_min')||'/'||(mon_findings(%L)->'windows'->>'complete_windows')||'/'||(mon_findings(%L)->'windows'->'sources'->'user-journal')::text$q$, :'S'||'1', :'S'||'1', :'S'||'1'), '0.4/1/{"AVAILABLE": 1, "UNAVAILABLE": 1}');
select t.val('PASS observed and inferred are labelled: kinds present', format($q$select string_agg(distinct f->>'kind', ',' order by f->>'kind') from jsonb_array_elements(mon_findings(%L)->'findings') f$q$, :'S'||'1'), 'interpretation,observation');
select t.val('PASS evidence quality is carried per finding (sufficient, limited, insufficient)', format($q$select string_agg(distinct f->>'evidence_quality', ',' order by f->>'evidence_quality') from jsonb_array_elements(mon_findings(%L)->'findings') f$q$, :'S'||'1'), 'insufficient,limited,sufficient');
select t.val('PASS a finding of another employee''s binding is not shown (the crash rule appears once)', format($q$select count(*)::text from jsonb_array_elements(mon_findings(%L)->'findings') f where f->>'rule_id'='LOG-CRASH-REPEAT'$q$, :'S'||'1'), '1');
select t.val('PASS output is reported as insufficient evidence, not as a figure', format($q$select (f->>'dimension')||'/'||(f->>'evidence_quality') from jsonb_array_elements(mon_findings(%L)->'findings') f where f->>'rule_id'='LOG-OUTPUT-NOT-AVAILABLE'$q$, :'S'||'1'), 'output/insufficient');
select t.denied('PASS M cannot read the findings of a session recorded in B', format('select mon_findings(%L)', :'S'||'2'));
select t.val('PASS a session with no analysis windows says no_records (not "no findings")', format($q$select mon_findings(%L)->>'state'$q$, :'S'||'3'), 'no_records');
select t.denied('PASS findings limit 0 refused', format('select mon_findings(%L,0)', :'S'||'1')); select t.denied('PASS findings limit 101 refused', format('select mon_findings(%L,101)', :'S'||'1'));
select t.rows('PASS direct table access: no analysis rows of E1 for M', 'select * from analysis_findings', 0);
reset role;
set role authenticated; select t.as_user('a6000000-0000-0000-0000-00000000000d');
select t.val('PASS X (manager of B) sees windows but no findings in B: no_findings, with coverage', format($q$select (mon_findings(%L)->>'state')||'/'||(mon_findings(%L)->'windows'->>'window_count')$q$, :'S'||'2', :'S'||'2'), 'no_findings/1');
select t.denied('PASS X cannot read A''s findings', format('select mon_findings(%L)', :'S'||'1'));
reset role;
\echo '== app and domain activity'
set role authenticated; select t.as_user('a6000000-0000-0000-0000-00000000000a');
select t.val('PASS totals over the 3 attributed windows; the workspace-B window is excluded and counted', format($q$select (mon_activity(%L)->'totals'->>'windows')||'/'||(mon_activity(%L)->'totals'->>'below_threshold_ms')||'/'||(mon_activity(%L)->'totals'->>'idle_ms')||'/'||(mon_activity(%L)->>'excluded_windows')$q$, :'S'||'1', :'S'||'1', :'S'||'1', :'S'||'1'), '3/165000/15000/1');
select t.val('PASS the largest application is first', format($q$select (mon_activity(%L)->'apps'->0->>'name')||'='||(mon_activity(%L)->'apps'->0->>'below_threshold_ms')$q$, :'S'||'1', :'S'||'1'), 'notepad=90000');
select t.val('PASS domains carry their own durations', format($q$select (mon_activity(%L)->'domains'->0->>'name')||'='||(mon_activity(%L)->'domains'->0->>'below_threshold_ms')$q$, :'S'||'1', :'S'||'1'), 'example.com=30000');
select t.val('PASS the sources, the threshold and the enabled flags are reported', format($q$select (mon_activity(%L)->'totals'->>'idle_threshold_ms')||'/'||(mon_activity(%L)->'totals'->>'domains_enabled')||'/'||jsonb_array_length(mon_activity(%L)->'totals'->'sources')$q$, :'S'||'1', :'S'||'1', :'S'||'1'), '300000/true/1');
select t.val('PASS a session with no activity windows says no_records', format($q$select mon_activity(%L)->>'state'$q$, :'S'||'3'), 'no_records');
select t.denied('PASS M cannot read activity recorded in B', format('select mon_activity(%L)', :'S'||'2'));
select t.rows('PASS direct table access: no activity rows for M', 'select * from activity_windows', 0);
\echo '== rating'
select t.val('PASS the rated session: rating, formula and policy versions, both coverages and the floors', format($q$select (mon_rating(%L)->>'state')||'/'||(mon_rating(%L)->>'rating')||'/'||(mon_rating(%L)->>'formula_version')||'/'||(mon_rating(%L)->>'policy_version')||'/'||(mon_rating(%L)->>'observation_coverage')||'/'||(mon_rating(%L)->>'policy_coverage')||'/'||(mon_rating(%L)->>'min_policy_coverage')$q$, :'S'||'1', :'S'||'1', :'S'||'1', :'S'||'1', :'S'||'1', :'S'||'1', :'S'||'1'), 'rated/66.667/activity-rating/1/demo-policy-1/1.0000/0.8182/0.8000');
select t.val('PASS the underlying durations are returned with it', format($q$select (mon_rating(%L)->>'productive_ms')||'/'||(mon_rating(%L)->>'neutral_ms')||'/'||(mon_rating(%L)->>'uncategorized_ms')||'/'||(mon_rating(%L)->>'idle_ms')$q$, :'S'||'1', :'S'||'1', :'S'||'1', :'S'||'1'), '7200000/3600000/2400000/1200000');
select t.val('PASS a session without any (attributed) rating says no_rating, not zero; the rating naming another workspace is excluded and counted', format($q$select (mon_rating(%L)->>'state')||'/'||(mon_rating(%L)->>'excluded_ratings')||'/'||coalesce(mon_rating(%L)->>'rating','null')$q$, :'S'||'3', :'S'||'3', :'S'||'3'), 'no_rating/1/null');
select t.denied('PASS M cannot read the rating of a session recorded in B', format('select mon_rating(%L)', :'S'||'2'));
select t.rows('PASS direct table access: no rating rows for M', 'select * from activity_ratings', 0);
reset role;
set role authenticated; select t.as_user('a6000000-0000-0000-0000-00000000000d');
select t.val('PASS X reads the insufficient rating in B: no number, a reason, coverage 0.5000', format($q$select (mon_rating(%L)->>'state')||'/'||coalesce(mon_rating(%L)->>'rating','null')||'/'||(mon_rating(%L)->>'observation_coverage')$q$, :'S'||'2', :'S'||'2', :'S'||'2'), 'insufficient/null/0.5000');
reset role;
\echo '== peers, outsiders and the other tenant are refused every evidence view'
set role authenticated; select t.as_user('a6000000-0000-0000-0000-000000000002');
select t.denied('PASS peer E2: '||fn, format('select %s(%L)', fn, :'S'||'1')) from unnest(array['mon_findings','mon_activity','mon_rating']) fn;
reset role;
set role authenticated; select t.as_user('a6000000-0000-0000-0000-00000000000e');
select t.denied('PASS other tenant: '||fn, format('select %s(%L)', fn, :'S'||'1')) from unnest(array['mon_findings','mon_activity','mon_rating']) fn;
reset role;
set role authenticated; select t.as_user('a6000000-0000-0000-0000-000000000001');
select t.val('PASS the employee reads their own rating and activity', format($q$select (mon_rating(%L)->>'is_own')||'/'||(mon_activity(%L)->>'state')$q$, :'S'||'1', :'S'||'1'), 'true/ok');
reset role;
\echo '== revocation applies to metadata and the object at once'
delete from workspace_members where workspace_id = '26000000-0000-0000-0000-00000000000a' and employee_id = 'e6000000-0000-0000-0000-000000000001';
set role authenticated; select t.as_user('a6000000-0000-0000-0000-00000000000a');
select t.denied('PASS once E1 leaves A, M can no longer list their screenshots', format('select mon_screenshots(%L)', :'S'||'1'));
select t.rows('PASS ... nor read their objects', $q$select * from storage.objects where bucket_id='evidence' and name like 'a6000000-0000-0000-0000-000000000001/%'$q$, 0);
select t.denied('PASS ... nor their findings', format('select mon_findings(%L)', :'S'||'1'));
reset role;
\echo 'monitoring evidence isolation: done'
