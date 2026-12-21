import { getSupabaseAdminKey } from "../_shared/supabase-admin-key.ts";
import { S3Client, DeleteObjectCommand, PutObjectCommand } from "npm:@aws-sdk/client-s3@3.750.0";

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
const adminHeaders = (key: string) => ({ apikey: key, Authorization: "Bearer " + key });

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

Deno.serve(async (request: Request) => {
  let stage = "request_validation";
  try {
  if (request.method === "OPTIONS") return new Response("ok", { headers: cors });
  if (request.method !== "POST") return json(405, { error: "Method not allowed" });

  stage = "configuration";
  const base = Deno.env.get("SUPABASE_URL");
  const anon = Deno.env.get("SUPABASE_ANON_KEY");
  const service = getSupabaseAdminKey();
  const sightUser = Deno.env.get("SIGHTENGINE_API_USER") || "";
  const sightSecret = Deno.env.get("SIGHTENGINE_API_SECRET") || "";
  if (!base || !anon || !service) return json(503, { error: "Media upload service is not configured" });

  const authorization = request.headers.get("Authorization");
  if (!authorization?.startsWith("Bearer ")) return json(401, { error: "Authentication required" });
  stage = "auth_verification";
  const auth = await fetch(base + "/auth/v1/user", { headers: { apikey: anon, Authorization: authorization } });
  if (!auth.ok) return json(401, { error: "Invalid session" });
  const user = await auth.json();
  const userId = user?.id as string | undefined;
  if (!userId) return json(401, { error: "Invalid session" });

  stage = "account_enforcement";
  const bansResponse = await fetch(
    base + "/rest/v1/account_enforcements?select=status&user_id=eq." + encodeURIComponent(userId) + "&limit=1",
    { headers: adminHeaders(service) },
  );
  if (!bansResponse.ok) {
    console.error("moderate-media account check failed", { stage, upstream_status: bansResponse.status });
    return json(503, { error: "Could not verify account status" });
  }
  if ((await bansResponse.json()).length) return json(403, { error: "This account is restricted" });

  let form: FormData;
  stage = "multipart_parse";
  try { form = await request.formData(); } catch { return json(400, { error: "Expected multipart form data" }); }
  const file = form.get("file");
  const caption = String(form.get("content") ?? "").trim();
  const communityId = String(form.get("community_id") || "").trim();
  if (!(file instanceof File)) return json(400, { error: "A file field is required" });

  let privateCommunity = false;
  if (communityId) {
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(communityId)) {
      return json(400, { error: "Invalid community" });
    }
    try {
      stage = "community_access";
      const communityResponse = await fetch(
        base + "/rest/v1/communities?select=id,is_private&id=eq." + encodeURIComponent(communityId) + "&limit=1",
        { headers: adminHeaders(service) },
      );
      if (!communityResponse.ok) {
        console.error("moderate-media community lookup failed", { stage, upstream_status: communityResponse.status });
        return json(503, { error: "Could not verify community access" });
      }
      const communities = await communityResponse.json();
      if (!communities[0]) return json(404, { error: "Community not found" });
      privateCommunity = Boolean(communities[0].is_private);
      const membershipResponse = await fetch(
        base + "/rest/v1/community_members?select=id&community_id=eq." + encodeURIComponent(communityId) +
          "&user_id=eq." + encodeURIComponent(userId) + "&status=eq.active&limit=1",
        { headers: adminHeaders(service) },
      );
      const memberships = membershipResponse.ok ? await membershipResponse.json() : [];
      if (!memberships.length) return json(403, { error: "Join this community before sharing media" });
    } catch (error) {
      console.error("moderate-media community check failed", {
        stage,
        error_name: error instanceof Error ? error.name : "UnknownError",
      });
      return json(503, { error: "Could not verify community access" });
    }
  }

  let tags: string[] = [];
  try {
    const parsed = JSON.parse(String(form.get("tags") || "[]"));
    if (!Array.isArray(parsed)) return json(400, { error: "Tags must be a list" });
    tags = parsed.map((item) => String(item).trim().replace(/^#/, "").slice(0, 30)).filter(Boolean).slice(0, 10);
  } catch { return json(400, { error: "Invalid tags" }); }
  const category = String(form.get("category") || "").trim().slice(0, 64);
  const allowed = new Set(["image/jpeg", "image/png", "image/webp", "image/heic", "image/heif"]);
  if (!allowed.has(file.type)) return json(415, { error: "Unsupported image type" });
  if (file.size < 1 || file.size > 12 * 1024 * 1024 || caption.length > 5000) {
    return json(413, { error: "Image must be 12 MB or smaller and caption no longer than 5,000 characters" });
  }

  const extension = file.type === "image/jpeg" ? "jpg" : file.type.split("/")[1];
  const objectKey = userId + "/posts/" + crypto.randomUUID() + "." + extension;
  let storage;
  stage = "b2_client_initialization";
  try {
    storage = b2Client();
  } catch (error) {
    console.error("moderate-media B2 client initialization failed", {
      stage,
      error_name: error instanceof Error ? error.name : "UnknownError",
    });
    return json(503, { error: "Backblaze storage is not configured" });
  }
  stage = "b2_put_object";
  try {
    await storage.client.send(new PutObjectCommand({
      Bucket: storage.bucket,
      Key: objectKey,
      Body: new Uint8Array(await file.arrayBuffer()),
      ContentType: file.type,
      ContentLength: file.size,
    }));
  } catch (error) {
    console.error("moderate-media B2 object upload failed", {
      stage,
      error_name: error instanceof Error ? error.name : "UnknownError",
    });
    return json(502, { error: "Could not save image to private media storage" });
  }

  const mediaRef = "b2://" + objectKey;
  stage = "media_asset_create";
  const assetResponse = await fetch(base + "/rest/v1/media_assets", {
    method: "POST",
    headers: { ...adminHeaders(service), "Content-Type": "application/json", Prefer: "return=representation" },
    body: JSON.stringify({
      owner_id: userId,
      community_id: communityId || null,
      storage_path: mediaRef,
      public_url: mediaRef,
      post_id: null,
      status: "pending",
      provider: "sightengine-optional-background",
      media_type: "image",
      mime_type: file.type,
      post_content: caption,
      decision_reason: "Waiting for automated image screening",
      reviewed_at: null,
    }),
  });
  const assets = assetResponse.ok ? await assetResponse.json() : [];
  const assetId = typeof assets[0]?.id === "string" ? assets[0].id : null;
  if (!assetId) {
    // Moderation bookkeeping is retried in the background. It must never turn
    // a successful media upload into a user-facing publishing failure.
    console.error("moderate-media asset record creation deferred", {
      stage,
      upstream_status: assetResponse.status,
    });
  }

  stage = "post_create";
  const postResponse = await fetch(base + "/rest/v1/posts?select=id", {
    method: "POST",
    headers: { ...adminHeaders(service), "Content-Type": "application/json", Prefer: "return=representation" },
    body: JSON.stringify({
      author_id: userId,
      content: caption,
      image_url: mediaRef,
      media_type: "image",
      media_urls: [mediaRef],
      media_types: ["image"],
      tags,
      ...(category ? { category } : {}),
      ...(communityId ? { community_id: communityId } : {}),
      moderation_hidden: false,
    }),
  });
  const postRows = postResponse.ok ? await postResponse.json() : [];
  if (!postResponse.ok || !postRows[0]?.id) {
    console.error("moderate-media post creation failed", {
      stage,
      upstream_status: postResponse.status,
      returned_record: Boolean(postRows[0]?.id),
    });
    await fetch(base + "/rest/v1/media_assets?id=eq." + assets[0].id, { method: "DELETE", headers: adminHeaders(service) });
    await storage.client.send(new DeleteObjectCommand({ Bucket: storage.bucket, Key: objectKey })).catch(() => undefined);
    return json(503, { error: "Image is safely held but the post could not be created" });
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
            owner_id: userId, community_id: communityId || null, storage_path: mediaRef, public_url: mediaRef,
            post_id: postId, status: "pending", provider: "sightengine-optional-background",
            media_type: "image", mime_type: file.type, post_content: caption,
            decision_reason: "Background review record creation retry", reviewed_at: null,
          }),
        });
        const retryRows = retryAsset.ok ? await retryAsset.json() : [];
        const retryId = typeof retryRows[0]?.id === "string" ? retryRows[0].id : null;
        if (retryId) {
          await moderateImage(base, service, sightUser, sightSecret, file, objectKey, storage.bucket, postId, retryId,
            userId, communityId, privateCommunity);
          return;
        }
        console.error("moderate-media asset record retry failed", { post_id: postId, http_status: retryAsset.status });
      }
    })());
    return json(201, { status: "published", post_id: postId, message: "Your image is published. Background safety review will continue." });
  }

  stage = "media_asset_link";
  const linked = await fetch(base + "/rest/v1/media_assets?id=eq." + assetId, {
    method: "PATCH",
    headers: { ...adminHeaders(service), "Content-Type": "application/json", Prefer: "return=minimal" },
    body: JSON.stringify({ post_id: postId }),
  });
  if (!linked.ok) {
    console.error("moderate-media asset link failed; post remains published for background moderation", { stage, upstream_status: linked.status });
    EdgeRuntime.waitUntil(retryImageAssetLink(base, service, assetId, postId, async () => {
      await moderateImage(base, service, sightUser, sightSecret, file, objectKey, storage.bucket, postId, assetId,
        userId, communityId, privateCommunity);
    }));
    return json(201, { status: "published", post_id: postId, message: "Your image is published. Background safety review will continue." });
  }

  EdgeRuntime.waitUntil(moderateImage(
    base, service, sightUser, sightSecret, file, objectKey, storage.bucket, postId, assetId,
    userId, communityId, privateCommunity,
  ));
  return json(201, {
    status: "published",
    post_id: postId,
    message: "Your image is published. Background safety review is running.",
  });
  } catch (error) {
    console.error("moderate-media request failed", {
      stage,
      error_name: error instanceof Error ? error.name : "UnknownError",
    });
    return json(503, { error: "Media upload could not be completed" });
  }
});

