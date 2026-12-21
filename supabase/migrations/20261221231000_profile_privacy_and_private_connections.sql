-- 2.2.9 privacy and private-connection hardening.
-- Sensitive profile fields are available only through narrowly scoped owner RPCs.
revoke select on table public.profiles from anon, authenticated, public;
grant select (
  id, display_name, username, avatar_url, cover_url, bio, location, website,
  skills, interests, country, onboarded, is_private, created_at, updated_at,
  followers_count, following_count
) on table public.profiles to anon, authenticated;

-- Return the current user's DOB only; never expose it in profile list/joins.
create or replace function private.get_my_profile_birth_date()
returns text
language sql
stable
security definer
set search_path = ''
as $$
  select p.date_of_birth::text
  from public.profiles p
  where p.id = (select auth.uid())
  limit 1;
$$;
revoke all on function private.get_my_profile_birth_date() from public, anon;
grant execute on function private.get_my_profile_birth_date() to authenticated;

create or replace function public.get_my_profile_birth_date()
returns text
language sql
stable
set search_path = ''
as $$
  select private.get_my_profile_birth_date();
$$;
revoke all on function public.get_my_profile_birth_date() from public, anon;
grant execute on function public.get_my_profile_birth_date() to authenticated;

-- A minimal private-profile preview is allowed, but never email, DOB, or private content.
create or replace function private.get_private_profile_preview(p_profile_id uuid)
returns table (
  id uuid,
  display_name text,
  username text,
  avatar_url text,
  cover_url text,
  bio text,
  is_private boolean,
  onboarded boolean,
  created_at timestamptz,
  followers_count integer,
  following_count integer
)
language sql
stable
security definer
set search_path = ''
as $$
  select p.id, p.display_name, p.username, p.avatar_url, p.cover_url,
         p.bio, p.is_private, p.onboarded, p.created_at,
         p.followers_count, p.following_count
  from public.profiles p
  where p.id = p_profile_id
    and p.is_private is true
    and p.onboarded is true
    and not private.is_blocked_between(p.id);
$$;
revoke all on function private.get_private_profile_preview(uuid) from public;
grant execute on function private.get_private_profile_preview(uuid) to anon, authenticated;

create or replace function public.get_private_profile_preview(p_profile_id uuid)
returns table (
  id uuid,
  display_name text,
  username text,
  avatar_url text,
  cover_url text,
  bio text,
  is_private boolean,
  onboarded boolean,
  created_at timestamptz,
  followers_count integer,
  following_count integer
)
language sql
stable
set search_path = ''
as $$
  select * from private.get_private_profile_preview(p_profile_id);
$$;
revoke all on function public.get_private_profile_preview(uuid) from public;
grant execute on function public.get_private_profile_preview(uuid) to anon, authenticated;

-- Network lookup is scoped to profiles the caller is allowed to see and returns safe columns only.
drop function if exists public.get_profile_network(uuid, boolean);
create function public.get_profile_network(p_user_id uuid, p_followers boolean)
returns table (
  id uuid,
  display_name text,
  username text,
  avatar_url text,
  cover_url text,
  bio text,
  location text,
  website text,
  skills text[],
  interests text[],
  country text,
  onboarded boolean,
  is_private boolean,
  created_at timestamptz,
  updated_at timestamptz,
  followers_count integer,
  following_count integer
)
language sql
stable
set search_path = ''
as $$
  select p.id, p.display_name, p.username, p.avatar_url, p.cover_url,
         p.bio, p.location, p.website, p.skills, p.interests, p.country,
         p.onboarded, p.is_private, p.created_at, p.updated_at,
         p.followers_count, p.following_count
  from public.profiles p
  join public.follows f
    on (
      (p_followers and f.following_id = p_user_id and f.follower_id = p.id)
      or
      (not p_followers and f.follower_id = p_user_id and f.following_id = p.id)
    )
  where private.is_profile_public_or_self(p_user_id)
    and private.is_profile_public_or_self(p.id)
  order by p.created_at desc;
$$;
revoke all on function public.get_profile_network(uuid, boolean) from public;
grant execute on function public.get_profile_network(uuid, boolean) to anon, authenticated;

