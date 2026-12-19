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

import { buildUtcDailyWindow } from "../_shared/creator-analytics-summary.ts";
import { canViewCommunityPost, isAtLeast16, isExpectedViewer, isValidUuid, rpcReportedDurationMs, validateContentEvent } from "../_shared/creator-analytics-validation.ts";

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
  for (let offset = 0; ; ) {
    const response = await fetch(base + "/rest/v1/" + path, {
      method: "GET",
      headers: {
        apikey: serviceKey,
        Authorization: "Bearer " + serviceKey,
        Range: offset + "-" + (offset + pageSize - 1),
        "Range-Unit": "items",
        Prefer: "count=exact",
      },
    });
    if (!response.ok) throw new Error("Analytics database operation failed: " + response.status);
    const raw = await response.text();
    const page = raw ? JSON.parse(raw) : [];
    if (!Array.isArray(page)) throw new Error("Unexpected analytics query response");
    if (page.length === 0) return rows;

    const contentRange = response.headers.get("Content-Range");
    const [bounds, total = ""] = contentRange?.split("/") ?? [];
    const [startValue = "", endValue = ""] = bounds.split("-");
    const returnedStart = Number(startValue);
    const returnedEnd = Number(endValue);
    if (
      !startValue || !endValue || !total ||
      !Number.isSafeInteger(returnedStart) || !Number.isSafeInteger(returnedEnd) ||
      (total !== "*" && !Number.isSafeInteger(Number(total)))
    ) {
      throw new Error("Analytics pagination metadata is unavailable");
    }
    // Fail closed if a proxy or PostgREST deployment does not honor Range.
    // This prevents silently truncated summaries and repeated-page loops.
    if (!rangeMatch) throw new Error("Analytics pagination metadata is unavailable");
    if (returnedStart !== offset || returnedEnd - returnedStart + 1 !== page.length) {
      throw new Error("Analytics pagination range is inconsistent");
    }

    rows.push(...page);
    // Advance by the number actually returned, not the requested range size.
    // This remains complete when PostgREST max-rows is below pageSize.
    offset += page.length;
    if (total !== "*" && offset >= Number(total)) return rows;
}

async function authenticate(request: Request, base: string, anonKey: string): Promise<string | null> {
  const authorization = request.headers.get("Authorization");
  if (!authorization?.startsWith("Bearer ")) return null;
  const response = await fetch(base + "/auth/v1/user", {
    headers: { apikey: anonKey, Authorization: authorization },
  });
  // A rejected/expired token is an authentication failure; provider outages
  // and rate limits are temporary service failures and must not look like logout.
  if (response.status === 429 || response.status >= 500) {
    throw new Error("Authentication provider is temporarily unavailable");
  }
  if (!response.ok) return null;
  const user = await response.json();
  return isValidUuid(user?.id) ? user.id : null;
}

async function recordEvent(
  base: string,
  serviceKey: string,
  viewerId: string,
  input: Record<string, unknown>,
) {
  const validated = validateContentEvent(input);
  if (!validated.ok) return json(validated.status, { error: validated.error });
  const { postId, eventKey, eventType, reportedMs } = validated;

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
    select: "user_id,status",
    user_id: "in.(" + [viewerId, post.author_id].join(",") + ")",
    status: "in.(suspended,permanent)",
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
    const communities = await rest(base, serviceKey, "communities?" + query({
      select: "id,is_private",
      id: "eq." + post.community_id,
      limit: "1",
    }));
    const community = Array.isArray(communities) ? communities[0] : null;
    if (!community) return json(404, { error: "Content is not eligible for analytics" });

    // Public community posts are viewable without joining. Private community
    // posts require an active membership at the time the event is recorded.
    let hasActiveMembership = false;
    if (community.is_private === true) {
      const membership = await rest(base, serviceKey, "community_members?" + query({
        select: "user_id",
        community_id: "eq." + post.community_id,
        user_id: "eq." + viewerId,
        status: "eq.active",
        limit: "1",
      }));
      hasActiveMembership = Array.isArray(membership) && membership.length > 0;
    }
    if (!canViewCommunityPost(community.is_private, hasActiveMembership)) {
      return json(403, { error: "Content is not eligible for analytics" });
    }
  }

  // The database function serializes writes per viewer, enforces the daily
  // cap atomically, and treats either unique-key collision as a harmless replay.
  const accepted = await rest(
    base,
    serviceKey,
    "rpc/record_creator_content_event",
    "POST",
    {
      p_viewer_id: viewerId,
      p_post_id: postId,
      p_event_key: eventKey,
      p_event_type: eventType,
      p_reported_watch_time_ms: rpcReportedDurationMs(reportedMs),
    },
  );
  return json(200, { accepted: accepted === true });
}

