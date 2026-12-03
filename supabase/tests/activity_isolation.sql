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
exception when insufficient_privilege or check_violation or unique_violation or not_null_violation then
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
  select format($q$insert into activity_windows(id,session_id,tenant_id,workspace_id,employee_id,device_id,window_start,window_end,partial,idle_enabled,apps_enabled,below_threshold_ms,idle_ms,unknown_ms,unobserved_ms,app_unknown_ms,fully_observed_ms,app_ms,domains_enabled,browser_domain_unavailable_ms,domain_ms,browser_apps,source,source_state,app_source,app_source_state,idle_threshold_ms,sample_ms,activity_version) values (%L,%L,%L,%L,%L,%L,'2026-01-01 09:00Z','2026-01-01 09:01Z',false,true,true,40000,10000,0,10000,0,50000,'{"firefox":{"below_threshold_ms":40000,"idle_ms":10000,"unclassified_ms":0}}',true,0,'{"example.com":{"below_threshold_ms":40000,"idle_ms":10000,"unclassified_ms":0}}','["firefox"]','xprintidle','ok','xprop (_NET_ACTIVE_WINDOW, WM_CLASS)','ok',300000,2000,'activity/3')$q$, id, sess, tenant, ws, emp, dev);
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
select t.denied('PASS an unknown idle source label is refused', $q$update activity_windows set source='my-script' where id='72000000-0000-0000-0000-00000000000a'$q$);
select t.denied('PASS an unknown application source label is refused', $q$update activity_windows set app_source='https://x.test/p' where id='72000000-0000-0000-0000-00000000000a'$q$);
select t.denied('PASS another payload version is refused', $q$update activity_windows set activity_version='activity/2' where id='72000000-0000-0000-0000-00000000000a'$q$);
select t.denied('PASS an oversized source name is refused', format($q$update activity_windows set source=%L where id='72000000-0000-0000-0000-00000000000a'$q$, repeat('x', 61)));

\echo '== self-reported by design (not tamper-proof)'
begin;
select t.rows('EDIT the owner can rewrite their own durations (device-reported, not tamper-proof)', $q$update activity_windows set idle_ms=0 where id='72000000-0000-0000-0000-00000000000a'$q$, 1);
select t.rows('EDIT the owner can rewrite their own application map', $q$update activity_windows set app_ms='{"other":{"below_threshold_ms":1,"idle_ms":0,"unclassified_ms":0}}' where id='72000000-0000-0000-0000-00000000000a'$q$, 1);
rollback;
reset role;

-- ---- JSON structure of app_ms, domain_ms, browser_apps (the agent payload is the compatibility baseline) ----
create or replace function t.v(a text) returns text language sql as $f$ select '{"below_threshold_ms":'||a||',"idle_ms":0,"unclassified_ms":0}' $f$;
create or replace function t.wd(label text, col text, val text) returns void language sql as $f$
  select t.denied(label, format('update activity_windows set %I=%L where id=%L', col, val, '72000000-0000-0000-0000-00000000000a')) $f$;
create or replace function t.wo(label text, col text, val text) returns void language sql as $f$
  select t.rows(label, format('update activity_windows set %I=%L where id=%L', col, val, '72000000-0000-0000-0000-00000000000a'), 1) $f$;
