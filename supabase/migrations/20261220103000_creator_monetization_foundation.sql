-- Skillect creator monetization foundation.
-- Supports Skillect platform rewards only. Creator payouts are manual.
-- This migration is source-only until explicitly reviewed and deployed.

create table if not exists public.creator_monetization_verifications (
    creator_id uuid primary key references auth.users(id) on delete cascade,
    verification_status text not null default 'unverified'
        check (verification_status in ('unverified', 'verified_18_plus', 'rejected', 'expired')),
    age_verified_at timestamptz,
    verified_by uuid references auth.users(id) on delete set null,
    verification_method text,
    updated_at timestamptz not null default now(),
    constraint creator_monetization_verification_consistency check (
        (verification_status = 'verified_18_plus' and age_verified_at is not null and verified_by is not null)
        or verification_status <> 'verified_18_plus'
    )
);

-- Financial routing must use a server-controlled country verification record,
-- never the editable profile country or device/IP inference.
create table if not exists public.creator_payout_country_verifications (
    creator_id uuid primary key references auth.users(id) on delete restrict,
    country_code text not null check (country_code ~ '^[A-Z]{2}
    id uuid primary key default gen_random_uuid(),
    idempotency_key uuid not null unique default gen_random_uuid(),
    creator_id uuid not null references auth.users(id) on delete restrict,
    earning_source text not null
        check (earning_source in ('platform_reward', 'payout', 'manual_adjustment')),
    entry_kind text not null check (entry_kind in ('credit', 'debit')),
    amount_minor bigint not null check (amount_minor > 0),
    currency text not null check (currency ~ '^[A-Z]{3}$'),
    balance_status text not null default 'available'
        check (balance_status in ('available', 'void')),
    source_id uuid,
    description text not null check (length(btrim(description)) between 1 and 500),
    created_by uuid references auth.users(id) on delete set null,
    created_at timestamptz not null default now(),
    constraint creator_earning_source_shape check (
        (earning_source = 'payout' and entry_kind = 'debit' and source_id is not null)
        or (earning_source <> 'payout' and entry_kind = 'credit')
    )
);

create index if not exists creator_earning_entries_creator_currency_idx
    on public.creator_earning_entries (creator_id, currency, created_at desc);

create unique index if not exists creator_earning_entries_source_once_idx
    on public.creator_earning_entries (earning_source, source_id, entry_kind)
    where source_id is not null;

create table if not exists public.creator_payout_requests (
    id uuid primary key default gen_random_uuid(),
    creator_id uuid not null references auth.users(id) on delete restrict,
    payout_method text not null check (payout_method = 'india_manual_upi'),
    amount_minor bigint not null check (amount_minor > 0),
    currency text not null check (currency ~ '^[A-Z]{3}$'),
    status text not null default 'requested'
        check (status in ('requested', 'approved', 'processing', 'paid', 'failed', 'cancelled')),
    payment_reference text,
    admin_note text,
    requested_at timestamptz not null default now(),
    processed_at timestamptz,
    processed_by uuid references auth.users(id) on delete set null,
    constraint creator_payout_method_currency check (
        payout_method = 'india_manual_upi' and currency = 'INR'
    )
);

create index if not exists creator_payout_requests_creator_status_idx
    on public.creator_payout_requests (creator_id, status, requested_at desc);

-- Creators can read their own earning history and payout requests.
-- All financial writes and all verification writes are service-role/admin operations.
alter table public.creator_monetization_verifications enable row level security;
alter table public.creator_earning_entries enable row level security;
alter table public.creator_payout_requests enable row level security;

revoke all on table public.creator_monetization_verifications from public, anon, authenticated;
revoke all on table public.creator_earning_entries from public, anon, authenticated;
revoke all on table public.creator_payout_requests from public, anon, authenticated;

grant select on table public.creator_earning_entries to authenticated;
grant select on table public.creator_payout_requests to authenticated;
grant insert on table public.creator_payout_requests to authenticated;

grant all on table public.creator_monetization_verifications to service_role;
grant all on table public.creator_earning_entries to service_role;
grant all on table public.creator_payout_requests to service_role;

drop policy if exists "Creators read own earning entries" on public.creator_earning_entries;
create policy "Creators read own earning entries"
    on public.creator_earning_entries for select to authenticated
    using (creator_id = (select auth.uid()));

drop policy if exists "Creators read own payout requests" on public.creator_payout_requests;
create policy "Creators read own payout requests"
    on public.creator_payout_requests for select to authenticated
    using (creator_id = (select auth.uid()));

drop policy if exists "Creators request own payouts" on public.creator_payout_requests;
create policy "Creators request own payouts"
    on public.creator_payout_requests for insert to authenticated
    with check (creator_id = (select auth.uid()));

-- Guard payout requests against unverified/under-18 accounts and concurrent
-- over-withdrawal. UPI/Payoneer destination details are intentionally absent.
create or replace function private.guard_creator_payout_request()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_birth_date date;
    v_verified boolean;
    v_verified_country text;
    v_available bigint;
    v_reserved bigint;
begin
    if new.creator_id is distinct from auth.uid() then
        raise exception 'Payout requests must belong to the signed-in creator';
    end if;

    -- Client inserts may only create a fresh request. Processing metadata and
    -- completion status are controlled by trusted admin/service-role workflows.
    if new.status <> 'requested'
        or new.payment_reference is not null
        or new.processed_at is not null
        or new.processed_by is not null
        or new.admin_note is not null
    then
        raise exception 'Creators may only submit a new payout request';
    end if;

    select p.date_of_birth
      into v_birth_date
      from public.profiles p
     where p.id = new.creator_id
     for update;

    if v_birth_date is null or v_birth_date > (current_date - interval '18 years')::date then
        raise exception 'Creator payouts are available only to adults aged 18 or older';
    end if;

    select exists (
        select 1
          from public.creator_monetization_verifications v
         where v.creator_id = new.creator_id
           and v.verification_status = 'verified_18_plus'
           and v.age_verified_at is not null
    ) into v_verified;

    if not v_verified then
        raise exception 'Creator monetization eligibility has not been verified';
    end if;

    select country_code
      into v_verified_country
      from public.creator_payout_country_verifications
     where creator_id = new.creator_id
       and verification_status = 'verified'
       and verified_at is not null;

    if v_verified_country is distinct from 'IN' then
        raise exception 'UPI payouts require a verified India payout-country record';
    end if;

    select coalesce(sum(
        case when e.entry_kind = 'credit' then e.amount_minor else -e.amount_minor end
    ), 0)::bigint
      into v_available
      from public.creator_earning_entries e
     where e.creator_id = new.creator_id
       and e.currency = new.currency
       and e.balance_status = 'available';

    select coalesce(sum(r.amount_minor), 0)::bigint
      into v_reserved
      from public.creator_payout_requests r
     where r.creator_id = new.creator_id
       and r.currency = new.currency
       and r.status in ('requested', 'approved', 'processing');

    if new.amount_minor > greatest(v_available - v_reserved, 0) then
        raise exception 'Requested payout exceeds the available balance';
    end if;

    return new;
end;
$$;

revoke all on function private.guard_creator_payout_request() from public, anon, authenticated;

drop trigger if exists guard_creator_payout_request_before_insert on public.creator_payout_requests;
create trigger guard_creator_payout_request_before_insert
    before insert on public.creator_payout_requests
    for each row execute function private.guard_creator_payout_request();

-- A paid payout creates exactly one immutable debit ledger entry. Failed or
-- cancelled requests do not debit the creator and release the reserved balance.
create or replace function private.record_creator_payout_debit()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
    if old.status in ('paid', 'failed', 'cancelled') and new.status is distinct from old.status then
        raise exception 'Completed payout requests cannot be reopened or changed';
    end if;

    if new.status = 'paid' and old.status is distinct from 'paid' then
        if new.payment_reference is null or length(btrim(new.payment_reference)) = 0
            or new.processed_at is null or new.processed_by is null then
            raise exception 'A confirmed transaction reference and processing audit are required before marking a payout paid';
        end if;

        insert into public.creator_earning_entries (
            creator_id, earning_source, entry_kind, amount_minor, currency,
            balance_status, source_id, description, created_by
        )
        values (
            new.creator_id, 'payout', 'debit', new.amount_minor, new.currency,
            'available', new.id, 'Creator payout completed', new.processed_by
        )
        on conflict do nothing;
    end if;

    return new;
end;
$$;

revoke all on function private.record_creator_payout_debit() from public, anon, authenticated;

drop trigger if exists record_creator_payout_debit_after_update on public.creator_payout_requests;
create trigger record_creator_payout_debit_after_update
    after update of status on public.creator_payout_requests
    for each row execute function private.record_creator_payout_debit();

-- Ledger entries are immutable. Corrections use compensating entries rather than
-- editing/deleting historical financial records.
create or replace function private.prevent_creator_earning_entry_mutation()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
    raise exception 'Creator earning ledger entries are immutable';
end;
$$;

revoke all on function private.prevent_creator_earning_entry_mutation() from public, anon, authenticated;

drop trigger if exists prevent_creator_earning_entry_mutation on public.creator_earning_entries;
create trigger prevent_creator_earning_entry_mutation
    before update or delete on public.creator_earning_entries
    for each row execute function private.prevent_creator_earning_entry_mutation();

comment on table public.creator_payout_country_verifications is
    'Server-controlled verified payout-country record used for financial routing. Never derive it from editable profile country, device locale, IP, or phone prefix.';
comment on table public.creator_monetization_verifications is
    'Stores only an eligibility decision and audit metadata; never store PAN, Aadhaar, identity document images, or payment credentials here.';
comment on table public.creator_earning_entries is
    'Append-only creator ledger for platform rewards and completed payouts. Analytics events are not payout evidence.';
comment on table public.creator_payout_requests is
    'Manual payout requests only. Intentionally contains no UPI ID, bank account, Payoneer login, PIN, OTP, or recipient credential.';
),
    verification_status text not null default 'unverified'
        check (verification_status in ('unverified', 'verified', 'rejected', 'expired')),
    verification_source text not null check (length(btrim(verification_source)) between 1 and 120),
    verified_at timestamptz,
    verified_by uuid references auth.users(id) on delete set null,
    updated_at timestamptz not null default now(),
    constraint creator_payout_country_verification_consistency check (
        (verification_status = 'verified' and verified_at is not null and verified_by is not null)
        or verification_status <> 'verified'
    )
);

