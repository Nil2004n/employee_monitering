-- Direct messages, per workspace. APPLIED to the hosted project on 2026-12-23. Needs 20261217 (workspace lifecycle) and 20261218 (display names).
-- Decisions (also in supabase/MESSAGES_CONTRACT.md):
--   * A conversation is between exactly TWO members of ONE workspace. Nothing crosses workspaces or organisations, so no cross-organisation policy is needed.
--   * Only the two participants can read it. No role, not even the Owner, can read someone else's messages (there is no override). Administering is not monitoring.
--   * Who may start one follows who a person can already see (the hub_people rule): an Owner or Admin can write to anyone in the workspace; a Collaborator can write to the
--     Owner and the Admins. Either side can then reply.
--   * A deleted workspace hides its conversations. An archived workspace keeps them readable but nobody can send or start one. A person who left the workspace can no longer
--     read, send or be written to there.
--   * 1 to 2000 characters of plain text, at most 30 messages a minute per sender. Messages are kept until the workspace is purged (no retention rule yet).

create table if not exists public.conversations (
  id uuid primary key default gen_random_uuid(),
  workspace_id uuid not null references public.workspaces(id),
  pair_key text not null check (char_length(pair_key) = 73),                       -- the two employee ids, smaller first: one conversation per pair
  created_at timestamptz not null default now(),
  unique (workspace_id, pair_key)
);
create table if not exists public.conversation_members (
  conversation_id uuid not null references public.conversations(id),
  employee_id uuid not null references public.employees(id),
  last_read_seq bigint not null default 0,
  primary key (conversation_id, employee_id)
);
create index if not exists conversation_members_employee on public.conversation_members (employee_id);
create table if not exists public.messages (
  id uuid primary key default gen_random_uuid(),
  seq bigint generated always as identity,
  conversation_id uuid not null references public.conversations(id),
  sender_employee_id uuid not null references public.employees(id),
  body text not null check (char_length(btrim(body, E' \t\r\n')) between 1 and 2000),
  created_at timestamptz not null default clock_timestamp()
);
create index if not exists messages_conversation on public.messages (conversation_id, seq desc);
create index if not exists messages_sender_time on public.messages (sender_employee_id, created_at desc);
alter table public.conversations enable row level security;
alter table public.conversation_members enable row level security;
alter table public.messages enable row level security;
revoke all on table public.conversations, public.conversation_members, public.messages from anon, authenticated;     -- default deny: only the functions below

-- The caller's employee row in this conversation, only while they are a participant AND still a member of its (live) workspace. Null otherwise.
create or replace function public.msg_participant(p_conversation uuid) returns uuid
language sql stable security definer set search_path = '' as $$
  select cm.employee_id
  from public.conversation_members cm
  join public.conversations c on c.id = cm.conversation_id
  join public.employees e on e.id = cm.employee_id
  join public.workspaces w on w.id = c.workspace_id
  join public.workspace_members m on m.workspace_id = c.workspace_id and m.employee_id = cm.employee_id
  where cm.conversation_id = p_conversation and e.auth_user_id = auth.uid() and e.tenant_id = w.tenant_id and w.deleted_at is null
$$;

-- Starts (or returns) the conversation with another member of the workspace.
create or replace function public.msg_start(p_workspace uuid, p_with uuid) returns uuid
language plpgsql security definer set search_path = '' as $$
declare me uuid := public.workspace_employee_id(p_workspace); cid uuid; mine text; theirs text; k text; w public.workspaces;
begin
  if me is null then raise exception 'no access to this workspace' using errcode = '42501'; end if;
  select * into w from public.workspaces where id = p_workspace;
  if w.archived_at is not null then raise exception 'this workspace is archived: it is read-only until the Owner restores it' using errcode = '55000'; end if;
  if p_with is null or p_with = me then raise exception 'choose another member of this workspace' using errcode = '22023'; end if;
  select m.role into mine from public.workspace_members m where m.workspace_id = p_workspace and m.employee_id = me;
  select m.role into theirs from public.workspace_members m join public.employees e on e.id = m.employee_id where m.workspace_id = p_workspace and m.employee_id = p_with and e.tenant_id = w.tenant_id;
  if theirs is null then raise exception 'that person is not a member of this workspace' using errcode = '42501'; end if;
  if mine not in ('owner', 'manager') and theirs not in ('owner', 'manager') then raise exception 'you can message the Owner and the Admins of this workspace' using errcode = '42501'; end if;
  k := case when me::text < p_with::text then me::text || ':' || p_with::text else p_with::text || ':' || me::text end;
  select c.id into cid from public.conversations c where c.workspace_id = p_workspace and c.pair_key = k;
  if cid is null then
    insert into public.conversations (workspace_id, pair_key) values (p_workspace, k) on conflict (workspace_id, pair_key) do nothing returning id into cid;
    if cid is null then select c.id into cid from public.conversations c where c.workspace_id = p_workspace and c.pair_key = k; end if;
    insert into public.conversation_members (conversation_id, employee_id) values (cid, me), (cid, p_with) on conflict do nothing;
  end if;
  return cid;
end $$;

create or replace function public.msg_conversations()
returns table (conversation_id uuid, workspace_id uuid, workspace_name text, workspace_archived boolean, other_employee_id uuid, other_email text, other_name text,
               last_body text, last_at timestamptz, unread int)
