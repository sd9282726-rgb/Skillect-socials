-- Add account-safety tables to realtime only when not already published.
do $publication$
begin
  if not exists (
    select 1 from pg_publication_tables
    where pubname = 'supabase_realtime'
      and schemaname = 'public'
      and tablename = 'account_enforcements'
  ) then
    alter publication supabase_realtime add table public.account_enforcements;
  end if;

  if not exists (
    select 1 from pg_publication_tables
    where pubname = 'supabase_realtime'
      and schemaname = 'public'
      and tablename = 'moderation_appeals'
  ) then
    alter publication supabase_realtime add table public.moderation_appeals;
  end if;
end
$publication$;
