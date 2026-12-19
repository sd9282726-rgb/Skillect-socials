-- Stage B: private creator content analytics.
-- This migration is intentionally not applied to the production database by this PR.
-- Event values are client-reported engagement signals, not payout-grade proof of viewing.

create table if not exists public.creator_content_events (
    id uuid primary key default gen_random_uuid(),
    viewer_id uuid not null references auth.users(id) on delete cascade,
    post_id uuid not null references public.posts(id) on delete cascade,
    event_key uuid not null,
    event_type text not null check (event_type in ('feed_view', 'short_playback')),
    reported_watch_time_ms integer not null default 0
        check (reported_watch_time_ms >= 0 and reported_watch_time_ms <= 300000),
    event_day date not null default ((now() at time zone 'UTC')::date),
    created_at timestamptz not null default now(),
    constraint creator_content_events_viewer_event_key_key unique (viewer_id, event_key),
    constraint creator_content_events_daily_unique_key unique (viewer_id, post_id, event_type, event_day)
);

create index if not exists creator_content_events_post_created_idx
    on public.creator_content_events (post_id, created_at desc);

create index if not exists creator_content_events_viewer_created_idx
    on public.creator_content_events (viewer_id, created_at desc);

alter table public.creator_content_events enable row level security;

-- The Android client must never write or read raw analytics events directly.
-- Only the authenticated Edge Function uses the service role after validating the caller.
revoke all on table public.creator_content_events from anon, authenticated;
grant all on table public.creator_content_events to service_role;

comment on table public.creator_content_events is
    'Private, deduplicated creator analytics events. Client-reported watch time is not suitable for monetization or payout calculations.';
comment on column public.creator_content_events.reported_watch_time_ms is
    'Client-reported playback duration, capped server-side. Informational analytics only; not proof of genuine viewing.';
