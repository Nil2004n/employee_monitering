-- Access control for activity_windows. Two employees, A and B,
-- in the SAME tenant and workspace. PASS = required. EDIT/LIMIT = documented
-- behaviour of a self-reported record. Any mismatch aborts.
\set ON_ERROR_STOP 1
\set QUIET 1
set client_min_messages = notice;
create schema if not exists t;
grant usage on schema t to anon, authenticated;
create or replace function t.rows(label text, q text, expected int) returns void language plpgsql as $$
declare n int;
begin
  execute q; get diagnostics n = row_count;
  if n <> expected then raise exception 'FAIL %: % rows, expected %', label, n, expected; end if;
  raise notice '%', label;
end $$;
create or replace function t.denied(label text, q text) returns void language plpgsql as $$
begin
  execute q;
  raise exception 'FAIL %: statement was allowed', label;
exception when insufficient_privilege or check_violation then
  raise notice '%', label;
end $$;

insert into tenants(id,name) values ('12000000-0000-0000-0000-000000000001','ACT'), ('12000000-0000-0000-0000-000000000002','OTHER');
insert into workspaces(id,tenant_id,code,name) values
 ('22000000-0000-0000-0000-000000000001','12000000-0000-0000-0000-000000000001','ACTIVITY-WS','Shared'),
 ('22000000-0000-0000-0000-000000000002','12000000-0000-0000-0000-000000000002','OTHER-ACT-WS','Other');
insert into employees(id,tenant_id,auth_user_id) values
 ('e2000000-0000-0000-0000-00000000000a','12000000-0000-0000-0000-000000000001','a2222222-0000-0000-0000-000000000000'),
 ('e2000000-0000-0000-0000-00000000000b','12000000-0000-0000-0000-000000000001','b2222222-0000-0000-0000-000000000000');
insert into workspace_members select '22000000-0000-0000-0000-000000000001', id from employees where id::text like 'e2%';
insert into devices(id,tenant_id,employee_id) values
 ('d2000000-0000-0000-0000-00000000000a','12000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000a'),
 ('d2000000-0000-0000-0000-00000000000b','12000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000b');
insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at) values
 ('52000000-0000-0000-0000-00000000000a','12000000-0000-0000-0000-000000000001','22000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000a','d2000000-0000-0000-0000-00000000000a','2026-01-01 09:00Z'),
 ('52000000-0000-0000-0000-00000000000b','12000000-0000-0000-0000-000000000001','22000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000b','d2000000-0000-0000-0000-00000000000b','2026-01-01 09:00Z');

-- A complete row; the arguments let a test forge exactly one binding.
create or replace function t.row(id text, sess text, tenant text, ws text, emp text, dev text) returns text language sql as $f$
  select format($q$insert into activity_windows(id,session_id,tenant_id,workspace_id,employee_id,device_id,window_start,window_end,partial,idle_enabled,apps_enabled,below_threshold_ms,idle_ms,unknown_ms,unobserved_ms,app_unknown_ms,fully_observed_ms,app_ms,domains_enabled,browser_domain_unavailable_ms,domain_ms,browser_apps,source,source_state,app_source,app_source_state,idle_threshold_ms,sample_ms,activity_version) values (%L,%L,%L,%L,%L,%L,'2026-01-01 09:00Z','2026-01-01 09:01Z',false,true,true,40000,10000,0,10000,0,50000,'{"firefox":{"below_threshold_ms":40000,"idle_ms":10000,"unclassified_ms":0}}',true,0,'{"example.com":{"below_threshold_ms":40000,"idle_ms":10000,"unclassified_ms":0}}','["firefox"]','xprintidle','ok','xprop','ok',300000,2000,'activity/3')$q$, id, sess, tenant, ws, emp, dev);
