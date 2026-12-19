# Security Policy

## Supported versions

Security fixes are made against the maintained application baseline. Do not assume an older APK or branch contains current protections.

## Reporting a vulnerability

Please do not report exploitable vulnerabilities, credentials, personal data, or private user content in a public issue or discussion.

Use GitHub's **Report a vulnerability** flow (Security tab / Advisories) when private vulnerability reporting is enabled. If that option is unavailable, contact the repository owner privately through GitHub and include only the minimum information needed to reproduce the issue.

Do not access, modify, download, or retain another person's data while validating a suspected issue. Do not perform denial-of-service testing, credential stuffing, or tests against production accounts without explicit written authorization.

## Security requirements for contributors

- Never commit passwords, API secret keys, service-role keys, signing keystores, signing passwords, access tokens, private certificates, or production exports.
- The Android app may contain only the Supabase publishable/legacy anon client key. It must never contain the Supabase service-role key, database password, or any other privileged server secret.
- Store CI and release credentials only in GitHub Actions secrets or a dedicated secret manager. Never print secrets in workflow logs.
- All client-accessible database tables must have reviewed Row Level Security (RLS) policies. RLS policies must enforce ownership and visibility, not merely require the `authenticated` role.
- Keep privileged database functions narrowly scoped. Any `SECURITY DEFINER` function must use a fixed safe `search_path`, verify the caller and authorization inside the function, and grant execution only to required roles.
- Do not trust client-supplied viewer IDs, watch durations, view counts, creator earnings, payout amounts, or moderation decisions.
- Creator earnings must be calculated and recorded server-side from validated, deduplicated events. Never expose payout credentials or financial account details to the Android client.
- Do not change production database schema by replaying repository migrations until the live schema and migration history have been reconciled.
- Do not run destructive SQL, disable RLS, change database network allowlists, rotate production credentials, or deploy Edge Functions without a reviewed change and a tested recovery plan.

## Review checklist

Before merging a security-sensitive change:

1. Review the complete diff and all changed workflows.
2. Run Android lint, unit tests, and compilation.
3. Review Supabase Security Advisors and inspect affected policies, grants, and function definitions.
4. Verify that no privileged secret is present in source, build output, logs, or client configuration.
5. Test authorization with both allowed and denied users, including private profiles, blocked users, private communities, and moderator-only actions where relevant.
6. Keep the change on a feature branch until verification is complete.
