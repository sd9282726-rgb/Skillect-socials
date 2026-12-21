-- Payoneer Mass Payout execution and status polling primitives.
-- Source-only. Submission is disabled unless server-side flags and credentials are set.
-- Status "Transferred" is not treated as final settlement because Payoneer documents
-- that a bank delivery can still fail after this state. No ledger debit is written here.

alter table private.creator_payout_corridors
    add column if not exists minor_unit_exponent integer not null default 2
        check (minor_unit_exponent between 0 and 3);

alter table private.creator_payout_batches
    add column if not exists provider_submission_status text,
    add column if not exists provider_response_sha256 text;

create or replace function public.claim_next_payoneer_payout_batch()
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_batch private.creator_payout_batches%rowtype;
    v_item_count integer;
    v_total bigint;
    v_exponent integer;
    v_exponent_max integer;
    v_items jsonb;
begin
    if coalesce(auth.role(), '') <> 'service_role' then
        raise exception 'Service role required';
    end if;

    select payout_batch.*
      into v_batch
      from private.creator_payout_batches payout_batch
     where payout_batch.payout_route = 'international_payoneer'
       and payout_batch.status = 'approved'
       and payout_batch.approved_at is not null
     order by payout_batch.created_at, payout_batch.id
     limit 1
     for update skip locked;

    if not found then
        return null;
    end if;

    perform 1
      from private.creator_payout_batch_items item
     where item.batch_id = v_batch.id
     order by item.id
     for update;

    select count(*)::integer, coalesce(sum(item.amount_minor), 0)::bigint
      into v_item_count, v_total
      from private.creator_payout_batch_items item
     where item.batch_id = v_batch.id
       and item.status = 'approved'
       and item.provider_payment_id is null;

    if v_item_count = 0
       or v_item_count > 10
       or v_item_count <> v_batch.item_count
       or v_total <> v_batch.total_amount_minor then
        update private.creator_payout_batches
           set status = 'reconciliation_required',
               provider_submission_status = 'BLOCKED_BATCH_SHAPE'
         where id = v_batch.id;
        return jsonb_build_object('batch_id', v_batch.id, 'blocked', 'batch_totals_or_item_state_mismatch');
    end if;

    select min(corridor.minor_unit_exponent),
           max(corridor.minor_unit_exponent)
      into v_exponent, v_exponent_max
      from private.creator_payout_corridors corridor
     where corridor.provider = 'payoneer'
       and corridor.country_code <> 'IN'
       and corridor.currency = v_batch.currency
       and corridor.enabled = true
       and corridor.country_code in (
           select distinct obligation.country_code
             from private.creator_payout_batch_items item
             join private.creator_payout_obligations obligation
               on obligation.id = item.obligation_id
            where item.batch_id = v_batch.id
       );

    if v_exponent is null or v_exponent_max is null or v_exponent <> v_exponent_max then
        update private.creator_payout_batches
           set status = 'reconciliation_required',
               provider_submission_status = 'BLOCKED_CORRIDOR'
         where id = v_batch.id;
        return jsonb_build_object('batch_id', v_batch.id, 'blocked', 'payoneer_corridor_not_enabled');
    end if;

    if exists (
        select 1
          from private.creator_payout_batch_items item
          join private.creator_payout_obligations obligation
            on obligation.id = item.obligation_id
          left join private.creator_payoneer_payees payee
            on payee.creator_id = item.creator_id
          left join public.profiles profile
            on profile.id = item.creator_id
          left join public.creator_payout_country_verifications country
            on country.creator_id = item.creator_id
          left join private.creator_payout_corridors corridor
            on corridor.provider = 'payoneer'
           and corridor.country_code = country.country_code
           and corridor.currency = item.currency
           and corridor.enabled = true
         where item.batch_id = v_batch.id
           and (
               item.status <> 'approved'
               or item.provider_payment_id is not null
               or item.client_reference_id !~ '^[A-Za-z0-9]+$'
               or item.creator_id <> obligation.creator_id
               or item.amount_minor <> obligation.amount_minor
               or item.currency <> v_batch.currency
               or obligation.currency <> v_batch.currency
               or obligation.payout_route <> 'international_payoneer'
               or obligation.country_code = 'IN'
               or obligation.status <> 'batched'
               or payee.creator_id is null
               or payee.country_code <> obligation.country_code
               or payee.onboarding_status <> 'active'
               or profile.id is null
               or not coalesce(profile.onboarded, false)
               or profile.date_of_birth is null
               or profile.date_of_birth > (current_date - interval '18 years')::date
               or country.creator_id is null
               or country.country_code = 'IN'
               or country.country_code <> obligation.country_code
               or country.verification_status <> 'verified'
               or country.verified_at is null
               or corridor.provider is null
               or item.amount_minor < corridor.minimum_amount_minor
               or (corridor.maximum_amount_minor is not null
                   and item.amount_minor > corridor.maximum_amount_minor)
               or not exists (
                   select 1 from public.creator_monetization_verifications verification
                    where verification.creator_id = item.creator_id
                      and verification.verification_status = 'verified_18_plus'
                      and verification.age_verified_at is not null
               )
               or exists (
                   select 1 from public.account_enforcements enforcement
                    where enforcement.user_id = item.creator_id
               )
           )
    ) then
        update private.creator_payout_batches
           set status = 'reconciliation_required',
               provider_submission_status = 'BLOCKED_ELIGIBILITY'
         where id = v_batch.id;
        return jsonb_build_object('batch_id', v_batch.id, 'blocked', 'payee_or_corridor_revalidation_failed');
    end if;

    select jsonb_agg(
               jsonb_build_object(
                   'batch_item_id', item.id,
                   'creator_id', item.creator_id,
                   'client_reference_id', item.client_reference_id,
                   'amount_minor', item.amount_minor,
                   'currency', item.currency,
                   'payee_id', payee.payee_id
               )
               order by item.id
           )
      into v_items
      from private.creator_payout_batch_items item
      join private.creator_payoneer_payees payee
        on payee.creator_id = item.creator_id
     where item.batch_id = v_batch.id;

    update private.creator_payout_batch_items
       set status = 'submitting',
           submitted_at = now()
     where batch_id = v_batch.id
       and status = 'approved';

    update private.creator_payout_batches
       set status = 'submitting',
           submitted_at = now(),
           provider_submission_status = 'SUBMITTING'
     where id = v_batch.id
       and status = 'approved';

    return jsonb_build_object(
        'batch_id', v_batch.id,
        'currency', v_batch.currency,
        'minor_unit_exponent', v_exponent,
        'item_count', v_item_count,
        'total_amount_minor', v_total,
        'items', coalesce(v_items, '[]'::jsonb)
    );
