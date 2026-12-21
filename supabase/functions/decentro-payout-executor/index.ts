import { getSupabaseAdminKey } from "../_shared/supabase-admin-key.ts";

type PayoutItem = {
  batch_item_id: string;
  creator_id: string;
  client_reference_id: string;
  amount_minor: number;
  upi_vpa: string;
  payee_name: string;
};

type ClaimedBatch = {
  batch_id: string;
  currency: "INR";
  item_count: number;
  total_amount_minor: number;
  items: PayoutItem[];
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

function isValidVpa(value: string): boolean {
  return /^[A-Za-z0-9][A-Za-z0-9._-]{1,127}@[A-Za-z0-9][A-Za-z0-9.-]{1,63}$/.test(value);
}

function minorToRupees(value: number): number {
  if (!Number.isSafeInteger(value) || value < 100 || value > 10_000_000) {
    throw new Error("UPI amount is outside the supported INR 1 to INR 100000 range");
  }
  const rupees = Math.floor(value / 100);
  const paise = String(value % 100).padStart(2, "0");
  return Number(rupees + "." + paise);
}

async function sha256(value: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value));
  return Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, "0")).join("");
}

function supabaseHeaders(key: string): HeadersInit {
  const headers: Record<string, string> = {
    apikey: key,
    "Content-Type": "application/json",
  };
  // New sb_secret_* keys are not JWTs and must not be sent as Bearer tokens.
  if (!key.startsWith("sb_secret_")) headers.Authorization = "Bearer " + key;
  return headers;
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
  if (!response.ok) throw new Error("Payout database operation failed: " + response.status);
  return await response.json() as T;
}

function parseProviderStatus(body: Record<string, unknown>): {
  status: string;
  txnId: string | null;
  bankReference: string | null;
  description: string | null;
} {
  const data = body.data && typeof body.data === "object"
    ? body.data as Record<string, unknown>
    : body;
  const status = String(data.transaction_status ?? body.transaction_status ?? "UNKNOWN").toUpperCase();
  const txnId = data.decentro_txn_id ?? body.decentro_txn_id;
  const bankReference = data.bank_reference_number ?? body.bank_reference_number;
  const description = data.transaction_status_description ?? body.transaction_status_description ?? body.message;
  return {
    status: ["SUCCESS", "FAILURE", "PENDING", "UNKNOWN"].includes(status) ? status : "UNKNOWN",
    txnId: typeof txnId === "string" ? txnId : null,
    bankReference: typeof bankReference === "string" ? bankReference : null,
    description: typeof description === "string" ? description.slice(0, 500) : null,
  };
}

