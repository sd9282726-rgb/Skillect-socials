-- Admin read model for the Skillect Locker funding dashboard.
-- Read-only: it never initiates transfers or writes provider balances.

create or replace function public.admin_get_creator_payout_funding_dashboard()
returns table (
    provider text,
    currency text,
    eligible_creator_obligations_minor bigint,
    approved_and_inflight_minor bigint,
    provider_available_minor bigint,
    provider_balance_observed_at timestamptz,
    provider_balance_fresh boolean,
    funding_shortfall_minor bigint
)
language plpgsql
security definer
set search_path = ''
as $$
begin
    if not exists (
        select 1
          from public.profiles admin_profile
         where admin_profile.id = (select auth.uid())
           and coalesce(auth.jwt() -> 'app_metadata' ->> 'role', '') = 'admin'
           and not exists (
               select 1
                 from public.account_enforcements enforcement
                where enforcement.user_id = (select auth.uid())
           )
    ) then
        raise exception 'Only active administrators can view the payout funding dashboard';
    end if;

    return query
    with obligation_totals as (
        select
            case when obligation.payout_route = 'india_upi' then 'decentro' else 'payoneer' end as provider,
            obligation.currency,
            sum(obligation.amount_minor)::bigint as eligible_minor
        from private.creator_payout_obligations obligation
        where obligation.status in ('eligible', 'reserved', 'batched')
        group by 1, 2
    ),
    batch_totals as (
        select
            case when batch.payout_route = 'india_upi' then 'decentro' else 'payoneer' end as provider,
            batch.currency,
            sum(batch.total_amount_minor)::bigint as inflight_minor
        from private.creator_payout_batches batch
        where batch.status in ('approved', 'submitting', 'processing')
        group by 1, 2
    ),
    keys as (
        select provider, currency from obligation_totals
        union
        select provider, currency from batch_totals
        union
        select provider, currency from private.creator_payout_provider_balances
    )
    select
        keys.provider,
        keys.currency,
        coalesce(obligation_totals.eligible_minor, 0)::bigint,
        coalesce(batch_totals.inflight_minor, 0)::bigint,
        coalesce(balance.available_balance_minor, 0)::bigint,
        balance.observed_at,
        coalesce(
            balance.observed_at >= now() - interval '15 minutes'
            and balance.observed_at <= now() + interval '2 minutes',
            false
        ),
        greatest(
            coalesce(batch_totals.inflight_minor, 0) - coalesce(balance.available_balance_minor, 0),
            0
        )::bigint
    from keys
    left join obligation_totals using (provider, currency)
    left join batch_totals using (provider, currency)
    left join private.creator_payout_provider_balances balance using (provider, currency)
    order by keys.provider, keys.currency;
end;
$$;

revoke all on function public.admin_get_creator_payout_funding_dashboard() from public, anon;
grant execute on function public.admin_get_creator_payout_funding_dashboard() to authenticated;
