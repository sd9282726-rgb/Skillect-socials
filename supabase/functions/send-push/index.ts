// Internal notification delivery for Android FCM HTTP v1.
// Invoked by the notifications INSERT trigger through pg_net.
// Required Edge Function secret: FIREBASE_SERVICE_ACCOUNT_JSON.
// The x-push-secret is stored in Supabase Vault and never committed.
import { getSupabaseAdminKey } from "../_shared/supabase-admin-key.ts";
const json = (status: number, body: Record<string, unknown>) =>
  new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });

function base64Url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/=/g, "").replace(/\+/g, "-").replace(/\//g, "_");
}
function encodeJson(value: unknown): string {
  return base64Url(new TextEncoder().encode(JSON.stringify(value)));
}
function equalSecret(a: string, b: string): boolean {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}
function pemBytes(pem: string): Uint8Array {
  const clean = pem.replace(/-----BEGIN PRIVATE KEY-----|-----END PRIVATE KEY-----|\s/g, "");
  const binary = atob(clean);
  return Uint8Array.from(binary, (char) => char.charCodeAt(0));
}
async function firebaseAccessToken(account: Record<string, string>): Promise<string> {
  const now = Math.floor(Date.now() / 1000);
  const unsigned = encodeJson({ alg: "RS256", typ: "JWT" }) + "." + encodeJson({
    iss: account.client_email,
    scope: "https://www.googleapis.com/auth/firebase.messaging",
    aud: account.token_uri || "https://oauth2.googleapis.com/token",
    iat: now,
    exp: now + 3600,
  });
  const key = await crypto.subtle.importKey("pkcs8", pemBytes(account.private_key), {
    name: "RSASSA-PKCS1-v1_5", hash: "SHA-256",
  }, false, ["sign"]);
  const signature = new Uint8Array(await crypto.subtle.sign(
    "RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(unsigned),
  ));
  const response = await fetch(account.token_uri || "https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion: unsigned + "." + base64Url(signature),
    }),
  });
  if (!response.ok) throw new Error("Firebase OAuth token exchange failed");
  const data = await response.json();
  if (!data.access_token) throw new Error("Firebase OAuth response did not include an access token");
  return data.access_token as string;
}

