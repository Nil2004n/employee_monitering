-- Run with -v expect=allowed (without the revoke migration) or -v expect=denied (with it).
\set ON_ERROR_STOP 1
\set QUIET 1
create temp table result(role text, tbl text, can boolean);
insert into result
select r, c.relname, has_table_privilege(r, c.oid, 'TRUNCATE')
from pg_class c, unnest(array['anon','authenticated','service_role']) r
where c.relnamespace='public'::regnamespace and c.relkind='r';
-- a table created after the migrations, as a later migration would
create table public.zz_future(id int);
insert into result select r, 'zz_future', has_table_privilege(r, 'public.zz_future', 'TRUNCATE')
from unnest(array['anon','authenticated','service_role']) r;
select role, count(*) filter (where can) as tables_with_truncate, count(*) as tables from result group by role order by role;
select set_config('test.expect', :'expect', false) \g /dev/null
do $$
declare want boolean := current_setting('test.expect') = 'allowed';
begin
  -- Tables from the analysis and activity migrations revoke client privileges explicitly: never TRUNCATE.
  if exists (select 1 from result where role in ('anon','authenticated') and (tbl like 'analysis\_%' or tbl in ('activity_windows', 'activity_ratings', 'evidence_batches', 'announcements', 'workspace_settings', 'tasks', 'task_submissions', 'task_reviews', 'portfolio_entries', 'portfolio_settings', 'workspace_join_codes', 'workspace_invitations')) and can) then
    raise exception 'FAIL analysis tables grant TRUNCATE to a client'; end if;
  if exists (select 1 from result where role in ('anon','authenticated') and tbl not like 'analysis\_%' and tbl not in ('activity_windows', 'activity_ratings', 'evidence_batches', 'announcements', 'workspace_settings', 'tasks', 'task_submissions', 'task_reviews', 'portfolio_entries', 'portfolio_settings', 'workspace_join_codes', 'workspace_invitations') and can <> want) then
    raise exception 'FAIL client TRUNCATE not as expected (%)', current_setting('test.expect'); end if;
  if exists (select 1 from result where role='service_role' and not can) then
    raise exception 'FAIL service_role was changed'; end if;
end $$;
-- and in practice (rolled back)
begin; set local role authenticated;
do $$ begin
  truncate table public.telemetry_samples;
  if current_setting('test.expect') <> 'allowed' then raise exception 'FAIL truncate ran'; end if;
  raise notice 'authenticated CAN truncate telemetry_samples (row-level security does not apply)';
exception when insufficient_privilege then
  if current_setting('test.expect') = 'allowed' then raise exception 'FAIL expected allowed'; end if;
  raise notice 'authenticated truncate is refused';
end $$;
rollback;
drop table public.zz_future;
