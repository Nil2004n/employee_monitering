-- Phase 3b slice 1: workspace-scoped reads of sessions, breaks and timesheets. Ordinary roles only for the checked statements.
-- PASS = required. Any mismatch aborts. Exact numbers are asserted for the hard time cases (midnight, DST, break, interruptions, open session).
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

-- Fixture. T1: WA (Europe/Berlin), WB (default UTC). T2: WC.  M manager of WA and employee in WB; E1 employee in WA AND WB; E2 employee in WA (peer);
-- X manager of WB only (same-tenant outsider to WA); O manager of WC (other tenant); N signed in, no employee record.
insert into tenants(id,name) values ('14000000-0000-0000-0000-000000000001','T1'),('14000000-0000-0000-0000-000000000002','T2');
insert into workspaces(id,tenant_id,code,name) values
 ('24000000-0000-0000-0000-00000000000a','14000000-0000-0000-0000-000000000001','MA','A'),
 ('24000000-0000-0000-0000-00000000000b','14000000-0000-0000-0000-000000000001','MB','B'),
 ('24000000-0000-0000-0000-00000000000c','14000000-0000-0000-0000-000000000002','MC','C');
insert into workspace_settings(workspace_id,timezone) values ('24000000-0000-0000-0000-00000000000a','Europe/Berlin');
insert into employees(id,tenant_id,auth_user_id,email) values
 ('e4000000-0000-0000-0000-00000000000a','14000000-0000-0000-0000-000000000001','a4000000-0000-0000-0000-00000000000a','m@example.test'),
 ('e4000000-0000-0000-0000-000000000001','14000000-0000-0000-0000-000000000001','a4000000-0000-0000-0000-000000000001','e1@example.test'),
 ('e4000000-0000-0000-0000-000000000002','14000000-0000-0000-0000-000000000001','a4000000-0000-0000-0000-000000000002','e2@example.test'),
 ('e4000000-0000-0000-0000-00000000000d','14000000-0000-0000-0000-000000000001','a4000000-0000-0000-0000-00000000000d','x@example.test'),
 ('e4000000-0000-0000-0000-00000000000e','14000000-0000-0000-0000-000000000002','a4000000-0000-0000-0000-00000000000e','o@example.test');
insert into workspace_members(workspace_id,employee_id,role) values
 ('24000000-0000-0000-0000-00000000000a','e4000000-0000-0000-0000-00000000000a','manager'),
 ('24000000-0000-0000-0000-00000000000a','e4000000-0000-0000-0000-000000000001','employee'),
 ('24000000-0000-0000-0000-00000000000a','e4000000-0000-0000-0000-000000000002','employee'),
 ('24000000-0000-0000-0000-00000000000b','e4000000-0000-0000-0000-00000000000a','employee'),
 ('24000000-0000-0000-0000-00000000000b','e4000000-0000-0000-0000-000000000001','employee'),
 ('24000000-0000-0000-0000-00000000000b','e4000000-0000-0000-0000-00000000000d','manager'),
 ('24000000-0000-0000-0000-00000000000c','e4000000-0000-0000-0000-00000000000e','manager');
insert into devices(id,tenant_id,employee_id,hostname,os) select ('d4000000-0000-0000-0000-00000000000'||n)::uuid, e.tenant_id, e.id, 'synthetic-host-'||n, 'Linux'
 from (values (1,'e4000000-0000-0000-0000-000000000001'::uuid),(2,'e4000000-0000-0000-0000-000000000002'),(3,'e4000000-0000-0000-0000-00000000000a'),(4,'e4000000-0000-0000-0000-00000000000d'),(5,'e4000000-0000-0000-0000-00000000000e')) v(n, eid)
 join employees e on e.id = v.eid;
create function t.sess(n int, emp text, dev int, ws text, tin timestamptz, tout timestamptz) returns void language sql as $$
  insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at,clock_out_at)
  select ('5a000000-0000-0000-0000-0000000000'||lpad(n::text,2,'0'))::uuid, w.tenant_id, w.id, ('e4000000-0000-0000-0000-'||emp)::uuid, ('d4000000-0000-0000-0000-00000000000'||dev)::uuid, tin, tout
  from workspaces w where w.id = ('24000000-0000-0000-0000-00000000000'||ws)::uuid $$;
