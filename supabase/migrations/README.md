# Supabase migration inventory

Project: `chohswyxsckpwyzlbzav`

Live database inventory updated on 2026-11-16 after applying profile follow counts and tightening follow-request RPC permissions.

## Current live recheck (2026-12-19)

A read-only Supabase catalog check was performed while reviewing Stage B. This section supersedes the historical migration-count statement above for current status; the detailed table below remains the 2026-11-16 snapshot and is not a complete current migration listing.

- The live `supabase_migrations.schema_migrations` table currently contains **91 recorded migrations**, from `20261106114348` through `20261219121530`.
- The latest recorded migration is `20261219121530_creator_content_analytics_stage_b`.
- The Stage B migration `20261219121530_creator_content_analytics_stage_b.sql` is **recorded as applied**.
- The migration grants the Edge Function's `service_role` direct **SELECT only** on the event table; event insertion is restricted to the `SECURITY DEFINER` RPC. These privileges are installed and were verified against the live catalog.
- Live catalog checks confirm that `public.creator_content_events` and `public.record_creator_content_event(uuid,uuid,uuid,text,integer)` exist. RLS is enabled; `anon` and `authenticated` cannot read the table or execute the RPC; `service_role` can SELECT and execute the RPC.
- The migration was applied through Supabase migration deployment. No existing post, profile, or user rows were rewritten.

### Stage B preflight notes

- The migration depends on the live `public.posts` table and the `auth.users` identity table; both were verified before application.
- Live schema checks confirmed the fields used by the Edge Function for posts, profiles, blocks, follows, community privacy, active community membership, and account enforcement.
- The live `community_members.status` column exists; the production community visibility policy also uses active membership.
- The migration history contains later entries than the 2026-11-16 snapshot above. The detailed inventory table below remains a historical snapshot, not a complete current migration listing.


## Migration history

The live `supabase_migrations.schema_migrations` table contains **72 recorded application migrations**, from `20261106114348` through `20261116110209`.

| Version | Migration name |
|---|---|
| 20261106114348 | repair_conversation_rls_and_harden_functions |
| 20261106114602 | prevent_direct_messages_across_blocks |
| 20261106114807 | move_rls_helpers_to_private_schema |
| 20261106115014 | notification_events_and_device_token_registry |
| 20261106120724 | teen_safety_enforcement_and_media_gate |
| 20261106121823 | moderator_content_visibility_and_appeal_limits |
| 20261106122038 | moderator_comment_visibility |
| 20261106122517 | android_push_delivery_queue_and_trigger |
| 20261106122659 | android_push_delivery_queue_and_trigger |
| 20261106122745 | message_in_app_notifications |
| 20261106122759 | conversation_read_markers_for_unread_counts |
| 20261106122919 | moderation_action_audit_triggers |
| 20261106122935 | reports_target_user_reference |
| 20261106123048 | secure_moderation_evidence_snapshots |
| 20261106123429 | text_moderation_gateway_for_user_content |
| 20261106123546 | text_moderation_gateway_for_user_content |
| 20261106123552 | audit_text_moderation_reviews |
| 20261106123948 | moderator_rejected_media_review |
| 20261106124111 | audit_media_moderation_reviews |
| 20261106132138 | enable_realtime_publication_for_social_activity |
| 20261106132416 | index_foreign_keys_and_remove_duplicate_notification_index |
| 20261106132532 | optimize_rls_auth_uid_initplans |
| 20261106132658 | schedule_moderation_evidence_retention_cleanup |
| 20261106132914 | consolidate_overlapping_moderation_rls_policies |
| 20261106133010 | restrict_owner_moderator_updates_to_authenticated |
| 20261106141223 | mvp_video_manual_moderation |
| 20261106141629 | allow_private_video_uploads |
| 20261107041830 | instant_video_publish_with_async_moderation |
| 20261107044315 | allow_media_caption_moderation_cases |
| 20261107132124 | align_profiles_security_and_global_16_plus_age |
| 20261107132955 | require_verified_16_plus_profile_for_social_writes |
| 20261107133735 | respect_private_profile_visibility |
| 20261108132710 | harden_legacy_public_function_execution |
| 20261108132907 | keep_community_member_counts_in_sync |
| 20261108133046 | maintain_post_engagement_counters |
| 20261108133101 | add_private_user_preferences |
| 20261108133202 | move_age_gate_helper_to_private_schema |
| 20261108133422 | respect_user_notification_preferences |
| 20261108133759 | realtime_new_conversation_participants |
| 20261108134028 | notify_community_posts_after_media_approval |
| 20261108134108 | allow_service_role_to_read_user_preferences |
| 20261108134304 | close_private_community_policy_gaps |
| 20261109040100 | prevent_client_age_gate_bypass |
| 20261109040241 | moderate_community_creation |
| 20261109052915 | restrict_private_community_post_visibility |
| 20261109063155 | enforce_blocked_account_visibility |
| 20261109063220 | preserve_blocked_member_labels |
| 20261109063545 | private_community_media_and_message_requests |
| 20261109063552 | create_message_request_inbox |
| 20261109064035 | publish_message_requests_realtime |
| 20261109064317 | index_private_media_and_message_request_foreign_keys |
| 20261109064324 | allow_message_request_moderation_cases |
| 20261109064830 | preserve_private_media_member_access_after_visibility_change |
| 20261109064900 | fix_private_community_media_folder_authorization |
| 20261109065008 | qualify_private_media_storage_object_path |
| 20261109065526 | cascade_community_media_assets_on_delete |
| 20261109065537 | cascade_community_posts_on_delete |
| 20261109065547 | allow_moderator_private_media_review |
| 20261109065715 | fix_public_feed_and_project_rls_helpers |
| 20261111055556 | grant_conversation_participant_execute |
| 20261111055659 | use_private_conversation_rls_helper |
| 20261115060635 | conversation_reads_last_read_at_column_update |
| 20261115060739 | conversation_activity_timestamp |
| 20261115104741 | profile_avatar_storage |
| 20261115105052 | stories_private_media_storage |
| 20261115105128 | restrict_story_table_privileges |
| 20261115105423 | hold_stories_for_moderation |
| 20261115112013 | resolve_moderation_appeals |
| 20261115113302 | realtime_account_safety |
| 20261115122721 | realtime_media_and_safety_tables |
| 20261116084057 | profile_follow_counts |
| 20261116110209 | revoke_anon_reject_follow_request |