alter table public.creator_payout_country_verifications enable row level security;
revoke all on table public.creator_payout_country_verifications from public, anon, authenticated;
grant all on table public.creator_payout_country_verifications to service_role;

create table if not exists public.creator_earning_entries (
    id uuid primary key default gen_random_uuid(),
    idempotency_key uuid not null unique default gen_random_uuid(),
    creator_id uuid not null references auth.users(id) on delete restrict,
    earning_source text not null
        check (earning_source in ('platform_reward', 'payout', 'manual_adjustment')),
    entry_kind text not null check (entry_kind in ('credit', 'debit')),
    amount_minor bigint not null check (amount_minor > 0),
    currency text not null check (currency ~ '^[A-Z]{3}$'),
    balance_status text not null default 'available'
        check (balance_status in ('available', 'void')),
    source_id uuid,
    description text not null check (length(btrim(description)) between 1 and 500),
    created_by uuid references auth.users(id) on delete set null,
    created_at timestamptz not null default now(),
    constraint creator_earning_source_shape check (
        (earning_source = 'payout' and entry_kind = 'debit' and source_id is not null)
        or (earning_source <> 'payout' and entry_kind = 'credit')
    )
);

create index if not exists creator_earning_entries_creator_currency_idx
    on public.creator_earning_entries (creator_id, currency, created_at desc);

