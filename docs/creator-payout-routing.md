# Creator payout routing

## Non-negotiable treasury funding rule — owner instruction, 21 December 2026

**Skillect must never initiate, schedule, authorize, or automate a debit, transfer, mandate, or payment from the owner's personal bank account.** There must be no bank-login integration, open-banking payment initiation, UPI collect request, e-mandate, standing instruction, or bank-transfer API connected to the owner's account.

The owner personally initiates every transfer from their bank to the approved Decentro and Payoneer funding accounts using their own bank app/site. Skillect may calculate and display the required funding amounts, show provider-specific transfer instructions/reference details supplied by the provider, and record a funding confirmation after the owner confirms the transfer. It must never press the bank's send/confirm button or initiate that transfer through an API.

After funds have actually arrived in the provider's approved prefunded balance, the existing server-side payout automation may submit approved creator payouts from that provider balance, subject to provider terms, account approval, configured limits, and reconciliation. This is a separate provider-to-creator disbursement—not a debit from the owner's personal bank account. If the provider's product would pull funds directly from the owner's bank for an individual payout, that route must remain disabled and must not be used.

The locker is an accounting/orchestration dashboard, not a bank, wallet, or custodian. A recorded funding confirmation is an audit record, not proof of settlement unless independently reconciled against provider balance/transaction data. No payout execution may be enabled until the provider confirms that the funding arrangement is prefunded and does not automatically debit the owner's bank.


## Owner-approved policy — 21 December 2026

Payout routing is determined only by a server-controlled, verified country-of-residence record:

- **India:** UPI, INR only.
- **Outside India:** Payoneer Mass Payouts, using only the country/currency/payment corridors enabled for Skillect's approved Payoneer program.

Creators cannot choose or override a payout route, currency, or provider. Editable profile country, device locale, IP address, and phone prefix are not financial verification.

## Shared operating flow

1. The server calculates eligible amounts from the append-only reward ledger and verifies age, country, available balance, destination readiness, and account standing.
2. The server prepares batches by route and settlement currency.
3. The scheduled payout worker automatically approves routine batches only when an active-admin policy is enabled, configured per-item/per-batch/item-count limits are satisfied, and every creator, destination, corridor, and total is revalidated. Anything outside policy remains held for review. An active Skillect administrator can still manually approve an eligible held batch.
4. The server submits approved items to the provider. The Android client never holds provider secrets or executes transfers.
5. Provider status queries are reconciled against stable client references. Webhook events may be used only after the account-specific authentication contract is confirmed and implemented.
6. Only a provider-confirmed terminal success creates the payout debit in the immutable creator ledger. Queued or accepted requests are not considered paid.
7. Exceptions are held for review. Ambiguous outcomes are reconciled before retry; retries reuse the original client reference.

No manual per-creator transfers are part of the intended workflow.

## India — UPI

India creators are routed to UPI in INR only. A UPI ID is a destination identifier, not an outbound payout API or authorization to debit funds. The owner approved **Decentro** as the non-Razorpay UPI payout provider on 21 December 2026. This approval selects the provider for implementation; it does not establish that Skillect has been accepted as a Decentro merchant or that production credentials are available.

Decentro documents direct UPI payouts, JSON bulk payouts, transaction-status callbacks, account-balance callbacks, and status lookup. Its documented direct-payout request requires Decentro-issued `client_id` and `client_secret`, a Decentro `consumer_urn`, a unique alphanumeric reference, a purpose message, INR amount, UPI transfer type, recipient UPI ID, and payee name. Decentro states that its payouts are for Indian business entities and that its virtual payout account must be funded from a whitelisted account. Skillect must confirm merchant approval, account funding arrangements, limits, fees, webhook authentication, and production API access with Decentro before live execution. No creator bank account number, IFSC, bank login, UPI PIN, or OTP is required by Skillect for a UPI-ID payout.

**Current state: execution adapter and polling reconciliation are implemented in source, but payouts remain disabled.** Skillect must still complete Decentro merchant onboarding, obtain the assigned consumer URN and credentials, confirm its approved funding/whitelisted source account, and verify the staging request/response and status-polling contract before any live activation. The public docs describe callbacks, but their account-specific authentication contract must be confirmed before enabling callback ingestion; scheduled status polling is implemented as the current fallback, subject to Decentro account terms. Production additionally requires an explicit production enable flag. Never treat an API-level acceptance as transaction success.

