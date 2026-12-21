-- Restore the established publish-first moderation model.
-- Media with pending or quarantined review records remains visible and playable.
-- Only explicit rejected decisions are allowed to keep a post hidden.
-- This is a trusted migration backfill, not a user visibility action.
select set_config('request.jwt.claim.role', 'service_role', true);
update public.posts p
set moderation_hidden = false
where p.moderation_hidden is true
  and exists (
    select 1
    from public.media_assets a
    where a.post_id = p.id
      and a.status in ('pending', 'quarantined')
  )
  and not exists (
    select 1
    from public.media_assets r
    where r.post_id = p.id
      and r.status = 'rejected'
  );

select set_config('request.jwt.claim.role', 'authenticated', true);
