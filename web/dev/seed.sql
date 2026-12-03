-- SYNTHETIC local demo data only (example.test addresses). Never run against a Supabase project.
insert into tenants(id,name) values ('00000000-0000-4000-8000-0000000000a1','Acme Synthetic'), ('00000000-0000-4000-8000-0000000000a2','Other Synthetic Co');
insert into workspaces(id,tenant_id,code,name) values
 ('00000000-0000-4000-8000-0000000000b1','00000000-0000-4000-8000-0000000000a1','DESIGN-CLOCKIN','Design Team'),
 ('00000000-0000-4000-8000-0000000000b2','00000000-0000-4000-8000-0000000000a1','SUPPORT-CLOCKIN','Support Team'),
 ('00000000-0000-4000-8000-0000000000b3','00000000-0000-4000-8000-0000000000a2','OTHER-CLOCKIN','Other Co Workspace');
-- maya: manager of Design, employee in Support. eli, ana: employees in Design. sam: Support only (same tenant, outsider to Design).
-- olive: manager at the other tenant. nina: signed-in account with no employee record.
insert into employees(id,tenant_id,auth_user_id,email) values
 ('00000000-0000-4000-8000-0000000000c1','00000000-0000-4000-8000-0000000000a1','00000000-0000-4000-8000-0000000000d1','maya@example.test'),
 ('00000000-0000-4000-8000-0000000000c2','00000000-0000-4000-8000-0000000000a1','00000000-0000-4000-8000-0000000000d2','eli@example.test'),
 ('00000000-0000-4000-8000-0000000000c3','00000000-0000-4000-8000-0000000000a1','00000000-0000-4000-8000-0000000000d3','ana@example.test'),
 ('00000000-0000-4000-8000-0000000000c4','00000000-0000-4000-8000-0000000000a1','00000000-0000-4000-8000-0000000000d4','sam@example.test'),
 ('00000000-0000-4000-8000-0000000000c5','00000000-0000-4000-8000-0000000000a2','00000000-0000-4000-8000-0000000000d5','olive@example.test');
insert into workspace_members(workspace_id,employee_id,role) values
 ('00000000-0000-4000-8000-0000000000b1','00000000-0000-4000-8000-0000000000c1','manager'),
 ('00000000-0000-4000-8000-0000000000b1','00000000-0000-4000-8000-0000000000c2','employee'),
 ('00000000-0000-4000-8000-0000000000b1','00000000-0000-4000-8000-0000000000c3','employee'),
 ('00000000-0000-4000-8000-0000000000b2','00000000-0000-4000-8000-0000000000c1','employee'),
 ('00000000-0000-4000-8000-0000000000b2','00000000-0000-4000-8000-0000000000c4','manager'),
 ('00000000-0000-4000-8000-0000000000b3','00000000-0000-4000-8000-0000000000c5','manager');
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
