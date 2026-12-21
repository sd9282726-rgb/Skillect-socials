import { getSupabaseAdminKey } from "../_shared/supabase-admin-key.ts";

const json = (status: number, body: Record<string, unknown>) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", "Cache-Control": "no-store" },
  });

function constantTimeEqual(left: string, right: string): boolean {
  const encoder = new TextEncoder();
  const a = encoder.encode(left);
  const b = encoder.encode(right);
  let difference = a.length ^ b.length;
  const length = Math.max(a.length, b.length);
  for (let index = 0; index < length; index++) {
    difference |= (a[index] ?? 0) ^ (b[index] ?? 0);
  }
  return difference === 0;
}

async function callInternalFunction(
  base: string,
  key: string,
  secret: string,
  functionName: string,
): Promise<{ http_status: number; body: Record<string, unknown> }> {
  const response = await fetch(base + "/functions/v1/" + functionName, {
    method: "POST",
    headers: {
      apikey: key,
      "x-decentro-executor-secret": secret,
      "Content-Type": "application/json",
    },
    body: "{}",
    signal: AbortSignal.timeout(95_000),
  });
  let body: Record<string, unknown> = {};
  try {
    const value = await response.json();
    if (value && typeof value === "object") body = value as Record<string, unknown>;
  } catch {
    body = {};
  }
  return { http_status: response.status, body };
}

async function callRpc<T>(base: string, key: string, name: string): Promise<T> {
  const response = await fetch(base + "/rest/v1/rpc/" + name, {
    method: "POST",
    headers: {
      apikey: key,
      ...(key.startsWith("sb_secret_") ? {} : { Authorization: "Bearer " + key }),
      "Content-Type": "application/json",
    },
    body: "{}",
  });
  if (!response.ok) {
    // Keep provider/account and database details out of unauthenticated responses.
    throw new Error("Payout automation RPC failed: " + response.status);
  }
  return await response.json() as T;
}