select t.wo('PASS a well-formed application map is accepted', 'app_ms', '{"firefox":{"below_threshold_ms":1000,"idle_ms":0,"unclassified_ms":0},"OTHER":{"below_threshold_ms":2000,"idle_ms":500,"unclassified_ms":0}}');
select t.wd('PASS application key: a URL is refused', 'app_ms', '{"https://x.test/p?q=1":'||t.v('1')||'}');
select t.wd('PASS application key: free text with spaces is refused', 'app_ms', '{"bank statement":'||t.v('1')||'}');
select t.wd('PASS application key: a path is refused', 'app_ms', '{"home/user/secret.txt":'||t.v('1')||'}');
select t.wd('PASS application key: uppercase (not normalized) is refused', 'app_ms', '{"Firefox":'||t.v('1')||'}');
select t.wd('PASS application key: over 64 characters is refused', 'app_ms', '{"'||repeat('a',65)||'":'||t.v('1')||'}');
select t.wd('PASS application value must be an object', 'app_ms', '{"firefox":5}');
select t.wd('PASS application value: a member is missing', 'app_ms', '{"firefox":{"below_threshold_ms":1,"idle_ms":0}}');
select t.wd('PASS application value: an extra member (a title) is refused', 'app_ms', '{"firefox":{"below_threshold_ms":1,"idle_ms":0,"unclassified_ms":0,"title":"x"}}');
select t.wd('PASS application value: a text duration is refused', 'app_ms', '{"firefox":{"below_threshold_ms":"1","idle_ms":0,"unclassified_ms":0}}');
select t.wd('PASS application value: a fractional duration is refused', 'app_ms', '{"firefox":{"below_threshold_ms":1.5,"idle_ms":0,"unclassified_ms":0}}');
select t.wd('PASS application value: a negative duration is refused', 'app_ms', '{"firefox":{"below_threshold_ms":-1,"idle_ms":0,"unclassified_ms":0}}');
select t.wd('PASS application value: longer than the window is refused', 'app_ms', '{"firefox":'||t.v('70000')||'}');
select t.wd('PASS application map: more than 21 entries is refused', 'app_ms', (select jsonb_object_agg('app'||g, t.v('1')::jsonb)::text from generate_series(1,22) g));
select t.wo('PASS 21 entries (20 named plus OTHER) is accepted', 'app_ms', (select jsonb_object_agg(case when g=21 then 'OTHER' else 'app'||g end, t.v('1')::jsonb)::text from generate_series(1,21) g));
select t.wo('PASS a well-formed domain map is accepted', 'domain_ms', '{"example.com":'||t.v('1000')||',"OTHER":'||t.v('1000')||',"a.b.example.co.uk":'||t.v('1')||'}');
select t.wd('PASS domain key: a URL is refused', 'domain_ms', '{"https://example.com/a?b=1":'||t.v('1')||'}');
select t.wd('PASS domain key: a path is refused', 'domain_ms', '{"example.com/secret":'||t.v('1')||'}');
select t.wd('PASS domain key: a port is refused', 'domain_ms', '{"example.com:8443":'||t.v('1')||'}');
select t.wd('PASS domain key: a bare word (no dot) is refused', 'domain_ms', '{"localhost":'||t.v('1')||'}');
select t.wd('PASS domain key: a title with spaces is refused', 'domain_ms', '{"my private page.example.com":'||t.v('1')||'}');
select t.wd('PASS domain value: an extra member is refused', 'domain_ms', '{"example.com":{"below_threshold_ms":1,"idle_ms":0,"unclassified_ms":0,"url":"x"}}');
select t.wo('PASS a well-formed browser list is accepted', 'browser_apps', '["chromium","OTHER"]');
select t.wd('PASS browser list: a URL entry is refused', 'browser_apps', '["https://x.test/"]');
select t.wd('PASS browser list: a non-text entry is refused', 'browser_apps', '[1]');
select t.wd('PASS browser list: more than 8 entries is refused', 'browser_apps', '["a","b","c","d","e","f","g","h","i"]');
select t.wd('PASS browser list: must be an array', 'browser_apps', '{"a":1}');
-- LIMIT: shape is not content or membership.
select t.wo('LIMIT identifier-shaped free text (for example "bank-statement-2026-march") passes the shape checks: they do not prove allowlist membership', 'app_ms', '{"bank-statement-2026-march":'||t.v('1')||'}');
select t.wo('LIMIT the sum of application seconds is not tied to the window (each value is bounded, the total is not)', 'app_ms', '{"a":'||t.v('61000')||',"b":'||t.v('61000')||'}');

-- ---- the real agent payload (baseline) is accepted, and an exact replay upserts ----
\echo '== agent payload baseline'
reset role; set role authenticated; set request.jwt.sub = 'a2222222-0000-0000-0000-000000000000';
create temp table base_w as select jsonb_array_elements(:'baseline_windows'::jsonb) e;
create temp table base_r as select e, row_number() over () rn from (select jsonb_array_elements(:'baseline_ratings'::jsonb) e) q;
grant all on base_w, base_r to authenticated;
reset role;
create or replace function t.bind(rn int default 1) returns jsonb language sql as $f$
  select jsonb_build_object('tenant_id','12000000-0000-0000-0000-000000000001','workspace_id','22000000-0000-0000-0000-000000000001',
    'employee_id','e2000000-0000-0000-0000-00000000000a','device_id','d2000000-0000-0000-0000-00000000000a','created_at',now()) $f$;