Deno.serve(async (request: Request) => {
  if (request.method !== "POST") return json(405, { error: "Method not allowed" });
  const base = Deno.env.get("SUPABASE_URL");
  const serviceKey = getSupabaseAdminKey();
  const serviceJson = Deno.env.get("FIREBASE_SERVICE_ACCOUNT_JSON");
  if (!base || !serviceKey) return json(503, { error: "Supabase server credentials are unavailable" });
  if (!serviceJson) return json(503, { error: "Android push sender is not configured" });

  const suppliedSecret = request.headers.get("x-push-secret") || "";
  if (!suppliedSecret) return json(401, { error: "Unauthorized" });
  const secretResponse = await fetch(base + "/rest/v1/rpc/get_push_delivery_secret", {
    method: "POST",
    headers: { apikey: serviceKey, Authorization: "Bearer " + serviceKey, "Content-Type": "application/json" },
    body: "{}",
  });
  if (!secretResponse.ok) return json(503, { error: "Push authorization could not be verified" });
  const expectedSecret = await secretResponse.json();
  // Require a high-entropy shared secret; an accidentally weak Vault value must
  // not turn this internal delivery endpoint into an easily guessed API.
  if (typeof expectedSecret !== "string" || expectedSecret.length < 32) {
    return json(503, { error: "Push authorization secret is not configured securely" });
  }
  if (!equalSecret(suppliedSecret, expectedSecret)) {
    return json(401, { error: "Unauthorized" });
  }

  let input: { notification_id?: string; user_id?: string };
  try {
    const parsed: unknown = await request.json();
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
      return json(400, { error: "A JSON object is required" });
    }
    input = parsed as { notification_id?: string; user_id?: string };
  } catch { return json(400, { error: "Invalid JSON" }); }
  const uuidPattern = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
  if (!uuidPattern.test(String(input.notification_id || "")) || !uuidPattern.test(String(input.user_id || ""))) {
    return json(400, { error: "Valid notification_id and user_id UUIDs are required" });
  }

  const headers = { apikey: serviceKey, Authorization: "Bearer " + serviceKey };
  const query = new URLSearchParams({
    select: "id,user_id,actor_id,type,entity_type,entity_id,message",
    id: "eq." + input.notification_id,
    user_id: "eq." + input.user_id,
  });
  const notificationResponse = await fetch(base + "/rest/v1/notifications?" + query.toString(), { headers });
  if (!notificationResponse.ok) return json(503, { error: "Notification record could not be verified" });
  const records = await notificationResponse.json();
  if (!Array.isArray(records) || records.length !== 1) return json(404, { error: "Notification not found" });
  const record = records[0];
  if (record.actor_id && String(record.actor_id) === input.user_id) {
    return json(200, { sent: 0, message: "Self-notifications are not delivered" });
  }

  const tokenQuery = new URLSearchParams({
    select: "fcm_token",
    user_id: "eq." + input.user_id,
    platform: "eq.android",
  });
  const tokenResponse = await fetch(base + "/rest/v1/user_device_tokens?" + tokenQuery.toString(), { headers });
  if (!tokenResponse.ok) return json(503, { error: "Device tokens could not be loaded" });
  const tokenRows = await tokenResponse.json();
  if (!Array.isArray(tokenRows) || tokenRows.length === 0) return json(200, { sent: 0, message: "No Android devices registered" });

  let account: Record<string, string>;
  try {
    const parsed: unknown = JSON.parse(serviceJson);
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
      return json(503, { error: "Firebase service-account JSON must be an object" });
    }
    account = parsed as Record<string, string>;
  } catch { return json(503, { error: "Firebase service-account JSON is invalid" }); }
  if (typeof account.project_id !== "string" || !account.project_id ||
      typeof account.client_email !== "string" || !account.client_email ||
      typeof account.private_key !== "string" || !account.private_key) {
    return json(503, { error: "Firebase service-account JSON is incomplete" });
  }
  let accessToken: string;
  try { accessToken = await firebaseAccessToken(account); }
  catch { return json(503, { error: "Could not authenticate with Firebase" }); }

  const preferenceQuery = new URLSearchParams({
    select: "notify_likes,notify_comments,notify_messages,notify_community_updates",
    user_id: "eq." + input.user_id,
  });
  const preferenceResponse = await fetch(base + "/rest/v1/user_preferences?" + preferenceQuery.toString(), { headers });
  if (!preferenceResponse.ok) return json(503, { error: "Notification preferences could not be loaded" });
  const preferenceRows = await preferenceResponse.json();
  const preferences = Array.isArray(preferenceRows) ? preferenceRows[0] || {} : {};
  const notificationType = String(record.type || "community");
  const pushEnabled = notificationType === "like" ? preferences.notify_likes !== false
    : (notificationType === "comment" || notificationType === "reply") ? preferences.notify_comments !== false
    : notificationType === "message" ? preferences.notify_messages !== false
    : notificationType === "community" ? preferences.notify_community_updates !== false
    : true;
  if (!pushEnabled) return json(200, { sent: 0, skipped: "push preference disabled" });

  const titleByType: Record<string, string> = { like: "New like", comment: "New comment", reply: "New reply", follow: "New connection", connection_request: "Connection request", connection_request_accepted: "Connection request approved", message_request: "Message request", message_request_accepted: "Message request accepted", message: "New message", community: "Community update" };
  const title = titleByType[String(record.type || "")] || "Skillect update";
  const body = String(record.message || "You have new activity on Skillect").slice(0, 240);
  let sent = 0;
  let failed = 0;
  for (const row of tokenRows) {
    const token = String(row.fcm_token || "");
    if (!token) continue;
    const response = await fetch(
      "https://fcm.googleapis.com/v1/projects/" + encodeURIComponent(account.project_id) + "/messages:send",
      {
        method: "POST",
        headers: { Authorization: "Bearer " + accessToken, "Content-Type": "application/json" },
        body: JSON.stringify({
          message: {
            token,
            data: {
              notification_id: String(record.id),
              actor_id: String(record.actor_id || ""),
              type: String(record.type || "community"),
              title,
              body,
              entity_id: String(record.entity_id || ""),
              entity_type: String(record.entity_type || ""),
            },
            android: { priority: "HIGH" },
          },
        }),
      },
    );
    if (response.ok) { sent++; continue; }
    failed++;
    let errorCode = "";
    try { errorCode = String((await response.json())?.error?.status || ""); } catch { /* no-op */ }
    if (errorCode === "UNREGISTERED") {
      await fetch(base + "/rest/v1/user_device_tokens?fcm_token=eq." + encodeURIComponent(token), {
        method: "DELETE", headers,
      });
    }
  }
  return json(200, { sent, failed });
});
