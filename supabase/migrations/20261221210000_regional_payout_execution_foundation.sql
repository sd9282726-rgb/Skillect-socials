-- Regional payout foundation: India UPI and international Payoneer.
-- Source-only migration. Do not deploy until provider approvals and the migration
-- have been reviewed. No payout is executed by this migration.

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

alter table private.creator_payoneer_payees enable row level security;
revoke all on table private.creator_payoneer_payees from public, anon, authenticated;
grant all on table private.creator_payoneer_payees to service_role;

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

create table if not exists private.creator_payout_obligations (
    id uuid primary key default gen_random_uuid(),
    creator_id uuid not null references auth.users(id) on delete restrict,
    payout_route text not null check (payout_route in ('india_upi', 'international_payoneer')),
    country_code text not null check (country_code ~ '^[A-Z]{2}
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
    on private.creator_payout_batch_items(batch_id, status);
create index if not exists creator_payout_batches_route_status_idx
    on private.creator_payout_batches(payout_route, status, created_at);

create table if not exists private.creator_payout_provider_events (
    id uuid primary key default gen_random_uuid(),
    provider text not null check (provider in ('payoneer', 'upi')),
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

alter table private.creator_payout_batch_items enable row level security;
alter table private.creator_payout_batches enable row level security;
alter table private.creator_payout_provider_events enable row level security;
revoke all on table private.creator_payout_batch_items from public, anon, authenticated;
revoke all on table private.creator_payout_batches from public, anon, authenticated;
revoke all on table private.creator_payout_provider_events from public, anon, authenticated;
grant all on table private.creator_payout_batch_items to service_role;
grant all on table private.creator_payout_batches to service_role;
grant all on table private.creator_payout_provider_events to service_role;

comment on table private.creator_payout_obligations is
    'Server-created payout obligations derived from approved reward ledger balances and trusted country verification. Client roles cannot create or modify obligations.';
comment on table private.creator_payoneer_payees is
    'Server-only Payoneer recipient mapping. Payee IDs are generated by Skillect; never store Payoneer passwords or payout credentials.';
comment on table private.creator_payout_batches is
    'Immutable-audit-oriented payout batch header. A Skillect admin approval is required before provider submission.';
comment on table private.creator_payout_batch_items is
    'One provider instruction per approved payout obligation with a stable unique client reference for idempotent reconciliation.';
comment on table private.creator_payout_provider_events is
    'Deduplicated provider event inbox. Events must not be trusted or applied until the provider-specific signature contract is implemented and verified.';
),
    amount_minor bigint not null check (amount_minor > 0),
    currency text not null check (currency ~ '^[A-Z]{3}
    id uuid primary key default gen_random_uuid(),
    batch_id uuid not null references private.creator_payout_batches(id) on delete restrict,
    payout_request_id uuid not null references public.creator_payout_requests(id) on delete restrict,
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
    unique (batch_id, payout_request_id)
);

create index if not exists creator_payout_batch_items_batch_status_idx
    on private.creator_payout_batch_items(batch_id, status);
create index if not exists creator_payout_batches_route_status_idx
    on private.creator_payout_batches(payout_route, status, created_at);

create table if not exists private.creator_payout_provider_events (
    id uuid primary key default gen_random_uuid(),
    provider text not null check (provider in ('payoneer', 'upi')),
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

alter table private.creator_payout_batch_items enable row level security;
alter table private.creator_payout_batches enable row level security;
alter table private.creator_payout_provider_events enable row level security;
revoke all on table private.creator_payout_batch_items from public, anon, authenticated;
revoke all on table private.creator_payout_batches from public, anon, authenticated;
revoke all on table private.creator_payout_provider_events from public, anon, authenticated;
grant all on table private.creator_payout_batch_items to service_role;
grant all on table private.creator_payout_batches to service_role;
grant all on table private.creator_payout_provider_events to service_role;

comment on table private.creator_payoneer_payees is
    'Server-only Payoneer recipient mapping. Payee IDs are generated by Skillect; never store Payoneer passwords or payout credentials.';
comment on table private.creator_payout_batches is
    'Immutable-audit-oriented payout batch header. A Skillect admin approval is required before provider submission.';
comment on table private.creator_payout_batch_items is
    'One provider instruction per approved payout obligation with a stable unique client reference for idempotent reconciliation.';
comment on table private.creator_payout_provider_events is
    'Deduplicated provider event inbox. Events must not be trusted or applied until the provider-specific signature contract is implemented and verified.';
),
    status text not null default 'eligible' check (status in ('eligible', 'reserved', 'batched', 'paid', 'failed', 'cancelled', 'held')),
    source_ledger_entry_ids uuid[] not null default '{}',
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    constraint creator_payout_obligation_route_country check (
        (payout_route = 'india_upi' and country_code = 'IN' and currency = 'INR')
        or (payout_route = 'international_payoneer' and country_code <> 'IN')
    )
);
alter table private.creator_payout_obligations enable row level security;
revoke all on table private.creator_payout_obligations from public, anon, authenticated;
grant all on table private.creator_payout_obligations to service_role;
create table if not exists private.creator_payout_batch_items (
    id uuid primary key default gen_random_uuid(),
    batch_id uuid not null references private.creator_payout_batches(id) on delete restrict,
    payout_request_id uuid not null references public.creator_payout_requests(id) on delete restrict,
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
    unique (batch_id, payout_request_id)
);

create index if not exists creator_payout_batch_items_batch_status_idx
    on private.creator_payout_batch_items(batch_id, status);
create index if not exists creator_payout_batches_route_status_idx
    on private.creator_payout_batches(payout_route, status, created_at);

create table if not exists private.creator_payout_provider_events (
    id uuid primary key default gen_random_uuid(),
    provider text not null check (provider in ('payoneer', 'upi')),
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

alter table private.creator_payout_batch_items enable row level security;
alter table private.creator_payout_batches enable row level security;
alter table private.creator_payout_provider_events enable row level security;
revoke all on table private.creator_payout_batch_items from public, anon, authenticated;
revoke all on table private.creator_payout_batches from public, anon, authenticated;
revoke all on table private.creator_payout_provider_events from public, anon, authenticated;
grant all on table private.creator_payout_batch_items to service_role;
grant all on table private.creator_payout_batches to service_role;
grant all on table private.creator_payout_provider_events to service_role;

comment on table private.creator_payoneer_payees is
    'Server-only Payoneer recipient mapping. Payee IDs are generated by Skillect; never store Payoneer passwords or payout credentials.';
comment on table private.creator_payout_batches is
    'Immutable-audit-oriented payout batch header. A Skillect admin approval is required before provider submission.';
comment on table private.creator_payout_batch_items is
    'One provider instruction per approved payout obligation with a stable unique client reference for idempotent reconciliation.';
comment on table private.creator_payout_provider_events is
    'Deduplicated provider event inbox. Events must not be trusted or applied until the provider-specific signature contract is implemented and verified.';
