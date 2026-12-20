# Creator payout routing

## Product rule

Creator payout routing is determined by the creator's verified country of residence:

- **India:** manual UPI payout in INR.
- **Other countries:** Payoneer Mass Payouts, but only where Payoneer supports the recipient country and payout currency and the platform's Payoneer account is enabled for that route.

This is a country-based payout policy, not a creator-selectable method. A creator must not be able to choose UPI for a non-India profile or Payoneer for an India profile.

## Eligibility

- Skillect community access remains 16+.
- Creator rewards and payout requests are restricted to verified adults aged 18+.
- The server must independently verify the account's DOB, trusted 18+ verification, and payout eligibility. Android UI checks are not authorization.
- Only platform-funded rewards are in scope. No gigs, commissions, marketplace earnings, or ad-engagement rewards.

## Payoneer Mass Payouts boundary

The international route is **not implemented or connected yet**. Before enabling it, implementation must:

1. Confirm the Payoneer Mass Payout API product, account approval, supported recipient countries, currencies, and minimum/maximum limits for Skillect's account.
2. Use Payoneer's documented Mass Payout payee-onboarding flow. Skillect generates a stable, unique `payee_id` for each creator in its own system; the creator does not manually invent or type this identifier.
3. The server calls Payoneer's Create Registration Link API with that `payee_id`, then sends the creator to the returned Payoneer-hosted URL. For creators with an existing Payoneer account, use the documented `already_have_an_account: true` option where supported. Optional prefilled profile fields must be limited to fields the creator has supplied and consented to share.
4. Track registration and approval using Payoneer's payee-status API and/or verified webhook events. A creator is not payout-ready until Payoneer reports the payee as active. Store the Skillect `payee_id` and the minimum status/reference metadata; never store Payoneer passwords, API secrets, OTPs, or login credentials.
5. Create an authenticated server-side payout workflow. Submit payout instructions using the active `payee_id`, a unique `client_reference_id`, approved amount, and validated currency. Use the same client reference when safely retrying the same instruction; do not create a new payout identity on retry.
6. Ensure the Payoneer program balance is funded before submitting payouts. Payoneer requires sufficient prefunded balance and an active payee; API acceptance alone does not mean every instruction passed asynchronous validation.
7. Process each payout asynchronously. Verify webhook authenticity, deduplicate events, reconcile status through Payoneer's status API, and retain the provider's raw status and identifiers for audit. `Pending` and `Pending Payee` are not paid states. Do not automatically map `Transferred` to Skillect's `paid` state for bank routes: Payoneer documents that a transfer can still fail while reaching the beneficiary bank. Map provider statuses to internal terminal states only after confirming the exact semantics for Skillect's enabled payout routes. If the provider's status is ambiguous, leave the request in processing/reconciliation-required and require a documented manual resolution; never mark paid merely because submission was accepted.
8. Use the same `client_reference_id` when safely retrying the same payout instruction; do not create a second payout with a new reference after an ambiguous timeout. Reconcile by client reference before retrying.
9. Keep provider API secrets in Supabase secrets, never in Android or the repository.

## Current Stage B implementation gap

The current Stage B source does not yet implement this policy end-to-end:

- The payout table constraint currently permits only `india_manual_upi` with `INR`.
- The Android creator wallet currently hardcodes India UPI and INR.
- The repository rejects every payout request except India UPI/INR.
- The admin workflow is manual and records a transaction reference; it does not call Payoneer or any other payment provider.

Do not describe Payoneer Mass Payouts as active, available, or connected until the API integration and account configuration have been completed and verified.

## Release sequencing

1. Keep India UPI manual payouts as the only enabled route until international support is implemented.
2. Implement country/currency eligibility and recipient onboarding against the verified Payoneer contract.
3. Add server-side Payoneer transfer creation and verified webhook reconciliation.
4. Add admin reconciliation and failure/reversal handling.
5. Enable the international route only after provider sandbox and live-account validation, without weakening the 18+ or ledger controls.

No production migrations, provider calls, or payment transfers are performed by this design note.
