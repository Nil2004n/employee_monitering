-- Two employees, A and B, in the SAME tenant and workspace.
-- PASS = required isolation holds. EDIT = employee may change own records.
-- LIMIT = a known gap that is currently allowed. Any mismatch aborts.
\set ON_ERROR_STOP 1
\set QUIET 1
set client_min_messages = notice;
create schema t;
grant usage on schema t to anon, authenticated;
create function t.rows(label text, q text, expected int) returns void language plpgsql as $$
declare n int;
begin
  execute q; get diagnostics n = row_count;
  if n <> expected then raise exception 'FAIL %: % rows, expected %', label, n, expected; end if;
  raise notice '%', label;
end $$;
create function t.denied(label text, q text) returns void language plpgsql as $$
begin
  execute q;
  raise exception 'FAIL %: statement was allowed', label;
exception when insufficient_privilege then
  raise notice '%', label;
end $$;

insert into tenants(id,name) values ('10000000-0000-0000-0000-000000000001','T');
insert into workspaces(id,tenant_id,code,name) values ('20000000-0000-0000-0000-000000000001','10000000-0000-0000-0000-000000000001','SHARED','Shared');
-- auth user = aaaa…/bbbb…, employee = e…a / e…b
insert into employees(id,tenant_id,auth_user_id) values
 ('e0000000-0000-0000-0000-00000000000a','10000000-0000-0000-0000-000000000001','aaaaaaaa-0000-0000-0000-000000000000'),
 ('e0000000-0000-0000-0000-00000000000b','10000000-0000-0000-0000-000000000001','bbbbbbbb-0000-0000-0000-000000000000');
insert into workspace_members(workspace_id,employee_id) select '20000000-0000-0000-0000-000000000001', id from employees;

-- Each employee writes one record of every kind, under their own identity,
-- with the same ON CONFLICT upserts the application sends.
create function t.upload(who text) returns void language plpgsql as $fn$
declare uid text := repeat(who,8)||'-0000-0000-0000-000000000000';
        emp text := 'e0000000-0000-0000-0000-00000000000'||who;
        sfx text := '-0000-0000-0000-00000000000'||who;
begin
  insert into devices(id,tenant_id,employee_id) values (('d0000000'||sfx)::uuid,'10000000-0000-0000-0000-000000000001',emp::uuid);
  for i in 1..2 loop  -- the second pass is an upload retry
    perform t.rows('PASS '||who||' upsert session, pass '||i, format($q$insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at,clock_out_at) values (%L,'10000000-0000-0000-0000-000000000001','20000000-0000-0000-0000-000000000001',%L,%L,'2026-01-01 09:00Z','2026-01-01 10:00Z') on conflict (id) do update set tenant_id=excluded.tenant_id, workspace_id=excluded.workspace_id, employee_id=excluded.employee_id, device_id=excluded.device_id, clock_in_at=excluded.clock_in_at, clock_out_at=excluded.clock_out_at$q$,'50000000'||sfx,emp,'d0000000'||sfx),1);
    perform t.rows('PASS '||who||' upsert event, pass '||i, format($q$insert into session_events(id,session_id,type,at) values (%L,%L,'CLOCK_IN','2026-01-01 09:00Z') on conflict (id) do update set session_id=excluded.session_id, type=excluded.type, at=excluded.at$q$,'60000000'||sfx,'50000000'||sfx),1);
    perform t.rows('PASS '||who||' upsert telemetry, pass '||i, format($q$insert into telemetry_samples(id,session_id,at,cpu_pct) values (%L,%L,'2026-01-01 09:01Z',5) on conflict (id) do update set session_id=excluded.session_id, at=excluded.at, cpu_pct=excluded.cpu_pct$q$,'70000000'||sfx,'50000000'||sfx),1);
    perform t.rows('PASS '||who||' upsert object, pass '||i, format($q$insert into storage.objects(bucket_id,name,size) values ('evidence',%L,1) on conflict (bucket_id,name) do update set size=excluded.size$q$,uid||'/s/shot.jpg'),1);
    perform t.rows('PASS '||who||' upsert screenshot, pass '||i, format($q$insert into screenshots(id,session_id,at,object_path,width_px,height_px,bytes,tenant_id,workspace_id,employee_id,device_id,sha256,upload_state) values (%L,%L,'2026-01-01 09:02Z',%L,1,1,1,'10000000-0000-0000-0000-000000000001','20000000-0000-0000-0000-000000000001',%L,%L,'h','done') on conflict (id) do update set session_id=excluded.session_id, object_path=excluded.object_path, employee_id=excluded.employee_id, sha256=excluded.sha256$q$,'80000000'||sfx,'50000000'||sfx,uid||'/s/shot.jpg',emp,'d0000000'||sfx),1);
    perform t.rows('PASS '||who||' upsert observation, pass '||i, format($q$insert into observations(id,session_id,at,kind,status) values (%L,%L,'2026-01-01 09:03Z','gpu','UNSUPPORTED') on conflict (id) do update set session_id=excluded.session_id, status=excluded.status$q$,'90000000'||sfx,'50000000'||sfx),1);
  end loop;