Never request or store a UPI PIN, OTP, bank login, bank account number, IFSC, or banking documents.

### Creator UPI destination setup implementation

- Added `supabase/functions/save-upi-payout-destination/index.ts` as an authenticated creator endpoint.
- It validates the signed-in creator, onboarded profile, adult monetization verification, verified India payout country, account restrictions, UPI ID format, and payee name before saving to the private `creator_upi_payout_destinations` table.
- It uses the Supabase server-side admin-key helper. Creators do not need Decentro accounts and never receive provider credentials.
- JWT verification is explicitly enabled for this function.
- Because the `private` schema is not assumed to be exposed through PostgREST, the Edge Function writes through `public.save_creator_upi_payout_destination`, a narrowly scoped `SECURITY DEFINER` RPC executable only by `service_role`; it writes to the private table and validates the VPA/name again in SQL.
- This endpoint only saves or updates a destination. It does not create payout obligations, submit transfers, or enable payout intake.

## Worldwide excluding India — Payoneer

International creators are routed to Payoneer Mass Payouts only. Payoneer program approval, API access, supported country/currency/method matrix, funding, and credentials must be confirmed for Skillect's platform-reward use case. Owning an ordinary Payoneer account does not establish Mass Payout API eligibility.

The server-generated `payee_id` is stable and is used for Payoneer-hosted onboarding. Recipients must be Active before payment. Every payout instruction uses a unique stable `client_reference_id`; submissions are asynchronous and must be reconciled through the status API or the webhook contract enabled for Skillect's program.

**Current state: onboarding function scaffold committed; live API use is blocked until the approved program ID, API token, production/sandbox base URL, and exact provider response/webhook contract are configured and verified.** Secrets belong only in Supabase Edge Function Secrets, never in Android, GitHub, or chat. The function is fail-closed when configuration is missing.

## Trusted eligibility and security

- Creator payouts are restricted to adults aged 18+ with trusted monetization verification.
- Payout country must be stored in the service-role-only `creator_payout_country_verifications` record.
- The server, not the client, selects the route and currency.
- A verified country change requires re-verification and must not reroute an in-flight obligation.
- Provider credentials are server-side only.
- Batch approval is a single explicit Skillect admin action. No transfer occurs before approval.
- Stable client references, unique constraints, event deduplication, reconciliation, and append-only ledger debits prevent duplicate payment and false settlement.
- Provider webhooks must not update payout state until their exact program-specific signature/authentication contract is implemented and verified. The current Decentro source path uses status polling only.

## Repository implementation status

