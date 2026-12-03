-- The agent's exact server interactions (SupabaseClient.listMemberships and the upload path), as the signed-in employee. Run before and
-- after the hub migration; the output must be IDENTICAL. Variables: uid (the employee's auth user id), forbidden_ws and forbidden_tenant (a
-- workspace the employee is NOT a member of, and its tenant, for the denied-write check).
set role authenticated;
select set_config('request.jwt.sub', :'uid', false) \g /dev/null
\echo employees (select id,tenant_id,email where auth_user_id = uid)
select id, tenant_id, email from employees where auth_user_id = :'uid'::uuid order by id;
\echo memberships with the embedded workspace (what the agent reads for clock-in)
select w.id, w.code, w.name, w.tenant_id from workspace_members m join workspaces w on w.id=m.workspace_id
 where m.employee_id in (select id from employees where auth_user_id=:'uid'::uuid) order by w.code;
\echo upload path: session then event, each upserted twice (retry)
insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at,clock_out_at) select 'f1000000-0000-0000-0000-000000000001', e.tenant_id, 'b1000000-0000-0000-0000-000000000001', e.id, 'e1000000-0000-0000-0000-000000000001','2026-01-01 09:00Z','2026-01-01 10:00Z' from employees e where e.auth_user_id=:'uid'::uuid
 on conflict (id) do update set clock_out_at=excluded.clock_out_at returning id;
insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at,clock_out_at) select 'f1000000-0000-0000-0000-000000000001', e.tenant_id, 'b1000000-0000-0000-0000-000000000001', e.id, 'e1000000-0000-0000-0000-000000000001','2026-01-01 09:00Z','2026-01-01 10:00Z' from employees e where e.auth_user_id=:'uid'::uuid
 on conflict (id) do update set clock_out_at=excluded.clock_out_at returning id;
insert into session_events(id,session_id,type,at) values ('f2000000-0000-0000-0000-000000000001','f1000000-0000-0000-0000-000000000001','CLOCK_IN','2026-01-01 09:00Z') on conflict (id) do update set type=excluded.type returning id;
\echo denied write: a session naming a workspace the employee is not a member of, with their own employee id (must be refused by the membership policy, 0 rows)
select set_config('compat.ws', :'forbidden_ws', false), set_config('compat.tenant', :'forbidden_tenant', false) \g /dev/null
do $$ declare n int; begin
  begin
    insert into work_sessions(id,tenant_id,workspace_id,employee_id,device_id,clock_in_at)
      select 'f1000000-0000-0000-0000-000000000009', current_setting('compat.tenant')::uuid, current_setting('compat.ws')::uuid, e.id,
             'e1000000-0000-0000-0000-000000000001', now()
      from employees e where e.auth_user_id = current_setting('request.jwt.sub')::uuid;   -- literal ids, so the policy (not row visibility) decides
    get diagnostics n = row_count;
    raise notice 'NOT REFUSED: % row(s) inserted', n;
  exception when insufficient_privilege then raise notice 'refused: %', sqlerrm; end;
end $$;
