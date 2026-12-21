import { getSupabaseAdminKey } from "../_shared/supabase-admin-key.ts";
import { S3Client, DeleteObjectCommand, GetObjectCommand, PutObjectCommand } from "npm:@aws-sdk/client-s3@3.750.0";
import { getSignedUrl } from "npm:@aws-sdk/s3-request-presigner@3.750.0";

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

function b2() {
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
    client: new S3Client({
      region,
      endpoint,
      forcePathStyle: true,
      credentials: { accessKeyId, secretAccessKey },
    }),
  };
}

async function identify(request: Request) {
  const base = Deno.env.get("SUPABASE_URL");
  const anon = Deno.env.get("SUPABASE_ANON_KEY");
  const authorization = request.headers.get("Authorization");
  if (!base || !anon) return null;

  let userId: string | null = null;
  if (authorization?.startsWith("Bearer ")) {
    try {
      const response = await fetch(base + "/auth/v1/user", {
        headers: { apikey: anon, Authorization: authorization },
      });
      if (response.ok) {
        const user = await response.json();
        userId = typeof user?.id === "string" ? user.id : null;
      }
    } catch {
      return null;
    }
  }

  // Guests may resolve public media only. Every private action checks userId
  // and authenticated post access is still evaluated with the user's JWT.
  return {
    base,
    anon,
    authorization: authorization ?? "",
    userId,
  };
}

