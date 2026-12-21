import { getSupabaseAdminKey } from "../_shared/supabase-admin-key.ts";

type PayoneerItem = {
  batch_item_id: string;
  creator_id: string;
  client_reference_id: string;
  amount_minor: number;
  currency: string;
  payee_id: string;
};

type ClaimedBatch = {
  batch_id: string;
  currency: string;
  minor_unit_exponent: number;
  item_count: number;
  total_amount_minor: number;
  items: PayoneerItem[];
  blocked?: string;
};

const json = (status: number, body: Record<string, unknown>) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", "Cache-Control": "no-store" },
  });

function constantTimeEqual(left: string, right: string): boolean {
  const a = new TextEncoder().encode(left);
  const b = new TextEncoder().encode(right);
  let difference = a.length ^ b.length;
  for (let i = 0; i < Math.max(a.length, b.length); i++) {
    difference |= (a[i] ?? 0) ^ (b[i] ?? 0);
  }
  return difference === 0;
}

function formatMinorUnits(value: number, exponent: number): string {
  if (!Number.isSafeInteger(value) || value <= 0 || exponent < 0 || exponent > 3) {
    throw new Error("Payoneer amount or currency exponent is invalid");
  }
  if (exponent === 0) return String(value);
  const divisor = 10 ** exponent;
  const whole = Math.floor(value / divisor);
  const fraction = String(value % divisor).padStart(exponent, "0");
  return whole + "." + fraction;
}

function supabaseHeaders(key: string): HeadersInit {
  const headers: Record<string, string> = {
    apikey: key,
    "Content-Type": "application/json",
  };
  if (!key.startsWith("sb_secret_")) headers.Authorization = "Bearer " + key;
  return headers;
}

async function sha256(value: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value));
  return Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, "0")).join("");
}

async function callRpc<T>(
  base: string,
  key: string,
  name: string,
  body: Record<string, unknown>,
): Promise<T> {
  const response = await fetch(base + "/rest/v1/rpc/" + name, {
    method: "POST",
    headers: supabaseHeaders(key),
    body: JSON.stringify(body),
  });
  if (!response.ok) throw new Error("Payoneer payout database operation failed");
  return await response.json() as T;
}

function approvedPayoneerBaseUrl(value: string): string {
  const normalized = value.replace(/\/$/, "");
  if (
    normalized !== "https://api.payoneer.com" &&
    normalized !== "https://api.sandbox.payoneer.com"
  ) throw new Error("Payoneer API host is not approved");
  return normalized;
}

