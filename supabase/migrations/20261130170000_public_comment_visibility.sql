drop policy if exists "Comments are visible with their parent post" on public.comments;
create policy "Comments are visible with their parent post"
on public.comments
for select
to anon, authenticated
using (
  moderation_hidden = false
  and exists (
    select 1
    from public.posts p
    where p.id = comments.post_id
  )
);
