-- Read-only. One hash per aspect of the application schema, for comparing a
-- deployed project with a local build of the repository migrations.
with parts(aspect, body) as (
 select 'columns', string_agg(format('%s.%s %s %s %s', c.relname, a.attname, format_type(a.atttypid,a.atttypmod), a.attnotnull, coalesce(pg_get_expr(d.adbin,d.adrelid),'')), E'\n' order by c.relname collate "C", a.attnum)
   from pg_class c join pg_attribute a on a.attrelid=c.oid and a.attnum>0 and not a.attisdropped left join pg_attrdef d on d.adrelid=c.oid and d.adnum=a.attnum
   where c.relnamespace='public'::regnamespace and c.relkind='r'
 union all select 'constraints', string_agg(format('%s %s %s', conrelid::regclass, conname, pg_get_constraintdef(oid)), E'\n' order by conname collate "C")
   from pg_constraint where connamespace='public'::regnamespace and contype in ('p','f','u','c')
 union all select 'indexes', string_agg(indexdef, E'\n' order by indexname collate "C") from pg_indexes where schemaname='public'
 union all select 'rls', string_agg(format('%s %s %s', relname, relrowsecurity, relforcerowsecurity), E'\n' order by relname collate "C")
   from pg_class where relnamespace='public'::regnamespace and relkind='r'
 union all select 'policies', string_agg(regexp_replace(format('%s.%s|%s|%s|%s|%s|%s|%s', schemaname, tablename, policyname, permissive, cmd, roles::text, qual, with_check), '\s+', ' ', 'g'), E'\n' order by schemaname collate "C", tablename collate "C", policyname collate "C")
   from pg_policies where schemaname in ('public','storage')
 union all select 'client_grants', string_agg(format('%s %s %s', c.relname, r, p), E'\n' order by c.relname collate "C", r, p)
   from pg_class c, unnest(array['anon','authenticated']) r, unnest(array['SELECT','INSERT','UPDATE','DELETE','TRUNCATE','REFERENCES','TRIGGER']) p
   where c.relnamespace='public'::regnamespace and c.relkind='r' and has_table_privilege(r, c.oid, p)
 union all select 'bucket', string_agg(format('%s %s', id, public), E'\n' order by id) from storage.buckets
)
select aspect, md5(body) as hash, length(body) - length(replace(body, E'\n', '')) + 1 as items from parts order by aspect;
