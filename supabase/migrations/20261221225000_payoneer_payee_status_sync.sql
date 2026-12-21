-- Payoneer payee status synchronization. A payee must be Active before a payout
-- batch can be claimed. This is server-only and does not initiate payments.

alter table private.creator_payoneer_payees
    add column if not exists last_status_checked_at timestamptz,
    add column if not exists provider_response_sha256 text;

create or replace function public.list_payoneer_payees_for_status_sync(p_limit integer default 10)
returns table (
    creator_id uuid,
    payee_id text,
    country_code text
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
        select payee.creator_id
          from private.creator_payoneer_payees payee
         where (
               (payee.onboarding_status in ('registration_link_created', 'pending_review')
                and (payee.last_status_checked_at is null
                     or payee.last_status_checked_at < now() - interval '10 minutes'))
               or
               (payee.onboarding_status = 'active'
                and (payee.last_status_checked_at is null
                     or payee.last_status_checked_at < now() - interval '6 hours'))
           )
         order by payee.last_status_checked_at nulls first, payee.updated_at, payee.creator_id
         limit least(greatest(coalesce(p_limit, 10), 1), 10)
         for update of payee skip locked
    ),
    marked as (
        update private.creator_payoneer_payees payee
           set last_status_checked_at = now()
          from candidates
         where payee.creator_id = candidates.creator_id
        returning payee.creator_id, payee.payee_id, payee.country_code
    )
    select marked.creator_id, marked.payee_id, marked.country_code
      from marked;
end;
$$;

revoke all on function public.list_payoneer_payees_for_status_sync(integer) from public, anon, authenticated;
grant execute on function public.list_payoneer_payees_for_status_sync(integer) to service_role;

create or replace function public.record_payoneer_payee_status(
    p_creator_id uuid,
    p_payee_id text,
    p_provider_status text,
    p_response_sha256 text
)
returns text
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_status text;
    v_onboarding_status text;
begin
    if coalesce(auth.role(), '') <> 'service_role' then
        raise exception 'Service role required';
    end if;

    if p_creator_id is null
       or p_payee_id is null
       or p_provider_status is null
       or p_response_sha256 is null
       or p_response_sha256 !~ '^[a-f0-9]{64}$' then
        raise exception 'Invalid Payoneer payee status';
    end if;

    v_status := upper(btrim(p_provider_status));
    v_onboarding_status := case
        when v_status = 'ACTIVE' then 'active'
        when v_status in ('DECLINED', 'REJECTED') then 'declined'
        when v_status in ('DISABLED', 'SUSPENDED', 'BLOCKED') then 'disabled'
        else 'pending_review'
    end;

    update private.creator_payoneer_payees
       set onboarding_status = v_onboarding_status,
           provider_status = v_status,
           provider_response_sha256 = p_response_sha256,
           updated_at = now()
     where creator_id = p_creator_id
       and payee_id = p_payee_id;

    if not found then
        raise exception 'Payoneer payee mapping was not found';
    end if;

    return v_onboarding_status;
end;
$$;

revoke all on function public.record_payoneer_payee_status(uuid, text, text, text) from public, anon, authenticated;
grant execute on function public.record_payoneer_payee_status(uuid, text, text, text) to service_role;

comment on function public.list_payoneer_payees_for_status_sync(integer) is
    'Claims due Payoneer payee status checks for server-side polling; creators remain ineligible until the provider reports Active.';
comment on function public.record_payoneer_payee_status(uuid, text, text, text) is
    'Maps Payoneer payee status to a fail-closed onboarding state. Unknown statuses remain pending_review and cannot receive payouts.';
