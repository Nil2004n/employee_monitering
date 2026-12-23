-- Direct messages (migration 20261221000000_messages.sql). Ordinary roles only for checked calls. Any mismatch aborts.
\set ON_ERROR_STOP 1
\set QUIET 1
set client_min_messages = notice;
create schema if not exists ms;
grant usage on schema ms to anon, authenticated;
create or replace function ms.denied(label text, q text) returns void language plpgsql as $$
begin execute q; raise exception 'FAIL %: statement was allowed', label;
exception when insufficient_privilege or check_violation or invalid_parameter_value then raise notice '%', label; end $$;
create or replace function ms.val(label text, q text, expected text) returns void language plpgsql as $$
declare v text; begin execute q into v; if v is distinct from expected then raise exception 'FAIL %: got %, expected %', label, v, expected; end if; raise notice '%', label; end $$;
-- the SQLSTATE a statement ends with ('ok' if it works)
create or replace function ms.state(label text, q text, expected text) returns void language plpgsql as $$
declare s text := 'ok'; begin begin execute q; exception when others then s := sqlstate; end;
  if s <> expected then raise exception 'FAIL %: SQLSTATE %, expected %', label, s, expected; end if; raise notice '%', label; end $$;
create or replace function ms.as_user(u text) returns void language plpgsql as $$ begin perform set_config('request.jwt.sub', u, false); end $$;
grant execute on function ms.denied(text, text), ms.val(text, text, text), ms.state(text, text, text), ms.as_user(text) to anon, authenticated;

-- Tenant 1: workspace A (Owner M, Admin D, Collaborators E1 and E2) and B (Admin N, Collaborator E1). X is in the tenant but in no workspace. Tenant 2: workspace C (O).
insert into tenants(id,name) values ('1c000000-0000-0000-0000-000000000001','T1'),('1c000000-0000-0000-0000-000000000002','T2');
insert into workspaces(id,tenant_id,code,name) values ('2c000000-0000-0000-0000-00000000000a','1c000000-0000-0000-0000-000000000001','MA','Alpha'),('2c000000-0000-0000-0000-00000000000b','1c000000-0000-0000-0000-000000000001','MB','Beta'),
  ('2c000000-0000-0000-0000-00000000000c','1c000000-0000-0000-0000-000000000002','MC','Gamma');
insert into employees(id,tenant_id,auth_user_id,email,display_name) values
 ('ec000000-0000-0000-0000-00000000000a','1c000000-0000-0000-0000-000000000001','ac000000-0000-0000-0000-00000000000a','m@example.test','Mona Owner'),
 ('ec000000-0000-0000-0000-00000000000b','1c000000-0000-0000-0000-000000000001','ac000000-0000-0000-0000-00000000000b','d@example.test',null),
 ('ec000000-0000-0000-0000-00000000000f','1c000000-0000-0000-0000-000000000001','ac000000-0000-0000-0000-00000000000f','n@example.test',null),
 ('ec000000-0000-0000-0000-000000000001','1c000000-0000-0000-0000-000000000001','ac000000-0000-0000-0000-000000000001','e1@example.test',null),
 ('ec000000-0000-0000-0000-000000000002','1c000000-0000-0000-0000-000000000001','ac000000-0000-0000-0000-000000000002','e2@example.test',null),
 ('ec000000-0000-0000-0000-00000000000d','1c000000-0000-0000-0000-000000000001','ac000000-0000-0000-0000-00000000000d','x@example.test',null),
 ('ec000000-0000-0000-0000-00000000000e','1c000000-0000-0000-0000-000000000002','ac000000-0000-0000-0000-00000000000e','o@example.test',null);
insert into workspace_members(workspace_id,employee_id,role) values
 ('2c000000-0000-0000-0000-00000000000a','ec000000-0000-0000-0000-00000000000a','owner'),('2c000000-0000-0000-0000-00000000000a','ec000000-0000-0000-0000-00000000000b','manager'),
 ('2c000000-0000-0000-0000-00000000000a','ec000000-0000-0000-0000-000000000001','employee'),('2c000000-0000-0000-0000-00000000000a','ec000000-0000-0000-0000-000000000002','employee'),
 ('2c000000-0000-0000-0000-00000000000b','ec000000-0000-0000-0000-00000000000f','manager'),('2c000000-0000-0000-0000-00000000000b','ec000000-0000-0000-0000-000000000001','employee'),
 ('2c000000-0000-0000-0000-00000000000c','ec000000-0000-0000-0000-00000000000e','owner');
