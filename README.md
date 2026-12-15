# Slipkins

An ice-sliding puzzle game. Every swipe sends all the critters gliding across the frozen lake at once until a rock, the edge or another critter stops them. Land each one on the nest of its own colour.

45 levels in three worlds of 15 bring in rocks, holes, snowdrifts, berry dye and a third critter. Each level has a par worked out by a solver, and you earn 1 to 3 stars depending on how close you get to it.

- **Worlds:** Frosty Shallows is open from the start, Thin Ice opens at 30 stars and Berry Hollow at 60.
- **Hats:** seven hats unlock as your star total grows, and every Slipkin can wear the one you pick on the Hats screen.
- **Saved on the device:** stars, opened worlds, the chosen hat and the mute setting.

## What's here

| Folder | What it is |
| --- | --- |
| `web/` | The game itself: `engine.js` (slide rules and solver), `levels.js` (level layouts, each with its world and a fixed id that its saved stars are kept under), `page.html` (UI, drawing, sound, input), `gen.js` (level generator used while designing), `build.js` (solves every level, sets par, writes `slipkins.html`). `fonts/` holds the bundled Fredoka and Nunito fonts (SIL Open Font License). |
| `android/` | Android app that runs the game offline in a WebView, portrait only. |
| `scripts/build-android-web.js` | Builds the game and copies an offline copy (bundled fonts, no network) into `android/app/src/main/assets/www/`. |
| `.github/workflows/android.yml` | Builds the debug APK on every push to `main`. |

## Play in a browser

```sh
node web/build.js
```

Then open `web/slipkins.html`. This web version loads its fonts from Google Fonts.

## Android app

### Get the APK without building

Every push to `main` builds a debug APK on GitHub Actions. It is attached to the **Latest debug build** release on the repo's Releases page, and also kept as the `slipkins-debug-apk` artifact on each workflow run.

### Install it on a phone

1. On the phone, open the repo's Releases page in the GitHub app or browser (signed in) and download `slipkins-debug.apk`.
2. Open the downloaded file. Android will ask you to allow installs from that app (Chrome, Files or GitHub). Allow it once, then tap **Install**.
3. Or, from a computer with USB debugging on: `adb install -r slipkins-debug.apk`

Updates install over the old version and keep saved progress, because every debug build is signed with the same key (`android/app/debug.keystore`). That key is for testing only; a Play Store release needs its own private upload key, which must never be committed.

### Build it yourself

Needs JDK 17 and the Android SDK (Android Studio installs both), plus Node 18 or newer.

```sh
node scripts/build-android-web.js     # after any change in web/
cd android
./gradlew assembleDebug
# APK: android/app/build/outputs/apk/debug/app-debug.apk
```

Or open the `android/` folder in Android Studio and press Run.

### How the app works

- `MainActivity` hosts a WebView that serves `assets/www` at `https://appassets.androidplatform.net/`, a reserved address that never touches the network. The app has no internet permission.
- Swipes and taps go straight to the page. The back button goes from a level to level select, then to the title, then out of the app.
- The page follows the phone's light or dark mode. Text size is fixed so system font scaling can't break the board layout.
- Needs Android 8.0 or newer with an up-to-date Android System WebView (Chrome 123+), which Play keeps current on most phones.

### Before a store release

- Pick the final name and application id. The id (`com.mayankbihani.slipkins`) can't change once the app is on Google Play.
- Create a release signing key and a `release` signing config, then build an App Bundle with `./gradlew bundleRelease`.
- Bump `versionCode` and `versionName` in `android/app/build.gradle` for every upload.