set role authenticated; set request.jwt.sub = 'a2222222-0000-0000-0000-000000000000';
select t.rows('PASS every window the agent uploads is accepted (all realistic shapes)',
  $q$insert into activity_windows select (jsonb_populate_record(null::activity_windows, e || t.bind() || jsonb_build_object('session_id','52000000-0000-0000-0000-00000000000a'))).* from base_w$q$, (select count(*)::int from base_w));
select t.rows('PASS an exact replay of the same windows upserts by id without duplicating',
  $q$insert into activity_windows select (jsonb_populate_record(null::activity_windows, e || t.bind() || jsonb_build_object('session_id','52000000-0000-0000-0000-00000000000a'))).* from base_w
     on conflict (id) do update set below_threshold_ms = excluded.below_threshold_ms, app_ms = excluded.app_ms, updated_at = now()$q$, (select count(*)::int from base_w));
select t.rows('PASS the table holds each baseline window exactly once', 'select * from activity_windows where id in (select (e->>''id'')::uuid from base_w)', (select count(*)::int from base_w));
reset role;
insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at) values
 ('52000000-0000-0000-0000-0000000000a3','12000000-0000-0000-0000-000000000001','22000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000a','d2000000-0000-0000-0000-00000000000a','2026-01-03 09:00Z'),
 ('52000000-0000-0000-0000-0000000000a4','12000000-0000-0000-0000-000000000001','22000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000a','d2000000-0000-0000-0000-00000000000a','2026-01-04 09:00Z');
set role authenticated; set request.jwt.sub = 'a2222222-0000-0000-0000-000000000000';
select t.rows('PASS every rating the agent uploads is accepted (one rated, one insufficient)',
  $q$insert into activity_ratings select (jsonb_populate_record(null::activity_ratings, e || t.bind() || jsonb_build_object(
     'session_id', case rn when 1 then '52000000-0000-0000-0000-0000000000a3' else '52000000-0000-0000-0000-0000000000a4' end))).* from base_r$q$, 2);
select t.rows('PASS an exact replay of the ratings upserts by id',
  $q$insert into activity_ratings select (jsonb_populate_record(null::activity_ratings, e || t.bind() || jsonb_build_object(
     'session_id', case rn when 1 then '52000000-0000-0000-0000-0000000000a3' else '52000000-0000-0000-0000-0000000000a4' end))).* from base_r
     on conflict (id) do update set rating = excluded.rating, updated_at = now()$q$, 2);
select t.denied('PASS a second rating id for the same session and formula version is rejected',
  $q$insert into activity_ratings select (jsonb_populate_record(null::activity_ratings, e || t.bind() || jsonb_build_object('id', gen_random_uuid()::text,
     'session_id','52000000-0000-0000-0000-0000000000a3'))).* from base_r where rn = 1$q$);
reset role;

-- ---- activity_ratings ----
reset role;
insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at) values
 ('52000000-0000-0000-0000-0000000000a2','12000000-0000-0000-0000-000000000001','22000000-0000-0000-0000-000000000001','e2000000-0000-0000-0000-00000000000a','d2000000-0000-0000-0000-00000000000a','2026-01-02 09:00Z');