async function retryImageAssetLink(
  base: string, service: string, assetId: string, postId: string, runReview: () => Promise<void>,
) {
  for (const delayMs of [250, 750, 1500, 3000]) {
    await new Promise((resolve) => setTimeout(resolve, delayMs));
    const linked = await fetch(base + "/rest/v1/media_assets?id=eq." + assetId, {
      method: "PATCH",
      headers: { ...adminHeaders(service), "Content-Type": "application/json", Prefer: "return=minimal" },
      body: JSON.stringify({ post_id: postId }),
    });
    if (linked.ok) { await runReview(); return; }
  }
  console.error("image_moderation_asset_link_retry_exhausted", { post_id: postId, asset_id: assetId });
}

async function moderateImage(
  base: string,
  service: string,
  sightUser: string,
  sightSecret: string,
  file: File,
  objectKey: string,
  bucket: string,
  postId: string,
  assetId: string,
  userId: string,
  communityId: string,
  initiallyPrivate: boolean,
) {
  const admin = adminHeaders(service);
  let screeningStage = "configuration";
  try {
    const storage = b2Client();
    if (!sightUser || !sightSecret) {
      console.error("moderate-media Sightengine configuration missing", {
        stage: screeningStage,
        api_user_present: Boolean(sightUser),
        api_secret_present: Boolean(sightSecret),
      });
      throw new Error("Sightengine configuration missing");
    }
    const scanForm = new FormData();
    scanForm.append("media", file, file.name || "upload");
    scanForm.append("models", "nudity-2.1");
    scanForm.append("api_user", sightUser);
    scanForm.append("api_secret", sightSecret);
    screeningStage = "sightengine_request";
    const response = await fetch("https://api.sightengine.com/1.0/check.json", { method: "POST", body: scanForm });
    screeningStage = "sightengine_response";
    const scan = await response.json();
    console.info("moderate-media Sightengine response", {
      stage: screeningStage,
      http_status: response.status,
      provider_status: typeof scan?.status === "string" ? scan.status : "missing",
      provider_error_code: typeof scan?.error?.code === "string" ? scan.error.code : undefined,
      nudity_result_present: Boolean(scan?.nudity),
    });
    if (!response.ok || scan?.status !== "success" || !scan?.nudity) throw new Error("Screening provider returned no usable result");
    const n = scan.nudity;
    const violation = Number(n.sexual_activity ?? 0) >= 0.02 ||
      Number(n.sexual_display ?? 0) >= 0.02 ||
      Number(n.erotica ?? 0) >= 0.05 ||
      Number(n.very_suggestive ?? 0) >= 0.15;
    if (violation) {
      const hidden = await fetch(base + "/rest/v1/posts?id=eq." + postId, {
        method: "PATCH", headers: { ...admin, "Content-Type": "application/json" },
        body: JSON.stringify({ moderation_hidden: true }),
      });
      if (!hidden.ok) throw new Error("Could not hide the post after an explicit content violation");
      try {
        await storage.client.send(new DeleteObjectCommand({ Bucket: bucket, Key: objectKey }));
      } catch (error) {
        // Rejected assets are no longer playable; log storage cleanup for retry.
        console.error("rejected_image_object_cleanup_failed", {
          error_name: error instanceof Error ? error.name : "UnknownError",
        });
      }
      const rejected = await fetch(base + "/rest/v1/media_assets?id=eq." + assetId, {
        method: "PATCH", headers: { ...admin, "Content-Type": "application/json" },
        body: JSON.stringify({
          status: "rejected",
          reviewed_at: new Date().toISOString(),
          decision_reason: "Automated screening flagged sexual or highly suggestive content",
        }),
      });
      if (rejected.ok) {
        const notified = await fetch(base + "/rest/v1/notifications", {
          method: "POST",
          headers: { ...admin, "Content-Type": "application/json", Prefer: "return=minimal" },
          body: JSON.stringify({
            user_id: userId,
            actor_id: null,
            type: "moderation_removed",
            entity_type: "post",
            entity_id: postId,
            message: "Your photo was removed because it was found to contain inappropriate content.",
          }),
        });
        if (!notified.ok) console.error("image_moderation_notification_failed", { http_status: notified.status });
      }
      return;
    }

    let keepPrivate = initiallyPrivate;
    if (communityId) {
      const currentCommunity = await fetch(
        base + "/rest/v1/communities?select=is_private&id=eq." + encodeURIComponent(communityId) + "&limit=1",
        { headers: admin },
      );
      const communityRows = currentCommunity.ok ? await currentCommunity.json() : [];
      if (!communityRows[0]) throw new Error("Community no longer exists");
      keepPrivate = keepPrivate || Boolean(communityRows[0].is_private);
      const membershipResponse = await fetch(
        base + "/rest/v1/community_members?select=id&community_id=eq." + encodeURIComponent(communityId) +
          "&user_id=eq." + encodeURIComponent(userId) + "&status=eq.active&limit=1",
        { headers: admin },
      );
      const memberships = membershipResponse.ok ? await membershipResponse.json() : [];
      if (!memberships.length) throw new Error("Uploader is no longer an active community member");
    }

    screeningStage = "save_approval";
    const approved = await fetch(base + "/rest/v1/media_assets?id=eq." + assetId, {
      method: "PATCH",
      headers: { ...admin, "Content-Type": "application/json", Prefer: "return=minimal" },
      body: JSON.stringify({
        storage_path: "b2://" + objectKey,
        public_url: "b2://" + objectKey,
        status: "approved",
        reviewed_at: new Date().toISOString(),
        decision_reason: "Automated image screening passed",
      }),
    });
    if (!approved.ok) throw new Error("Could not save image approval");
    // The image was already published before screening began. Approval only
    // records the review result; it must not alter post visibility.
    void keepPrivate;
  } catch (error) {
    console.error("moderate-media Sightengine screening failed", {
      stage: screeningStage,
      error_name: error instanceof Error ? error.name : "UnknownError",
    });
    await fetch(base + "/rest/v1/media_assets?id=eq." + assetId, {
      method: "PATCH",
      headers: { ...admin, "Content-Type": "application/json", Prefer: "return=minimal" },
      body: JSON.stringify({
        status: "pending",
        reviewed_at: null,
        decision_reason: "Background screening unavailable; post remains published and visible",
      }),
    });
  }
}
