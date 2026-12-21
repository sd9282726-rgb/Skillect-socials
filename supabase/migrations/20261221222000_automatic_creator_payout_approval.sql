-- Automated payout approval policy.
-- Auto-approval is fail-closed until an administrator explicitly enables it and
-- configures amount/item limits. This does not submit funds to either provider.

alter table private.creator_payout_batches
    add column if not exists approval_mode text not null default 'manual'
        check (approval_mode in ('manual', 'automatic'));

alter table private.creator_payout_batches
    drop constraint if exists creator_payout_batch_approval_shape;

alter table private.creator_payout_batches
    add constraint creator_payout_batch_approval_shape check (
        (
            status in ('approved', 'submitting', 'processing', 'completed', 'failed', 'reconciliation_required')
            and approved_at is not null
            and (
                (approval_mode = 'manual' and approved_by is not null)
                or (approval_mode = 'automatic' and approved_by is null)
            )
        )
        or status not in ('approved', 'submitting', 'processing', 'completed', 'failed', 'reconciliation_required')
    );

create table if not exists private.creator_payout_auto_approval_config (
    singleton boolean primary key default true check (singleton),
    enabled boolean not null default false,
    max_item_amount_minor bigint,
    max_batch_amount_minor bigint,
    max_batch_items integer,
    updated_by uuid references auth.users(id) on delete set null,
    updated_at timestamptz not null default now(),
    constraint creator_payout_auto_approval_limits check (
        (max_item_amount_minor is null or max_item_amount_minor > 0)
        and (max_batch_amount_minor is null or max_batch_amount_minor > 0)
        and (max_batch_items is null or max_batch_items > 0)
    )
);

insert into private.creator_payout_auto_approval_config (singleton, enabled)
values (true, false)
on conflict (singleton) do nothing;

create table if not exists private.creator_payout_auto_approval_events (
    id uuid primary key default gen_random_uuid(),
    batch_id uuid not null references private.creator_payout_batches(id) on delete restrict,
    decision text not null check (decision in ('approved', 'held')),
    reason_code text not null,
    item_count integer not null,
    total_amount_minor bigint not null,
    currency text not null,
    created_at timestamptz not null default now()
);

alter table private.creator_payout_auto_approval_events
    drop constraint if exists creator_payout_auto_approval_events_batch_id_key;

alter table private.creator_payout_auto_approval_config enable row level security;
alter table private.creator_payout_auto_approval_events enable row level security;
revoke all on table private.creator_payout_auto_approval_config from public, anon, authenticated;
revoke all on table private.creator_payout_auto_approval_events from public, anon, authenticated;
grant all on table private.creator_payout_auto_approval_config to service_role;
grant all on table private.creator_payout_auto_approval_events to service_role;

create or replace function public.update_creator_payout_auto_approval_config(
    p_enabled boolean,
    p_max_item_amount_minor bigint,
    p_max_batch_amount_minor bigint,
    p_max_batch_items integer
)
returns void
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
        raise exception 'Only active administrators can change automatic payout approval settings';
    end if;

    if p_enabled is null
       or p_max_item_amount_minor is null or p_max_item_amount_minor <= 0
       or p_max_batch_amount_minor is null or p_max_batch_amount_minor <= 0
       or p_max_item_amount_minor > p_max_batch_amount_minor
       or p_max_batch_items is null or p_max_batch_items <= 0 then
        raise exception 'Automatic approval requires positive limits and a per-item limit no greater than the batch limit';
    end if;

    insert into private.creator_payout_auto_approval_config (
        singleton, enabled, max_item_amount_minor, max_batch_amount_minor,
        max_batch_items, updated_by, updated_at
    )
    values (
        true, p_enabled, p_max_item_amount_minor, p_max_batch_amount_minor,
        p_max_batch_items, auth.uid(), now()
    )
    on conflict (singleton) do update
       set enabled = excluded.enabled,
           max_item_amount_minor = excluded.max_item_amount_minor,
           max_batch_amount_minor = excluded.max_batch_amount_minor,
           max_batch_items = excluded.max_batch_items,
           updated_by = excluded.updated_by,
           updated_at = now();
