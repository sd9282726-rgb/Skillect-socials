import { getSupabaseAdminKey } from "../_shared/supabase-admin-key.ts";

type ReconciliationItem = {
  client_reference_id: string;
  payee_id: string;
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
  if (!response.ok) throw new Error("Payoneer reconciliation database operation failed");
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

function parsePayoutStatus(body: Record<string, unknown>) {
  const result = body.result && typeof body.result === "object"
    ? body.result as Record<string, unknown>
    : body;
  const status = String(result.status ?? "UNKNOWN").toUpperCase();
  const payoutId = result.payout_id ?? result.payoutId;
  const description = result.message ?? body.message ?? body.error;
  return {
    status: ["PENDING", "PENDING PAYEE", "TRANSFERRED", "CANCELLED"].includes(status)
      ? status
      : "UNKNOWN",
    payoutId: typeof payoutId === "string" ? payoutId : null,
    description: typeof description === "string" ? description.slice(0, 500) : null,
  };
}

Deno.serve(async (request: Request) => {
  if (request.method !== "POST") return json(405, { error: "Method not allowed" });

  const expectedSecret = Deno.env.get("PAYONEER_PAYOUT_EXECUTOR_SECRET") ?? "";
  const suppliedSecret = request.headers.get("x-payoneer-executor-secret") ?? "";
  if (!expectedSecret || !suppliedSecret || !constantTimeEqual(expectedSecret, suppliedSecret)) {
    return json(401, { error: "Unauthorized" });
  }
  if (Deno.env.get("PAYONEER_PAYOUTS_ENABLED") !== "true") {
    return json(423, { error: "Payoneer payout integration is disabled" });
  }

  let baseUrl: string;
  try {
    baseUrl = approvedPayoneerBaseUrl(Deno.env.get("PAYONEER_API_BASE_URL") ?? "");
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

  try {
    const items = await callRpc<ReconciliationItem[]>(
      supabaseUrl,
      adminKey,
      "list_payoneer_payout_items_for_reconciliation",
      { p_limit: 10 },
    );
    if (!Array.isArray(items) || items.length === 0) {
      return json(200, { checked: 0, message: "No Payoneer payout items are due for status verification" });
    }

    let recorded = 0;
    const statuses: Record<string, number> = {};

    for (const item of items) {
      if (!/^[A-Za-z0-9]+$/.test(item.client_reference_id)) continue;
      const endpoint = baseUrl + "/v4/programs/" + encodeURIComponent(programId) +
        "/payouts/" + encodeURIComponent(item.client_reference_id) + "/status";

      let raw = "";
      let body: Record<string, unknown> = {};
      let httpOk = false;
      try {
        const response = await fetch(endpoint, {
          method: "GET",
          headers: {
            Authorization: "Bearer " + apiToken,
            Accept: "application/json",
          },
          signal: AbortSignal.timeout(8_000),
        });
        raw = await response.text();
        httpOk = response.ok;
        try {
          const parsed = JSON.parse(raw);
          if (parsed && typeof parsed === "object") body = parsed as Record<string, unknown>;
        } catch {
          body = {};
        }
      } catch {
        raw = "status_check_transport_error";
      }

      const provider = parsePayoutStatus(body);
      const status = httpOk ? provider.status : "UNKNOWN";
      await callRpc<string>(
        supabaseUrl,
        adminKey,
        "record_payoneer_payout_status",
        {
          p_client_reference_id: item.client_reference_id,
          p_payout_id: provider.payoutId,
          p_provider_status: status,
          p_response_sha256: await sha256(raw || JSON.stringify(body)),
          p_status_description: provider.description,
        },
      );
      recorded++;
      statuses[status] = (statuses[status] ?? 0) + 1;
    }

    return json(200, {
      checked: items.length,
      recorded,
      statuses,
      transferred_is_not_final_settlement: true,
      creators_marked_paid: false,
    });
  } catch {
    return json(503, { error: "Payoneer status verification could not complete; no payout was re-initiated" });
  }
});