## Inventory findings

- The live database has 27 application tables in `public`.
- All 27 have Row Level Security enabled.
- All 27 have at least one RLS policy.
- None currently has FORCE ROW LEVEL SECURITY enabled. This is not automatically a defect for Supabase service-role operations; review table ownership and bypass roles before changing it.
- The live catalog now reports no public SECURITY DEFINER function executable by `anon`. Two SECURITY DEFINER RPCs remain executable by `authenticated`: `reject_follow_request` (recipient/moderator check in the function body) and `resolve_moderation_appeal` (moderator check in the function body). Their use is intentional for signed-in workflows but remains a security-review item.
- Two migration names occur twice, each with different version identifiers. This is valid migration history; do not rename or rewrite applied entries.
- `reject_follow_request(uuid)` had inherited `PUBLIC`/`anon` execution. Migration `20261116110209` revokes those grants while preserving `authenticated` and `service_role`; catalog privileges were rechecked after applying it.

## Important limitation

This file is an inventory of applied migration identifiers, **not the original migration SQL**. The Supabase migration listing endpoint exposes versions and names but did not provide the historical SQL bodies. The current live schema was inspected separately through PostgreSQL catalogs. Do not run this README as SQL or treat this inventory as a complete restorable database backup.

Before establishing a reproducible migration baseline, export the actual current schema (tables, types, constraints, indexes, functions, triggers, grants, policies, publications, and storage policies) using the Supabase CLI or Dashboard schema export. Keep production data and secrets out of Git.

## Android follow-up migration status

- `0006_profile_avatar_storage.sql` is applied. The live `avatars` bucket is public for profile-image display, limited to JPEGs up to 12 MiB, with owner-scoped uploads and deletes.
- `0007_conversation_participants_read_update.sql` was not run as a separate local migration because the live database already has the equivalent column-only `last_read_at` grant recorded as `20261115060635`.
- `0008_conversation_activity_timestamp.sql` is represented by the live `20261115060739` migration.
- `0009_story_media_storage.sql` is applied. It creates the missing `stories` table and a **private** `stories-media` bucket. Story reads respect public/private profiles, follows, expiry, and blocks. Media is delivered through short-lived signed URLs.
- `0011_hold_stories_for_moderation.sql` is applied. New stories default to `pending`; only their owner can view them until approved. This avoids exposing unreviewed media while Sightengine credentials are unavailable.
- `0010_restrict_story_table_privileges.sql` is applied. It removes broad default grants and leaves only SELECT for guests, and SELECT/INSERT/DELETE for authenticated users.

The old `0001`–`0005` files are an inspection/bootstrap sequence for a different schema baseline. Do not run them against the evolved live project. No user rows were deleted or rewritten by these follow-up migrations.

## Live Edge Function alignment (2026-11-16)

