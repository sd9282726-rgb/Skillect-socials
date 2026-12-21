-- Skillect Locker provider-prefunding gate.
-- The owner's bank is never connected. Provider balances are read-only evidence
-- imported from provider balance/status APIs by trusted server-side code.
-- A zero/missing/stale balance fails closed and blocks payout execution.

create table if not exists private.creator_payout_provider_balances (
    provider text not null check (provider in ('decentro', 'payoneer')),
    currency text not null check (currency ~ '^[A-Z]{3}$'),
    available_balance_minor bigint not null check (available_balance_minor >= 0),
    provider_reference text not null,
    evidence_sha256 text not null check (evidence_sha256 ~ '^[0-9a-f]{64}$'),
    observed_at timestamptz not null,
    updated_at timestamptz not null default now(),
    primary key (provider, currency)
);

alter table private.creator_payout_provider_balances enable row level security;
revoke all on table private.creator_payout_provider_balances from public, anon, authenticated;
grant all on table private.creator_payout_provider_balances to service_role;

comment on table private.creator_payout_provider_balances is
    'Latest provider-reported prefunded balance only. Never populated from owner-entered transfer claims. Does not connect to or debit the owner bank.';

create or replace function public.record_creator_payout_provider_balance(
    p_provider text,
    p_currency text,
    p_available_balance_minor bigint,
    p_provider_reference text,
    p_evidence_sha256 text,
    p_observed_at timestamptz
)
returns void
language plpgsql
security definer
set search_path = ''
as $$
begin
    if coalesce(auth.role(), '') <> 'service_role' then
        raise exception 'Service role required';
    end if;
    if p_provider not in ('decentro', 'payoneer')
       or p_currency !~ '^[A-Z]{3}$'
       or p_available_balance_minor < 0
       or p_provider_reference is null
       or length(btrim(p_provider_reference)) not between 1 and 200
       or p_evidence_sha256 !~ '^[0-9a-f]{64}$'
       or p_observed_at is null
       or p_observed_at > now() + interval '2 minutes'
       or p_observed_at < now() - interval '15 minutes' then
        raise exception 'Invalid or stale provider balance evidence';
    end if;

    insert into private.creator_payout_provider_balances (
        provider, currency, available_balance_minor, provider_reference,
        evidence_sha256, observed_at, updated_at
    ) values (
        p_provider, p_currency, p_available_balance_minor, p_provider_reference,
        p_evidence_sha256, p_observed_at, now()
    )
    on conflict (provider, currency) do update
       set available_balance_minor = excluded.available_balance_minor,
           provider_reference = excluded.provider_reference,
           evidence_sha256 = excluded.evidence_sha256,
           observed_at = excluded.observed_at,
           updated_at = now()
     where excluded.observed_at >= private.creator_payout_provider_balances.observed_at;
end;
$$;

revoke all on function public.record_creator_payout_provider_balance(text, text, bigint, text, text, timestamptz) from public, anon, authenticated;
grant execute on function public.record_creator_payout_provider_balance(text, text, bigint, text, text, timestamptz) to service_role;

create or replace function public.get_creator_payout_provider_funding_readiness()
returns table (
    provider text,
    currency text,
    approved_and_inflight_minor bigint,
    provider_available_minor bigint,
    observed_at timestamptz,
    ready boolean
)
language sql
security definer
set search_path = ''
as $$
    with required as (
        select
            case when batch.payout_route = 'india_upi' then 'decentro' else 'payoneer' end as provider,
            batch.currency,
            sum(batch.total_amount_minor)::bigint as required_minor
        from private.creator_payout_batches batch
        where batch.status in ('approved', 'submitting', 'processing')
        group by 1, 2
    )
    select
        required.provider,
        required.currency,
        required.required_minor,
        coalesce(balance.available_balance_minor, 0)::bigint,
        balance.observed_at,
        coalesce(
            balance.observed_at >= now() - interval '15 minutes'
            and balance.observed_at <= now() + interval '2 minutes'
            and balance.available_balance_minor >= required.required_minor,
            false
        ) as ready
    from required
    left join private.creator_payout_provider_balances balance
      on balance.provider = required.provider
     and balance.currency = required.currency
    order by required.provider, required.currency;
$$;

revoke all on function public.get_creator_payout_provider_funding_readiness() from public, anon, authenticated;
grant execute on function public.get_creator_payout_provider_funding_readiness() to service_role;

comment on function public.get_creator_payout_provider_funding_readiness() is
    'Service-only fail-closed payout gate. Requires a fresh provider-reported prefunded balance covering approved and in-flight batches in the same currency. Does not initiate bank transfers.';