language plpgsql stable security definer set search_path = '' as $$
begin
  if auth.uid() is null then raise exception 'sign in first' using errcode = '42501'; end if;
  return query
    select c.id, c.workspace_id, w.name, (w.archived_at is not null), oe.id, oe.email, oe.display_name, left(lm.body, 120), coalesce(lm.created_at, c.created_at),
           (select count(*)::int from public.messages x where x.conversation_id = c.id and x.seq > cm.last_read_seq and x.sender_employee_id <> cm.employee_id)
    from public.conversation_members cm
    join public.employees me on me.id = cm.employee_id and me.auth_user_id = auth.uid()
    join public.conversations c on c.id = cm.conversation_id
    join public.workspaces w on w.id = c.workspace_id and w.deleted_at is null and me.tenant_id = w.tenant_id
    join public.workspace_members mm on mm.workspace_id = c.workspace_id and mm.employee_id = cm.employee_id
    join public.conversation_members o on o.conversation_id = c.id and o.employee_id <> cm.employee_id
    join public.employees oe on oe.id = o.employee_id
    left join lateral (select x.body, x.created_at from public.messages x where x.conversation_id = c.id order by x.seq desc limit 1) lm on true
    order by coalesce(lm.created_at, c.created_at) desc, c.id;
end $$;

-- Newest first. p_before_seq pages back; a Collaborator and an Admin both see exactly the two participants' messages and nothing else.
create or replace function public.msg_thread(p_conversation uuid, p_limit int default 50, p_before_seq bigint default null)
returns table (id uuid, seq bigint, mine boolean, body text, created_at timestamptz)
language plpgsql stable security definer set search_path = '' as $$
declare me uuid := public.msg_participant(p_conversation);
begin
  if me is null then raise exception 'no access to this conversation' using errcode = '42501'; end if;
  if p_limit is null or p_limit < 1 or p_limit > 100 then raise exception 'limit must be between 1 and 100' using errcode = '22023'; end if;
  return query select x.id, x.seq, x.sender_employee_id = me, x.body, x.created_at from public.messages x
    where x.conversation_id = p_conversation and (p_before_seq is null or x.seq < p_before_seq) order by x.seq desc limit p_limit;
end $$;

create or replace function public.msg_send(p_conversation uuid, p_body text) returns uuid
language plpgsql security definer set search_path = '' as $$
declare me uuid := public.msg_participant(p_conversation); b text := btrim(coalesce(p_body, ''), E' \t\r\n'); mid uuid; wid uuid; other uuid;
begin
  if me is null then raise exception 'no access to this conversation' using errcode = '42501'; end if;
  select c.workspace_id into wid from public.conversations c where c.id = p_conversation;
  if exists (select 1 from public.workspaces w where w.id = wid and w.archived_at is not null) then raise exception 'this workspace is archived: it is read-only until the Owner restores it' using errcode = '55000'; end if;
  select o.employee_id into other from public.conversation_members o where o.conversation_id = p_conversation and o.employee_id <> me;
  if not exists (select 1 from public.workspace_members m where m.workspace_id = wid and m.employee_id = other) then raise exception 'that person is no longer a member of this workspace' using errcode = '55000'; end if;
  if char_length(b) < 1 or char_length(b) > 2000 then raise exception 'a message is 1 to 2000 characters' using errcode = '22023'; end if;
  if (select count(*) from public.messages x where x.sender_employee_id = me and x.created_at > clock_timestamp() - interval '1 minute') >= 30 then raise exception 'you are sending too fast: wait a moment' using errcode = '54000'; end if;
  insert into public.messages (conversation_id, sender_employee_id, body) values (p_conversation, me, b) returning id into mid;
  update public.conversation_members set last_read_seq = (select max(x.seq) from public.messages x where x.conversation_id = p_conversation) where conversation_id = p_conversation and employee_id = me;
  return mid;
end $$;

create or replace function public.msg_mark_read(p_conversation uuid) returns void
language plpgsql security definer set search_path = '' as $$
declare me uuid := public.msg_participant(p_conversation);
begin
  if me is null then raise exception 'no access to this conversation' using errcode = '42501'; end if;
  update public.conversation_members set last_read_seq = coalesce((select max(x.seq) from public.messages x where x.conversation_id = p_conversation), 0)
    where conversation_id = p_conversation and employee_id = me;
end $$;

create or replace function public.msg_unread_count() returns int
language plpgsql stable security definer set search_path = '' as $$
begin
  if auth.uid() is null then raise exception 'sign in first' using errcode = '42501'; end if;
  return coalesce((select sum(c.unread)::int from public.msg_conversations() c), 0);
end $$;

revoke execute on function public.msg_participant(uuid), public.msg_start(uuid, uuid), public.msg_conversations(), public.msg_thread(uuid, int, bigint), public.msg_send(uuid, text),
  public.msg_mark_read(uuid), public.msg_unread_count() from public, anon, authenticated;
grant execute on function public.msg_start(uuid, uuid), public.msg_conversations(), public.msg_thread(uuid, int, bigint), public.msg_send(uuid, text),
  public.msg_mark_read(uuid), public.msg_unread_count() to authenticated;
