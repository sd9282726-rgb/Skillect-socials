## Owner-approved route scope — 2026-12-21

Payoneer is resumed for creators whose trusted, verified country of residence is outside India. India creators use UPI only; Payoneer must reject India-routed payouts. Coverage is limited to the country/currency/method corridors explicitly enabled for Skillect's approved Mass Payout program.

The intended workflow is approximately 90% automated: automatic eligibility and batch preparation, one Skillect admin approval, then server-side execution and reconciliation. No manual per-creator transfers. Owning a Payoneer account does not prove Mass Payout API access or approval for Skillect's platform-reward use case.

## Implemented on the Stage B feature branch

- Added `supabase/migrations/20261221210000_regional_payout_execution_foundation.sql` with private server-only Payoneer payee mappings, region-bound payout obligations, batch headers/items, stable unique client references, and a provider event inbox with deduplication keys.
- Added `supabase/functions/payoneer-onboarding/index.ts`. It authenticates the creator, requires trusted adult monetization verification and a verified non-India payout country, creates a stable Skillect `payee_id`, requests the Payoneer-hosted registration link, and prevents silent country changes or downgrading active/disabled payee mappings.
- The function is fail-closed when Payoneer configuration is absent and restricts API base URLs to official HTTPS Payoneer production or sandbox hosts.

## Not yet implemented or activated

- Payoneer Mass Payout program approval, production program ID, API token, and account-specific supported country/currency/method matrix.
- Payoneer payee active-status sync, admin batch preparation and approval UI/RPC, mass payout submission, program-specific authenticated webhook handler, and scheduled status reconciliation.
- India UPI execution. The legacy UPI request and manual transition RPCs remain revoked; Android payout actions remain fail-closed because no approved automated UPI execution route is authorized.
- Verified payout-country onboarding workflow.

## Required owner-side configuration

After Payoneer approves Skillect's Mass Payout program and issues credentials, configure these only in Supabase Edge Function Secrets:

- `PAYONEER_PROGRAM_ID`
- `PAYONEER_API_TOKEN`
- `PAYONEER_API_BASE_URL` (official HTTPS production or sandbox API host)

Do not paste credentials into ChatGPT, GitHub, Android, or source code. The registration-link function has not been deployed or exercised against the user's Payoneer account. The migration has not been applied to production.

Official references:
- [Payoneer payee onboarding](https://www.payoneer.com/developers-docs/mass-payout/mass-payee-onboarding/)
- [Payoneer submit mass payout](https://www.payoneer.com/developers-docs/mass-payout/mass-submit-payout/)
