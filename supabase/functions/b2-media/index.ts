import { S3Client, PutObjectCommand, GetObjectCommand, DeleteObjectCommand } from "npm:@aws-sdk/client-s3@3.750.0";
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

function b2Client() {
  const endpoint = Deno.env.get("B2_ENDPOINT");
  const region = Deno.env.get("B2_REGION");
  const accessKeyId = Deno.env.get("B2_APPLICATION_KEY_ID");
  const secretAccessKey = Deno.env.get("B2_APPLICATION_KEY");
  const bucket = Deno.env.get("B2_BUCKET_NAME");
  if (!endpoint || !region || !accessKeyId || !secretAccessKey || bucket !== "skillect-media") {
    throw new Error("Backblaze B2 is not configured");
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

async function authenticate(request: Request) {
  const base = Deno.env.get("SUPABASE_URL");
  const anon = Deno.env.get("SUPABASE_ANON_KEY");
  const authorization = request.headers.get("Authorization");
  if (!base || !anon || !authorization?.startsWith("Bearer ")) return null;
  const response = await fetch(base + "/auth/v1/user", {
    headers: { apikey: anon, Authorization: authorization },
  });
  if (!response.ok) return null;
  const user = await response.json();
  return typeof user?.id === "string" ? { base, anon, authorization, userId: user.id } : null;
}

async function readableStory(auth: NonNullable<Awaited<ReturnType<typeof authenticate>>>, storyId: string) {
  const url = new URL(auth.base + "/rest/v1/stories");
  url.searchParams.set("select", "id,author_id,media_url,media_provider,expires_at,moderation_status");
  url.searchParams.set("id", "eq." + storyId);
  url.searchParams.set("limit", "1");
  const response = await fetch(url, {
    headers: { apikey: auth.anon, Authorization: auth.authorization },
  });
  if (!response.ok) throw new Error("Could not verify story access");
  const rows = await response.json();
  return Array.isArray(rows) ? rows[0] ?? null : null;
}

Deno.serve(async (request: Request) => {
  if (request.method === "OPTIONS") return new Response("ok", { headers: cors });
  if (request.method !== "POST") return json(405, { error: "Method not allowed" });

  const auth = await authenticate(request);
  if (!auth) return json(401, { error: "Authentication required" });

  let body: Record<string, unknown>;
  try { body = await request.json(); } catch { return json(400, { error: "Expected JSON body" }); }
  const action = String(body.action ?? "");

  try {
    const { bucket, client } = b2Client();

    if (action === "create_upload_url") {
      const service = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
      if (!service) return json(503, { error: "Upload authorization is not configured" });
      const account = await fetch(
        auth.base + "/rest/v1/account_enforcements?select=status&user_id=eq." + encodeURIComponent(auth.userId) + "&limit=1",
        { headers: { apikey: service, Authorization: "Bearer " + service } },
      );
      if (!account.ok) return json(503, { error: "Could not verify account status" });
      if ((await account.json()).length) return json(403, { error: "This account is restricted" });
      if (body.purpose !== "story") return json(400, { error: "Unsupported upload purpose" });
      const mime = String(body.mime_type ?? "").toLowerCase();
      const size = Number(body.file_size);
      const extensions: Record<string, string> = {
        "image/jpeg": "jpg",
        "image/png": "png",
        "image/webp": "webp",
        "image/heic": "heic",
        "image/heif": "heif",
        "video/mp4": "mp4",
        "video/webm": "webm",
        "video/quicktime": "mov",
      };
      if (!extensions[mime]) return json(415, { error: "Unsupported story media type" });
      const maxBytes = mime.startsWith("image/") ? 12 * 1024 * 1024 : 50 * 1024 * 1024;
      if (!Number.isSafeInteger(size) || size < 1 || size > maxBytes) {
        return json(413, { error: "Media file exceeds the allowed size" });
      }
      const key = auth.userId + "/b2/" + crypto.randomUUID() + "." + extensions[mime];
      const uploadUrl = await getSignedUrl(
        client,
        new PutObjectCommand({ Bucket: bucket, Key: key, ContentType: mime, ContentLength: size }),
        { expiresIn: 300 },
      );
      return json(200, { object_key: key, upload_url: uploadUrl, method: "PUT", expires_in: 300 });
    }

    if (action === "story_download_url" || action === "delete_story_object") {
      const storyId = String(body.story_id ?? "");
      if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(storyId)) {
        return json(400, { error: "Invalid story id" });
      }
      const story = await readableStory(auth, storyId);
      if (!story) return json(404, { error: "Story not found or access denied" });
      if (story.media_provider !== "b2") return json(409, { error: "Story is not stored in Backblaze B2" });
      const key = String(story.media_url ?? "");
      if (!key.startsWith(story.author_id + "/b2/") || key.includes("..") || key.startsWith("/")) {
        return json(500, { error: "Invalid B2 story path" });
      }

      if (action === "delete_story_object") {
        if (story.author_id !== auth.userId) return json(403, { error: "You can only delete your own story media" });
        await client.send(new DeleteObjectCommand({ Bucket: bucket, Key: key }));
        return json(200, { deleted: true });
      }

      const expiresAt = Date.parse(String(story.expires_at ?? ""));
      const remaining = Math.floor((expiresAt - Date.now()) / 1000);
      if (!Number.isFinite(remaining) || remaining <= 0) return json(410, { error: "Story has expired" });
      const expiresIn = Math.min(remaining, 3600);
      const signedUrl = await getSignedUrl(
        client,
        new GetObjectCommand({ Bucket: bucket, Key: key }),
        { expiresIn },
      );
      return json(200, { signed_url: signedUrl, expires_in: expiresIn });
    }

    return json(400, { error: "Unknown action" });
  } catch (error) {
    console.error("b2-media operation failed");
    return json(503, { error: "Media storage is temporarily unavailable" });
  }
});
