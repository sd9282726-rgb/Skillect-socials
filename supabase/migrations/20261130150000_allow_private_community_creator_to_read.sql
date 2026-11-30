drop policy if exists "Public communities readable" on public.communities;
create policy "Public communities readable"
on public.communities
for select
to anon, authenticated
using (
  is_private = false
  or created_by = (select auth.uid())
  or private.is_active_community_member(id)
);