Deno.serve(async (request: Request) => {
  if (request.method === "OPTIONS") return new Response("ok", { headers: cors });
  if (request.method !== "POST") return json(405, { error: "Method not allowed" });
  const auth = await identify(request);
  if (!auth) return json(401, { error: "Authentication required" });

  let body: Record<string, unknown>;
  try { body = await request.json(); } catch { return json(400, { error: "Expected JSON body" }); }
  const action = String(body.action ?? "");

  let stage = "b2_client_initialization";
  try {
    const { bucket, client } = b2();

    if (action === "create_upload_url") {
      stage = "create_upload_url";
      if (!auth.userId) return json(401, { error: "Sign in before uploading media" });
      const service = getSupabaseAdminKey();
      if (!service) return json(503, { error: "Upload authorization is not configured" });
      const enforcement = await fetch(
        auth.base + "/rest/v1/account_enforcements?select=status&user_id=eq." + encodeURIComponent(auth.userId) + "&limit=1",
        { headers: { apikey: service, Authorization: "Bearer " + service } },
      );
      if (!enforcement.ok) return json(503, { error: "Could not verify account status" });
      if ((await enforcement.json()).length) return json(403, { error: "This account is restricted" });

      const purpose = String(body.purpose ?? "");
      if (purpose !== "video") return json(400, { error: "Unsupported upload purpose" });
      const mime = String(body.mime_type ?? "").toLowerCase();
      const size = Number(body.file_size);
      const extensions: Record<string, string> = {
        "video/mp4": "mp4",
        "video/webm": "webm",
        "video/quicktime": "mov",
      };
      if (!extensions[mime]) return json(415, { error: "Unsupported video type" });
      if (!Number.isSafeInteger(size) || size < 1 || size > 50 * 1024 * 1024) {
        return json(413, { error: "Video must be 50 MB or smaller" });
      }
      const key = auth.userId + "/posts/" + crypto.randomUUID() + "." + extensions[mime];
      const uploadUrl = await getSignedUrl(
        client,
        new PutObjectCommand({ Bucket: bucket, Key: key, ContentType: mime, ContentLength: size }),
        { expiresIn: 300 },
      );
      return json(200, { object_key: key, upload_url: uploadUrl, method: "PUT", expires_in: 300 });
    }

    if (action === "delete_post_media") {
      if (!auth.userId) return json(401, { error: "Sign in before deleting post media" });
      const postId = String(body.post_id ?? "");
      if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(postId)) {
        return json(400, { error: "Invalid post id" });
      }
      const postResponse = await fetch(
        auth.base + "/rest/v1/posts?select=id,author_id,image_url,media_urls&id=eq." + encodeURIComponent(postId) + "&limit=1",
        { headers: { apikey: auth.anon, Authorization: auth.authorization } },
      );
      if (!postResponse.ok) return json(403, { error: "Post access denied" });
      const postRows = await postResponse.json();
      const post = Array.isArray(postRows) ? postRows[0] : null;
      if (!post) return json(404, { error: "Post not found" });
      if (post.author_id !== auth.userId) return json(403, { error: "You can only delete your own post media" });
      const refs: string[] = [post.image_url, ...(Array.isArray(post.media_urls) ? post.media_urls : [])]
        .filter((value): value is string => typeof value === "string" && value.startsWith("b2://"));
      const keys = [...new Set(refs.map((ref) => ref.slice(5)))];
      for (const key of keys) {
        if (!key.startsWith(auth.userId + "/posts/") || key.includes("..") || key.startsWith("/")) {
          return json(500, { error: "Invalid post media ownership path" });
        }
      }
      for (const key of keys) {
        await client.send(new DeleteObjectCommand({ Bucket: bucket, Key: key }));
      }
      const service = getSupabaseAdminKey();
      if (service) {
        await fetch(
          auth.base + "/rest/v1/media_assets?post_id=eq." + encodeURIComponent(postId) + "&storage_path=like.b2%3A%2F%2F*",
          { method: "DELETE", headers: { apikey: service, Authorization: "Bearer " + service } },
        );
      }
      return json(200, { deleted_count: keys.length });
    }

    if (action === "delete_unattached_upload") {
      stage = "delete_unattached_upload";
      if (!auth.userId) return json(401, { error: "Sign in before removing uploads" });
      const ref = String(body.object_key ?? "");
      const key = ref.startsWith("b2://") ? ref.slice(5) : "";
      if (!key.startsWith(auth.userId + "/posts/") || key.includes("..") || key.startsWith("/")) {
        return json(400, { error: "Invalid upload reference" });
      }
      const service = getSupabaseAdminKey();
      if (!service) return json(503, { error: "Upload cleanup is not configured" });
      const headers = { apikey: service, Authorization: "Bearer " + service };
      const [posts, assets] = await Promise.all([
        fetch(auth.base + "/rest/v1/posts?select=id&image_url=eq." + encodeURIComponent(ref) + "&limit=1", { headers }),
        fetch(auth.base + "/rest/v1/media_assets?select=id&storage_path=eq." + encodeURIComponent(ref) + "&limit=1", { headers }),
      ]);
      if (!posts.ok || !assets.ok) return json(503, { error: "Could not verify upload references" });
      if ((await posts.json()).length || (await assets.json()).length) {
        return json(409, { error: "This upload is already attached to a post" });
      }
      await client.send(new DeleteObjectCommand({ Bucket: bucket, Key: key }));
      return json(200, { deleted: true });
    }

    if (action === "resolve_post_media") {
      stage = "resolve_post_media";
      const postId = String(body.post_id ?? "");
      const key = String(body.object_key ?? "");
      if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(postId)) {
        return json(400, { error: "Invalid post id" });
      }
      if (!key.startsWith("b2://") || key.slice(5).startsWith("/") || key.includes("..")) {
        return json(400, { error: "Invalid media reference" });
      }
      const service = getSupabaseAdminKey();
      if (!service) return json(503, { error: "Media access is not configured" });
      const guestHeaders = { apikey: service, Authorization: "Bearer " + service };
      const postResponse = await fetch(
        auth.base + "/rest/v1/posts?select=id,author_id,image_url,media_urls,community_id,moderation_hidden&id=eq." + encodeURIComponent(postId) + "&limit=1",
        { headers: auth.userId ? { apikey: auth.anon, Authorization: auth.authorization } : guestHeaders },
      );
      if (!postResponse.ok) return json(403, { error: "Post access denied" });
      const rows = await postResponse.json();
      const post = Array.isArray(rows) ? rows[0] : null;
      if (!post || post.moderation_hidden) return json(404, { error: "Media is not available" });
      if (!auth.userId) {
        const profileResponse = await fetch(
          auth.base + "/rest/v1/profiles?select=is_private&id=eq." + encodeURIComponent(post.author_id) + "&limit=1",
          { headers: guestHeaders },
        );
        const profiles = profileResponse.ok ? await profileResponse.json() : [];
        if (!profiles[0] || profiles[0].is_private) return json(403, { error: "Post access denied" });
        if (post.community_id) {
          const communityResponse = await fetch(
            auth.base + "/rest/v1/communities?select=is_private&id=eq." + encodeURIComponent(post.community_id) + "&limit=1",
            { headers: guestHeaders },
          );
          const communities = communityResponse.ok ? await communityResponse.json() : [];
          if (!communities[0] || communities[0].is_private) return json(403, { error: "Post access denied" });
        }
      }
      const refs = [post.image_url, ...(Array.isArray(post.media_urls) ? post.media_urls : [])]
        .filter((value) => typeof value === "string");
      if (!refs.includes(key)) return json(403, { error: "Media does not belong to this post" });
      const objectKey = key.slice(5);
      if (!post.author_id || !objectKey.startsWith(post.author_id + "/posts/") || objectKey.includes("..")) {
        return json(403, { error: "Media ownership could not be verified" });
      }
      // Posts are visible immediately while moderation runs asynchronously.
      // Pending/quarantined assets remain playable; only an explicit rejection
      // removes access. The post visibility flag and ownership checks still apply.
      const approvalResponse = await fetch(
        auth.base + "/rest/v1/media_assets?select=id,owner_id,status&post_id=eq." +
          encodeURIComponent(postId) + "&storage_path=eq." + encodeURIComponent(key),
        { headers: guestHeaders },
      );
      if (!approvalResponse.ok) return json(503, { error: "Media access could not be verified" });
      const linkedAssets = await approvalResponse.json();
      if (Array.isArray(linkedAssets) && linkedAssets.some((asset) => asset.status === "rejected")) {
        return json(404, { error: "Media is not available" });
      }
      if (Array.isArray(linkedAssets) && linkedAssets.some((asset) => asset.owner_id !== post.author_id)) {
        return json(403, { error: "Media ownership could not be verified" });
      }
      // A missing moderation row can occur during a temporary database outage.
      // The published post, owner-bound B2 key, RLS visibility and post linkage
      // remain the access controls while the background worker retries the row.
      const signedUrl = await getSignedUrl(
        client,
        new GetObjectCommand({ Bucket: bucket, Key: objectKey }),
        { expiresIn: 900 },
      );
      return json(200, { signed_url: signedUrl, expires_in: 900 });
    }

    return json(400, { error: "Unknown action" });
  } catch (error) {
    console.error("b2-media request failed", {
      action,
      stage,
      error_name: error instanceof Error ? error.name : "UnknownError",
    });
    return json(503, { error: "Media storage is temporarily unavailable" });
  }
});
