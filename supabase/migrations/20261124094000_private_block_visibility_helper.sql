-- Block-aware visibility helper used by story and profile RLS policies.
create or replace function private.is_blocked_between(p_other_user uuid)
returns boolean
language sql
stable
security definer
set search_path to ''
as $function$
  select auth.uid() is not null
    and exists (
      select 1
      from public.blocks b
      where (b.blocker_id = auth.uid() and b.blocked_id = p_other_user)
         or (b.blocker_id = p_other_user and b.blocked_id = auth.uid())
    );
$function$;

revoke all on function private.is_blocked_between(uuid) from public, anon;
grant execute on function private.is_blocked_between(uuid) to authenticated;