create function t.ev(n int, typ text, at timestamptz, reason text default null) returns void language sql as $$
  insert into session_events(id,session_id,type,reason,at) values (gen_random_uuid(), ('5a000000-0000-0000-0000-0000000000'||lpad(n::text,2,'0'))::uuid, typ, reason, at) $$;
-- E1 in WA (Berlin: CET until 2026-03-29, CEST after)
select t.sess(1,'000000000001',1,'a','2026-03-24 08:00+00','2026-03-24 16:00+00'); select t.ev(1,'CLOCK_IN','2026-03-24 08:00+00'); select t.ev(1,'CLOCK_OUT','2026-03-24 16:00+00');
select t.sess(2,'000000000001',1,'a','2026-03-25 08:00+00','2026-03-25 16:05+00'); select t.ev(2,'CLOCK_IN','2026-03-25 08:00+00'); select t.ev(2,'BREAK_START','2026-03-25 11:30+00','Doctor appointment');
select t.ev(2,'RESUME','2026-03-25 12:15+00'); select t.ev(2,'CLOCK_OUT','2026-03-25 16:05+00');
select t.sess(3,'000000000001',1,'a','2026-03-26 21:30+00','2026-03-27 00:15+00'); select t.ev(3,'CLOCK_IN','2026-03-26 21:30+00'); select t.ev(3,'CLOCK_OUT','2026-03-27 00:15+00');
select t.sess(4,'000000000001',1,'a','2026-03-28 23:30+00','2026-03-29 03:30+00'); select t.ev(4,'CLOCK_IN','2026-03-28 23:30+00'); select t.ev(4,'CLOCK_OUT','2026-03-29 03:30+00');
select t.sess(5,'000000000001',1,'a','2026-03-30 07:00+00',null); select t.ev(5,'CLOCK_IN','2026-03-30 07:00+00');
select t.sess(6,'000000000001',1,'a','2026-03-31 07:00+00','2026-03-31 15:00+00'); select t.ev(6,'CLOCK_IN','2026-03-31 07:00+00');
select t.ev(6,'RECOVERY_ACK','2026-03-31 11:00+00','collection interrupted after 2026-03-31T10:00:00Z; the gap was not recorded'); select t.ev(6,'CLOCK_OUT','2026-03-31 15:00+00');
select t.sess(7,'000000000001',1,'a','2026-04-01 07:00+00','2026-04-01 15:00+00'); select t.ev(7,'CLOCK_IN','2026-04-01 07:00+00');
select t.ev(7,'RECOVERY_ACK','2026-04-01 09:00+00','collection interrupted after an unknown time; the gap was not recorded'); select t.ev(7,'CLOCK_OUT','2026-04-01 15:00+00');
-- the same employee's session recorded in WB (UTC); a peer's session in WA; the manager's own sessions; X's; O's
select t.sess(8,'000000000001',1,'b','2026-03-24 09:00+00','2026-03-24 10:00+00'); select t.ev(8,'CLOCK_IN','2026-03-24 09:00+00'); select t.ev(8,'CLOCK_OUT','2026-03-24 10:00+00');
select t.sess(9,'000000000002',2,'a','2026-03-24 08:00+00','2026-03-24 12:00+00'); select t.ev(9,'CLOCK_IN','2026-03-24 08:00+00'); select t.ev(9,'CLOCK_OUT','2026-03-24 12:00+00');
select t.sess(10,'00000000000a',3,'a','2026-03-24 08:00+00','2026-03-24 09:00+00'); select t.ev(10,'CLOCK_IN','2026-03-24 08:00+00'); select t.ev(10,'CLOCK_OUT','2026-03-24 09:00+00');
select t.sess(11,'00000000000a',3,'b','2026-03-24 09:00+00','2026-03-24 09:30+00'); select t.ev(11,'CLOCK_IN','2026-03-24 09:00+00'); select t.ev(11,'CLOCK_OUT','2026-03-24 09:30+00');
select t.sess(12,'00000000000d',4,'b','2026-03-24 09:00+00','2026-03-24 10:00+00'); select t.ev(12,'CLOCK_IN','2026-03-24 09:00+00'); select t.ev(12,'CLOCK_OUT','2026-03-24 10:00+00');
select t.sess(13,'00000000000e',5,'c','2026-03-24 09:00+00','2026-03-24 10:00+00'); select t.ev(13,'CLOCK_IN','2026-03-24 09:00+00'); select t.ev(13,'CLOCK_OUT','2026-03-24 10:00+00');
-- monitoring coverage: s1 one sample per minute for 30 minutes; s6 one per minute for 40 minutes before the gap and 20 after (a sparse record)
insert into telemetry_samples(session_id,at,cpu_pct) select '5a000000-0000-0000-0000-000000000001', timestamptz '2026-03-24 08:00+00' + (i||' minutes')::interval, 10 from generate_series(0,29) i;
insert into telemetry_samples(session_id,at,cpu_pct) select '5a000000-0000-0000-0000-000000000006', timestamptz '2026-03-31 07:00+00' + (i||' minutes')::interval, 10 from generate_series(0,39) i;
insert into telemetry_samples(session_id,at,cpu_pct) select '5a000000-0000-0000-0000-000000000006', timestamptz '2026-03-31 12:00+00' + (i||' minutes')::interval, 10 from generate_series(0,19) i;
\set WA '''24000000-0000-0000-0000-00000000000a'''
\set WB '''24000000-0000-0000-0000-00000000000b'''
\set WC '''24000000-0000-0000-0000-00000000000c'''
\set E1 '''e4000000-0000-0000-0000-000000000001'''
\set E2 '''e4000000-0000-0000-0000-000000000002'''
\set EM '''e4000000-0000-0000-0000-00000000000a'''
\set EX '''e4000000-0000-0000-0000-00000000000d'''
\set EO '''e4000000-0000-0000-0000-00000000000e'''
\set S '5a000000-0000-0000-0000-0000000000'
\echo '== setup guards: timezone table is owner-only and validated'
select t.denied('PASS an unknown timezone is refused', $q$insert into workspace_settings(workspace_id,timezone) values ('24000000-0000-0000-0000-00000000000b','Mars/Olympus')$q$);
select t.denied('PASS a malformed timezone is refused', $q$insert into workspace_settings(workspace_id,timezone) values ('24000000-0000-0000-0000-00000000000b','; drop table x')$q$);
set role authenticated; select t.as_user('a4000000-0000-0000-0000-00000000000a');
select t.denied('PASS a manager cannot read the settings table directly', 'select * from workspace_settings');
select t.denied('PASS a manager cannot change the timezone', $q$update workspace_settings set timezone='UTC'$q$);
select t.denied('PASS a client cannot insert settings', $q$insert into workspace_settings(workspace_id,timezone) values ('24000000-0000-0000-0000-00000000000b','UTC')$q$);
select t.denied('PASS internal helper mon_can_read is not executable by clients', format('select mon_can_read(%L,%L)', :WA, :E1));
select t.denied('PASS internal mon_session_segments is not executable by clients', format($q$select * from mon_session_segments(%L)$q$, :'S'||'01'));
select t.denied('PASS internal mon_day_split is not executable by clients', $q$select * from mon_day_split(now(), now(), 'UTC')$q$);
reset role;

