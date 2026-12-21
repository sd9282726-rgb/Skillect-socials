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
    // Both RPCs are transactional and service-role-only for this worker path.
    // Preparation only allocates ledger credits; approval only records policy approval.
    // Neither RPC contacts Decentro/Payoneer or marks a creator paid.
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
    return json(200, {
      prepared_batch_count: Array.isArray(prepared) ? prepared.length : 0,
      approval_decisions: Array.isArray(decisions) ? decisions : [],
      provider_transfers_submitted: false,
    });
  } catch {
    return json(503, { error: "Payout automation could not complete this run" });
  }
});