create unique index if not exists creator_earning_entries_source_once_idx
    on public.creator_earning_entries (earning_source, source_id, entry_kind)
    where source_id is not null;

create table if not exists public.creator_payout_requests (
    id uuid primary key default gen_random_uuid(),
    creator_id uuid not null references auth.users(id) on delete restrict,
    payout_method text not null check (payout_method = 'india_manual_upi'),
    amount_minor bigint not null check (amount_minor > 0),
    currency text not null check (currency ~ '^[A-Z]{3}$'),
    status text not null default 'requested'
        check (status in ('requested', 'approved', 'processing', 'paid', 'failed', 'cancelled')),
    payment_reference text,
    admin_note text,
    requested_at timestamptz not null default now(),
    processed_at timestamptz,
    processed_by uuid references auth.users(id) on delete set null,
    constraint creator_payout_method_currency check (
        payout_method = 'india_manual_upi' and currency = 'INR'
    )
);

create index if not exists creator_payout_requests_creator_status_idx
    on public.creator_payout_requests (creator_id, status, requested_at desc);

-- Creators can read their own earning history and payout requests.
-- All financial writes and all verification writes are service-role/admin operations.
alter table public.creator_monetization_verifications enable row level security;
alter table public.creator_earning_entries enable row level security;
alter table public.creator_payout_requests enable row level security;

revoke all on table public.creator_monetization_verifications from public, anon, authenticated;
revoke all on table public.creator_earning_entries from public, anon, authenticated;
revoke all on table public.creator_payout_requests from public, anon, authenticated;

grant select on table public.creator_earning_entries to authenticated;
grant select on table public.creator_payout_requests to authenticated;
grant insert on table public.creator_payout_requests to authenticated;

grant all on table public.creator_monetization_verifications to service_role;
grant all on table public.creator_earning_entries to service_role;
grant all on table public.creator_payout_requests to service_role;

drop policy if exists "Creators read own earning entries" on public.creator_earning_entries;
create policy "Creators read own earning entries"
    on public.creator_earning_entries for select to authenticated
    using (creator_id = (select auth.uid()));

drop policy if exists "Creators read own payout requests" on public.creator_payout_requests;
create policy "Creators read own payout requests"
    on public.creator_payout_requests for select to authenticated
    using (creator_id = (select auth.uid()));

drop policy if exists "Creators request own payouts" on public.creator_payout_requests;
create policy "Creators request own payouts"
    on public.creator_payout_requests for insert to authenticated
    with check (creator_id = (select auth.uid()));

