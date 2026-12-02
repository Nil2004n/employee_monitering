-- Access control for analysis_windows / analysis_findings. Two employees, A and B,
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

insert into tenants(id,name) values ('11000000-0000-0000-0000-000000000001','AT'), ('11000000-0000-0000-0000-000000000002','OTHER');
insert into workspaces(id,tenant_id,code,name) values
 ('21000000-0000-0000-0000-000000000001','11000000-0000-0000-0000-000000000001','ANALYSIS-WS','Shared'),
 ('21000000-0000-0000-0000-000000000002','11000000-0000-0000-0000-000000000002','OTHER-WS','Other');
insert into employees(id,tenant_id,auth_user_id) values
 ('e1000000-0000-0000-0000-00000000000a','11000000-0000-0000-0000-000000000001','a1111111-0000-0000-0000-000000000000'),
 ('e1000000-0000-0000-0000-00000000000b','11000000-0000-0000-0000-000000000001','b1111111-0000-0000-0000-000000000000');
insert into workspace_members select '21000000-0000-0000-0000-000000000001', id from employees where id::text like 'e1%';
insert into devices(id,tenant_id,employee_id) values
 ('d1000000-0000-0000-0000-00000000000a','11000000-0000-0000-0000-000000000001','e1000000-0000-0000-0000-00000000000a'),
 ('d1000000-0000-0000-0000-00000000000b','11000000-0000-0000-0000-000000000001','e1000000-0000-0000-0000-00000000000b');
insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at) values
 ('51000000-0000-0000-0000-00000000000a','11000000-0000-0000-0000-000000000001','21000000-0000-0000-0000-000000000001','e1000000-0000-0000-0000-00000000000a','d1000000-0000-0000-0000-00000000000a','2026-01-01 09:00Z'),
 ('51000000-0000-0000-0000-00000000000b','11000000-0000-0000-0000-000000000001','21000000-0000-0000-0000-000000000001','e1000000-0000-0000-0000-00000000000b','d1000000-0000-0000-0000-00000000000b','2026-01-01 09:00Z');

create or replace function t.upload(who text) returns void language plpgsql as $fn$
declare sfx text := '-0000-0000-0000-00000000000'||who;
begin
  for i in 1..2 loop  -- the second pass is an upload retry
    perform t.rows('PASS '||who||' upserts a window, pass '||i, format($q$insert into analysis_windows(id,session_id,tenant_id,workspace_id,employee_id,device_id,scope,window_start,window_end,analysis_version,partial,end_reason,measurements,coverage,updated_at) values (%L,%L,'11000000-0000-0000-0000-000000000001','21000000-0000-0000-0000-000000000001',%L,%L,'window','2026-01-01 09:00Z','2026-01-01 09:01Z','log-rules/1',false,'window complete','{"events":{"APP_CRASH":2}}','{"ratio":1}',now()) on conflict (id) do update set measurements=excluded.measurements, coverage=excluded.coverage, partial=excluded.partial, updated_at=excluded.updated_at$q$, '71000000'||sfx, '51000000'||sfx, 'e1000000'||sfx, 'd1000000'||sfx), 1);
    perform t.rows('PASS '||who||' upserts a finding, pass '||i, format($q$insert into analysis_findings(id,window_id,session_id,tenant_id,workspace_id,employee_id,rule_id,kind,dimension,severity,analysis_version,identifier,window_start,window_end,evidence_quality,evidence,coverage,explanation,limitations) values (%L,%L,%L,'11000000-0000-0000-0000-000000000001','21000000-0000-0000-0000-000000000001',%L,'LOG-CRASH-REPEAT','observation','device_efficiency','warning','log-rules/1','editor','2026-01-01 09:00Z','2026-01-01 09:01Z','sufficient','{"crashes":2}','{"ratio":1}','Repeated crashes were observed.','Shows crashes only.') on conflict (id) do update set evidence=excluded.evidence, explanation=excluded.explanation$q$, '81000000'||sfx, '71000000'||sfx, '51000000'||sfx, 'e1000000'||sfx), 1);
  end loop;