-- rr(): a complete rating row; the arguments are the knobs the tests turn. Bindings are A's own.
create or replace function t.rr(id text, sess text, status text, rating text, reason text, p int, n int, u int, unc int, idle int,
    uncovered int, eligible int, observed int, obscov text, polcov text,
    minobs text default '0.8', minpol text default '0.8', pver text default 'synthetic-1', psrc text default 'synthetic-local',
    rolev text default 'employee', fver text default 'activity-rating/1', lbl text default 'activity-based rating',
    tenant text default '12000000-0000-0000-0000-000000000001', dev text default 'd2000000-0000-0000-0000-00000000000a',
    emp text default 'e2000000-0000-0000-0000-00000000000a') returns text language sql as $f$
  select format($q$insert into activity_ratings(id,session_id,tenant_id,workspace_id,employee_id,device_id,label,formula_version,policy_version,policy_source,role,status,rating,reason,productive_ms,neutral_ms,unproductive_ms,uncategorized_ms,idle_ms,uncovered_ms,eligible_running_ms,observed_ms,observation_coverage,policy_coverage,min_observation_coverage,min_policy_coverage,computed_at) values (%L,%L,%L,'22000000-0000-0000-0000-000000000001',%L,%L,%L,%L,%L,%L,%L,%L,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,now())$q$,
    id, sess, tenant, emp, dev, lbl, fver, pver, psrc, rolev, status, rating, reason, p, n, u, unc, idle, uncovered, eligible, observed, obscov, polcov, minobs, minpol);
$f$;
-- rd(): the row must be refused; ro(): the row must be accepted (callers roll back). Reasons are passed pre-quoted.
create or replace function t.rd(label text, sess text, status text, rating text, reason text, p int, n int, u int, unc int, idle int,
    uncovered int, eligible int, observed int, obscov text, polcov text, minobs text default '0.8', minpol text default '0.8') returns void language sql as $f$
  select t.denied(label, t.rr(gen_random_uuid()::text, sess, status, rating, reason, p, n, u, unc, idle, uncovered, eligible, observed, obscov, polcov, minobs, minpol)) $f$;
create or replace function t.ro(label text, sess text, status text, rating text, reason text, p int, n int, u int, unc int, idle int,
    uncovered int, eligible int, observed int, obscov text, polcov text) returns void language sql as $f$
  select t.rows(label, t.rr(gen_random_uuid()::text, sess, status, rating, reason, p, n, u, unc, idle, uncovered, eligible, observed, obscov, polcov), 1) $f$;
set role authenticated; set request.jwt.sub = 'b2222222-0000-0000-0000-000000000000';
select t.rows('PASS B stores a rating for its own session', t.rr('92000000-0000-0000-0000-00000000000b','52000000-0000-0000-0000-00000000000b','rated','72.5','null',29000,10000,1000,2000,5000,3000,50000,47000,'0.94','0.9524','0.8','0.8','synthetic-1','synthetic-local','employee','activity-rating/1','activity-based rating','12000000-0000-0000-0000-000000000001','d2000000-0000-0000-0000-00000000000b','e2000000-0000-0000-0000-00000000000b'), 1);
set request.jwt.sub = 'a2222222-0000-0000-0000-000000000000';
select t.rows('PASS A stores a rating for its own session', t.rr('92000000-0000-0000-0000-00000000000a','52000000-0000-0000-0000-00000000000a','rated','72.5','null',29000,10000,1000,2000,5000,3000,50000,47000,'0.94','0.9524') || ' on conflict (id) do update set rating=excluded.rating, updated_at=now()', 1);
select t.rows('PASS a retry (the same id) upserts', t.rr('92000000-0000-0000-0000-00000000000a','52000000-0000-0000-0000-00000000000a','rated','72.5','null',29000,10000,1000,2000,5000,3000,50000,47000,'0.94','0.9524') || ' on conflict (id) do update set rating=excluded.rating, updated_at=now()', 1);
select t.rd('PASS a second id for the same session and formula version is rejected','52000000-0000-0000-0000-00000000000a','rated','72.5','null',29000,10000,1000,2000,5000,3000,50000,47000,'0.94','0.9524');
select t.rows('PASS A sees only its own ratings (a, plus the baseline pair)', 'select * from activity_ratings', 3);
select t.rows('PASS A cannot update B rating', $q$update activity_ratings set rating=100 where id='92000000-0000-0000-0000-00000000000b'$q$, 0);
select t.denied('PASS A cannot delete ratings', 'delete from activity_ratings');
select t.denied('PASS A cannot truncate ratings', 'truncate activity_ratings');
select t.rd('PASS A cannot rate B''s session','52000000-0000-0000-0000-00000000000b','rated','72.5','null',29000,10000,1000,2000,5000,3000,50000,47000,'0.94','0.9524');
select t.denied('PASS cannot move a rating to B''s session', $q$update activity_ratings set session_id='52000000-0000-0000-0000-00000000000b' where id='92000000-0000-0000-0000-00000000000a'$q$);
select t.denied('PASS cannot rebind a rating to another employee', $q$update activity_ratings set employee_id='e2000000-0000-0000-0000-00000000000b' where id='92000000-0000-0000-0000-00000000000a'$q$);
select t.denied('PASS wrong tenant', t.rr(gen_random_uuid()::text,'52000000-0000-0000-0000-0000000000a2','rated','72.5','null',29000,10000,1000,2000,5000,3000,50000,47000,'0.94','0.9524','0.8','0.8','synthetic-1','synthetic-local','employee','activity-rating/1','activity-based rating','12000000-0000-0000-0000-000000000002'));
select t.denied('PASS another employee''s device', t.rr(gen_random_uuid()::text,'52000000-0000-0000-0000-0000000000a2','rated','72.5','null',29000,10000,1000,2000,5000,3000,50000,47000,'0.94','0.9524','0.8','0.8','synthetic-1','synthetic-local','employee','activity-rating/1','activity-based rating','12000000-0000-0000-0000-000000000001','d2000000-0000-0000-0000-00000000000b'));

