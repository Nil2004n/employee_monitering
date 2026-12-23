-- In-app notifications. APPLIED to the hosted project on 2026-12-23. Needs 20261217 (task_events, task_assignees, workspace lifecycle).
-- A notification is written ONLY by the database triggers below (never by a client) and read only by its recipient. The recipient is a LOGIN (auth user), because one person can have
-- an employees row in several organisations. What each carries: ids and titles, the new status, the review decision. Never review feedback, task instructions, monitoring data,
-- the invitation token or an email address.
--   task assigned            -> the new assignee
--   task status changed      -> every assignee of the task (not the person who changed it)
--   submission reviewed      -> every assignee (the decision only); replaces the status notice that the same review caused
--   invitation received      -> the account whose email address was invited (if it already exists)
--   announcement posted      -> every other member of the workspace
-- The person who did it is never told about their own action. A deleted or archived workspace stays quiet (nothing is created there) and its old notifications are hidden.
-- Every notification is pruned 90 days after it was read, and a person keeps at most 500.

create table if not exists public.notifications (
  id uuid primary key default gen_random_uuid(),
  recipient uuid not null,                                   -- auth user id
  workspace_id uuid not null references public.workspaces(id),
  kind text not null check (kind in ('task_assigned', 'task_status', 'task_reviewed', 'invitation', 'announcement')),
  task_id uuid references public.tasks(id),
  payload jsonb not null default '{}'::jsonb,
  txid bigint not null default txid_current(),               -- the transaction that made it: lets one action's duplicate notices be folded (internal, never returned)
  created_at timestamptz not null default clock_timestamp(),
  read_at timestamptz,
  check (jsonb_typeof(payload) = 'object' and pg_column_size(payload) <= 2000)
);
create index if not exists notifications_recipient on public.notifications (recipient, created_at desc, id);
create index if not exists notifications_unread on public.notifications (recipient) where read_at is null;
create index if not exists notifications_read on public.notifications (recipient, read_at) where read_at is not null;
create index if not exists notifications_workspace on public.notifications (workspace_id);
create index if not exists notifications_task on public.notifications (task_id) where task_id is not null;
alter table public.notifications enable row level security;
revoke all on table public.notifications from anon, authenticated;

-- ---------------------------------------------------------------- the one place a notification is created
create or replace function public.notif_push(p_recipient uuid, p_actor uuid, p_workspace uuid, p_kind text, p_task uuid, p_payload jsonb) returns void
language plpgsql security definer set search_path = '' as $$
begin
  if p_recipient is null or p_recipient is not distinct from p_actor then return; end if;                       -- nobody is told about their own action
  if not exists (select 1 from public.workspaces w where w.id = p_workspace and w.deleted_at is null and w.archived_at is null) then return; end if;
  -- only people who are still members hear about workspace business (an invitation goes to someone who is not a member yet)
  if p_kind <> 'invitation' and not exists (select 1 from public.workspace_members m join public.employees e on e.id = m.employee_id join public.workspaces w on w.id = m.workspace_id
                                           where m.workspace_id = p_workspace and e.auth_user_id = p_recipient and e.tenant_id = w.tenant_id) then return; end if;
  insert into public.notifications (recipient, workspace_id, kind, task_id, payload) values (p_recipient, p_workspace, p_kind, p_task, p_payload);
  delete from public.notifications n where n.recipient = p_recipient and n.read_at is not null and n.read_at < now() - interval '90 days';
  delete from public.notifications n where n.recipient = p_recipient and n.id in (select o.id from public.notifications o where o.recipient = p_recipient order by o.created_at desc, o.id desc offset 500);
end $$;

-- ---------------------------------------------------------------- task events
create or replace function public.notif_from_task_event() returns trigger language plpgsql security definer set search_path = '' as $$
declare t record; actor uuid; r record; ttl text;
begin
  if new.kind not in ('assigned', 'status_changed', 'reviewed') then return null; end if;
  select tk.id, tk.title, tk.workspace_id into t from public.tasks tk where tk.id = new.task_id;
  if not found then return null; end if;
  actor := (select e.auth_user_id from public.employees e where e.id = new.actor_employee_id);
  ttl := left(t.title, 120);
  if new.kind = 'assigned' then
    perform public.notif_push((select e.auth_user_id from public.employees e where e.id = (new.detail->>'employee_id')::uuid), actor, t.workspace_id, 'task_assigned', t.id, jsonb_build_object('title', ttl));
  elsif new.kind = 'status_changed' then
    for r in select distinct e.auth_user_id as uid from public.task_assignees a join public.employees e on e.id = a.employee_id where a.task_id = t.id loop
      -- a review already tells the assignee what happened; the status change it caused (same transaction) is not announced a second time
      if not exists (select 1 from public.notifications n where n.recipient = r.uid and n.task_id = t.id and n.kind = 'task_reviewed' and n.txid = txid_current()) then
        perform public.notif_push(r.uid, actor, t.workspace_id, 'task_status', t.id, jsonb_build_object('title', ttl, 'from', new.detail->>'from', 'to', new.detail->>'to'));
      end if;
    end loop;
  else
    for r in select distinct e.auth_user_id as uid from public.task_assignees a join public.employees e on e.id = a.employee_id where a.task_id = t.id loop
      delete from public.notifications n where n.recipient = r.uid and n.task_id = t.id and n.kind = 'task_status' and n.txid = txid_current();   -- the other order of the same action
      perform public.notif_push(r.uid, actor, t.workspace_id, 'task_reviewed', t.id, jsonb_build_object('title', ttl, 'decision', new.detail->>'decision'));
    end loop;
  end if;
  return null;
