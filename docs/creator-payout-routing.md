# Creator payout routing

## Product rule — owner-approved regional routing

Payout method is determined by the creator's **server-verified country of residence**:

- **India:** UPI in INR only.
- **Outside India (worldwide):** Payoneer Mass Payouts only, limited to countries/currencies/methods enabled for Skillect's approved Payoneer program.

Creators cannot select or override their payout route. Never route using editable profile country, device locale, IP address, phone prefix, or client-supplied currency/method. A country change requires trusted re-verification and must not silently reroute an in-flight payout.

Both routes use the same operating model: automatic eligibility and batch preparation, one explicit Skillect admin review/approval, then server-side execution and provider-status reconciliation. No manual per-creator transfer process.

India UPI remains fail-closed until an approved automated UPI execution route is available. The owner has not authorized bank integration, manual transfers, UPI intent links, Razorpay, or payout aggregators; do not add any of these as substitutes.

International Payoneer remains fail-closed until Payoneer approves Skillect's Mass Payout program/use case, enables the required API, confirms country/currency coverage, and issues credentials through its secure owner-facing process. A normal Payoneer account alone is not proof of Mass Payout API access.


## Trusted payout-country rule

The Android profile's `country_code` / `country` fields are editable profile information and must not be treated as verified country of residence for financial routing. The current profile-save flow accepts these values from the creator. Do not route payouts based on a self-reported profile field, device locale, IP address, phone prefix, or inferred location.

The Stage B migration now defines `public.creator_payout_country_verifications` as a server-controlled record with a normalized ISO 3166-1 alpha-2 country code, verification status, verification source, and audit timestamps. It is service-role-only. The payout-request guard fails closed unless this record is verified as `IN`. The trusted verification/onboarding workflow that populates the record is not implemented yet, so no creator can successfully request a payout until that workflow exists and records verified country. The server must derive payout method and currency from that verified record; ignore client-supplied payout method/currency for authorization. A country change must trigger re-verification and must not silently reroute an existing payout destination or an in-flight payout.

## Sensitive banking-data boundary

Skillect must not collect or store a creator's bank account number, IFSC, net-banking credentials, UPI PIN, OTP, card details, or bank login. The only recipient destination contemplated by this UPI-only product is a UPI ID (VPA), and it must be stored privately with strict access controls if and when payout onboarding is enabled. A UPI ID is not authorization to debit an account and must never be used to request a PIN or OTP.

No bank name, account number, credentials, API secret, certificate, or banking document should be requested in ChatGPT or pasted into source code, app configuration, issues, or pull requests. Any future payout-execution integration must be configured by the account owner directly through the institution's official secure onboarding and secret-management channels. The Android app must never receive bank credentials or call a payout endpoint directly.

If the owner does not want a bank-connected payout integration, keep UPI payouts disabled. Do not replace it with manual transfers, UPI intent links, Razorpay, another aggregator, or Payoneer. This is a deliberate fail-closed state, not an incomplete manual workflow.

## Eligibility

- Skillect community access remains 16+.
- Creator rewards and payout requests are restricted to verified adults aged 18+.
- The server must independently verify the account's DOB, trusted 18+ verification, and payout eligibility. Android UI checks are not authorization.
- Only platform-funded rewards are in scope. No gigs, commissions, marketplace earnings, or ad-engagement rewards.

## Payoneer

Payoneer is paused and outside the current UPI-only payout scope. Do not implement, activate, or call Payoneer APIs unless the owner explicitly changes this requirement.

## Current Stage B implementation status

The Stage B follow-up branch retains legacy India UPI request and manual state-transition RPCs for historical compatibility, but the Android app does not use them as an active payout route. Creator wallet and admin payout screens are read-only. The Android payout-request method fails closed without calling the request RPC, and the legacy admin transition method also fails closed without calling its state-transition RPC. The Android admin list does not expose creator UPI destinations. The backend schema/RPC code remains feature-branch legacy code; it is not an approved or enabled production payout route. It must be replaced by the approved direct-bank batch workflow before payout controls can return.

The following describes retained legacy backend code only, not an active Android payout flow:

- The legacy payout schema permits only `india_manual_upi` with `INR`. No non-UPI payout routing is enabled.
- The legacy `request_creator_payout` RPC stores the normalized UPI VPA in `private.creator_payout_destinations`, outside the exposed API schema. Direct authenticated inserts into the payout-request table are revoked. The Android app no longer collects a UPI ID or calls this RPC.
- The legacy active-admin payout queue RPC can return the stored UPI VPA to an active admin. The Android admin UI does not display that destination.
- The legacy status-transition RPC records manual state changes; it does not initiate a bank transfer. Android no longer exposes manual status controls, and its legacy transition method fails closed without invoking the RPC.
- Non-UPI payout methods, including Payoneer, remain disabled and unimplemented.

These changes are present on the Stage B follow-up branch and remain subject to review and migration approval. Do not describe Payoneer Mass Payouts as active, available, or connected until its program approval, API integration, and account configuration have been completed and verified.

## Release sequencing

1. Do not enable production payouts unless the owner independently configures and approves a secure, compliant UPI payout-execution mechanism through its official onboarding channel. Never request or store bank login credentials, account numbers, IFSC, UPI PINs, OTPs, or banking documents in Skillect or ChatGPT. The existing manual transfer flow is not an acceptable production end state. No payout aggregator or third-party payout platform may be introduced. If Skillect's bank does not offer an approved direct corporate UPI payout API, keep payouts disabled rather than silently substituting another provider.
2. Implement verified payout-country and currency eligibility, bank-supported beneficiary validation, and the Skillect admin batch-review/approval gate.
3. Add server-side direct bank API transfer submission with idempotency, signed webhook verification, and scheduled reconciliation.
4. Add exception handling for invalid destinations, bank API failures, insufficient prefunding, ambiguous timeouts, and reversals.
5. Validate in bank sandbox and a controlled live pilot before enabling the India route. Keep all non-UPI payout methods disabled unless the owner explicitly changes the UPI-only requirement.

No production migrations, provider calls, or payment transfers are performed by this design note.


## Owner decision — no bank integration

The product owner has rejected adding a bank connection to Skillect. Do not build, request, configure, or store bank-account access, bank credentials, bank API keys, certificates, account numbers, or IFSC details. Do not ask the owner to identify a bank. This decision overrides any earlier design text in this document that proposed a direct-bank integration.

UPI may remain the only named payout destination/method in product requirements, but a UPI ID alone cannot initiate an outbound payment. Therefore creator UPI payouts must remain disabled. Do not substitute manual transfers, UPI intent/deep links, Razorpay, any payout aggregator, or Payoneer. Revisit only if the owner explicitly changes this decision and approves a safe execution design.



## Owner-approved regional routing clarification (2026-12-21)

This section supersedes older "UPI only" wording elsewhere in this document: India = UPI; outside India = Payoneer. Payoneer is resumed for international creator payouts. Its previous paused status no longer applies. This policy does not authorize bank integrations, manual transfers, or any payout provider other than Payoneer for non-India creators.
