alter table public.user_preferences
  add column if not exists notify_likes boolean not null default true,
  add column if not exists notify_comments boolean not null default true,
  add column if not exists notify_messages boolean not null default true;

-- Preserve existing combined likes/comments opt-outs during the split.
update public.user_preferences
set notify_likes = notify_likes_comments,
    notify_comments = notify_likes_comments;

alter table public.user_preferences enable row level security;

drop policy if exists user_preferences_owner_select on public.user_preferences;
create policy user_preferences_owner_select
on public.user_preferences
for select
to authenticated
using (user_id = (select auth.uid()));

drop policy if exists user_preferences_owner_insert on public.user_preferences;
create policy user_preferences_owner_insert
on public.user_preferences
for insert
to authenticated
with check (user_id = (select auth.uid()));

drop policy if exists user_preferences_owner_update on public.user_preferences;
create policy user_preferences_owner_update
on public.user_preferences
for update
to authenticated
using (user_id = (select auth.uid()))
with check (user_id = (select auth.uid()));

create or replace function public.upsert_my_notification_preferences(
  p_notify_likes boolean,
  p_notify_comments boolean,
  p_notify_messages boolean,
  p_notify_community_updates boolean
)
returns void
language plpgsql
security invoker
set search_path = ''
as $function$
declare
  v_me uuid := auth.uid();
begin
  if v_me is null then
    raise exception 'Authentication required.';
  end if;

  insert into public.user_preferences (
    user_id,
    notify_likes_comments,
    notify_likes,
    notify_comments,
    notify_messages,
    notify_community_updates,
    updated_at
  )
  values (
    v_me,
    coalesce(p_notify_likes, true) and coalesce(p_notify_comments, true),
    coalesce(p_notify_likes, true),
    coalesce(p_notify_comments, true),
    coalesce(p_notify_messages, true),
    coalesce(p_notify_community_updates, true),
    now()
  )
  on conflict (user_id) do update
    set notify_likes_comments = excluded.notify_likes_comments,
        notify_likes = excluded.notify_likes,
        notify_comments = excluded.notify_comments,
        notify_messages = excluded.notify_messages,
        notify_community_updates = excluded.notify_community_updates,
        updated_at = now();
end;
$function$;

revoke all on function public.upsert_my_notification_preferences(boolean, boolean, boolean, boolean) from public, anon;
grant execute on function public.upsert_my_notification_preferences(boolean, boolean, boolean, boolean) to authenticated;

create or replace function public.notify_post_like()
returns trigger
language plpgsql
security definer
set search_path = ''
as $function$
declare
  post_author uuid;
begin
  select author_id into post_author
  from public.posts
  where id = new.post_id;

  if post_author is not null
     and post_author <> new.user_id
     and not exists (
       select 1
       from public.user_preferences p
       where p.user_id = post_author
         and p.notify_likes = false
     ) then
    insert into public.notifications (user_id, actor_id, type, entity_type, entity_id, message)
    values (post_author, new.user_id, 'post_like', 'post', new.post_id, 'liked your post');
  end if;
  return new;
end;
$function$;

create or replace function public.notify_post_comment()
returns trigger
language plpgsql
security definer
set search_path = ''
as $function$
declare
  post_author uuid;
begin
  select author_id into post_author
  from public.posts
  where id = new.post_id;

  if post_author is not null
     and post_author <> new.author_id
     and not exists (
       select 1
       from public.user_preferences p
       where p.user_id = post_author
         and p.notify_comments = false
     ) then
    insert into public.notifications (user_id, actor_id, type, entity_type, entity_id, message)
    values (post_author, new.author_id, 'post_comment', 'post', new.post_id, 'commented on your post');
  end if;
  return new;
end;
$function$;

create or replace function private.notify_new_message()
returns trigger
language plpgsql
security definer
set search_path = ''
as $function$
declare
  participant uuid;
begin
  for participant in
    select cp.user_id
    from public.conversation_participants cp
    where cp.conversation_id = new.conversation_id
      and cp.user_id <> new.sender_id
      and not exists (
        select 1
        from public.user_preferences p
        where p.user_id = cp.user_id
          and p.notify_messages = false
      )
  loop
    insert into public.notifications(user_id,actor_id,type,entity_type,entity_id,message)
    values(participant,new.sender_id,'new_message','conversation',new.conversation_id,'sent you a message');
  end loop;
  return new;
end;
$function$;