-- Guard payout requests against unverified/under-18 accounts and concurrent
-- over-withdrawal. UPI/Payoneer destination details are intentionally absent.
create or replace function private.guard_creator_payout_request()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_birth_date date;
    v_verified boolean;
    v_available bigint;
    v_reserved bigint;
begin
    if new.creator_id is distinct from auth.uid() then
        raise exception 'Payout requests must belong to the signed-in creator';
    end if;

    -- Client inserts may only create a fresh request. Processing metadata and
    -- completion status are controlled by trusted admin/service-role workflows.
    if new.status <> 'requested'
        or new.payment_reference is not null
        or new.processed_at is not null
        or new.processed_by is not null
        or new.admin_note is not null
    then
        raise exception 'Creators may only submit a new payout request';
    end if;

    select p.date_of_birth
      into v_birth_date
      from public.profiles p
     where p.id = new.creator_id
     for update;

    if v_birth_date is null or v_birth_date > (current_date - interval '18 years')::date then
        raise exception 'Creator payouts are available only to adults aged 18 or older';
    end if;

    select exists (
        select 1
          from public.creator_monetization_verifications v
         where v.creator_id = new.creator_id
           and v.verification_status = 'verified_18_plus'
           and v.age_verified_at is not null
    ) into v_verified;

    if not v_verified then
        raise exception 'Creator monetization eligibility has not been verified';
    end if;

    select coalesce(sum(
        case when e.entry_kind = 'credit' then e.amount_minor else -e.amount_minor end
    ), 0)::bigint
      into v_available
      from public.creator_earning_entries e
     where e.creator_id = new.creator_id
       and e.currency = new.currency
       and e.balance_status = 'available';

    select coalesce(sum(r.amount_minor), 0)::bigint
      into v_reserved
      from public.creator_payout_requests r
     where r.creator_id = new.creator_id
       and r.currency = new.currency
       and r.status in ('requested', 'approved', 'processing');

    if new.amount_minor > greatest(v_available - v_reserved, 0) then
        raise exception 'Requested payout exceeds the available balance';
    end if;

    return new;
end;
$$;

revoke all on function private.guard_creator_payout_request() from public, anon, authenticated;

drop trigger if exists guard_creator_payout_request_before_insert on public.creator_payout_requests;
create trigger guard_creator_payout_request_before_insert
    before insert on public.creator_payout_requests
    for each row execute function private.guard_creator_payout_request();

-- A paid payout creates exactly one immutable debit ledger entry. Failed or
-- cancelled requests do not debit the creator and release the reserved balance.
create or replace function private.record_creator_payout_debit()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
    if old.status in ('paid', 'failed', 'cancelled') and new.status is distinct from old.status then
        raise exception 'Completed payout requests cannot be reopened or changed';
    end if;

    if new.status = 'paid' and old.status is distinct from 'paid' then
        if new.payment_reference is null or length(btrim(new.payment_reference)) = 0
            or new.processed_at is null or new.processed_by is null then
            raise exception 'A confirmed transaction reference and processing audit are required before marking a payout paid';
        end if;

        insert into public.creator_earning_entries (
            creator_id, earning_source, entry_kind, amount_minor, currency,
            balance_status, source_id, description, created_by
        )
        values (
            new.creator_id, 'payout', 'debit', new.amount_minor, new.currency,
            'available', new.id, 'Creator payout completed', new.processed_by
        )
        on conflict do nothing;
    end if;

    return new;
end;
$$;

revoke all on function private.record_creator_payout_debit() from public, anon, authenticated;

drop trigger if exists record_creator_payout_debit_after_update on public.creator_payout_requests;
create trigger record_creator_payout_debit_after_update
    after update of status on public.creator_payout_requests
    for each row execute function private.record_creator_payout_debit();

-- Ledger entries are immutable. Corrections use compensating entries rather than
-- editing/deleting historical financial records.
create or replace function private.prevent_creator_earning_entry_mutation()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
    raise exception 'Creator earning ledger entries are immutable';
end;
$$;

revoke all on function private.prevent_creator_earning_entry_mutation() from public, anon, authenticated;

drop trigger if exists prevent_creator_earning_entry_mutation on public.creator_earning_entries;
create trigger prevent_creator_earning_entry_mutation
    before update or delete on public.creator_earning_entries
    for each row execute function private.prevent_creator_earning_entry_mutation();

comment on table public.creator_monetization_verifications is
    'Stores only an eligibility decision and audit metadata; never store PAN, Aadhaar, identity document images, or payment credentials here.';
comment on table public.creator_earning_entries is
    'Append-only creator ledger for platform rewards and completed payouts. Analytics events are not payout evidence.';
comment on table public.creator_payout_requests is
    'Manual payout requests only. Intentionally contains no UPI ID, bank account, Payoneer login, PIN, OTP, or recipient credential.';
