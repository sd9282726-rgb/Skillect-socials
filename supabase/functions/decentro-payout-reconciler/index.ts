import { getSupabaseAdminKey } from "../_shared/supabase-admin-key.ts";

type ReconciliationItem = {
  client_reference_id: string;
  decentro_txn_id: string | null;
  item_status: string;
  provider_status: string | null;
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
  if (!response.ok) throw new Error("Payout reconciliation database operation failed");
  return await response.json() as T;
}

function parseStatus(body: Record<string, unknown>) {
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
    return json(423, { error: "Decentro payout integration is disabled" });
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
  const base = Deno.env.get("SUPABASE_URL");
  const adminKey = getSupabaseAdminKey();
  if (!clientId || !clientSecret || !base || !adminKey) {
    return json(503, { error: "Decentro or Supabase server configuration is incomplete" });
  }

  try {
    const items = await callRpc<ReconciliationItem[]>(
      base,
      adminKey,
      "list_decentro_payout_items_for_reconciliation",
      { p_limit: 50 },
    );
    if (!Array.isArray(items) || items.length === 0) {
      return json(200, { checked: 0, message: "No payout items are due for status verification" });
    }

    const endpoint = environment === "staging"
      ? "https://in.staging.decentro.tech/v3/core_banking/money_transfer/get_status"
      : "https://in.decentro.tech/v3/core_banking/money_transfer/get_status";

    let recorded = 0;
    const resultCounts: Record<string, number> = {};

    for (const item of items) {
      if (!/^[A-Za-z0-9]+$/.test(item.client_reference_id)) continue;

      const query = item.decentro_txn_id
        ? "decentro_txn_id=" + encodeURIComponent(item.decentro_txn_id)
        : "reference_id=" + encodeURIComponent(item.client_reference_id);

      let raw = "";
      let parsed: Record<string, unknown> = {};
      let httpOk = false;
      try {
        const response = await fetch(endpoint + "?" + query, {
          method: "GET",
          headers: { client_id: clientId, client_secret: clientSecret },
          signal: AbortSignal.timeout(15_000),
        });
        raw = await response.text();
        httpOk = response.ok;
        try {
          const value = JSON.parse(raw);
          if (value && typeof value === "object") parsed = value as Record<string, unknown>;
        } catch {
          parsed = {};
        }
      } catch {
        raw = "status_check_transport_error";
      }

      const provider = parseStatus(parsed);
      const status = httpOk ? provider.status : "UNKNOWN";
      await callRpc<string>(
        base,
        adminKey,
        "record_decentro_payout_result",
        {
          p_client_reference_id: item.client_reference_id,
          p_decentro_txn_id: provider.txnId ?? item.decentro_txn_id,
          p_transaction_status: status,
          p_bank_reference_number: provider.bankReference,
          p_status_description: provider.description,
          p_response_sha256: await sha256(raw || JSON.stringify(parsed)),
        },
      );
      recorded++;
      resultCounts[status] = (resultCounts[status] ?? 0) + 1;
    }

    return json(200, { checked: items.length, recorded, statuses: resultCounts });
  } catch {
    return json(503, { error: "Payout status verification could not complete; no transfer was re-initiated" });
  }
});