The following production functions were deployed from the matching source files on `fix/onboarding` and then read back from Supabase to verify the deployed source matched the GitHub file:

| Function | Production version | JWT verification | Source match |
|---|---:|---|---|
| `review-video-post` | 13 | Enabled | Exact |
| `respond-message-request` | 8 | Enabled | Exact |

- `review-video-post` now retains the private-community destination bucket when a moderator approves media; it no longer forces every approved item into the public `post-media` bucket.
- `respond-message-request` now applies the 16–17-year-old recipient rule before accepting a request: the teen recipient must already follow the sender.
- Both functions still require a valid user JWT at the platform gateway and independently verify the caller and authorization in their handlers.
- The other nine production functions were already reported as matching their branch source in the preceding audit. Re-run a full source comparison before any future production release.

## Remaining dashboard and verification items

- Security Advisor still reports leaked-password protection disabled. Supabase documents this as a Pro-plan-and-above Auth setting; if this project is on Free, the setting cannot be enabled without upgrading. On an eligible plan, enable it under Authentication → Sign In / Providers → Email. See https://supabase.com/docs/guides/auth/password-security.
- Two signed-in SECURITY DEFINER RPCs remain flagged: `reject_follow_request` and `resolve_moderation_appeal`. They retain authenticated access for their respective signed-in workflows and perform authorization checks in their function bodies. Do not revoke authenticated execution or convert them to SECURITY INVOKER without a reviewed replacement.
- GitHub Actions now runs Android lint/unit tests, local Supabase migration replay plus pgTAP tests, Deno unit tests for moderation and Supabase secret-key selection, and an Android emulator launch smoke test. Results must be checked against the latest Stage B commit; cancelled runs do not count as verification. The signed-release job is intentionally skipped and no release APK is produced.


## Stage B production deployment (2026-12-19)

- Migration `20261219121530_creator_content_analytics_stage_b` is applied and recorded.
- `creator-analytics` is ACTIVE at version 1 with JWT verification enabled.
- `moderator-media-queue` is ACTIVE at version 12 and includes both pending and quarantined media for human review.
- `submit-video-post` is ACTIVE at version 34. The currently deployed version creates video posts with `moderation_hidden = false` and starts background screening.
- `review-video-post` is ACTIVE at version 24. Moderator approval saves the media approval before making the post visible and updates both `image_url` and `media_urls` for quarantine-backed media.
- `media-moderation-callback` is ACTIVE at version 25. The currently deployed callback hides a post on an explicit detected violation, but a provider failure only quarantines the media asset and does not reliably hide the already-published post.
- Production logs show Sightengine's current account returns HTTP 400 because Video Analysis is not included in its free plan. Therefore, do not treat production frame-level video screening as reliable.
- Current Stage B source behavior follows the product instruction to publish videos publicly immediately: `submit-video-post` checks the caption, creates the post with `moderation_hidden = false`, and returns a published response while Sightengine video screening runs asynchronously in the backend. A pending moderation record or a temporary asset-linking/bookkeeping failure must not hide or delay the published post; the handler retries that work in the background. The callback hides/removes a video only for an explicit detected violation. If the screening provider fails or stops without an explicit violation, the asset is marked quarantined for human review and the already-published video remains visible. This source behavior has **not** been deployed to production.
- Android AdMob source integration uses GMA Next-Gen SDK 1.7.0 and UMP 4.0.0. Test app/ad IDs are defaults; release builds require real AdMob IDs and `ADMOB_TEST_MODE=false`. Ads are gated to authenticated users whose stored date of birth confirms age 18 or older, after UMP permits requests. Guests and users aged 16–17 do not receive ads.
- Android lint and unit tests run in the Android CI workflow. An Android emulator app-launch smoke test is also configured; wait for its final result before treating device smoke testing as complete. No release APK is built.


## Private community join requests (Stage B branch work)

- Migration `20261219180000_private_community_join_requests.sql` adds pending membership requests using `community_members.status = 'pending'`.
- Public community joins remain active immediately. Signed-in users can discover private community listings, but private posts and member lists remain restricted. Private community requests remain pending until an active owner or moderator approves them.
- Approval changes the membership status to active, which uses the existing member-count trigger. Declining deletes the pending request.
- Row-level security allows requesters to read their own membership row and community managers to review requests. Approval is guarded so a manager cannot change the requester, community, or role while approving.
- Android UI and repository code now expose request, pending, approve, and decline actions. Only active members see the group-post action.
- This migration is committed to the Stage B branch only. It has **not** been applied to Supabase production. The workflow is not usable in the live app until the migration is reviewed/applied and an Android build is tested.
- Emulator launch testing is configured in GitHub Actions; the workflow must pass on the final branch head. No release APK has been built.