$f$;
create or replace function t.upload(who text) returns void language plpgsql as $fn$
declare sfx text := '-0000-0000-0000-00000000000'||who;
begin
  for i in 1..2 loop  -- the second pass is an upload retry (upsert by stable id)
    perform t.rows('PASS '||who||' upserts a window, pass '||i,
      t.row('72000000'||sfx,'52000000'||sfx,'12000000-0000-0000-0000-000000000001','22000000-0000-0000-0000-000000000001','e2000000'||sfx,'d2000000'||sfx)
      || ' on conflict (id) do update set below_threshold_ms=excluded.below_threshold_ms, idle_ms=excluded.idle_ms, app_ms=excluded.app_ms, updated_at=now()', 1);
  end loop;
end $fn$;
set role authenticated;
set request.jwt.sub = 'b2222222-0000-0000-0000-000000000000'; select t.upload('b');
set request.jwt.sub = 'a2222222-0000-0000-0000-000000000000'; select t.upload('a');

\echo '== reading'
select t.rows('PASS A sees exactly its own window', 'select * from activity_windows', 1);
reset role; set role anon;
select t.denied('PASS anonymous cannot read activity_windows', 'select * from activity_windows');
select t.denied('PASS anonymous cannot insert activity_windows', t.row(gen_random_uuid()::text,'52000000-0000-0000-0000-00000000000a','12000000-0000-0000-0000-000000000001','22000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000a','d2000000-0000-0000-0000-00000000000a'));
reset role; set role authenticated; set request.jwt.sub = 'a2222222-0000-0000-0000-000000000000';

\echo '== A against B'
select t.rows('PASS A cannot update B window', $q$update activity_windows set below_threshold_ms=0 where id='72000000-0000-0000-0000-00000000000b'$q$, 0);
select t.denied('PASS A cannot delete', 'delete from activity_windows');
select t.denied('PASS A cannot truncate', 'truncate activity_windows');
select t.denied('PASS A cannot add a window to B''s session', t.row(gen_random_uuid()::text,'52000000-0000-0000-0000-00000000000b','12000000-0000-0000-0000-000000000001','22000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000a','d2000000-0000-0000-0000-00000000000a'));
select t.denied('PASS A cannot write a window as B', t.row(gen_random_uuid()::text,'52000000-0000-0000-0000-00000000000b','12000000-0000-0000-0000-000000000001','22000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000b','d2000000-0000-0000-0000-00000000000b'));
select t.denied('PASS A cannot take over B''s window id by upsert', t.row('72000000-0000-0000-0000-00000000000b','52000000-0000-0000-0000-00000000000a','12000000-0000-0000-0000-000000000001','22000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000a','d2000000-0000-0000-0000-00000000000a') || ' on conflict (id) do update set session_id=excluded.session_id');

\echo '== forged bindings on A''s own session'
select t.denied('PASS wrong tenant', t.row(gen_random_uuid()::text,'52000000-0000-0000-0000-00000000000a','12000000-0000-0000-0000-000000000002','22000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000a','d2000000-0000-0000-0000-00000000000a'));
select t.denied('PASS wrong workspace', t.row(gen_random_uuid()::text,'52000000-0000-0000-0000-00000000000a','12000000-0000-0000-0000-000000000001','22000000-0000-0000-0000-000000000002','e2000000-0000-0000-0000-00000000000a','d2000000-0000-0000-0000-00000000000a'));
select t.denied('PASS another employee''s device', t.row(gen_random_uuid()::text,'52000000-0000-0000-0000-00000000000a','12000000-0000-0000-0000-000000000001','22000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000a','d2000000-0000-0000-0000-00000000000b'));
select t.denied('PASS cannot move an own window to B''s session', $q$update activity_windows set session_id='52000000-0000-0000-0000-00000000000b' where id='72000000-0000-0000-0000-00000000000a'$q$);
select t.denied('PASS cannot rebind a window to another employee', $q$update activity_windows set employee_id='e2000000-0000-0000-0000-00000000000b' where id='72000000-0000-0000-0000-00000000000a'$q$);

