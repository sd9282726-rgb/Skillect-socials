import { canPublishAutomatically, parseModerationDecision } from "./decision.ts";

Deno.test("accepts an explicit safe decision", () => {
  const result = parseModerationDecision('{"decision":"safe","reason":"No policy issue"}');
  if (result?.decision !== "safe" || result.reason !== "No policy issue") throw new Error("Expected explicit safe decision");
});

Deno.test("recognizes an explicit unsafe decision", () => {
  const result = parseModerationDecision('{"decision":"unsafe","reason":"Graphic violence"}');
  if (result?.decision !== "unsafe") throw new Error("Expected unsafe decision");
});

Deno.test("keeps ambiguous review decisions distinct from unsafe", () => {
  const result = parseModerationDecision('```json\n{"decision":"review","reason":"Age is unclear"}\n```');
  if (result?.decision !== "review") throw new Error("Expected review decision");
});

Deno.test("fails closed on malformed and unsupported model output", () => {
  if (parseModerationDecision("not json") !== null) throw new Error("Malformed output must fail closed");
  if (parseModerationDecision('{"decision":"maybe"}') !== null) throw new Error("Unsupported decision must fail closed");
});

Deno.test("bounds the reason text", () => {
  const result = parseModerationDecision(JSON.stringify({ decision: "safe", reason: "x".repeat(900) }));
  if (result?.reason.length !== 450) throw new Error("Reason must be limited to 450 characters");
});
Deno.test("keeps a video hidden when its caption needs human review", () => {
  if (canPublishAutomatically("safe", true)) throw new Error("Caption review must block automatic publication");
});

Deno.test("publishes only safe videos with approved captions", () => {
  if (!canPublishAutomatically("safe", false)) throw new Error("Safe video with approved caption should publish");
  if (canPublishAutomatically("review", false)) throw new Error("Ambiguous video must not publish");
  if (canPublishAutomatically("unsafe", false)) throw new Error("Unsafe video must not publish");
});