\echo '== anonymous and a signed-in user with no employee record'
set role anon; select t.as_user('');
select t.denied('PASS anonymous: context', format('select * from mon_workspace_context(%L)', :WA));
select t.denied('PASS anonymous: sessions', format('select * from mon_sessions(%L,%L)', :WA, :E1));
select t.denied('PASS anonymous: detail', format($q$select mon_session_detail(%L)$q$, :'S'||'01'));
select t.denied('PASS anonymous: timesheet', format($q$select * from mon_timesheet(%L,%L,'2026-03-24','2026-03-25')$q$, :WA, :E1));
reset role;
set role authenticated; select t.as_user('a4000000-0000-0000-0000-0000000000ff');
select t.denied('PASS N (no employee record): context', format('select * from mon_workspace_context(%L)', :WA));
select t.denied('PASS N: sessions', format('select * from mon_sessions(%L,%L)', :WA, :E1));
select t.denied('PASS N: detail', format($q$select mon_session_detail(%L)$q$, :'S'||'01'));
reset role;

\echo '== manager M of A (and only an employee in B)'
set role authenticated; select t.as_user('a4000000-0000-0000-0000-00000000000a');
select t.val('PASS context: workspace timezone, manager flag, own employee id', format('select timezone||'',''||is_manager||'',''||(my_employee_id = %L)::text from mon_workspace_context(%L)', :EM, :WA), 'Europe/Berlin,true,true');
select t.val('PASS context for B: default UTC and not a manager there', format('select timezone||'',''||is_manager from mon_workspace_context(%L)', :WB), 'UTC,false');
select t.rows('PASS M reads E1''s 7 sessions recorded in A (and not the one recorded in B)', format('select * from mon_sessions(%L,%L)', :WA, :E1), 7);
select t.rows('PASS M reads the peer E2''s session recorded in A (E2 is a member of A)', format('select * from mon_sessions(%L,%L)', :WA, :E2), 1);
select t.denied('PASS M cannot read E1''s records through workspace B (M is only an employee there)', format('select * from mon_sessions(%L,%L)', :WB, :E1));
select t.denied('PASS M cannot read B''s manager''s records', format('select * from mon_sessions(%L,%L)', :WB, :EX));
select t.denied('PASS M cannot read a person who is not a member of A, by naming A', format('select * from mon_sessions(%L,%L)', :WA, :EX));
select t.denied('PASS M cannot read another tenant''s employee', format('select * from mon_sessions(%L,%L)', :WA, :EO));
select t.denied('PASS M cannot read another tenant''s workspace', format('select * from mon_sessions(%L,%L)', :WC, :EO));
select t.rows('PASS M reads own sessions in A', format('select * from mon_sessions(%L,%L)', :WA, :EM), 1);
select t.rows('PASS M reads own sessions in B (own records, as an employee there)', format('select * from mon_sessions(%L,%L)', :WB, :EM), 1);
select t.denied('PASS detail: a session recorded in B (E1''s) is refused to M by its id', format($q$select mon_session_detail(%L)$q$, :'S'||'08'));
select t.denied('PASS detail: the peer in B, the other tenant, and a nonexistent id are refused alike', format($q$select mon_session_detail(%L)$q$, :'S'||'12'));
select t.denied('PASS detail: another tenant''s session', format($q$select mon_session_detail(%L)$q$, :'S'||'13'));
select t.denied('PASS detail: a nonexistent session id', $q$select mon_session_detail('99999999-9999-9999-9999-999999999999')$q$);
select t.val('PASS S1 normal session: 8 h work, no break', format($q$select work_ms||'/'||break_ms||'/'||state||'/'||device_label from mon_sessions(%L,%L) where session_id=%L$q$, :WA, :E1, :'S'||'01'), '28800000/0/completed/synthetic-host-1');
select t.val('PASS S2 with a break: 7 h 20 min work, 45 min break', format($q$select work_ms||'/'||break_ms from mon_sessions(%L,%L) where session_id=%L$q$, :WA, :E1, :'S'||'02'), '26400000/2700000');
select t.val('PASS S3 spanning midnight: 2 h 45 min', format($q$select work_ms from mon_sessions(%L,%L) where session_id=%L$q$, :WA, :E1, :'S'||'03'), '9900000');
select t.val('PASS S4 across the DST change: 4 h of real time (not 5)', format($q$select work_ms from mon_sessions(%L,%L) where session_id=%L$q$, :WA, :E1, :'S'||'04'), '14400000');
select t.val('PASS S5 unfinished: state open, no work counted, no invented end', format($q$select state||'/'||work_ms||'/'||(clock_out_at is null)::text from mon_sessions(%L,%L) where session_id=%L$q$, :WA, :E1, :'S'||'05'), 'open/0/true');
select t.val('PASS S6 known interruption: 7 h work, 1 h interruption not counted as work', format($q$select work_ms||'/'||interruption_ms||'/'||unknown_interruptions from mon_sessions(%L,%L) where session_id=%L$q$, :WA, :E1, :'S'||'06'), '25200000/3600000/0');
select t.val('PASS S7 interruption of unknown length: work as recorded (8 h) and flagged, not deducted', format($q$select work_ms||'/'||interruption_ms||'/'||unknown_interruptions from mon_sessions(%L,%L) where session_id=%L$q$, :WA, :E1, :'S'||'07'), '28800000/0/1');
select t.val('PASS coverage is separate from time: S1 has samples in 30 of 480 work minutes but still 8 h', format($q$select sample_count||'/'||sampled_minutes||'/'||work_minutes||'/'||work_ms from mon_sessions(%L,%L) where session_id=%L$q$, :WA, :E1, :'S'||'01'), '30/30/480/28800000');
select t.val('PASS coverage of the sparse record: 60 sampled minutes of 420 work minutes (a sampled minute only counts inside work)', format($q$select sample_count||'/'||sampled_minutes||'/'||work_minutes from mon_sessions(%L,%L) where session_id=%L$q$, :WA, :E1, :'S'||'06'), '60/60/420');
select t.val('PASS the list carries the server receipt time, separate from the clock times', format($q$select (received_at is not null)::text||'/'||(received_at <> clock_in_at)::text from mon_sessions(%L,%L) where session_id=%L$q$, :WA, :E1, :'S'||'01'), 'true/true');
select t.val('PASS the list says whose records they are (not own)', format($q$select is_own::text from mon_sessions(%L,%L) where session_id=%L$q$, :WA, :E1, :'S'||'01'), 'false');
select t.val('PASS detail S2: events in order, break reason withheld from the manager', format($q$select string_agg(e->>'type'||':'||coalesce(e->>'reason','-'), ',' order by ord) from jsonb_array_elements(mon_session_detail(%L)->'events') with ordinality x(e, ord)$q$, :'S'||'02'), 'CLOCK_IN:-,BREAK_START:-,RESUME:-,CLOCK_OUT:-');
select t.val('PASS detail S6: the system note about the interruption is visible to the manager', format($q$select count(*)::text from jsonb_array_elements(mon_session_detail(%L)->'events') e where e->>'type'='RECOVERY_ACK' and e->>'reason' like 'collection interrupted after 2026-03-31%%'$q$, :'S'||'06'), '1');
select t.val('PASS detail S3: daily split at local midnight (Berlin): 1 h 30 min then 1 h 15 min', format($q$select string_agg((d->>'day')||'='||(d->>'work_ms'), ',' order by d->>'day') from jsonb_array_elements(mon_session_detail(%L)->'days') d$q$, :'S'||'03'), '2026-03-26=5400000,2026-03-27=4500000');
select t.val('PASS detail S4: the whole 4 h falls on the 23-hour local day 2026-03-29', format($q$select string_agg((d->>'day')||'='||(d->>'work_ms'), ',') from jsonb_array_elements(mon_session_detail(%L)->'days') d$q$, :'S'||'04'), '2026-03-29=14400000');
select t.val('PASS detail S5: an open segment is reported and not counted', format($q$select (mon_session_detail(%L)->'totals'->>'has_open_segment')||'/'||(mon_session_detail(%L)->'totals'->>'work_ms')||'/'||(mon_session_detail(%L)->>'state')$q$, :'S'||'05', :'S'||'05', :'S'||'05'), 'true/0/open');
select t.val('PASS detail names the workspace timezone and never a storage path or device id', format($q$select (mon_session_detail(%L)->>'timezone')||'/'||(mon_session_detail(%L)::text like '%%object_path%%')::text||'/'||(mon_session_detail(%L)::text like '%%d4000000%%')::text$q$, :'S'||'01', :'S'||'01', :'S'||'01'), 'Europe/Berlin/false/false');
select t.val('PASS timesheet, Berlin days: S1..S7 exact', format($q$select string_agg(day||'='||work_ms||'/'||break_ms||'/'||interruption_ms||'/'||sessions||'/'||open_sessions||'/'||unknown_interruptions, ' | ' order by day) from mon_timesheet(%L,%L,'2026-03-24','2026-04-02')$q$, :WA, :E1),
  '2026-03-24=28800000/0/0/1/0/0 | 2026-03-25=26400000/2700000/0/1/0/0 | 2026-03-26=5400000/0/0/1/0/0 | 2026-03-27=4500000/0/0/1/0/0 | 2026-03-29=14400000/0/0/1/0/0 | 2026-03-30=0/0/0/1/1/0 | 2026-03-31=25200000/0/3600000/1/0/0 | 2026-04-01=28800000/0/0/1/0/1');
