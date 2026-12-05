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

-- T1: WA (Owner O with monitoring; Admin A with monitoring NOT granted; Admin L with the legacy NULL flag; Collaborators C1 C2 C3 and C4 who never worked), WB (Owner X; C1 is a Collaborator there too). T2: WC (Z).
insert into tenants(id,name) values ('1d000000-0000-0000-0000-000000000001','T1'),('1d000000-0000-0000-0000-000000000002','T2');
insert into workspaces(id,tenant_id,code,name) values ('2d000000-0000-0000-0000-00000000000a','1d000000-0000-0000-0000-000000000001','LA','A'),('2d000000-0000-0000-0000-00000000000b','1d000000-0000-0000-0000-000000000001','LB','B'),('2d000000-0000-0000-0000-00000000000c','1d000000-0000-0000-0000-000000000002','LC','C');
insert into employees(id,tenant_id,auth_user_id,email) select ('ed000000-0000-0000-0000-0000000000'||n)::uuid, case when n='0e' then '1d000000-0000-0000-0000-000000000002' else '1d000000-0000-0000-0000-000000000001' end::uuid, ('ad000000-0000-0000-0000-0000000000'||n)::uuid, e
  from (values ('0a','o@lv.test'),('0b','a@lv.test'),('0c','l@lv.test'),('01','c1@lv.test'),('02','c2@lv.test'),('03','c3@lv.test'),('04','c4@lv.test'),('0d','x@lv.test'),('0e','z@lv.test')) v(n,e);
insert into workspace_members(workspace_id,employee_id,role,monitoring_access) values
 ('2d000000-0000-0000-0000-00000000000a','ed000000-0000-0000-0000-00000000000a','owner',true),('2d000000-0000-0000-0000-00000000000a','ed000000-0000-0000-0000-00000000000b','manager',false),('2d000000-0000-0000-0000-00000000000a','ed000000-0000-0000-0000-00000000000c','manager',null),
 ('2d000000-0000-0000-0000-00000000000a','ed000000-0000-0000-0000-000000000001','employee',null),('2d000000-0000-0000-0000-00000000000a','ed000000-0000-0000-0000-000000000002','employee',null),
 ('2d000000-0000-0000-0000-00000000000a','ed000000-0000-0000-0000-000000000003','employee',null),('2d000000-0000-0000-0000-00000000000a','ed000000-0000-0000-0000-000000000004','employee',null),
 ('2d000000-0000-0000-0000-00000000000b','ed000000-0000-0000-0000-00000000000d','owner',true),('2d000000-0000-0000-0000-00000000000b','ed000000-0000-0000-0000-000000000001','employee',null),('2d000000-0000-0000-0000-00000000000c','ed000000-0000-0000-0000-00000000000e','owner',true);
insert into devices(id,tenant_id,employee_id,hostname,os) select ('dd000000-0000-0000-0000-0000000000'||n)::uuid, '1d000000-0000-0000-0000-000000000001', ('ed000000-0000-0000-0000-0000000000'||n)::uuid, 'synthetic-'||n, 'Linux' from (values ('01'),('02'),('03'),('04'),('0c')) v(n);
create function t.sess(n text, emp text, ws text, cin timestamptz, cout timestamptz, created timestamptz) returns void language sql as $$
  insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at,clock_out_at,created_at)
  values (('6d000000-0000-0000-0000-0000000000'||n)::uuid, '1d000000-0000-0000-0000-000000000001', ('2d000000-0000-0000-0000-00000000000'||ws)::uuid, ('ed000000-0000-0000-0000-0000000000'||emp)::uuid, ('dd000000-0000-0000-0000-0000000000'||emp)::uuid, cin, cout, created) $$;
create function t.ev(n text, typ text, at timestamptz, created timestamptz, reason text default null) returns void language sql as $$
  insert into session_events(id,session_id,type,reason,at,created_at) values (gen_random_uuid(), ('6d000000-0000-0000-0000-0000000000'||n)::uuid, typ, reason, at, created) $$;
