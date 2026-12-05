-- Live status board: who may read it, what it derives, and what it never returns. Ordinary roles for checked statements. Any mismatch aborts.
\set ON_ERROR_STOP 1
\set QUIET 1
set client_min_messages = notice;
create schema if not exists t;
grant usage on schema t to anon, authenticated;
create or replace function t.rows(label text, q text, expected int) returns void language plpgsql as $$
declare n int; begin execute q; get diagnostics n = row_count; if n <> expected then raise exception 'FAIL %: % rows, expected %', label, n, expected; end if; raise notice '%', label; end $$;
create or replace function t.denied(label text, q text) returns void language plpgsql as $$
begin execute q; raise exception 'FAIL %: statement was allowed', label;
exception when insufficient_privilege or check_violation or unique_violation or not_null_violation or invalid_parameter_value or serialization_failure or object_not_in_prerequisite_state then raise notice '%', label; end $$;
create or replace function t.val(label text, q text, expected text) returns void language plpgsql as $$
declare v text; begin execute q into v; if v is distinct from expected then raise exception 'FAIL %: got %, expected %', label, v, expected; end if; raise notice '%', label; end $$;
create or replace function t.as_user(u text) returns void language plpgsql as $$ begin perform set_config('request.jwt.sub', u, false); end $$;

-- Live evidence (minute batches, receipt times, finished-session protection, direct Storage access). Ordinary roles for checked statements. Any mismatch aborts.
-- T1: WA (Owner O with monitoring; Admin A WITHOUT monitoring access; Admin L legacy NULL flag; Collaborators C1 (the recorded person), C2 (a peer)); WB (Owner X). T2: WC (Z).
insert into tenants(id,name) values ('1e000000-0000-0000-0000-000000000001','T1'),('1e000000-0000-0000-0000-000000000002','T2');
insert into workspaces(id,tenant_id,code,name) values ('2e000000-0000-0000-0000-00000000000a','1e000000-0000-0000-0000-000000000001','LE-A','A'),('2e000000-0000-0000-0000-00000000000b','1e000000-0000-0000-0000-000000000001','LE-B','B'),('2e000000-0000-0000-0000-00000000000c','1e000000-0000-0000-0000-000000000002','LE-C','C');
insert into employees(id,tenant_id,auth_user_id,email) select ('ee000000-0000-0000-0000-0000000000'||n)::uuid, case when n='0e' then '1e000000-0000-0000-0000-000000000002' else '1e000000-0000-0000-0000-000000000001' end::uuid, ('ae000000-0000-0000-0000-0000000000'||n)::uuid, e
  from (values ('0a','o@le.test'),('0b','a@le.test'),('0c','l@le.test'),('01','c1@le.test'),('02','c2@le.test'),('0d','x@le.test'),('0e','z@le.test')) v(n,e);
insert into workspace_members(workspace_id,employee_id,role,monitoring_access) values
 ('2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-00000000000a','owner',true),('2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-00000000000b','manager',false),('2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-00000000000c','manager',null),
 ('2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-000000000001','employee',null),('2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-000000000002','employee',null),
 ('2e000000-0000-0000-0000-00000000000b','ee000000-0000-0000-0000-00000000000d','owner',true),('2e000000-0000-0000-0000-00000000000c','ee000000-0000-0000-0000-00000000000e','owner',true);
insert into devices(id,tenant_id,employee_id,hostname,os) values ('de000000-0000-0000-0000-000000000001','1e000000-0000-0000-0000-000000000001','ee000000-0000-0000-0000-000000000001','synthetic','Linux'),('de000000-0000-0000-0000-000000000002','1e000000-0000-0000-0000-000000000001','ee000000-0000-0000-0000-000000000002','synthetic','Linux');
-- S1: C1, finished (09:12:08 to 09:15:33 UTC today), session row created at clock-in (live), samples arrived at 09:15:40. S2: the peer's session. S3: C1's open session.
insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at,clock_out_at,created_at) values
 ('6e000000-0000-0000-0000-000000000001','1e000000-0000-0000-0000-000000000001','2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-000000000001','de000000-0000-0000-0000-000000000001', date_trunc('day',now())+interval '9 hours 12 minutes 8 seconds', date_trunc('day',now())+interval '9 hours 15 minutes 33 seconds', date_trunc('day',now())+interval '9 hours 12 minutes 13 seconds'),
 ('6e000000-0000-0000-0000-000000000002','1e000000-0000-0000-0000-000000000001','2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-000000000002','de000000-0000-0000-0000-000000000002', now()-interval '1 hour', now()-interval '30 minutes', now()-interval '1 hour'),
 ('6e000000-0000-0000-0000-000000000003','1e000000-0000-0000-0000-000000000001','2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-000000000001','de000000-0000-0000-0000-000000000001', now()-interval '10 minutes', null, now()-interval '10 minutes');
