import { getSupabaseAdminKey } from "../_shared/supabase-admin-key.ts";

type PayeeToCheck = {
  creator_id: string;
  payee_id: string;
  country_code: string;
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
  if (!response.ok) throw new Error("Payoneer payee status database operation failed");
  return await response.json() as T;
}

function approvedBaseUrl(value: string): string {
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
    return json(423, { error: "Payoneer payout integration is disabled" });
  }

  let baseUrl: string;
  try {
    baseUrl = approvedBaseUrl(Deno.env.get("PAYONEER_API_BASE_URL") ?? "");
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
    const payees = await callRpc<PayeeToCheck[]>(
      supabaseUrl,
      adminKey,
      "list_payoneer_payees_for_status_sync",
      { p_limit: 10 },
    );
    if (!Array.isArray(payees) || payees.length === 0) {
      return json(200, { checked: 0, activated: 0, pending: 0, declined: 0 });
    }

    let activated = 0;
    let pending = 0;
    let declined = 0;

    for (const payee of payees) {
      let raw = "";
      let body: Record<string, unknown> = {};
      let httpOk = false;
      try {
        const endpoint = baseUrl + "/v4/programs/" + encodeURIComponent(programId) +
          "/payees/" + encodeURIComponent(payee.payee_id) + "/status";
        const response = await fetch(endpoint, {
          method: "GET",
          headers: { Authorization: "Bearer " + apiToken, Accept: "application/json" },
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
        raw = "payee_status_transport_error";
      }

      const result = body.result && typeof body.result === "object"
        ? body.result as Record<string, unknown>
        : body;
      const rawStatus = httpOk ? String(result.status ?? body.status ?? "UNKNOWN") : "UNKNOWN";
      const recorded = await callRpc<string>(
        supabaseUrl,
        adminKey,
        "record_payoneer_payee_status",
        {
          p_creator_id: payee.creator_id,
          p_payee_id: payee.payee_id,
          p_provider_status: rawStatus,
          p_response_sha256: await sha256(raw || JSON.stringify(body)),
        },
      );
      if (recorded === "active") activated++;
      else if (recorded === "declined" || recorded === "disabled") declined++;
      else pending++;
    }

    return json(200, { checked: payees.length, activated, pending, declined });
  } catch {
    return json(503, { error: "Payoneer payee status synchronization could not complete" });
  }
});
