-- SYNTHETIC local demo data only (example.test addresses). Never run against a Supabase project.
insert into tenants(id,name) values ('00000000-0000-4000-8000-0000000000a1','Acme Synthetic'), ('00000000-0000-4000-8000-0000000000a2','Other Synthetic Co');
insert into workspaces(id,tenant_id,code,name) values
 ('00000000-0000-4000-8000-0000000000b1','00000000-0000-4000-8000-0000000000a1','DESIGN-CLOCKIN','Design Team'),
 ('00000000-0000-4000-8000-0000000000b2','00000000-0000-4000-8000-0000000000a1','SUPPORT-CLOCKIN','Support Team'),
 ('00000000-0000-4000-8000-0000000000b3','00000000-0000-4000-8000-0000000000a2','OTHER-CLOCKIN','Other Co Workspace');
-- maya: owner teacher of Design, employee in Support. eli, ana: employees in Design. sam: owner teacher of Support only (same tenant, outsider to Design).
-- olive: manager at the other tenant. nina: signed-in account with no employee record.
insert into employees(id,tenant_id,auth_user_id,email) values
 ('00000000-0000-4000-8000-0000000000c1','00000000-0000-4000-8000-0000000000a1','00000000-0000-4000-8000-0000000000d1','maya@example.test'),
 ('00000000-0000-4000-8000-0000000000c2','00000000-0000-4000-8000-0000000000a1','00000000-0000-4000-8000-0000000000d2','eli@example.test'),
 ('00000000-0000-4000-8000-0000000000c3','00000000-0000-4000-8000-0000000000a1','00000000-0000-4000-8000-0000000000d3','ana@example.test'),
 ('00000000-0000-4000-8000-0000000000c4','00000000-0000-4000-8000-0000000000a1','00000000-0000-4000-8000-0000000000d4','sam@example.test'),
 ('00000000-0000-4000-8000-0000000000c5','00000000-0000-4000-8000-0000000000a2','00000000-0000-4000-8000-0000000000d5','olive@example.test'),
 ('00000000-0000-4000-8000-0000000000c6','00000000-0000-4000-8000-0000000000a1','00000000-0000-4000-8000-0000000000d7','newt@example.test');   -- newt: same tenant, in no workspace yet (joins with a class code)
insert into workspace_members(workspace_id,employee_id,role) values
 ('00000000-0000-4000-8000-0000000000b1','00000000-0000-4000-8000-0000000000c1','owner'),
 ('00000000-0000-4000-8000-0000000000b1','00000000-0000-4000-8000-0000000000c2','employee'),
 ('00000000-0000-4000-8000-0000000000b1','00000000-0000-4000-8000-0000000000c3','employee'),
 ('00000000-0000-4000-8000-0000000000b2','00000000-0000-4000-8000-0000000000c1','employee'),
 ('00000000-0000-4000-8000-0000000000b2','00000000-0000-4000-8000-0000000000c4','owner'),
 ('00000000-0000-4000-8000-0000000000b3','00000000-0000-4000-8000-0000000000c5','owner');
insert into announcements(id,workspace_id,author_employee_id,title,body,created_at) values
 ('00000000-0000-4000-8000-0000000000e1','00000000-0000-4000-8000-0000000000b1','00000000-0000-4000-8000-0000000000c1','Welcome to the Design Team','This is the workspace hub. Announcements from managers appear here.', now() - interval '2 days'),
 ('00000000-0000-4000-8000-0000000000e2','00000000-0000-4000-8000-0000000000b1','00000000-0000-4000-8000-0000000000c1','Sprint review on Friday','Bring your latest work. Notes: <b>plain text only</b> is shown.', now() - interval '1 day'),
 ('00000000-0000-4000-8000-0000000000e3','00000000-0000-4000-8000-0000000000b2','00000000-0000-4000-8000-0000000000c4','Support rota','Rota for next week is posted in the usual place.', now() - interval '3 hours'),
 ('00000000-0000-4000-8000-0000000000e4','00000000-0000-4000-8000-0000000000b3','00000000-0000-4000-8000-0000000000c5','Other Co private notice','This must never be visible to Acme Synthetic accounts.', now() - interval '1 hour');

