-- Align the bootstrap community schema with the current private-community contract.

alter table public.communities
  add column if not exists created_by uuid references public.profiles(id) on delete set null,
  add column if not exists member_count integer not null default 0,
  add column if not exists cover_url text,
  add column if not exists topics text[] not null default '{}'::text[],
  add column if not exists updated_at timestamptz not null default now();

do $community_backfill$
begin
  if exists (
    select 1 from information_schema.columns
    where table_schema = 'public'
      and table_name = 'communities'
      and column_name = 'creator_id'
  ) then
    execute 'update public.communities set created_by = creator_id where created_by is null';
  end if;

  if exists (
    select 1 from information_schema.columns
    where table_schema = 'public'
      and table_name = 'communities'
      and column_name = 'members_count'
  ) then
    execute 'update public.communities set member_count = members_count where member_count = 0';
  end if;
end
$community_backfill$;

alter table public.community_members
  add column if not exists status text not null default 'active'
  check (status in ('active', 'pending'));

create or replace function private.is_active_community_member(_community_id uuid)
returns boolean
language sql
stable
security definer
set search_path to ''
as $function$
  select exists (
    select 1
    from public.community_members cm
    where cm.community_id = _community_id
      and cm.user_id = auth.uid()
      and cm.status = 'active'
  );
$function$;

revoke all on function private.is_active_community_member(uuid) from public;
grant execute on function private.is_active_community_member(uuid) to anon, authenticated;