end $fn$;
set role authenticated;
set request.jwt.sub = 'b1111111-0000-0000-0000-000000000000'; select t.upload('b');
set request.jwt.sub = 'a1111111-0000-0000-0000-000000000000'; select t.upload('a');

\echo '== reading'
select t.rows('PASS A sees exactly its own '||x, 'select * from '||x, 1) from unnest(array['analysis_windows','analysis_findings']) x;
reset role; set role anon;
select t.denied('PASS anonymous cannot read '||x, 'select * from '||x) from unnest(array['analysis_windows','analysis_findings']) x;
reset role; set role authenticated; set request.jwt.sub = 'a1111111-0000-0000-0000-000000000000';

\echo '== A against B'
select t.rows('PASS A cannot update B window', $q$update analysis_windows set measurements='{}' where id='71000000-0000-0000-0000-00000000000b'$q$, 0);
select t.rows('PASS A cannot update B finding', $q$update analysis_findings set explanation='x' where id='81000000-0000-0000-0000-00000000000b'$q$, 0);
select t.denied('PASS A cannot delete from '||x, 'delete from '||x) from unnest(array['analysis_windows','analysis_findings']) x;
select t.denied('PASS A cannot add a window to B''s session', $q$insert into analysis_windows(id,session_id,tenant_id,workspace_id,employee_id,device_id,scope,window_start,window_end,analysis_version) values (gen_random_uuid(),'51000000-0000-0000-0000-00000000000b','11000000-0000-0000-0000-000000000001','21000000-0000-0000-0000-000000000001','e1000000-0000-0000-0000-00000000000a','d1000000-0000-0000-0000-00000000000a','window','2026-01-01','2026-01-01','v')$q$);
select t.denied('PASS A cannot write a window as B', $q$insert into analysis_windows(id,session_id,tenant_id,workspace_id,employee_id,device_id,scope,window_start,window_end,analysis_version) values (gen_random_uuid(),'51000000-0000-0000-0000-00000000000b','11000000-0000-0000-0000-000000000001','21000000-0000-0000-0000-000000000001','e1000000-0000-0000-0000-00000000000b','d1000000-0000-0000-0000-00000000000b','window','2026-01-01','2026-01-01','v')$q$);
select t.denied('PASS A cannot attach a finding to B''s window', $q$insert into analysis_findings(id,window_id,session_id,tenant_id,workspace_id,employee_id,rule_id,kind,dimension,severity,analysis_version,window_start,window_end,evidence_quality,explanation,limitations) values (gen_random_uuid(),'71000000-0000-0000-0000-00000000000b','51000000-0000-0000-0000-00000000000a','11000000-0000-0000-0000-000000000001','21000000-0000-0000-0000-000000000001','e1000000-0000-0000-0000-00000000000a','LOG-X','observation','work_pattern','info','v','2026-01-01','2026-01-01','limited','e','l')$q$);
select t.denied('PASS A cannot take over B''s window id by upsert', $q$insert into analysis_windows(id,session_id,tenant_id,workspace_id,employee_id,device_id,scope,window_start,window_end,analysis_version) values ('71000000-0000-0000-0000-00000000000b','51000000-0000-0000-0000-00000000000a','11000000-0000-0000-0000-000000000001','21000000-0000-0000-0000-000000000001','e1000000-0000-0000-0000-00000000000a','d1000000-0000-0000-0000-00000000000a','window','2026-01-01','2026-01-01','v') on conflict (id) do update set session_id=excluded.session_id$q$);

