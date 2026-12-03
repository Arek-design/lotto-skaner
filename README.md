# Lotto Skaner

Android app for checking Polish lottery tickets (Lotto, Lotto Plus, Mini Lotto, Eurojackpot).

- `android/` – the app (WebView UI in `app/src/main/assets/www/index.html`, on-device ticket scanning with ML Kit, AdMob banner with Google UMP consent).
- `results.json` – draw results feed, updated every night; the app downloads it.
- Privacy policy and app-ads.txt live in the developer website repo `Arek-design/arek-design.github.io` (https://arek-design.github.io).
- `.github/workflows/build.yml` – builds the release bundle on every change and publishes it to the `build-output` branch (unsigned; it is signed with the upload key before uploading to Google Play).

## Before each Play Store release
1. In `android/gradle.properties` raise `appVersionCode` by 1.
2. AdMob ids are set in `admobAppId` and `admobBannerId`.
