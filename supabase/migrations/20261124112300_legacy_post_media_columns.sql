-- Preserve legacy media fields until the feed-contract migration backfills them.
alter table public.posts
  add column if not exists image_url text,
  add column if not exists media_type text;