\echo '== rating consistency, floors and the 80% boundary (decided on integer milliseconds)'
begin;
select t.ro('PASS exactly 80% observed and exactly 80% categorized is rated','52000000-0000-0000-0000-0000000000a2','rated','100','null',40000,0,0,10000,0,20000,100000,80000,'0.8','0.8');
rollback;
select t.rd('PASS 79,999 of 100,000 observed is NOT rated even though it rounds to 0.8000','52000000-0000-0000-0000-0000000000a2','rated','100','null',40000,0,0,10000,0,20001,100000,79999,'0.8','0.8');
begin;
select t.ro('PASS ... as insufficient with the same rounded coverage 0.8000 it is accepted','52000000-0000-0000-0000-0000000000a2','insufficient','null','''less than 80% of eligible running time was observed with both signals''',40000,0,0,10000,0,20001,100000,79999,'0.8','0.8');
rollback;
select t.rd('PASS 39,999 categorized of 50,000 active is NOT rated even though it rounds to 0.8000','52000000-0000-0000-0000-0000000000a2','rated','100','null',39999,0,0,10001,0,0,100000,100000,'1','0.8');
begin;
select t.ro('PASS ... as insufficient (policy coverage 0.8000) it is accepted','52000000-0000-0000-0000-0000000000a2','insufficient','null','''less than 80% of observed active time is categorized by the policy''',39999,0,0,10001,0,0,100000,100000,'1','0.8');
rollback;
select t.rd('PASS an insufficient row cannot hide data that meets every floor','52000000-0000-0000-0000-0000000000a2','insufficient','null','''less than 80% of eligible running time was observed with both signals''',40000,0,0,0,0,0,100000,100000,'1','1');
begin;
select t.ro('PASS no denominator: insufficient with its reasons and no policy coverage is accepted','52000000-0000-0000-0000-0000000000a2','insufficient','null','''no categorized, observed active time; less than 80% of observed active time is categorized by the policy''',0,0,0,0,60000,0,60000,60000,'1','null');
rollback;
select t.rd('PASS a rated row needs a positive denominator','52000000-0000-0000-0000-0000000000a2','rated','0','null',0,0,0,0,60000,0,60000,60000,'1','null');
select t.rd('PASS a client cannot submit its own lower observation floor','52000000-0000-0000-0000-0000000000a2','rated','100','null',40000,0,0,10000,0,50000,100000,50000,'0.5','0.8','0.5','0.8');
select t.rd('PASS a client cannot submit its own lower policy floor','52000000-0000-0000-0000-0000000000a2','rated','100','null',40000,0,0,10000,0,0,100000,100000,'1','0.8','0.8','0.1');
select t.rd('PASS the rating must equal 100 x productive / denominator','52000000-0000-0000-0000-0000000000a2','rated','100','null',20000,20000,0,0,0,0,40000,40000,'1','1');
select t.rd('PASS a coverage value that disagrees with the integers is refused','52000000-0000-0000-0000-0000000000a2','rated','100','null',40000,0,0,10000,0,0,100000,100000,'0.9','0.8');
select t.rd('PASS uncovered time must equal eligible minus observed','52000000-0000-0000-0000-0000000000a2','rated','100','null',40000,0,0,10000,0,5,100000,100000,'1','0.8');
select t.denied('PASS a rating above 100 is refused', $q$update activity_ratings set rating=101 where id='92000000-0000-0000-0000-00000000000a'$q$);
select t.rd('PASS a rated row must carry a number','52000000-0000-0000-0000-0000000000a2','rated','null','null',40000,0,0,10000,0,0,100000,100000,'1','0.8');
select t.rd('PASS an insufficient row must not carry a number','52000000-0000-0000-0000-0000000000a2','insufficient','50','''less than 80% of eligible running time was observed with both signals''',40000,0,0,10000,0,50000,100000,50000,'0.5','0.8');
select t.rd('PASS a reason must be one of the fixed phrases','52000000-0000-0000-0000-0000000000a2','insufficient','null','''because I say so''',40000,0,0,10000,0,50000,100000,50000,'0.5','0.8');
select t.rd('PASS a rated row cannot carry a reason','52000000-0000-0000-0000-0000000000a2','rated','100','''no categorized, observed active time''',40000,0,0,10000,0,0,100000,100000,'1','0.8');