Deno.serve(async (request: Request) => {
  if (request.method !== "POST") return json(405, { error: "Method not allowed" });

  const expectedSecret = Deno.env.get("PAYONEER_PAYOUT_EXECUTOR_SECRET") ?? "";
  const suppliedSecret = request.headers.get("x-payoneer-executor-secret") ?? "";
  if (!expectedSecret || !suppliedSecret || !constantTimeEqual(expectedSecret, suppliedSecret)) {
    return json(401, { error: "Unauthorized" });
  }
  if (Deno.env.get("PAYONEER_PAYOUTS_ENABLED") !== "true") {
    return json(423, { error: "Payoneer payout execution is disabled" });
  }

  const rawBaseUrl = Deno.env.get("PAYONEER_API_BASE_URL") ?? "";
  let baseUrl: string;
  try {
    baseUrl = approvedPayoneerBaseUrl(rawBaseUrl);
  } catch {
    return json(503, { error: "Payoneer API host is not configured" });
  }
  if (
    baseUrl === "https://api.payoneer.com" &&
    Deno.env.get("PAYONEER_PRODUCTION_PAYOUTS_ENABLED") !== "true"
  ) return json(423, { error: "Payoneer production payouts have not been explicitly enabled" });

  const programId = Deno.env.get("PAYONEER_PROGRAM_ID");
  const apiToken = Deno.env.get("PAYONEER_API_TOKEN");
  const supabaseUrl = Deno.env.get("SUPABASE_URL");
  const adminKey = getSupabaseAdminKey();
  if (!programId || !apiToken || !supabaseUrl || !adminKey) {
    return json(503, { error: "Payoneer or Supabase server configuration is incomplete" });
  }

  let batchId: string | null = null;
  try {
    const batch = await callRpc<ClaimedBatch | null>(
      supabaseUrl,
      adminKey,
      "claim_next_payoneer_payout_batch",
      {},
    );
    if (!batch) return json(200, { claimed: false, reason: "no_approved_international_batch" });
    batchId = batch.batch_id;
    if (batch.blocked) return json(409, { claimed: false, batch_id: batch.batch_id, reason: batch.blocked });
    if (!Array.isArray(batch.items) || batch.items.length !== batch.item_count || batch.items.length > 10) {
      return json(409, { claimed: true, batch_id: batch.batch_id, error: "Payoneer batch item count is invalid" });
    }

    const payments = batch.items.map((item) => {
      if (
        !item.client_reference_id ||
        !/^[A-Za-z0-9]+$/.test(item.client_reference_id) ||
        !item.payee_id ||
        !/^[A-Z]{3}$/.test(item.currency) ||
        item.currency !== batch.currency
      ) throw new Error("Claimed Payoneer item failed input validation");
      return {
        client_reference_id: item.client_reference_id,
        payee_id: item.payee_id,
        description: "SkillectReward",
        currency: item.currency,
        amount: formatMinorUnits(item.amount_minor, batch.minor_unit_exponent),
      };
    });

    const endpoint = baseUrl + "/v4/programs/" + encodeURIComponent(programId) + "/masspayouts";
    let rawResponse = "";
    let responseBody: Record<string, unknown> = {};
    let httpOk = false;
    try {
      const response = await fetch(endpoint, {
        method: "POST",
        headers: {
          Authorization: "Bearer " + apiToken,
          Accept: "application/json",
          "Content-Type": "application/json",
        },
        body: JSON.stringify({ Payments: payments }),
        signal: AbortSignal.timeout(20_000),
      });
      rawResponse = await response.text();
      httpOk = response.ok;
      try {
        const parsed = JSON.parse(rawResponse);
        if (parsed && typeof parsed === "object") responseBody = parsed as Record<string, unknown>;
      } catch {
        responseBody = {};
      }
    } catch {
      rawResponse = "network_timeout_or_transport_error";
    }

    const accepted = httpOk && String(responseBody.result ?? "").toLowerCase() === "payments created";
    const providerResult = typeof responseBody.result === "string"
      ? responseBody.result
      : typeof responseBody.message === "string" ? responseBody.message : "Unknown provider submission response";

    const recorded = await callRpc<string>(
      supabaseUrl,
      adminKey,
      "record_payoneer_payout_submission",
      {
        p_batch_id: batch.batch_id,
        p_submission_accepted: accepted,
        p_provider_result: providerResult,
        p_response_sha256: await sha256(rawResponse || JSON.stringify(responseBody)),
      },
    );

    return json(200, {
      claimed: true,
      batch_id: batch.batch_id,
      submitted_items: payments.length,
      submission_status: recorded,
      provider_acknowledgement_only: true,
      creators_marked_paid: false,
    });
  } catch {
    if (batchId) {
      try {
        await callRpc<string>(
          supabaseUrl,
          adminKey,
          "record_payoneer_payout_submission",
          {
            p_batch_id: batchId,
            p_submission_accepted: false,
            p_provider_result: "Unknown submission outcome; status polling required",
            p_response_sha256: await sha256("payoneer_executor_exception"),
          },
        );
      } catch {
        // Leave the batch locked in submitting state; the status reconciler will
        // query stable client references and will never blindly resubmit it.
      }
    }
    return json(503, { error: "Payoneer payout submission could not be confirmed; no automatic retry was attempted" });
  }
});
