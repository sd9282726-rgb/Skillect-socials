-- Transactional creator payout batch preparation.
-- Source-only: no provider submission, payout approval, or settlement is performed.
-- An active admin or trusted worker may prepare batches; a separate manual or policy-based approval step follows.
-- Provider corridors are disabled until Skillect has completed provider onboarding and
-- explicitly enabled each supported country/currency pair.

create table if not exists private.creator_payout_corridors (
    provider text not null check (provider in ('decentro', 'payoneer')),
    country_code text not null check (country_code ~ '^[A-Z]{2}$'),
    currency text not null check (currency ~ '^[A-Z]{3}$'),
    enabled boolean not null default false,
    minimum_amount_minor bigint not null default 1 check (minimum_amount_minor > 0),
    maximum_amount_minor bigint check (maximum_amount_minor is null or maximum_amount_minor >= minimum_amount_minor),
    updated_at timestamptz not null default now(),
    primary key (provider, country_code, currency),
    constraint creator_payout_corridor_route_shape check (
        (provider = 'decentro' and country_code = 'IN' and currency = 'INR')
        or (provider = 'payoneer' and country_code <> 'IN')
    )
);

alter table private.creator_payout_corridors enable row level security;
revoke all on table private.creator_payout_corridors from public, anon, authenticated;
grant all on table private.creator_payout_corridors to service_role;

comment on table private.creator_payout_corridors is
    'Server-controlled payout allowlist. All corridors start disabled and require explicit provider onboarding/configuration before batch preparation.';