-- ================= Phase 3b slice 1: SYNTHETIC sessions for the demo (fixed dates in March/April 2026; none of it is real) =================
-- Workspace timezones decide what a "day" is: Design = Europe/Berlin (DST began 2026-03-29), Support = America/New_York.
insert into workspace_settings(workspace_id,timezone) values
 ('00000000-0000-4000-8000-0000000000b1','Europe/Berlin'), ('00000000-0000-4000-8000-0000000000b2','America/New_York');
-- Ana also works in Support (an employee there); Eli stays Design-only.
insert into workspace_members(workspace_id,employee_id,role) values ('00000000-0000-4000-8000-0000000000b2','00000000-0000-4000-8000-0000000000c3','employee');
insert into devices(id,tenant_id,employee_id,hostname,os) values
 ('00000000-0000-4000-8000-0000000000f1','00000000-0000-4000-8000-0000000000a1','00000000-0000-4000-8000-0000000000c2','synthetic-eli-laptop','Linux (synthetic)'),
 ('00000000-0000-4000-8000-0000000000f2','00000000-0000-4000-8000-0000000000a1','00000000-0000-4000-8000-0000000000c3','synthetic-ana-desktop','Linux (synthetic)'),
 ('00000000-0000-4000-8000-0000000000f3','00000000-0000-4000-8000-0000000000a1','00000000-0000-4000-8000-0000000000c1','synthetic-maya-laptop','Linux (synthetic)'),
 ('00000000-0000-4000-8000-0000000000f4','00000000-0000-4000-8000-0000000000a1','00000000-0000-4000-8000-0000000000c4','synthetic-sam-laptop','Linux (synthetic)'),
 ('00000000-0000-4000-8000-0000000000f5','00000000-0000-4000-8000-0000000000a1','00000000-0000-4000-8000-0000000000c2','synthetic-eli-desktop','Linux (synthetic)'),
 ('00000000-0000-4000-8000-0000000000f6','00000000-0000-4000-8000-0000000000a1','00000000-0000-4000-8000-0000000000c3','synthetic-ana-laptop','Linux (synthetic)');
create function pg_temp.sess(n int, ws text, emp text, dev text, tin timestamptz, tout timestamptz, received timestamptz) returns void language sql as $$
  insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at,clock_out_at,created_at)
  values (('00000000-0000-4000-8000-0000000001'||lpad(n::text,2,'0'))::uuid, '00000000-0000-4000-8000-0000000000a1', ('00000000-0000-4000-8000-0000000000'||ws)::uuid,
          ('00000000-0000-4000-8000-0000000000'||emp)::uuid, ('00000000-0000-4000-8000-0000000000'||dev)::uuid, tin, tout, received) $$;
create function pg_temp.ev(n int, typ text, at timestamptz, reason text default null) returns void language sql as $$
  insert into session_events(id,session_id,type,reason,at,created_at) values (gen_random_uuid(), ('00000000-0000-4000-8000-0000000001'||lpad(n::text,2,'0'))::uuid, typ, reason, at, at + interval '20 minutes') $$;