Deno.serve(async (request: Request) => {
  if (request.method !== "POST") return json(405, { error: "Method not allowed" });

  const expectedSecret = Deno.env.get("DECENTRO_PAYOUT_EXECUTOR_SECRET") ?? "";
  const suppliedSecret = request.headers.get("x-decentro-executor-secret") ?? "";
  if (!expectedSecret || !suppliedSecret || !constantTimeEqual(expectedSecret, suppliedSecret)) {
    return json(401, { error: "Unauthorized" });
  }

  if (Deno.env.get("DECENTRO_PAYOUTS_ENABLED") !== "true") {
    return json(423, { error: "Decentro payout execution is disabled" });
  }

  const environment = Deno.env.get("DECENTRO_ENVIRONMENT");
  if (environment !== "staging" && environment !== "production") {
    return json(503, { error: "Decentro environment is not configured" });
  }
  if (environment === "production" && Deno.env.get("DECENTRO_PRODUCTION_PAYOUTS_ENABLED") !== "true") {
    return json(423, { error: "Production payout execution has not been explicitly enabled" });
  }

  const clientId = Deno.env.get("DECENTRO_CLIENT_ID");
  const clientSecret = Deno.env.get("DECENTRO_CLIENT_SECRET");
  const consumerUrn = Deno.env.get("DECENTRO_CONSUMER_URN");
  const base = Deno.env.get("SUPABASE_URL");
  const adminKey = getSupabaseAdminKey();
  if (!clientId || !clientSecret || !consumerUrn || !base || !adminKey) {
    return json(503, { error: "Decentro or Supabase server configuration is incomplete" });
  }

  try {
    const batch = await callRpc<ClaimedBatch | null>(
      base,
      adminKey,
      "claim_next_decentro_payout_batch",
      {},
    );

    if (!batch) return json(200, { claimed: false, reason: "no_approved_india_upi_batch" });
    if (batch.blocked) return json(409, { claimed: false, batch_id: batch.batch_id, reason: batch.blocked });
    if (!Array.isArray(batch.items) || batch.items.length !== batch.item_count || batch.items.length > 10) {
      return json(409, { claimed: true, batch_id: batch.batch_id, error: "Batch item count is invalid or exceeds the 10-item executor safety limit" });
    }

    const endpoint = environment === "staging"
      ? "https://in.staging.decentro.tech/v3/core_banking/money_transfer/initiate"
      : "https://in.decentro.tech/v3/core_banking/money_transfer/initiate";

    const outcomes: Array<{ reference: string; status: string }> = [];

    for (const item of batch.items) {
      if (!item.client_reference_id || !/^[A-Za-z0-9]+$/.test(item.client_reference_id) || !isValidVpa(item.upi_vpa)) {
        throw new Error("Claimed payout item failed provider input validation");
      }

      const cleanPayeeName = item.payee_name.replace(/[^A-Za-z]/g, "");
      if (!cleanPayeeName || cleanPayeeName.length > 120) {
        throw new Error("Payee name cannot be safely represented for Decentro");
      }

      const payload = {
        reference_id: item.client_reference_id,
        consumer_urn: consumerUrn,
        purpose_message: "SkillectReward",
        transfer_type: "UPI",
        transfer_amount: minorToRupees(item.amount_minor),
        beneficiary_details: {
          to_upi: item.upi_vpa,
          payee_name: cleanPayeeName,
        },
      };

      let rawResponse = "";
      let parsed: Record<string, unknown> = {};
      let httpOk = false;
      try {
        const response = await fetch(endpoint, {
          method: "POST",
          headers: {
            client_id: clientId,
            client_secret: clientSecret,
            "Content-Type": "application/json",
          },
          body: JSON.stringify(payload),
          signal: AbortSignal.timeout(8_000),
        });
        rawResponse = await response.text();
        httpOk = response.ok;
        try {
          const value = JSON.parse(rawResponse);
          if (value && typeof value === "object") parsed = value as Record<string, unknown>;
        } catch {
          parsed = {};
        }
      } catch {
        // A network timeout does not prove the provider did not receive the request.
        // Persist UNKNOWN and reconcile by our stable reference; never retry here.
        rawResponse = "network_timeout_or_transport_error";
      }

      const provider = parseProviderStatus(parsed);
      const status = httpOk ? provider.status : "UNKNOWN";
      const responseHash = await sha256(rawResponse || JSON.stringify(parsed));

      const recorded = await callRpc<string>(
        base,
        adminKey,
        "record_decentro_payout_result",
        {
          p_client_reference_id: item.client_reference_id,
          p_decentro_txn_id: provider.txnId,
          p_transaction_status: status,
          p_bank_reference_number: provider.bankReference,
          p_status_description: provider.description,
          p_response_sha256: responseHash,
        },
      );

      outcomes.push({ reference: item.client_reference_id, status: recorded });
    }

    return json(200, {
      claimed: true,
      batch_id: batch.batch_id,
      processed_items: outcomes.length,
      outcomes: outcomes.map((outcome) => ({ status: outcome.status })),
      money_marked_paid_only_on_provider_success: true,
    });
  } catch {
    return json(503, { error: "Decentro payout execution did not complete; inspect batch status before any retry" });
  }
});