Deno.serve(async (request: Request) => {
  if (request.method !== "POST") return json(405, { error: "Method not allowed" });

  const expectedSecret = Deno.env.get("PAYOUT_AUTOMATION_CRON_SECRET");
  const suppliedSecret = request.headers.get("x-payout-cron-secret") ?? "";
  if (!expectedSecret || !suppliedSecret || !constantTimeEqual(suppliedSecret, expectedSecret)) {
    return json(401, { error: "Unauthorized" });
  }

  const base = Deno.env.get("SUPABASE_URL");
  const adminKey = getSupabaseAdminKey();
  if (!base || !adminKey) return json(503, { error: "Payout automation is not configured" });

  try {
    // Preparation and approval are database-only. Provider execution is a separate,
    // explicitly disabled-by-default server function. A single scheduled invocation
    // reconciles older items and submits one newly approved small batch in parallel.
    // IMPORTANT OWNER CONTROL: this worker must never connect to the owner's bank,
    // call a bank-transfer/payment-initiation API, create a UPI collect request, or
    // initiate a debit/mandate from the owner's bank account. Provider executors may
    // only disburse from provider balances that Skillect's owner has manually funded
    // outside this app and that the provider confirms as available. Never add bank
    // payment-initiation credentials or endpoints to this worker.
    const prepared = await callRpc<Array<Record<string, unknown>>>(
      base,
      adminKey,
      "prepare_creator_payout_batches",
    );
    const decisions = await callRpc<Array<Record<string, unknown>>>(
      base,
      adminKey,
      "auto_approve_creator_payout_batches",
    );
    // Fail closed: no provider executor is called unless fresh provider-reported
    // prefunded balances cover all approved/in-flight batches in each currency.
    // This balance gate is unrelated to the owner's bank and cannot debit it.
    const fundingReadiness = await callRpc<Array<Record<string, unknown>>>(
      base,
      adminKey,
      "get_creator_payout_provider_funding_readiness",
    );
    const decentroFundingReady = Array.isArray(fundingReadiness) &&
      fundingReadiness.filter((row) => row.provider === "decentro").every((row) => row.ready === true) &&
      fundingReadiness.some((row) => row.provider === "decentro");
    const payoneerFundingReady = Array.isArray(fundingReadiness) &&
      fundingReadiness.filter((row) => row.provider === "payoneer").every((row) => row.ready === true) &&
      fundingReadiness.some((row) => row.provider === "payoneer");

    let providerExecution: Record<string, unknown> = { enabled: false, reason: "Provider execution is disabled" };
    let providerReconciliation: Record<string, unknown> = { enabled: false, reason: "Provider execution is disabled" };
    const executorSecret = Deno.env.get("DECENTRO_PAYOUT_EXECUTOR_SECRET");
    const environment = Deno.env.get("DECENTRO_ENVIRONMENT");
    const environmentConfigured = environment === "staging" || environment === "production";
    const providerCredentialsConfigured = Boolean(
      Deno.env.get("DECENTRO_CLIENT_ID") &&
      Deno.env.get("DECENTRO_CLIENT_SECRET") &&
      Deno.env.get("DECENTRO_CONSUMER_URN")
    );
    const productionAllowed = environment !== "production" ||
      Deno.env.get("DECENTRO_PRODUCTION_PAYOUTS_ENABLED") === "true";

    if (
      Deno.env.get("DECENTRO_PAYOUTS_ENABLED") === "true" &&
      decentroFundingReady &&
      executorSecret &&
      environmentConfigured &&
      providerCredentialsConfigured &&
      productionAllowed
    ) {
      const [reconciliation, execution] = await Promise.all([
        callInternalFunction(base, adminKey, executorSecret, "decentro-payout-reconciler"),
        callInternalFunction(base, adminKey, executorSecret, "decentro-payout-executor"),
      ]);
      providerReconciliation = {
        enabled: true,
        http_status: reconciliation.http_status,
        checked: reconciliation.body.checked ?? 0,
        statuses: reconciliation.body.statuses ?? {},
      };
      providerExecution = {
        enabled: true,
        http_status: execution.http_status,
        claimed: execution.body.claimed ?? false,
        processed_items: execution.body.processed_items ?? 0,
        outcomes: execution.body.outcomes ?? [],
        reason: execution.body.reason ?? execution.body.error ?? null,
      };
    } else {
      const disabledReason = Deno.env.get("DECENTRO_PAYOUTS_ENABLED") !== "true"
        ? "DECENTRO_PAYOUTS_ENABLED is not true"
        : !decentroFundingReady
        ? "Fresh confirmed Decentro prefunding is insufficient or unavailable"
        : !executorSecret
        ? "DECENTRO_PAYOUT_EXECUTOR_SECRET is missing"
        : !environmentConfigured
        ? "DECENTRO_ENVIRONMENT must be staging or production"
        : !providerCredentialsConfigured
        ? "Decentro client credentials or consumer URN are missing"
        : !productionAllowed
        ? "DECENTRO_PRODUCTION_PAYOUTS_ENABLED is not true"
        : "Provider configuration is incomplete";
      providerExecution = { enabled: false, reason: disabledReason };
      providerReconciliation = { enabled: false, reason: disabledReason };
    }

    let payoneerAutomation: Record<string, unknown> = {
      enabled: false,
      reason: "PAYONEER_PAYOUTS_ENABLED is not true",
    };
    const payoneerSecret = Deno.env.get("PAYONEER_PAYOUT_EXECUTOR_SECRET");
    const payoneerBaseUrl = (Deno.env.get("PAYONEER_API_BASE_URL") ?? "").replace(/\/$/, "");
    const payoneerEnvironmentConfigured =
      payoneerBaseUrl === "https://api.sandbox.payoneer.com" ||
      payoneerBaseUrl === "https://api.payoneer.com";
    const payoneerProductionAllowed = payoneerBaseUrl !== "https://api.payoneer.com" ||
      Deno.env.get("PAYONEER_PRODUCTION_PAYOUTS_ENABLED") === "true";
    const payoneerCredentialsConfigured = Boolean(
      Deno.env.get("PAYONEER_PROGRAM_ID") && Deno.env.get("PAYONEER_API_TOKEN")
    );

    if (
      Deno.env.get("PAYONEER_PAYOUTS_ENABLED") === "true" &&
      payoneerFundingReady &&
      payoneerSecret &&
      payoneerEnvironmentConfigured &&
      payoneerProductionAllowed &&
      payoneerCredentialsConfigured
    ) {
      const [payeeSync, reconciliation] = await Promise.all([
        callInternalFunction(base, adminKey, payoneerSecret, "payoneer-payee-status-sync"),
        callInternalFunction(base, adminKey, payoneerSecret, "payoneer-payout-reconciler"),
      ]);
      // Refresh payee activation states before claiming a new Payoneer payout batch.
      const execution = await callInternalFunction(
        base, adminKey, payoneerSecret, "payoneer-payout-executor",
      );
      payoneerAutomation = {
        enabled: true,
        payee_status_sync: {
          http_status: payeeSync.http_status,
          checked: payeeSync.body.checked ?? 0,
          activated: payeeSync.body.activated ?? 0,
          pending: payeeSync.body.pending ?? 0,
          declined: payeeSync.body.declined ?? 0,
        },
        payout_reconciliation: {
          http_status: reconciliation.http_status,
          checked: reconciliation.body.checked ?? 0,
          recorded: reconciliation.body.recorded ?? 0,
          statuses: reconciliation.body.statuses ?? {},
        },
        payout_execution: {
          http_status: execution.http_status,
          claimed: execution.body.claimed ?? false,
          submitted_items: execution.body.submitted_items ?? 0,
          submission_status: execution.body.submission_status ?? null,
          reason: execution.body.reason ?? execution.body.error ?? null,
        },
      };
    } else {
      const disabledReason = Deno.env.get("PAYONEER_PAYOUTS_ENABLED") !== "true"
        ? "PAYONEER_PAYOUTS_ENABLED is not true"
        : !payoneerFundingReady
        ? "Fresh confirmed Payoneer prefunding is insufficient or unavailable"
        : !payoneerSecret
        ? "PAYONEER_PAYOUT_EXECUTOR_SECRET is missing"
        : !payoneerEnvironmentConfigured
        ? "PAYONEER_API_BASE_URL must be an approved Payoneer host"
        : !payoneerCredentialsConfigured
        ? "Payoneer program ID or API token is missing"
        : !payoneerProductionAllowed
        ? "PAYONEER_PRODUCTION_PAYOUTS_ENABLED is not true"
        : "Payoneer configuration is incomplete";
      payoneerAutomation = { enabled: false, reason: disabledReason };
    }

    return json(200, {
      prepared_batch_count: Array.isArray(prepared) ? prepared.length : 0,
      approval_decisions: Array.isArray(decisions) ? decisions : [],
      provider_reconciliation: providerReconciliation,
      provider_execution: providerExecution,
      payoneer_automation: payoneerAutomation,
      provider_funding_readiness: fundingReadiness,
    });
  } catch {
    return json(503, { error: "Payout automation could not complete this run" });
  }
});