\echo '== forged bindings on A''s own session'
select t.denied('PASS wrong tenant', $q$insert into analysis_windows(id,session_id,tenant_id,workspace_id,employee_id,device_id,scope,window_start,window_end,analysis_version) values (gen_random_uuid(),'51000000-0000-0000-0000-00000000000a','11000000-0000-0000-0000-000000000002','21000000-0000-0000-0000-000000000001','e1000000-0000-0000-0000-00000000000a','d1000000-0000-0000-0000-00000000000a','window','2026-01-01','2026-01-01','v')$q$);
select t.denied('PASS wrong workspace', $q$insert into analysis_windows(id,session_id,tenant_id,workspace_id,employee_id,device_id,scope,window_start,window_end,analysis_version) values (gen_random_uuid(),'51000000-0000-0000-0000-00000000000a','11000000-0000-0000-0000-000000000001','21000000-0000-0000-0000-000000000002','e1000000-0000-0000-0000-00000000000a','d1000000-0000-0000-0000-00000000000a','window','2026-01-01','2026-01-01','v')$q$);
select t.denied('PASS another employee''s device', $q$insert into analysis_windows(id,session_id,tenant_id,workspace_id,employee_id,device_id,scope,window_start,window_end,analysis_version) values (gen_random_uuid(),'51000000-0000-0000-0000-00000000000a','11000000-0000-0000-0000-000000000001','21000000-0000-0000-0000-000000000001','e1000000-0000-0000-0000-00000000000a','d1000000-0000-0000-0000-00000000000b','window','2026-01-01','2026-01-01','v')$q$);
select t.denied('PASS cannot move an own window to B''s session', $q$update analysis_windows set session_id='51000000-0000-0000-0000-00000000000b' where id='71000000-0000-0000-0000-00000000000a'$q$);
select t.denied('PASS cannot rebind a window to another employee', $q$update analysis_windows set employee_id='e1000000-0000-0000-0000-00000000000b' where id='71000000-0000-0000-0000-00000000000a'$q$);
select t.denied('PASS cannot move an own finding to B''s window', $q$update analysis_findings set window_id='71000000-0000-0000-0000-00000000000b' where id='81000000-0000-0000-0000-00000000000a'$q$);

\echo '== bounded content'
select t.denied('PASS an oversized explanation is refused', format($q$insert into analysis_findings(id,window_id,session_id,tenant_id,workspace_id,employee_id,rule_id,kind,dimension,severity,analysis_version,window_start,window_end,evidence_quality,explanation,limitations) values (gen_random_uuid(),'71000000-0000-0000-0000-00000000000a','51000000-0000-0000-0000-00000000000a','11000000-0000-0000-0000-000000000001','21000000-0000-0000-0000-000000000001','e1000000-0000-0000-0000-00000000000a','LOG-X','observation','work_pattern','info','v','2026-01-01','2026-01-01','limited',%L,'l')$q$, repeat('x', 1001)));
select t.denied('PASS an unknown kind is refused', $q$update analysis_findings set kind='score' where id='81000000-0000-0000-0000-00000000000a'$q$);
select t.denied('PASS a rule id must look like a rule id', $q$update analysis_findings set rule_id='PRODUCTIVITY' where id='81000000-0000-0000-0000-00000000000a'$q$);

\echo '== self-reported by design (not tamper-proof)'
begin;
select t.rows('EDIT A may rewrite its own window', $q$update analysis_windows set measurements='{"events":{}}', partial=true where id='71000000-0000-0000-0000-00000000000a'$q$, 1);
select t.rows('EDIT A may rewrite its own finding', $q$update analysis_findings set severity='info', explanation='edited' where id='81000000-0000-0000-0000-00000000000a'$q$, 1);
rollback;

\echo '== privileges'
reset role;
do $$
declare p text;
begin
  foreach p in array array['DELETE','TRUNCATE','REFERENCES','TRIGGER'] loop
    if has_table_privilege('authenticated', 'analysis_windows', p) or has_table_privilege('authenticated', 'analysis_findings', p)
       or has_table_privilege('anon', 'analysis_windows', 'SELECT') then
      raise exception 'FAIL client holds %', p;
    end if;
  end loop;
  raise notice 'PASS clients hold no DELETE/TRUNCATE/REFERENCES/TRIGGER and anon holds nothing';
end $$;