select t.rows('PASS a day with no records is simply absent (No records), not a zero row', format($q$select * from mon_timesheet(%L,%L,'2026-03-28','2026-03-28')$q$, :WA, :E1), 0);
select t.denied('PASS timesheet of a peer in B by naming B', format($q$select * from mon_timesheet(%L,%L,'2026-03-24','2026-03-25')$q$, :WB, :E1));
select t.rows('PASS direct table reads stay own-only: M sees just own work_sessions', 'select * from work_sessions', 2);
select t.rows('PASS ... own events only', 'select * from session_events', 4);
select t.rows('PASS ... no telemetry of anyone else', 'select * from telemetry_samples', 0);
select t.rows('PASS M cannot read E1''s device row', format('select * from devices where employee_id = %L', :E1), 0);
reset role;

\echo '== pagination, filters and bounds'
set role authenticated; select t.as_user('a4000000-0000-0000-0000-00000000000a');
select t.val('PASS page 1 of 2: the two newest sessions first', format($q$select string_agg(right(session_id::text,2), ',' order by clock_in_at desc) from mon_sessions(%L,%L,null,null,2,null)$q$, :WA, :E1), '07,06');
select t.val('PASS page 2 continues after the last clock-in of page 1 (keyset)', format($q$select string_agg(right(session_id::text,2), ',' order by clock_in_at desc) from mon_sessions(%L,%L,null,null,2,'2026-03-31 07:00+00')$q$, :WA, :E1), '05,04');
select t.val('PASS a date filter in workspace-local days returns the overlapping sessions', format($q$select string_agg(right(session_id::text,2), ',' order by clock_in_at) from mon_sessions(%L,%L,'2026-03-25','2026-03-27')$q$, :WA, :E1), '02,03');
select t.denied('PASS limit 0 is refused', format('select * from mon_sessions(%L,%L,null,null,0,null)', :WA, :E1));
select t.denied('PASS limit 101 is refused', format('select * from mon_sessions(%L,%L,null,null,101,null)', :WA, :E1));
select t.denied('PASS a date range over 92 days is refused', format($q$select * from mon_sessions(%L,%L,'2026-01-01','2026-06-01')$q$, :WA, :E1));
select t.denied('PASS a timesheet range over 62 days is refused', format($q$select * from mon_timesheet(%L,%L,'2026-01-01','2026-03-31')$q$, :WA, :E1));
select t.denied('PASS a timesheet without a range is refused', format('select * from mon_timesheet(%L,%L,null,null)', :WA, :E1));
reset role;