create table if not exists private.creator_payout_preparation_attempts (
    creator_id uuid not null references auth.users(id) on delete cascade,
    currency text not null check (currency ~ '^[A-Z]{3}create or replace function public.prepare_creator_payout_batches()
returns table (
    prepared_batch_id uuid,
    payout_route text,
    currency text,
    item_count integer,
    total_amount_minor bigint
)
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_candidate record;
    v_earning record;
    v_creator_profile record;
    v_country text;
    v_route text;
    v_provider text;
    v_minimum bigint;
    v_maximum bigint;
    v_source_ids uuid[];
    v_amount bigint;
    v_obligation_id uuid;
    v_new_batch_id uuid;
    v_batch record;
    v_started_at timestamptz := transaction_timestamp();
begin
    if coalesce(auth.role(), '') <> 'service_role'
       and (
           auth.uid() is null or not exists (
               select 1
                 from public.profiles admin_profile
                where admin_profile.id = auth.uid()
                  and coalesce(auth.jwt() -> 'app_metadata' ->> 'role', '') = 'admin'
                  and not exists (
                      select 1
                        from public.account_enforcements enforcement
                       where enforcement.user_id = (select auth.uid())
                  )
           )
       ) then
        raise exception 'Only active administrators or the trusted payout worker can prepare creator payout batches';
    end if;

    -- Serialize batch preparation so two admins cannot allocate the same ledger entries.
    perform pg_advisory_xact_lock(hashtext('skillect_creator_payout_batch_preparation'));

    for v_candidate in
        select distinct earning.creator_id, earning.currency
          from public.creator_earning_entries earning
          join public.profiles profile
            on profile.id = earning.creator_id
          join public.creator_monetization_verifications verification
            on verification.creator_id = earning.creator_id
           and verification.verification_status = 'verified_18_plus'
           and verification.age_verified_at is not null
          join public.creator_payout_country_verifications country
            on country.creator_id = earning.creator_id
           and country.verification_status = 'verified'
           and country.verified_at is not null
          join private.creator_payout_corridors corridor
            on corridor.provider = case when country.country_code = 'IN' then 'decentro' else 'payoneer' end
           and corridor.country_code = country.country_code
           and corridor.currency = earning.currency
           and corridor.enabled = true
         where earning.earning_source = 'platform_reward'
           and earning.entry_kind = 'credit'
           and earning.balance_status = 'available'
           and coalesce(profile.onboarded, false)
           and profile.date_of_birth is not null
           and profile.date_of_birth <= (current_date - interval '18 years')::date
           and not exists (
               select 1 from public.account_enforcements enforcement
                where enforcement.user_id = earning.creator_id
           )
           and not exists (
               select 1 from private.creator_payout_preparation_attempts attempt
                where attempt.creator_id = earning.creator_id
                  and attempt.currency = earning.currency
                  and attempt.last_attempt_at > now() - interval '30 minutes'
           )
           and not exists (
               select 1 from private.creator_payout_obligations allocated
                where earning.id = any(allocated.source_ledger_entry_ids)
           )
           and not exists (
               select 1
                 from public.creator_earning_entries payout_debit
                where payout_debit.creator_id = earning.creator_id
                  and payout_debit.currency = earning.currency
                  and payout_debit.earning_source = 'payout'
                  and payout_debit.entry_kind = 'debit'
                  and not exists (
                      select 1 from private.creator_payout_batch_items batch_item
                       where batch_item.id = payout_debit.source_id
                  )
           )
           and (
               (country.country_code = 'IN' and exists (
                   select 1 from private.creator_upi_payout_destinations destination
                    where destination.creator_id = earning.creator_id
               ))
               or
               (country.country_code <> 'IN' and exists (
                   select 1 from private.creator_payoneer_payees payee
                    where payee.creator_id = earning.creator_id
                      and payee.country_code = country.country_code
                      and payee.onboarding_status = 'active'
               ))
           )
           and (
               select coalesce(sum(eligible_credit.amount_minor), 0)::bigint
                 from public.creator_earning_entries eligible_credit
                where eligible_credit.creator_id = earning.creator_id
                  and eligible_credit.currency = earning.currency
                  and eligible_credit.earning_source = 'platform_reward'
                  and eligible_credit.entry_kind = 'credit'
                  and eligible_credit.balance_status = 'available'
                  and (corridor.maximum_amount_minor is null
                       or eligible_credit.amount_minor <= corridor.maximum_amount_minor)
                  and not exists (
                      select 1 from private.creator_payout_obligations allocated
                       where eligible_credit.id = any(allocated.source_ledger_entry_ids)
                  )
           ) >= corridor.minimum_amount_minor
         order by earning.creator_id, earning.currency
         limit 10
    loop
        -- Lock the profile row while eligibility is evaluated and the obligation is created.
        select profile.id, profile.date_of_birth, profile.onboarded
          into v_creator_profile
          from public.profiles profile
         where profile.id = v_candidate.creator_id
         for update;

        if not found
           or not coalesce(v_creator_profile.onboarded, false)
           or v_creator_profile.date_of_birth is null
           or v_creator_profile.date_of_birth > (current_date - interval '18 years')::date
           or exists (
               select 1 from public.account_enforcements enforcement
                where enforcement.user_id = v_candidate.creator_id
           )
           or not exists (
               select 1
                 from public.creator_monetization_verifications verification
                where verification.creator_id = v_candidate.creator_id
                  and verification.verification_status = 'verified_18_plus'
                  and verification.age_verified_at is not null
           ) then
            continue;
        end if;

        select country.country_code
          into v_country
          from public.creator_payout_country_verifications country
         where country.creator_id = v_candidate.creator_id
           and country.verification_status = 'verified'
           and country.verified_at is not null;

        if v_country is null then
            continue;
        elsif v_country = 'IN' then
            v_route := 'india_upi';
            v_provider := 'decentro';
            if not exists (
                select 1 from private.creator_upi_payout_destinations destination
                 where destination.creator_id = v_candidate.creator_id
            ) then
                continue;
            end if;
        else
            v_route := 'international_payoneer';
            v_provider := 'payoneer';
            if not exists (
                select 1 from private.creator_payoneer_payees payee
                 where payee.creator_id = v_candidate.creator_id
                   and payee.country_code = v_country
                   and payee.onboarding_status = 'active'
            ) then
                continue;
            end if;
        end if;

        -- Never silently net historical manual/legacy payouts against new credits:
        -- their source allocation is ambiguous. New batch debits must reference a
        -- batch_item id so later rewards can be safely distinguished.
        if exists (
            select 1
              from public.creator_earning_entries payout_debit
             where payout_debit.creator_id = v_candidate.creator_id
               and payout_debit.currency = v_candidate.currency
               and payout_debit.earning_source = 'payout'
               and payout_debit.entry_kind = 'debit'
               and not exists (
                   select 1
                     from private.creator_payout_batch_items batch_item
                    where batch_item.id = payout_debit.source_id
               )
        ) then
            continue;
        end if;

        select corridor.minimum_amount_minor, corridor.maximum_amount_minor
          into v_minimum, v_maximum
          from private.creator_payout_corridors corridor
         where corridor.provider = v_provider
           and corridor.country_code = v_country
           and corridor.currency = v_candidate.currency
           and corridor.enabled = true;

        if not found then
            continue;
        end if;

        -- Select whole ledger credits that fit within the provider's per-transfer
        -- maximum. Oversized credits remain unallocated; they never get split silently.
        v_source_ids := '{}'::uuid[];
        v_amount := 0;
        for v_earning in
            select earning.id, earning.amount_minor
              from public.creator_earning_entries earning
             where earning.creator_id = v_candidate.creator_id
               and earning.currency = v_candidate.currency
               and earning.earning_source = 'platform_reward'
               and earning.entry_kind = 'credit'
               and earning.balance_status = 'available'
               and (v_maximum is null or earning.amount_minor <= v_maximum)
               and not exists (
                   select 1
                     from private.creator_payout_obligations obligation
                    where earning.id = any(obligation.source_ledger_entry_ids)
               )
             order by earning.amount_minor desc, earning.created_at, earning.id
        loop
            if v_maximum is null or v_amount + v_earning.amount_minor <= v_maximum then
                v_source_ids := array_append(v_source_ids, v_earning.id);
                v_amount := v_amount + v_earning.amount_minor;
            end if;
        end loop;

        if coalesce(cardinality(v_source_ids), 0) = 0 or v_amount < v_minimum then
            insert into private.creator_payout_preparation_attempts (creator_id, currency, last_attempt_at)
            values (v_candidate.creator_id, v_candidate.currency, now())
            on conflict (creator_id, currency) do update
               set last_attempt_at = excluded.last_attempt_at;
            continue;
        end if;

        insert into private.creator_payout_obligations (
            creator_id, payout_route, country_code, currency, amount_minor,
            status, source_ledger_entry_ids, created_at, updated_at
        )
        values (
            v_candidate.creator_id, v_route, v_country, v_candidate.currency,
            v_amount, 'eligible', v_source_ids, now(), now()
        )
        returning id into v_obligation_id;
    end loop;

    -- Create one reviewable batch per provider route and currency for this run.
    for v_batch in
        select distinct obligation.payout_route, obligation.currency
          from private.creator_payout_obligations obligation
         where obligation.created_at >= v_started_at
           and obligation.status = 'eligible'
         order by obligation.payout_route, obligation.currency
    loop
        insert into private.creator_payout_batches (
            payout_route, currency, status, created_by, created_at
        )
        values (
            v_batch.payout_route, v_batch.currency,
            'awaiting_admin_approval', auth.uid(), now()
        )
        returning id into v_new_batch_id;

        insert into private.creator_payout_batch_items (
            batch_id, obligation_id, creator_id, amount_minor, currency,
            client_reference_id, status
        )
        select
            v_new_batch_id,
            obligation.id,
            obligation.creator_id,
            obligation.amount_minor,
            obligation.currency,
            'SKL' || upper(replace(gen_random_uuid()::text, '-', '')),
            'prepared'
          from private.creator_payout_obligations obligation
         where obligation.created_at >= v_started_at
           and obligation.status = 'eligible'
           and obligation.payout_route = v_batch.payout_route
           and obligation.currency = v_batch.currency;

        update private.creator_payout_obligations obligation
           set status = 'batched',
               updated_at = now()
         where obligation.created_at >= v_started_at
           and obligation.status = 'eligible'
           and obligation.payout_route = v_batch.payout_route
           and obligation.currency = v_batch.currency;

        update private.creator_payout_batches payout_batch
           set item_count = (
                   select count(*)::integer
                     from private.creator_payout_batch_items item
                    where item.batch_id = v_new_batch_id
               ),
               total_amount_minor = (
                   select coalesce(sum(item.amount_minor), 0)::bigint
                     from private.creator_payout_batch_items item
                    where item.batch_id = v_new_batch_id
               )
         where payout_batch.id = v_new_batch_id;

        return query
        select payout_batch.id, payout_batch.payout_route, payout_batch.currency,
               payout_batch.item_count, payout_batch.total_amount_minor
          from private.creator_payout_batches payout_batch
         where payout_batch.id = v_new_batch_id;
    end loop;
end;
$$;

revoke all on function public.prepare_creator_payout_batches() from public, anon;
grant execute on function public.prepare_creator_payout_batches() to authenticated, service_role;

comment on function public.prepare_creator_payout_batches() is
    'Creates review-only payout batches from unallocated platform reward credits for verified, unrestricted, adult creators with active provider destinations and an explicitly enabled corridor. Does not approve or submit payments.';
),
    last_attempt_at timestamptz not null default now(),
    primary key (creator_id, currency)
);

