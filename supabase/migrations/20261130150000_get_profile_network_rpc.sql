create or replace function public.get_profile_network(
  p_user_id uuid,
  p_followers boolean
)
returns setof public.profiles
language sql
stable
security invoker
set search_path = ''
as $function$
  select p.*
  from public.profiles p
  join public.follows f
    on (
      (p_followers and f.following_id = p_user_id and f.follower_id = p.id)
      or
      (not p_followers and f.follower_id = p_user_id and f.following_id = p.id)
    )
  order by p.created_at desc;
$function$;

revoke all on function public.get_profile_network(uuid, boolean) from public, anon;
grant execute on function public.get_profile_network(uuid, boolean) to authenticated, service_role;