-- Eli in Design (Berlin): 1 normal; 2 with a break; 3 across local midnight; 4 across the DST change; 5 unfinished; 6 known interruption; 7 interruption of unknown length
select pg_temp.sess(1,'b1','c2','f1','2026-03-24 08:00+00','2026-03-24 16:00+00','2026-03-24 16:05+00'); select pg_temp.ev(1,'CLOCK_IN','2026-03-24 08:00+00'); select pg_temp.ev(1,'CLOCK_OUT','2026-03-24 16:00+00');
select pg_temp.sess(2,'b1','c2','f1','2026-03-25 08:00+00','2026-03-25 16:05+00','2026-03-25 16:10+00'); select pg_temp.ev(2,'CLOCK_IN','2026-03-25 08:00+00');
select pg_temp.ev(2,'BREAK_START','2026-03-25 11:30+00','Lunch'); select pg_temp.ev(2,'RESUME','2026-03-25 12:15+00'); select pg_temp.ev(2,'CLOCK_OUT','2026-03-25 16:05+00');
select pg_temp.sess(3,'b1','c2','f1','2026-03-26 21:30+00','2026-03-27 00:15+00','2026-03-27 06:30+00'); select pg_temp.ev(3,'CLOCK_IN','2026-03-26 21:30+00'); select pg_temp.ev(3,'CLOCK_OUT','2026-03-27 00:15+00');
select pg_temp.sess(4,'b1','c2','f1','2026-03-28 23:30+00','2026-03-29 03:30+00','2026-03-29 03:35+00'); select pg_temp.ev(4,'CLOCK_IN','2026-03-28 23:30+00'); select pg_temp.ev(4,'CLOCK_OUT','2026-03-29 03:30+00');
select pg_temp.sess(5,'b1','c2','f1','2026-03-30 07:00+00',null,'2026-03-30 07:02+00'); select pg_temp.ev(5,'CLOCK_IN','2026-03-30 07:00+00');
select pg_temp.sess(6,'b1','c2','f1','2026-03-31 07:00+00','2026-03-31 15:00+00','2026-03-31 15:04+00'); select pg_temp.ev(6,'CLOCK_IN','2026-03-31 07:00+00');
select pg_temp.ev(6,'RECOVERY_ACK','2026-03-31 11:00+00','collection interrupted after 2026-03-31T10:00:00Z; the gap was not recorded'); select pg_temp.ev(6,'CLOCK_OUT','2026-03-31 15:00+00');
select pg_temp.sess(7,'b1','c2','f1','2026-04-01 07:00+00','2026-04-01 15:00+00','2026-04-01 15:03+00'); select pg_temp.ev(7,'CLOCK_IN','2026-04-01 07:00+00');
select pg_temp.ev(7,'RECOVERY_ACK','2026-04-01 09:00+00','collection interrupted after an unknown time; the gap was not recorded'); select pg_temp.ev(7,'CLOCK_OUT','2026-04-01 15:00+00');
-- Ana: Design (a normal and a half day), and Support (New York). Maya: her own Design and Support sessions. Sam (Support manager): one session.
select pg_temp.sess(8,'b1','c3','f2','2026-03-24 08:30+00','2026-03-24 16:30+00','2026-03-24 16:40+00'); select pg_temp.ev(8,'CLOCK_IN','2026-03-24 08:30+00'); select pg_temp.ev(8,'CLOCK_OUT','2026-03-24 16:30+00');
select pg_temp.sess(9,'b1','c3','f2','2026-03-25 08:00+00','2026-03-25 12:00+00','2026-03-25 12:05+00'); select pg_temp.ev(9,'CLOCK_IN','2026-03-25 08:00+00'); select pg_temp.ev(9,'CLOCK_OUT','2026-03-25 12:00+00');
select pg_temp.sess(10,'b2','c3','f6','2026-03-24 13:00+00','2026-03-24 17:00+00','2026-03-24 17:05+00'); select pg_temp.ev(10,'CLOCK_IN','2026-03-24 13:00+00'); select pg_temp.ev(10,'CLOCK_OUT','2026-03-24 17:00+00');
select pg_temp.sess(11,'b1','c1','f3','2026-03-24 08:00+00','2026-03-24 12:30+00','2026-03-24 12:35+00'); select pg_temp.ev(11,'CLOCK_IN','2026-03-24 08:00+00'); select pg_temp.ev(11,'CLOCK_OUT','2026-03-24 12:30+00');
select pg_temp.sess(12,'b2','c1','f3','2026-03-25 13:00+00','2026-03-25 21:00+00','2026-03-25 21:05+00'); select pg_temp.ev(12,'CLOCK_IN','2026-03-25 13:00+00'); select pg_temp.ev(12,'CLOCK_OUT','2026-03-25 21:00+00');
select pg_temp.sess(13,'b2','c4','f4','2026-03-25 13:30+00','2026-03-25 21:30+00','2026-03-25 21:40+00'); select pg_temp.ev(13,'CLOCK_IN','2026-03-25 13:30+00'); select pg_temp.ev(13,'CLOCK_OUT','2026-03-25 21:30+00');
-- Device telemetry (CPU %): session 1 sampled every minute for its first 30 minutes; session 6 sparse (40 minutes before the gap, 20 after); session 8 fully sampled
insert into telemetry_samples(session_id,at,cpu_pct) select '00000000-0000-4000-8000-000000000101', timestamptz '2026-03-24 08:00+00' + (i||' minutes')::interval, 10 + (i % 7) from generate_series(0,29) i;
insert into telemetry_samples(session_id,at,cpu_pct) select '00000000-0000-4000-8000-000000000106', timestamptz '2026-03-31 07:00+00' + (i||' minutes')::interval, 20 from generate_series(0,39) i;
insert into telemetry_samples(session_id,at,cpu_pct) select '00000000-0000-4000-8000-000000000106', timestamptz '2026-03-31 12:00+00' + (i||' minutes')::interval, 20 from generate_series(0,19) i;
insert into telemetry_samples(session_id,at,cpu_pct) select '00000000-0000-4000-8000-000000000108', timestamptz '2026-03-24 08:30+00' + (i||' minutes')::interval, 15 from generate_series(0,479) i;

