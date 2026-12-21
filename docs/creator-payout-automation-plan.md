## Owner-approved payout geography (2026-12-21)

- India creators: UPI in INR only.
- Creators outside India: Payoneer Mass Payouts only, subject to the approved Payoneer program's country/currency/method matrix.
- The server determines route from trusted, verified country records; the client cannot choose the route.
- Both routes target approximately 90% automation: automatic eligibility and batch preparation, one Skillect admin review/approval, then server-side execution and reconciliation.
- No manual per-creator transfers. India UPI stays disabled until an approved automated execution route is available; no bank integration, UPI intent links, Razorpay, or payout aggregators are authorized. International Payoneer stays disabled until program approval, API access, credentials, coverage and webhook/status contracts are confirmed.
- Payoneer is resumed for non-India payouts and is not to be treated as paused.

This owner-approved regional policy supersedes any older "UPI only" or "Payoneer paused" wording below.

# Creator payout automation plan

## Product requirement

Skillect creator payouts should be approximately 90% automated. An administrator reviews and approves a prepared payout batch; routine approved payouts are then sent and reconciled by the server. Staff should not manually copy UPI IDs into another app, send individual transfers, or type transaction references for routine successful payouts.

This applies only to Skillect-funded platform rewards. It does not introduce gigs, paid assignments, commissions, marketplace earnings, or ad-engagement rewards. Payouts remain restricted to creators verified as adults (18+).

## Target operator flow

1. Accumulate and validate: the server calculates the payable amount from the append-only reward ledger, checks verified-adult status, verified payout country, payout destination readiness, minimum/maximum limits, currency, holds, duplicate requests, and payout execution readiness and permitted disbursement limits.
2. Prepare a batch: eligible requests are grouped by route and settlement currency (India UPI/INR or international Payoneer-approved currency) and shown in an admin review screen with creator, amount, destination masked by default, eligibility result, exceptions, total batch value, and a downloadable audit record.
3. Admin approval gate: an active administrator reviews the batch and explicitly approves or rejects it. Approval is recorded with actor, timestamp, batch contents/hash, and immutable audit history. No money moves before this action.
4. Automated execution: after approval, a server-side worker submits India payouts through the approved UPI execution route and international payouts through the approved Payoneer Mass Payout API. The Android app never calls a payout bank directly and never holds bank secrets.
5. Automated status tracking: provider-authenticated webhooks are verified, deduplicated, and processed idempotently. A scheduled reconciliation job fetches provider status for missing, delayed, or ambiguous events.
6. Ledger finalization: only a bank-confirmed successful terminal state creates the payout debit in the immutable ledger. Submission acceptance, queued, pending, or processing is not success.
7. Exception-only operator work: invalid destinations, failed transfers, insufficient prefunding, ambiguous timeouts, reversed transfers, mismatched amounts, and webhook/reconciliation failures go to an exception queue. Safe retries reuse the original bank idempotency key; ambiguous outcomes are reconciled before any retry.

## Required payout state model

Use explicit internal states such as requested, eligible, awaiting_admin_approval, rejected_by_admin, approved, submitting, bank_pending, paid, failed, reconciliation_required, and cancelled.

The exact schema migration must preserve the existing append-only ledger, balance reservation, verified-18+ enforcement, and admin-only controls. Do not allow the client to set bank statuses or mark a payout paid. India UPI requests must also require a server-controlled `creator_payout_country_verifications` row with `country_code = 'IN'` and `verification_status = 'verified'`. The table is service-role-only; editable profile country is never sufficient. The verification/onboarding workflow that populates this record is not implemented yet, so requests fail closed until a trusted verification process records it. The Android creator wallet now keeps payout submission disabled and explains that payouts are unavailable until verified-country onboarding and automated bank payout setup are ready; rewards balances and history remain viewable.

## India UPI execution — direct bank integration only

No payout aggregator or third-party payout platform is to be used. The intended route is a direct server-to-server integration with Skillect's own bank, but only if the bank offers and approves a corporate UPI payout/disbursement API for this exact use case.

Before implementation, confirm with the bank:
- Whether it offers a direct corporate UPI payout API (not merely UPI QR, collect, intent, or payment-gateway checkout).
- Whether Skillect's account and platform-funded creator reward payouts are eligible.
- Beneficiary/VPA validation, transaction limits, daily limits, fees, prefunding or account-balance requirements.
- Authentication, signing, IP allowlisting, idempotency, transaction status enquiry, webhook/callback signing, reversal handling, and reconciliation/reporting contracts.
- Production onboarding, KYB, operating hours, support escalation, and sandbox access.

If the bank does not provide an approved direct payout API, Skillect cannot safely automate outbound UPI transfers through UPI alone. Do not simulate automation using UPI intent links or require an administrator to manually pay each creator. Keep payouts disabled until an acceptable direct-bank API route is confirmed or the owner explicitly changes this no-aggregator requirement.

The intended approval design remains one Skillect admin review/approval gate. After approval, the server submits the bank instruction automatically and reconciles its final status. Any bank-side approval configuration must be understood before launch so it does not introduce an unplanned second manual step or bypass Skillect's approval.
## Sensitive banking-data boundary

Skillect must not collect or store a creator's bank account number, IFSC, net-banking credentials, UPI PIN, OTP, card details, or bank login. The only recipient destination contemplated by this UPI-only product is a UPI ID (VPA), and it must be stored privately with strict access controls if and when payout onboarding is enabled. A UPI ID is not authorization to debit an account and must never be used to request a PIN or OTP.

