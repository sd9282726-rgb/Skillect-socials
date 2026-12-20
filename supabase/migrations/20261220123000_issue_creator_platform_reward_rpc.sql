-- Trusted admin RPC for platform-funded creator rewards.
-- Platform rewards are independent of ad views, clicks, or rewarded-ad completion.
create or replace function public.issue_creator_platform_reward(
    p_creator_id uuid,
    p_amount_minor bigint,
    p_currency text,
    p_description text,
    p_idempotency_key uuid
)
returns uuid
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_entry_id uuid;
    v_birth_date date;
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
        raise exception 'Only active administrators can issue creator rewards';
    end if;

    if p_creator_id is null
       or p_amount_minor is null or p_amount_minor <= 0
       or p_currency is null or p_currency !~ '^[A-Z]{3}$'
       or p_description is null or length(btrim(p_description)) not between 1 and 500
       or p_idempotency_key is null then
        raise exception 'Invalid creator reward details';
    end if;

    select profile.date_of_birth
      into v_birth_date
      from public.profiles profile
     where profile.id = p_creator_id;

    if v_birth_date is null
       or v_birth_date > (current_date - interval '18 years')::date
       or not exists (
           select 1
             from public.creator_monetization_verifications verification
            where verification.creator_id = p_creator_id
              and verification.verification_status = 'verified_18_plus'
              and verification.age_verified_at is not null
       ) then
        raise exception 'Creator is not verified as eligible for 18+ monetization';
    end if;

    insert into public.creator_earning_entries (
        idempotency_key,
        creator_id,
        earning_source,
        entry_kind,
        amount_minor,
        currency,
        balance_status,
        description,
        created_by
    )
    values (
        p_idempotency_key,
        p_creator_id,
        'platform_reward',
        'credit',
        p_amount_minor,
        p_currency,
        'available',
        btrim(p_description),
        auth.uid()
    )
    on conflict (idempotency_key) do nothing
    returning id into v_entry_id;

    if v_entry_id is null then
        select entry.id
          into v_entry_id
          from public.creator_earning_entries entry
         where entry.idempotency_key = p_idempotency_key
           and entry.creator_id = p_creator_id
           and entry.earning_source = 'platform_reward'
           and entry.amount_minor = p_amount_minor
           and entry.currency = p_currency;
        if v_entry_id is null then
            raise exception 'Idempotency key was already used for a different reward';
        end if;
    end if;

    return v_entry_id;
end;
$$;

revoke all on function public.issue_creator_platform_reward(uuid, bigint, text, text, uuid) from public, anon;
grant execute on function public.issue_creator_platform_reward(uuid, bigint, text, text, uuid) to authenticated;

comment on function public.issue_creator_platform_reward(uuid, bigint, text, text, uuid) is
    'Issues an auditable platform-funded reward to a verified 18+ creator. Must never be called based on ad impressions, clicks, or rewarded-ad interactions.';
