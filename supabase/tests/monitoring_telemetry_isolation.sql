-- Phase 3b increment B+C: CPU/RAM series, probe observations, device context. Ordinary roles only for the checked statements. Any mismatch aborts.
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

-- T1: WA (manager M; employees E1, E2), WB (manager X; employees M, E1). T2: WC (O). E1 has two devices: d1 (used in WA), d2 (used in WB).
insert into tenants(id,name) values ('15000000-0000-0000-0000-000000000001','T1'),('15000000-0000-0000-0000-000000000002','T2');
insert into workspaces(id,tenant_id,code,name) values ('25000000-0000-0000-0000-00000000000a','15000000-0000-0000-0000-000000000001','TA','A'),
 ('25000000-0000-0000-0000-00000000000b','15000000-0000-0000-0000-000000000001','TB','B'),('25000000-0000-0000-0000-00000000000c','15000000-0000-0000-0000-000000000002','TC','C');
insert into employees(id,tenant_id,auth_user_id,email) values
 ('e5000000-0000-0000-0000-00000000000a','15000000-0000-0000-0000-000000000001','a5000000-0000-0000-0000-00000000000a','m@example.test'),
 ('e5000000-0000-0000-0000-000000000001','15000000-0000-0000-0000-000000000001','a5000000-0000-0000-0000-000000000001','e1@example.test'),
 ('e5000000-0000-0000-0000-000000000002','15000000-0000-0000-0000-000000000001','a5000000-0000-0000-0000-000000000002','e2@example.test'),
 ('e5000000-0000-0000-0000-00000000000d','15000000-0000-0000-0000-000000000001','a5000000-0000-0000-0000-00000000000d','x@example.test'),
 ('e5000000-0000-0000-0000-00000000000e','15000000-0000-0000-0000-000000000002','a5000000-0000-0000-0000-00000000000e','o@example.test');
insert into workspace_members(workspace_id,employee_id,role) values
 ('25000000-0000-0000-0000-00000000000a','e5000000-0000-0000-0000-00000000000a','manager'),('25000000-0000-0000-0000-00000000000a','e5000000-0000-0000-0000-000000000001','employee'),
 ('25000000-0000-0000-0000-00000000000a','e5000000-0000-0000-0000-000000000002','employee'),('25000000-0000-0000-0000-00000000000b','e5000000-0000-0000-0000-00000000000a','employee'),
 ('25000000-0000-0000-0000-00000000000b','e5000000-0000-0000-0000-000000000001','employee'),('25000000-0000-0000-0000-00000000000b','e5000000-0000-0000-0000-00000000000d','manager'),
 ('25000000-0000-0000-0000-00000000000c','e5000000-0000-0000-0000-00000000000e','manager');
insert into devices(id,tenant_id,employee_id,hostname,os) values
 ('d5000000-0000-0000-0000-000000000001','15000000-0000-0000-0000-000000000001','e5000000-0000-0000-0000-000000000001','synthetic-d1','Linux'),
 ('d5000000-0000-0000-0000-000000000002','15000000-0000-0000-0000-000000000001','e5000000-0000-0000-0000-000000000001','synthetic-d2','Linux'),
 ('d5000000-0000-0000-0000-000000000003','15000000-0000-0000-0000-000000000001','e5000000-0000-0000-0000-000000000002','synthetic-d3','Linux');
create or replace function t.s5(n int, emp text, dev int, ws text, tin timestamptz, tout timestamptz) returns void language sql as $$
  insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at,clock_out_at) select ('5b000000-0000-0000-0000-0000000000'||lpad(n::text,2,'0'))::uuid, w.tenant_id, w.id,
   ('e5000000-0000-0000-0000-'||emp)::uuid, ('d5000000-0000-0000-0000-00000000000'||dev)::uuid, tin, tout from workspaces w where w.id = ('25000000-0000-0000-0000-00000000000'||ws)::uuid $$;
