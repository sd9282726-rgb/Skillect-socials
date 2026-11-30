-- Persist collection membership for saved posts and project showcase metadata.
-- Additive only: existing saved posts and projects remain intact.

alter table public.saved_posts
  add column if not exists collection_id uuid null
  references public.saved_collections(id) on delete set null;

create index if not exists saved_posts_user_collection_created_idx
  on public.saved_posts(user_id, collection_id, created_at desc);

drop policy if exists "Users can save posts" on public.saved_posts;
create policy "Users can save posts" on public.saved_posts
  for insert to authenticated
  with check (
    auth.uid() = user_id
    and private.is_profile_onboarded()
    and (
      collection_id is null
      or exists (
        select 1 from public.saved_collections c
        where c.id = collection_id and c.owner_id = auth.uid()
      )
    )
  );

alter table public.projects
  add column if not exists category text not null default 'Technology',
  add column if not exists skills_used text[] not null default '{}'::text[],
  add column if not exists collaborators_note text not null default '',
  add column if not exists external_links jsonb not null default '[]'::jsonb;