end;
$$;

revoke all on function public.update_creator_payout_auto_approval_config(boolean, bigint, bigint, integer) from public, anon;
grant execute on function public.update_creator_payout_auto_approval_config(boolean, bigint, bigint, integer) to authenticated;

create or replace function public.auto_approve_creator_payout_batches()
returns table (
    batch_id uuid,
    decision text,
    reason_code text
)
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_config private.creator_payout_auto_approval_config%rowtype;
    v_batch record;
    v_item_count integer;
    v_total bigint;
    v_reason text;
begin
    if coalesce(auth.role(), '') <> 'service_role' then
        raise exception 'Service role required';
    end if;

    select * into v_config
      from private.creator_payout_auto_approval_config
     where singleton = true;

    if not found or not v_config.enabled
       or v_config.max_item_amount_minor is null
       or v_config.max_batch_amount_minor is null
       or v_config.max_batch_items is null then
        return;
    end if;

    -- Serialize this worker with itself and manual approval through row locks.
    perform pg_advisory_xact_lock(hashtext('skillect_creator_payout_auto_approval'));

    for v_batch in
        select payout_batch.*
          from private.creator_payout_batches payout_batch
         where payout_batch.status = 'awaiting_admin_approval'
         order by payout_batch.created_at, payout_batch.id
         for update skip locked
    loop
        select count(*)::integer, coalesce(sum(item.amount_minor), 0)::bigint
          into v_item_count, v_total
          from private.creator_payout_batch_items item
         where item.batch_id = v_batch.id
           and item.status = 'prepared'
           and item.provider_payment_id is null;

        v_reason := null;

        if v_item_count = 0 or v_item_count <> v_batch.item_count
           or v_total <> v_batch.total_amount_minor then
            v_reason := 'batch_totals_or_item_state_mismatch';
        elsif v_item_count > v_config.max_batch_items then
            v_reason := 'batch_item_limit_exceeded';
        elsif v_total > v_config.max_batch_amount_minor then
            v_reason := 'batch_amount_limit_exceeded';
        elsif exists (
            select 1 from private.creator_payout_batch_items item
             where item.batch_id = v_batch.id
               and item.amount_minor > v_config.max_item_amount_minor
        ) then
            v_reason := 'item_amount_limit_exceeded';
        elsif exists (
            select 1
              from private.creator_payout_batch_items item
              join private.creator_payout_obligations obligation
                on obligation.id = item.obligation_id
              left join public.profiles profile on profile.id = item.creator_id
              left join public.creator_payout_country_verifications country
                on country.creator_id = item.creator_id
             where item.batch_id = v_batch.id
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
                               select 1 from private.creator_upi_payout_destinations destination
                                where destination.creator_id = item.creator_id
                           )
                       )
                   )
                   or (
                       v_batch.payout_route = 'international_payoneer'
                       and (
                           country.country_code = 'IN'
                           or not exists (
                               select 1 from private.creator_payoneer_payees payee
                                where payee.creator_id = item.creator_id
                                  and payee.country_code = country.country_code
                                  and payee.onboarding_status = 'active'
                           )
                       )
                   )
               )
        ) then
            v_reason := 'creator_or_provider_eligibility_check_failed';
        end if;

        if v_reason is null then
            update private.creator_payout_batch_items item
               set status = 'approved'
             where item.batch_id = v_batch.id
               and item.status = 'prepared';

            update private.creator_payout_batches payout_batch
               set status = 'approved',
                   approval_mode = 'automatic',
                   approved_by = null,
                   approved_at = now()
             where payout_batch.id = v_batch.id
               and payout_batch.status = 'awaiting_admin_approval';

            insert into private.creator_payout_auto_approval_events (
                batch_id, decision, reason_code, item_count, total_amount_minor, currency
            )
            values (v_batch.id, 'approved', 'all_policy_checks_passed',
                    v_item_count, v_total, v_batch.currency)
            ;

            return query select v_batch.id, 'approved'::text, 'all_policy_checks_passed'::text;
        else
            insert into private.creator_payout_auto_approval_events (
                batch_id, decision, reason_code, item_count, total_amount_minor, currency
            )
            select v_batch.id, 'held', v_reason, v_item_count, v_total, v_batch.currency
             where not exists (
                 select 1 from private.creator_payout_auto_approval_events prior_event
                  where prior_event.batch_id = v_batch.id
                    and prior_event.decision = 'held'
                    and prior_event.reason_code = v_reason
             );

            return query select v_batch.id, 'held'::text, v_reason;
        end if;
    end loop;
