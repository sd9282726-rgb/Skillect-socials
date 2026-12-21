import { S3Client, DeleteObjectCommand, HeadObjectCommand, GetObjectCommand } from "npm:@aws-sdk/client-s3@3.750.0";
import { getSupabaseAdminKey } from "../_shared/supabase-admin-key.ts";
import { getSignedUrl } from "npm:@aws-sdk/s3-request-presigner@3.750.0";

const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type, x-client-info",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};
const json = (status: number, body: Record<string, unknown>) =>
  new Response(JSON.stringify(body), { status, headers: { ...cors, "Content-Type": "application/json", "Cache-Control": "no-store" } });

function b2Client() {
  const endpoint = Deno.env.get("B2_ENDPOINT");
  const region = Deno.env.get("B2_REGION");
  const accessKeyId = Deno.env.get("B2_APPLICATION_KEY_ID");
  const secretAccessKey = Deno.env.get("B2_APPLICATION_KEY");
  const bucket = Deno.env.get("B2_BUCKET_NAME");
  if (!endpoint || !region || !accessKeyId || !secretAccessKey || bucket !== "skillect-media") {
    throw new Error("B2 is not configured");
  }
  return {
    bucket,
    client: new S3Client({ region, endpoint, forcePathStyle: true, credentials: { accessKeyId, secretAccessKey } }),
  };
}

const adminHeaders = (key: string) => ({ apikey: key, Authorization: "Bearer " + key });

function isAtLeast16(value: unknown, now: Date = new Date()): boolean {
  if (typeof value !== "string") return false;
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(value);
  if (!match) return false;
  const year = Number(match[1]), month = Number(match[2]), day = Number(match[3]);
  const birth = new Date(Date.UTC(year, month - 1, day));
  if (birth.getUTCFullYear() !== year || birth.getUTCMonth() !== month - 1 || birth.getUTCDate() !== day) return false;
  let age = now.getUTCFullYear() - year;
  if (now.getUTCMonth() < month - 1 || (now.getUTCMonth() === month - 1 && now.getUTCDate() < day)) age--;
  return age >= 16 && birth.getTime() <= now.getTime();
}

