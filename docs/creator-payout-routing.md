# Creator payout routing

## Product rule

Creator payout routing is determined by the creator's verified country of residence:

- **India (target):** automated UPI payout in INR through a direct API from Skillect's own bank, if the bank approves this payout use case, after one explicit Skillect administrator approval. The existing manual UPI path is interim code only and must not be treated as the final production payout experience.
- **Other countries:** Payoneer Mass Payouts, but only where Payoneer supports the recipient country and payout currency and the platform's Payoneer account is enabled for that route.

This is a country-based payout policy, not a creator-selectable method. A creator must not be able to choose UPI for a non-India profile or Payoneer for an India profile.

## Trusted payout-country rule

The Android profile's `country_code` / `country` fields are editable profile information and must not be treated as verified country of residence for financial routing. The current profile-save flow accepts these values from the creator. Do not route payouts based on a self-reported profile field, device locale, IP address, phone prefix, or inferred location.

Before enabling either route, establish a separate server-controlled payout-country record using the country information verified through the approved payout/KYC process (and any additional verification required for the India UPI route). Store a normalized ISO 3166-1 alpha-2 country code, verification status, verification source, and audit timestamps. The server must derive payout method and currency from that verified record; ignore client-supplied payout method/currency for authorization. A country change must trigger re-verification and must not silently reroute an existing payout destination or an in-flight payout.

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

## Current Stage B implementation status

The Stage B follow-up branch implements the India UPI request path, but it is still a manual payout workflow:

- The payout schema permits only `india_manual_upi` with `INR`. International payout routing is not enabled.
- The Android creator wallet collects a UPI ID and a positive payout amount in paise. The client validates the basic VPA format, and the server validates it again.
- The authenticated `request_creator_payout` RPC creates the request and stores the normalized UPI VPA in `private.creator_payout_destinations`, outside the exposed API schema. Direct authenticated inserts into the payout-request table are revoked.
- The active-admin payout queue RPC is the only application read path that returns the stored UPI VPA. Creators, moderators, and ordinary authenticated API roles do not receive payout destination details.
- Admins currently make the UPI transfer outside Skillect and then record the successful transfer reference through the audited status-transition RPC. This is an interim manual implementation only; it does not satisfy the product requirement for admin-approved automated payouts and must not be shipped as the final payout system.
- Payoneer onboarding, international payout routing, direct bank API calls, and bank transaction reconciliation remain paused and unimplemented.

These changes are present on the Stage B follow-up branch and remain subject to review and migration approval. Do not describe Payoneer Mass Payouts as active, available, or connected until its program approval, API integration, and account configuration have been completed and verified.

## Release sequencing

1. Do not enable production payouts until Skillect's own bank confirms and approves a direct corporate UPI payout API and the automated workflow is implemented. The existing manual transfer flow is not an acceptable production end state. No payout aggregator or third-party payout platform may be introduced. If Skillect's bank does not offer an approved direct corporate UPI payout API, keep payouts disabled rather than silently substituting another provider.
2. Implement verified payout-country and currency eligibility, bank-supported beneficiary validation, and the Skillect admin batch-review/approval gate.
3. Add server-side direct bank API transfer submission with idempotency, signed webhook verification, and scheduled reconciliation.
4. Add exception handling for invalid destinations, bank API failures, insufficient prefunding, ambiguous timeouts, and reversals.
5. Validate in bank sandbox and a controlled live pilot before enabling the India route. Keep Payoneer paused until separately resumed and approved.

No production migrations, provider calls, or payment transfers are performed by this design note.