-- Suggestions return the same safe public profile projection, never the table composite.
drop function if exists public.get_skill_based_profile_suggestions(text[], text[], integer);
create function public.get_skill_based_profile_suggestions(
  p_skill_names text[],
  p_interest_names text[],
  p_limit integer default 8
)
returns table (
  id uuid,
  display_name text,
  username text,
  avatar_url text,
  cover_url text,
  bio text,
  location text,
  website text,
  skills text[],
  interests text[],
  country text,
  onboarded boolean,
  is_private boolean,
  created_at timestamptz,
  updated_at timestamptz,
  followers_count integer,
  following_count integer
)
language sql
stable
set search_path = ''
as $$
  select p.id, p.display_name, p.username, p.avatar_url, p.cover_url,
         p.bio, p.location, p.website, p.skills, p.interests, p.country,
         p.onboarded, p.is_private, p.created_at, p.updated_at,
         p.followers_count, p.following_count
  from public.profiles p
  where (select auth.uid()) is not null
    and coalesce(cardinality(p_skill_names), 0) > 0
    and p.id <> (select auth.uid())
    and p.onboarded = true
    and not exists (
      select 1
      from public.follows f
      where f.follower_id = (select auth.uid())
        and f.following_id = p.id
    )
  order by
    (
      select count(distinct lower(btrim(candidate.skill)))
      from unnest(coalesce(p.skills, array[]::text[])) as candidate(skill)
      where exists (
        select 1 from unnest(coalesce(p_skill_names, array[]::text[])) as chosen(skill)
        where lower(btrim(chosen.skill)) = lower(btrim(candidate.skill))
      )
    ) desc,
    (
      select count(distinct lower(btrim(candidate.interest)))
      from unnest(coalesce(p.interests, array[]::text[])) as candidate(interest)
      where exists (
        select 1 from unnest(coalesce(p_interest_names, array[]::text[])) as chosen(interest)
        where lower(btrim(chosen.interest)) = lower(btrim(candidate.interest))
      )
    ) desc,
    p.created_at desc
  limit greatest(1, least(coalesce(p_limit, 8), 20));
$$;
revoke all on function public.get_skill_based_profile_suggestions(text[], text[], integer) from public, anon;
grant execute on function public.get_skill_based_profile_suggestions(text[], text[], integer) to authenticated;

-- Private-account relationship edges must not be enumerable by non-followers.
drop policy if exists "Follows are viewable by everyone" on public.follows;
create policy "Follows are viewable with profile privacy"
on public.follows
for select
to anon, authenticated
using (
  follower_id = (select auth.uid())
  or following_id = (select auth.uid())
  or (
    private.is_profile_public_or_self(follower_id)
    and private.is_profile_public_or_self(following_id)
  )
);

-- Direct follow inserts are only valid for public accounts. Private accounts require approval.
drop policy if exists "Users can follow" on public.follows;
create policy "Users can follow public accounts"
on public.follows
for insert
to authenticated
with check (
  follower_id = (select auth.uid())
  and follower_id <> following_id
  and private.is_profile_onboarded()
  and not private.accounts_are_blocked(follower_id, following_id)
  and exists (
    select 1
    from public.profiles target
    where target.id = following_id
      and target.is_private is false
      and target.onboarded is true
  )
);

-- Follow requests are created/responded to only through the guarded RPCs.
drop policy if exists "Users can create follow requests" on public.follow_requests;
drop policy if exists "Targets can update follow requests" on public.follow_requests;

create or replace function private.request_private_connection(p_target_id uuid)
returns uuid
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_requester_id uuid := (select auth.uid());
  request_id uuid;
begin
  if v_requester_id is null then
    raise exception 'Sign in to request a connection' using errcode = '42501';
  end if;
  if p_target_id is null or p_target_id = v_requester_id then
    raise exception 'Choose a valid account' using errcode = '22023';
  end if;
  if not private.is_profile_onboarded() then
    raise exception 'Complete your 16+ profile before connecting' using errcode = '42501';
  end if;
  if exists (
    select 1 from public.account_enforcements e
    where e.user_id = v_requester_id and e.status in ('suspended', 'permanent')
  ) then
    raise exception 'This account is restricted from connecting' using errcode = '42501';
  end if;
  if private.accounts_are_blocked(v_requester_id, p_target_id) then
    raise exception 'Blocked accounts cannot connect' using errcode = '42501';
  end if;
  if exists (
    select 1 from public.account_enforcements e
    where e.user_id = p_target_id and e.status in ('suspended', 'permanent')
  ) then
    raise exception 'This account cannot receive connection requests' using errcode = '42501';
  end if;
  if exists (
    select 1 from public.follows f
    where f.follower_id = v_requester_id and f.following_id = p_target_id
  ) then
    raise exception 'You are already connected to this account' using errcode = '23505';
  end if;
  if not exists (
    select 1 from public.profiles p
    where p.id = p_target_id
      and p.is_private is true
      and p.onboarded is true
      and p.date_of_birth is not null
      and public.is_16_plus(p.date_of_birth)
  ) then
    raise exception 'Connection requests are only for eligible private accounts' using errcode = '42501';
  end if;

  insert into public.follow_requests as existing_request (requester_id, target_id, status)
  values (v_requester_id, p_target_id, 'pending')
  on conflict (requester_id, target_id)
  do update set status = 'pending', updated_at = now()
  where existing_request.status = 'rejected'
  returning id into request_id;

  if request_id is null then
    select r.id into request_id
    from public.follow_requests r
    where r.requester_id = v_requester_id
      and r.target_id = p_target_id
      and r.status = 'pending'
    limit 1;
  end if;

  if request_id is null then
    raise exception 'This connection request has already been handled' using errcode = '23505';
  end if;

  return request_id;
