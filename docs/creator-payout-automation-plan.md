# Creator payout automation plan

## Product requirement

Skillect creator payouts should be approximately 90% automated. An administrator reviews and approves a prepared payout batch; routine approved payouts are then sent and reconciled by the server. Staff should not manually copy UPI IDs into another app, send individual transfers, or type transaction references for routine successful payouts.

This applies only to Skillect-funded platform rewards. It does not introduce gigs, paid assignments, commissions, marketplace earnings, or ad-engagement rewards. Payouts remain restricted to creators verified as adults (18+).

## Target operator flow

1. Accumulate and validate: the server calculates the payable amount from the append-only reward ledger, checks verified-adult status, verified payout country, payout destination readiness, minimum/maximum limits, currency, holds, duplicate requests, and available prefunded provider balance.
2. Prepare a batch: eligible requests are grouped by payout route/currency and shown in an admin review screen with creator, amount, destination masked by default, eligibility result, exceptions, total batch value, and a downloadable audit record.
3. Admin approval gate: an active administrator reviews the batch and explicitly approves or rejects it. Approval is recorded with actor, timestamp, batch contents/hash, and immutable audit history. No money moves before this action.
4. Automated execution: after approval, a server-side worker submits each payout to the configured provider. The Android app never calls a payout provider directly and never holds provider secrets.
5. Automated status tracking: signed provider webhooks are verified, deduplicated, and processed idempotently. A scheduled reconciliation job fetches provider status for missing, delayed, or ambiguous events.
6. Ledger finalization: only a provider-confirmed successful terminal state creates the payout debit in the immutable ledger. Submission acceptance, queued, pending, or processing is not success.
7. Exception-only operator work: invalid destinations, failed transfers, insufficient prefunding, ambiguous timeouts, reversed transfers, mismatched amounts, and webhook/reconciliation failures go to an exception queue. Safe retries reuse the original provider idempotency key; ambiguous outcomes are reconciled before any retry.

## Required payout state model

Use explicit internal states such as requested, eligible, awaiting_admin_approval, rejected_by_admin, approved, submitting, provider_pending, paid, failed, reconciliation_required, and cancelled.

The exact schema migration must preserve the existing append-only ledger, balance reservation, verified-18+ enforcement, and admin-only controls. Do not allow the client to set provider statuses or mark a payout paid.

## India UPI provider candidate

RazorpayX is a candidate for evaluation, not an approved or connected provider. Its current official documentation describes UPI VPA payouts through the Payouts API; server-to-server payout calls, mandatory IP allowlisting, and mandatory payout idempotency keys; payout status webhooks and fetch APIs; and a configurable maker-checker approval workflow.

Official references:
- https://razorpay.com/docs/api/x/payouts
- https://razorpay.com/docs/x/manage-teams/approval-workflow
- https://razorpay.com/docs/x/payouts/best-practices

Before selecting it, confirm directly with the provider that Skillect's business/account, platform-reward use case, recipient profile, UPI route, volume, and intended payout model are eligible; confirm onboarding/KYB, fees, limits, prefunding, IP allowlisting, webhook signature verification, production access, and supported status semantics. A public API document does not establish account approval or commercial eligibility.

The preferred product design is one clear Skillect approval gate followed by automated provider execution. Avoid an unintended second manual approval step at the provider level; verify the provider's API approval-workflow configuration before production. Provider-side safeguards must not create a bypass around Skillect's own approval record.

## Security and reliability requirements

- Derive payout country and route from a server-controlled, verified country record. Never trust editable profile country, device locale, IP geolocation, or client-supplied payout method/currency.
- Keep payout credentials and provider secrets in Supabase secrets / server-side secret storage only.
- Use stable provider beneficiary identifiers and securely store UPI destinations outside exposed schemas.
- Use a stable internal payout ID and provider idempotency key. Never mint a new key just because a network timeout occurred.
- Verify webhook signatures against the provider's documented algorithm, timestamp/replay protections, and secret rotation procedure. Do not accept unsigned callbacks.
- Deduplicate provider event IDs and enforce one provider transfer per approved payout request.
- Reconcile by provider transfer ID and internal reference before retrying an ambiguous request.
- Keep raw provider status, normalized internal status, failure reason, timestamps, fees, UTR/reference, and every state transition in an audit trail; redact secrets and sensitive destination data from logs.
- Use least-privilege service functions and admin JWT authorization. No moderator payout permissions.
- Never automatically retry a definitive failed transfer with a new payout identity until the original transfer is terminal and reconciled.
- Handle reversals/returns with compensating ledger entries; never rewrite historical ledger rows.
- Do not calculate rewards from client-reported analytics events. Reward issuance policy and rates must be separately defined and approved.

## International payouts

Payoneer remains paused as previously directed. Do not implement or call Payoneer APIs as part of the India UPI automation work. When resumed, international payouts must use a separate verified-country route, Payoneer recipient onboarding, account activation checks, asynchronous transfer reconciliation, and the same Skillect admin approval gate.

## Current implementation gap

The current Stage B follow-up branch is manual only:
- India requests are tagged india_manual_upi.
- The admin queue exposes the UPI VPA to active administrators.
- The administrator sends the transfer outside Skillect and records the payment reference manually.
- No provider payout API, transfer worker, signed provider webhook, automated reconciliation, or admin-approved batch execution exists.

Do not represent the current implementation as automated. This plan is a design record only; it does not enable payments or change production.

## Delivery phases

1. Confirm the India payout provider and account eligibility.
2. Design and review the payout batch, approval audit, provider transfer, webhook inbox, and reconciliation schema.
3. Implement server-side provider adapter, beneficiary onboarding/validation, idempotent transfer worker, signed webhook handler, and reconciliation job in a feature branch.
4. Implement admin batch review/approval and exception queue in Android/admin UI.
5. Validate in provider sandbox and controlled live pilot, including duplicate delivery, timeout, insufficient balance, failed VPA, delayed status, reversal, and replay scenarios.
6. Enable production only after explicit owner approval, provider approval, migration review, and live operational sign-off.

No production migration, deployment, provider call, or transfer is authorized by this document.