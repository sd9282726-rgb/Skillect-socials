-- Regional payout execution foundation: India UPI via Decentro and
-- international Payoneer. Source-only until reviewed and explicitly deployed.
-- This migration creates private records only; it does not submit payments.

create table if not exists private.creator_payoneer_payees (
    creator_id uuid primary key references auth.users(id) on delete restrict,
    payee_id text not null unique,
    country_code text not null check (country_code ~ '^[A-Z]{2}$' and country_code <> 'IN'),
    onboarding_status text not null default 'not_started'
        check (onboarding_status in ('not_started', 'registration_link_created', 'pending_review', 'active', 'declined', 'disabled')),
    provider_status text,
    last_status_checked_at timestamptz,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);

-- A creator stores only their UPI VPA and payee display name. No Decentro
-- account, bank credentials, UPI PIN, OTP, account number, or IFSC is collected.
create table if not exists private.creator_upi_payout_destinations (
    creator_id uuid primary key references auth.users(id) on delete restrict,
    upi_vpa text not null check (
        upi_vpa = btrim(upi_vpa)
        and upi_vpa ~ '^[A-Za-z0-9][A-Za-z0-9._-]{1,127}@[A-Za-z0-9][A-Za-z0-9.-]{1,63}$'
    ),
    payee_name text not null check (length(btrim(payee_name)) between 1 and 120),
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);

create table if not exists private.creator_payout_obligations (
    id uuid primary key default gen_random_uuid(),
    creator_id uuid not null references auth.users(id) on delete restrict,
    payout_route text not null check (payout_route in ('india_upi', 'international_payoneer')),
    country_code text not null check (country_code ~ '^[A-Z]{2}$'),
    currency text not null check (currency ~ '^[A-Z]{3}$'),
    amount_minor bigint not null check (amount_minor > 0),
    status text not null default 'eligible'
        check (status in ('eligible', 'reserved', 'batched', 'paid', 'failed', 'cancelled', 'held')),
    source_ledger_entry_ids uuid[] not null default '{}',
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    constraint creator_payout_obligation_route_country check (
        (payout_route = 'india_upi' and country_code = 'IN' and currency = 'INR')
        or (payout_route = 'international_payoneer' and country_code <> 'IN')
    )
);

create index if not exists creator_payout_obligations_creator_status_idx
    on private.creator_payout_obligations (creator_id, status, created_at);

create table if not exists private.creator_payout_batches (
    id uuid primary key default gen_random_uuid(),
    payout_route text not null check (payout_route in ('india_upi', 'international_payoneer')),
    currency text not null check (currency ~ '^[A-Z]{3}$'),
    status text not null default 'prepared'
        check (status in ('prepared', 'awaiting_admin_approval', 'rejected', 'approved', 'submitting', 'processing', 'completed', 'failed', 'reconciliation_required', 'cancelled')),
    item_count integer not null default 0 check (item_count >= 0),
    total_amount_minor bigint not null default 0 check (total_amount_minor >= 0),
    content_sha256 text,
    created_by uuid references auth.users(id) on delete set null,
    created_at timestamptz not null default now(),
    approved_by uuid references auth.users(id) on delete restrict,
    approved_at timestamptz,
    submitted_at timestamptz,
    completed_at timestamptz,
    constraint creator_payout_batch_approval_shape check (
        (status in ('approved', 'submitting', 'processing', 'completed', 'failed', 'reconciliation_required')
            and approved_by is not null and approved_at is not null)
        or status not in ('approved', 'submitting', 'processing', 'completed', 'failed', 'reconciliation_required')
    ),
    constraint creator_payout_batch_route_currency check (
        (payout_route = 'india_upi' and currency = 'INR')
        or payout_route = 'international_payoneer'
    )
);

create index if not exists creator_payout_batches_route_status_idx
    on private.creator_payout_batches (payout_route, status, created_at);

create table if not exists private.creator_payout_batch_items (
    id uuid primary key default gen_random_uuid(),
    batch_id uuid not null references private.creator_payout_batches(id) on delete restrict,
    obligation_id uuid not null references private.creator_payout_obligations(id) on delete restrict,
    creator_id uuid not null references auth.users(id) on delete restrict,
    amount_minor bigint not null check (amount_minor > 0),
    currency text not null check (currency ~ '^[A-Z]{3}$'),
    client_reference_id text not null unique,
    provider_payment_id text,
    provider_status text,
    status text not null default 'prepared'
        check (status in ('prepared', 'approved', 'submitting', 'pending', 'paid', 'failed', 'reconciliation_required', 'cancelled')),
    submitted_at timestamptz,
    settled_at timestamptz,
    created_at timestamptz not null default now(),
    unique (batch_id, obligation_id)
);

