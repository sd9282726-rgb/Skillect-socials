# Creator payout automation plan

## Approved payout policy

- **India:** UPI in INR only.
- **All creators outside India:** Payoneer Mass Payouts only, limited to the country, currency, and payout methods enabled for Skillect's approved Payoneer program.
- Route is derived from a trusted, server-verified country record. Client-selected country, provider, or currency is never trusted.
- Both routes target approximately 90% automation: scheduled eligibility and batch preparation, policy-based automatic approval for routine batches, exception-only admin review, automated execution, and reconciliation.
- No manual per-creator transfers, UPI intent links, Razorpay, payout aggregators, or bank-account integrations are authorized.

## Shared payout lifecycle

1. Calculate payable balances from the append-only platform-reward ledger; do not use ad impressions, clicks, or client-reported analytics as reward evidence.
2. Verify adult monetization eligibility, trusted payout country, account standing, available balance, destination readiness, limits, and duplicate obligations.
3. Prepare batches by route and currency, freeze their item membership and totals, and assign unique stable alphanumeric client references.
4. A scheduled service-role worker automatically approves batches only when an active-admin policy is enabled, configured per-item/per-batch/item-count limits are met, and every creator, destination, corridor, and batch total is revalidated. Log each decision. Anything outside policy is held for admin review. No money moves merely because a batch is approved.
5. Submit approved instructions server-to-server using stable unique client references.
6. Track asynchronous provider results using the exact status API/webhook contract approved for the account.
7. Debit the immutable creator ledger only after a provider-confirmed terminal success.
8. Reconcile timeouts and ambiguous results before retrying. Reuse the original client reference; never create a second payment identity for the same obligation.

## India — UPI

UPI VPA is a destination identifier, not an outbound transfer API. The legacy India UPI request and manual status-transition RPCs remain revoked, and the Android payout UI remains fail-closed. Decentro is the selected automated UPI execution provider. Its source-only executor and status reconciler are implemented, but no live provider configuration or execution is enabled. Under the owner's constraints, do not add bank integration, UPI intent/deep links, manual transfers, Razorpay, or a payout aggregator as a substitute.

**India UPI is not operational and must remain disabled** until Skillect's Decentro merchant onboarding, assigned consumer URN, credentials, whitelisted funding source, staging verification, and explicit production authorization are complete. The source executor requires DECENTRO_PAYOUTS_ENABLED=true; production also requires DECENTRO_PRODUCTION_PAYOUTS_ENABLED=true. Do not collect UPI PINs, OTPs, bank logins, bank account numbers, IFSC, or banking documents.

## Worldwide excluding India — Payoneer

Payoneer Mass Payouts is resumed for non-India creators. A regular Payoneer account does not prove Skillect has access to the Mass Payout program. Payoneer must approve the platform-reward use case, issue program/API access, and confirm the supported country/currency/method matrix.

Payoneer documents a hosted payee registration-link flow using a unique platform-generated `payee_id`; recipients must be Active before payout. The mass payout API accepts batches of up to 500 payout instructions, but submissions are asynchronous and require sufficient prefunding and status reconciliation. These limits and features remain subject to Skillect's actual approved program.

Repository work now includes:
- Private server-only payee mappings with a stable Skillect-generated payee ID.
- Private payout obligation, batch, batch-item, provider-event, and automatic-approval audit/config tables with route/country/currency checks and unique client references.
- A service-role-only automatic approval RPC with explicit safety caps and a fail-closed default. An active admin must configure positive per-item, per-batch, and batch-item-count limits and enable the policy before routine batches can auto-approve.
- A scheduled-worker Edge Function that calls batch preparation and automatic approval, then invokes Decentro reconciliation and execution only when the separate provider enable flags and server-side credentials are configured. It requires a private `PAYOUT_AUTOMATION_CRON_SECRET` plus `DECENTRO_PAYOUT_EXECUTOR_SECRET` for provider functions.
- A service-only worker path for batch preparation, while the authenticated admin path remains available.
- A server-side `payoneer-onboarding` Edge Function that authenticates the creator, requires verified adult eligibility and verified non-India country, creates a Payoneer registration link, and refuses country-mapping changes or disabled/active mappings.

