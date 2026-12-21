-- Private account connection requests and persisted DM audience preferences.
alter table public.user_preferences
  add column if not exists message_privacy text not null default 'everyone';
alter table public.user_preferences
  drop constraint if exists user_preferences_message_privacy_check;
alter table public.user_preferences
  add constraint user_preferences_message_privacy_check
  check (message_privacy in ('everyone', 'mutual_connections', 'nobody'));

update public.user_preferences
set message_privacy = case
  when allow_message_requests = false then 'nobody'
  when message_privacy = 'following' then 'mutual_connections'
  else message_privacy
end;

comment on column public.user_preferences.message_privacy is
  'Who may message this account: everyone, mutual_connections (both follow each other), nobody.';

create or replace function public.request_private_connection(p_target_id uuid)
returns uuid
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_request_id uuid;
  v_actor uuid := auth.uid();
begin
  if v_actor is null then raise exception 'Sign in required' using errcode='42501'; end if;
  if p_target_id = v_actor then raise exception 'Cannot connect to yourself'; end if;
  if not exists (
    select 1 from public.profiles target_profile
    where target_profile.id = p_target_id
      and target_profile.is_private = true
      and target_profile.account_status = 'active'
  ) then
    raise exception 'Connection requests are available only for active private profiles';
  end if;
  if private.accounts_are_blocked(v_actor, p_target_id) then
    raise exception 'Blocked accounts cannot connect' using errcode='42501';
  end if;
  if exists (select 1 from public.follows where follower_id=v_actor and following_id=p_target_id) then
    return null;
  end if;
  insert into public.follow_requests(requester_id,target_id,status)
  values(v_actor,p_target_id,'pending')
  on conflict(requester_id,target_id) do update
    set status='pending', updated_at=now()
    where public.follow_requests.status in ('rejected','accepted')
  returning id into v_request_id;
  if v_request_id is null then
    select id into v_request_id from public.follow_requests
    where requester_id=v_actor and target_id=p_target_id and status='pending';
  end if;
  return v_request_id;
end;
$$;
revoke all on function public.request_private_connection(uuid) from public;
grant execute on function public.request_private_connection(uuid) to authenticated;

create or replace function public.respond_private_connection(p_request_id uuid,p_accept boolean)
returns void
language plpgsql
security definer
set search_path = ''
as $$
declare
  r public.follow_requests%rowtype;
begin
  select * into r from public.follow_requests where id=p_request_id for update;
  if not found or r.target_id is distinct from auth.uid() then
    raise exception 'Connection request not found' using errcode='42501';
  end if;
  if p_accept is null then raise exception 'A response choice is required'; end if;
  if r.status <> 'pending' then raise exception 'Request already handled'; end if;
  if p_accept then
    perform private.accept_follow_request(p_request_id);
  else
    update public.follow_requests set status='rejected',updated_at=now() where id=p_request_id;
    insert into public.notifications(user_id,actor_id,type,entity_type,entity_id,message)
    values(r.requester_id,auth.uid(),'connection_request_rejected','profile',auth.uid(),'declined your connection request');
  end if;
end;
$$;
revoke all on function public.respond_private_connection(uuid,boolean) from public;
grant execute on function public.respond_private_connection(uuid,boolean) to authenticated;

create or replace function private.notify_private_connection_request()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
  if new.status='pending' then
    insert into public.notifications(user_id,actor_id,type,entity_type,entity_id,message)
    values(new.target_id,new.requester_id,'connection_request','follow_request',new.id,'sent you a connection request');
  end if;
  return new;
end;
$$;
drop trigger if exists notify_private_connection_request on public.follow_requests;
create trigger notify_private_connection_request
after insert on public.follow_requests
for each row execute function private.notify_private_connection_request();

create or replace function private.notify_private_connection_accepted()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
  if old.status='pending' and new.status='accepted' then
    insert into public.notifications(user_id,actor_id,type,entity_type,entity_id,message)
    values(new.requester_id,new.target_id,'connection_request_accepted','profile',new.target_id,'accepted your connection request');
  end if;
  return new;
end;
$$;
drop trigger if exists notify_private_connection_accepted on public.follow_requests;
create trigger notify_private_connection_accepted
after update of status on public.follow_requests
for each row execute function private.notify_private_connection_accepted();
