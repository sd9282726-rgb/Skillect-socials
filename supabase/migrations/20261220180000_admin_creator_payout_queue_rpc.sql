-- Admin-only read API for the manual creator payout queue.
-- This deliberately returns operational fields only; it never returns payout credentials.
create or replace function public.admin_list_creator_payout_requests()
returns table (
    id uuid,
    creator_id uuid,
    payout_method text,
    amount_minor bigint,
    currency text,
    status text,
    requested_at timestamptz,
    processed_at timestamptz
)
language plpgsql
security definer
stable
set search_path = ''
as $$
begin
    if auth.uid() is null or not exists (
        select 1
          from public.profiles admin_profile
         where admin_profile.id = auth.uid()
           and coalesce(auth.jwt() -> 'app_metadata' ->> 'role', '') = 'admin'
           and not exists (
               select 1 from public.account_enforcements enforcement
                where enforcement.user_id = (select auth.uid())
           )
    ) then
        raise exception 'Only active administrators can view creator payout requests';
    end if;

    return query
    select payout.id, payout.creator_id, payout.payout_method,
           payout.amount_minor, payout.currency, payout.status,
           payout.requested_at, payout.processed_at
      from public.creator_payout_requests payout
     order by payout.requested_at asc;
end;
$$;

revoke all on function public.admin_list_creator_payout_requests() from public, anon;
grant execute on function public.admin_list_creator_payout_requests() to authenticated;

comment on function public.admin_list_creator_payout_requests() is
    'Returns the manual creator payout queue to active administrators only; no payout credentials are exposed and no transfer is initiated.';
