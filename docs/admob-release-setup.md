# AdMob release configuration

This note covers the Android AdMob configuration in Stage B. It does not activate ads, change the production app, or supply production identifiers.

## Required owner-supplied values

The Android release build reads these values from the ignored repository-root `.env` file:

```properties
ADMOB_APP_ID=ca-app-pub-XXXXXXXXXXXXXXXX~YYYYYYYYYY
ADMOB_NATIVE_AD_UNIT_ID=ca-app-pub-XXXXXXXXXXXXXXXX/YYYYYYYYYY
ADMOB_TEST_MODE=false
```

- `ADMOB_APP_ID` is the AdMob **app ID**. It uses a tilde (`~`) before the final numeric identifier and is placed in the Android manifest metadata.
- `ADMOB_NATIVE_AD_UNIT_ID` is the **native ad unit ID**. It uses a slash (`/`) before the final numeric identifier and is used when requesting native ads.
- `ADMOB_TEST_MODE=false` is required for a release build. Keep test mode enabled during development and validation.

The root `.env` file is git-ignored. Do not commit it, paste credentials into source files, or put server-side credentials in Android configuration.

## Before setting test mode to false

1. In the AdMob account that owns the Skillect Android app, open the app's app settings and copy its exact Android App ID.
2. Open the native ad unit configured for Skillect and copy its exact native ad unit ID. Do not substitute a banner, interstitial, rewarded, or another app's unit.
3. Confirm that both IDs belong to the intended Skillect AdMob app and are production identifiers, not Google's sample IDs or temporary test IDs.
4. Add the three values to the local root `.env` file. Keep the repository's `.env.example` as a template only.
5. Confirm the app's consent flow and privacy-options entry point are configured for the intended release regions and policy requirements.
6. Only after the account owner confirms the IDs and consent configuration, set `ADMOB_TEST_MODE=false`.

## Build guard already present in Stage B

The Android `preReleaseBuild` guard checks that:

- the root `.env` exists and contains the required Supabase client configuration;
- the AdMob App ID and native ad unit ID match their expected formats;
- Google's published sample App ID and sample native ad unit ID are rejected; and
- `ADMOB_TEST_MODE` is explicitly `false`.

This format check cannot prove that an ID belongs to Skillect, is active, or is approved for production. That must be confirmed in the AdMob account.

## Current status

The Stage B `.env.example` uses Google’s official sample App ID and native ad unit ID with test mode enabled. These are development-only values and are explicitly rejected by the release guard. Replace them with the exact IDs copied from the Skillect app in the owner’s AdMob account before release.

Native ad rendering and the existing UMP consent gate are already integrated in the Android client. Local and CI builds now use Google sample IDs, and the release guard rejects sample IDs. Production activation still requires the account owner to supply and verify Skillect’s two production IDs. No AdMob account changes, release builds, or deployments are performed by this document.
