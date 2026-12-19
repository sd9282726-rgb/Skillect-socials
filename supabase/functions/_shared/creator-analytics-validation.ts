export function isValidUuid(value: unknown): value is string {
  return typeof value === "string" &&
    /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(value);
}

export function isExpectedViewer(authenticatedViewerId: string, expectedViewerId: unknown): boolean {
  return isValidUuid(expectedViewerId) && expectedViewerId === authenticatedViewerId;
}

export function isAtLeast16(value: unknown, now: Date = new Date()): boolean {
  if (typeof value !== "string") return false;
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(value);
  if (!match) return false;

  const year = Number(match[1]);
  const month = Number(match[2]);
  const day = Number(match[3]);
  const birth = new Date(Date.UTC(year, month - 1, day));

  // Reject impossible calendar dates rather than letting Date normalize them.
  if (
    birth.getUTCFullYear() !== year ||
    birth.getUTCMonth() !== month - 1 ||
    birth.getUTCDate() !== day
  ) return false;

  let age = now.getUTCFullYear() - year;
  if (
    now.getUTCMonth() < month - 1 ||
    (now.getUTCMonth() === month - 1 && now.getUTCDate() < day)
  ) age--;

  return age >= 16 && birth.getTime() <= now.getTime();
}

// Preserve the validated threshold value when calling the SQL RPC. The RPC
// uses it to enforce event thresholds, then stores zero for feed-view duration.
export function rpcReportedDurationMs(reportedMs: number): number {
  return Math.min(reportedMs, 300000);
}

export function validateContentEvent(input: Record<string, unknown>):
  { ok: true; postId: string; eventKey: string; eventType: "feed_view" | "short_playback"; reportedMs: number } |
  { ok: false; status: number; error: string } {
  const postId = input.post_id;
  const eventKey = input.event_key;
  const eventType = input.event_type;
  const reportedMs = input.reported_watch_time_ms;

  if (!isValidUuid(postId) || !isValidUuid(eventKey)) {
    return { ok: false, status: 400, error: "Invalid content event" };
  }
  if (eventType !== "feed_view" && eventType !== "short_playback") {
    return { ok: false, status: 400, error: "Unsupported content event" };
  }
  if (typeof reportedMs !== "number" || !Number.isFinite(reportedMs) || !Number.isInteger(reportedMs) || reportedMs < 0 || reportedMs > 300000) {
    return { ok: false, status: 400, error: "Invalid playback duration" };
  }
  if (eventType === "feed_view" && reportedMs < 2000) {
    return { ok: false, status: 400, error: "Feed view threshold not reached" };
  }
  if (eventType === "short_playback" && reportedMs < 5000) {
    return { ok: false, status: 400, error: "Short playback threshold not reached" };
  }

  return { ok: true, postId, eventKey, eventType, reportedMs };
}

// Fail closed for unknown privacy values. Public communities allow eligible
// viewers without membership; private communities require active membership.
export function canViewCommunityPost(isPrivate: unknown, hasActiveMembership: boolean): boolean {
  return isPrivate === false || (isPrivate === true && hasActiveMembership);
}
