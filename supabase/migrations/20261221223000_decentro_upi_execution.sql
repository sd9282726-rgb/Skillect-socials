-- Decentro UPI payout execution primitives.
-- Source-only. Provider execution remains disabled unless the Edge Function
-- receives explicit server-side enable flags and valid Decentro credentials.

-- Decentro requires an alphanumeric reference_id. The previous underscore
-- separator was not accepted by its V3 contract.
update private.creator_payout_batch_items
   set client_reference_id = 'SKL' || upper(replace(gen_random_uuid()::text, '-', ''))
 where client_reference_id !~ '^[A-Za-z0-9]+$'
   and status = 'prepared'
   and provider_payment_id is null;

alter table private.creator_payout_batch_items
    add column if not exists last_status_checked_at timestamptz,
    add column if not exists bank_reference_number text,
    add column if not exists provider_status_description text,
    add column if not exists provider_response_sha256 text;

create or replace function public.claim_next_decentro_payout_batch()
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_batch private.creator_payout_batches%rowtype;
    v_item_count integer;
    v_total bigint;
    v_items jsonb;
begin
    if coalesce(auth.role(), '') <> 'service_role' then
        raise exception 'Service role required';
    end if;

    select payout_batch.*
      into v_batch
      from private.creator_payout_batches payout_batch
     where payout_batch.payout_route = 'india_upi'
       and payout_batch.currency = 'INR'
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

    if v_item_count > 10 then
        update private.creator_payout_batches
           set status = 'reconciliation_required'
         where id = v_batch.id;
        return jsonb_build_object('batch_id', v_batch.id, 'blocked', 'executor_batch_limit_exceeded_10_items');
    end if;

    if v_item_count = 0
       or v_item_count <> v_batch.item_count
       or v_total <> v_batch.total_amount_minor then
        update private.creator_payout_batches
           set status = 'reconciliation_required'
         where id = v_batch.id;
        return jsonb_build_object('batch_id', v_batch.id, 'blocked', 'batch_totals_or_item_state_mismatch');
    end if;

    if exists (
        select 1
          from private.creator_payout_batch_items item
          join private.creator_payout_obligations obligation
            on obligation.id = item.obligation_id
          left join private.creator_upi_payout_destinations destination
            on destination.creator_id = item.creator_id
          left join public.profiles profile
            on profile.id = item.creator_id
          left join public.creator_payout_country_verifications country
            on country.creator_id = item.creator_id
         where item.batch_id = v_batch.id
           and (
               item.status <> 'approved'
               or item.provider_payment_id is not null
               or item.client_reference_id !~ '^[A-Za-z0-9]+$'
               or item.creator_id <> obligation.creator_id
               or item.amount_minor <> obligation.amount_minor
               or item.currency <> 'INR'
               or item.amount_minor < 100
               or item.amount_minor > 10000000
               or obligation.currency <> 'INR'
               or obligation.payout_route <> 'india_upi'
               or obligation.country_code <> 'IN'
               or obligation.status <> 'batched'
               or destination.creator_id is null
               or destination.payee_name !~ '[A-Za-z]'
               or profile.id is null
               or not coalesce(profile.onboarded, false)
               or profile.date_of_birth is null
               or profile.date_of_birth > (current_date - interval '18 years')::date
               or country.creator_id is null
               or country.country_code <> 'IN'
               or country.verification_status <> 'verified'
               or country.verified_at is null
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
               or not exists (
                   select 1 from private.creator_payout_corridors corridor
                    where corridor.provider = 'decentro'
                      and corridor.country_code = 'IN'
                      and corridor.currency = 'INR'
                      and corridor.enabled = true
                      and item.amount_minor >= corridor.minimum_amount_minor
                      and (corridor.maximum_amount_minor is null
                           or item.amount_minor <= corridor.maximum_amount_minor)
               )
           )
    ) then
        update private.creator_payout_batches
           set status = 'reconciliation_required'
         where id = v_batch.id;
        return jsonb_build_object('batch_id', v_batch.id, 'blocked', 'creator_destination_or_corridor_revalidation_failed');
    end if;

    select jsonb_agg(
               jsonb_build_object(
                   'batch_item_id', item.id,
                   'creator_id', item.creator_id,
                   'client_reference_id', item.client_reference_id,
                   'amount_minor', item.amount_minor,
                   'upi_vpa', destination.upi_vpa,
                   'payee_name', destination.payee_name
               )
               order by item.id
           )
      into v_items
      from private.creator_payout_batch_items item
      join private.creator_upi_payout_destinations destination
        on destination.creator_id = item.creator_id
     where item.batch_id = v_batch.id;

    update private.creator_payout_batch_items
       set status = 'submitting',
           submitted_at = now()
     where batch_id = v_batch.id
       and status = 'approved';

    update private.creator_payout_batches
       set status = 'submitting',
           submitted_at = now()
     where id = v_batch.id
       and status = 'approved';

    return jsonb_build_object(
        'batch_id', v_batch.id,
        'currency', v_batch.currency,
        'item_count', v_item_count,
        'total_amount_minor', v_total,
        'items', coalesce(v_items, '[]'::jsonb)
    );
