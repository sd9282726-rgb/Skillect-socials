import { getSupabaseAdminKey } from "../_shared/supabase-admin-key.ts";

import { S3Client, DeleteObjectCommand, HeadObjectCommand, GetObjectCommand } from "npm:@aws-sdk/client-s3@3.750.0";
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

Deno.serve(async (request: Request) => {
  if (request.method === "OPTIONS") return new Response("ok", { headers: cors });
  if (request.method !== "POST") return json(405, { error: "Method not allowed" });
  const base = Deno.env.get("SUPABASE_URL");
  const anon = Deno.env.get("SUPABASE_ANON_KEY");
  const service = getSupabaseAdminKey();
  if (!base || !anon || !service) return json(503, { error: "Video upload service is not configured" });
  const authorization = request.headers.get("Authorization");
  if (!authorization?.startsWith("Bearer ")) return json(401, { error: "Sign in to publish a video" });
  const auth = await fetch(base + "/auth/v1/user", { headers: { apikey: anon, Authorization: authorization } });
  if (!auth.ok) return json(401, { error: "Invalid session" });
  const user = await auth.json();
  const userId = user?.id as string | undefined;
  if (!userId) return json(401, { error: "Invalid session" });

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
  const captionDecision = captionCheck.ok ? await captionCheck.json() : null;
  if (!captionCheck.ok || !["approved", "pending_review"].includes(captionDecision?.status)) {
    return json(captionCheck.status || 503, { error: captionDecision?.error || "Caption safety screening failed. Nothing was published." });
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
  const assetResponse = await fetch(base + "/rest/v1/media_assets", {
    method: "POST",
    headers: { ...adminHeaders(service), "Content-Type": "application/json", Prefer: "return=representation" },
    body: JSON.stringify({
      owner_id: userId, community_id: communityId || null, storage_path: mediaValue, public_url: mediaValue,
      status: "pending", provider: "gemini-video-auto", media_type: "video",
      mime_type: mimeByExt[extension], post_content: caption, post_id: null,
      reviewed_at: null, decision_reason: "Held hidden; automatic Gemini video review queued",
    }),
  });
  const assetRows = assetResponse.ok ? await assetResponse.json() : [];
  if (!assetResponse.ok || !assetRows[0]?.id) {
    await b2.client.send(new DeleteObjectCommand({ Bucket: b2.bucket, Key: storagePath })).catch(() => undefined);
    return json(503, { error: "Video is held safely but its moderation record could not be created" });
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
      // Keep the video invisible until automated screening passes or a moderator approves it.
      moderation_hidden: true,
    }),
  });
  const postRows = postResponse.ok ? await postResponse.json() : [];
  if (!postResponse.ok || !postRows[0]?.id) {
    await fetch(base + "/rest/v1/media_assets?id=eq." + assetRows[0].id, { method: "DELETE", headers: adminHeaders(service) });
    await b2.client.send(new DeleteObjectCommand({ Bucket: b2.bucket, Key: storagePath })).catch(() => undefined);
    return json(503, { error: "Video is held safely but the post could not be created" });
  }
  const postId = postRows[0].id;
  const linked = await fetch(base + "/rest/v1/media_assets?id=eq." + assetRows[0].id, {
    method: "PATCH",
    headers: { ...adminHeaders(service), "Content-Type": "application/json", Prefer: "return=minimal" },
    body: JSON.stringify({ post_id: postId }),
  });
  if (!linked.ok) {
    return json(503, { error: "Video is being held hidden because its moderation record could not be linked. It has been flagged for moderator review." });
  }

  EdgeRuntime.waitUntil(fetch(base + "/functions/v1/auto-moderate-video", {
    method: "POST", headers: { ...adminHeaders(service), "Content-Type": "application/json" },
    body: JSON.stringify({
      post_id: postId,
      asset_id: assetRows[0].id,
      video_url: streamUrl,
      mime_type: mimeByExt[extension],
      caption_pending_review: captionDecision.status === "pending_review",
    }),
  }).then(async (response) => {
    if (!response.ok) console.error("automatic_video_moderation_failed", { http_status: response.status, post_id: postId });
  }).catch((error) => console.error("automatic_video_moderation_failed", { error_name: error instanceof Error ? error.name : "UnknownError", post_id: postId })));
  return json(202, { status: "pending_review", post_id: postId, message: "Your video was uploaded and is being checked. It will appear after it passes safety review or a moderator approves it." });

});

