# Skillect Locker — manual bank funding workflow

## Immutable owner control

Skillect will never transact money from the owner's personal bank account. No bank-account connection, bank credential, open-banking payment-initiation API, UPI collect flow, e-mandate, standing instruction, or automatic bank debit is permitted. Do not add any feature that can initiate or confirm a transfer from the owner's bank.

The owner manually sends funds from their bank using their own bank app/site. The Locker only prepares instructions and records what the owner says they sent. A manual confirmation in Skillect is not a bank transfer.

## End-to-end flow

1. **Record AdMob receipt.** AdMob pays the individual payee to the owner's existing bank account. The Locker records the receipt for accounting; it does not receive or move the money.
2. **Calculate obligations.** The server calculates eligible creator liabilities from the reward ledger and separates them by payout provider, country, and settlement currency.
3. **Prepare funding request.** The Locker shows the owner how much is needed in each provider funding account, the currency, approved provider beneficiary/funding instructions, outstanding creator obligations, and the last reconciled provider balance.
4. **Owner manually funds providers.** The owner opens their bank app and manually transfers the required amount to the provider's approved prefunding/virtual account. This action happens entirely outside Skillect. The Locker cannot initiate it.
5. **Record and reconcile funding.** The owner can record a transfer reference and amount after making the transfer. The record remains awaiting_provider_confirmation until provider balance/transaction data independently confirms receipt. Never treat a screenshot or owner-entered note alone as confirmed provider funds.
6. **Prepare payout batches.** The existing batch workflow allocates eligible creator liabilities, applies country/currency routing, checks destinations, and applies automatic-approval limits or holds exceptions for admin review.
7. **Disburse from provider prefunded balance.** Once provider funds are confirmed and the provider account is approved, server-side Decentro/Payoneer APIs may automatically send approved creator payouts from the provider's already-funded balance. These APIs must not be configured to debit the owner's personal bank account.
8. **Reconcile every payout.** Provider status polling/callbacks, stable references, idempotency, and immutable ledger entries determine whether a creator was actually paid. API acceptance is not settlement.
9. **Owner withdrawal.** The Locker may calculate the owner's available personal earnings and show a withdrawal record, but any transfer to the owner's bank is initiated manually by the owner outside Skillect.

## Example

If the owner receives ₹50,000 from AdMob and the verified creator liabilities are ₹20,000:

- Decentro funding needed: ₹12,000 (example India share).
- Payoneer funding needed: ₹8,000 equivalent (example international share, converted/settled in the provider's supported currency).
- The Locker displays these amounts and keeps them separate by provider and currency.
- The owner manually funds Decentro and Payoneer. Skillect does not debit the bank.
- After the provider confirms the prefunding, payout automation can distribute from the provider balances.
- The remaining ₹30,000 is not automatically transferred anywhere. It remains in the owner's bank, subject to the owner's accounting, tax, and other obligations.

The example is illustrative; actual FX, fees, currency, limits, minimums, and provider funding instructions must come from the approved provider accounts.

## Required safety states

- funding_needed: provider balance is insufficient or not confirmed.
- owner_transfer_recorded: owner entered a manual transfer record; funds are not yet treated as available.
- provider_funds_confirmed: provider balance/transaction evidence confirms the prefunding.
- payout_batch_prepared: creator instructions are ready but not submitted.
- awaiting_admin_approval: batch requires explicit review.
- approved: payout batch approved under the configured policy; not yet proof of payment.
- provider_pending: provider accepted/processing the payout; creator is not yet marked paid.
- settled: provider reports a verified terminal success and ledger settlement is recorded.
- reconciliation_required: status is ambiguous or provider evidence conflicts.

A provider balance must be tracked separately per provider and currency. Do not add INR and foreign-currency balances into one spendable total without a dated FX conversion record. Never count creator liabilities as the owner's available earnings.

## Implementation boundaries

- Supabase/PostgreSQL is the private ledger and workflow engine only. It never stores money.
- No bank credentials, UPI PINs, OTPs, or bank login tokens are collected.
- No bank payment initiation API or automated bank transfer integration is implemented or allowed.
- Decentro and Payoneer are separate prefunded provider accounts; the Locker coordinates them but does not pool custody.
- Provider funding eligibility and prefunding instructions must be confirmed in writing for Skillect's actual individual/unregistered setup before activation.
- Do not activate a provider route that automatically pulls money from the owner's bank.
- No production migration, deployment, cron activation, payout enablement, or real-money transfer is authorized by this document.

## Provider-balance execution gate (source-only)

A new private provider-balance table stores the latest provider-reported available balance separately by provider and currency. The service-only balance RPC rejects stale observations, future-dated observations, negative balances, and malformed evidence references. The service-only readiness RPC compares a fresh balance with the total approved/submitting/processing batches for that exact provider and currency. The payout automation worker now requires a positive readiness result before it calls either provider executor. Missing rows, stale balances, or insufficient balances block that provider's execution.

The balance writer is only a trusted server-side integration point. It must be called only after the provider's authenticated balance API response has been verified; an owner-entered transfer reference, screenshot, or manual confirmation must never be used to populate provider-available balance. The current branch does not yet include a verified Decentro/Payoneer balance-sync adapter or a user-facing funding dashboard. Therefore the new gate will remain closed until those adapters are implemented and provider responses are authenticated. No payout execution should be enabled before that work and provider onboarding are complete.