\set WA '''2c000000-0000-0000-0000-00000000000a'''
\set WB '''2c000000-0000-0000-0000-00000000000b'''
\set WC '''2c000000-0000-0000-0000-00000000000c'''
\set EM '''ec000000-0000-0000-0000-00000000000a'''
\set ED '''ec000000-0000-0000-0000-00000000000b'''
\set EN '''ec000000-0000-0000-0000-00000000000f'''
\set E1 '''ec000000-0000-0000-0000-000000000001'''
\set E2 '''ec000000-0000-0000-0000-000000000002'''
\set EX '''ec000000-0000-0000-0000-00000000000d'''
\set EO '''ec000000-0000-0000-0000-00000000000e'''
create temp table conv (k text primary key, id uuid);
grant select, insert on conv to authenticated;

\echo '== who may start a conversation'
set role authenticated; select ms.as_user('ac000000-0000-0000-0000-000000000001');
insert into conv select 'e1m', msg_start(:WA, :EM);
insert into conv select 'e1d', msg_start(:WA, :ED);
select ms.val('PASS a Collaborator can write to the Owner and to an Admin', $q$select count(*)::text from conv$q$, '2');
select ms.state('PASS ... but not to another Collaborator (they cannot see each other)', format('select msg_start(%L, %L)', :WA, :E2), '42501');
select ms.state('PASS ... not to themselves', format('select msg_start(%L, %L)', :WA, :E1), '22023');
select ms.state('PASS ... not to nobody', format('select msg_start(%L, null)', :WA), '22023');
select ms.state('PASS ... not to someone outside the workspace (same organisation)', format('select msg_start(%L, %L)', :WA, :EX), '42501');
select ms.state('PASS ... not to a member of another workspace', format('select msg_start(%L, %L)', :WA, :EN), '42501');
select ms.state('PASS ... not into another organisation''s workspace', format('select msg_start(%L, %L)', :WC, :EO), '42501');
select ms.val('PASS starting the same conversation again returns the same one', format($q$select (msg_start(%L, %L) = (select id from conv where k = 'e1m'))::text$q$, :WA, :EM), 'true');
select ms.as_user('ac000000-0000-0000-0000-00000000000a');
insert into conv select 'me2', msg_start(:WA, :E2);
select ms.val('PASS an Owner can write to a Collaborator', $q$select count(*)::text from conv where k = 'me2'$q$, '1');
select ms.val('PASS the same pair from the other side is the same conversation', format($q$select (msg_start(%L, %L) = (select id from conv where k = 'e1m'))::text$q$, :WA, :E1), 'true');
select ms.as_user('ac000000-0000-0000-0000-00000000000d');
select ms.state('PASS someone in no workspace cannot start one', format('select msg_start(%L, %L)', :WA, :EM), '42501');
select ms.as_user('ac000000-0000-0000-0000-00000000000e');
select ms.state('PASS another organisation''s member cannot start one in A', format('select msg_start(%L, %L)', :WA, :EM), '42501');
reset role;
select ms.val('PASS exactly three conversations exist, each with two participants', $q$select count(*)::text || '/' || (select count(*) from conversation_members)::text from conversations$q$, '3/6');

\echo '== sending and reading'
set role authenticated; select ms.as_user('ac000000-0000-0000-0000-000000000001');
select msg_send((select id from conv where k = 'e1m'), '  Hello <b>Mona</b>  ');
select msg_send((select id from conv where k = 'e1m'), 'Second message');
select ms.val('PASS the sender reads their messages back, trimmed, as plain text', $q$select string_agg(body, '|' order by seq) from msg_thread((select id from conv where k = 'e1m'))$q$, 'Hello <b>Mona</b>|Second message');
select ms.val('PASS ... marked as theirs', $q$select bool_and(mine)::text from msg_thread((select id from conv where k = 'e1m'))$q$, 'true');
select ms.val('PASS the sender sees no unread', $q$select msg_unread_count()::text$q$, '0');
select ms.as_user('ac000000-0000-0000-0000-00000000000a');
select ms.val('PASS the Owner sees the conversation list with the sender''s email, the preview and 2 unread', $q$select other_email || '/' || last_body || '/' || unread from msg_conversations() where other_email = 'e1@example.test'$q$, 'e1@example.test/Second message/2');
select ms.val('PASS ... and the total unread is 2', $q$select msg_unread_count()::text$q$, '2');
select ms.val('PASS the Owner reads the messages, not as theirs', $q$select bool_or(mine)::text from msg_thread((select id from conv where k = 'e1m'))$q$, 'false');
select msg_mark_read((select id from conv where k = 'e1m'));
select ms.val('PASS marking read clears the unread count', $q$select msg_unread_count()::text$q$, '0');
select msg_send((select id from conv where k = 'e1m'), 'Reply from the Owner');
select ms.as_user('ac000000-0000-0000-0000-000000000001');
select ms.val('PASS the Collaborator sees the reply as unread (1) and the newest message first', $q$select unread::text || '/' || last_body from msg_conversations() where other_email = 'm@example.test'$q$, '1/Reply from the Owner');
select ms.val('PASS the list shows the Owner''s chosen name', $q$select other_name from msg_conversations() where other_email = 'm@example.test'$q$, 'Mona Owner');

