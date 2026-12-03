-- REHEARSAL copy of the packet's step C: exactly three role updates, three rows expected (refuses otherwise).
do $$ declare n int; begin
  update workspace_members set role = 'manager'
   where (workspace_id, employee_id) in (('3a000000-0000-4000-8000-0000000000b1','3a000000-0000-4000-8000-0000000000c1'),
                                         ('3a000000-0000-4000-8000-0000000000b2','3a000000-0000-4000-8000-0000000000c4'),
                                         ('3a000000-0000-4000-8000-0000000000b3','3a000000-0000-4000-8000-0000000000c5'));
  get diagnostics n = row_count;
  if n <> 3 then raise exception 'expected 3 role updates, got %', n; end if;
end $$;
