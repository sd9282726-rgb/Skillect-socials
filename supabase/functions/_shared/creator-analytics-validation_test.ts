import { buildUtcDailyWindow } from "./creator-analytics-summary.ts";
import {
  canViewCommunityPost,
  isAtLeast16,
  isExpectedViewer,
  isValidUuid,
  rpcReportedDurationMs,
  validateContentEvent,
} from "./creator-analytics-validation.ts";

Deno.test("analytics event identity must match the authenticated viewer", () => {
  const authenticatedViewer = "123e4567-e89b-42d3-a456-426614174000";
  if (!isExpectedViewer(authenticatedViewer, authenticatedViewer)) {
    throw new Error("The matching authenticated viewer should pass");
  }
  if (isExpectedViewer(authenticatedViewer, "123e4567-e89b-42d3-a456-426614174001")) {
    throw new Error("A different account must be rejected");
  }
  if (isExpectedViewer(authenticatedViewer, "not-a-uuid")) {
    throw new Error("Malformed viewer identifiers must be rejected");
  }
});

Deno.test("UUID validation accepts canonical UUIDs and rejects malformed values", () => {
  if (!isValidUuid("123e4567-e89b-42d3-a456-426614174000")) throw new Error("Expected UUID to be valid");
  if (isValidUuid("not-a-uuid")) throw new Error("Malformed UUID must be rejected");
  if (isValidUuid(null)) throw new Error("Null must be rejected");
});

Deno.test("age eligibility requires a valid date and completed sixteenth birthday", () => {
  const now = new Date("2026-12-19T12:00:00.000Z");
  if (!isAtLeast16("2010-12-18", now)) throw new Error("Sixteenth birthday has passed");
  if (!isAtLeast16("2010-12-19", now)) throw new Error("A sixteenth birthday on the current UTC date should qualify");
  if (isAtLeast16("2010-12-20", now)) throw new Error("User is not yet 16");
  if (isAtLeast16("2010-02-30", now)) throw new Error("Impossible date must be rejected");
  if (isAtLeast16("not-a-date", now)) throw new Error("Malformed date must be rejected");
});

Deno.test("feed events enforce the two-second threshold", () => {
  const base = {
    post_id: "123e4567-e89b-42d3-a456-426614174000",
    event_key: "123e4567-e89b-42d3-a456-426614174001",
    event_type: "feed_view",
  };
  if (validateContentEvent({ ...base, reported_watch_time_ms: 1999 }).ok) {
    throw new Error("A feed event below two seconds must fail");
  }
  if (!validateContentEvent({ ...base, reported_watch_time_ms: 2000 }).ok) {
    throw new Error("A feed event at two seconds should pass");
  }
});

Deno.test("RPC receives validated feed threshold while storage remains zero for feed events", () => {
  const feed = validateContentEvent({
    post_id: "123e4567-e89b-42d3-a456-426614174000",
    event_key: "123e4567-e89b-42d3-a456-426614174001",
    event_type: "feed_view",
    reported_watch_time_ms: 2000,
  });
  if (!feed.ok) throw new Error("A feed view at the threshold should validate");
  if (rpcReportedDurationMs(feed.reportedMs) !== 2000) {
    throw new Error("The SQL RPC needs the validated feed duration to enforce its threshold");
  }
  if (rpcReportedDurationMs(5000) !== 5000 || rpcReportedDurationMs(400000) !== 300000) {
    throw new Error("RPC duration forwarding must preserve valid values and cap excessive values");
  }
});

Deno.test("short playback events enforce bounds and threshold", () => {
  const base = {
    post_id: "123e4567-e89b-42d3-a456-426614174000",
    event_key: "123e4567-e89b-42d3-a456-426614174001",
    event_type: "short_playback",
  };
  if (validateContentEvent({ ...base, reported_watch_time_ms: 4999 }).ok) {
    throw new Error("Short playback below five seconds must fail");
  }
  if (!validateContentEvent({ ...base, reported_watch_time_ms: 5000 }).ok) {
    throw new Error("Short playback at five seconds should pass");
  }
  if (validateContentEvent({ ...base, reported_watch_time_ms: 300001 }).ok) {
    throw new Error("Playback above five minutes must fail");
  }
  if (validateContentEvent({ ...base, reported_watch_time_ms: "5000" }).ok) {
    throw new Error("String durations must not be coerced into numbers");
  }
  if (validateContentEvent({ ...base, reported_watch_time_ms: true }).ok) {
    throw new Error("Boolean durations must be rejected");
  }
});

Deno.test("unsupported event types and invalid identifiers are rejected", () => {
  const base = {
    post_id: "123e4567-e89b-42d3-a456-426614174000",
    event_key: "123e4567-e89b-42d3-a456-426614174001",
    reported_watch_time_ms: 5000,
  };
  if (validateContentEvent({ ...base, event_type: "like" }).ok) {
    throw new Error("Unsupported event type must fail");
  }
  if (validateContentEvent({ ...base, post_id: "bad", event_type: "feed_view" }).ok) {
    throw new Error("Invalid post id must fail");
  }
});

Deno.test("public community posts do not require membership", () => {
  if (!canViewCommunityPost(false, false)) {
    throw new Error("A public community post should allow a non-member");
  }
  if (!canViewCommunityPost(false, true)) {
    throw new Error("A public community post should allow a member");
  }
});

Deno.test("private community posts require active membership", () => {
  if (!canViewCommunityPost(true, true)) {
    throw new Error("An active member should be eligible for a private community post");
  }
  if (canViewCommunityPost(true, false)) {
    throw new Error("A non-member or inactive member must not be eligible");
  }
});

Deno.test("unknown community privacy values fail closed", () => {
  if (canViewCommunityPost(null, true) || canViewCommunityPost("false", false)) {
    throw new Error("Unknown privacy values must not be treated as public");
  }
});


Deno.test("creator analytics uses one complete UTC calendar window for totals and daily buckets", () => {
  const window = buildUtcDailyWindow(new Date("2026-12-19T23:59:59.000Z"));
  if (window.dates.length !== 30) throw new Error("The chart window must contain 30 calendar days");
  if (window.dates[0] !== "2026-11-20" || window.dates[29] !== "2026-12-19") {
    throw new Error("The window must start 29 days before today and include today in UTC");
  }
  if (window.since !== "2026-11-20T00:00:00.000Z") {
    throw new Error("The database cutoff must match the first daily bucket at 00:00 UTC");
  }

  const acrossUtcBoundary = buildUtcDailyWindow(new Date("2026-12-20T00:00:01.000Z"));
  if (acrossUtcBoundary.dates[29] !== "2026-12-20" || acrossUtcBoundary.dates[0] !== "2026-11-21") {
    throw new Error("The window must advance at the UTC calendar boundary");
  }
});
