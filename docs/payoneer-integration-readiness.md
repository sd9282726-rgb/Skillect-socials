## Owner-approved route scope — 2026-12-21

Payoneer is resumed for creators whose trusted, verified country of residence is outside India. India creators use UPI only; this Payoneer integration must reject India-routed payouts. Payoneer coverage is limited to the country/currency/method corridors explicitly enabled for Skillect's approved Mass Payout program; do not infer universal availability.

The intended workflow is approximately 90% automated: eligibility and batch preparation are automatic, one Skillect admin approval is required, and the server executes and reconciles approved payouts. No manual per-creator transfers. The owner has a Payoneer account, but account possession does not prove Mass Payout API access or approval for Skillect's platform-reward use case.



## Current implementation status after owner resumed Payoneer

No Payoneer payout or payee-onboarding Edge Functions are present in production, and no Payoneer credentials/program approval were available in the prior readiness review. The next implementation must be on the Stage B feature branch: create the provider-neutral international payout records and Payoneer payee/onboarding, approval, submission, event and reconciliation functions; preserve the one-admin-approval gate and idempotency. Do not activate production transfers until the owner completes Payoneer's official Mass Payout program approval and configures its issued credentials in Supabase Edge Function Secrets.