\echo '== nobody else can read it'
select ms.as_user('ac000000-0000-0000-0000-000000000002');
select ms.state('PASS the other Collaborator cannot read it', $q$select * from msg_thread((select id from conv where k = 'e1m'))$q$, '42501');
select ms.state('PASS ... cannot send into it', $q$select msg_send((select id from conv where k = 'e1m'), 'intruder')$q$, '42501');
select ms.state('PASS ... cannot mark it read', $q$select msg_mark_read((select id from conv where k = 'e1m'))$q$, '42501');
select ms.val('PASS ... and does not see it in the list (only their own conversation with the Owner)', $q$select count(*)::text from msg_conversations()$q$, '1');
select ms.as_user('ac000000-0000-0000-0000-00000000000b');
select ms.state('PASS an Admin (not a participant) cannot read a Collaborator''s conversation with the Owner', $q$select * from msg_thread((select id from conv where k = 'e1m'))$q$, '42501');
select ms.as_user('ac000000-0000-0000-0000-00000000000a');
select ms.state('PASS the Owner cannot read a Collaborator''s conversation with an Admin', $q$select * from msg_thread((select id from conv where k = 'e1d'))$q$, '42501');
select ms.as_user('ac000000-0000-0000-0000-00000000000d');
select ms.state('PASS a colleague in no workspace cannot read it', $q$select * from msg_thread((select id from conv where k = 'e1m'))$q$, '42501');
select ms.val('PASS ... and has no conversations', $q$select count(*)::text from msg_conversations()$q$, '0');
select ms.as_user('ac000000-0000-0000-0000-00000000000e');
select ms.state('PASS another organisation''s member cannot read it', $q$select * from msg_thread((select id from conv where k = 'e1m'))$q$, '42501');
select ms.state('PASS an unknown conversation id is the same refusal', $q$select * from msg_thread(gen_random_uuid())$q$, '42501');
select ms.denied('PASS the tables are not readable directly', $q$select * from messages$q$);
select ms.denied('PASS ... nor writable', $q$insert into messages(conversation_id, sender_employee_id, body) select id, 'ec000000-0000-0000-0000-00000000000e', 'x' from conv limit 1$q$);
select ms.denied('PASS ... conversations either', $q$select * from conversations$q$);
select ms.denied('PASS ... or participants', $q$select * from conversation_members$q$);
select ms.denied('PASS the participant helper is not callable', $q$select msg_participant(gen_random_uuid())$q$);
reset role;
set role anon;
select ms.denied('PASS anon cannot start', format('select msg_start(%L, %L)', :WA, :EM));
select ms.denied('PASS anon cannot list', $q$select * from msg_conversations()$q$);
select ms.denied('PASS anon cannot send', $q$select msg_send(gen_random_uuid(), 'x')$q$);
select ms.denied('PASS anon cannot count', $q$select msg_unread_count()$q$);
reset role;

\echo '== message rules'
set role authenticated; select ms.as_user('ac000000-0000-0000-0000-000000000001');
select ms.state('PASS an empty message is refused', $q$select msg_send((select id from conv where k = 'e1m'), '')$q$, '22023');
select ms.state('PASS a whitespace-only message is refused', $q$select msg_send((select id from conv where k = 'e1m'), E'  \n ')$q$, '22023');
select ms.state('PASS a null message is refused', $q$select msg_send((select id from conv where k = 'e1m'), null)$q$, '22023');
select ms.state('PASS 2001 characters are refused', $q$select msg_send((select id from conv where k = 'e1m'), repeat('x', 2001))$q$, '22023');
select ms.state('PASS 2000 characters are accepted', $q$select msg_send((select id from conv where k = 'e1m'), repeat('x', 2000))$q$, 'ok');
select ms.denied('PASS a limit of 0 is refused', $q$select * from msg_thread((select id from conv where k = 'e1m'), 0)$q$);
select ms.denied('PASS a limit of 101 is refused', $q$select * from msg_thread((select id from conv where k = 'e1m'), 101)$q$);
select ms.val('PASS paging: two newest, then the next older one', $q$select (select count(*) from msg_thread((select id from conv where k = 'e1m'), 2))::text || '/' || (select count(*) from msg_thread((select id from conv where k = 'e1m'), 100, (select min(seq) from msg_thread((select id from conv where k = 'e1m'), 2))))::text$q$, '2/2');
-- 30 a minute: E1 has sent 3 so far; 27 more are fine, the next is refused
select msg_send((select id from conv where k = 'e1m'), 'burst ' || g) from generate_series(1, 27) g;
select ms.state('PASS the 31st message within a minute is refused', $q$select msg_send((select id from conv where k = 'e1m'), 'too many')$q$, '54000');
select ms.state('PASS ... and the limit is per sender: the Owner can still reply', format($q$select ms.as_user('ac000000-0000-0000-0000-00000000000a'); select msg_send((select id from conv where k = 'e1m'), 'ok')$q$), 'ok');
reset role;