create or replace function t.e5(n int, typ text, at timestamptz) returns void language sql as $$
  insert into session_events(id,session_id,type,at) values (gen_random_uuid(), ('5b000000-0000-0000-0000-0000000000'||lpad(n::text,2,'0'))::uuid, typ, at) $$;
select t.s5(1,'000000000001',1,'a','2026-04-06 08:00+00','2026-04-06 12:00+00'); select t.e5(1,'CLOCK_IN','2026-04-06 08:00+00'); select t.e5(1,'CLOCK_OUT','2026-04-06 12:00+00');
select t.s5(2,'000000000001',1,'a','2026-04-07 08:00+00',null); select t.e5(2,'CLOCK_IN','2026-04-07 08:00+00');
select t.s5(3,'000000000001',2,'b','2026-04-06 08:00+00','2026-04-06 09:00+00'); select t.e5(3,'CLOCK_IN','2026-04-06 08:00+00'); select t.e5(3,'CLOCK_OUT','2026-04-06 09:00+00');
select t.s5(4,'000000000001',1,'a','2026-04-08 08:00+00','2026-04-08 09:00+00'); select t.e5(4,'CLOCK_IN','2026-04-08 08:00+00'); select t.e5(4,'CLOCK_OUT','2026-04-08 09:00+00');
select t.s5(5,'000000000002',3,'a','2026-04-06 08:00+00','2026-04-06 09:00+00'); select t.e5(5,'CLOCK_IN','2026-04-06 08:00+00'); select t.e5(5,'CLOCK_OUT','2026-04-06 09:00+00');
-- s1: one sample per minute 08:00..09:59 except a 15-minute hole 08:30..08:44; CPU unavailable (null) for 09:00..09:02; memory always present
insert into telemetry_samples(session_id,at,cpu_pct,mem_used_bytes,mem_total_bytes)
 select '5b000000-0000-0000-0000-000000000001', ts, case when ts >= '2026-04-06 09:00+00' and ts < '2026-04-06 09:03+00' then null else 10 + (extract(minute from ts)::int % 5) end, 4000000000, 8000000000
 from generate_series(timestamptz '2026-04-06 08:00+00', '2026-04-06 09:59+00', interval '1 minute') ts where not (ts >= '2026-04-06 08:30+00' and ts < '2026-04-06 08:45+00');
insert into telemetry_samples(session_id,at,cpu_pct,mem_used_bytes,mem_total_bytes) select '5b000000-0000-0000-0000-000000000002', timestamptz '2026-04-07 08:00+00' + (i||' minutes')::interval, 20, 1, 2 from generate_series(0,29) i;
insert into telemetry_samples(session_id,at,cpu_pct,mem_used_bytes,mem_total_bytes) select '5b000000-0000-0000-0000-000000000003', timestamptz '2026-04-06 08:00+00' + (i||' minutes')::interval, 30, 1, 2 from generate_series(0,9) i;
-- probe observations for s1
insert into observations(id,session_id,at,kind,status,source,data,detail) values
 (gen_random_uuid(),'5b000000-0000-0000-0000-000000000001','2026-04-06 08:10+00','processes','OK','procfs','{"own_process_count":42,"top":[{"pid":1,"name":"secret-process-name","cpu_pct_of_one_core":35.5,"rss_bytes":1000},{"pid":2,"name":"other-private-tool","cpu_pct_of_one_core":12.0,"rss_bytes":500}]}','ok'),
 (gen_random_uuid(),'5b000000-0000-0000-0000-000000000001','2026-04-06 08:40+00','network','OK','procfs','{"interfaces":[{"name":"eth0","rx_bytes_total":1000,"tx_bytes_total":2000}],"established_tcp_by_process":[{"pid":9,"name":"private-browser","connections":4}]}',null),
 (gen_random_uuid(),'5b000000-0000-0000-0000-000000000001','2026-04-06 08:41+00','gpu','UNSUPPORTED','none','{}','no supported GPU tool was found at /usr/local/secret/path'),
 (gen_random_uuid(),'5b000000-0000-0000-0000-000000000001','2026-04-06 08:42+00','location','OK','geoclue','{"latitude_deg":12.5,"longitude_deg":77.5,"accuracy_m":20,"permission":"granted"}',null),
 (gen_random_uuid(),'5b000000-0000-0000-0000-000000000001','2026-04-06 10:00+00','processes','OK','procfs','{"own_process_count":40,"top":[]}',null),
 (gen_random_uuid(),'5b000000-0000-0000-0000-000000000001','2026-04-06 10:30+00','network','FAILED','procfs','{}',repeat('x',500));