end;
$$;

revoke all on function public.claim_next_decentro_payout_batch() from public, anon, authenticated;
grant execute on function public.claim_next_decentro_payout_batch() to service_role;

create or replace function public.record_decentro_payout_result(
    p_client_reference_id text,
    p_decentro_txn_id text,
    p_transaction_status text,
    p_bank_reference_number text,
    p_status_description text,
    p_response_sha256 text
)
returns text
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_item private.creator_payout_batch_items%rowtype;
    v_normalized_status text;
    v_new_status text;
    v_debit_id uuid;
begin
    if coalesce(auth.role(), '') <> 'service_role' then
        raise exception 'Service role required';
    end if;

    if p_client_reference_id is null
       or p_client_reference_id !~ '^[A-Za-z0-9]+$'
       or p_transaction_status is null
       or p_response_sha256 is null
       or p_response_sha256 !~ '^[a-f0-9]{64}$' then
        raise exception 'Invalid Decentro payout result';
    end if;

    v_normalized_status := upper(btrim(p_transaction_status));
    if v_normalized_status not in ('SUCCESS', 'FAILURE', 'PENDING', 'UNKNOWN') then
        v_normalized_status := 'UNKNOWN';
    end if;

    select item.*
      into v_item
      from private.creator_payout_batch_items item
      join private.creator_payout_batches batch
        on batch.id = item.batch_id
     where item.client_reference_id = p_client_reference_id
       and batch.payout_route = 'india_upi'
       and batch.currency = 'INR'
     for update of item;

    if not found then
        raise exception 'Decentro payout reference was not found';
    end if;

    if v_item.status = 'paid' then
        if v_normalized_status <> 'SUCCESS' then
            raise exception 'A settled payout cannot be downgraded by a later response';
        end if;
        return 'paid';
    end if;

    if v_item.status not in ('submitting', 'pending', 'reconciliation_required') then
        raise exception 'Payout item is not in a provider-reconcilable state';
    end if;

    if v_normalized_status = 'SUCCESS' then
        insert into public.creator_earning_entries (
            creator_id, earning_source, entry_kind, amount_minor, currency,
            balance_status, source_id, description, created_by
        )
        values (
            v_item.creator_id, 'payout', 'debit', v_item.amount_minor, 'INR',
            'available', v_item.id, 'Creator UPI payout completed', null
        )
        on conflict (earning_source, source_id, entry_kind)
            where source_id is not null
        do nothing
        returning id into v_debit_id;

        if v_debit_id is null and not exists (
            select 1
              from public.creator_earning_entries ledger
             where ledger.earning_source = 'payout'
               and ledger.source_id = v_item.id
               and ledger.entry_kind = 'debit'
               and ledger.creator_id = v_item.creator_id
               and ledger.amount_minor = v_item.amount_minor
               and ledger.currency = 'INR'
        ) then
            raise exception 'Existing payout ledger debit does not match the provider settlement';
        end if;

        update private.creator_payout_batch_items
           set status = 'paid',
               provider_payment_id = coalesce(nullif(p_decentro_txn_id, ''), provider_payment_id),
               provider_status = 'SUCCESS',
               bank_reference_number = nullif(p_bank_reference_number, ''),
               provider_status_description = nullif(left(p_status_description, 500), ''),
               provider_response_sha256 = p_response_sha256,
               settled_at = coalesce(settled_at, now())
         where id = v_item.id;

        update private.creator_payout_obligations
           set status = 'paid', updated_at = now()
         where id = v_item.obligation_id;

        if not exists (
            select 1
              from private.creator_payout_batch_items other_item
             where other_item.batch_id = v_item.batch_id
               and other_item.id <> v_item.id
               and other_item.status <> 'paid'
        ) then
            update private.creator_payout_batches
               set status = 'completed', completed_at = now()
             where id = v_item.batch_id;
        else
            update private.creator_payout_batches
               set status = 'processing'
             where id = v_item.batch_id
               and status <> 'reconciliation_required';
        end if;

        return 'paid';
    elsif v_normalized_status = 'FAILURE' then
        update private.creator_payout_batch_items
           set status = 'failed',
               provider_payment_id = coalesce(nullif(p_decentro_txn_id, ''), provider_payment_id),
               provider_status = 'FAILURE',
               bank_reference_number = nullif(p_bank_reference_number, ''),
               provider_status_description = nullif(left(p_status_description, 500), ''),
               provider_response_sha256 = p_response_sha256
         where id = v_item.id;

        update private.creator_payout_obligations
           set status = 'failed', updated_at = now()
         where id = v_item.obligation_id;

        update private.creator_payout_batches
           set status = 'reconciliation_required'
         where id = v_item.batch_id;
        return 'failed';
    elsif v_normalized_status = 'PENDING' then
        update private.creator_payout_batch_items
           set status = 'pending',
               provider_payment_id = coalesce(nullif(p_decentro_txn_id, ''), provider_payment_id),
               provider_status = 'PENDING',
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
               provider_payment_id = coalesce(nullif(p_decentro_txn_id, ''), provider_payment_id),
               provider_status = 'UNKNOWN',
               provider_status_description = nullif(left(p_status_description, 500), ''),
               provider_response_sha256 = p_response_sha256
         where id = v_item.id;

        update private.creator_payout_batches
           set status = 'reconciliation_required'
         where id = v_item.batch_id;
        return 'reconciliation_required';
    end if;
