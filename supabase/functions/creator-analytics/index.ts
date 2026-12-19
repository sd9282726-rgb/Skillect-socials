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

function uuid(value: unknown): value is string {
  return typeof value === "string" &&
    /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(value);
}

function isAtLeast16(value: unknown): boolean {
  if (typeof value !== "string") return false;
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(value);
  if (!match) return false;
  const year = Number(match[1]), month = Number(match[2]), day = Number(match[3]);
  const birth = new Date(Date.UTC(year, month - 1, day));
  if (birth.getUTCFullYear() !== year || birth.getUTCMonth() !== month - 1 || birth.getUTCDate() !== day) return false;
  const now = new Date();
  let age = now.getUTCFullYear() - year;
  if (now.getUTCMonth() < month - 1 || (now.getUTCMonth() === month - 1 && now.getUTCDate() < day)) age--;
  return age >= 16 && birth.getTime() <= now.getTime();
}

function query(values: Record<string, string>): string {
  return new URLSearchParams(values).toString();
}

async function rest(base: string, serviceKey: string, path: string, method = "GET", body?: unknown, prefer?: string, range?: string) {
  const response = await fetch(base + "/rest/v1/" + path, {
    method,
    headers: {
      apikey: serviceKey,
      Authorization: "Bearer " + serviceKey,
      "Content-Type": "application/json",
      ...(prefer ? { Prefer: prefer } : {}),
      ...(range ? { Range: range, "Range-Unit": "items" } : {}),
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const raw = await response.text();
  if (!response.ok) throw new Error("Analytics database operation failed: " + response.status);
  return raw ? JSON.parse(raw) : null;
}

// PostgREST may cap a response even when the caller asks for more rows.
// Walk stable, ordered ranges so creator summaries do not silently truncate
// after the first page. These reads are server-side and scoped to one owner.
async function restAll(base: string, serviceKey: string, path: string, pageSize = 1000): Promise<any[]> {
  const rows: any[] = [];
  for (let offset = 0; ; offset += pageSize) {
    const page = await rest(base, serviceKey, path, "GET", undefined, undefined,
      `${offset}-${offset + pageSize - 1}`);
    if (!Array.isArray(page)) throw new Error("Unexpected analytics query response");
    rows.push(...page);
    if (page.length < pageSize) return rows;
  }
}

async function authenticate(request: Request, base: string, anonKey: string): Promise<string | null> {
  const authorization = request.headers.get("Authorization");
  if (!authorization?.startsWith("Bearer ")) return null;
  const response = await fetch(base + "/auth/v1/user", {
    headers: { apikey: anonKey, Authorization: authorization },
  });
  if (!response.ok) return null;
  const user = await response.json();
  return uuid(user?.id) ? user.id : null;
}

async function recordEvent(
  base: string,
  serviceKey: string,
  viewerId: string,
  input: Record<string, unknown>,
) {
  const postId = input.post_id;
  const eventKey = input.event_key;
  const eventType = input.event_type;
  const reportedMs = Number(input.reported_watch_time_ms ?? 0);

  if (!uuid(postId) || !uuid(eventKey)) return json(400, { error: "Invalid content event" });
  if (eventType !== "feed_view" && eventType !== "short_playback") {
    return json(400, { error: "Unsupported content event" });
  }
  if (!Number.isFinite(reportedMs) || !Number.isInteger(reportedMs) || reportedMs < 0 || reportedMs > 300000) {
    return json(400, { error: "Invalid playback duration" });
  }
  if (eventType === "feed_view" && reportedMs < 2000) return json(400, { error: "Feed view threshold not reached" });
  if (eventType === "short_playback" && reportedMs < 5000) return json(400, { error: "Short playback threshold not reached" });

  const profiles = await rest(base, serviceKey, "profiles?" + query({
    select: "id,date_of_birth,onboarded,is_private",
    id: "in.(" + [viewerId].join(",") + ")",
  }));
  const viewer = Array.isArray(profiles) ? profiles[0] : null;
  if (!viewer?.onboarded || !isAtLeast16(viewer.date_of_birth)) {
    return json(403, { error: "Complete an eligible profile before recording analytics" });
  }

  const posts = await rest(base, serviceKey, "posts?" + query({
    select: "id,author_id,moderation_hidden,moderation_status,post_type,media_type,media_types,community_id",
    id: "eq." + postId,
    limit: "1",
  }));
  const post = Array.isArray(posts) ? posts[0] : null;
  if (!post || post.author_id === viewerId || post.moderation_hidden || post.moderation_status !== "approved") {
    return json(404, { error: "Content is not eligible for analytics" });
  }

  if (eventType === "short_playback") {
    const isVideo = post.post_type === "video" || post.media_type === "video" ||
      (Array.isArray(post.media_types) && post.media_types.some((type: unknown) => type === "video"));
    if (!isVideo) return json(400, { error: "Playback analytics are only available for video content" });
  }

  const owners = await rest(base, serviceKey, "profiles?" + query({
    select: "id,date_of_birth,onboarded,is_private",
    id: "eq." + post.author_id,
    limit: "1",
  }));
  const owner = Array.isArray(owners) ? owners[0] : null;
  if (!owner?.onboarded || !isAtLeast16(owner.date_of_birth)) {
    return json(404, { error: "Content is not eligible for analytics" });
  }

  const accountRestrictions = await rest(base, serviceKey, "account_enforcements?" + query({
    select: "user_id",
    user_id: "in.(" + [viewerId, post.author_id].join(",") + ")",
    limit: "1",
  }));
  if (Array.isArray(accountRestrictions) && accountRestrictions.length) {
    return json(403, { error: "Analytics are unavailable for restricted accounts" });
  }

  const blocks = await rest(base, serviceKey, "blocks?" + query({
    select: "id",
    or: "(and(blocker_id.eq." + viewerId + ",blocked_id.eq." + post.author_id + "),and(blocker_id.eq." + post.author_id + ",blocked_id.eq." + viewerId + "))",
    limit: "1",
  }));
  if (Array.isArray(blocks) && blocks.length) return json(403, { error: "Content is not eligible for analytics" });

  if (owner.is_private) {
    const follow = await rest(base, serviceKey, "follows?" + query({
      select: "id",
      follower_id: "eq." + viewerId,
      following_id: "eq." + post.author_id,
      limit: "1",
    }));
    if (!Array.isArray(follow) || !follow.length) return json(403, { error: "Content is not eligible for analytics" });
  }

  if (post.community_id) {
    const membership = await rest(base, serviceKey, "community_members?" + query({
      select: "user_id",
      community_id: "eq." + post.community_id,
      user_id: "eq." + viewerId,
      limit: "1",
    }));
    if (!Array.isArray(membership) || !membership.length) return json(403, { error: "Content is not eligible for analytics" });
  }

  // A server-side daily cap limits automated event floods. One event per viewer,
  // post, event type and UTC day is enforced again by a database unique constraint.
  const since = new Date();
  since.setUTCHours(0, 0, 0, 0);
  const daily = await rest(base, serviceKey, "creator_content_events?" + query({
    select: "id",
    viewer_id: "eq." + viewerId,
    created_at: "gte." + since.toISOString(),
    limit: "301",
  }));
  if (Array.isArray(daily) && daily.length >= 300) return json(429, { error: "Daily content-view limit reached" });

  const inserted = await rest(
    base,
    serviceKey,
    "creator_content_events?on_conflict=viewer_id,post_id,event_type,event_day",
    "POST",
    {
      viewer_id: viewerId,
      post_id: postId,
      event_key: eventKey,
      event_type: eventType,
      reported_watch_time_ms: eventType === "short_playback" ? Math.min(reportedMs, 300000) : 0,
    },
    "resolution=ignore-duplicates,return=representation",
  );
  return json(200, { accepted: Array.isArray(inserted) && inserted.length > 0 });
}

async function creatorSummary(base: string, serviceKey: string, userId: string) {
  const ownPosts = await restAll(base, serviceKey, "posts?" + query({
    select: "id,content,post_type,media_type,created_at,likes_count,comments_count",
    author_id: "eq." + userId,
    moderation_hidden: "eq.false",
    moderation_status: "eq.approved",
    order: "created_at.desc,id.asc",
  }));
  const postIds = ownPosts.map((post: any) => post.id).filter(uuid);
  const since = new Date(Date.now() - 30 * 24 * 60 * 60 * 1000).toISOString();
  if (!postIds.length) return { totalViews: 0, totalWatchTimeMs: 0, daily: [], topPosts: [], likes: 0, comments: 0 };

  // Keep each PostgREST IN filter bounded; a creator may have thousands
  // of posts, and one enormous URL can exceed proxy/request-line limits.
  const rows: any[] = [];
  for (let index = 0; index < postIds.length; index += 100) {
    const batch = postIds.slice(index, index + 100);
    const batchRows = await restAll(base, serviceKey, "creator_content_events?" + query({
      select: "post_id,event_type,reported_watch_time_ms,created_at",
      post_id: "in.(" + batch.join(",") + ")",
      created_at: "gte." + since,
      order: "created_at.desc,id.asc",
    }));
    rows.push(...batchRows);
  }
  const dailyMap = new Map<string, number>();
  const postMap = new Map<string, { views: number; watchTimeMs: number }>();
  let totalWatchTimeMs = 0;
  for (const event of rows) {
    const day = String(event.created_at).slice(0, 10);
    dailyMap.set(day, (dailyMap.get(day) || 0) + 1);
    const current = postMap.get(event.post_id) || { views: 0, watchTimeMs: 0 };
    current.views++;
    if (event.event_type === "short_playback") current.watchTimeMs += Number(event.reported_watch_time_ms) || 0;
    postMap.set(event.post_id, current);
    if (event.event_type === "short_playback") totalWatchTimeMs += Number(event.reported_watch_time_ms) || 0;
  }
  const daily = Array.from({ length: 30 }, (_, index) => {
    const date = new Date(Date.now() - (29 - index) * 86400000).toISOString().slice(0, 10);
    return { date, views: dailyMap.get(date) || 0 };
  });
  const postById = new Map(ownPosts.map((post: any) => [post.id, post]));
  const topPosts = Array.from(postMap.entries())
    .map(([id, stats]) => {
      const post = postById.get(id) as any;
      return { postId: id, title: String(post?.content || "").slice(0, 90), views: stats.views, watchTimeMs: stats.watchTimeMs };
    })
    .sort((a, b) => b.views - a.views)
    .slice(0, 5);
  return {
    totalViews: rows.length,
    totalWatchTimeMs,
    daily,
    topPosts,
    likes: ownPosts.reduce((sum: number, post: any) => sum + (Number(post.likes_count) || 0), 0),
    comments: ownPosts.reduce((sum: number, post: any) => sum + (Number(post.comments_count) || 0), 0),
  };
}

Deno.serve(async (request: Request) => {
  if (request.method === "OPTIONS") return new Response("ok", { headers: cors });
  if (request.method !== "POST") return json(405, { error: "Method not allowed" });
  const base = Deno.env.get("SUPABASE_URL");
  const anon = Deno.env.get("SUPABASE_ANON_KEY");
  const service = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  if (!base || !anon || !service) return json(503, { error: "Creator analytics is not configured" });

  const userId = await authenticate(request, base, anon);
  if (!userId) return json(401, { error: "Sign in to access creator analytics" });

  let input: Record<string, unknown>;
  try { input = await request.json(); } catch { return json(400, { error: "Expected JSON body" }); }
  try {
    if (input.action === "record") return await recordEvent(base, service, userId, input);
    if (input.action === "summary") {
      const summary = await creatorSummary(base, service, userId);
      return json(200, summary);
    }
    return json(400, { error: "Unsupported analytics action" });
  } catch {
    return json(503, { error: "Creator analytics is temporarily unavailable" });
  }
});