\set WA '''25000000-0000-0000-0000-00000000000a'''
\set WB '''25000000-0000-0000-0000-00000000000b'''
\set E1 '''e5000000-0000-0000-0000-000000000001'''
\set S '5b000000-0000-0000-0000-0000000000'
\echo '== anonymous, internal, no-employee'
set role anon; select t.as_user('');
select t.denied('PASS anonymous: telemetry', format($q$select mon_telemetry(%L)$q$, :'S'||'01'));
select t.denied('PASS anonymous: observations', format($q$select * from mon_observations(%L)$q$, :'S'||'01'));
select t.denied('PASS anonymous: probe summary', format($q$select mon_probe_summary(%L)$q$, :'S'||'01'));
select t.denied('PASS anonymous: devices', format($q$select * from mon_devices(%L,%L)$q$, :WA, :E1));
reset role;
set role authenticated; select t.as_user('a5000000-0000-0000-0000-0000000000ff');
select t.denied('PASS N (no employee record): telemetry', format($q$select mon_telemetry(%L)$q$, :'S'||'01'));
reset role;
\echo '== manager M of A'
set role authenticated; select t.as_user('a5000000-0000-0000-0000-00000000000a');
select t.val('PASS the series is bucketed to 3-minute buckets for a 4 h session at 96 buckets', format($q$select (mon_telemetry(%L)->>'bucket_ms') $q$, :'S'||'01'), '180000');
select t.val('PASS a 15-minute hole leaves 5 buckets absent (gaps, not zeros): 35 points', format($q$select jsonb_array_length(mon_telemetry(%L)->'points')::text $q$, :'S'||'01'), '35');
select t.val('PASS every sample is accounted for: 105 samples, none invented', format($q$select (mon_telemetry(%L)->>'sample_count')||'/'||(select sum((p->>'n')::int) from jsonb_array_elements(mon_telemetry(%L)->'points') p)$q$, :'S'||'01', :'S'||'01'), '105/105');
select t.val('PASS a bucket whose CPU values are all unavailable has a NULL average and zero CPU samples (never 0 %)', format($q$select (p->>'cpu_n')||'/'||coalesce(p->>'cpu_avg','null') from jsonb_array_elements(mon_telemetry(%L)->'points') p where (p->>'t')::timestamptz = '2026-04-06 09:00+00'$q$, :'S'||'01'), '0/null');
select t.val('PASS unavailable CPU is counted as such: 3 samples', format($q$select mon_telemetry(%L)->>'cpu_unavailable_samples'$q$, :'S'||'01'), '3');
select t.val('PASS memory is reported with its total (bytes)', format($q$select (p->>'mem_used_avg')||'/'||(p->>'mem_total') from jsonb_array_elements(mon_telemetry(%L)->'points') p limit 1$q$, :'S'||'01'), '4000000000/8000000000');
select t.val('PASS head gap 0 and the stale tail: no samples for the last 2 h 1 min of a 4 h session', format($q$select (mon_telemetry(%L)->>'head_gap_ms')||'/'||(mon_telemetry(%L)->>'tail_gap_ms')$q$, :'S'||'01', :'S'||'01'), '0/7260000');
select t.val('PASS an open session ends at its last sample: no clock-out invented', format($q$select (mon_telemetry(%L)->>'open')||'/'||((mon_telemetry(%L)->>'to')::timestamptz = '2026-04-07 08:29+00')::text||'/'||coalesce(mon_telemetry(%L)->>'tail_gap_ms','null')$q$, :'S'||'02', :'S'||'02', :'S'||'02'), 'true/true/null');
select t.val('PASS a session with no samples says no_records (not zero)', format($q$select mon_telemetry(%L)->>'state'$q$, :'S'||'04'), 'no_records');
select t.denied('PASS 0 buckets refused', format($q$select mon_telemetry(%L, 0)$q$, :'S'||'01')); select t.denied('PASS 241 buckets refused', format($q$select mon_telemetry(%L, 241)$q$, :'S'||'01'));
select t.denied('PASS M cannot read E1''s session recorded in B', format($q$select mon_telemetry(%L)$q$, :'S'||'03'));
select t.denied('PASS M cannot read the peer''s... (E2 is a member of A: allowed); a nonexistent id is refused', $q$select mon_telemetry('99999999-9999-9999-9999-999999999999')$q$);
select t.val('PASS M may read E2''s session recorded in A (E2 is a member of A)', format($q$select mon_telemetry(%L)->>'state'$q$, :'S'||'05'), 'no_records');
select t.rows('PASS direct table reads stay own-only: no telemetry of E1', format($q$select * from telemetry_samples where session_id = %L$q$, :'S'||'01'), 0);
select t.rows('PASS ... and no observations', format($q$select * from observations where session_id = %L$q$, :'S'||'01'), 0);
\echo '== observations, minimised for the manager'
select t.rows('PASS six observations are listed', format($q$select * from mon_observations(%L)$q$, :'S'||'01'), 6);
select t.val('PASS processes: the count and CPU values, never the names', format($q$select (summary->>'own_process_count')||'/'||(summary->'top_cpu_pct_of_one_core')::text||'/'||(summary::text like '%%secret-process-name%%')::text from mon_observations(%L) where kind='processes' and at='2026-04-06 08:10+00'$q$, :'S'||'01'), '42/[35.5, 12.0]/false');
select t.val('PASS network: interface byte counters, never per-process connections', format($q$select (summary->'interfaces'->0->>'rx_bytes_total')||'/'||(summary::text like '%%private-browser%%')::text from mon_observations(%L) where kind='network' and status='OK'$q$, :'S'||'01'), '1000/false');
select t.val('PASS location: status only, no coordinates for a manager', format($q$select summary::text||'/'||status from mon_observations(%L) where kind='location'$q$, :'S'||'01'), '{}/OK');
select t.val('PASS unsupported and failed are distinct statuses', format($q$select string_agg(distinct status, ',' order by status) from mon_observations(%L)$q$, :'S'||'01'), 'FAILED,OK,UNSUPPORTED');
select t.val('PASS detail is truncated to 200 characters', format($q$select max(length(detail))::text from mon_observations(%L)$q$, :'S'||'01'), '200');
select t.val('PASS page of 2, then the next page by keyset continues strictly before the last row', format($q$select (select count(*) from mon_observations(%L,2))||'/'||(select string_agg(kind, ',' order by at desc) from mon_observations(%L,2,'2026-04-06 10:00+00'))$q$, :'S'||'01', :'S'||'01'), '2/location,gpu');
select t.denied('PASS observation limit 0 refused', format($q$select * from mon_observations(%L,0)$q$, :'S'||'01')); select t.denied('PASS observation limit 101 refused', format($q$select * from mon_observations(%L,101)$q$, :'S'||'01'));
select t.val('PASS probe summary: processes 2 ok, last OK at 10:00 so the tail before clock-out is 2 h', format($q$select (mon_probe_summary(%L)->'processes'->>'ok')||'/'||(mon_probe_summary(%L)->'processes'->>'tail_gap_ms')$q$, :'S'||'01', :'S'||'01'), '2/7200000');
select t.val('PASS probe summary: gpu is unsupported with no OK reading (no tail claimed)', format($q$select (mon_probe_summary(%L)->'gpu'->>'unsupported')||'/'||coalesce(mon_probe_summary(%L)->'gpu'->>'last_ok_at','null')||'/'||coalesce(mon_probe_summary(%L)->'gpu'->>'tail_gap_ms','null')$q$, :'S'||'01', :'S'||'01', :'S'||'01'), '1/null/null');
select t.val('PASS probe summary: network has one failed reading', format($q$select mon_probe_summary(%L)->'network'->>'failed'$q$, :'S'||'01'), '1');
\echo '== device context is limited to the workspace'
select t.val('PASS M sees only the device used in A for E1 (not the B device)', format($q$select string_agg(hostname||':'||sessions, ',') from mon_devices(%L,%L)$q$, :WA, :E1), 'synthetic-d1:3');
select t.denied('PASS M cannot ask for E1''s devices through B', format($q$select * from mon_devices(%L,%L)$q$, :WB, :E1));
select t.rows('PASS M cannot read the device table directly', 'select * from devices', 0);
reset role;
\echo '== employee E1 (own full detail), peer E2, outsiders'
set role authenticated; select t.as_user('a5000000-0000-0000-0000-000000000001');
select t.val('PASS E1 sees process names in their own observations', format($q$select (summary::text like '%%secret-process-name%%')::text from mon_observations(%L) where kind='processes' and at='2026-04-06 08:10+00'$q$, :'S'||'01'), 'true');
select t.val('PASS E1 sees their own location reading', format($q$select (summary->>'latitude_deg') from mon_observations(%L) where kind='location'$q$, :'S'||'01'), '12.5');
select t.val('PASS E1 is told it is their own record', format($q$select mon_telemetry(%L)->>'is_own'$q$, :'S'||'01'), 'true');
select t.val('PASS E1 sees both their devices when asking per workspace (A: d1, B: d2)', format($q$select (select string_agg(hostname,',') from mon_devices(%L,%L))||'/'||(select string_agg(hostname,',') from mon_devices(%L,%L))$q$, :WA, :E1, :WB, :E1), 'synthetic-d1/synthetic-d2');
select t.denied('PASS E1 cannot read the peer''s telemetry', format($q$select mon_telemetry(%L)$q$, :'S'||'05'));
reset role;
set role authenticated; select t.as_user('a5000000-0000-0000-0000-000000000002');
select t.denied('PASS the same-workspace peer E2 cannot read E1''s telemetry', format($q$select mon_telemetry(%L)$q$, :'S'||'01'));
select t.denied('PASS ... or observations', format($q$select * from mon_observations(%L)$q$, :'S'||'01'));
select t.denied('PASS ... or devices', format($q$select * from mon_devices(%L,%L)$q$, :WA, :E1));
reset role;
set role authenticated; select t.as_user('a5000000-0000-0000-0000-00000000000d');
select t.denied('PASS the same-tenant outsider X (manager of B only) cannot read A''s telemetry', format($q$select mon_telemetry(%L)$q$, :'S'||'01'));
select t.val('PASS X reads the session recorded in B', format($q$select mon_telemetry(%L)->>'state'$q$, :'S'||'03'), 'ok');
select t.val('PASS X sees only the B device', format($q$select string_agg(hostname,',') from mon_devices(%L,%L)$q$, :WB, :E1), 'synthetic-d2');
reset role;
set role authenticated; select t.as_user('a5000000-0000-0000-0000-00000000000e');
select t.denied('PASS the other tenant cannot read telemetry', format($q$select mon_telemetry(%L)$q$, :'S'||'01')); select t.denied('PASS ... or probes', format($q$select mon_probe_summary(%L)$q$, :'S'||'01'));
reset role;
\echo '== grants'
select t.val('PASS internal functions and no client privilege were added: the four API functions are executable by authenticated only', $q$select string_agg(p.proname, ',' order by p.proname) from pg_proc p where p.proname in ('mon_telemetry','mon_observations','mon_probe_summary','mon_devices') and has_function_privilege('authenticated', p.oid, 'EXECUTE') and not has_function_privilege('anon', p.oid, 'EXECUTE')$q$, 'mon_devices,mon_observations,mon_probe_summary,mon_telemetry');
\echo 'monitoring telemetry isolation: done'
