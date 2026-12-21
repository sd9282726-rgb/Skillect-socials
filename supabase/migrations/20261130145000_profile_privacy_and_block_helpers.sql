-- Normalize the original bootstrap profile columns and install the RLS helpers
-- required by later privacy, follow, and creator-safety migrations.

alter table public.profiles
  add column if not exists date_of_birth date,
  add column if not exists onboarded boolean not null default false,
  add column if not exists skills text[] not null default '{}'::text[],
  add column if not exists country text,
  add column if not exists location text,
  add column if not exists website text,
  add column if not exists email text;

do $backfill$
begin
  if exists (
    select 1 from information_schema.columns
    where table_schema = 'public'
      and table_name = 'profiles'
      and column_name = 'birth_date'
  ) then
    execute 'update public.profiles set date_of_birth = birth_date where date_of_birth is null';
  end if;
end
$backfill$;

do $profile_backfill$
begin
  if exists (
    select 1 from information_schema.columns
    where table_schema = 'public'
      and table_name = 'profiles'
      and column_name = 'country_code'
  ) then
    execute 'update public.profiles set country = country_code where country is null';
  end if;

  if exists (
    select 1 from information_schema.columns
    where table_schema = 'public'
      and table_name = 'profiles'
      and column_name = 'region_label'
  ) then
    execute 'update public.profiles set location = nullif(region_label, '''') where location is null';
  end if;
end
$profile_backfill$;

update public.profiles p
set skills = coalesce((
  select array_agg(s.name order by s.name)
  from public.user_skills us
  join public.skills s on s.id = us.skill_id
  where us.user_id = p.id
), '{}'::text[])
where cardinality(p.skills) = 0
  and exists (select 1 from public.user_skills us where us.user_id = p.id);

create or replace function public.profile_age_years(dob date)
returns integer
language sql
stable
set search_path to ''
as $function$
  select case
    when dob is null then null
    else pg_catalog.date_part('year', pg_catalog.age(current_date, dob))::integer
  end;
$function$;

create or replace function public.is_16_plus(dob date)
returns boolean
language sql
stable
set search_path to ''
as $function$
  select dob is not null and public.profile_age_years(dob) >= 16;
$function$;

grant execute on function public.profile_age_years(date) to anon, authenticated, service_role;
grant execute on function public.is_16_plus(date) to anon, authenticated, service_role;

create schema if not exists private;
revoke all on schema private from public;
grant usage on schema private to anon, authenticated, service_role;

create or replace function private.is_moderator()
returns boolean
language sql
stable
set search_path to ''
as $function$
  select coalesce(auth.jwt() -> 'app_metadata' ->> 'role', '') in ('moderator', 'admin');
$function$;
revoke all on function private.is_moderator() from public;
grant execute on function private.is_moderator() to anon, authenticated;

create or replace function private.accounts_are_blocked(a uuid, b uuid)
returns boolean
language sql
stable
security definer
set search_path to ''
as $function$
  select exists (
    select 1 from public.blocks
    where (blocker_id = a and blocked_id = b)
       or (blocker_id = b and blocked_id = a)
  );
$function$;
revoke all on function private.accounts_are_blocked(uuid, uuid) from public, anon;
grant execute on function private.accounts_are_blocked(uuid, uuid) to authenticated, service_role;

create or replace function private.is_profile_onboarded()
returns boolean
language sql
stable
security definer
set search_path to ''
as $function$
  select exists (
    select 1
    from public.profiles p
    where p.id = (select auth.uid())
      and p.onboarded is true
      and p.date_of_birth is not null
      and public.is_16_plus(p.date_of_birth)
  );
$function$;
revoke all on function private.is_profile_onboarded() from public, anon;
grant execute on function private.is_profile_onboarded() to authenticated, service_role;

-- Read markers are writable only by the authenticated participant whose
-- conversation is represented by the row.
drop policy if exists "Users create own conversation read markers"
  on public.conversation_reads;
create policy "Users create own conversation read markers"
  on public.conversation_reads
  for insert
  to authenticated
  with check (
    user_id = (select auth.uid())
    and private.is_conversation_participant(conversation_id)
    and private.is_profile_onboarded()
  );

drop policy if exists "Users update own conversation read markers"
  on public.conversation_reads;
create policy "Users update own conversation read markers"
  on public.conversation_reads
  for update
  to authenticated
  using (
    user_id = (select auth.uid())
    and private.is_conversation_participant(conversation_id)
  )
  with check (
    user_id = (select auth.uid())
    and private.is_conversation_participant(conversation_id)
  );