-- C1: OPEN, received live (started 2 min ago).  C2: ON BREAK with a private reason, received live.  C3: FINISHED, uploaded only after clock-out.  L: finished LIVE (row created before clock-out).
-- C1 also has an open session in WB (must not appear in A's board).  An old session of C4 (5 days) is outside the window.  A session of C2 older than 3 days must not matter.
select t.sess('01','01','a', now()-interval '2 minutes', null, now()-interval '2 minutes'); select t.ev('01','CLOCK_IN', now()-interval '2 minutes', now()-interval '2 minutes');
select t.sess('02','02','a', now()-interval '50 minutes', null, now()-interval '50 minutes'); select t.ev('02','CLOCK_IN', now()-interval '50 minutes', now()-interval '50 minutes'); select t.ev('02','BREAK_START', now()-interval '10 minutes', now()-interval '10 minutes', 'PRIVATE-BREAK-REASON');
select t.sess('03','03','a', now()-interval '5 hours', now()-interval '3 hours', now()-interval '2 hours 50 minutes'); select t.ev('03','CLOCK_IN', now()-interval '5 hours', now()-interval '2 hours 50 minutes'); select t.ev('03','CLOCK_OUT', now()-interval '3 hours', now()-interval '2 hours 50 minutes');
select t.sess('0c','0c','a', now()-interval '4 hours', now()-interval '1 hour', now()-interval '4 hours'); select t.ev('0c','CLOCK_IN', now()-interval '4 hours', now()-interval '4 hours'); select t.ev('0c','CLOCK_OUT', now()-interval '1 hour', now()-interval '59 minutes');
select t.sess('b1','01','b', now()-interval '1 minute', null, now()-interval '1 minute'); select t.ev('b1','CLOCK_IN', now()-interval '1 minute', now()-interval '1 minute');
select t.sess('04','04','a', now()-interval '5 days', now()-interval '5 days'+interval '1 hour', now()-interval '5 days'); select t.ev('04','CLOCK_IN', now()-interval '5 days', now()-interval '5 days');
\set WA '''2d000000-0000-0000-0000-00000000000a'''
\set WB '''2d000000-0000-0000-0000-00000000000b'''
\set WC '''2d000000-0000-0000-0000-00000000000c'''
\echo '== privileges'
select t.val('PASS anonymous may not execute the board', $q$select has_function_privilege('anon','public.mon_live_board(uuid)','EXECUTE')::text$q$, 'false');
select t.val('PASS the migration added no table (the board is one read-only function)', $q$select count(*)::text from information_schema.tables where table_schema='public' and table_name like '%live%'$q$, '0');
set role anon; select t.as_user(''); select t.denied('PASS anonymous cannot read it', format('select * from mon_live_board(%L)', :WA)); reset role;
\echo '== who may read it: Owner or Admin with monitoring access of THIS workspace'
set role authenticated; select t.as_user('ad000000-0000-0000-0000-00000000000a');
select t.val('PASS the Owner (monitoring granted) sees all 7 members', format('select count(*)::text from mon_live_board(%L)', :WA), '7');
select t.val('PASS ... the people are exactly this workspace''s members (owner and Admins first)', format($q$select string_agg(split_part(email,'@',1), ',' order by ord) from (select email, row_number() over () ord from mon_live_board(%L)) z$q$, :WA), 'o,a,l,c1,c2,c3,c4');
select t.val('PASS states: C1 working, C2 on_break, C3 finished, C4 and the Admin A no_recent_session (4 days old is outside the window), O no_recent_session', format($q$select string_agg(split_part(email,'@',1)||'='||state, ',' order by email) from mon_live_board(%L)$q$, :WA), 'a=no_recent_session,c1=working,c2=on_break,c3=finished,c4=no_recent_session,l=finished,o=no_recent_session');
select t.val('PASS C1''s open session shows no clock-out, is open, was received live, and carries the device time of its last event', format($q$select (is_open)::text||'/'||received_live::text||'/'||(state_since = last_event_at)::text||'/'||event_count from mon_live_board(%L) where email='c1@lv.test'$q$, :WA), 'true/true/true/1');
select t.val('PASS C3 (uploaded only after clock-out) is finished and NOT live; L (row created before clock-out) is finished and live', format($q$select string_agg(split_part(email,'@',1)||'='||received_live::text||'/'||is_open::text, ',' order by email) from mon_live_board(%L) where email in ('c3@lv.test','l@lv.test')$q$, :WA), 'c3=false/false,l=true/false');
select t.val('PASS a person with no recent session has no session fields', format($q$select (session_id is null and state_since is null and received_live is null and not is_open and event_count = 0)::text from mon_live_board(%L) where email='c4@lv.test'$q$, :WA), 'true');
select t.val('PASS log-analysis counts are present and zero where nothing was uploaded', format($q$select (sum(analysed_windows) + sum(finding_count))::text from mon_live_board(%L)$q$, :WA), '0');
select t.val('PASS the board never returns a break reason (nor any device or hostname)', format($q$select (string_agg(to_jsonb(b)::text, '') ~* 'PRIVATE-BREAK|synthetic-|reason|host')::text from mon_live_board(%L) b$q$, :WA), 'false');
select t.val('PASS another workspace''s session of C1 does not leak into A''s board (C1 is working from A''s own session only)', format($q$select count(*)::text from mon_live_board(%L) where email='c1@lv.test' and session_id='6d000000-0000-0000-0000-0000000000b1'$q$, :WA), '0');
select t.denied('PASS the Owner of A cannot read the board of B', format('select * from mon_live_board(%L)', :WB)); select t.denied('PASS ... or of the other organisation''s workspace', format('select * from mon_live_board(%L)', :WC));
reset role;
set role authenticated; select t.as_user('ad000000-0000-0000-0000-00000000000b');
select t.denied('PASS an Admin WITHOUT monitoring access cannot read it (administration is not monitoring)', format('select * from mon_live_board(%L)', :WA));
reset role;
set role authenticated; select t.as_user('ad000000-0000-0000-0000-00000000000c');
select t.val('PASS an Admin with the legacy flag (NULL) can, exactly as for sessions', format('select count(*)::text from mon_live_board(%L)', :WA), '7');
reset role;
set role authenticated; select t.as_user('ad000000-0000-0000-0000-000000000001');
select t.denied('PASS a Collaborator cannot read the board', format('select * from mon_live_board(%L)', :WA));
select t.denied('PASS ... not even in the workspace where they are only a Collaborator', format('select * from mon_live_board(%L)', :WB));
reset role;
set role authenticated; select t.as_user('ad000000-0000-0000-0000-00000000000d');
select t.denied('PASS the Owner of B has no access to A''s board', format('select * from mon_live_board(%L)', :WA)); select t.val('PASS ... and sees only B''s own members (C1 working there)', format($q$select string_agg(split_part(email,'@',1)||'='||state, ',' order by email) from mon_live_board(%L)$q$, :WB), 'c1=working,x=no_recent_session');
reset role;
set role authenticated; select t.as_user('ad000000-0000-0000-0000-00000000000e');
select t.denied('PASS another organisation''s Owner has no access', format('select * from mon_live_board(%L)', :WA));
reset role;
\echo '== the Owner decides; changes take effect at once'
set role authenticated; select t.as_user('ad000000-0000-0000-0000-00000000000a');
select t.rows('PASS the Owner withdraws their own monitoring access', format('select ws_set_monitoring(%L,%L,false)', :WA, 'ed000000-0000-0000-0000-00000000000a'), 1);
select t.denied('PASS ... and can no longer read the board', format('select * from mon_live_board(%L)', :WA));
select t.rows('PASS ... grants it again', format('select ws_set_monitoring(%L,%L,true)', :WA, 'ed000000-0000-0000-0000-00000000000a'), 1);
reset role;
delete from workspace_members where employee_id = 'ed000000-0000-0000-0000-000000000003' and workspace_id = '2d000000-0000-0000-0000-00000000000a';
set role authenticated; select t.as_user('ad000000-0000-0000-0000-00000000000a');
select t.val('PASS a member who left is gone from the board', format($q$select count(*)::text from mon_live_board(%L) where email='c3@lv.test'$q$, :WA), '0');
reset role;
\echo '== a long silence is not a stop'
update session_events set at = now() - interval '30 hours', created_at = now() - interval '30 hours' where session_id = '6d000000-0000-0000-0000-000000000001';
update work_sessions set clock_in_at = now() - interval '30 hours', created_at = now() - interval '30 hours' where id = '6d000000-0000-0000-0000-000000000001';
set role authenticated; select t.as_user('ad000000-0000-0000-0000-00000000000a');
select t.val('PASS C1''s last event is 30 hours old and still no clock-out: the board still says working (never finished, never offline), open', format($q$select state||'/'||is_open::text from mon_live_board(%L) where email='c1@lv.test'$q$, :WA), 'working/true');
reset role;
\echo 'live board isolation: done'
