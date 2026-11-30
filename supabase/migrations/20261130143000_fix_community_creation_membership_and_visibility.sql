-- Allow authenticated onboarded users to create communities.
drop policy if exists "Authenticated users create communities" on public.communities;
create policy "Authenticated users create communities"
on public.communities
for insert
to authenticated
with check (
  created_by = (select auth.uid())
  and private.is_profile_onboarded()
);

-- Allow the creator to add themselves as the first active owner, including
-- when the new community is private. Other private-community joins remain blocked.
drop policy if exists "Users join communities" on public.community_members;
create policy "Users join communities"
on public.community_members
for insert
to authenticated
with check (
  (select auth.uid()) = user_id
  and private.is_profile_onboarded()
  and (
    exists (
      select 1
      from public.communities c
      where c.id = community_members.community_id
        and c.is_private = false
    )
    or (
      role = 'owner'
      and status = 'active'
      and exists (
        select 1
        from public.communities c
        where c.id = community_members.community_id
          and c.created_by = (select auth.uid())
      )
    )
  )
);

-- A community post must be authored by an active member.
drop policy if exists "Authenticated users can create posts" on public.posts;
create policy "Authenticated users can create posts"
on public.posts
for insert
to authenticated
with check (
  (select auth.uid()) = author_id
  and private.is_profile_onboarded()
  and (
    community_id is null
    or exists (
      select 1
      from public.community_members cm
      where cm.community_id = posts.community_id
        and cm.user_id = (select auth.uid())
        and cm.status = 'active'
    )
  )
);

-- Permissive SELECT policies are OR-combined. Keep the general post-read
-- policy from accidentally bypassing private-community visibility.
drop policy if exists "Visible posts are viewable by everyone" on public.posts;
create policy "Visible posts are viewable by everyone"
on public.posts
for select
to public
using (
  (
    moderation_hidden = false
    and private.is_profile_public_or_self(author_id)
    and (
      community_id is null
      or exists (
        select 1
        from public.communities c
        where c.id = posts.community_id
          and (
            c.is_private = false
            or private.is_active_community_member(c.id)
          )
      )
    )
  )
  or private.is_moderator()
);