Implemented in source, still blocked from activation:
- Payoneer payee status synchronization through the provider status API; only Active payees are eligible.
- Payoneer Mass Payout submission for approved batches and per-client-reference status polling.

Still blocked / not implemented:
- Payoneer program approval, program ID, API token, funding/prefunding, and confirmed country/currency/method coverage.
- Account-specific authenticated payout webhook handling and terminal settlement ledger posting. Pending and Pending Payee remain pending; Transferred also remains pending because the provider documents that a bank delivery can still fail after that status. Cancelled is recorded as failed and held; no automatic retry.
- Deploying/scheduling the worker and setting its cron secret after migration review. Supabase Cron can invoke the Edge Function on a recurring schedule; no cron job or secret has been configured.
- Decentro merchant onboarding, consumer URN, client credentials, approved funding/whitelisted account, staging verification, and production authorization.
- Deploying the Decentro executor/reconciler and setting the server-only secrets after explicit deployment approval.
- Decentro callback authentication remains unimplemented pending written provider confirmation; current source uses status polling.
- Verified payout-country onboarding workflow and production activation.

Required Payoneer Edge Function Secrets (never put these in Android, GitHub, or chat): `PAYONEER_PROGRAM_ID`, `PAYONEER_API_TOKEN`, `PAYONEER_API_BASE_URL`, `PAYONEER_PAYOUT_EXECUTOR_SECRET`, and `PAYONEER_PAYOUTS_ENABLED`. Production additionally requires `PAYONEER_PRODUCTION_PAYOUTS_ENABLED=true`. The base URL must be the official HTTPS Payoneer production or sandbox API host. Supabase runtime secrets are supplied by the platform.

## Security and operational controls

- Adult payout eligibility is 18+ and requires a trusted server-side verification record.
- Country verification is service-role-only. Re-verification is required for a country change; in-flight obligations retain their original route.
- Keep all provider tokens server-side and redact provider responses from client-visible errors and logs.
- Verify webhook authentication against the exact program-specific contract before processing any provider event.
- Enforce unique client references and provider event IDs; handle duplicate delivery idempotently.
- Treat accepted/submitted/pending as non-terminal. Only confirmed paid/settled results create ledger debits.
- Keep failed, returned, reversed, ambiguous, and mismatched payments in an exception/reconciliation queue.
- Never enable payouts because a function or migration exists. Production activation requires program/provider approval, migration review, sandbox verification, and explicit owner approval.

## Deployment status

The migrations, Decentro executor/reconciler Edge Functions, payout automation worker, repository/API wiring, and Android admin controls are committed to `feature/stage-b-upi-admob-completion` only. They have not been applied to Supabase or deployed. Automatic approval remains disabled by default until an active admin configures its limits and enables it. Decentro execution requires explicit environment flags and server-side credentials; none are configured. No cron job or provider secret has been configured. No provider transfer has been submitted. No tests or builds were run.

## Scheduled worker setup (after explicit deployment approval)

1. Deploy `payout-automation-worker` with `PAYOUT_AUTOMATION_CRON_SECRET` set as an Edge Function secret.
2. Enable Supabase Cron and `pg_net` only after checking the project's current extension state.
3. Store the project URL, publishable key, and cron secret in Supabase Vault; never place the cron secret or service-role key in source control or the Android app.
4. Schedule a recurring HTTP POST to `/functions/v1/payout-automation-worker`, sending the publishable key in `apikey` and the Vault secret in `x-payout-cron-secret`.
5. Monitor `cron.job_run_details`, Edge Function logs, and `private.creator_payout_auto_approval_events`.

The payout automation worker prepares batches and records automatic approval decisions, then invokes Decentro and Payoneer status/reconciliation/execution functions only when each provider's separate enable flags and server-side credentials are configured. For Payoneer, the worker also polls payee status before future runs can submit to payees that become Active. One scheduled worker invocation now drives the source pipeline. Nothing has been deployed or scheduled.