\echo '== employee E1 (own records; peer E2 and the manager are other people)'
set role authenticated; select t.as_user('a4000000-0000-0000-0000-000000000001');
select t.rows('PASS E1 reads own 7 sessions in A', format('select * from mon_sessions(%L,%L)', :WA, :E1), 7);
select t.rows('PASS E1 reads own session in B', format('select * from mon_sessions(%L,%L)', :WB, :E1), 1);
select t.val('PASS E1 is told these are own records', format($q$select bool_and(is_own)::text from mon_sessions(%L,%L)$q$, :WA, :E1), 'true');
select t.denied('PASS E1 cannot read the peer E2 through A', format('select * from mon_sessions(%L,%L)', :WA, :E2));
select t.denied('PASS E1 cannot read the manager''s records through A', format('select * from mon_sessions(%L,%L)', :WA, :EM));
select t.denied('PASS E1 cannot read the peer''s session by id', format($q$select mon_session_detail(%L)$q$, :'S'||'09'));
select t.denied('PASS E1 cannot read the manager''s session by id', format($q$select mon_session_detail(%L)$q$, :'S'||'10'));
select t.denied('PASS E1 cannot read the peer''s timesheet', format($q$select * from mon_timesheet(%L,%L,'2026-03-24','2026-03-25')$q$, :WA, :E2));
select t.val('PASS E1 sees own break reason', format($q$select e->>'reason' from jsonb_array_elements(mon_session_detail(%L)->'events') e where e->>'type'='BREAK_START'$q$, :'S'||'02'), 'Doctor appointment');
select t.val('PASS E1 own detail is marked own', format($q$select mon_session_detail(%L)->>'is_own'$q$, :'S'||'02'), 'true');
select t.val('PASS E1 context: employee, not a manager', format('select is_manager::text from mon_workspace_context(%L)', :WA), 'false');
select t.rows('PASS E1 own timesheet matches', format($q$select * from mon_timesheet(%L,%L,'2026-03-24','2026-04-02')$q$, :WA, :E1), 8);
select t.rows('PASS direct table reads: own sessions only (7 in A + 1 in B)', 'select * from work_sessions', 8);
reset role;