alter table private.creator_payout_preparation_attempts enable row level security;
revoke all on table private.creator_payout_preparation_attempts from public, anon, authenticated;
grant all on table private.creator_payout_preparation_attempts to service_role;

create or replace function public.prepare_creator_payout_batches()
returns table (
    prepared_batch_id uuid,
    payout_route text,
    currency text,
    item_count integer,
    total_amount_minor bigint
)
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_candidate record;
    v_earning record;
    v_creator_profile record;
    v_country text;
    v_route text;
    v_provider text;
    v_minimum bigint;
    v_maximum bigint;
    v_source_ids uuid[];
    v_amount bigint;
    v_obligation_id uuid;
    v_new_batch_id uuid;
    v_batch record;
    v_started_at timestamptz := transaction_timestamp();
begin
    if coalesce(auth.role(), '') <> 'service_role'
       and (
           auth.uid() is null or not exists (
               select 1
                 from public.profiles admin_profile
                where admin_profile.id = auth.uid()
                  and coalesce(auth.jwt() -> 'app_metadata' ->> 'role', '') = 'admin'
                  and not exists (
                      select 1
                        from public.account_enforcements enforcement
                       where enforcement.user_id = (select auth.uid())
                  )
           )
       ) then
        raise exception 'Only active administrators or the trusted payout worker can prepare creator payout batches';
    end if;

    -- Serialize batch preparation so two admins cannot allocate the same ledger entries.
    perform pg_advisory_xact_lock(hashtext('skillect_creator_payout_batch_preparation'));

    for v_candidate in
        select distinct earning.creator_id, earning.currency
          from public.creator_earning_entries earning
          join public.profiles profile
            on profile.id = earning.creator_id
          join public.creator_monetization_verifications verification
            on verification.creator_id = earning.creator_id
           and verification.verification_status = 'verified_18_plus'
           and verification.age_verified_at is not null
          join public.creator_payout_country_verifications country
            on country.creator_id = earning.creator_id
           and country.verification_status = 'verified'
           and country.verified_at is not null
          join private.creator_payout_corridors corridor
            on corridor.provider = case when country.country_code = 'IN' then 'decentro' else 'payoneer' end
           and corridor.country_code = country.country_code
           and corridor.currency = earning.currency
           and corridor.enabled = true
         where earning.earning_source = 'platform_reward'
           and earning.entry_kind = 'credit'
           and earning.balance_status = 'available'
           and coalesce(profile.onboarded, false)
           and profile.date_of_birth is not null
           and profile.date_of_birth <= (current_date - interval '18 years')::date
           and not exists (
               select 1 from public.account_enforcements enforcement
                where enforcement.user_id = earning.creator_id
           )
           and not exists (
               select 1 from private.creator_payout_obligations allocated
                where earning.id = any(allocated.source_ledger_entry_ids)
           )
           and not exists (
               select 1
                 from public.creator_earning_entries payout_debit
                where payout_debit.creator_id = earning.creator_id
                  and payout_debit.currency = earning.currency
                  and payout_debit.earning_source = 'payout'
                  and payout_debit.entry_kind = 'debit'
                  and not exists (
                      select 1 from private.creator_payout_batch_items batch_item
                       where batch_item.id = payout_debit.source_id
                  )
           )
           and (
               (country.country_code = 'IN' and exists (
                   select 1 from private.creator_upi_payout_destinations destination
                    where destination.creator_id = earning.creator_id
               ))
               or
               (country.country_code <> 'IN' and exists (
                   select 1 from private.creator_payoneer_payees payee
                    where payee.creator_id = earning.creator_id
                      and payee.country_code = country.country_code
                      and payee.onboarding_status = 'active'
               ))
           )
           and (
               select coalesce(sum(eligible_credit.amount_minor), 0)::bigint
                 from public.creator_earning_entries eligible_credit
                where eligible_credit.creator_id = earning.creator_id
                  and eligible_credit.currency = earning.currency
                  and eligible_credit.earning_source = 'platform_reward'
                  and eligible_credit.entry_kind = 'credit'
                  and eligible_credit.balance_status = 'available'
                  and (corridor.maximum_amount_minor is null
                       or eligible_credit.amount_minor <= corridor.maximum_amount_minor)
                  and not exists (
                      select 1 from private.creator_payout_obligations allocated
                       where eligible_credit.id = any(allocated.source_ledger_entry_ids)
                  )
           ) >= corridor.minimum_amount_minor
         order by earning.creator_id, earning.currency
         limit 10
    loop
        -- Lock the profile row while eligibility is evaluated and the obligation is created.
        select profile.id, profile.date_of_birth, profile.onboarded
          into v_creator_profile
          from public.profiles profile
         where profile.id = v_candidate.creator_id
         for update;

        if not found
           or not coalesce(v_creator_profile.onboarded, false)
           or v_creator_profile.date_of_birth is null
           or v_creator_profile.date_of_birth > (current_date - interval '18 years')::date
           or exists (
               select 1 from public.account_enforcements enforcement
                where enforcement.user_id = v_candidate.creator_id
           )
           or not exists (
               select 1
                 from public.creator_monetization_verifications verification
                where verification.creator_id = v_candidate.creator_id
                  and verification.verification_status = 'verified_18_plus'
                  and verification.age_verified_at is not null
           ) then
            continue;
        end if;

        select country.country_code
          into v_country
          from public.creator_payout_country_verifications country
         where country.creator_id = v_candidate.creator_id
           and country.verification_status = 'verified'
           and country.verified_at is not null;

        if v_country is null then
            continue;
        elsif v_country = 'IN' then
            v_route := 'india_upi';
            v_provider := 'decentro';
            if not exists (
                select 1 from private.creator_upi_payout_destinations destination
                 where destination.creator_id = v_candidate.creator_id
            ) then
                continue;
            end if;
        else
            v_route := 'international_payoneer';
            v_provider := 'payoneer';
            if not exists (
                select 1 from private.creator_payoneer_payees payee
                 where payee.creator_id = v_candidate.creator_id
                   and payee.country_code = v_country
                   and payee.onboarding_status = 'active'
            ) then
                continue;
            end if;
        end if;

        -- Never silently net historical manual/legacy payouts against new credits:
        -- their source allocation is ambiguous. New batch debits must reference a
        -- batch_item id so later rewards can be safely distinguished.
        if exists (
            select 1
              from public.creator_earning_entries payout_debit
             where payout_debit.creator_id = v_candidate.creator_id
               and payout_debit.currency = v_candidate.currency
               and payout_debit.earning_source = 'payout'
               and payout_debit.entry_kind = 'debit'
               and not exists (
                   select 1
                     from private.creator_payout_batch_items batch_item
                    where batch_item.id = payout_debit.source_id
               )
        ) then
            continue;
        end if;

        select corridor.minimum_amount_minor, corridor.maximum_amount_minor
          into v_minimum, v_maximum
          from private.creator_payout_corridors corridor
         where corridor.provider = v_provider
           and corridor.country_code = v_country
           and corridor.currency = v_candidate.currency
           and corridor.enabled = true;

        if not found then
            continue;
        end if;

        -- Select whole ledger credits that fit within the provider's per-transfer
        -- maximum. Oversized credits remain unallocated; they never get split silently.
        v_source_ids := '{}'::uuid[];
        v_amount := 0;
        for v_earning in
            select earning.id, earning.amount_minor
              from public.creator_earning_entries earning
             where earning.creator_id = v_candidate.creator_id
               and earning.currency = v_candidate.currency
               and earning.earning_source = 'platform_reward'
               and earning.entry_kind = 'credit'
               and earning.balance_status = 'available'
               and (v_maximum is null or earning.amount_minor <= v_maximum)
               and not exists (
                   select 1
                     from private.creator_payout_obligations obligation
                    where earning.id = any(obligation.source_ledger_entry_ids)
               )
             order by earning.created_at, earning.id
        loop
            if v_maximum is null or v_amount + v_earning.amount_minor <= v_maximum then
                v_source_ids := array_append(v_source_ids, v_earning.id);
                v_amount := v_amount + v_earning.amount_minor;
            end if;
        end loop;

        if coalesce(cardinality(v_source_ids), 0) = 0 or v_amount < v_minimum then
            continue;
        end if;

        insert into private.creator_payout_obligations (
            creator_id, payout_route, country_code, currency, amount_minor,
            status, source_ledger_entry_ids, created_at, updated_at
        )
        values (
            v_candidate.creator_id, v_route, v_country, v_candidate.currency,
            v_amount, 'eligible', v_source_ids, now(), now()
        )
        returning id into v_obligation_id;
    end loop;

    -- Create one reviewable batch per provider route and currency for this run.
    for v_batch in
        select distinct obligation.payout_route, obligation.currency
          from private.creator_payout_obligations obligation
         where obligation.created_at >= v_started_at
           and obligation.status = 'eligible'
         order by obligation.payout_route, obligation.currency
    loop
        insert into private.creator_payout_batches (
            payout_route, currency, status, created_by, created_at
        )
        values (
            v_batch.payout_route, v_batch.currency,
            'awaiting_admin_approval', auth.uid(), now()
        )
        returning id into v_new_batch_id;

        insert into private.creator_payout_batch_items (
            batch_id, obligation_id, creator_id, amount_minor, currency,
            client_reference_id, status
        )
        select
            v_new_batch_id,
            obligation.id,
            obligation.creator_id,
            obligation.amount_minor,
            obligation.currency,
            'SKL' || upper(replace(gen_random_uuid()::text, '-', '')),
            'prepared'
          from private.creator_payout_obligations obligation
         where obligation.created_at >= v_started_at
           and obligation.status = 'eligible'
           and obligation.payout_route = v_batch.payout_route
           and obligation.currency = v_batch.currency;

        update private.creator_payout_obligations obligation
           set status = 'batched',
               updated_at = now()
         where obligation.created_at >= v_started_at
           and obligation.status = 'eligible'
           and obligation.payout_route = v_batch.payout_route
           and obligation.currency = v_batch.currency;

        update private.creator_payout_batches payout_batch
           set item_count = (
                   select count(*)::integer
                     from private.creator_payout_batch_items item
                    where item.batch_id = v_new_batch_id
               ),
               total_amount_minor = (
                   select coalesce(sum(item.amount_minor), 0)::bigint
                     from private.creator_payout_batch_items item
                    where item.batch_id = v_new_batch_id
               )
         where payout_batch.id = v_new_batch_id;

        return query
        select payout_batch.id, payout_batch.payout_route, payout_batch.currency,
               payout_batch.item_count, payout_batch.total_amount_minor
          from private.creator_payout_batches payout_batch
         where payout_batch.id = v_new_batch_id;
    end loop;
end;
$$;

revoke all on function public.prepare_creator_payout_batches() from public, anon;
grant execute on function public.prepare_creator_payout_batches() to authenticated, service_role;

comment on function public.prepare_creator_payout_batches() is
    'Creates review-only payout batches from unallocated platform reward credits for verified, unrestricted, adult creators with active provider destinations and an explicitly enabled corridor. Does not approve or submit payments.';
