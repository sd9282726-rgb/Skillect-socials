import { getSupabaseAdminKey } from "../_shared/supabase-admin-key.ts";

const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type, x-client-info",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

const json = (status: number, body: Record<string, unknown>) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { ...cors, "Content-Type": "application/json", "Cache-Control": "no-store" },
  });

function query(values: Record<string, string>): string {
  return new URLSearchParams(values).toString();
}

async function rest(
  base: string,
  serviceKey: string,
  path: string,
  method = "GET",
  body?: unknown,
  prefer?: string,
) {
  const headers: Record<string, string> = {
    apikey: serviceKey,
    "Content-Type": "application/json",
    ...(prefer ? { Prefer: prefer } : {}),
  };
  if (!serviceKey.startsWith("sb_secret_")) headers.Authorization = "Bearer " + serviceKey;
  const response = await fetch(base + "/rest/v1/" + path, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const raw = await response.text();
  if (!response.ok) throw new Error("Payout data operation failed: " + response.status);
  return raw ? JSON.parse(raw) : null;
}

function findProviderUrl(value: unknown): string | null {
  if (typeof value === "string") {
    try {
      const url = new URL(value);
      if (url.protocol === "https:" &&
          (url.hostname === "payouts.payoneer.com" ||
           url.hostname === "payouts.sandbox.payoneer.com")) return url.toString();
    } catch { /* Ignore non-URL strings. */ }
    return null;
  }
  if (Array.isArray(value)) {
    for (const item of value) {
      const found = findProviderUrl(item);
      if (found) return found;
    }
    return null;
  }
  if (value && typeof value === "object") {
    for (const item of Object.values(value as Record<string, unknown>)) {
      const found = findProviderUrl(item);
      if (found) return found;
    }
  }
  return null;
}

Deno.serve(async (request: Request) => {
  if (request.method === "OPTIONS") return new Response("ok", { headers: cors });
  if (request.method !== "POST") return json(405, { error: "Method not allowed" });

  const base = Deno.env.get("SUPABASE_URL");
  const anonKey = Deno.env.get("SUPABASE_ANON_KEY");
  const serviceKey = getSupabaseAdminKey();
  const programId = Deno.env.get("PAYONEER_PROGRAM_ID");
  const apiToken = Deno.env.get("PAYONEER_API_TOKEN");
  const apiBase = Deno.env.get("PAYONEER_API_BASE_URL");

  if (!base || !anonKey || !serviceKey) {
    return json(503, { error: "Payout onboarding is not configured" });
  }
  if (!programId || !apiToken || !apiBase) {
    return json(503, { error: "Payoneer Mass Payout access is not configured for Skillect" });
  }

  let providerBase: URL;
  try {
    providerBase = new URL(apiBase);
  } catch {
    return json(503, { error: "Payoneer API configuration is invalid" });
  }
  if (providerBase.protocol !== "https:" ||
      !["api.payoneer.com", "api.sandbox.payoneer.com"].includes(providerBase.hostname)) {
    return json(503, { error: "Payoneer API host is not an approved endpoint" });
  }

  const authorization = request.headers.get("Authorization");
  if (!authorization?.startsWith("Bearer ")) return json(401, { error: "Sign in required" });
  const authResponse = await fetch(base + "/auth/v1/user", {
    headers: { apikey: anonKey, Authorization: authorization },
  });
  if (authResponse.status === 429 || authResponse.status >= 500) {
    return json(503, { error: "Authentication is temporarily unavailable" });
  }
  if (!authResponse.ok) return json(401, { error: "Sign in required" });
  const authUser = await authResponse.json();
  const creatorId = typeof authUser?.id === "string" ? authUser.id : "";
  if (!/^[0-9a-f-]{36}$/i.test(creatorId)) return json(401, { error: "Sign in required" });

  let input: Record<string, unknown>;
  try { input = await request.json(); } catch { return json(400, { error: "Expected JSON body" }); }
  if (!input || typeof input !== "object" || Array.isArray(input)) {
    return json(400, { error: "Expected a JSON object" });
  }
  const alreadyHaveAccount = input.already_have_an_account === true;

  try {
    const profiles = await rest(base, serviceKey, "profiles?" + query({
      select: "id,date_of_birth,onboarded",
      id: "eq." + creatorId,
      limit: "1",
    }));
    const profile = Array.isArray(profiles) ? profiles[0] : null;
    if (!profile?.onboarded || typeof profile.date_of_birth !== "string") {
      return json(403, { error: "Complete profile onboarding before payout setup" });
    }
    const dob = new Date(profile.date_of_birth + "T00:00:00Z");
    const cutoff = new Date();
    cutoff.setUTCFullYear(cutoff.getUTCFullYear() - 18);
    if (Number.isNaN(dob.getTime()) || dob > cutoff) {
      return json(403, { error: "Creator payouts are available only to verified adults aged 18 or older" });
    }

    const verification = await rest(base, serviceKey, "creator_monetization_verifications?" + query({
      select: "verification_status,age_verified_at",
      creator_id: "eq." + creatorId,
      limit: "1",
    }));
    if (!Array.isArray(verification) || verification[0]?.verification_status !== "verified_18_plus" ||
        !verification[0]?.age_verified_at) {
      return json(403, { error: "Adult payout eligibility has not been verified" });
    }

    const countryRows = await rest(base, serviceKey, "creator_payout_country_verifications?" + query({
      select: "country_code,verification_status,verified_at",
      creator_id: "eq." + creatorId,
      limit: "1",
    }));
    const country = Array.isArray(countryRows) ? countryRows[0] : null;
    if (country?.verification_status !== "verified" || !country?.verified_at ||
        typeof country.country_code !== "string" || !/^[A-Z]{2}$/.test(country.country_code) ||
        country.country_code === "IN") {
      return json(403, { error: "Payoneer onboarding is only for creators with a verified non-India payout country" });
    }

    const restrictions = await rest(base, serviceKey, "account_enforcements?" + query({
      select: "user_id,status",
      user_id: "eq." + creatorId,
      status: "in.(suspended,permanent)",
      limit: "1",
    }));
    if (Array.isArray(restrictions) && restrictions.length) {
      return json(403, { error: "Payout setup is unavailable for restricted accounts" });
    }

    const payeeId = "skillect_" + creatorId.replaceAll("-", "");
    await rest(base, serviceKey, "creator_payoneer_payees", "POST", {
      creator_id: creatorId,
      payee_id: payeeId,
      country_code: country.country_code,
      onboarding_status: "not_started",
    }, "resolution=ignore-duplicates");

    const existingPayees = await rest(base, serviceKey, "creator_payoneer_payees?" + query({
      select: "payee_id,country_code,onboarding_status",
      creator_id: "eq." + creatorId,
      limit: "1",
    }));
    const existingPayee = Array.isArray(existingPayees) ? existingPayees[0] : null;
    if (!existingPayee || existingPayee.payee_id !== payeeId ||
        existingPayee.country_code !== country.country_code) {
      return json(409, { error: "Payoneer recipient mapping requires administrator review after a country change" });
    }
    if (existingPayee.onboarding_status === "active") {
      return json(409, { error: "This Payoneer recipient is already active" });
    }
    if (existingPayee.onboarding_status === "disabled") {
      return json(403, { error: "This Payoneer recipient has been disabled" });
    }

    const endpoint = new URL(
      "/v4/programs/" + encodeURIComponent(programId) + "/payees/registration-link",
      providerBase,
    );
    const providerResponse = await fetch(endpoint, {
      method: "POST",
      headers: {
        Authorization: "Bearer " + apiToken,
        Accept: "application/json",
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        payee_id: payeeId,
        ...(alreadyHaveAccount ? { already_have_an_account: true } : {}),
      }),
    });
    const raw = await providerResponse.text();
    if (!providerResponse.ok) {
      // Do not leak provider response bodies or credentials into client logs.
      return json(providerResponse.status >= 500 ? 503 : 502, {
        error: "Payoneer could not create the recipient registration link",
      });
    }
    let providerData: unknown;
    try { providerData = JSON.parse(raw); } catch {
      return json(502, { error: "Payoneer returned an unreadable registration response" });
    }
    const registrationUrl = findProviderUrl(providerData);
    if (!registrationUrl) {
      return json(502, { error: "Payoneer response did not contain a recognized registration URL" });
    }

    await rest(base, serviceKey, "creator_payoneer_payees?creator_id=eq." + creatorId, "PATCH", {
      onboarding_status: "registration_link_created",
      updated_at: new Date().toISOString(),
    });
    return json(200, {
      payee_id: payeeId,
      country_code: country.country_code,
      onboarding_status: "registration_link_created",
      registration_url: registrationUrl,
    });
  } catch {
    return json(503, { error: "Payoneer onboarding is temporarily unavailable" });
  }
});