\echo '== the same-workspace peer E2'
set role authenticated; select t.as_user('a4000000-0000-0000-0000-000000000002');
select t.rows('PASS E2 reads own session', format('select * from mon_sessions(%L,%L)', :WA, :E2), 1);
select t.denied('PASS E2 cannot read E1', format('select * from mon_sessions(%L,%L)', :WA, :E1));
select t.denied('PASS E2 cannot read E1''s session by id', format($q$select mon_session_detail(%L)$q$, :'S'||'01'));
select t.denied('PASS E2 cannot read the context of B (not a member)', format('select * from mon_workspace_context(%L)', :WB));
reset role;

\echo '== same-tenant outsider X (manager of B, not a member of A)'
set role authenticated; select t.as_user('a4000000-0000-0000-0000-00000000000d');
select t.rows('PASS X (manager of B) reads E1''s one session recorded in B', format('select * from mon_sessions(%L,%L)', :WB, :E1), 1);
select t.rows('PASS X reads M''s session recorded in B (M is an employee of B)', format('select * from mon_sessions(%L,%L)', :WB, :EM), 1);
select t.denied('PASS X cannot read E1''s sessions recorded in A', format('select * from mon_sessions(%L,%L)', :WA, :E1));
select t.denied('PASS X cannot read E1''s A session by id', format($q$select mon_session_detail(%L)$q$, :'S'||'01'));
select t.denied('PASS X cannot read M''s A session by id', format($q$select mon_session_detail(%L)$q$, :'S'||'10'));
select t.val('PASS X can read E1''s B session by id (the record belongs to B)', format($q$select (mon_session_detail(%L)->>'timezone')||'/'||(mon_session_detail(%L)->>'is_own')$q$, :'S'||'08', :'S'||'08'), 'UTC/false');
select t.denied('PASS X cannot read A''s context', format('select * from mon_workspace_context(%L)', :WA));
reset role;