end $$;
drop trigger if exists task_events_notify on public.task_events;
create trigger task_events_notify after insert on public.task_events for each row execute function public.notif_from_task_event();

-- ---------------------------------------------------------------- invitations
create or replace function public.notif_from_invitation() returns trigger language plpgsql security definer set search_path = '' as $$
declare r record; wname text;
begin
  select w.name into wname from public.workspaces w where w.id = new.workspace_id;
  for r in select distinct e.auth_user_id as uid from public.employees e where lower(e.email) = new.email and e.auth_user_id is not null loop
    perform public.notif_push(r.uid, (select i.auth_user_id from public.employees i where i.id = new.invited_by), new.workspace_id, 'invitation', null, jsonb_build_object('workspace', left(wname, 120), 'role', new.role));
  end loop;
  return null;
end $$;
drop trigger if exists invitations_notify on public.workspace_invitations;
create trigger invitations_notify after insert on public.workspace_invitations for each row execute function public.notif_from_invitation();

-- ---------------------------------------------------------------- announcements
create or replace function public.notif_from_announcement() returns trigger language plpgsql security definer set search_path = '' as $$
declare r record; actor uuid := (select e.auth_user_id from public.employees e where e.id = new.author_employee_id);
begin
  for r in select distinct e.auth_user_id as uid from public.workspace_members m join public.employees e on e.id = m.employee_id join public.workspaces w on w.id = m.workspace_id
           where m.workspace_id = new.workspace_id and e.tenant_id = w.tenant_id and e.auth_user_id is not null loop
    perform public.notif_push(r.uid, actor, new.workspace_id, 'announcement', null, jsonb_build_object('title', left(new.title, 120)));
  end loop;
  return null;
end $$;
drop trigger if exists announcements_notify on public.announcements;
create trigger announcements_notify after insert on public.announcements for each row execute function public.notif_from_announcement();

-- ---------------------------------------------------------------- reading (the recipient only)
create or replace function public.notif_list(p_limit int default 25, p_before timestamptz default null, p_unread_only boolean default false)
returns table (id uuid, workspace_id uuid, workspace_name text, kind text, task_id uuid, payload jsonb, created_at timestamptz, read_at timestamptz)
language plpgsql stable security definer set search_path = '' as $$
begin
  if auth.uid() is null then raise exception 'sign in first' using errcode = '42501'; end if;
  if p_limit is null or p_limit < 1 or p_limit > 100 then raise exception 'limit must be between 1 and 100' using errcode = '22023'; end if;
  return query
    select n.id, n.workspace_id, w.name, n.kind, n.task_id, n.payload, n.created_at, n.read_at
    from public.notifications n join public.workspaces w on w.id = n.workspace_id
    where n.recipient = auth.uid() and w.deleted_at is null
      and (p_before is null or n.created_at < p_before) and (not coalesce(p_unread_only, false) or n.read_at is null)
    order by n.created_at desc, n.id desc limit p_limit;
end $$;

create or replace function public.notif_unread_count() returns int
language plpgsql stable security definer set search_path = '' as $$
begin
  if auth.uid() is null then raise exception 'sign in first' using errcode = '42501'; end if;
  return (select count(*)::int from public.notifications n join public.workspaces w on w.id = n.workspace_id where n.recipient = auth.uid() and n.read_at is null and w.deleted_at is null);
end $$;

-- Ids that are not the caller's are ignored (never an error: it must not reveal whether they exist). Returns how many were marked.
create or replace function public.notif_mark_read(p_ids uuid[]) returns int
language plpgsql security definer set search_path = '' as $$
declare n int;
begin
  if auth.uid() is null then raise exception 'sign in first' using errcode = '42501'; end if;
  if p_ids is null or coalesce(array_length(p_ids, 1), 0) > 100 then raise exception 'at most 100 notifications at a time' using errcode = '22023'; end if;
  update public.notifications set read_at = now() where recipient = auth.uid() and read_at is null and id = any (p_ids);
  get diagnostics n = row_count; return n;
end $$;

create or replace function public.notif_mark_all_read() returns int
language plpgsql security definer set search_path = '' as $$
declare n int;
begin
  if auth.uid() is null then raise exception 'sign in first' using errcode = '42501'; end if;
  update public.notifications set read_at = now() where recipient = auth.uid() and read_at is null;
  get diagnostics n = row_count; return n;
end $$;

revoke execute on function public.notif_push(uuid, uuid, uuid, text, uuid, jsonb), public.notif_from_task_event(), public.notif_from_invitation(), public.notif_from_announcement(),
  public.notif_list(int, timestamptz, boolean), public.notif_unread_count(), public.notif_mark_read(uuid[]), public.notif_mark_all_read() from public, anon, authenticated;
grant execute on function public.notif_list(int, timestamptz, boolean), public.notif_unread_count(), public.notif_mark_read(uuid[]), public.notif_mark_all_read() to authenticated;
