-- Global search across the caller's workspaces: workspaces (name), tasks (title), people (name or email). APPLIED to the hosted project on 2026-12-23.
-- Needs 20261217 (task_assignees, workspace deleted_at) and 20261218 (profile display names).
-- It repeats the visibility rules of the lists it searches, so search can never show more than the pages do:
--   workspaces: the caller's own memberships, never a deleted workspace (archived ones are shown, read-only);
--   tasks: an Owner or Admin sees every task of the workspace, anyone else only tasks they are assigned to (the task_list rule);
--   people: an Owner or Admin sees every member, anyone else the Owner, the Admins and themselves (the hub_people rule).
-- The search text is matched literally (LIKE wildcards are escaped); at least 2 and at most 100 characters; at most p_limit rows per kind, 25 at most.

create or replace function public.search_all(p_query text, p_limit int default 10)
returns table (kind text, id uuid, workspace_id uuid, workspace_name text, title text, detail text)
language plpgsql stable security definer set search_path = '' as $$
declare q text := btrim(coalesce(p_query, '')); pat text;
begin
  if auth.uid() is null then raise exception 'sign in first' using errcode = '42501'; end if;
  if char_length(q) < 2 or char_length(q) > 100 then raise exception 'search text must be 2 to 100 characters' using errcode = '22023'; end if;
  if p_limit is null or p_limit < 1 or p_limit > 25 then raise exception 'limit must be between 1 and 25' using errcode = '22023'; end if;
  pat := '%' || replace(replace(replace(q, '\', '\\'), '%', '\%'), '_', '\_') || '%';
  return query
  with mine as (   -- the caller's live memberships (one row per workspace)
    select w.id as wid, w.name as wname, w.description as wdesc, w.archived_at, m.employee_id as me, m.role,
           m.role in ('owner', 'manager') as mgr
    from public.workspace_members m
    join public.employees e on e.id = m.employee_id
    join public.workspaces w on w.id = m.workspace_id
    where e.auth_user_id = auth.uid() and e.tenant_id = w.tenant_id and w.deleted_at is null)
  (select 'workspace'::text, x.wid, x.wid, x.wname, x.wname, case when x.archived_at is not null then 'archived' else x.role end
     from mine x where x.wname ilike pat escape '\' order by x.wname, x.wid limit p_limit)
  union all
  (select 'task'::text, t.id, x.wid, x.wname, t.title, t.status
     from mine x join public.tasks t on t.workspace_id = x.wid
     where t.title ilike pat escape '\'
       and (x.mgr or exists (select 1 from public.task_assignees a where a.task_id = t.id and a.employee_id = x.me))
     order by t.created_at desc, t.id limit p_limit)
  union all
  (select 'person'::text, pe.id, x.wid, x.wname, coalesce(pe.display_name, pe.email), pm.role
     from mine x
     join public.workspace_members pm on pm.workspace_id = x.wid
     join public.employees pe on pe.id = pm.employee_id
     join public.workspaces pw on pw.id = x.wid and pe.tenant_id = pw.tenant_id
     where (pe.email ilike pat escape '\' or pe.display_name ilike pat escape '\')
       and (x.mgr or pm.role in ('owner', 'manager') or pe.id = x.me)
     order by coalesce(pe.display_name, pe.email), pe.id, x.wid limit p_limit);
end $$;

revoke execute on function public.search_all(text, int) from public, anon, authenticated;
grant execute on function public.search_all(text, int) to authenticated;
