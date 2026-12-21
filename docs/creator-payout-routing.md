# Creator payout routing

## Product rule

Creator payout routing is determined by the creator's verified country of residence:

- **India (target):** automated UPI payout in INR through a direct API from Skillect's own bank, if the bank approves this payout use case, after one explicit Skillect administrator approval. The existing manual UPI path is interim code only and must not be treated as the final production payout experience.
- **All payout destinations in the current product scope:** UPI only. Do not enable Payoneer, bank transfers, wallets, payout aggregators, or any alternative method. International availability must remain disabled unless the owner explicitly changes this UPI-only requirement.

This is a country-based payout policy, not a creator-selectable method. A creator must not be able to choose UPI for a non-India profile or Payoneer for an India profile.

## Trusted payout-country rule

The Android profile's `country_code` / `country` fields are editable profile information and must not be treated as verified country of residence for financial routing. The current profile-save flow accepts these values from the creator. Do not route payouts based on a self-reported profile field, device locale, IP address, phone prefix, or inferred location.

The Stage B migration now defines `public.creator_payout_country_verifications` as a server-controlled record with a normalized ISO 3166-1 alpha-2 country code, verification status, verification source, and audit timestamps. It is service-role-only. The payout-request guard fails closed unless this record is verified as `IN`. The trusted verification/onboarding workflow that populates the record is not implemented yet, so no creator can successfully request a payout until that workflow exists and records verified country. The server must derive payout method and currency from that verified record; ignore client-supplied payout method/currency for authorization. A country change must trigger re-verification and must not silently reroute an existing payout destination or an in-flight payout.

## Eligibility

- Skillect community access remains 16+.
- Creator rewards and payout requests are restricted to verified adults aged 18+.
- The server must independently verify the account's DOB, trusted 18+ verification, and payout eligibility. Android UI checks are not authorization.
- Only platform-funded rewards are in scope. No gigs, commissions, marketplace earnings, or ad-engagement rewards.

## Payoneer

Payoneer is paused and outside the current UPI-only payout scope. Do not implement, activate, or call Payoneer APIs unless the owner explicitly changes this requirement.

## Current Stage B implementation status

The Stage B follow-up branch contains legacy India UPI request and manual state-transition code, but those actions are disabled in the Android app. Creator wallet screens are read-only for payouts, the Android payout request method fails closed without calling the request RPC, and admin payout screens no longer expose manual transition controls. The backend schema/RPC code remains legacy feature-branch code and is not an enabled production payout route. It must be replaced by the approved direct-bank batch workflow before payout controls can return.

The legacy backend implementation details are:

- The payout schema permits only `india_manual_upi` with `INR`. No non-UPI payout routing is enabled.
- The Android creator wallet collects a UPI ID and a positive payout amount in paise. The client validates the basic VPA format, and the server validates it again.
- The authenticated `request_creator_payout` RPC creates the request and stores the normalized UPI VPA in `private.creator_payout_destinations`, outside the exposed API schema. Direct authenticated inserts into the payout-request table are revoked.
- The active-admin payout queue RPC is the only application read path that returns the stored UPI VPA. Creators, moderators, and ordinary authenticated API roles do not receive payout destination details.
- Admins currently make the UPI transfer outside Skillect and then record the successful transfer reference through the audited status-transition RPC. This is an interim manual implementation only; it does not satisfy the product requirement for admin-approved automated payouts and must not be shipped as the final payout system.
- Non-UPI payout methods, including Payoneer, remain disabled and unimplemented.

These changes are present on the Stage B follow-up branch and remain subject to review and migration approval. Do not describe Payoneer Mass Payouts as active, available, or connected until its program approval, API integration, and account configuration have been completed and verified.

## Release sequencing

1. Do not enable production payouts until Skillect's own bank confirms and approves a direct corporate UPI payout API and the automated workflow is implemented. The existing manual transfer flow is not an acceptable production end state. No payout aggregator or third-party payout platform may be introduced. If Skillect's bank does not offer an approved direct corporate UPI payout API, keep payouts disabled rather than silently substituting another provider.
2. Implement verified payout-country and currency eligibility, bank-supported beneficiary validation, and the Skillect admin batch-review/approval gate.
3. Add server-side direct bank API transfer submission with idempotency, signed webhook verification, and scheduled reconciliation.
4. Add exception handling for invalid destinations, bank API failures, insufficient prefunding, ambiguous timeouts, and reversals.
5. Validate in bank sandbox and a controlled live pilot before enabling the India route. Keep all non-UPI payout methods disabled unless the owner explicitly changes the UPI-only requirement.

No production migrations, provider calls, or payment transfers are performed by this design note.