- Legacy UPI payout request and manual transition RPCs remain revoked; Android payout actions remain fail-closed.
- Added private server-only records for Payoneer payee mappings, payout obligations, batch headers/items, and provider event deduplication.
- Added `supabase/functions/payoneer-onboarding/index.ts` to authenticate the creator, enforce verified non-India country and adult eligibility, generate a stable Skillect `payee_id`, and request a Payoneer-hosted registration link.
- Added `payoneer-payee-status-sync` to poll the provider's payee status API. Only payees reported Active can enter a payout batch; unknown states remain pending review.
- Added `payoneer-payout-executor` for the documented Mass Payout API and `payoneer-payout-reconciler` for per-reference status polling. Both are source-only, disabled by default, and not deployed.
- Added source-only `prepare_creator_payout_batches()` and `approve_creator_payout_batch(uuid)` RPCs. Preparation allocates unallocated platform-reward ledger entries once. Added `auto_approve_creator_payout_batches()`, a service-role-only worker RPC that approves only batches passing explicit per-item, per-batch, item-count, eligibility, destination, corridor, and totals checks; all other batches are held and logged. Neither approval path submits a payment.
- Batch preparation handles only 5 creator/currency candidates per scheduled run, selects whole ledger credits that fit the provider's per-transfer ceiling, skips previously allocated credits, and applies a cooldown to candidates whose remaining credits cannot safely form a payout. This prevents one ineligible or unallocatable creator from starving later creators.
- Added `supabase/functions/payout-automation-worker/index.ts` to run preparation, automatic approval, and—only when explicitly enabled—invoke the Decentro status reconciler and executor. It is protected by `PAYOUT_AUTOMATION_CRON_SECRET`; the provider functions also require `DECENTRO_PAYOUT_EXECUTOR_SECRET`. It uses server-side Supabase credentials only. Schedule it with Supabase Cron after deployment; the function is not deployed or scheduled yet.
- Automatic approval is fail-closed by default. An active admin must explicitly enable it and configure all three positive limits through `update_creator_payout_auto_approval_config(...)`. The Android admin moderation hub exposes these controls and exception review.
- Added a private provider/country/currency corridor allowlist. All corridors start disabled; they must be explicitly enabled only after Skillect's provider onboarding, limits, currency support, and funding arrangements are confirmed.
- The Android admin batch review and policy controls are connected in source. The Decentro submit adapter, atomic batch claim, provider status polling queue, and provider-confirmed ledger settlement RPC are also committed in source. They are not deployed.
- Decentro has been selected as the India UPI provider. The source-only `decentro-payout-executor` calls the documented V3 UPI initiate endpoint using Skillect's server-side `client_id`, `client_secret`, and assigned `consumer_urn`; it claims one approved batch atomically, uses stable alphanumeric references, and never retries an ambiguous submission. Preparation limits each route/currency batch to 5 items so the scheduled Edge Function can finish a bounded sequential submission run.
- The source-only `decentro-payout-reconciler` polls the V3 transaction-status endpoint by Decentro transaction ID or the original client reference. Polling is rate-limited per item and does not re-initiate transfers.
- The source-only Payoneer executor submits up to 10 approved payee instructions in one Mass Payout API request with stable client references. The provider API acknowledgement moves items only to pending; it does not mark creators paid.
- The Payoneer reconciler polls each item by client reference. Pending and Pending Payee remain pending. Transferred also remains pending because Payoneer's published status guide warns that a bank payout can still fail after the Transferred state. Cancelled is recorded as failed and held for admin exception handling. No Payoneer payout is marked paid by this polling path.
- `record_decentro_payout_result(...)` creates the immutable creator-ledger debit and marks an obligation paid only for transaction status `SUCCESS`. `PENDING`, `UNKNOWN`, transport errors, and mismatched responses do not mark a creator paid. `FAILURE` is held for reconciliation; it does not trigger an automatic retry.
- Both functions require `DECENTRO_PAYOUTS_ENABLED=true`, a server-only executor secret, the provider credentials, consumer URN, and an explicit `DECENTRO_ENVIRONMENT`. The scheduled payout worker invokes Decentro reconciliation/execution in parallel, and refreshes Payoneer payee/payout status before submitting a new Payoneer batch. One cron schedule drives the source pipeline. Production additionally requires `DECENTRO_PRODUCTION_PAYOUTS_ENABLED=true`. No values have been configured and neither function is deployed.
- The executor is capped at 5 items per batch and the documented UPI amount range of INR 1 to INR 100,000 per transaction. Larger or malformed batches are blocked before provider submission.
- Decentro's exact callback authentication/signature contract is not established by the public reference pages reviewed; webhook processing is intentionally not implemented. Status polling is the current fallback reconciliation mechanism. UPI execution remains disabled.
- The migration and function are source-only on the feature branch. They have not been applied to production or deployed.

## Provider documentation

- [Payoneer payee onboarding](https://www.payoneer.com/developers-docs/mass-payout/mass-payee-onboarding/)
- [Payoneer submit mass payout](https://www.payoneer.com/developers-docs/mass-payout/mass-submit-payout/)
- [Decentro Direct Payouts](https://docs.decentro.tech/docs/payments-direct-payouts)
- [Decentro Initiate Payout API](https://docs.decentro.tech/reference/payments_api-initiate-payout-v3)
- [Decentro Bulk Payouts JSON](https://docs.decentro.tech/docs/batch-payouts-json)
- [Decentro Payout FAQs](https://docs.decentro.tech/docs/payments-payouts-faqs)
- [NPCI UPI FAQs](https://www.npci.org.in/what-we-do/upi/faqs)
