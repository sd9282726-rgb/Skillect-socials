-- Ensure the preference table exists before applying the legacy DM privacy column.
-- Later migrations add/secure the remaining notification and privacy settings.
create table if not exists public.user_preferences (
  user_id uuid primary key references public.profiles(id) on delete cascade,
  allow_message_requests boolean not null default true,
  notify_likes_comments boolean not null default true,
  notify_follows boolean not null default true,
  notify_community_updates boolean not null default true,
  reduced_motion boolean not null default false,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

alter table public.user_preferences enable row level security;
revoke all on public.user_preferences from anon;
grant select, insert, update on public.user_preferences to authenticated;

drop policy if exists user_preferences_owner on public.user_preferences;
create policy user_preferences_owner
on public.user_preferences
for all
to authenticated
using (user_id = (select auth.uid()))
with check (user_id = (select auth.uid()));

-- Expand DM privacy beyond allow_message_requests boolean.
-- Values: everyone | following | nobody

alter table public.user_preferences
  add column if not exists message_privacy text not null default 'everyone';

alter table public.user_preferences
  drop constraint if exists user_preferences_message_privacy_check;

alter table public.user_preferences
  add constraint user_preferences_message_privacy_check
  check (message_privacy in ('everyone', 'following', 'nobody'));

update public.user_preferences
set message_privacy = case
  when allow_message_requests is false then 'nobody'
  else 'everyone'
end
where message_privacy = 'everyone' and allow_message_requests is false;

comment on column public.user_preferences.message_privacy is
  'Who may start a DM: everyone, following (recipient follows sender), nobody';