-- Increment B/C: a session across the Sunday-to-Monday WEEK boundary during daylight saving (Berlin CEST: 22:00 Sun to 01:00 Mon), on a second device
select pg_temp.sess(14,'b1','c2','f5','2026-03-29 20:00+00','2026-03-29 23:00+00','2026-03-29 23:05+00'); select pg_temp.ev(14,'CLOCK_IN','2026-03-29 20:00+00'); select pg_temp.ev(14,'CLOCK_OUT','2026-03-29 23:00+00');
-- Eli's break session (102): a CPU/RAM series with a 30-minute hole (09:15-09:44), unavailable CPU for 11 minutes (10:00-10:10) and a stale tail (no samples after 15:29)
insert into telemetry_samples(session_id,at,cpu_pct,mem_used_bytes,mem_total_bytes)
 select '00000000-0000-4000-8000-000000000102', ts, case when ts >= '2026-03-25 10:00+00' and ts < '2026-03-25 10:11+00' then null else 12 + 38 * abs(sin(extract(epoch from ts) / 1800.0)) end,
        3000000000 + (extract(minute from ts)::bigint * 20000000), 8589934592
 from generate_series(timestamptz '2026-03-25 08:00+00', timestamptz '2026-03-25 15:29+00', interval '1 minute') ts
 where not (ts >= '2026-03-25 09:15+00' and ts < '2026-03-25 09:45+00') and not (ts >= '2026-03-25 11:30+00' and ts < '2026-03-25 12:15+00');
insert into observations(id,session_id,at,kind,status,source,data,detail) values
 (gen_random_uuid(),'00000000-0000-4000-8000-000000000102','2026-03-25 08:05+00','gpu','UNSUPPORTED','none','{}','no supported GPU tool was found'),
 (gen_random_uuid(),'00000000-0000-4000-8000-000000000102','2026-03-25 08:06+00','location','OK','geoclue','{"latitude_deg":52.52,"longitude_deg":13.405,"accuracy_m":35,"permission":"granted"}',null),
 (gen_random_uuid(),'00000000-0000-4000-8000-000000000102','2026-03-25 08:10+00','network','OK','procfs','{"interfaces":[{"name":"eth0","rx_bytes_total":1048576,"tx_bytes_total":262144}],"established_tcp_by_process":[{"pid":77,"name":"private-browser","connections":6}]}',null),
 (gen_random_uuid(),'00000000-0000-4000-8000-000000000102','2026-03-25 13:10+00','network','FAILED','procfs','{}','interface counters could not be read'),
 (gen_random_uuid(),'00000000-0000-4000-8000-000000000102','2026-03-25 08:15+00','processes','OK','procfs','{"own_process_count":58,"top":[{"pid":101,"name":"synthetic-editor","cpu_pct_of_one_core":41.5,"rss_bytes":500000000},{"pid":102,"name":"synthetic-browser","cpu_pct_of_one_core":18.0,"rss_bytes":900000000}]}',null),
 (gen_random_uuid(),'00000000-0000-4000-8000-000000000102','2026-03-25 12:45+00','processes','OK','procfs','{"own_process_count":55,"top":[{"pid":101,"name":"synthetic-editor","cpu_pct_of_one_core":22.0,"rss_bytes":480000000}]}',null),
 (gen_random_uuid(),'00000000-0000-4000-8000-000000000102','2026-03-25 14:30+00','processes','OK','procfs','{"own_process_count":53,"top":[{"pid":101,"name":"synthetic-editor","cpu_pct_of_one_core":30.0,"rss_bytes":490000000}]}',null);