insert into telemetry_samples(session_id,at,cpu_pct,mem_used_bytes,mem_total_bytes,created_at) select '6e000000-0000-0000-0000-000000000001', date_trunc('day',now())+interval '9 hours 12 minutes 20 seconds'+ g*interval '20 seconds', 10, 1000, 2000, date_trunc('day',now())+interval '9 hours 15 minutes 40 seconds' from generate_series(0,5) g;
insert into screenshots(id,session_id,tenant_id,workspace_id,employee_id,at,object_path,width_px,height_px,bytes,upload_state,mime_type)
select ('5e000000-0000-0000-0000-00000000000'||n)::uuid,'6e000000-0000-0000-0000-000000000001','1e000000-0000-0000-0000-000000000001','2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-000000000001', now(), 'ae000000-0000-0000-0000-000000000001/6e000000-0000-0000-0000-000000000001/5e000000-0000-0000-0000-00000000000'||n||'.jpg', 10,10,100,'done','image/jpeg' from generate_series(1,2) n;
insert into storage.objects(bucket_id,name,size) values ('evidence','ae000000-0000-0000-0000-000000000001/6e000000-0000-0000-0000-000000000001/5e000000-0000-0000-0000-000000000001.jpg',100);
\set WA '''2e000000-0000-0000-0000-00000000000a'''
\set S1 '''6e000000-0000-0000-0000-000000000001'''
\set S2 '''6e000000-0000-0000-0000-000000000002'''
\set OBJ 'ae000000-0000-0000-0000-000000000001/6e000000-0000-0000-0000-000000000001/5e000000-0000-0000-0000-000000000001.jpg'
\echo '== receipt times are real'
set role authenticated; select t.as_user('ae000000-0000-0000-0000-00000000000a');
select t.val('PASS telemetry received_at is when the SAMPLES arrived (09:15:40), not the session row creation (09:12:13)', format($q$select ((mon_telemetry(%L)->>'received_at')::timestamptz = date_trunc('day',now())+interval '9 hours 15 minutes 40 seconds' and (mon_telemetry(%L)->>'first_received_at')::timestamptz = date_trunc('day',now())+interval '9 hours 15 minutes 40 seconds')::text$q$, :S1, :S1), 'true');
select t.val('PASS ... and a session with no samples has NO receipt time (none is invented)', $q$select ((mon_telemetry('6e000000-0000-0000-0000-000000000003')->>'received_at') is null)::text$q$, 'true');
reset role;
\echo '== batches: the employee writes their own, idempotently; nobody else writes them'
set role authenticated; select t.as_user('ae000000-0000-0000-0000-000000000001');
select t.rows('PASS C1 inserts a batch for their own session', format($q$insert into evidence_batches(id,session_id,tenant_id,workspace_id,employee_id,minute_start,minute_end,counts) values ('b0000000-0000-0000-0000-000000000001',%L,'1e000000-0000-0000-0000-000000000001','2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-000000000001', date_trunc('day',now())+interval '9 hours 12 minutes', date_trunc('day',now())+interval '9 hours 13 minutes', '{"telemetry":3}')$q$, :S1), 1);
select t.rows('PASS a retry of the same batch (same id) updates it and does not duplicate', format($q$insert into evidence_batches(id,session_id,tenant_id,workspace_id,employee_id,minute_start,minute_end,counts) values ('b0000000-0000-0000-0000-000000000001',%L,'1e000000-0000-0000-0000-000000000001','2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-000000000001', date_trunc('day',now())+interval '9 hours 12 minutes', date_trunc('day',now())+interval '9 hours 13 minutes', '{"telemetry":3,"probes":1}') on conflict (id) do update set counts = excluded.counts, updated_at = now()$q$, :S1), 1);
select t.val('PASS ... exactly one row for that minute', format($q$select count(*)::text from evidence_batches where session_id=%L$q$, :S1), '1');
select t.denied('PASS a different batch id for the SAME minute is refused (one batch per session-minute)', format($q$insert into evidence_batches(id,session_id,tenant_id,workspace_id,employee_id,minute_start,minute_end) values ('b0000000-0000-0000-0000-0000000000ff',%L,'1e000000-0000-0000-0000-000000000001','2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-000000000001', date_trunc('day',now())+interval '9 hours 12 minutes', date_trunc('day',now())+interval '9 hours 13 minutes')$q$, :S1));
select t.denied('PASS a window that is not a whole UTC minute is refused', format($q$insert into evidence_batches(id,session_id,tenant_id,workspace_id,employee_id,minute_start,minute_end) values ('b0000000-0000-0000-0000-000000000002',%L,'1e000000-0000-0000-0000-000000000001','2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-000000000001', date_trunc('day',now())+interval '9 hours 12 minutes 30 seconds', date_trunc('day',now())+interval '9 hours 13 minutes 30 seconds')$q$, :S1));
select t.denied('PASS a window longer than a minute is refused', format($q$insert into evidence_batches(id,session_id,tenant_id,workspace_id,employee_id,minute_start,minute_end) values ('b0000000-0000-0000-0000-000000000003',%L,'1e000000-0000-0000-0000-000000000001','2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-000000000001', date_trunc('day',now())+interval '9 hours 20 minutes', date_trunc('day',now())+interval '9 hours 25 minutes')$q$, :S1));
select t.denied('PASS C1 cannot write a batch into the PEER''s session', format($q$insert into evidence_batches(id,session_id,tenant_id,workspace_id,employee_id,minute_start,minute_end) values ('b0000000-0000-0000-0000-000000000004',%L,'1e000000-0000-0000-0000-000000000001','2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-000000000002', date_trunc('hour',now()), date_trunc('hour',now())+interval '1 minute')$q$, :S2));
select t.denied('PASS ... nor under another workspace than the session''s', format($q$insert into evidence_batches(id,session_id,tenant_id,workspace_id,employee_id,minute_start,minute_end) values ('b0000000-0000-0000-0000-000000000005',%L,'1e000000-0000-0000-0000-000000000001','2e000000-0000-0000-0000-00000000000b','ee000000-0000-0000-0000-000000000001', date_trunc('hour',now())+interval '1 minute', date_trunc('hour',now())+interval '2 minutes')$q$, :S1));
reset role;
set role authenticated; select t.as_user('ae000000-0000-0000-0000-000000000002');
select t.val('PASS the peer C2 cannot read C1''s batch rows directly', $q$select count(*)::text from evidence_batches$q$, '0');
select t.denied('PASS the peer cannot call mon_minutes for C1''s session', format('select * from mon_minutes(%L)', :S1));
reset role;
\echo '== who may read the minutes'
set role authenticated; select t.as_user('ae000000-0000-0000-0000-00000000000a');
select t.val('PASS the Owner (monitoring granted) reads the minute list with its exact UTC window', format($q$select count(*)::text||'/'||(min(minute_start) = date_trunc('day',now())+interval '9 hours 12 minutes')::text||'/'||(min(minute_end)-min(minute_start))::text||'/'||min(counts->>'probes') from mon_minutes(%L)$q$, :S1), '1/true/00:01:00/1');
select t.val('PASS a batch received after the session ended is NOT marked live (receipt time is the server clock)', format($q$select received_live::text from mon_minutes(%L)$q$, :S1), 'false');
reset role;
\echo '== late arrival and retries cannot reopen or re-time a finished session'
set role authenticated; select t.as_user('ae000000-0000-0000-0000-000000000001');
select t.rows('PASS a late live update carrying an OPEN copy of the finished session is accepted as a no-op write', format($q$update work_sessions set clock_out_at = null, clock_in_at = clock_in_at + interval '5 minutes' where id=%L$q$, :S1), 1);
reset role;
select t.val('PASS ... but the session is still finished and its start is unchanged', format($q$select (clock_out_at = date_trunc('day',now())+interval '9 hours 15 minutes 33 seconds' and clock_in_at = date_trunc('day',now())+interval '9 hours 12 minutes 8 seconds')::text from work_sessions where id=%L$q$, :S1), 'true');
set role authenticated; select t.as_user('ae000000-0000-0000-0000-000000000001');
select t.rows('PASS an OPEN session can still be finished normally', $q$update work_sessions set clock_out_at = now() where id='6e000000-0000-0000-0000-000000000003'$q$, 1);
reset role;
select t.val('PASS ... and it is finished', $q$select (clock_out_at is not null)::text from work_sessions where id='6e000000-0000-0000-0000-000000000003'$q$, 'true');
\echo '== who may read the minutes (cont.)'
set role authenticated; select t.as_user('ae000000-0000-0000-0000-00000000000b');
select t.denied('PASS an Admin WITHOUT monitoring access cannot read the minutes', format('select * from mon_minutes(%L)', :S1));
reset role;
set role authenticated; select t.as_user('ae000000-0000-0000-0000-00000000000c');
select t.val('PASS an Admin with the legacy flag can (unchanged grandfathered rule, not widened)', format('select count(*)::text from mon_minutes(%L)', :S1), '1');
reset role;
set role authenticated; select t.as_user('ae000000-0000-0000-0000-00000000000d');
select t.denied('PASS the Owner of another workspace cannot', format('select * from mon_minutes(%L)', :S1));
reset role;
set role authenticated; select t.as_user('ae000000-0000-0000-0000-00000000000e');
select t.denied('PASS the Owner of another organisation cannot', format('select * from mon_minutes(%L)', :S1));
reset role;
set role anon; select t.as_user(''); select t.denied('PASS a signed-out caller cannot', format('select * from mon_minutes(%L)', :S1)); reset role;
set role authenticated; select t.as_user('ae000000-0000-0000-0000-000000000001');
select t.val('PASS the recorded person reads their own minutes', format('select count(*)::text from mon_minutes(%L)', :S1), '1');
reset role;
\echo '== the private screenshot object: direct Storage access with ordinary roles'
set role authenticated; select t.as_user('ae000000-0000-0000-0000-00000000000a');
select t.val('PASS the Owner with monitoring access reads the object by its exact name', format($q$select count(*)::text from storage.objects where bucket_id='evidence' and name=%L$q$, :'OBJ'), '1');
select t.val('PASS ... and the ref says the object is present', $q$select (mon_screenshot_ref('5e000000-0000-0000-0000-000000000001')->>'object_present')$q$, 'true');
select t.val('PASS ... the second screenshot has metadata but NO object: the ref says so (not advertised as usable)', $q$select (mon_screenshot_ref('5e000000-0000-0000-0000-000000000002')->>'object_present')$q$, 'false');
select t.val('PASS ... the ref carries capture time and receive time separately', $q$select (mon_screenshot_ref('5e000000-0000-0000-0000-000000000001') ?& array['at','received_at'])::text$q$, 'true');
reset role;
set role authenticated; select t.as_user('ae000000-0000-0000-0000-000000000001');
select t.val('PASS the recorded person reads their own object (owner policy)', format($q$select count(*)::text from storage.objects where bucket_id='evidence' and name=%L$q$, :'OBJ'), '1');
reset role;
set role authenticated; select t.as_user('ae000000-0000-0000-0000-00000000000b');
select t.val('PASS an Admin WITHOUT monitoring access cannot read the object', format($q$select count(*)::text from storage.objects where bucket_id='evidence' and name=%L$q$, :'OBJ'), '0');
select t.denied('PASS ... nor get its reference', $q$select mon_screenshot_ref('5e000000-0000-0000-0000-000000000001')$q$);
reset role;
set role authenticated; select t.as_user('ae000000-0000-0000-0000-000000000002');
select t.val('PASS a peer Collaborator cannot read the object', format($q$select count(*)::text from storage.objects where bucket_id='evidence' and name=%L$q$, :'OBJ'), '0');
reset role;
set role authenticated; select t.as_user('ae000000-0000-0000-0000-00000000000d');
select t.val('PASS the Owner of another workspace cannot read the object', format($q$select count(*)::text from storage.objects where bucket_id='evidence' and name=%L$q$, :'OBJ'), '0');
reset role;
set role authenticated; select t.as_user('ae000000-0000-0000-0000-00000000000e');
select t.val('PASS another organisation cannot read the object', format($q$select count(*)::text from storage.objects where bucket_id='evidence' and name=%L$q$, :'OBJ'), '0');
reset role;
set role anon; select t.as_user(''); select t.denied('PASS a signed-out caller cannot read storage objects', 'select * from storage.objects'); reset role;
\echo '== access revoked before the next request'
set role authenticated; select t.as_user('ae000000-0000-0000-0000-00000000000a');
select t.rows('PASS the Owner withdraws their own monitoring access', format('select ws_set_monitoring(%L,%L,false)', :WA, 'ee000000-0000-0000-0000-00000000000a'), 1);
select t.val('PASS ... and the very next object request returns nothing', format($q$select count(*)::text from storage.objects where bucket_id='evidence' and name=%L$q$, :'OBJ'), '0');
select t.denied('PASS ... and the minutes are refused', format('select * from mon_minutes(%L)', :S1));
select t.denied('PASS ... and the image reference is refused', $q$select mon_screenshot_ref('5e000000-0000-0000-0000-000000000001')$q$);
reset role;
\echo '== late evidence never changes a timesheet'
insert into session_events(id,session_id,type,at) values (gen_random_uuid(),'6e000000-0000-0000-0000-000000000001','CLOCK_IN', date_trunc('day',now())+interval '9 hours 12 minutes 8 seconds'),(gen_random_uuid(),'6e000000-0000-0000-0000-000000000001','CLOCK_OUT', date_trunc('day',now())+interval '9 hours 15 minutes 33 seconds');
update workspace_members set monitoring_access = true where workspace_id='2e000000-0000-0000-0000-00000000000a' and employee_id='ee000000-0000-0000-0000-00000000000a';
set role authenticated; select t.as_user('ae000000-0000-0000-0000-00000000000a');
select md5(coalesce(string_agg(r::text, '|' order by r::text), '')) as before_hash, count(*) as before_rows from mon_timesheet('2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-000000000001', (now() - interval '3 days')::date, (now() + interval '1 day')::date) r \gset
reset role;
insert into telemetry_samples(session_id,at,cpu_pct,mem_used_bytes,mem_total_bytes,created_at) select '6e000000-0000-0000-0000-000000000001', now() - interval '2 hours' + g * interval '1 second', 1, 1, 2, now() + interval '5 days' from generate_series(0,30) g;
insert into evidence_batches(id,session_id,tenant_id,workspace_id,employee_id,minute_start,minute_end,counts,created_at) values ('b0000000-0000-0000-0000-0000000000a1','6e000000-0000-0000-0000-000000000001','1e000000-0000-0000-0000-000000000001','2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-000000000001', date_trunc('day',now())+interval '9 hours 14 minutes', date_trunc('day',now())+interval '9 hours 15 minutes','{"telemetry":1}', now() + interval '5 days');
set role authenticated; select t.as_user('ae000000-0000-0000-0000-00000000000a');
select t.val('PASS the timesheet has data to compare', format('select (%s > 0)::text', :before_rows), 'true');
select t.val('PASS evidence and batches that arrive days late (receipt times in the future) leave the timesheet byte-identical', format($q$select (md5(coalesce(string_agg(r::text, '|' order by r::text), '')) = %L)::text from mon_timesheet('2e000000-0000-0000-0000-00000000000a','ee000000-0000-0000-0000-000000000001', (now() - interval '3 days')::date, (now() + interval '1 day')::date) r$q$, :'before_hash'), 'true');
reset role;
\echo '== compatibility probe'
set role authenticated; select t.as_user('ae000000-0000-0000-0000-000000000002'); select t.val('PASS any signed-in client can ask whether this schema supports batches', 'select mon_batches_supported()::text', '1'); reset role;
set role anon; select t.as_user(''); select t.denied('PASS a signed-out caller cannot', 'select mon_batches_supported()'); reset role;
\echo 'live evidence isolation: done'