end;
$$;
revoke all on function private.request_private_connection(uuid) from public, anon;
grant execute on function private.request_private_connection(uuid) to authenticated;

create or replace function public.request_private_connection(p_target_id uuid)
returns uuid
language sql
set search_path = ''
as $$
  select private.request_private_connection(p_target_id);
$$;
revoke all on function public.request_private_connection(uuid) from public, anon;
grant execute on function public.request_private_connection(uuid) to authenticated;

-- Keep request acceptance/rejection recipient-only and pending-only.
create or replace function private.accept_follow_request(p_request_id uuid)
returns void
language plpgsql
security definer
set search_path = ''
as $$
declare
  r public.follow_requests%rowtype;
begin
  select * into r from public.follow_requests where id = p_request_id for update;
  if not found then
    raise exception 'Request not found' using errcode = 'P0002';
  end if;
  if r.target_id is distinct from (select auth.uid()) and not private.is_moderator() then
    raise exception 'Only the recipient can accept' using errcode = '42501';
  end if;
  if r.status <> 'pending' then
    raise exception 'This connection request has already been handled' using errcode = 'P0002';
  end if;
  if private.accounts_are_blocked(r.requester_id, r.target_id) then
    raise exception 'Blocked accounts cannot connect' using errcode = '42501';
  end if;
  update public.follow_requests
  set status = 'accepted', updated_at = now()
  where id = p_request_id;
  insert into public.follows (follower_id, following_id)
  values (r.requester_id, r.target_id)
  on conflict do nothing;
end;
$$;
revoke all on function private.accept_follow_request(uuid) from public, anon;
grant execute on function private.accept_follow_request(uuid) to authenticated;

create or replace function private.reject_follow_request(p_request_id uuid)
returns void
language plpgsql
security definer
set search_path = ''
as $$
declare
  r public.follow_requests%rowtype;
begin
  select * into r from public.follow_requests where id = p_request_id for update;
  if not found then
    raise exception 'Request not found' using errcode = 'P0002';
  end if;
  if r.target_id is distinct from (select auth.uid()) and not private.is_moderator() then
    raise exception 'Only the recipient can reject' using errcode = '42501';
  end if;
  if r.status <> 'pending' then
    raise exception 'This connection request has already been handled' using errcode = 'P0002';
  end if;
  update public.follow_requests
  set status = 'rejected', updated_at = now()
  where id = p_request_id;
end;
$$;
revoke all on function private.reject_follow_request(uuid) from public, anon;
grant execute on function private.reject_follow_request(uuid) to authenticated;

create or replace function public.reject_follow_request(request_id uuid)
returns void
language sql
set search_path = ''
as $$
  select private.reject_follow_request(request_id);
$$;
revoke all on function public.reject_follow_request(uuid) from public, anon;
grant execute on function public.reject_follow_request(uuid) to authenticated;

create or replace function public.respond_private_connection(p_request_id uuid, p_accept boolean)
returns void
language plpgsql
set search_path = ''
as $$
begin
  if p_accept is null then
    raise exception 'Choose accept or decline' using errcode = '22023';
  end if;
  if p_accept then
    perform public.accept_follow_request(p_request_id);
  else
    perform public.reject_follow_request(p_request_id);
  end if;
end;
$$;
revoke all on function public.respond_private_connection(uuid, boolean) from public, anon;
grant execute on function public.respond_private_connection(uuid, boolean) to authenticated;

-- Migration-only privileged context for the protected moderation visibility backfill.
-- The setting is transaction-local and reset immediately after this update.
select set_config('request.jwt.claim.role', 'service_role', true);

-- Existing unreviewed media must not remain visible while the approval queue is pending.
update public.posts p
set moderation_hidden = true
from public.media_assets a
where a.post_id = p.id
  and a.status in ('pending', 'quarantined', 'rejected')
  and p.moderation_hidden is distinct from true;

select set_config('request.jwt.claim.role', '', true);

-- A participant may never add another person to an existing private conversation.
drop policy if exists "Conversation members can add participants" on public.conversation_participants;
create policy "Conversation members can add themselves"
on public.conversation_participants
for insert
to authenticated
with check (
  user_id = (select auth.uid())
  and private.is_profile_onboarded()
  and exists (
    select 1 from public.conversations conv
    where conv.id = conversation_id
      and (
        conv.created_by = (select auth.uid())
        or private.is_conversation_participant(conv.id)
      )
  )
);

notify pgrst, 'reload schema';