end;
$$;

revoke all on function public.auto_approve_creator_payout_batches() from public, anon, authenticated;
grant execute on function public.auto_approve_creator_payout_batches() to service_role;

comment on table private.creator_payout_auto_approval_config is
    'Single-row automatic payout approval policy. Disabled by default; enabling requires explicit active-admin configuration of per-item, per-batch, and item-count limits.';
comment on function public.auto_approve_creator_payout_batches() is
    'Service-role worker approves only batches passing configured caps, exact totals, creator eligibility, destination, and enabled corridor checks. Exceptions are logged as held. Does not submit transfers or mark creators paid.';


create or replace function public.get_creator_payout_automation_status()
returns table (
    auto_approval_enabled boolean,
    max_item_amount_minor bigint,
    max_batch_amount_minor bigint,
    max_batch_items integer,
    batches_waiting_for_review bigint,
    last_decision_at timestamptz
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
        raise exception 'Only active administrators can view payout automation settings';
    end if;

    return query
    select coalesce(config.enabled, false),
           config.max_item_amount_minor,
           config.max_batch_amount_minor,
           config.max_batch_items,
           (select count(*)::bigint
              from private.creator_payout_batches batch
             where batch.status = 'awaiting_admin_approval'),
           (select max(event.created_at)
              from private.creator_payout_auto_approval_events event)
      from (select true as singleton) seed
      left join private.creator_payout_auto_approval_config config
        on config.singleton = seed.singleton;
end;
$$;

revoke all on function public.get_creator_payout_automation_status() from public, anon;
grant execute on function public.get_creator_payout_automation_status() to authenticated;

create or replace function public.admin_list_creator_payout_batches(p_limit integer default 50)
returns table (
    batch_id uuid,
    payout_route text,
    currency text,
    status text,
    approval_mode text,
    item_count integer,
    total_amount_minor bigint,
    created_at timestamptz,
    approved_at timestamptz,
    last_decision text,
    last_reason_code text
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
        raise exception 'Only active administrators can view creator payout batches';
    end if;

    return query
    select batch.id, batch.payout_route, batch.currency, batch.status,
           batch.approval_mode, batch.item_count, batch.total_amount_minor,
           batch.created_at, batch.approved_at,
           latest.decision, latest.reason_code
      from private.creator_payout_batches batch
      left join lateral (
          select event.decision, event.reason_code
            from private.creator_payout_auto_approval_events event
           where event.batch_id = batch.id
           order by event.created_at desc
           limit 1
      ) latest on true
     order by batch.created_at desc
     limit least(greatest(coalesce(p_limit, 50), 1), 100);
end;
$$;

revoke all on function public.admin_list_creator_payout_batches(integer) from public, anon;
grant execute on function public.admin_list_creator_payout_batches(integer) to authenticated;

comment on table private.creator_payout_batches is
    'Private creator payout batches; routine batches may be approved automatically under configured caps, while exceptions remain held for active-admin review.';
comment on table private.creator_payout_auto_approval_events is
    'Audit history of automatic payout approval decisions, including batches held for manual review.';
