export type ModerationDecision = "safe" | "unsafe" | "review";

export interface ParsedModerationDecision {
  decision: ModerationDecision;
  reason: string;
}

/** Parse only explicit, supported model decisions. Unknown or malformed output fails closed. */
export function parseModerationDecision(raw: string): ParsedModerationDecision | null {
  const start = raw.indexOf("{");
  const end = raw.lastIndexOf("}");
  if (start < 0 || end <= start) return null;

  let value: unknown;
  try {
    value = JSON.parse(raw.slice(start, end + 1));
  } catch {
    return null;
  }
  if (!value || typeof value !== "object" || Array.isArray(value)) return null;

  const decision = (value as Record<string, unknown>).decision;
  if (decision !== "safe" && decision !== "unsafe" && decision !== "review") return null;
  const reasonValue = (value as Record<string, unknown>).reason;
  const reason = typeof reasonValue === "string" && reasonValue.trim()
    ? reasonValue.trim().slice(0, 450)
    : "Automatic moderation decision";
  return { decision, reason };
}

/** A safe video is publishable only when its caption has also passed screening. */
export function canPublishAutomatically(decision: ModerationDecision, captionPendingReview: boolean): boolean {
  return decision === "safe" && !captionPendingReview;
}
