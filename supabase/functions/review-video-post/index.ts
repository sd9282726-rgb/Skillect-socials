import { getSupabaseAdminKey } from "../_shared/supabase-admin-key.ts";
import { S3Client, DeleteObjectCommand } from "npm:@aws-sdk/client-s3@3.750.0";

function b2Client() {
  const endpoint = Deno.env.get("B2_ENDPOINT"), region = Deno.env.get("B2_REGION");
  const accessKeyId = Deno.env.get("B2_APPLICATION_KEY_ID"), secretAccessKey = Deno.env.get("B2_APPLICATION_KEY");
  const bucket = Deno.env.get("B2_BUCKET_NAME");
  if (!endpoint || !region || !accessKeyId || !secretAccessKey || bucket !== "skillect-media") throw new Error("B2 not configured");
  return { bucket, client: new S3Client({ region, endpoint, forcePathStyle: true, credentials: { accessKeyId, secretAccessKey } }) };
}

const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type, x-client-info",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};
const json = (status: number, body: Record<string, unknown>) => new Response(JSON.stringify(body), { status, headers: { ...cors, "Content-Type": "application/json", "Cache-Control": "no-store" } });
const h = (key: string) => ({ apikey: key, Authorization: "Bearer " + key });
Deno.serve(async (request: Request) => {
  if (request.method === "OPTIONS") return new Response("ok", { headers: cors });
  if (request.method !== "POST") return json(405, { error: "Method not allowed" });
  const base = Deno.env.get("SUPABASE_URL"), anon = Deno.env.get("SUPABASE_ANON_KEY"), service = getSupabaseAdminKey();
  if (!base || !anon || !service) return json(503, { error: "Media moderation is not configured" });
  const authorization = request.headers.get("Authorization");
  if (!authorization?.startsWith("Bearer ")) return json(401, { error: "Authentication required" });
  const auth = await fetch(base + "/auth/v1/user", { headers: { apikey: anon, Authorization: authorization } });
  if (!auth.ok) return json(401, { error: "Invalid session" });
  const user = await auth.json(), role = user?.app_metadata?.role;
  if (role !== "moderator" && role !== "admin") return json(403, { error: "Moderator access required" });
  let body: Record<string, unknown>;
  try { body = await request.json(); } catch { return json(400, { error: "Expected JSON body" }); }
  const id = body.media_asset_id, decision = body.decision;
  if (typeof id !== "string" || !/^[0-9a-f-]{36}$/i.test(id)) return json(400, { error: "Invalid media_asset_id" });
  if (decision !== "approve" && decision !== "reject") return json(400, { error: "Decision must be approve or reject" });
  const result = await fetch(base + "/rest/v1/media_assets?select=id,post_id,owner_id,storage_path,status,media_type,public_url,mime_type&id=eq." + id + "&status=in.(pending,quarantined)&media_type=in.(video,image)&limit=1", { headers: h(service) });
  if (!result.ok) return json(503, { error: "Could not load moderation record" });
  const rows = await result.json(), asset = rows[0];
  if (!asset) return json(404, { error: "Pending media not found" });
  const storedPath = String(asset.storage_path || "");
  if (storedPath.startsWith("b2://")) {
    const objectKey = storedPath.slice(5);
    if (!objectKey.startsWith(asset.owner_id + "/posts/") || objectKey.includes("..") || objectKey.startsWith("/")) {
      return json(500, { error: "Invalid B2 media ownership path" });
    }
    let storage;
    try { storage = b2Client(); } catch { return json(503, { error: "B2 storage is not configured" }); }
    if (decision === "approve") {
      const approved = await fetch(base + "/rest/v1/media_assets?id=eq." + id + "&status=in.(pending,quarantined)", {
        method: "PATCH",
        headers: { ...h(service), "Content-Type": "application/json", Prefer: "return=minimal" },
        body: JSON.stringify({
          status: "approved",
          reviewed_at: new Date().toISOString(),
          decision_reason: "Approved by a Skillect moderator",
          callback_token: null,
        }),
      });
      if (!approved.ok) return json(503, { error: "Could not save moderator approval" });
      if (asset.post_id) {
        const hide = await fetch(base + "/rest/v1/posts?id=eq." + asset.post_id, {
          method: "PATCH",
          headers: { ...h(service), "Content-Type": "application/json", Prefer: "return=minimal" },
          body: JSON.stringify({ moderation_hidden: true }),
        });
        if (!hide.ok) {
          await fetch(base + "/rest/v1/media_assets?id=eq." + id, {
            method: "PATCH",
            headers: { ...h(service), "Content-Type": "application/json", Prefer: "return=minimal" },
            body: JSON.stringify({ status: "quarantined", reviewed_at: null, decision_reason: "Could not safely hide post while checking its other media" }),
          });
          return json(503, { error: "Could not safely update post visibility" });
        }
        const remainingResponse = await fetch(
          base + "/rest/v1/media_assets?select=id&post_id=eq." + asset.post_id + "&status=neq.approved&limit=1",
          { headers: h(service) },
        );
        if (!remainingResponse.ok) {
          await fetch(base + "/rest/v1/media_assets?id=eq." + id, {
            method: "PATCH",
            headers: { ...h(service), "Content-Type": "application/json", Prefer: "return=minimal" },
            body: JSON.stringify({ status: "quarantined", reviewed_at: null, decision_reason: "Could not verify all attached media approvals" }),
          });
          return json(503, { error: "Could not verify the other media attached to this post" });
        }
        const remaining = await remainingResponse.json();
        if (Array.isArray(remaining) && remaining.length > 0) {
          return json(200, { status: "approved_waiting_for_other_media", post_id: asset.post_id, post_published: false });
        }
        const publish = await fetch(base + "/rest/v1/posts?id=eq." + asset.post_id, {
          method: "PATCH",
          headers: { ...h(service), "Content-Type": "application/json", Prefer: "return=minimal" },
          body: JSON.stringify({ moderation_hidden: false }),
        });
        if (!publish.ok) {
          await fetch(base + "/rest/v1/media_assets?id=eq." + id, {
            method: "PATCH",
            headers: { ...h(service), "Content-Type": "application/json", Prefer: "return=minimal" },
            body: JSON.stringify({ status: "quarantined", reviewed_at: null, decision_reason: "All media was reviewed but post publication failed; review required" }),
          });
          return json(503, { error: "Post remains hidden because publication failed" });
        }
      }
      return json(200, { status: "approved", post_id: asset.post_id, post_published: Boolean(asset.post_id) });
    }

    if (asset.post_id) {
      const postPatch = await fetch(base + "/rest/v1/posts?id=eq." + asset.post_id, {
        method: "PATCH",
        headers: { ...h(service), "Content-Type": "application/json", Prefer: "return=minimal" },
        body: JSON.stringify({ moderation_hidden: true }),
      });
      if (!postPatch.ok) return json(503, { error: "Could not hide rejected post; review remains pending" });
    }
    try {
      await storage.client.send(new DeleteObjectCommand({ Bucket: storage.bucket, Key: objectKey }));
    } catch {
      return json(503, { error: "The post is hidden, but rejected B2 media could not be removed yet" });
    }
    const rejected = await fetch(base + "/rest/v1/media_assets?id=eq." + id + "&status=in.(pending,quarantined)", {
      method: "PATCH",
      headers: { ...h(service), "Content-Type": "application/json", Prefer: "return=minimal" },
      body: JSON.stringify({
        status: "rejected",
        reviewed_at: new Date().toISOString(),
        decision_reason: "Rejected by a Skillect moderator",
        callback_token: null,
      }),
    });
    if (!rejected.ok) return json(503, { error: "Video was removed but the moderation decision could not be saved" });

  }

  const prefix = "media-quarantine/";
  if (!storedPath.startsWith(prefix)) return json(503, { error: "Private media file path is missing" });
  const rawPath = storedPath.slice(prefix.length);
  if (rawPath.includes("..") || rawPath.startsWith("/")) return json(500, { error: "Invalid quarantine object path" });
  const path = rawPath.split("/").map(encodeURIComponent).join("/");
  const mediaLocation = String(asset.public_url || "");
  let destinationBucket = "post-media";
  let destinationObject = rawPath;
  const privatePrefix = "private-community-media/";
  const publicPrefix = base + "/storage/v1/object/public/post-media/";
  if (mediaLocation.startsWith(privatePrefix)) {
    destinationBucket = "private-community-media";
    destinationObject = mediaLocation.slice(privatePrefix.length);
    if (!destinationObject.endsWith("/" + rawPath) || destinationObject.includes("..")) {
      return json(500, { error: "Invalid private community media destination" });
    }
  } else if (mediaLocation.startsWith(publicPrefix)) {
    const publicObject = mediaLocation.slice(publicPrefix.length);
    if (publicObject !== rawPath || publicObject.includes("..")) return json(500, { error: "Invalid public media destination" });
  } else {
    return json(500, { error: "Media destination is missing or unsupported" });
  }
  const encodedDestination = destinationObject.split("/").map(encodeURIComponent).join("/");
  const storedDestination = destinationBucket + "/" + destinationObject;

  if (decision === "approve") {
    const privateFile = await fetch(base + "/storage/v1/object/media-quarantine/" + path, { headers: h(service) });
    if (!privateFile.ok) return json(503, { error: "Could not retrieve the private media file for review" });
    const bytes = await privateFile.arrayBuffer();
    if (!bytes.byteLength || bytes.byteLength > 50 * 1024 * 1024) return json(413, { error: "Media file is empty or exceeds the review size limit" });
    const published = await fetch(base + "/storage/v1/object/" + destinationBucket + "/" + encodedDestination, {
      method: "POST",
      headers: { ...h(service), "Content-Type": asset.mime_type || (asset.media_type === "video" ? "video/mp4" : "image/jpeg"), "x-upsert": "true" },
      body: bytes,
    });
    if (!published.ok) return json(503, { error: "Could not publish the approved media file" });
  }

  const postMediaValue = destinationBucket === "private-community-media"
    ? storedDestination
    : publicPrefix + rawPath;

  if (decision === "approve") {
    if (asset.post_id) {
      const hide = await fetch(base + "/rest/v1/posts?id=eq." + asset.post_id, {
        method: "PATCH",
        headers: { ...h(service), "Content-Type": "application/json", Prefer: "return=minimal" },
        body: JSON.stringify({ moderation_hidden: true }),
      });
      if (!hide.ok) return json(503, { error: "Could not safely hide the post before approving media" });
    }
    const approved = await fetch(base + "/rest/v1/media_assets?id=eq." + id + "&status=in.(pending,quarantined)", {
      method: "PATCH",
      headers: { ...h(service), "Content-Type": "application/json", Prefer: "return=minimal" },
      body: JSON.stringify({
        status: "approved",
        storage_path: storedDestination,
        public_url: postMediaValue,
        reviewed_at: new Date().toISOString(),
        decision_reason: "Approved by a Skillect moderator",
        callback_token: null,
      }),
    });
    if (!approved.ok) {
      await fetch(base + "/storage/v1/object/" + destinationBucket + "/" + encodedDestination, { method: "DELETE", headers: h(service) });
      return json(503, { error: "Could not save moderator approval" });
    }
    if (asset.post_id) {
      const remainingResponse = await fetch(
        base + "/rest/v1/media_assets?select=id&post_id=eq." + asset.post_id + "&status=neq.approved&limit=1",
        { headers: h(service) },
      );
      if (!remainingResponse.ok) {
        await fetch(base + "/rest/v1/media_assets?id=eq." + id, {
          method: "PATCH",
          headers: { ...h(service), "Content-Type": "application/json", Prefer: "return=minimal" },
          body: JSON.stringify({ status: "quarantined", storage_path: storedPath, public_url: mediaLocation, reviewed_at: null, decision_reason: "Could not verify all attached media approvals" }),
        });
        await fetch(base + "/storage/v1/object/" + destinationBucket + "/" + encodedDestination, { method: "DELETE", headers: h(service) });
        return json(503, { error: "Could not verify the other media attached to this post" });
      }
      const remaining = await remainingResponse.json();
      if (Array.isArray(remaining) && remaining.length > 0) {
        await fetch(base + "/storage/v1/object/media-quarantine/" + path, { method: "DELETE", headers: h(service) });
        return json(200, { status: "approved_waiting_for_other_media", post_id: asset.post_id, post_published: false });
      }

      const allResponse = await fetch(
        base + "/rest/v1/media_assets?select=storage_path,public_url,media_type,created_at&post_id=eq." + asset.post_id + "&status=eq.approved&order=created_at.asc",
        { headers: h(service) },
      );
      if (!allResponse.ok) {
        await fetch(base + "/rest/v1/media_assets?id=eq." + id, {
          method: "PATCH",
          headers: { ...h(service), "Content-Type": "application/json", Prefer: "return=minimal" },
          body: JSON.stringify({ status: "quarantined", storage_path: storedPath, public_url: mediaLocation, reviewed_at: null, decision_reason: "Could not assemble the approved post media list" }),
        });
        await fetch(base + "/storage/v1/object/" + destinationBucket + "/" + encodedDestination, { method: "DELETE", headers: h(service) });
        return json(503, { error: "Could not assemble approved post media" });
      }
      const allAssets = await allResponse.json();
      const mediaValues = (Array.isArray(allAssets) ? allAssets : [])
        .map((row: Record<string, unknown>) => {
          const stored = String(row.storage_path || "");
          return stored.startsWith("b2://") ? stored : String(row.public_url || stored);
        })
        .filter((value: string) => value.length > 0);
      const mediaTypes = (Array.isArray(allAssets) ? allAssets : [])
        .map((row: Record<string, unknown>) => String(row.media_type || "image"));
      if (mediaValues.length === 0) {
        await fetch(base + "/rest/v1/media_assets?id=eq." + id, {
          method: "PATCH",
          headers: { ...h(service), "Content-Type": "application/json", Prefer: "return=minimal" },
          body: JSON.stringify({ status: "quarantined", storage_path: storedPath, public_url: mediaLocation, reviewed_at: null, decision_reason: "No approved media URLs were available for publication" }),
        });
        await fetch(base + "/storage/v1/object/" + destinationBucket + "/" + encodedDestination, { method: "DELETE", headers: h(service) });
        return json(503, { error: "No approved media is available to publish" });
      }
      const postPatch = await fetch(base + "/rest/v1/posts?id=eq." + asset.post_id, {
        method: "PATCH",
        headers: { ...h(service), "Content-Type": "application/json", Prefer: "return=minimal" },
        body: JSON.stringify({
          image_url: mediaValues[0],
          media_urls: mediaValues,
          media_types: mediaTypes,
          media_type: mediaTypes[0],
          moderation_hidden: false,
        }),
      });
      if (!postPatch.ok) {
        await fetch(base + "/rest/v1/media_assets?id=eq." + id, {
          method: "PATCH",
          headers: { ...h(service), "Content-Type": "application/json", Prefer: "return=minimal" },
          body: JSON.stringify({ status: "quarantined", storage_path: storedPath, public_url: mediaLocation, reviewed_at: null, decision_reason: "Moderator approved media but post publication failed; review required" }),
        });
        await fetch(base + "/storage/v1/object/" + destinationBucket + "/" + encodedDestination, { method: "DELETE", headers: h(service) });
        return json(503, { error: "Post remains hidden because publication failed" });
      }
    }
    await fetch(base + "/storage/v1/object/media-quarantine/" + path, { method: "DELETE", headers: h(service) });
    return json(200, { status: "approved", post_id: asset.post_id, post_published: Boolean(asset.post_id) });
  }

  if (asset.post_id) {
    const hidden = await fetch(base + "/rest/v1/posts?id=eq." + asset.post_id, {
      method: "PATCH",
      headers: { ...h(service), "Content-Type": "application/json", Prefer: "return=minimal" },
      body: JSON.stringify({ moderation_hidden: true }),
    });
    if (!hidden.ok) return json(503, { error: "Could not hide rejected post; review remains pending" });
  }
  const rejected = await fetch(base + "/rest/v1/media_assets?id=eq." + id + "&status=in.(pending,quarantined)", {
    method: "PATCH",
    headers: { ...h(service), "Content-Type": "application/json", Prefer: "return=minimal" },
    body: JSON.stringify({
      status: "rejected",
      reviewed_at: new Date().toISOString(),
      decision_reason: "Rejected by a Skillect moderator",
      callback_token: null,
    }),
  });
  if (!rejected.ok) return json(503, { error: "Could not save moderator rejection" });
  await fetch(base + "/storage/v1/object/" + destinationBucket + "/" + encodedDestination, { method: "DELETE", headers: h(service) });
  await fetch(base + "/storage/v1/object/media-quarantine/" + path, { method: "DELETE", headers: h(service) });

});