\echo '== policy and formula identity'
select t.denied('PASS policy_source must be a supported value', t.rr(gen_random_uuid()::text,'52000000-0000-0000-0000-0000000000a2','rated','72.5','null',29000,10000,1000,2000,5000,3000,50000,47000,'0.94','0.9524','0.8','0.8','synthetic-1','manager'));
select t.denied('PASS policy_version with spaces is refused', t.rr(gen_random_uuid()::text,'52000000-0000-0000-0000-0000000000a2','rated','72.5','null',29000,10000,1000,2000,5000,3000,50000,47000,'0.94','0.9524','0.8','0.8','my policy v1'));
select t.denied('PASS policy_version over 60 characters is refused', t.rr(gen_random_uuid()::text,'52000000-0000-0000-0000-0000000000a2','rated','72.5','null',29000,10000,1000,2000,5000,3000,50000,47000,'0.94','0.9524','0.8','0.8',repeat('v',61)));
select t.denied('PASS an unsupported formula version is refused', t.rr(gen_random_uuid()::text,'52000000-0000-0000-0000-0000000000a2','rated','72.5','null',29000,10000,1000,2000,5000,3000,50000,47000,'0.94','0.9524','0.8','0.8','synthetic-1','synthetic-local','employee','activity-rating/2'));
select t.denied('PASS the label cannot be changed to "output"', t.rr(gen_random_uuid()::text,'52000000-0000-0000-0000-0000000000a2','rated','72.5','null',29000,10000,1000,2000,5000,3000,50000,47000,'0.94','0.9524','0.8','0.8','synthetic-1','synthetic-local','employee','activity-rating/1','output'));
select t.denied('PASS a role must be a short lowercase name', t.rr(gen_random_uuid()::text,'52000000-0000-0000-0000-0000000000a2','rated','72.5','null',29000,10000,1000,2000,5000,3000,50000,47000,'0.94','0.9524','0.8','0.8','synthetic-1','synthetic-local','Admin User'));
reset role; set role anon;
select t.denied('PASS anonymous cannot read ratings', 'select * from activity_ratings');
reset role; set role authenticated; set request.jwt.sub = 'a2222222-0000-0000-0000-000000000000';
begin;
select t.rows('EDIT the owner can move 10 s from neutral to productive and raise their own rating from 72.5 to 97.5 while staying consistent (device-reported, not tamper-proof)', $q$update activity_ratings set productive_ms=39000, neutral_ms=0, rating=97.5 where id='92000000-0000-0000-0000-00000000000a'$q$, 1);
rollback;
begin;
select t.rows('EDIT the owner can move a rating to another of their own sessions with the same bindings', $q$update activity_ratings set session_id='52000000-0000-0000-0000-0000000000a2' where id='92000000-0000-0000-0000-00000000000a'$q$, 1);
rollback;
reset role;

\echo 'activity isolation: done'