-- ================= Increments D, E, F: screenshots (synthetic images), log findings, app/domain activity and ratings =================
-- Screenshots of Eli's session 1 (101): six attributed, plus two with a missing or different workspace binding (shown to nobody, counted as excluded).
-- Ana's Design session (108): two; Ana's Support session (110): one (a Design manager must not reach it).
create function pg_temp.shot(n int, sess int, emp text, auth text, ws text, at timestamptz) returns void language sql as $$
  insert into screenshots(id,session_id,at,object_path,width_px,height_px,bytes,upload_state,tenant_id,workspace_id,employee_id,device_id,mime_type,sha256)
  values (('00000000-0000-4000-8000-0000000002'||lpad(n::text,2,'0'))::uuid, ('00000000-0000-4000-8000-0000000001'||lpad(sess::text,2,'0'))::uuid, at,
    '00000000-0000-4000-8000-0000000000'||auth||'/00000000-0000-4000-8000-0000000001'||lpad(sess::text,2,'0')||'/00000000-0000-4000-8000-0000000002'||lpad(n::text,2,'0')||'.png', 320, 180, 4000+n, 'done',
    '00000000-0000-4000-8000-0000000000a1', case when ws is null then null else ('00000000-0000-4000-8000-0000000000'||ws)::uuid end, ('00000000-0000-4000-8000-0000000000'||emp)::uuid,
    '00000000-0000-4000-8000-0000000000f1', 'image/png', 'synthetic') $$;
select pg_temp.shot(1,1,'c2','d2','b1','2026-03-24 08:05+00'); select pg_temp.shot(2,1,'c2','d2','b1','2026-03-24 08:10+00'); select pg_temp.shot(3,1,'c2','d2','b1','2026-03-24 08:15+00');
select pg_temp.shot(4,1,'c2','d2','b1','2026-03-24 08:20+00'); select pg_temp.shot(5,1,'c2','d2','b1','2026-03-24 08:25+00'); select pg_temp.shot(6,1,'c2','d2','b1','2026-03-24 08:30+00');
select pg_temp.shot(7,1,'c2','d2',null,'2026-03-24 08:35+00'); select pg_temp.shot(8,1,'c2','d2','b2','2026-03-24 08:40+00');
select pg_temp.shot(9,8,'c3','d3','b1','2026-03-24 08:45+00'); select pg_temp.shot(10,8,'c3','d3','b1','2026-03-24 08:50+00'); select pg_temp.shot(11,10,'c3','d3','b2','2026-03-24 13:10+00');
insert into storage.buckets(id,name,public) values ('evidence','evidence',false) on conflict do nothing;
insert into storage.objects(bucket_id,name,size) select 'evidence', object_path, bytes from screenshots;
-- Log findings. Eli's sparse session (106): coverage incomplete, a crash pattern, a coincidence-worded interpretation, and "output not available". Eli's break session (102): windows but no findings.
create function pg_temp.aw(n int, sess int, st timestamptz, ratio numeric, complete boolean, src_state text) returns void language sql as $$
  insert into analysis_windows(id,session_id,tenant_id,workspace_id,employee_id,device_id,scope,window_start,window_end,analysis_version,partial,measurements,coverage)
  values (('00000000-0000-4000-8000-0000000003'||lpad(n::text,2,'0'))::uuid, ('00000000-0000-4000-8000-0000000001'||lpad(sess::text,2,'0'))::uuid, '00000000-0000-4000-8000-0000000000a1', '00000000-0000-4000-8000-0000000000b1',
    '00000000-0000-4000-8000-0000000000c2','00000000-0000-4000-8000-0000000000f1','window', st, st + interval '60 seconds','log-rules/1', false, '{}',
    jsonb_build_object('window_ms',60000,'observed_ms',(60000*ratio)::int,'ratio',ratio,'complete',complete,'sources',jsonb_build_object('user-journal',jsonb_build_object('state',src_state,'observed_ms',(60000*ratio)::int)))) $$;
