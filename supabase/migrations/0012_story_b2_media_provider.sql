-- Add an explicit storage provider for stories so existing Supabase Storage paths
-- continue to work while new story media is stored in private Backblaze B2.
alter table public.stories
  add column if not exists media_provider text not null default 'supabase';

do $$
begin
  if not exists (
    select 1
    from pg_constraint
    where conname = 'stories_media_provider_check'
      and conrelid = 'public.stories'::regclass
  ) then
    alter table public.stories
      add constraint stories_media_provider_check
      check (media_provider in ('supabase', 'b2'));
  end if;
end
$$;