end;
$$;

revoke all on function public.claim_next_payoneer_payout_batch() from public, anon, authenticated;
grant execute on function public.claim_next_payoneer_payout_batch() to service_role;

create or replace function public.record_payoneer_payout_submission(
    p_batch_id uuid,
    p_submission_accepted boolean,
    p_provider_result text,
    p_response_sha256 text
)
returns text
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_batch private.creator_payout_batches%rowtype;
begin
    if coalesce(auth.role(), '') <> 'service_role' then
        raise exception 'Service role required';
    end if;

    if p_batch_id is null
       or p_submission_accepted is null
       or p_response_sha256 is null
       or p_response_sha256 !~ '^[a-f0-9]{64}$' then
        raise exception 'Invalid Payoneer submission result';
    end if;

    select batch.*
      into v_batch
      from private.creator_payout_batches batch
     where batch.id = p_batch_id
       and batch.payout_route = 'international_payoneer'
       and batch.currency is not null
     for update;

    if not found then
        raise exception 'Payoneer payout batch was not found';
    end if;

    if v_batch.status not in ('submitting', 'processing', 'reconciliation_required') then
        raise exception 'Payoneer batch is not in a submission-reconcilable state';
    end if;

    update private.creator_payout_batches
       set provider_submission_status = case when p_submission_accepted then 'SUBMITTED' else 'UNKNOWN' end,
           provider_response_sha256 = p_response_sha256,
           status = case when p_submission_accepted then 'processing' else 'reconciliation_required' end
     where id = p_batch_id;

    update private.creator_payout_batch_items
       set status = case when p_submission_accepted then 'pending' else 'reconciliation_required' end,
           provider_status = case when p_submission_accepted then 'SUBMITTED' else 'UNKNOWN' end,
           provider_status_description = nullif(left(coalesce(p_provider_result, ''), 500), ''),
           provider_response_sha256 = p_response_sha256
     where batch_id = p_batch_id
       and status in ('submitting', 'pending', 'reconciliation_required');

    return case when p_submission_accepted then 'pending' else 'reconciliation_required' end;
end;
$$;

revoke all on function public.record_payoneer_payout_submission(uuid, boolean, text, text) from public, anon, authenticated;
grant execute on function public.record_payoneer_payout_submission(uuid, boolean, text, text) to service_role;

create or replace function public.list_payoneer_payout_items_for_reconciliation(p_limit integer default 10)
returns table (
    client_reference_id text,
    payee_id text,
    item_status text,
    provider_status text
)
language plpgsql
security definer
set search_path = ''
as $$
begin
    if coalesce(auth.role(), '') <> 'service_role' then
        raise exception 'Service role required';
    end if;

    return query
    with candidates as (
        select item.id
          from private.creator_payout_batch_items item
          join private.creator_payout_batches batch
            on batch.id = item.batch_id
          join private.creator_payoneer_payees payee
            on payee.creator_id = item.creator_id
         where batch.payout_route = 'international_payoneer'
           and item.status in ('submitting', 'pending', 'reconciliation_required')
           and coalesce(item.provider_status, '') not in ('CANCELLED')
           and (item.last_status_checked_at is null
                or item.last_status_checked_at < now() - interval '2 minutes')
         order by coalesce(item.submitted_at, item.created_at), item.id
         limit least(greatest(coalesce(p_limit, 10), 1), 10)
         for update of item skip locked
    ),
    marked as (
        update private.creator_payout_batch_items item
           set last_status_checked_at = now()
          from candidates
         where item.id = candidates.id
        returning item.id, item.client_reference_id, item.creator_id,
                  item.status, item.provider_status
    )
    select marked.client_reference_id,
           payee.payee_id,
           marked.status,
           marked.provider_status
      from marked
      join private.creator_payoneer_payees payee
        on payee.creator_id = marked.creator_id;