## Video moderation code status (Stage B branch work)

- The `auto-moderate-video` Edge Function contains a Gemini-based review implementation and remains separate from the current upload flow; `submit-video-post` does not invoke that Gemini function.
- The current upload flow starts Sightengine video screening asynchronously after publishing. Screening never delays initial publication. An explicit detected violation hides/removes the video; a provider failure is marked quarantined for human review while the already-published video remains visible.
- Do not require `GEMINI_API_KEY` for the current immediate-publication upload path. Any future moderation change must preserve immediate publication unless the product owner explicitly approves a change.
- The production deployment snapshot above is historical. The updated source behavior on this branch has not been deployed.

## Creator monetization foundation (Stage B branch only)

- Migration `20261220103000_creator_monetization_foundation.sql` adds the 18+ verification record, append-only creator earnings ledger, and manual payout request table. Skillect monetization here means **platform rewards only**; there are no paid assignments, gigs, client jobs, or marketplace workflows.
- Migration `20261220123000_issue_creator_platform_reward_rpc.sql` lets active administrators issue idempotent platform-funded reward credits only to verified adults. Admin authorization uses the trusted JWT `app_metadata.role = 'admin'` claim and denies accounts with an `account_enforcements` row; it does not depend on nonexistent `profiles.role` or `profiles.account_status` columns. Ad impressions, clicks, and rewarded-ad interactions must never be reward criteria.
- Migration `20261220140000_secure_creator_payout_transitions.sql` defines the legacy transition function but revokes execution from `PUBLIC`, `anon`, and `authenticated`. No client role can approve, process, or mark a payout paid through a manually entered transfer reference. The function is not an automated bank payout route.
- Migration `20261220170000_creator_monetization_self_status.sql` exposes only the signed-in creator's own verification status and 18+ eligibility boolean. It does not reveal verification method, verifier identity, or identity documents.
- Migration `20261220180000_admin_creator_payout_queue_rpc.sql` exposes the payout review queue only through an RPC that checks the trusted JWT `app_metadata.role = 'admin'` claim and denies accounts with an `account_enforcements` row. It returns operational payout fields only and never exposes payment credentials.
- Migration `20261220190000_secure_upi_payout_destinations.sql` stores India UPI VPAs in the non-exposed `private.creator_payout_destinations` table. Direct authenticated inserts are revoked, and execution of the legacy creator payout-request RPC is also revoked from `PUBLIC`, `anon`, and `authenticated`. The admin queue RPC can return the VPA only to an active administrator, but no client role can execute the legacy manual status-transition RPC. This schema is retained for review/compatibility only; it does not initiate a UPI payment.
- The moderation hub can read the admin queue independently from moderator permissions. Payout status transitions are disabled; there is no manual approve, processing, or paid action available to client roles. Admin queue access uses the trusted JWT app-metadata role and rejects accounts with an active enforcement row.
- Creators can read only their own ledger entries and payout requests. The request RPC retains server-side checks for profile DOB, trusted 18+ verification, verified India payout-country status, and available balance, but the Android request path fails closed and the payout UI is disabled. The only acceptable future payout route is direct server-to-server UPI execution through Skillect's own bank, if the bank explicitly offers and approves a corporate disbursement API. There is no aggregator, Razorpay, Payoneer, or manual per-creator transfer fallback. Payoneer remains paused and outside this work.
- Platform reward rates, qualification criteria, and budgets have not been approved. No automatic reward calculation or payment-provider integration is included.
- The Android creator analytics tab may display eligibility and ledger information, but its payout-request action fails closed and does not call the payout RPC. The server-side trigger remains an additional guard, not an active payout path.
- Wallet and payout history remain read-only. The admin payout queue is exposed only after the database confirms active-admin access; status actions are disabled.
- These creator-monetization migrations and app changes are committed to the Stage B branch only. They have **not** been applied to Supabase production. No direct-bank API, automated batch executor, signed bank callback verification, or reconciliation worker exists yet. Do not enable payouts until those components and bank approval are in place. No tests, builds, production migrations, deployments, transfers, or merges were performed for this follow-up.

- Migration `20261221227000_legacy_android_payout_request_compatibility.sql` restores the legacy PostgREST `INSERT` contract used by installed Android 2.2.8 and 2.2.9 clients. The RLS policy only permits a creator to insert their own new INR request; the existing server-side BEFORE INSERT trigger still enforces account ownership, verified adult status, verified India payout country, and available balance. This preserves request submission compatibility only; it does not expose UPI destinations, approve requests, or execute payments.
