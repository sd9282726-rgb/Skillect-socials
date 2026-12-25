# Payoneer integration readiness and external prerequisites

## Current verified state

- The linked Supabase project is `chohswyxsckpwyzlbzav` (Skillect, eu-west-2).
- The production Edge Function inventory contains no Payoneer payout or payee-onboarding functions.
- The production migration history contains the creator analytics migration only; the creator monetization and payout migrations on the Stage B Git branch have not been applied to production.
- The repository's current payout schema and Android UI still permit India manual UPI/INR only.
- No Payoneer program credentials, approval, supported-corridor matrix, webhook contract, or production funding setup were available during this work.

## Payoneer account and program access — owner action required

Skillect must apply to Payoneer and receive written approval for the specific Mass Payout program/API intended for its platform-reward use case. A normal Payoneer business account does not establish that the Mass Payout API is enabled.

Obtain these items directly from Payoneer's Integration team:

1. Program ID and confirmation of the exact Mass Payout API product enabled for Skillect.
2. Sandbox and production API base URLs and OAuth token URL.
3. Client ID, client secret, granted scopes, token expiry/refresh rules, and any IP allowlisting requirements.
4. Explicit approval for Skillect's platform-reward recipient use case and applicable legal/compliance obligations.
5. A country × payout currency × payout method matrix for this program, including min/max amounts, fees, settlement expectations, and restricted corridors.
6. Funding instructions, prefunding currency, balance checks, dual-approval requirements, and operational support/escalation contacts.
7. The exact webhook event catalogue and the documented authenticity mechanism (signature algorithm/headers or other authentication), retry behavior, and event identifiers.
8. Sandbox test credentials and approved test scenarios for payee activation, payout acceptance, delayed validation, cancellation, return/failure, duplicate events, and reconciliation.

Do not infer program eligibility or coverage from Payoneer's general marketing pages or the fact that it advertises broad country coverage. The account-specific program matrix is authoritative.

## Creator country verification — owner/product action required

The editable `profiles.country` field is not proof of residence and must not control money movement.

Choose and contract an acceptable country-verification source/workflow (for example, Payoneer-hosted KYC data only if Payoneer confirms it can expose the verified country and status to Skillect for this program, or a separately approved identity-verification provider). Define:

- Which source is authoritative for country of residence.
- What exact status means verified, expired, rejected, or requires review.
- How re-verification and country changes are handled.
- What evidence/reference may be stored without retaining identity documents unnecessarily.
- How country verification interacts with the existing separate 18+ monetization verification.

The server must derive payout route and currency from a verified country record and an enabled program route. Never accept country, payout method, or currency from the Android client as authorization.

## Supabase secret configuration

After Payoneer issues credentials, an authorized Supabase project Owner/Administrator must add these values in the Supabase Dashboard's Edge Function Secrets. Do not put secret values in Git, Android, SQL migrations, screenshots, or this chat.

Expected secret names (final names can be adjusted to match the approved Payoneer OAuth contract):

- `PAYONEER_ENVIRONMENT` (`sandbox` until live approval)
- `PAYONEER_API_BASE_URL`
- `PAYONEER_OAUTH_BASE_URL`
- `PAYONEER_PROGRAM_ID`
- `PAYONEER_CLIENT_ID`
- `PAYONEER_CLIENT_SECRET`
- `PAYONEER_SCOPE`
- `PAYONEER_WEBHOOK_SECRET` only if Payoneer documents a signing-secret mechanism for this program

Do not create a fake webhook secret or assume HMAC if Payoneer has not specified the webhook authentication contract. Until that contract is confirmed, use authenticated status polling/reconciliation rather than trusting unauthenticated callbacks.

## Secure implementation requirements

The eventual server-side implementation must:

- Keep Payoneer credentials and Supabase secret keys server-side only.
- Authenticate creator endpoints with Supabase user JWTs and derive the creator ID from the validated JWT, never the request body.
- Authenticate admin payout submission using the trusted `app_metadata.role = admin` claim and account-enforcement checks.
- Generate one stable Skillect `payee_id` per creator and use Payoneer's hosted registration link flow.
- Verify payee status with Payoneer's API; only an active payee can receive payouts.
- Use one immutable `client_reference_id` per payout instruction and reconcile by that reference before retrying ambiguous submissions.
- Validate verified country, approved currency, amount limits, 18+ verification, available ledger balance, and prefunded program balance before submission.
- Persist provider request/response identifiers and status transitions without storing access tokens or unnecessary beneficiary PII.
- Treat API acceptance, `Pending`, and `Pending Payee` as non-terminal. Do not map `Transferred` to final `paid` without the account-specific settlement semantics being confirmed.
- Verify webhook authenticity before processing callbacks; deduplicate provider events and retain an auditable event record.
- Use reconciliation polling to recover missed webhooks and resolve ambiguous outcomes. No automatic duplicate payout on timeout.
- Keep admin approval and ledger debit auditable; no payout should be sent solely because a creator requested it.

## Release gates

The Payoneer route remains disabled until all of the following are true:

1. Payoneer has approved the program and issued sandbox credentials.
2. Payoneer has confirmed the exact country/currency/method matrix and webhook security contract.
3. Country verification and 18+ verification are implemented and independently enforced server-side.
4. The reviewed database migration and Edge Functions are deployed to a non-production environment first.
5. Sandbox lifecycle and failure scenarios have been verified.
6. Production credentials and prefunding are configured by an authorized owner.
7. A separately approved production rollout and reconciliation runbook are complete.

No provider credentials, migrations, functions, or payment transfers are activated by this readiness document.
