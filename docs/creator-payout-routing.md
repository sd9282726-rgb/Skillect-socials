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
2. Define the recipient onboarding/identifier fields from the actual Payoneer API contract. Do not assume an email address is sufficient; use the recipient identifier and validation required by Payoneer.
3. Store only the minimum recipient reference and required country/currency metadata, protected by strict creator/admin RLS. Never store Payoneer passwords, API secrets, OTPs, or login credentials in creator profile or payout rows.
4. Create an authenticated server-side payout workflow with idempotency, request signing, provider response handling, webhook verification, retries, and reconciliation.
5. Keep payout requests in a pending/processing state until the provider confirms the transfer. Record provider transfer IDs and final status in an auditable ledger; never mark paid merely because a request was submitted.
6. Keep provider API secrets in Supabase secrets, never in Android or the repository.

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