end $fn$;
set role authenticated;
set request.jwt.sub = 'bbbbbbbb-0000-0000-0000-000000000000'; select t.upload('b');
set request.jwt.sub = 'aaaaaaaa-0000-0000-0000-000000000000'; select t.upload('a');

\echo '== A reading (A and B share the workspace)'
select t.rows('PASS A sees exactly own row: '||x, 'select * from '||x, 1) from unnest(array['work_sessions','session_events','telemetry_samples','screenshots','observations','devices','employees','workspace_members','storage.objects']) x;
select t.rows('PASS shared '||x||' is visible', 'select * from '||x, 1) from unnest(array['tenants','workspaces']) x;
select t.rows('PASS A cannot read B screenshot object', $q$select * from storage.objects where name like 'bbbbbbbb%'$q$, 0);

\echo '== A modifying B'
select t.rows('PASS A cannot update B session', $q$update work_sessions set clock_out_at=now() where id='50000000-0000-0000-0000-00000000000b'$q$, 0);
select t.rows('PASS A cannot update B event', $q$update session_events set type='X' where id='60000000-0000-0000-0000-00000000000b'$q$, 0);
select t.rows('PASS A cannot update B telemetry', $q$update telemetry_samples set cpu_pct=99 where id='70000000-0000-0000-0000-00000000000b'$q$, 0);
select t.rows('PASS A cannot update B screenshot', $q$update screenshots set sha256='x' where id='80000000-0000-0000-0000-00000000000b'$q$, 0);
select t.rows('PASS A cannot update B observation', $q$update observations set status='OK' where id='90000000-0000-0000-0000-00000000000b'$q$, 0);
select t.rows('PASS A cannot overwrite B object', $q$update storage.objects set size=9 where name like 'bbbbbbbb%'$q$, 0);
select t.rows('PASS A cannot delete B object', $q$delete from storage.objects where name like 'bbbbbbbb%'$q$, 0);
select t.denied('PASS A cannot add into B folder', $q$insert into storage.objects(bucket_id,name) values ('evidence','bbbbbbbb-0000-0000-0000-000000000000/s/new.jpg')$q$);
select t.denied('PASS A cannot delete B rows: '||x, 'delete from '||x) from unnest(array['work_sessions','session_events','telemetry_samples','screenshots','observations','devices']) x;
select t.denied('PASS A cannot change employees', $q$update employees set auth_user_id='aaaaaaaa-0000-0000-0000-000000000000'$q$);
select t.denied('PASS A cannot add memberships', $q$insert into workspace_members values ('20000000-0000-0000-0000-000000000001','e0000000-0000-0000-0000-00000000000b')$q$);
select t.denied('PASS A cannot enrol a device for B', $q$insert into devices(tenant_id,employee_id) values ('10000000-0000-0000-0000-000000000001','e0000000-0000-0000-0000-00000000000b')$q$);
select t.denied('PASS A cannot create a session as B', $q$insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at) values (gen_random_uuid(),'10000000-0000-0000-0000-000000000001','20000000-0000-0000-0000-000000000001','e0000000-0000-0000-0000-00000000000b','d0000000-0000-0000-0000-00000000000b',now())$q$);