## Official references

- [Payoneer payee onboarding](https://www.payoneer.com/developers-docs/mass-payout/mass-payee-onboarding/)
- [Payoneer submit mass payout](https://www.payoneer.com/developers-docs/mass-payout/mass-submit-payout/)
- [NPCI UPI FAQs](https://www.npci.org.in/what-we-do/upi/faqs)

## Decentro V3 source implementation

- supabase/functions/decentro-payout-executor/index.ts submits UPI instructions through the documented V3 initiate endpoint using Skillect's client_id, client_secret, and assigned consumer_urn. It uses the approved UPI VPA and payee name only; it does not request a creator Decentro account, bank account number, IFSC, PIN, or OTP.
- supabase/functions/decentro-payout-reconciler/index.ts checks status through the documented V3 get-status endpoint. It polls by decentro_txn_id when available, otherwise by the original alphanumeric reference_id. Polls are rate-limited to one attempt per item every two minutes.
- claim_next_decentro_payout_batch() atomically claims one approved India INR batch, locks its items, and revalidates creator eligibility, UPI destination, verified India country, active account, enabled Decentro corridor, batch totals, and amount limits before returning instructions to the service-only function.
- record_decentro_payout_result(...) records provider status. Only transaction status SUCCESS writes the immutable payout debit and marks the obligation paid. PENDING and UNKNOWN remain unsettled; FAILURE is held for reconciliation and is never automatically retried.
- Preparation limits each route/currency batch to 10 items, and the executor is limited to 10 items per run and INR 1–100,000 per UPI instruction. It uses stable alphanumeric references and never creates a new reference after an ambiguous request.
- Required Edge Function Secrets: DECENTRO_CLIENT_ID, DECENTRO_CLIENT_SECRET, DECENTRO_CONSUMER_URN, DECENTRO_PAYOUT_EXECUTOR_SECRET, DECENTRO_ENVIRONMENT (staging or production), DECENTRO_PAYOUTS_ENABLED (true only when intentionally activated). Production also requires DECENTRO_PRODUCTION_PAYOUTS_ENABLED=true. No secret values belong in GitHub, Android, or chat.
- The public Decentro API reference documents transaction-status callbacks but the exact account-specific callback authentication/signature contract has not been confirmed. Callback ingestion is intentionally not implemented; scheduled status polling is the current reconciliation path.
- Decentro's V3 reference distinguishes api_status from transaction_status; only the latter controls settlement. See https://docs.decentro.tech/reference/payments_api-initiate-payout-v3, https://docs.decentro.tech/reference/payments_api-get-transaction-status-v3, and https://docs.decentro.tech/reference/payments_api-payouts-v3.\n## Payoneer Mass Payout source implementation\n\n- payoneer-payee-status-sync polls the program's payee status endpoint. Only provider status Active maps to the private active state; unknown values stay pending_review.\n- payoneer-payout-executor claims one approved international batch and submits a Payments array to POST /v4/programs/{program_id}/masspayouts. Each instruction uses the stored payee_id, stable client_reference_id, currency, amount, and a short description. The API acknowledgement is recorded as pending, never paid.\n- payoneer-payout-reconciler polls GET /v4/programs/{program_id}/payouts/{client_reference_id}/status. Pending and Pending Payee remain pending. Transferred also remains pending because Payoneer's published status guide warns that a bank payout can still fail after this state. Cancelled becomes failed and is held for review.\n- Currency minor-unit precision is read from the enabled country/currency corridor and must match across every country in a batch. The source path uses 10-item batches, below the provider's published 500-instruction maximum.\n- No Payoneer payout webhook is consumed yet because the exact account/program-specific authentication and terminal delivery event must be confirmed with Payoneer. No Payoneer ledger debit is written by the current status polling path; creators are not marked paid on an intermediate Transferred state.\n- Payoneer documents pre-funding the program balance before submission. Skillect must confirm its own funding workflow and program permissions before enabling this path.