async function creatorSummary(base: string, serviceKey: string, userId: string) {
  const ownPosts = await restAll(base, serviceKey, "posts?" + query({
    select: "id,content,post_type,media_type,created_at,likes_count,comments_count",
    author_id: "eq." + userId,
    moderation_hidden: "eq.false",
    moderation_status: "eq.approved",
    order: "created_at.desc,id.asc",
  }));
  const postIds = ownPosts.map((post: any) => post.id).filter(isValidUuid);
  const dailyWindow = buildUtcDailyWindow();
  if (!postIds.length) {
    return {
      totalViews: 0,
      totalWatchTimeMs: 0,
      daily: dailyWindow.dates.map((date) => ({ date, views: 0 })),
      topPosts: [],
      likes: 0,
      comments: 0,
    };
  }

  // Keep each PostgREST IN filter bounded; a creator may have thousands
  // of posts, and one enormous URL can exceed proxy/request-line limits.
  const rows: any[] = [];
  for (let index = 0; index < postIds.length; index += 100) {
    const batch = postIds.slice(index, index + 100);
    const batchRows = await restAll(base, serviceKey, "creator_content_events?" + query({
      select: "post_id,event_type,reported_watch_time_ms,created_at",
      post_id: "in.(" + batch.join(",") + ")",
      created_at: "gte." + dailyWindow.since,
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
  const daily = dailyWindow.dates.map((date) => ({
    date,
    views: dailyMap.get(date) || 0,
  }));
  const postById = new Map(ownPosts.map((post: any) => [post.id, post]));
  const topPosts = Array.from(postMap.entries())
    .map(([id, stats]) => {
      const post = postById.get(id) as any;
      return { postId: id, title: String(post?.content || "").slice(0, 90), views: stats.views, watchTimeMs: stats.watchTimeMs };
    })
    .sort((a, b) => b.views - a.views || a.postId.localeCompare(b.postId))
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

  let userId: string | null;
  try {
    userId = await authenticate(request, base, anon);
  } catch {
    return json(503, { error: "Authentication is temporarily unavailable" });
  }
  if (!userId) return json(401, { error: "Sign in to access creator analytics" });

  let input: Record<string, unknown>;
  try { input = await request.json(); } catch { return json(400, { error: "Expected JSON body" }); }
  if (!input || typeof input !== "object" || Array.isArray(input)) {
    return json(400, { error: "Expected a JSON object" });
  }
  try {
    if (input.action === "record") {
      // The client captures the viewer identity when the engagement qualifies.
      // Reject if the bearer token changed accounts before this request arrived.
      if (!isExpectedViewer(userId, input.viewer_id)) {
        return json(403, { error: "The active account changed before this event was submitted" });
      }
      return await recordEvent(base, service, userId, input);
    }
    if (input.action === "summary") {
      // Prevent a summary request queued for one account from returning another
      // account's private analytics after the bearer token changes.
      if (!isExpectedViewer(userId, input.viewer_id)) {
        return json(403, { error: "The active account changed before this summary was requested" });
      }
      const profiles = await rest(base, service, "profiles?" + query({
        select: "id,date_of_birth,onboarded",
        id: "eq." + userId,
        limit: "1",
      }));
      const owner = Array.isArray(profiles) ? profiles[0] : null;
      if (!owner?.onboarded || !isAtLeast16(owner.date_of_birth)) {
        return json(403, { error: "Complete an eligible profile before viewing creator analytics" });
      }
      const restrictions = await rest(base, service, "account_enforcements?" + query({
        select: "user_id,status",
        user_id: "eq." + userId,
        status: "in.(suspended,permanent)",
        limit: "1",
      }));
      if (Array.isArray(restrictions) && restrictions.length) {
        return json(403, { error: "Creator analytics are unavailable for restricted accounts" });
      }
      const summary = await creatorSummary(base, service, userId);
      return json(200, summary);
    }
    return json(400, { error: "Unsupported analytics action" });
  } catch {
    return json(503, { error: "Creator analytics is temporarily unavailable" });
  }
});
