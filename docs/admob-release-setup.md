# AdMob release configuration

This note covers the Android AdMob configuration in Stage B. The owner has supplied Skillect production identifiers. Committing these public AdMob IDs does not activate live serving, build a release, or change the production app.

## Configured Skillect values

The Android release build reads these values from the ignored repository-root `.env` file. The signed GitHub Actions release workflow writes the supplied production AdMob IDs and `ADMOB_TEST_MODE=false` into that file automatically; no AdMob secret is needed because these are public client identifiers:

```properties
ADMOB_APP_ID=ca-app-pub-9242121456218968~2628220532
ADMOB_NATIVE_AD_UNIT_ID=ca-app-pub-9242121456218968/2945107277
ADMOB_TEST_MODE=true
```

- `ADMOB_APP_ID` is the AdMob **app ID**. It uses a tilde (`~`) before the final numeric identifier and is placed in the Android manifest metadata.
- `ADMOB_NATIVE_AD_UNIT_ID` is the **native ad unit ID**. It uses a slash (`/`) before the final numeric identifier and is used when requesting native ads.
- Debug builds force `ADMOB_TEST_MODE=true` and use Google's sample Native Ad Unit ID. Release builds force `ADMOB_TEST_MODE=false` and use the owner-supplied production Native Advanced unit. The release guard additionally requires the ignored root `.env` to explicitly contain `ADMOB_TEST_MODE=false`.

The root `.env` file is git-ignored. Do not commit it, paste credentials into source files, or put server-side credentials in Android configuration.

## Before setting test mode to false

1. In the AdMob account that owns the Skillect Android app, open the app's app settings and copy its exact Android App ID.
2. The supplied unit is the **Native Advanced** ad unit. It is used for native placements in both Feed and Shorts; do not substitute a banner, interstitial, rewarded, or another app's unit.
3. Confirm that both IDs belong to the intended Skillect AdMob app and are production identifiers, not Google's sample IDs or temporary test IDs.
4. For a local release build, add the three values to the local root `.env` file. Keep the repository's `.env.example` in test mode. The GitHub Actions signed-release workflow injects the two supplied IDs and `ADMOB_TEST_MODE=false` automatically.
5. Confirm the app's consent flow and privacy-options entry point are configured for the intended release regions and policy requirements.
6. Only after the account owner confirms the IDs and consent configuration, use the signed-release workflow.

## Build guard already present in Stage B

The Android `preReleaseBuild` guard checks that:

- the root `.env` exists and contains the required Supabase client configuration;
- the AdMob App ID and native ad unit ID match their expected formats;
- Google's published sample App ID and sample native ad unit ID are rejected; and
- `ADMOB_TEST_MODE` is explicitly `false`.

This format check cannot prove that an ID belongs to Skillect, is active, or is approved for production. That must be confirmed in the AdMob account.

## Current status

The Stage B `.env.example` and Gradle fallback contain the owner-supplied Skillect App ID and Native Advanced ad unit ID. Debug builds use Google's sample ad unit; release builds use the supplied production unit. The same Native Advanced unit is used in Feed and Shorts. The manual GitHub Actions signed-release workflow writes the production AdMob values and `ADMOB_TEST_MODE=false` into its temporary ignored `.env`; it still requires the configured Supabase and release-signing GitHub Actions secrets, plus the checked-in Firebase configuration. Local release builds still require the owner to create the ignored root `.env` with the explicit production values.

Native Advanced ad rendering and the existing UMP consent gate are integrated in the Android client. The SDK request configuration caps ad content at Google’s `MAX_AD_CONTENT_RATING_G` rating. Feed ads are inline after every eight organic posts in the vertically scrollable feed. Shorts ads appear after every eight videos as native swipe-through pager cards with a visible “Swipe up to continue” hint; they do not require a click, countdown, rewarded action, or interstitial dismissal. Debug variants force Google sample ads; release variants force the production Native Advanced unit. The release guard rejects sample IDs and requires explicit `ADMOB_TEST_MODE=false` in `.env`, alongside the existing Supabase, Firebase and signing prerequisites. No AdMob account changes, release builds, or deployments are performed by this document.
