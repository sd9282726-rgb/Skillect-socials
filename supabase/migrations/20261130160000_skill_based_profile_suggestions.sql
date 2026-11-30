drop function if exists public.get_skill_based_profile_suggestions(text[], integer);

create or replace function public.get_skill_based_profile_suggestions(
  p_skill_names text[],
  p_interest_names text[],
  p_limit integer default 8
)
returns setof public.profiles
language sql
stable
security invoker
set search_path = ''
as $function$
  select p.*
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
$function$;

revoke all on function public.get_skill_based_profile_suggestions(text[], text[], integer) from public, anon;
grant execute on function public.get_skill_based_profile_suggestions(text[], text[], integer) to authenticated, service_role;
