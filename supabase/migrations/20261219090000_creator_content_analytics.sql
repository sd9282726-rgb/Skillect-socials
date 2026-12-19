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
    -- Keep stored values semantically consistent even if the write function
    -- is changed later: feed interactions never carry playback duration.
    constraint creator_content_events_duration_by_type_check check (
        (event_type = 'feed_view' and reported_watch_time_ms = 0)
        or
        (event_type = 'short_playback' and reported_watch_time_ms between 5000 and 300000)
    ),
    constraint creator_content_events_viewer_event_key_key unique (viewer_id, event_key),
    constraint creator_content_events_daily_unique_key unique (viewer_id, post_id, event_type, event_day)
);

create index if not exists creator_content_events_post_created_idx
    on public.creator_content_events (post_id, created_at desc);

create index if not exists creator_content_events_viewer_created_idx
    on public.creator_content_events (viewer_id, created_at desc);

-- Supports the per-viewer UTC daily quota count as the event table grows.
create index if not exists creator_content_events_viewer_day_idx
    on public.creator_content_events (viewer_id, event_day);

alter table public.creator_content_events enable row level security;

-- The Android client must never write or read raw analytics events directly.
-- Only the authenticated Edge Function uses the service role after validating the caller.
revoke all on table public.creator_content_events from public, anon, authenticated;
-- The Edge Function only reads event rows directly. Inserts happen inside the
-- SECURITY DEFINER RPC, so the service role needs no direct write privileges.
grant select on table public.creator_content_events to service_role;

comment on table public.creator_content_events is
    'Private, deduplicated creator analytics events. Client-reported watch time is not suitable for monetization or payout calculations.';
comment on column public.creator_content_events.reported_watch_time_ms is
    'Client-reported playback duration, capped server-side. Informational analytics only; not proof of genuine viewing.';


-- Serialize event inserts per viewer so the daily abuse cap is atomic even
-- when multiple requests arrive concurrently. This function is callable only
-- by the service role used inside the JWT-verified Edge Function.
create or replace function public.record_creator_content_event(
    p_viewer_id uuid,
    p_post_id uuid,
    p_event_key uuid,
    p_event_type text,
    p_reported_watch_time_ms integer
)
returns boolean
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_today date := (pg_catalog.now() at time zone 'UTC')::date;
    v_event_id uuid;
    v_count integer;
begin
    if p_viewer_id is null
        or p_post_id is null
        or p_event_key is null
        or p_event_type is null
        or p_event_type not in ('feed_view', 'short_playback')
        or p_reported_watch_time_ms is null
        or p_reported_watch_time_ms < 0
        or p_reported_watch_time_ms > 300000
        or (p_event_type = 'feed_view' and p_reported_watch_time_ms < 2000)
        or (p_event_type = 'short_playback' and p_reported_watch_time_ms < 5000)
    then
        return false;
    end if;

    perform pg_catalog.pg_advisory_xact_lock(
        pg_catalog.hashtextextended(p_viewer_id::text, 0)
    );

    select pg_catalog.count(*)::integer
      into v_count
      from public.creator_content_events
     where viewer_id = p_viewer_id
       and event_day = v_today;

    if v_count >= 300 then
        return false;
    end if;

    -- Re-check eligibility in the database immediately before insertion.
    -- The Edge Function performs the same checks for clear API responses, but
    -- moderation, privacy, blocks, enforcement, or membership can change while
    -- its multiple REST reads are in flight. This final guard fails closed.
    if not exists (
        select 1
          from public.posts p
          join public.profiles viewer on viewer.id = p_viewer_id
          join public.profiles creator on creator.id = p.author_id
          left join public.communities community on community.id = p.community_id
         where p.id = p_post_id
           and p.author_id <> p_viewer_id
           and p.moderation_hidden = false
           and p.moderation_status = 'approved'
           and viewer.onboarded = true
           and viewer.date_of_birth is not null
           and viewer.date_of_birth <= (v_today - interval '16 years')::date
           and creator.onboarded = true
           and creator.date_of_birth is not null
           and creator.date_of_birth <= (v_today - interval '16 years')::date
           and not exists (
               select 1 from public.account_enforcements enforcement
                where enforcement.user_id in (p_viewer_id, p.author_id)
                  and enforcement.status in ('suspended', 'permanent')
           )
           and not exists (
               select 1 from public.blocks block_row
                where (block_row.blocker_id = p_viewer_id and block_row.blocked_id = p.author_id)
                   or (block_row.blocker_id = p.author_id and block_row.blocked_id = p_viewer_id)
           )
           and (
               creator.is_private = false
               or exists (
                   select 1 from public.follows follow_row
                    where follow_row.follower_id = p_viewer_id
                      and follow_row.following_id = p.author_id
               )
           )
           and (
               p.community_id is null
               or (
                   community.id is not null
                   and (
                       community.is_private = false
                       or exists (
                           select 1 from public.community_members member_row
                            where member_row.community_id = p.community_id
                              and member_row.user_id = p_viewer_id
                              and member_row.status = 'active'
                       )
                   )
               )
           )
           and (
               p_event_type <> 'short_playback'
               or p.post_type = 'video'
               or p.media_type = 'video'
               or 'video' = any(p.media_types)
           )
    ) then
        return false;
    end if;

    insert into public.creator_content_events (
        viewer_id,
        post_id,
        event_key,
        event_type,
        reported_watch_time_ms,
        event_day
    )
    values (
        p_viewer_id,
        p_post_id,
        p_event_key,
        p_event_type,
        case when p_event_type = 'short_playback' then p_reported_watch_time_ms else 0 end,
        v_today
    )
    on conflict do nothing
    returning id into v_event_id;

    return v_event_id is not null;
end;
$$;

revoke all on function public.record_creator_content_event(uuid, uuid, uuid, text, integer) from public, anon, authenticated;
grant execute on function public.record_creator_content_event(uuid, uuid, uuid, text, integer) to service_role;
