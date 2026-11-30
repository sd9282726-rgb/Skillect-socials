-- Use Skillect's network language consistently for follow/connection events.
create or replace function public.notify_new_follow()
returns trigger
language plpgsql
security definer
set search_path = ''
as $function$
begin
  if new.follower_id <> new.following_id
     and not exists (
       select 1
       from public.user_preferences p
       where p.user_id = new.following_id
         and p.notify_follows = false
     ) then
    insert into public.notifications
      (user_id, actor_id, type, entity_type, entity_id, message)
    values
      (new.following_id, new.follower_id, 'follow', 'profile', new.follower_id, 'connected with you');
  end if;
  return new;
end;
$function$;

-- Normalize older rows so the Android notification renderer treats them as connections.
update public.notifications
set type = 'follow',
    message = 'connected with you'
where type = 'new_follower';

notify pgrst, 'reload schema';