\echo '== bounded content'
select t.denied('PASS an application map must be a JSON object', $q$update activity_windows set app_ms='[1]' where id='72000000-0000-0000-0000-00000000000a'$q$);
select t.denied('PASS an oversized application map is refused', format($q$update activity_windows set app_ms=%L::jsonb where id='72000000-0000-0000-0000-00000000000a'$q$, '{"x":"'||repeat('y',6001)||'"}'));
select t.denied('PASS a domain map must be a JSON object', $q$update activity_windows set domain_ms='"x"' where id='72000000-0000-0000-0000-00000000000a'$q$);
select t.denied('PASS an oversized domain map is refused', format($q$update activity_windows set domain_ms=%L::jsonb where id='72000000-0000-0000-0000-00000000000a'$q$, '{"x":"'||repeat('y',6001)||'"}'));
select t.denied('PASS unavailable browser time cannot exceed the window', $q$update activity_windows set browser_domain_unavailable_ms=999999999 where id='72000000-0000-0000-0000-00000000000a'$q$);
select t.denied('PASS an unknown application source state is refused', $q$update activity_windows set app_source_state='productive' where id='72000000-0000-0000-0000-00000000000a'$q$);
select t.denied('PASS an unknown source state is refused', $q$update activity_windows set source_state='idle' where id='72000000-0000-0000-0000-00000000000a'$q$);
select t.denied('PASS negative durations are refused', $q$update activity_windows set idle_ms=-1 where id='72000000-0000-0000-0000-00000000000a'$q$);
select t.denied('PASS rateable time cannot exceed the window', $q$update activity_windows set fully_observed_ms=999999999 where id='72000000-0000-0000-0000-00000000000a'$q$);
select t.denied('PASS observed time cannot exceed the window', $q$update activity_windows set below_threshold_ms=999999999 where id='72000000-0000-0000-0000-00000000000a'$q$);
select t.denied('PASS an oversized source name is refused', format($q$update activity_windows set source=%L where id='72000000-0000-0000-0000-00000000000a'$q$, repeat('x', 61)));

\echo '== self-reported by design (not tamper-proof)'
begin;
select t.rows('EDIT the owner can rewrite their own durations (device-reported, not tamper-proof)', $q$update activity_windows set idle_ms=0 where id='72000000-0000-0000-0000-00000000000a'$q$, 1);
select t.rows('EDIT the owner can rewrite their own application map', $q$update activity_windows set app_ms='{"other":{"below_threshold_ms":1,"idle_ms":0,"unclassified_ms":0}}' where id='72000000-0000-0000-0000-00000000000a'$q$, 1);
rollback;
reset role;

-- ---- activity_ratings ----
reset role;
insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at) values
 ('52000000-0000-0000-0000-0000000000a2','12000000-0000-0000-0000-000000000001','22000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000a','d2000000-0000-0000-0000-00000000000a','2026-01-02 09:00Z');
create or replace function t.rrow(id text, sess text, tenant text, ws text, emp text, dev text, status text default 'rated', rating text default '72.5', reason text default 'null') returns text language sql as $f$
  select format($q$insert into activity_ratings(id,session_id,tenant_id,workspace_id,employee_id,device_id,formula_version,policy_version,policy_source,role,status,rating,reason,productive_ms,neutral_ms,unproductive_ms,uncategorized_ms,idle_ms,uncovered_ms,eligible_running_ms,observed_ms,observation_coverage,policy_coverage,min_observation_coverage,min_policy_coverage,computed_at) values (%L,%L,%L,%L,%L,%L,'activity-rating/1','synthetic-1','synthetic-local','employee',%L,%s,%s,29000,10000,1000,2000,5000,3000,50000,47000,0.94,0.96,0.8,0.8,now())$q$, id, sess, tenant, ws, emp, dev, status, rating, reason);