Deno.serve(async (request: Request) => {
  if (request.method === "OPTIONS") return new Response("ok", { headers: cors });
  if (request.method !== "POST") return json(405, { error: "Method not allowed" });
  const base = Deno.env.get("SUPABASE_URL");
  const anon = Deno.env.get("SUPABASE_ANON_KEY");
  const service = getSupabaseAdminKey();
  const sightUser = Deno.env.get("SIGHTENGINE_API_USER") || "";
  const sightSecret = Deno.env.get("SIGHTENGINE_API_SECRET") || "";
  if (!base || !anon || !service) return json(503, { error: "Video upload service is not configured" });
  const authorization = request.headers.get("Authorization");
  if (!authorization?.startsWith("Bearer ")) return json(401, { error: "Sign in to publish a video" });
  const auth = await fetch(base + "/auth/v1/user", { headers: { apikey: anon, Authorization: authorization } });
  if (!auth.ok) return json(401, { error: "Invalid session" });
  const user = await auth.json();
  const userId = user?.id as string | undefined;
  if (!userId) return json(401, { error: "Invalid session" });

  // Enforce Skillect's 16+ community eligibility on the server. The service-role
  // submission path bypasses client RLS, so onboarding and DOB must be checked here.
  const profileResponse = await fetch(
    base + "/rest/v1/profiles?select=id,onboarded,date_of_birth&id=eq." + encodeURIComponent(userId) + "&limit=1",
    { headers: adminHeaders(service) },
  );
  if (!profileResponse.ok) return json(503, { error: "Could not verify profile eligibility" });
  const profiles = await profileResponse.json();
  const profile = Array.isArray(profiles) ? profiles[0] : null;
  if (!profile?.onboarded || !isAtLeast16(profile.date_of_birth)) {
    return json(403, { error: "Complete an eligible 16+ profile before publishing videos" });
  }

  const account = await fetch(base + "/rest/v1/account_enforcements?select=status&user_id=eq." + encodeURIComponent(userId) + "&limit=1", { headers: adminHeaders(service) });
  if (!account.ok) return json(503, { error: "Could not verify account status" });
  if ((await account.json()).length) return json(403, { error: "This account is restricted" });

  let input: Record<string, unknown>;
  try { input = await request.json(); } catch { return json(400, { error: "Expected JSON body" }); }
  const storagePath = input.storage_path;
  const storageProvider = String(input.storage_provider ?? "supabase");
  const caption = String(input.content ?? "").trim();
  const tags = Array.isArray(input.tags)
    ? input.tags.map((item: unknown) => String(item).trim().replace(/^#/, "").slice(0, 30)).filter(Boolean).slice(0, 10)
    : [];
  const category = String(input.category || "").trim().slice(0, 64);
  const communityId = typeof input.community_id === "string" ? input.community_id.trim() : "";
  let privateCommunity = false;
  if (communityId) {
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(communityId)) return json(400, { error: "Invalid community" });
    try {
      const communityResponse = await fetch(base + "/rest/v1/communities?select=id,is_private&id=eq." + encodeURIComponent(communityId) + "&limit=1", { headers: adminHeaders(service) });
      if (!communityResponse.ok) {
        console.error("video_community_lookup_failed", { stage: "community_lookup", http_status: communityResponse.status });
        return json(503, { error: "Could not verify the selected community. Please try again.", code: "COMMUNITY_LOOKUP_FAILED" });
      }
      const communities = await communityResponse.json();
      if (!communities[0]) return json(404, { error: "Selected community no longer exists. Choose another community.", code: "COMMUNITY_NOT_FOUND" });
      privateCommunity = Boolean(communities[0].is_private);
      const membershipResponse = await fetch(base + "/rest/v1/community_members?select=id&community_id=eq." + encodeURIComponent(communityId) + "&user_id=eq." + encodeURIComponent(userId) + "&status=eq.active&limit=1", { headers: adminHeaders(service) });
      const memberships = membershipResponse.ok ? await membershipResponse.json() : [];
      if (!memberships.length) return json(403, { error: "Join this community before sharing media" });
    } catch {
      return json(503, { error: "Could not verify community access" });
    }
  }
  const textForScreening = [caption, category, ...tags].filter(Boolean).join("\n");
  if (storageProvider !== "b2" || typeof storagePath !== "string" || !storagePath.startsWith(userId + "/posts/") || storagePath.includes("..") || storagePath.startsWith("/")) return json(400, { error: "Invalid video storage path" });
  const extension = storagePath.split(".").pop()?.toLowerCase();
  const mimeByExt: Record<string, string> = { mp4: "video/mp4", webm: "video/webm", mov: "video/quicktime" };
  if (!extension || !mimeByExt[extension] || caption.length > 5000) return json(415, { error: "Use MP4, WebM or MOV video and a caption up to 5,000 characters" });

  const captionCheck = await fetch(base + "/functions/v1/moderate-text", {
    method: "POST",
    headers: { apikey: anon, Authorization: authorization, "Content-Type": "application/json" },
    body: JSON.stringify({ type: "media_caption", content: textForScreening }),
  });
  const captionDecision = captionCheck.ok ? await captionCheck.json().catch(() => null) : null;
  if (captionCheck.ok && captionDecision && !["approved", "pending_review"].includes(captionDecision?.status)) {
    return json(captionCheck.status || 400, { error: captionDecision?.error || "The caption was rejected by the safety check." });
  }
  if (!captionCheck.ok || !captionDecision) {
    // Technical screening outage: do not block the video. Video moderation follows
    // the fail-open policy, while any explicit unsafe result still blocks publication.
    console.warn("video_caption_screening_unavailable", { http_status: captionCheck.status });
  }

  let b2;
  try { b2 = b2Client(); } catch { return json(503, { error: "Backblaze storage is not configured" }); }
  let head;
  let headError: unknown = null;
  // B2 object visibility can briefly lag the successful PUT response. Retry
  // transient missing-object responses before deciding the upload is absent.
  for (const delayMs of [0, 400, 900]) {
    if (delayMs) await new Promise((resolve) => setTimeout(resolve, delayMs));
    try {
      head = await b2.client.send(new HeadObjectCommand({ Bucket: b2.bucket, Key: storagePath }));
      headError = null;
      break;
    } catch (error) {
      headError = error;
      const status = (error as { $metadata?: { httpStatusCode?: number } })?.$metadata?.httpStatusCode;
      const code = String((error as { name?: string; Code?: string })?.Code || (error as { name?: string })?.name || "");
      console.error("video_upload_verification_failed", {
        stage: "b2_head_object",
        http_status: status ?? null,
        error_code: code.slice(0, 80),
        attempt: delayMs === 0 ? 1 : delayMs === 400 ? 2 : 3,
      });
      // Retry only missing-object and transient server responses. Access
      // denial is a bucket-key permission/configuration problem, not a 404.
      if (status !== 404 && status !== 500 && status !== 502 && status !== 503 && status !== 504 &&
          code !== "NotFound" && code !== "NoSuchKey") break;
    }
  }
  if (!head) {
    const status = (headError as { $metadata?: { httpStatusCode?: number } })?.$metadata?.httpStatusCode;
    const code = String((headError as { name?: string; Code?: string })?.Code || (headError as { name?: string })?.name || "");
    if (status === 404 || code === "NotFound" || code === "NoSuchKey") {
      return json(404, { error: "Uploaded video file was not found in Backblaze. Please retry the upload.", code: "VIDEO_OBJECT_NOT_FOUND" });
    }
    if (status === 403 || code === "AccessDenied") {
      return json(503, { error: "Backblaze can accept uploads but cannot verify or read them. Check the B2 application key readFiles permission.", code: "B2_READ_PERMISSION_REQUIRED" });
    }
    return json(503, { error: "Backblaze could not verify the uploaded video. Please retry.", code: "B2_VERIFY_FAILED" });
  }
  const fileSize = Number(head.ContentLength || 0);
  if (fileSize > 50 * 1024 * 1024) return json(413, { error: "Video must be 50 MB or smaller" });
  if (fileSize === 0) return json(400, { error: "The uploaded video is empty or could not be checked" });
  if (head.ContentType && head.ContentType !== mimeByExt[extension]) return json(415, { error: "Video content type does not match its file extension" });
  const mediaValue = "b2://" + storagePath;
  const streamUrl = await getSignedUrl(
    b2.client,
    new GetObjectCommand({ Bucket: b2.bucket, Key: storagePath }),
    { expiresIn: 3600 },
  );
  const callbackToken = crypto.randomUUID() + crypto.randomUUID();
  const assetResponse = await fetch(base + "/rest/v1/media_assets", {
    method: "POST",
    headers: { ...adminHeaders(service), "Content-Type": "application/json", Prefer: "return=representation" },
    body: JSON.stringify({
      owner_id: userId, community_id: communityId || null, storage_path: mediaValue, public_url: mediaValue,
      status: "pending", provider: "sightengine-video-background", media_type: "video",
      mime_type: mimeByExt[extension], post_content: caption, post_id: null,
      callback_token: callbackToken, reviewed_at: null, decision_reason: "Pending automatic video screening",
    }),
  });
  const assetRows = assetResponse.ok ? await assetResponse.json() : [];
  const assetId = typeof assetRows[0]?.id === "string" ? assetRows[0].id : null;
  if (!assetId) {
    // Keep the upload intact and continue publishing. Moderation bookkeeping
    // will be retried asynchronously and must not surface as a posting error.
    console.error("submit-video-post moderation asset creation deferred", { http_status: assetResponse.status });
  }

  const postResponse = await fetch(base + "/rest/v1/posts?select=id", {
    method: "POST",
    headers: { ...adminHeaders(service), "Content-Type": "application/json", Prefer: "return=representation" },
    body: JSON.stringify({
      author_id: userId,
      content: caption,
      image_url: mediaValue,
      media_type: "video",
      post_type: "video",
      media_urls: [mediaValue],
      media_types: ["video"],
      tags,
      ...(category ? { category } : {}),
      ...(communityId ? { community_id: communityId } : {}),
      // Publish immediately; the backend safety review runs asynchronously.
      moderation_hidden: false,
    }),
  });
  const postRows = postResponse.ok ? await postResponse.json() : [];
  if (!postResponse.ok || !postRows[0]?.id) {
    if (assetId) await fetch(base + "/rest/v1/media_assets?id=eq." + assetId, { method: "DELETE", headers: adminHeaders(service) });
    await b2.client.send(new DeleteObjectCommand({ Bucket: b2.bucket, Key: storagePath })).catch(() => undefined);
    return json(503, { error: "Video is held safely but the post could not be created" });
  }
  const postId = postRows[0].id;
  if (!assetId) {
    EdgeRuntime.waitUntil((async () => {
      for (const delayMs of [500, 1500, 4000, 10000, 20000]) {
        await new Promise((resolve) => setTimeout(resolve, delayMs));
        const retryAsset = await fetch(base + "/rest/v1/media_assets", {
          method: "POST",
          headers: { ...adminHeaders(service), "Content-Type": "application/json", Prefer: "return=representation" },
          body: JSON.stringify({
            owner_id: userId, community_id: communityId || null, storage_path: mediaValue, public_url: mediaValue,
            post_id: postId, status: "pending", provider: "sightengine-video-background",
            media_type: "video", mime_type: mimeByExt[extension], post_content: caption,
            callback_token: callbackToken, reviewed_at: null, decision_reason: "Background review record creation retry",
          }),
        });
        const retryRows = retryAsset.ok ? await retryAsset.json() : [];
        const retryId = typeof retryRows[0]?.id === "string" ? retryRows[0].id : null;
        if (retryId) {
          await startVideoScreening(base, service, sightUser, sightSecret, streamUrl, callbackToken, postId, retryId);
          return;
        }
        console.error("submit-video-post moderation asset retry failed", { post_id: postId, http_status: retryAsset.status });
      }
    })());
    return json(201, { status: "published", post_id: postId, message: "Your video is published. Background safety review will continue." });
  }

  const linked = await fetch(base + "/rest/v1/media_assets?id=eq." + assetId, {
    method: "PATCH",
    headers: { ...adminHeaders(service), "Content-Type": "application/json", Prefer: "return=minimal" },
    body: JSON.stringify({ post_id: postId }),
  });
  if (!linked.ok) {
    console.error("video_moderation_asset_link_failed; post remains published", { post_id: postId, http_status: linked.status });
    EdgeRuntime.waitUntil((async () => {
      for (const delayMs of [250, 750, 1500, 3000]) {
        await new Promise((resolve) => setTimeout(resolve, delayMs));
        const retry = await fetch(base + "/rest/v1/media_assets?id=eq." + assetId, {
          method: "PATCH",
          headers: { ...adminHeaders(service), "Content-Type": "application/json", Prefer: "return=minimal" },
          body: JSON.stringify({ post_id: postId }),
        });
        if (retry.ok) {
          await startVideoScreening(base, service, sightUser, sightSecret, streamUrl, callbackToken, postId, assetId);
          return;
        }
      }
      console.error("video_moderation_asset_link_retry_exhausted", { post_id: postId, asset_id: assetId });
    })());
    return json(201, { status: "published", post_id: postId, message: "Your video is published. Background safety review will continue." });
  }

  EdgeRuntime.waitUntil(startVideoScreening(base, service, sightUser, sightSecret, streamUrl, callbackToken, postId, assetId));
  return json(201, {
    status: "published",
    post_id: postId,
    message: "Your video is published. Background safety review is running; inappropriate content will be removed if detected."
  });

});

async function startVideoScreening(
  base: string,
  service: string,
  sightUser: string,
  sightSecret: string,
  streamUrl: string,
  callbackToken: string,
  postId: string,
  assetId: string,
) {
  if (!sightUser || !sightSecret) {
    console.error("video_screening_unavailable", {
      stage: "configuration",
      api_user_present: Boolean(sightUser),
      api_secret_present: Boolean(sightSecret),
    });
    await publishAfterTechnicalFailure(base, service, postId, assetId, "Automated video screening is not configured; published under the technical-failure policy");
    return;
  }
  const callbackUrl = base + "/functions/v1/media-moderation-callback?token=" + encodeURIComponent(callbackToken);
  const params = new URLSearchParams({
    stream_url: streamUrl,
    models: "nudity-2.1",
    callback_url: callbackUrl,
    api_user: sightUser,
    api_secret: sightSecret,
  });
  try {
    const response = await fetch("https://api.sightengine.com/1.0/video/check.json", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: params,
    });
    const submitted = await response.json().catch(() => ({}));
    console.info("video_screening_provider_response", {
      stage: "sightengine_video_check",
      http_status: response.status,
      provider_status: typeof submitted?.status === "string" ? submitted.status : "missing",
      provider_error_code: typeof submitted?.error?.code === "string" ? submitted.error.code.slice(0, 80) : undefined,
      provider_error_message: typeof submitted?.error?.message === "string" ? submitted.error.message.slice(0, 180) : undefined,
      media_id_present: Boolean(submitted?.media?.id),
    });
    if (!response.ok || submitted?.status !== "success" || !submitted?.media?.id) {
      throw new Error("Video screening could not be started");
    }
    const saved = await fetch(base + "/rest/v1/media_assets?id=eq." + assetId, {
      method: "PATCH",
      headers: { ...adminHeaders(service), "Content-Type": "application/json", Prefer: "return=minimal" },
      body: JSON.stringify({
        provider_reference: submitted.media.id,
        decision_reason: "Video received; automated screening is running",
      }),
    });
    if (!saved.ok) throw new Error("Could not save screening status");
  } catch (error) {
    console.error("video_screening_start_failed", {
      stage: "sightengine_video_check",
      error_name: error instanceof Error ? error.name : "UnknownError",
    });
    await publishAfterTechnicalFailure(
      base,
      service,
      postId,
      assetId,
      "Automated video screening could not start; published under the technical-failure policy",
    );
  }
}

async function publishAfterTechnicalFailure(base: string, service: string, postId: string, assetId: string, reason: string) {
  // Explicit policy: infrastructure/provider errors are not content violations.
  // Keep the asset pending; the playback resolver permits published media during review.
  const assetResult = await fetch(base + "/rest/v1/media_assets?id=eq." + assetId, {
    method: "PATCH",
    headers: { ...adminHeaders(service), "Content-Type": "application/json", Prefer: "return=minimal" },
    body: JSON.stringify({ status: "pending", reviewed_at: null, callback_token: null, decision_reason: reason }),
  });
  if (!assetResult.ok) {
    console.error("video_technical_failure_asset_update_failed; post remains published", { asset_update_ok: false });
    return;
  }
  // The post was already made visible before screening started. A provider outage
  // only records the technical failure; it never changes post visibility.
}