\echo '== leaving, archiving, deleting'
delete from workspace_members where workspace_id = :WA and employee_id = :E2;
set role authenticated; select ms.as_user('ac000000-0000-0000-0000-000000000002');
select ms.state('PASS a person who left the workspace can no longer read their conversation', $q$select * from msg_thread((select id from conv where k = 'me2'))$q$, '42501');
select ms.val('PASS ... or list it', $q$select count(*)::text from msg_conversations()$q$, '0');
select ms.as_user('ac000000-0000-0000-0000-00000000000a');
select ms.state('PASS the remaining member can still read it', $q$select * from msg_thread((select id from conv where k = 'me2'))$q$, 'ok');
select ms.state('PASS ... but cannot send to someone who left', $q$select msg_send((select id from conv where k = 'me2'), 'hello?')$q$, '55000');
select ms.state('PASS ... nor start a new one with them', format('select msg_start(%L, %L)', :WA, :E2), '42501');
reset role;
update workspaces set archived_at = now() where id = :WA;
set role authenticated; select ms.as_user('ac000000-0000-0000-0000-000000000001');
select ms.state('PASS an archived workspace: messages stay readable', $q$select * from msg_thread((select id from conv where k = 'e1m'))$q$, 'ok');
select ms.state('PASS ... nobody can send', $q$select msg_send((select id from conv where k = 'e1m'), 'late')$q$, '55000');
select ms.val('PASS ... and the list says it is archived', $q$select workspace_archived::text from msg_conversations() where other_email = 'm@example.test'$q$, 'true');
select ms.state('PASS ... no new conversation can be started', format('select msg_start(%L, %L)', :WA, :ED), '55000');
select ms.as_user('ac000000-0000-0000-0000-00000000000a');
select ms.state('PASS ... not even by the Owner', format('select msg_start(%L, %L)', :WA, :E1), '55000');
reset role;
update workspaces set archived_at = null, deleted_at = now() where id = :WA;
set role authenticated; select ms.as_user('ac000000-0000-0000-0000-000000000001');
select ms.val('PASS a deleted workspace hides its conversations', $q$select count(*)::text from msg_conversations()$q$, '0');
select ms.state('PASS ... and refuses the thread', $q$select * from msg_thread((select id from conv where k = 'e1m'))$q$, '42501');
select ms.state('PASS ... and sending', $q$select msg_send((select id from conv where k = 'e1m'), 'x')$q$, '42501');
select ms.val('PASS ... and the unread count is 0', $q$select msg_unread_count()::text$q$, '0');
reset role;
update workspaces set deleted_at = null where id = :WA;
set role authenticated; select ms.as_user('ac000000-0000-0000-0000-000000000001');
select ms.val('PASS restoring the workspace brings the conversations back', $q$select count(*)::text from msg_conversations()$q$, '2');
select ms.val('PASS ... and the other workspace''s conversation list is separate: B has its own', $q$select count(*)::text from msg_conversations() where workspace_name = 'Beta'$q$, '0');
insert into conv select 'e1n', msg_start(:WB, :EN);
select ms.val('PASS a conversation in Beta is a different conversation', $q$select ((select id from conv where k = 'e1n') <> (select id from conv where k = 'e1m'))::text$q$, 'true');
select ms.val('PASS ... listed under its own workspace', $q$select workspace_name from msg_conversations() where other_email = 'n@example.test'$q$, 'Beta');
select ms.as_user('ac000000-0000-0000-0000-00000000000a');
select ms.state('PASS the Owner of Alpha cannot read the conversation in Beta', $q$select * from msg_thread((select id from conv where k = 'e1n'))$q$, '42501');
reset role;
\echo 'MESSAGE TESTS PASSED'
