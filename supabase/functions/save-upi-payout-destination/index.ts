import { getSupabaseAdminKey } from "../_shared/supabase-admin-key.ts";

const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type, x-client-info",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};
const json = (status: number, body: Record<string, unknown>) =>
  new Response(JSON.stringify(body), { status, headers: { ...cors, "Content-Type": "application/json", "Cache-Control": "no-store" } });
const query = (values: Record<string, string>) => new URLSearchParams(values).toString();

async function rest(base: string, key: string, path: string, method = "GET", body?: unknown, prefer?: string) {
  const headers: Record<string, string> = {
    apikey: key,
    "Content-Type": "application/json",
    ...(prefer ? { Prefer: prefer } : {}),
  };
  if (!key.startsWith("sb_secret_")) headers.Authorization = "Bearer " + key;
  const response = await fetch(base + "/rest/v1/" + path, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const raw = await response.text();
  if (!response.ok) throw new Error("Payout destination operation failed: " + response.status);
  return raw ? JSON.parse(raw) : null;
}
function isAdult(value: unknown): boolean {
  if (typeof value !== "string" || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const dob = new Date(value + "T00:00:00.000Z");
  if (Number.isNaN(dob.getTime()) || dob.toISOString().slice(0, 10) !== value) return false;
  const now = new Date();
  return dob <= new Date(Date.UTC(now.getUTCFullYear() - 18, now.getUTCMonth(), now.getUTCDate()));
}

Deno.serve(async (request: Request) => {
  if (request.method === "OPTIONS") return new Response("ok", { headers: cors });
  if (request.method !== "POST") return json(405, { error: "Method not allowed" });
  const base = Deno.env.get("SUPABASE_URL");
  const anon = Deno.env.get("SUPABASE_ANON_KEY");
  const admin = getSupabaseAdminKey();
  if (!base || !anon || !admin) return json(503, { error: "UPI payout setup is not configured" });

  const authorization = request.headers.get("Authorization");
  if (!authorization?.startsWith("Bearer ")) return json(401, { error: "Sign in required" });
  let authResponse: Response;
  try {
    authResponse = await fetch(base + "/auth/v1/user", { headers: { apikey: anon, Authorization: authorization } });
  } catch { return json(503, { error: "Authentication is temporarily unavailable" }); }
  if (authResponse.status === 429 || authResponse.status >= 500) return json(503, { error: "Authentication is temporarily unavailable" });
  if (!authResponse.ok) return json(401, { error: "Sign in required" });
  const user = await authResponse.json();
  const creatorId = typeof user?.id === "string" ? user.id : "";
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(creatorId)) return json(401, { error: "Sign in required" });

  let input: Record<string, unknown>;
  try { input = await request.json(); } catch { return json(400, { error: "Expected JSON body" }); }
  if (!input || typeof input !== "object" || Array.isArray(input)) return json(400, { error: "Expected a JSON object" });
  const vpa = typeof input.upi_vpa === "string" ? input.upi_vpa.trim() : "";
  const name = typeof input.payee_name === "string" ? input.payee_name.trim().replace(/\s+/g, " ") : "";
  if (vpa.length > 191 || !/^[A-Za-z0-9][A-Za-z0-9._-]{1,127}@[A-Za-z0-9][A-Za-z0-9.-]{1,63}$/.test(vpa)) return json(400, { error: "Enter a valid UPI ID" });
  if (!name || name.length > 120 || /[<>\u0000-\u001F]/.test(name)) return json(400, { error: "Enter the name associated with your UPI account" });

  try {
    const profiles = await rest(base, admin, "profiles?" + query({ select: "id,date_of_birth,onboarded", id: "eq." + creatorId, limit: "1" }));
    const profile = Array.isArray(profiles) ? profiles[0] : null;
    if (!profile?.onboarded || !isAdult(profile.date_of_birth)) return json(403, { error: "UPI payouts are available only to onboarded creators verified as adults" });

    const checks = await rest(base, admin, "creator_monetization_verifications?" + query({ select: "verification_status,age_verified_at", creator_id: "eq." + creatorId, limit: "1" }));
    if (!Array.isArray(checks) || checks[0]?.verification_status !== "verified_18_plus" || !checks[0]?.age_verified_at) return json(403, { error: "Creator payout eligibility has not been verified" });

    const countries = await rest(base, admin, "creator_payout_country_verifications?" + query({ select: "country_code,verification_status,verified_at", creator_id: "eq." + creatorId, limit: "1" }));
    const country = Array.isArray(countries) ? countries[0] : null;
    if (country?.country_code !== "IN" || country?.verification_status !== "verified" || !country?.verified_at) return json(403, { error: "UPI payout setup requires a verified India payout country" });

    const restrictions = await rest(base, admin, "account_enforcements?" + query({ select: "user_id,status", user_id: "eq." + creatorId, status: "in.(suspended,permanent)", limit: "1" }));
    if (Array.isArray(restrictions) && restrictions.length) return json(403, { error: "Payout setup is unavailable for restricted accounts" });

    await rest(base, admin, "rpc/save_creator_upi_payout_destination", "POST", {
      p_creator_id: creatorId,
      p_upi_vpa: vpa,
      p_payee_name: name,
    });
    const at = vpa.indexOf("@");
    return json(200, {
      saved: true,
      payout_method: "upi",
      destination_masked: vpa.slice(0, Math.min(2, at)) + "•••@" + vpa.slice(at + 1),
      message: "UPI ID saved. Automatic payouts will be available after Skillect enables verified payout processing.",
    });
  } catch {
    return json(503, { error: "UPI destination setup is temporarily unavailable" });
  }
});
