export type EnvReader = (name: string) => string | undefined;

/** Prefer Supabase current secret keys; retain legacy service_role fallback during key migration. */
export function getSupabaseAdminKey(readEnv: EnvReader = (name) => Deno.env.get(name)): string | null {
  const secretKeysJson = readEnv("SUPABASE_SECRET_KEYS");
  if (secretKeysJson) {
    try {
      const secretKeys = JSON.parse(secretKeysJson) as Record<string, unknown>;
      const defaultKey = secretKeys.default;
      if (typeof defaultKey === "string" && defaultKey.trim()) return defaultKey.trim();
    } catch {
      // Fall through to the legacy key during migration; missing/invalid secrets still fail closed.
    }
  }
  const legacyKey = readEnv("SUPABASE_SERVICE_ROLE_KEY");
  return typeof legacyKey === "string" && legacyKey.trim() ? legacyKey.trim() : null;
}