\echo '== A attaching records to B''s session'
select t.denied('PASS A cannot attach event', $q$insert into session_events(session_id,type,at) values ('50000000-0000-0000-0000-00000000000b','X',now())$q$);
select t.denied('PASS A cannot attach telemetry', $q$insert into telemetry_samples(session_id,at) values ('50000000-0000-0000-0000-00000000000b',now())$q$);
select t.denied('PASS A cannot attach observation', $q$insert into observations(id,session_id,at,kind,status) values (gen_random_uuid(),'50000000-0000-0000-0000-00000000000b',now(),'gpu','OK')$q$);
select t.denied('PASS A cannot attach screenshot as '||x, format($q$insert into screenshots(id,session_id,at,object_path,width_px,height_px,bytes,tenant_id,workspace_id,employee_id) values (gen_random_uuid(),'50000000-0000-0000-0000-00000000000b',now(),'p',1,1,1,'10000000-0000-0000-0000-000000000001','20000000-0000-0000-0000-000000000001','e0000000-0000-0000-0000-00000000000%s')$q$, x)) from unnest(array['a','b']) x;
select t.denied('PASS A cannot move own '||x||' into B session', format($q$update %s set session_id='50000000-0000-0000-0000-00000000000b' where id::text like '%%00a'$q$, x)) from unnest(array['session_events','telemetry_samples','screenshots','observations']) x;
select t.denied('PASS A cannot give own session to B', $q$update work_sessions set employee_id='e0000000-0000-0000-0000-00000000000b' where id='50000000-0000-0000-0000-00000000000a'$q$);
select t.denied('PASS A cannot take over B session id by upsert', $q$insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at) values ('50000000-0000-0000-0000-00000000000b','10000000-0000-0000-0000-000000000001','20000000-0000-0000-0000-000000000001','e0000000-0000-0000-0000-00000000000a','d0000000-0000-0000-0000-00000000000a',now()) on conflict (id) do update set employee_id=excluded.employee_id$q$);
select t.denied('PASS A cannot take over B telemetry id by upsert', $q$insert into telemetry_samples(id,session_id,at) values ('70000000-0000-0000-0000-00000000000b','50000000-0000-0000-0000-00000000000a',now()) on conflict (id) do update set session_id=excluded.session_id$q$);

\echo '== What employee A may do to A''s OWN records today (not tamper-evident)'
begin;
select t.rows('EDIT rewrite own clock-in/out', $q$update work_sessions set clock_in_at='2020-01-01', clock_out_at='2030-01-01' where id='50000000-0000-0000-0000-00000000000a'$q$, 1);
select t.rows('EDIT rewrite own event (break becomes work)', $q$update session_events set type='RESUME', at=now(), reason='edited' where id='60000000-0000-0000-0000-00000000000a'$q$, 1);
select t.rows('EDIT rewrite own telemetry', $q$update telemetry_samples set cpu_pct=100 where id='70000000-0000-0000-0000-00000000000a'$q$, 1);
select t.rows('EDIT rewrite own screenshot metadata', $q$update screenshots set sha256='forged', at=now() where id='80000000-0000-0000-0000-00000000000a'$q$, 1);
select t.rows('EDIT rewrite own observation', $q$update observations set status='OK', data='{"x":1}' where id='90000000-0000-0000-0000-00000000000a'$q$, 1);
select t.rows('EDIT replace own screenshot object', $q$update storage.objects set size=999 where name like 'aaaaaaaa%'$q$, 1);
select t.rows('EDIT insert a backdated session', $q$insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at,clock_out_at) values (gen_random_uuid(),'10000000-0000-0000-0000-000000000001','20000000-0000-0000-0000-000000000001','e0000000-0000-0000-0000-00000000000a','d0000000-0000-0000-0000-00000000000a','2020-01-01','2020-01-02')$q$, 1);
\echo '== Known gaps'
select t.rows('LIMIT own session may name B''s device', $q$update work_sessions set device_id='d0000000-0000-0000-0000-00000000000b' where id='50000000-0000-0000-0000-00000000000a'$q$, 1);
select t.rows('LIMIT own screenshot may name B''s device', $q$update screenshots set device_id='d0000000-0000-0000-0000-00000000000b' where id='80000000-0000-0000-0000-00000000000a'$q$, 1);
select t.rows('LIMIT own screenshot row may point at B''s object path', $q$update screenshots set object_path='bbbbbbbb-0000-0000-0000-000000000000/s/shot.jpg' where id='80000000-0000-0000-0000-00000000000a'$q$, 1);
select t.rows('PASS ...but A still cannot read that object', $q$select * from storage.objects where name like 'bbbbbbbb%'$q$, 0);
rollback;

\echo '== B''s records are unchanged'
reset role;
do $$ begin
  if (select count(*) from work_sessions where id='50000000-0000-0000-0000-00000000000b' and clock_out_at='2026-01-01 10:00Z' and employee_id='e0000000-0000-0000-0000-00000000000b') <> 1
     or (select cpu_pct from telemetry_samples where id='70000000-0000-0000-0000-00000000000b') <> 5
     or (select count(*) from session_events where session_id='50000000-0000-0000-0000-00000000000b') <> 1
     or (select size from storage.objects where name like 'bbbbbbbb%') <> 1 then
    raise exception 'FAIL B data changed'; end if;
  raise notice 'PASS B data unchanged';
end $$;

\echo '== The application''s upsert retries depend on UPDATE'
begin;
revoke update on telemetry_samples from authenticated;
set local role authenticated;
select t.denied('PASS without UPDATE even the upsert is refused', $q$insert into telemetry_samples(id,session_id,at) values ('70000000-0000-0000-0000-00000000000a','50000000-0000-0000-0000-00000000000a',now()) on conflict (id) do update set at=excluded.at$q$);
rollback;