end;
$$;

revoke all on function public.record_decentro_payout_result(text, text, text, text, text, text) from public, anon, authenticated;
grant execute on function public.record_decentro_payout_result(text, text, text, text, text, text) to service_role;

comment on function public.claim_next_decentro_payout_batch() is
    'Atomically claims one approved India UPI batch, revalidates creator eligibility/destinations/corridor/totals, and returns provider instructions to the trusted executor only.';
comment on function public.record_decentro_payout_result(text, text, text, text, text, text) is
    'Records a Decentro transaction status. Only verified SUCCESS creates the immutable payout debit and settles the obligation; pending/unknown/failure never mark creators paid.';


create or replace function public.list_decentro_payout_items_for_reconciliation(p_limit integer default 50)
returns table (
    client_reference_id text,
    decentro_txn_id text,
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
         where batch.payout_route = 'india_upi'
           and batch.currency = 'INR'
           and item.status in ('submitting', 'pending', 'reconciliation_required')
           and coalesce(item.provider_status, '') not in ('SUCCESS', 'FAILURE')
           and (item.last_status_checked_at is null
                or item.last_status_checked_at < now() - interval '2 minutes')
         order by coalesce(item.submitted_at, item.created_at), item.id
         limit least(greatest(coalesce(p_limit, 50), 1), 50)
         for update of item skip locked
    ),
    marked as (
        update private.creator_payout_batch_items item
           set last_status_checked_at = now()
          from candidates
         where item.id = candidates.id
        returning item.client_reference_id, item.provider_payment_id,
                  item.status, item.provider_status
    )
    select marked.client_reference_id,
           marked.provider_payment_id,
           marked.status,
           marked.provider_status
      from marked;
end;
$$;

revoke all on function public.list_decentro_payout_items_for_reconciliation(integer) from public, anon, authenticated;
grant execute on function public.list_decentro_payout_items_for_reconciliation(integer) to service_role;

comment on function public.list_decentro_payout_items_for_reconciliation(integer) is
    'Returns only non-terminal Decentro UPI payout items for status polling by reference or provider transaction ID. Does not retry or re-initiate transfers.';


create or replace function public.admin_list_creator_payout_batch_items(p_batch_id uuid)
returns table (
    batch_item_id uuid,
    creator_id uuid,
    username text,
    display_name text,
    amount_minor bigint,
    currency text,
    item_status text,
    provider_status text,
    bank_reference_number text,
    submitted_at timestamptz,
    settled_at timestamptz
)
language plpgsql
security definer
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
        raise exception 'Only active administrators can view creator payout batch items';
    end if;

    if p_batch_id is null then
        raise exception 'A payout batch ID is required';
    end if;

    return query
    select item.id,
           item.creator_id,
           profile.username,
           profile.display_name,
           item.amount_minor,
           item.currency,
           item.status,
           item.provider_status,
           item.bank_reference_number,
           item.submitted_at,
           item.settled_at
      from private.creator_payout_batch_items item
      join private.creator_payout_batches batch
        on batch.id = item.batch_id
      join public.profiles profile
        on profile.id = item.creator_id
     where item.batch_id = p_batch_id
     order by profile.username, item.id;
end;
$$;

revoke all on function public.admin_list_creator_payout_batch_items(uuid) from public, anon;
grant execute on function public.admin_list_creator_payout_batch_items(uuid) to authenticated;

comment on function public.admin_list_creator_payout_batch_items(uuid) is
    'Returns creator usernames, display names, amounts, and provider states for one payout batch to active administrators. Never exposes stored UPI VPAs or provider credentials.';
