-- Backward compatibility for installed Skillect Android clients 2.2.8 and 2.2.9.
-- These clients submit creator_payout_requests directly through PostgREST using
-- creator_id, payout_method, amount_minor and currency. Keep that contract
-- available without weakening the server-side eligibility/ownership trigger.
--
-- This does NOT enable payment execution, admin transitions, or direct access to
-- private UPI destinations. It only preserves legacy payout-request intake.
-- The existing BEFORE INSERT guard_creator_payout_request trigger remains the
-- authoritative validation layer for owner, status, age verification, verified
-- India payout country, and available balance.

grant insert on table public.creator_payout_requests to authenticated;

drop policy if exists "Creators submit own legacy payout requests" on public.creator_payout_requests;
create policy "Creators submit own legacy payout requests"
    on public.creator_payout_requests
    for insert
    to authenticated
    with check (
        creator_id = (select auth.uid())
        and payout_method = 'india_manual_upi'
        and currency = 'INR'
        and status = 'requested'
        and payment_reference is null
        and admin_note is null
        and processed_at is null
        and processed_by is null
    );

comment on policy "Creators submit own legacy payout requests" on public.creator_payout_requests is
    'Compatibility policy for installed Android 2.2.8/2.2.9 clients. The BEFORE INSERT guard trigger performs authoritative eligibility and balance checks. This policy does not execute payouts.';