select pg_temp.aw(1,6,'2026-03-31 07:10+00',0.95,true,'AVAILABLE'); select pg_temp.aw(2,6,'2026-03-31 07:11+00',0.42,false,'UNAVAILABLE'); select pg_temp.aw(3,6,'2026-03-31 12:05+00',0.9,true,'AVAILABLE');
select pg_temp.aw(4,2,'2026-03-25 08:10+00',0.97,true,'AVAILABLE'); select pg_temp.aw(5,2,'2026-03-25 08:11+00',0.98,true,'AVAILABLE');
create function pg_temp.fd(n int, win int, rule text, kind text, dim text, sev text, q text, ident text, evid jsonb, expl text, lim text) returns void language sql as $$
  insert into analysis_findings(id,window_id,session_id,tenant_id,workspace_id,employee_id,rule_id,kind,dimension,severity,analysis_version,identifier,window_start,window_end,evidence_quality,evidence,coverage,explanation,limitations)
  select ('00000000-0000-4000-8000-0000000004'||lpad(n::text,2,'0'))::uuid, w.id, w.session_id, w.tenant_id, w.workspace_id, w.employee_id, rule, kind, dim, sev, 'log-rules/1', ident, w.window_start, w.window_end, q, evid, w.coverage, expl, lim
  from analysis_windows w where w.id = ('00000000-0000-4000-8000-0000000003'||lpad(win::text,2,'0'))::uuid $$;
select pg_temp.fd(1,1,'LOG-APP-ERROR-BURST','observation','device_efficiency','warning','sufficient','firefox','{"errors":7,"restarts":2}','Firefox logged 7 errors and 2 restarts in this minute (counted from the journal).','Counts come from the user journal on this device; they say nothing about the work being done.');
select pg_temp.fd(2,1,'LOG-PRESSURE-WITH-ERRORS','interpretation','device_efficiency','notice','limited',null,'{"high_mem_samples":5,"errors":7}','High memory use and application errors coincided in this minute; this is a coincidence, not a cause.','Limited evidence: five samples; no claim about cause.');
select pg_temp.fd(3,2,'LOG-COVERAGE-INCOMPLETE','observation','monitoring_quality','info','insufficient',null,'{"observed_ms":25200,"window_ms":60000}','Only 42% of this minute was observed; the user journal was unavailable.','Findings for this minute rest on incomplete input.');
select pg_temp.fd(4,2,'LOG-OUTPUT-NOT-AVAILABLE','interpretation','output','info','insufficient',null,'{}','Logs cannot show what was delivered; no task-efficiency finding is made.','Reviewed submissions, not device logs, establish output.');
-- App and domain activity: Ana's 4-hour Design session (108) is fully observed (240 windows); Eli's session 1 (101) is observed for 30 minutes only.
create function pg_temp.act(sess int, emp text, dev text, st timestamptz) returns void language sql as $$
  insert into activity_windows(id,session_id,tenant_id,workspace_id,employee_id,device_id,window_start,window_end,partial,idle_enabled,apps_enabled,below_threshold_ms,idle_ms,unknown_ms,unobserved_ms,app_unknown_ms,fully_observed_ms,app_ms,domains_enabled,browser_domain_unavailable_ms,domain_ms,browser_apps,source,source_state,app_source,app_source_state,idle_threshold_ms,sample_ms,activity_version)
  values (gen_random_uuid(), ('00000000-0000-4000-8000-0000000001'||lpad(sess::text,2,'0'))::uuid, '00000000-0000-4000-8000-0000000000a1', '00000000-0000-4000-8000-0000000000b1', ('00000000-0000-4000-8000-0000000000'||emp)::uuid,
    ('00000000-0000-4000-8000-0000000000'||dev)::uuid, st, st + interval '60 seconds', false, true, true, 55000, 5000, 0, 0, 0, 60000,
    '{"notepad":{"below_threshold_ms":30000,"idle_ms":0,"unclassified_ms":0},"firefox":{"below_threshold_ms":15000,"idle_ms":0,"unclassified_ms":0},"OTHER":{"below_threshold_ms":10000,"idle_ms":5000,"unclassified_ms":0}}',
    true, 3000, '{"example.org":{"below_threshold_ms":12000,"idle_ms":0,"unclassified_ms":0}}', '["firefox"]', 'xprintidle','ok','xprop (_NET_ACTIVE_WINDOW, WM_CLASS)','ok', 300000, 2000, 'activity/3') $$;
