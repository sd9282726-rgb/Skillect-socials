-- Restrict public community joins to ordinary active members.
-- Community owners may only create their own owner membership.
drop policy if exists "Users join communities" on public.community_members;
create policy "Users join communities"
on public.community_members
for insert
to authenticated
with check (
  (select auth.uid()) = user_id
  and private.is_profile_onboarded()
  and (
    (
      role = 'member'
      and status = 'active'
      and exists (
        select 1 from public.communities c
        where c.id = community_members.community_id
          and c.is_private = false
      )
    )
    or
    (
      role = 'owner'
      and status = 'active'
      and exists (
        select 1 from public.communities c
        where c.id = community_members.community_id
          and c.created_by = (select auth.uid())
      )
    )
  )
);

-- The push secret is read only by the postgres-owned SECURITY DEFINER
-- function public.get_push_delivery_secret(). No direct app-role table
-- privileges or RLS policies are granted. Enabling RLS therefore keeps
-- direct reads denied while preserving the existing function path.
alter table private.push_delivery_config enable row level security;