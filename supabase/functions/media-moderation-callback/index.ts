import { getSupabaseAdminKey } from "../_shared/supabase-admin-key.ts";
import { S3Client, DeleteObjectCommand } from "npm:@aws-sdk/client-s3@3.750.0";

function b2Client() {
  const endpoint = Deno.env.get("B2_ENDPOINT"), region = Deno.env.get("B2_REGION");
  const accessKeyId = Deno.env.get("B2_APPLICATION_KEY_ID"), secretAccessKey = Deno.env.get("B2_APPLICATION_KEY");
  const bucket = Deno.env.get("B2_BUCKET_NAME");
  if (!endpoint || !region || !accessKeyId || !secretAccessKey || bucket !== "skillect-media") throw new Error("B2 not configured");
  return { bucket, client: new S3Client({ region, endpoint, forcePathStyle: true, credentials: { accessKeyId, secretAccessKey } }) };
}

const json = (status: number, body: Record<string, unknown>) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json", "Cache-Control": "no-store" } });
const headers = (key: string) => ({ apikey: key, Authorization: "Bearer " + key });
const unsafeKeys = new Set(["sexual_activity", "sexual_display", "erotica", "very_suggestive"]);
function findUnsafe(value: unknown): string | null {
  if (!value || typeof value !== "object") return null;
  if (Array.isArray(value)) { for (const item of value) { const found = findUnsafe(item); if (found) return found; } return null; }
  const obj = value as Record<string, unknown>;
  const nudity = obj.nudity && typeof obj.nudity === "object" ? obj.nudity as Record<string, unknown> : obj;
  for (const key of unsafeKeys) {
    const score = Number(nudity[key] ?? 0), threshold = key === "erotica" ? 0.05 : key === "very_suggestive" ? 0.15 : 0.02;
    if (Number.isFinite(score) && score >= threshold) return key + " score " + score.toFixed(3);
  }
  for (const [key, child] of Object.entries(obj)) if (key !== "nudity") { const found = findUnsafe(child); if (found) return found; }
  return null;
}
Deno.serve(async (request: Request) => {
  if (request.method !== "POST") return json(405, { error: "Method not allowed" });
  const base = Deno.env.get("SUPABASE_URL"), service = getSupabaseAdminKey(), supplied = new URL(request.url).searchParams.get("token");
  if (!base || !service || !supplied) return json(401, { error: "Invalid callback" });
  let payload: Record<string, any>;
  try { payload = await request.json(); } catch { return json(400, { error: "Invalid callback payload" }); }
  const mediaId = payload?.media?.id, status = String(payload?.status ?? "");
  if (typeof mediaId !== "string" || !mediaId.startsWith("med_")) return json(400, { error: "Missing media identifier" });
  const assetResponse = await fetch(base + "/rest/v1/media_assets?select=id,post_id,provider_reference,status,storage_path,public_url,mime_type,community_id,owner_id&callback_token=eq." + encodeURIComponent(supplied) + "&media_type=eq.video&limit=1", { headers: headers(service) });
  if (!assetResponse.ok) return json(503, { error: "Could not locate moderation record" });
  const asset = (await assetResponse.json())[0];
  if (!asset) return json(404, { error: "Unknown moderation callback" });
  if (asset.provider_reference && asset.provider_reference !== mediaId) return json(409, { error: "Media identifier mismatch" });
  const violation = findUnsafe(payload.data ?? payload), finished = status === "finished", failed = status === "failure" || status === "stopped";
  if (violation) {
    const reason = "Automated screening detected inappropriate sexual content: " + violation;
    if (asset.post_id) {
      const hidden = await fetch(base + "/rest/v1/posts?id=eq." + asset.post_id, {
        method: "PATCH",
        headers: { ...headers(service), "Content-Type": "application/json", Prefer: "return=minimal" },
        body: JSON.stringify({ moderation_hidden: true }),
      });
      if (!hidden.ok) return json(503, { error: "Could not hide video containing prohibited content" });
    }
    const quarantinePrefix = "media-quarantine/";
    const storedPath = String(asset.storage_path || "");
    if (storedPath.startsWith("b2://")) {
      const objectKey = storedPath.slice(5);
      if (objectKey.startsWith(asset.owner_id + "/posts/") && !objectKey.includes("..")) {
        try {
          const storage = b2Client();
          await storage.client.send(new DeleteObjectCommand({ Bucket: storage.bucket, Key: objectKey }));
        } catch { return json(503, { error: "Could not remove rejected B2 video" }); }
      }
    }
    if (storedPath.startsWith(quarantinePrefix)) {
      const quarantinedPath = storedPath.slice(quarantinePrefix.length).split("/").map(encodeURIComponent).join("/");
      await fetch(base + "/storage/v1/object/media-quarantine/" + quarantinedPath, { method: "DELETE", headers: headers(service) });
    }
    const notification = await fetch(base + "/rest/v1/notifications", {
      method: "POST",
      headers: { ...headers(service), "Content-Type": "application/json", Prefer: "return=minimal" },
      body: JSON.stringify({
        user_id: asset.owner_id,
        actor_id: null,
        type: "moderation_removed",
        entity_type: "post",
        entity_id: asset.post_id,
        message: "Your video was removed because it was found to contain inappropriate content.",
      }),
    });
    if (!notification.ok) console.error("video_moderation_removal_notification_failed", { http_status: notification.status });
    const rejected = await fetch(base + "/rest/v1/media_assets?id=eq." + asset.id, {
      method: "PATCH",
      headers: { ...headers(service), "Content-Type": "application/json", Prefer: "return=minimal" },
      body: JSON.stringify({
        provider_reference: mediaId,
        status: "rejected",
        reviewed_at: new Date().toISOString(),
        callback_token: null,
        decision_reason: reason,
      }),
    });
    if (!rejected.ok) return json(503, { error: "Video was removed but its moderation decision could not be saved" });
    return json(200, { received: true, removed: true, notified: notification.ok, status: "rejected" });
  }
  if (failed) {
    // Provider failure/stopped is a technical failure, not a content violation.
    // Publish the video and make it available to the playback resolver.
    const approved = await fetch(base + "/rest/v1/media_assets?id=eq." + asset.id, {
      method: "PATCH",
      headers: { ...headers(service), "Content-Type": "application/json", Prefer: "return=minimal" },
      body: JSON.stringify({
        provider_reference: mediaId,
        status: "approved",
        reviewed_at: null,
        callback_token: null,
        decision_reason: "Screening provider failed technically; video published under fail-open policy",
      }),
    });
    if (!approved.ok) return json(503, { error: "Could not record technical screening failure" });
    if (asset.post_id) {
      const published = await fetch(base + "/rest/v1/posts?id=eq." + asset.post_id, {
        method: "PATCH",
        headers: { ...headers(service), "Content-Type": "application/json", Prefer: "return=minimal" },
        body: JSON.stringify({ moderation_hidden: false }),
      });
      if (!published.ok) {
        await fetch(base + "/rest/v1/media_assets?id=eq." + asset.id, {
          method: "PATCH",
          headers: { ...headers(service), "Content-Type": "application/json", Prefer: "return=minimal" },
          body: JSON.stringify({ status: "quarantined", decision_reason: "Technical screening failed but publication update failed; moderator review required" }),
        });
        return json(503, { error: "Could not publish video after technical screening failure" });
      }
    }
    return json(200, { received: true, status: "published_screening_unavailable" });
  }
  if (finished) {
    const storedPath = String(asset.storage_path || "");
    if (storedPath.startsWith("b2://")) {
      const objectKey = storedPath.slice(5);
      if (!asset.post_id || !objectKey.startsWith(asset.owner_id + "/posts/") || objectKey.includes("..")) {
        return json(503, { error: "Private B2 video file or post record is missing" });
      }
      if (asset.community_id) {
        const communityResponse = await fetch(
          base + "/rest/v1/communities?select=id,is_private&id=eq." + encodeURIComponent(asset.community_id) + "&limit=1",
          { headers: headers(service) },
        );
        const communities = communityResponse.ok ? await communityResponse.json() : [];
        if (!communities[0]) return json(503, { error: "Community is unavailable; video remains hidden" });
        const membershipResponse = await fetch(
          base + "/rest/v1/community_members?select=id&community_id=eq." + encodeURIComponent(asset.community_id) +
            "&user_id=eq." + encodeURIComponent(asset.owner_id) + "&status=eq.active&limit=1",
          { headers: headers(service) },
        );
        const memberships = membershipResponse.ok ? await membershipResponse.json() : [];
        if (!memberships.length) {
          try {
            const storage = b2Client();
            await storage.client.send(new DeleteObjectCommand({ Bucket: storage.bucket, Key: objectKey }));
          } catch { return json(503, { error: "Could not remove video from an inactive community member" }); }
          await fetch(base + "/rest/v1/media_assets?id=eq." + asset.id, {
            method: "PATCH",
            headers: { ...headers(service), "Content-Type": "application/json", Prefer: "return=minimal" },
            body: JSON.stringify({ status: "rejected", reviewed_at: new Date().toISOString(), decision_reason: "Uploader is no longer an active community member", callback_token: null }),
          });
          await fetch(base + "/rest/v1/posts?id=eq." + asset.post_id, {
            method: "PATCH", headers: { ...headers(service), "Content-Type": "application/json" },
            body: JSON.stringify({ moderation_hidden: true }),
          });
          return json(200, { status: "rejected", reason: "Uploader is no longer an active community member" });
        }
      }
      // Mark the asset approved before making the post visible. If either
      // write fails, the post stays hidden (fail closed).
      const approved = await fetch(base + "/rest/v1/media_assets?id=eq." + asset.id, {
        method: "PATCH",
        headers: { ...headers(service), "Content-Type": "application/json", Prefer: "return=minimal" },
        body: JSON.stringify({
          storage_path: storedPath,
          public_url: storedPath,
          provider_reference: mediaId,
          status: "approved",
          reviewed_at: new Date().toISOString(),
          decision_reason: "Automated video screening passed",
          callback_token: null,
        }),
      });
      if (!approved.ok) return json(503, { error: "Could not save the video approval; post remains hidden" });
      const postUpdated = await fetch(base + "/rest/v1/posts?id=eq." + asset.post_id, {
        method: "PATCH",
        headers: { ...headers(service), "Content-Type": "application/json", Prefer: "return=minimal" },
        body: JSON.stringify({ image_url: storedPath, media_urls: [storedPath], moderation_hidden: false }),
      });
      if (!postUpdated.ok) {
        await fetch(base + "/rest/v1/media_assets?id=eq." + asset.id, {
          method: "PATCH",
          headers: { ...headers(service), "Content-Type": "application/json", Prefer: "return=minimal" },
          body: JSON.stringify({ status: "quarantined", decision_reason: "Video passed screening but could not be made visible; moderator review required" }),
        });
        return json(503, { error: "Video remains hidden because its post could not be approved" });
      }
      return json(200, { received: true, status: "approved" });
    }
    const prefix = "media-quarantine/";
    if (!storedPath.startsWith(prefix) || !asset.post_id) return json(503, { error: "Private video file or post record is missing" });
    const path = storedPath.slice(prefix.length).split("/").map(encodeURIComponent).join("/");
    const privateFile = await fetch(base + "/storage/v1/object/media-quarantine/" + path, { headers: headers(service) });
    if (!privateFile.ok) return json(503, { error: "Could not retrieve the privately held approved video" });
    const bytes = await privateFile.arrayBuffer();
    if (!bytes.byteLength || bytes.byteLength > 50 * 1024 * 1024) return json(413, { error: "Approved video is empty or exceeds the size limit" });
    let privateCommunity = String(asset.public_url || "").startsWith("private-community-media/");
    if (asset.community_id) {
      const communityResponse = await fetch(base + "/rest/v1/communities?select=id,is_private&id=eq." + encodeURIComponent(asset.community_id) + "&limit=1", { headers: headers(service) });
      const communities = communityResponse.ok ? await communityResponse.json() : [];
      if (!communities[0]) return json(503, { error: "Community is unavailable; video remains hidden" });
      privateCommunity = privateCommunity || Boolean(communities[0].is_private);
      const membershipResponse = await fetch(base + "/rest/v1/community_members?select=id&community_id=eq." + encodeURIComponent(asset.community_id) + "&user_id=eq." + encodeURIComponent(asset.owner_id) + "&status=eq.active&limit=1", { headers: headers(service) });
      const memberships = membershipResponse.ok ? await membershipResponse.json() : [];
      if (!memberships.length) {
        await fetch(base + "/storage/v1/object/media-quarantine/" + path, { method: "DELETE", headers: headers(service) });
        await fetch(base + "/rest/v1/media_assets?id=eq." + asset.id, { method: "PATCH", headers: { ...headers(service), Prefer: "return=minimal" }, body: JSON.stringify({ status: "rejected", reviewed_at: new Date().toISOString(), decision_reason: "Uploader is no longer an active community member", callback_token: null }) });
        return json(200, { status: "rejected", reason: "Uploader is no longer an active community member" });
      }
    }
    const destinationBucket = privateCommunity ? "private-community-media" : "post-media";
    const destinationObject = privateCommunity ? asset.community_id + "/" + path : path;
    const storedDestination = destinationBucket + "/" + destinationObject;
    const postMediaValue = privateCommunity ? storedDestination : base + "/storage/v1/object/public/post-media/" + path;
    const published = await fetch(base + "/storage/v1/object/" + destinationBucket + "/" + destinationObject.split("/").map(encodeURIComponent).join("/"), {
      method: "POST",
      headers: { ...headers(service), "Content-Type": asset.mime_type || "video/mp4", "x-upsert": "true" },
      body: bytes,
    });
    if (!published.ok) return json(503, { error: "Video passed screening but could not be published" });

    const postUpdated = await fetch(base + "/rest/v1/posts?id=eq." + asset.post_id, { method: "PATCH", headers: { ...headers(service), "Content-Type": "application/json", Prefer: "return=minimal" }, body: JSON.stringify({ image_url: postMediaValue, media_urls: [postMediaValue] }) });
    if (!postUpdated.ok) {
      await fetch(base + "/storage/v1/object/" + destinationBucket + "/" + destinationObject.split("/").map(encodeURIComponent).join("/"), { method: "DELETE", headers: headers(service) });
      return json(503, { error: "Video remains hidden because its privacy-safe media path could not be saved" });
    }
    const approved = await fetch(base + "/rest/v1/media_assets?id=eq." + asset.id, { method: "PATCH", headers: { ...headers(service), "Content-Type": "application/json", Prefer: "return=minimal" }, body: JSON.stringify({ storage_path: storedDestination, public_url: postMediaValue, provider_reference: mediaId, status: "approved", reviewed_at: new Date().toISOString(), decision_reason: "Automated video screening passed", callback_token: null }) });
    if (!approved.ok) {
      await fetch(base + "/storage/v1/object/" + destinationBucket + "/" + destinationObject.split("/").map(encodeURIComponent).join("/"), { method: "DELETE", headers: headers(service) });
      return json(503, { error: "Could not save the video approval; file remains private" });
    }
    await fetch(base + "/storage/v1/object/media-quarantine/" + path, { method: "DELETE", headers: headers(service) });
    const visible = await fetch(base + "/rest/v1/posts?id=eq." + asset.post_id, { method: "PATCH", headers: { ...headers(service), "Content-Type": "application/json", Prefer: "return=minimal" }, body: JSON.stringify({ moderation_hidden: false }) });
    if (!visible.ok) {
      await fetch(base + "/storage/v1/object/post-media/" + path, { method: "DELETE", headers: headers(service) });
      await fetch(base + "/rest/v1/media_assets?id=eq." + asset.id, { method: "PATCH", headers: { ...headers(service), "Content-Type": "application/json" }, body: JSON.stringify({ status: "quarantined", decision_reason: "Approved by scanner but publishing failed; moderator review required" }) });
      return json(503, { error: "Video remains hidden because its post could not be published" });
    }
    return json(200, { received: true, status: "approved" });
  }
  await fetch(base + "/rest/v1/media_assets?id=eq." + asset.id + "&provider_reference=is.null", { method: "PATCH", headers: { ...headers(service), "Content-Type": "application/json", Prefer: "return=minimal" }, body: JSON.stringify({ provider_reference: mediaId }) });
  return json(200, { received: true, status: "ongoing" });
});
