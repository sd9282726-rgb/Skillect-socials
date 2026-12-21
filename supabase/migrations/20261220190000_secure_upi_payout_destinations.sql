-- Store UPI payout destinations outside the exposed API schema.
-- Creators submit a destination only through the authenticated RPC; only the
-- active financial-admin queue RPC can read it. This remains a manual payout flow.

create table if not exists private.creator_payout_destinations (
    request_id uuid primary key references public.creator_payout_requests(id) on delete restrict,
    creator_id uuid not null references auth.users(id) on delete restrict,
    upi_vpa text not null check (
        upi_vpa = btrim(upi_vpa)
        and upi_vpa ~ '^[A-Za-z0-9][A-Za-z0-9._-]{1,127}@[A-Za-z0-9][A-Za-z0-9.-]{1,63}$'
    ),
    created_at timestamptz not null default now()
);

alter table private.creator_payout_destinations enable row level security;
revoke all on table private.creator_payout_destinations from public, anon, authenticated;
grant all on table private.creator_payout_destinations to service_role;

-- Remove the direct insert path so every payout request includes a validated VPA.
revoke insert on table public.creator_payout_requests from authenticated;

create or replace function public.request_creator_payout(
    p_amount_minor bigint,
    p_upi_vpa text
)
returns table (
    id uuid,
    payout_method text,
    amount_minor bigint,
    currency text,
    status text,
    requested_at timestamptz,
    processed_at timestamptz
)
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_request_id uuid;
    v_vpa text := btrim(coalesce(p_upi_vpa, ''));
begin
    if auth.uid() is null then
        raise exception 'Sign in to request a payout';
    end if;
    if p_amount_minor is null or p_amount_minor <= 0
       or v_vpa !~ '^[A-Za-z0-9][A-Za-z0-9._-]{1,127}@[A-Za-z0-9][A-Za-z0-9.-]{1,63}$' then
        raise exception 'A positive INR amount and valid UPI ID are required';
    end if;

    insert into public.creator_payout_requests (
        creator_id, payout_method, amount_minor, currency
    )
    values (auth.uid(), 'india_manual_upi', p_amount_minor, 'INR')
    returning creator_payout_requests.id into v_request_id;

    insert into private.creator_payout_destinations(request_id, creator_id, upi_vpa)
    values (v_request_id, auth.uid(), v_vpa);

    return query
    select p.id, p.payout_method, p.amount_minor, p.currency, p.status,
           p.requested_at, p.processed_at
      from public.creator_payout_requests p
     where p.id = v_request_id;
end;
$$;

-- Payout intake is also disabled until direct-bank UPI automation is approved
-- and implemented. Do not leave a callable manual-request endpoint exposed.
revoke all on function public.request_creator_payout(bigint, text) from public, anon, authenticated;

drop function if exists public.admin_list_creator_payout_requests();
create function public.admin_list_creator_payout_requests()
returns table (
    id uuid,
    creator_id uuid,
    payout_method text,
    amount_minor bigint,
    currency text,
    status text,
    upi_vpa text,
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
    select p.id, p.creator_id, p.payout_method, p.amount_minor, p.currency,
           p.status, coalesce(d.upi_vpa, ''), p.requested_at, p.processed_at
      from public.creator_payout_requests p
      left join private.creator_payout_destinations d
        on d.request_id = p.id and d.creator_id = p.creator_id
     order by p.requested_at asc;
end;
$$;

revoke all on function public.admin_list_creator_payout_requests() from public, anon;
grant execute on function public.admin_list_creator_payout_requests() to authenticated;

comment on table private.creator_payout_destinations is
    'Private UPI destination data. Never exposed to creators, moderators, or public API roles.';
comment on function public.request_creator_payout(bigint, text) is
    'Creates a verified-adult creator payout request and stores its UPI VPA privately. Manual transfer only.';
comment on function public.admin_list_creator_payout_requests() is
    'Returns payout destinations only to active administrators; does not initiate transfers.';