$f$;
set role authenticated; set request.jwt.sub = 'b2222222-0000-0000-0000-000000000000';
select t.rows('PASS B stores a rating for its session', t.rrow('92000000-0000-0000-0000-00000000000b','52000000-0000-0000-0000-00000000000b','12000000-0000-0000-0000-000000000001','22000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000b','d2000000-0000-0000-0000-00000000000b'), 1);
set request.jwt.sub = 'a2222222-0000-0000-0000-000000000000';
select t.rows('PASS A stores a rating for its session', t.rrow('92000000-0000-0000-0000-00000000000a','52000000-0000-0000-0000-00000000000a','12000000-0000-0000-0000-000000000001','22000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000a','d2000000-0000-0000-0000-00000000000a') || ' on conflict (id) do update set rating=excluded.rating, updated_at=now()', 1);
select t.rows('PASS a retry upserts the same rating', t.rrow('92000000-0000-0000-0000-00000000000a','52000000-0000-0000-0000-00000000000a','12000000-0000-0000-0000-000000000001','22000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000a','d2000000-0000-0000-0000-00000000000a') || ' on conflict (id) do update set rating=excluded.rating, updated_at=now()', 1);
select t.rows('PASS A sees only its own rating', 'select * from activity_ratings', 1);
select t.rows('PASS A cannot update B rating', $q$update activity_ratings set rating=100 where id='92000000-0000-0000-0000-00000000000b'$q$, 0);
select t.denied('PASS A cannot delete ratings', 'delete from activity_ratings');
select t.denied('PASS A cannot truncate ratings', 'truncate activity_ratings');
select t.denied('PASS A cannot rate B''s session', t.rrow(gen_random_uuid()::text,'52000000-0000-0000-0000-00000000000b','12000000-0000-0000-0000-000000000001','22000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000a','d2000000-0000-0000-0000-00000000000a'));
select t.denied('PASS wrong tenant', t.rrow(gen_random_uuid()::text,'52000000-0000-0000-0000-0000000000a2','12000000-0000-0000-0000-000000000002','22000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000a','d2000000-0000-0000-0000-00000000000a'));
select t.denied('PASS another employee''s device', t.rrow(gen_random_uuid()::text,'52000000-0000-0000-0000-0000000000a2','12000000-0000-0000-0000-000000000001','22000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000a','d2000000-0000-0000-0000-00000000000b'));
select t.denied('PASS a "rated" row must carry a number', t.rrow(gen_random_uuid()::text,'52000000-0000-0000-0000-0000000000a2','12000000-0000-0000-0000-000000000001','22000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000a','d2000000-0000-0000-0000-00000000000a','rated','null'));
select t.denied('PASS an "insufficient" row must not carry a number', t.rrow(gen_random_uuid()::text,'52000000-0000-0000-0000-0000000000a2','12000000-0000-0000-0000-000000000001','22000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000a','d2000000-0000-0000-0000-00000000000a','insufficient','50','''less than 80% observed'''));
select t.rows('PASS an insufficient row with a reason and no number is accepted', t.rrow('92000000-0000-0000-0000-0000000000a2','52000000-0000-0000-0000-0000000000a2','12000000-0000-0000-0000-000000000001','22000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000a','d2000000-0000-0000-0000-00000000000a','insufficient','null','''less than 80% observed'''), 1);
select t.denied('PASS a rating above 100 is refused', $q$update activity_ratings set rating=101 where id='92000000-0000-0000-0000-00000000000a'$q$);
select t.denied('PASS the label cannot be changed to "output"', $q$update activity_ratings set label='output' where id='92000000-0000-0000-0000-00000000000a'$q$);
select t.denied('PASS cannot move a rating to B''s session', $q$update activity_ratings set session_id='52000000-0000-0000-0000-00000000000b' where id='92000000-0000-0000-0000-00000000000a'$q$);
reset role; set role anon;
select t.denied('PASS anonymous cannot read ratings', 'select * from activity_ratings');
reset role; set role authenticated; set request.jwt.sub = 'a2222222-0000-0000-0000-000000000000';
begin;
select t.rows('EDIT the owner can rewrite their own rating (device-reported, not tamper-proof)', $q$update activity_ratings set rating=99 where id='92000000-0000-0000-0000-00000000000a'$q$, 1);
rollback;
reset role;