No bank name, account number, credentials, API secret, certificate, or banking document should be requested in ChatGPT or pasted into source code, app configuration, issues, or pull requests. Any future payout-execution integration must be configured by the account owner directly through the institution's official secure onboarding and secret-management channels. The Android app must never receive bank credentials or call a payout endpoint directly.

If the owner does not want a bank-connected payout integration, keep UPI payouts disabled. Do not replace it with manual transfers, UPI intent links, Razorpay, another aggregator, or Payoneer. This is a deliberate fail-closed state, not an incomplete manual workflow.

## Security and reliability requirements

- Derive payout country and route from a server-controlled, verified country record. Never trust editable profile country, device locale, IP geolocation, or client-supplied payout method/currency.
- Keep payout credentials and bank secrets in Supabase secrets / server-side secret storage only.
- Use stable bank beneficiary identifiers and securely store UPI destinations outside exposed schemas.
- Use a stable internal payout ID and bank idempotency key. Never mint a new key just because a network timeout occurred.
- Verify webhook signatures against the bank's documented algorithm, timestamp/replay protections, and secret rotation procedure. Do not accept unsigned callbacks.
- Deduplicate bank event IDs and enforce one bank transfer per approved payout request.
- Reconcile by bank transfer ID and internal reference before retrying an ambiguous request.
- Keep raw bank status, normalized internal status, failure reason, timestamps, fees, UTR/reference, and every state transition in an audit trail; redact secrets and sensitive destination data from logs.
- Use least-privilege service functions and admin JWT authorization. No moderator payout permissions.
- Never automatically retry a definitive failed transfer with a new payout identity until the original transfer is terminal and reconciled.
- Handle reversals/returns with compensating ledger entries; never rewrite historical ledger rows.
- Do not calculate rewards from client-reported analytics events. Reward issuance policy and rates must be separately defined and approved.

## Payout method scope

UPI only. Do not integrate Payoneer, bank transfers, payout aggregators, wallets, or any other payout method. Payoneer remains paused and outside the current scope. Do not add an international payout route unless the owner explicitly changes this UPI-only requirement.

## Current implementation gap

The current Stage B follow-up branch contains legacy manual payout schema/RPC code, but the Android payout experience is now fail-closed and read-only:

- Creator payout request controls and dialogs are removed from the legacy and current wallet screens.
- The Android payout request method returns an unavailable message and does not invoke the payout-request RPC.
- Admin payout queues are read-only in Android; approve, processing, fail, cancel, and confirm-paid controls are removed, and the legacy Android admin transition method also fails closed without invoking its RPC.
- The underlying legacy manual schema and read-only admin queue remain in the feature branch for compatibility/review only. The legacy manual status-transition RPC and creator payout-request RPC have both had execution revoked from `PUBLIC`, `anon`, and `authenticated`; direct clients cannot submit or process payout requests through these endpoints.

The remaining legacy implementation details are:
- The retained request schema is tagged `india_manual_upi`; its request RPC is disabled and cannot be called by client roles. Its database guard still documents the adult, trusted-verification, verified-India-country, and balance requirements for any future replacement workflow.
- The read-only legacy admin queue may expose the UPI VPA to active administrators, but the Android payout admin screen does not provide transfer controls.
- No administrator can use the legacy transition RPC to record an external manual transfer or mark a request paid.
- No bank payout API, transfer worker, signed bank webhook, automated reconciliation, or admin-approved batch execution exists.

Do not represent the current implementation as automated. This plan is a design record only; it does not enable payments or change production.

## Delivery phases

1. The owner may independently decide whether to pursue a compliant payout-execution integration through official secure channels; no banking details are collected in Skillect or ChatGPT.
2. Design and review the payout batch, approval audit, bank transfer, webhook inbox, and reconciliation schema.
3. Implement server-side bank API adapter, beneficiary onboarding/validation, idempotent transfer worker, signed webhook handler, and reconciliation job in a feature branch.
4. Implement admin batch review/approval and exception queue in Android/admin UI.
5. Validate in bank sandbox and controlled live pilot, including duplicate delivery, timeout, insufficient balance, failed VPA, delayed status, reversal, and replay scenarios.
6. Enable production only after explicit owner approval, bank approval, migration review, and live operational sign-off.

No production migration, deployment, bank call, or transfer is authorized by this document.

## Owner decision — no bank integration

The product owner has rejected adding a bank connection to Skillect. Do not build, request, configure, or store bank-account access, bank credentials, bank API keys, certificates, account numbers, or IFSC details. Do not ask the owner to identify a bank. This decision overrides any earlier design text in this document that proposed a direct-bank integration.

UPI may remain the only named payout destination/method in product requirements, but a UPI ID alone cannot initiate an outbound payment. Therefore creator UPI payouts must remain disabled. Do not substitute manual transfers, UPI intent/deep links, Razorpay, any payout aggregator, or Payoneer. Revisit only if the owner explicitly changes this decision and approves a safe execution design.



## Regional route implementation requirements

**India / UPI:** retain the verified-India-country, adult-verification, balance reservation, admin approval and ledger protections. Do not re-enable the legacy manual UPI RPCs. There is currently no approved automated UPI execution route under the owner's no-bank-integration/no-aggregator constraints, so India payouts remain disabled until a compliant route is explicitly approved.

**Outside India / Payoneer:** implement stable creator payee IDs, Payoneer-hosted recipient onboarding, active-payee verification, approved-corridor checks, server-side OAuth/API calls, one admin approval gate, immutable client references/idempotency, authenticated event processing (only according to Payoneer's documented contract), status polling and reconciliation. Never assume global coverage; enforce the account-specific country/currency/method matrix. Keep all Payoneer secrets server-side.