end;
$$;

revoke all on function public.list_payoneer_payout_items_for_reconciliation(integer) from public, anon, authenticated;
grant execute on function public.list_payoneer_payout_items_for_reconciliation(integer) to service_role;

create or replace function public.record_payoneer_payout_status(
    p_client_reference_id text,
    p_payout_id text,
    p_provider_status text,
    p_response_sha256 text,
    p_status_description text
)
returns text
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_item private.creator_payout_batch_items%rowtype;
    v_status text;
begin
    if coalesce(auth.role(), '') <> 'service_role' then
        raise exception 'Service role required';
    end if;

    if p_client_reference_id is null
       or p_client_reference_id !~ '^[A-Za-z0-9]+$'
       or p_provider_status is null
       or p_response_sha256 is null
       or p_response_sha256 !~ '^[a-f0-9]{64}$' then
        raise exception 'Invalid Payoneer payout status';
    end if;

    v_status := upper(btrim(p_provider_status));

    select item.*
      into v_item
      from private.creator_payout_batch_items item
      join private.creator_payout_batches batch
        on batch.id = item.batch_id
     where item.client_reference_id = p_client_reference_id
       and batch.payout_route = 'international_payoneer'
     for update of item;

    if not found then
        raise exception 'Payoneer payout reference was not found';
    end if;

    if v_item.status = 'paid' then
        raise exception 'Payoneer payout is already settled; later polling cannot downgrade it';
    end if;

    if v_item.status not in ('submitting', 'pending', 'reconciliation_required') then
        raise exception 'Payoneer payout item is not in a reconcilable state';
    end if;

    if v_status = 'CANCELLED' then
        update private.creator_payout_batch_items
           set status = 'failed',
               provider_payment_id = coalesce(nullif(p_payout_id, ''), provider_payment_id),
               provider_status = 'CANCELLED',
               provider_status_description = nullif(left(p_status_description, 500), ''),
               provider_response_sha256 = p_response_sha256
         where id = v_item.id;

        update private.creator_payout_obligations
           set status = 'failed', updated_at = now()
         where id = v_item.obligation_id;

        update private.creator_payout_batches
           set status = 'reconciliation_required',
               provider_submission_status = 'ITEM_CANCELLED'
         where id = v_item.batch_id;
        return 'failed';
    elsif v_status in ('PENDING', 'PENDING PAYEE', 'TRANSFERRED') then
        update private.creator_payout_batch_items
           set status = 'pending',
               provider_payment_id = coalesce(nullif(p_payout_id, ''), provider_payment_id),
               provider_status = v_status,
               provider_status_description = nullif(left(p_status_description, 500), ''),
               provider_response_sha256 = p_response_sha256
         where id = v_item.id;

        update private.creator_payout_batches
           set status = 'processing'
         where id = v_item.batch_id
           and status <> 'reconciliation_required';
        return 'pending';
    else
        update private.creator_payout_batch_items
           set status = 'reconciliation_required',
               provider_payment_id = coalesce(nullif(p_payout_id, ''), provider_payment_id),
               provider_status = v_status,
               provider_status_description = nullif(left(p_status_description, 500), ''),
               provider_response_sha256 = p_response_sha256
         where id = v_item.id;

        update private.creator_payout_batches
           set status = 'reconciliation_required',
               provider_submission_status = 'UNKNOWN_ITEM_STATUS'
         where id = v_item.batch_id;
        return 'reconciliation_required';
    end if;
end;
$$;

revoke all on function public.record_payoneer_payout_status(text, text, text, text, text) from public, anon, authenticated;
grant execute on function public.record_payoneer_payout_status(text, text, text, text, text) to service_role;

comment on function public.claim_next_payoneer_payout_batch() is
    'Atomically claims one approved non-India Payoneer batch and revalidates payee status, country, currency corridor, limits, and exact batch totals before returning payout instructions.';
comment on function public.record_payoneer_payout_submission(uuid, boolean, text, text) is
    'Records Payoneer batch submission acceptance as pending only. An API acknowledgement never settles a creator payout.';
comment on function public.record_payoneer_payout_status(text, text, text, text, text) is
    'Records Payoneer status polling. Pending, Pending Payee, and Transferred remain unsettled; Cancelled is held as failed. No ledger debit is created without a confirmed terminal-delivery webhook contract.';