select pg_temp.act(9,'c3','f2', timestamptz '2026-03-25 08:00+00' + (i||' minutes')::interval) from generate_series(0,239) i;
select pg_temp.act(1,'c2','f1', timestamptz '2026-03-24 08:00+00' + (i||' minutes')::interval) from generate_series(0,29) i;
-- Ratings (activity-rating/1, synthetic local policy): Ana's session is rated; Eli's session 1 is INSUFFICIENT (observed 30 minutes of 8 hours); Eli's break session has none.
insert into activity_ratings(id,session_id,tenant_id,workspace_id,employee_id,device_id,formula_version,policy_version,policy_source,role,status,rating,reason,productive_ms,neutral_ms,unproductive_ms,uncategorized_ms,idle_ms,uncovered_ms,eligible_running_ms,observed_ms,observation_coverage,policy_coverage,min_observation_coverage,min_policy_coverage,computed_at) values
 (gen_random_uuid(),'00000000-0000-4000-8000-000000000109','00000000-0000-4000-8000-0000000000a1','00000000-0000-4000-8000-0000000000b1','00000000-0000-4000-8000-0000000000c3','00000000-0000-4000-8000-0000000000f2','activity-rating/1','demo-policy-1','synthetic-local','employee','rated',66.667,null,7200000,3600000,0,2400000,1200000,0,14400000,14400000,1.0,0.8182,0.8,0.8,'2026-03-25 12:01+00'),
 (gen_random_uuid(),'00000000-0000-4000-8000-000000000101','00000000-0000-4000-8000-0000000000a1','00000000-0000-4000-8000-0000000000b1','00000000-0000-4000-8000-0000000000c2','00000000-0000-4000-8000-0000000000f1','activity-rating/1','demo-policy-1','synthetic-local','employee','insufficient',null,'less than 80% of eligible running time was observed with both signals',900000,450000,0,300000,150000,27000000,28800000,1800000,0.0625,0.8182,0.8,0.8,'2026-03-24 16:01+00');

-- ================= Phase 3c: tasks, submissions and private reviews (inserted directly as the table owner, in states the functions could reach) =================
create function pg_temp.task(n int, ws text, assignee text, author text, title text, instr text, deadline timestamptz, st text, revs int, created timestamptz) returns void language sql as $$
  insert into tasks(id,workspace_id,assignee_employee_id,created_by_employee_id,title,instructions,deadline,state,revision_count,created_at)
  values (('00000000-0000-4000-8000-0000000007'||lpad(n::text,2,'0'))::uuid, ('00000000-0000-4000-8000-0000000000'||ws)::uuid, ('00000000-0000-4000-8000-0000000000'||assignee)::uuid,
          ('00000000-0000-4000-8000-0000000000'||author)::uuid, title, instr, deadline, st, revs, created) $$;
create function pg_temp.sub(n int, task int, rev int, note text, links jsonb, sess int, at timestamptz) returns void language sql as $$
  insert into task_submissions(id,task_id,revision,note,links,session_id,submitted_at) values (('00000000-0000-4000-8000-0000000008'||lpad(n::text,2,'0'))::uuid, ('00000000-0000-4000-8000-0000000007'||lpad(task::text,2,'0'))::uuid, rev, note, links,
    case when sess is null then null else ('00000000-0000-4000-8000-0000000001'||lpad(sess::text,2,'0'))::uuid end, at) $$;
create function pg_temp.rev(n int, sub int, decision text, feedback text, reviewer text, at timestamptz) returns void language sql as $$
  insert into task_reviews(id,submission_id,decision,feedback,reviewer_employee_id,reviewed_at) values (('00000000-0000-4000-8000-0000000009'||lpad(n::text,2,'0'))::uuid, ('00000000-0000-4000-8000-0000000008'||lpad(sub::text,2,'0'))::uuid, decision, feedback, ('00000000-0000-4000-8000-0000000000'||reviewer)::uuid, at) $$;
