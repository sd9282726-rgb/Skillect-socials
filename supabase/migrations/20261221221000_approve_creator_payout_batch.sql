-- Explicit admin approval for prepared creator payout batches.
-- Approval does not submit a payout to Decentro or Payoneer.

create or replace function public.approve_creator_payout_batch(p_batch_id uuid)
returns table (
    approved_batch_id uuid,
    approved_item_count integer,
    approved_total_amount_minor bigint,
    approved_at timestamptz
)
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_batch private.creator_payout_batches%rowtype;
    v_item_count integer;
    v_total_amount bigint;
    v_approved_at timestamptz;
begin
    if auth.uid() is null or not exists (
        select 1
          from public.profiles admin_profile
         where admin_profile.id = auth.uid()
           and coalesce(auth.jwt() -> 'app_metadata' ->> 'role', '') = 'admin'
           and not exists (
               select 1
                 from public.account_enforcements enforcement
                where enforcement.user_id = (select auth.uid())
           )
    ) then
        raise exception 'Only active administrators can approve creator payout batches';
    end if;

    if p_batch_id is null then
        raise exception 'A payout batch ID is required';
    end if;

    select payout_batch.*
      into v_batch
      from private.creator_payout_batches payout_batch
     where payout_batch.id = p_batch_id
     for update;

    if not found then
        raise exception 'Payout batch was not found';
    end if;

    if v_batch.status <> 'awaiting_admin_approval' then
        raise exception 'Only batches awaiting admin approval can be approved';
    end if;

    select count(*)::integer, coalesce(sum(item.amount_minor), 0)::bigint
      into v_item_count, v_total_amount
      from private.creator_payout_batch_items item
     where item.batch_id = p_batch_id
       and item.status = 'prepared'
       and item.provider_payment_id is null;

    if v_item_count = 0
       or v_item_count <> v_batch.item_count
       or v_total_amount <> v_batch.total_amount_minor then
        raise exception 'Payout batch totals or item states do not match the prepared batch';
    end if;

    if exists (
        select 1
          from private.creator_payout_batch_items item
          join private.creator_payout_obligations obligation
            on obligation.id = item.obligation_id
          left join public.profiles profile
            on profile.id = item.creator_id
          left join public.creator_payout_country_verifications country
            on country.creator_id = item.creator_id
         where item.batch_id = p_batch_id
           and (
               item.creator_id <> obligation.creator_id
               or item.amount_minor <> obligation.amount_minor
               or item.currency <> obligation.currency
               or obligation.status <> 'batched'
               or obligation.payout_route <> v_batch.payout_route
               or item.currency <> v_batch.currency
               or profile.id is null
               or not coalesce(profile.onboarded, false)
               or profile.date_of_birth is null
               or profile.date_of_birth > (current_date - interval '18 years')::date
               or country.creator_id is null
               or country.verification_status <> 'verified'
               or country.verified_at is null
               or country.country_code <> obligation.country_code
               or not exists (
                   select 1
                     from public.creator_monetization_verifications verification
                    where verification.creator_id = item.creator_id
                      and verification.verification_status = 'verified_18_plus'
                      and verification.age_verified_at is not null
               )
               or exists (
                   select 1
                     from public.account_enforcements enforcement
                    where enforcement.user_id = item.creator_id
               )
               or not exists (
                   select 1
                     from private.creator_payout_corridors corridor
                    where corridor.enabled = true
                      and corridor.currency = item.currency
                      and corridor.country_code = country.country_code
                      and corridor.provider = case
                          when v_batch.payout_route = 'india_upi' then 'decentro'
                          else 'payoneer'
                      end
                      and item.amount_minor >= corridor.minimum_amount_minor
                      and (corridor.maximum_amount_minor is null
                           or item.amount_minor <= corridor.maximum_amount_minor)
               )
               or (
                   v_batch.payout_route = 'india_upi'
                   and (
                       country.country_code <> 'IN'
                       or item.currency <> 'INR'
                       or not exists (
                           select 1
                             from private.creator_upi_payout_destinations destination
                            where destination.creator_id = item.creator_id
                       )
                   )
               )
               or (
                   v_batch.payout_route = 'international_payoneer'
                   and (
                       country.country_code = 'IN'
                       or not exists (
                           select 1
                             from private.creator_payoneer_payees payee
                            where payee.creator_id = item.creator_id
                              and payee.country_code = country.country_code
                              and payee.onboarding_status = 'active'
                       )
                   )
               )
           )
    ) then
        raise exception 'At least one payout item is no longer eligible; prepare a fresh batch after resolving the issue';
    end if;

    v_approved_at := now();

    update private.creator_payout_batch_items item
       set status = 'approved'
     where item.batch_id = p_batch_id
       and item.status = 'prepared';

    update private.creator_payout_batches payout_batch
       set status = 'approved',
           approved_by = auth.uid(),
           approved_at = v_approved_at
     where payout_batch.id = p_batch_id;

    return query
    select payout_batch.id, payout_batch.item_count,
           payout_batch.total_amount_minor, payout_batch.approved_at
      from private.creator_payout_batches payout_batch
     where payout_batch.id = p_batch_id;
end;
$$;

revoke all on function public.approve_creator_payout_batch(uuid) from public, anon;
grant execute on function public.approve_creator_payout_batch(uuid) to authenticated;

comment on function public.approve_creator_payout_batch(uuid) is
    'Revalidates every prepared payout item and records one active-admin batch approval. Does not contact a payout provider or initiate a transfer.';
