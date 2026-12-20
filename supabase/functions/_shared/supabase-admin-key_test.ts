import { getSupabaseAdminKey } from "./supabase-admin-key.ts";

Deno.test("prefers the current Supabase secret key", () => {
  const key = getSupabaseAdminKey((name) => name === "SUPABASE_SECRET_KEYS" ? '{"default":"sb_secret_test"}' : "legacy-test");
  if (key !== "sb_secret_test") throw new Error("Expected current secret key to be preferred");
});

Deno.test("falls back to legacy service role key during migration", () => {
  const key = getSupabaseAdminKey((name) => name === "SUPABASE_SERVICE_ROLE_KEY" ? "legacy-test" : undefined);
  if (key !== "legacy-test") throw new Error("Expected legacy fallback");
});

Deno.test("fails closed when no admin key is configured", () => {
  if (getSupabaseAdminKey(() => undefined) !== null) throw new Error("Expected missing key to return null");
});