create index if not exists creator_payout_batch_items_batch_status_idx
    on private.creator_payout_batch_items (batch_id, status);
create index if not exists creator_payout_batch_items_creator_status_idx
    on private.creator_payout_batch_items (creator_id, status);

create table if not exists private.creator_payout_provider_events (
    id uuid primary key default gen_random_uuid(),
    provider text not null check (provider in ('decentro', 'payoneer')),
    provider_event_id text not null,
    client_reference_id text,
    provider_payment_id text,
    event_type text not null,
    payload_sha256 text not null,
    signature_verified boolean not null default false,
    processed_at timestamptz,
    received_at timestamptz not null default now(),
    unique (provider, provider_event_id)
);

create index if not exists creator_payout_provider_events_reference_idx
    on private.creator_payout_provider_events (client_reference_id)
    where client_reference_id is not null;

alter table private.creator_payoneer_payees enable row level security;
alter table private.creator_upi_payout_destinations enable row level security;
alter table private.creator_payout_obligations enable row level security;
alter table private.creator_payout_batches enable row level security;
alter table private.creator_payout_batch_items enable row level security;
alter table private.creator_payout_provider_events enable row level security;

revoke all on table private.creator_payoneer_payees from public, anon, authenticated;
revoke all on table private.creator_upi_payout_destinations from public, anon, authenticated;
revoke all on table private.creator_payout_obligations from public, anon, authenticated;
revoke all on table private.creator_payout_batches from public, anon, authenticated;
revoke all on table private.creator_payout_batch_items from public, anon, authenticated;
revoke all on table private.creator_payout_provider_events from public, anon, authenticated;

grant all on table private.creator_payoneer_payees to service_role;
grant all on table private.creator_upi_payout_destinations to service_role;
grant all on table private.creator_payout_obligations to service_role;
grant all on table private.creator_payout_batches to service_role;
grant all on table private.creator_payout_batch_items to service_role;
grant all on table private.creator_payout_provider_events to service_role;

comment on table private.creator_upi_payout_destinations is
    'Private creator UPI VPA and payee name. Decentro is Skillect-only; creators do not create Decentro accounts.';
comment on table private.creator_payout_obligations is
    'Server-created payout obligations derived from verified country and append-only reward ledger balances.';
comment on table private.creator_payout_batches is
    'Payout batch requiring one active Skillect admin approval before provider submission.';
comment on table private.creator_payout_batch_items is
    'Provider instruction with a stable unique client reference for idempotent reconciliation.';
comment on table private.creator_payout_provider_events is
    'Deduplicated provider event inbox. Events cannot change settlement state until provider authentication is verified.';

-- The private schema is intentionally not exposed through the Data API.
-- This narrowly-scoped RPC is the only Data API bridge for creator UPI
-- destination writes and is callable only with the server service_role key.
create or replace function public.save_creator_upi_payout_destination(
    p_creator_id uuid,
    p_upi_vpa text,
    p_payee_name text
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

    if p_creator_id is null
       or p_upi_vpa is null
       or p_upi_vpa <> btrim(p_upi_vpa)
       or p_upi_vpa !~ '^[A-Za-z0-9][A-Za-z0-9._-]{1,127}@[A-Za-z0-9][A-Za-z0-9.-]{1,63}$'
       or p_payee_name is null
       or length(btrim(p_payee_name)) not between 1 and 120 then
        raise exception 'Invalid UPI payout destination';
    end if;

    insert into private.creator_upi_payout_destinations (
        creator_id, upi_vpa, payee_name, updated_at
    )
    values (
        p_creator_id, p_upi_vpa, btrim(p_payee_name), now()
    )
    on conflict (creator_id) do update
       set upi_vpa = excluded.upi_vpa,
           payee_name = excluded.payee_name,
           updated_at = now();
end;
$$;

revoke all on function public.save_creator_upi_payout_destination(uuid, text, text) from public, anon, authenticated;
grant execute on function public.save_creator_upi_payout_destination(uuid, text, text) to service_role;
