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
3. Prepare batches by route and currency and calculate a canonical content hash.
4. A scheduled service-role worker automatically approves batches only when an active-admin policy is enabled, configured per-item/per-batch/item-count limits are met, and every creator, destination, corridor, and batch total is revalidated. Log each decision. Anything outside policy is held for admin review. No money moves merely because a batch is approved.
5. Submit approved instructions server-to-server using stable unique client references.
6. Track asynchronous provider results using the exact status API/webhook contract approved for the account.
7. Debit the immutable creator ledger only after a provider-confirmed terminal success.
8. Reconcile timeouts and ambiguous results before retrying. Reuse the original client reference; never create a second payment identity for the same obligation.

## India — UPI

UPI VPA is a destination identifier, not an outbound transfer API. The legacy India UPI request and manual status-transition RPCs remain revoked, and the Android payout UI remains fail-closed. No automated UPI execution rail has been approved. Under the owner's constraints, do not add bank integration, UPI intent/deep links, manual transfers, Razorpay, or a payout aggregator as a substitute.

**India UPI is not operational and must remain disabled** until a compliant automated UPI execution route is explicitly approved and implemented. Do not collect UPI PINs, OTPs, bank logins, bank account numbers, IFSC, or banking documents.

## Worldwide excluding India — Payoneer

Payoneer Mass Payouts is resumed for non-India creators. A regular Payoneer account does not prove Skillect has access to the Mass Payout program. Payoneer must approve the platform-reward use case, issue program/API access, and confirm the supported country/currency/method matrix.

Payoneer documents a hosted payee registration-link flow using a unique platform-generated `payee_id`; recipients must be Active before payout. The mass payout API accepts batches of up to 500 payout instructions, but submissions are asynchronous and require sufficient prefunding and status reconciliation. These limits and features remain subject to Skillect's actual approved program.

Repository work now includes:
- Private server-only payee mappings with a stable Skillect-generated payee ID.
- Private payout obligation, batch, batch-item, provider-event, and automatic-approval audit/config tables with route/country/currency checks and unique client references.
- A service-role-only automatic approval RPC with explicit safety caps and a fail-closed default. An active admin must configure positive per-item, per-batch, and batch-item-count limits and enable the policy before routine batches can auto-approve.
- A scheduled-worker Edge Function that calls batch preparation and automatic approval; it requires a private `PAYOUT_AUTOMATION_CRON_SECRET` and server-side Supabase credentials. The worker does not submit payments.
- A service-only worker path for batch preparation, while the authenticated admin path remains available.
- A server-side `payoneer-onboarding` Edge Function that authenticates the creator, requires verified adult eligibility and verified non-India country, creates a Payoneer registration link, and refuses country-mapping changes or disabled/active mappings.

Still blocked / not implemented:
- Payoneer program approval, program ID, API token, and confirmed account-specific coverage.
- Payoneer active-payee status synchronization, admin batch review and automatic-approval policy UI, mass payout submission, exact signed webhook contract, and scheduled reconciliation.
- Deploying/scheduling the worker and setting its cron secret after migration review. Supabase Cron can invoke the Edge Function on a recurring schedule; no cron job or secret has been configured.
- India UPI execution.
- Verified payout-country onboarding workflow and production activation.

Required Payoneer Edge Function Secrets (never put these in Android, GitHub, or chat): `PAYONEER_PROGRAM_ID`, `PAYONEER_API_TOKEN`, and `PAYONEER_API_BASE_URL`. The base URL must be the official HTTPS Payoneer production or sandbox API host. Supabase runtime secrets are supplied by the platform.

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

The migrations and Edge Function are committed to `feature/stage-b-upi-admob-completion` only. They have not been applied to production or deployed. Automatic approval is disabled by default until an active admin configures its limits and enables it. No cron job or secret has been configured. No provider transfer has been submitted. No tests or builds were run.

## Scheduled worker setup (after explicit deployment approval)

1. Deploy `payout-automation-worker` with `PAYOUT_AUTOMATION_CRON_SECRET` set as an Edge Function secret.
2. Enable Supabase Cron and `pg_net` only after checking the project's current extension state.
3. Store the project URL, publishable key, and cron secret in Supabase Vault; never place the cron secret or service-role key in source control or the Android app.
4. Schedule a recurring HTTP POST to `/functions/v1/payout-automation-worker`, sending the publishable key in `apikey` and the Vault secret in `x-payout-cron-secret`.
5. Monitor `cron.job_run_details`, Edge Function logs, and `private.creator_payout_auto_approval_events`.

The worker prepares batches and records automatic approval decisions only. It does not contact Decentro or Payoneer. Provider execution must be implemented and separately enabled before money can move.

## Official references

- [Payoneer payee onboarding](https://www.payoneer.com/developers-docs/mass-payout/mass-payee-onboarding/)
- [Payoneer submit mass payout](https://www.payoneer.com/developers-docs/mass-payout/mass-submit-payout/)
- [NPCI UPI FAQs](https://www.npci.org.in/what-we-do/upi/faqs)
