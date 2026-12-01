import "jsr:@supabase/functions-js/edge-runtime.d.ts";

type SharedPost = {
  id: string;
  content: string | null;
  post_type: string | null;
  image_url: string | null;
  media_urls: string[] | null;
  media_types: string[] | null;
  moderation_status: string | null;
  author?: { display_name?: string | null; username?: string | null } | null;
};

const escapeHtml = (value: unknown): string =>
  String(value ?? "")
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;")
    .replaceAll("'", "&#39;");

const htmlResponse = (html: string, status = 200) =>
  new Response(html, {
    status,
    headers: {
      "Content-Type": "text/html; charset=utf-8",
      "Cache-Control": "public, max-age=120, s-maxage=300",
      "X-Content-Type-Options": "nosniff",
      "Referrer-Policy": "strict-origin-when-cross-origin",
      "Content-Security-Policy": "default-src 'none'; img-src https: data:; media-src https:; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'",
    },
  });

Deno.serve(async (request: Request) => {
  if (request.method !== "GET" && request.method !== "HEAD") {
    return new Response("Method not allowed", { status: 405, headers: { Allow: "GET, HEAD" } });
  }

  const projectUrl = Deno.env.get("SUPABASE_URL");
  const anonKey = Deno.env.get("SUPABASE_ANON_KEY");
  if (!projectUrl || !anonKey) {
    return htmlResponse("<!doctype html><title>Skillect</title><h1>Sharing is temporarily unavailable</h1>", 503);
  }

  const requestUrl = new URL(request.url);
  const postId = requestUrl.pathname.split("/").filter(Boolean).at(-1) ?? "";
  if (!/^[0-9a-f-]{16,64}$/i.test(postId)) {
    return htmlResponse("<!doctype html><title>Post unavailable · Skillect</title><h1>This post link is invalid.</h1>", 404);
  }

  const restUrl = new URL("/rest/v1/posts", projectUrl);
  restUrl.searchParams.set("id", `eq.${postId}`);
  restUrl.searchParams.set("moderation_status", "eq.approved");
  restUrl.searchParams.set(
    "select",
    "id,content,post_type,image_url,media_urls,media_types,moderation_status,author:profiles!posts_author_id_fkey(display_name,username)",
  );
  restUrl.searchParams.set("limit", "1");

  let post: SharedPost | undefined;
  try {
    const response = await fetch(restUrl, {
      headers: {
        apikey: anonKey,
        Authorization: `Bearer ${anonKey}`,
        Accept: "application/json",
      },
    });
    if (!response.ok) {
      return htmlResponse("<!doctype html><title>Post unavailable · Skillect</title><h1>This post cannot be shared right now.</h1>", 502);
    }
    post = (await response.json() as SharedPost[])[0];
  } catch {
    return htmlResponse("<!doctype html><title>Post unavailable · Skillect</title><h1>Could not load this post.</h1>", 502);
  }

  if (!post) {
    return htmlResponse("<!doctype html><title>Post unavailable · Skillect</title><h1>This post is unavailable or no longer public.</h1>", 404);
  }

  const canonicalUrl = `${projectUrl.replace(/\/$/, "")}/functions/v1/share-post/${post.id}`;
  const appUrl = `skillect://post/${post.id}`;
  const author = post.author?.display_name?.trim() || (post.author?.username ? `@${post.author.username}` : "A Skillect member");
  const description = (post.content ?? "").replace(/\s+/g, " ").trim().slice(0, 240) || "Open this post on Skillect.";
  const mediaUrl = post.media_urls?.[0] || post.image_url || "";
  const isVideo = post.media_types?.[0]?.toLowerCase() === "video" || post.post_type === "video";
  const title = `${author} on Skillect`;
  const html = `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>${escapeHtml(title)}</title>
<meta name="description" content="${escapeHtml(description)}">
<link rel="canonical" href="${escapeHtml(canonicalUrl)}">
<meta property="og:site_name" content="Skillect">
<meta property="og:type" content="article">
<meta property="og:title" content="${escapeHtml(title)}">
<meta property="og:description" content="${escapeHtml(description)}">
<meta property="og:url" content="${escapeHtml(canonicalUrl)}">
${mediaUrl && !isVideo ? `<meta property="og:image" content="${escapeHtml(mediaUrl)}">` : ""}
${mediaUrl && isVideo ? `<meta property="og:video" content="${escapeHtml(mediaUrl)}"><meta property="og:video:secure_url" content="${escapeHtml(mediaUrl)}"><meta property="og:video:type" content="video/mp4">` : ""}
<meta name="twitter:card" content="${mediaUrl && !isVideo ? "summary_large_image" : "summary"}">
<meta name="twitter:title" content="${escapeHtml(title)}">
<meta name="twitter:description" content="${escapeHtml(description)}">
${mediaUrl && !isVideo ? `<meta name="twitter:image" content="${escapeHtml(mediaUrl)}">` : ""}
<style>
:root{color-scheme:light dark;font-family:system-ui,sans-serif}body{margin:0;min-height:100vh;display:grid;place-items:center;background:#10131b;color:#f7f7fb}.card{width:min(560px,calc(100% - 40px));padding:28px;border:1px solid #343947;border-radius:22px;background:#1a1f2b;box-sizing:border-box}h1{font-size:24px;margin:0 0 12px}p{line-height:1.55;color:#c7ccda;white-space:pre-wrap}.media{display:block;max-width:100%;max-height:55vh;border-radius:14px;margin:18px 0}.open{display:inline-block;padding:12px 18px;border-radius:999px;background:#f04a62;color:white;text-decoration:none;font-weight:650}
</style>
</head>
<body><main class="card"><h1>${escapeHtml(title)}</h1><p>${escapeHtml(description)}</p>${mediaUrl && !isVideo ? `<img class="media" src="${escapeHtml(mediaUrl)}" alt="Post media">` : ""}${mediaUrl && isVideo ? `<video class="media" controls playsinline src="${escapeHtml(mediaUrl)}"></video>` : ""}<a class="open" href="${escapeHtml(appUrl)}">Open in Skillect</a></main></body>
</html>`;

  return htmlResponse(request.method === "HEAD" ? "" : html);
});