\echo '== other tenant (O, manager of C)'
set role authenticated; select t.as_user('a4000000-0000-0000-0000-00000000000e');
select t.rows('PASS O reads own session in C', format('select * from mon_sessions(%L,%L)', :WC, :EO), 1);
select t.denied('PASS O cannot read A', format('select * from mon_sessions(%L,%L)', :WA, :E1));
select t.denied('PASS O cannot read B', format('select * from mon_sessions(%L,%L)', :WB, :E1));
select t.denied('PASS O cannot read an A session by id', format($q$select mon_session_detail(%L)$q$, :'S'||'01'));
reset role;

\echo '== revocation takes effect at once'
update workspace_members set role='employee' where workspace_id='24000000-0000-0000-0000-00000000000a' and employee_id='e4000000-0000-0000-0000-00000000000a';
set role authenticated; select t.as_user('a4000000-0000-0000-0000-00000000000a');
select t.denied('PASS a demoted manager can no longer read E1''s sessions', format('select * from mon_sessions(%L,%L)', :WA, :E1));
select t.denied('PASS ... or by id', format($q$select mon_session_detail(%L)$q$, :'S'||'01'));
select t.rows('PASS ... but still reads their own', format('select * from mon_sessions(%L,%L)', :WA, :EM), 1);
reset role;
update workspace_members set role='manager' where workspace_id='24000000-0000-0000-0000-00000000000a' and employee_id='e4000000-0000-0000-0000-00000000000a';
delete from workspace_members where workspace_id='24000000-0000-0000-0000-00000000000a' and employee_id='e4000000-0000-0000-0000-000000000001';
set role authenticated; select t.as_user('a4000000-0000-0000-0000-00000000000a');
select t.denied('PASS once E1 leaves A, the manager of A no longer reads E1''s A history', format('select * from mon_sessions(%L,%L)', :WA, :E1));
reset role;
set role authenticated; select t.as_user('a4000000-0000-0000-0000-000000000001');
select t.rows('PASS ... and E1 keeps access to their own records', format('select * from mon_sessions(%L,%L)', :WA, :E1), 7);
reset role;
\echo 'monitoring isolation: done'