-- T1 (Eli): the full loop already on record: revision 1 -> changes requested -> revision 2 -> accepted
select pg_temp.task(1,'b1','c2','c1','Design review checklist','Go through the design checklist and send your notes. Plain text only: <b>markup is shown as text</b>.','2026-03-27 16:00+00','accepted',2,'2026-03-23 09:00+00');
select pg_temp.sub(1,1,1,'First pass: layout and colour only.','["https://example.org/checklist-v1"]',1,'2026-03-24 15:30+00');
select pg_temp.rev(1,1,'changes_requested','Please add the accessibility notes (contrast and focus order) before I can accept this.','c1','2026-03-25 09:15+00');
select pg_temp.sub(2,1,2,'Second pass with the accessibility notes added.','["https://example.org/checklist-v2","https://example.org/a11y-notes"]',null,'2026-03-26 11:00+00');
select pg_temp.rev(2,2,'accepted','Thanks, this covers everything.','c1','2026-03-26 14:20+00');
-- T2 (Eli): assigned, a deadline in the future; T5 (Eli): submitted, waiting for the manager
select pg_temp.task(2,'b1','c2','c1','Prepare the sprint demo','Prepare a five-minute demo of this sprint''s work. No telemetry, screenshots or session is required to complete this task.','2027-01-15 16:00+00','assigned',0,'2026-03-30 08:00+00');
select pg_temp.task(5,'b1','c2','c1','Handover notes','Write the handover notes for the next sprint.',null,'submitted',1,'2026-03-30 08:30+00');
select pg_temp.sub(3,5,1,'Notes are in the shared document.','["https://example.org/handover"]',null,'2026-03-31 10:00+00');
-- T3 (Ana): assigned and overdue; T4 (Ana): changes requested, waiting for her new revision
select pg_temp.task(3,'b1','c3','c1','Logo variants','Prepare three logo variants.','2026-03-20 16:00+00','assigned',0,'2026-03-16 09:00+00');
select pg_temp.task(4,'b1','c3','c1','Accessibility audit','Audit the sign-in page for accessibility.','2026-04-03 16:00+00','changes_requested',1,'2026-03-30 09:00+00');
select pg_temp.sub(4,4,1,'Audit done for the sign-in form only.','[]',null,'2026-03-31 09:00+00');
select pg_temp.rev(3,4,'changes_requested','Please include the keyboard walkthrough.','c1','2026-03-31 13:00+00');
-- T6 (Ana, in Support): created by Sam, Support's manager
select pg_temp.task(6,'b2','c3','c4','Rota draft','Draft next week''s rota.','2027-01-20 16:00+00','assigned',0,'2026-03-30 10:00+00');

-- ================= Phase 3d: portfolio (LOCAL DEMO ONLY: publishing is switched ON here; it is OFF by default in the migration) =================
update portfolio_settings set publishing_enabled = true;
insert into portfolio_entries(id,employee_id,workspace_id,task_id,display_name,title,contribution,summary,public_link,status,published_at) values
 ('00000000-0000-4000-8000-00000000a001','00000000-0000-4000-8000-0000000000c2','00000000-0000-4000-8000-0000000000b1','00000000-0000-4000-8000-000000000701','Eli (demo)','Design review checklist',
  'I reviewed the design checklist and added the accessibility notes.','A synthetic portfolio entry: the checklist review, revised once after feedback.','https://example.org/portfolio/design-checklist','published','2026-03-27 10:00+00'),
 ('00000000-0000-4000-8000-00000000a002','00000000-0000-4000-8000-0000000000c2','00000000-0000-4000-8000-0000000000b1',null,null,'Sprint demo idea (draft)','Planned the demo structure.','A draft that stays private until Eli publishes it.',null,'draft',null);

-- ================= Workspace administration (local demo): explicit Owners of the synthetic workspaces, and an explicit monitoring grant (monitoring is not an administration right) =================
update workspace_members set monitoring_access = true where role = 'owner';

-- Tasks seeded above were written straight into the table, so they get what task_create and the workflow would have given them: their assignee row, and the status that matches their state.
insert into task_assignees (task_id, employee_id) select id, assignee_employee_id from tasks on conflict do nothing;
update tasks set status = case state when 'assigned' then 'todo' when 'changes_requested' then 'in_progress' when 'submitted' then 'in_review' else 'completed' end;
