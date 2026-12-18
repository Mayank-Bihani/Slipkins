# Slipkins

An ice-sliding puzzle game. Every swipe sends all the critters gliding across the frozen lake at once until a rock, the edge or another critter stops them. Land each one on the nest of its own colour.

180 levels in twelve worlds of 15 bring in rocks, holes, snowdrifts, berry dye and a third critter, then ice arrows, portals, cracked ice, buttons and gates, and ice blocks you can push, with a final world that mixes them. Each level has a par worked out by a solver, and you earn 1 to 3 stars depending on how close you get to it. 18 levels are marked hard.

- **Worlds:** Frosty Shallows is open from the start. Thin Ice opens at 30 stars, Berry Hollow at 60, Glacier Gorge at 90, Aurora Fields at 120, Summit Storm at 150, Windy Pass at 180, Portal Peaks at 210, Crystal Lake at 240, Gatehouse at 270, Ice Quarry at 300 and Frost Crown at 330. A world can also be opened early with coins.
- **First minutes:** the first three levels are short lessons with a pointer, and Coins, Daily and the Shop unlock one at a time over the first six levels.
- **Help for new players (v3.18):** a one-time pop-up names each new piece the first time it shows up and rings it on the board, level 6 gets a pointer for its first two-Slipkin swipe, an Out of moves panel opens as soon as a level can no longer be won, and levels 1 to 30 offer a free Watch the solution after a few failed tries.
- **Coins and rewards:** coins for every clear and new star, a star chest every 15 stars, a 3-level win streak (coins and a free hint), daily quests, a 7-day gift and the Daily Glide puzzle with its own streak.
- **Hats and trails:** star hats unlock as your star total grows, more hats and trails are bought with coins.
- **Shop and ads are demos:** the in-app purchases and ads are clearly labelled mocks. Nothing is charged and no ad network is used yet, in the browser or the Android debug app.
- **Play release build (v3.16):** the release app answers `storeBuild()` with true, and the game then has no demo shop items, demo ads, starter-pack offer or demo tools. The shop keeps the coin hint pack, and coin hats and trails stay in the Closet. Ads come back by themselves once the app has a real ad manager.
- **Daily reminder (Android):** after the player has tried the Daily Glide, the game asks once whether to send a reminder between 7 and 7:30 PM on days it hasn't been played (a reminder Android holds back past 10 PM is dropped). The question closes only from its own buttons. Android's notification permission is only asked after they say yes.
- **Firebase (Android):** game events go to Firebase Analytics, crashes and page errors to Crashlytics, and the app reads Remote Config and gets a Cloud Messaging token for later pushes.
- **Saved on the device:** stars, coins, opened worlds, hats, trails, streaks and settings.

The version number shows on the title screen and in the pause menu.

## What's here

| Folder | What it is |
| --- | --- |
| `web/` | The game itself: `engine.js` (slide rules and solver), `levels.js` (level layouts, each with its world, a fixed id that its saved stars are kept under, and an optional hard flag), `page.html` (UI, drawing, sound, input, economy and the demo shop), `gen.js` (level generator used while designing), `build.js` (solves every level, sets par, writes `slipkins.html`). `fonts/` holds the bundled Fredoka and Nunito fonts (SIL Open Font License). |
| `android/` | Android app that runs the game offline in a WebView, portrait only. |
| `scripts/build-android-web.js` | Builds the game and copies an offline copy (bundled fonts, no network) into `android/app/src/main/assets/www/`. |
| `.github/workflows/android.yml` | Builds the debug APK on every push to `main`. |
| `.github/workflows/release.yml` | Run by hand: builds the signed App Bundle for Google Play with the upload key from the repo's Actions secrets (see the file for the four secret names). |
| `.github/workflows/emulator-check.yml` | Run by hand only (Actions > Emulator check > Run workflow). Installs the released APK on an Android 15 emulator, swipes and plays the first six levels, checks the back button, that saves survive a restart, that game events reach the log, that the demo ads still work and that the daily reminder can be posted (`scripts/emulator-check.js`). Screenshots are kept as the `emulator-check` artifact. |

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

- `MainActivity` hosts a WebView that serves `assets/www` at `https://appassets.androidplatform.net/`, a reserved address that never touches the network. The page itself never loads anything from the internet; the app's internet permission is for Firebase.
- The page talks to the app through `window.SlipkinsNative` (`logEvent`, `enableReminders`, `remindState`, `dailyState`, `jsError`). The game is also ready for an ad manager: if the bridge adds `showAd(format, placement, id)` (answering through `window.slipkins.adDone(id, shown, earned)`) and `banner(on, left, top, width, height, pageWidth)`, the game uses them; without them it shows its demo ads.
- `Events` sends each game event to Firebase Analytics and writes it to the log under the tag `SlipkinsEvent` (`adb logcat -s SlipkinsEvent`). `Reminder` posts the daily notification.
- The emulator check starts the app with `--ez ci true`, which (in debug builds only) turns Firebase collection off for that run so test plays don't count in the real numbers.
- Swipes and taps go straight to the page. The back button goes from a level to level select, then to the title, then out of the app.
- The page follows the phone's light or dark mode. Text size is fixed so system font scaling can't break the board layout.
- Needs Android 8.0 or newer with an up-to-date Android System WebView (Chrome 123+), which Play keeps current on most phones.

### Before a store release

- The application id is `com.neurodicted.slipkins` (since v3.14; older test builds used `com.mayankbihani.slipkins` and install as a separate app). It can't change once the app is on Google Play.
- `android/app/google-services.json` is the Firebase config for project `slipkins-ec5e3`. Its API key is not a secret, but it can be limited to this Android app in Google Cloud console > Credentials.
- Add the ad setup once it is chosen, and a privacy policy that mentions Firebase and ads.
- The Play upload key lives only in the repo's Actions secrets and with its owner. Run the **Play release bundle** workflow to get the signed AAB. Use Play App Signing, so Google holds the app signing key and a lost upload key can be reset.
- The release app is signed with a different key from the debug builds, so a phone with the debug build must uninstall it before installing from Play.
- Bump `versionCode` and `versionName` in `android/app/build.gradle` for every upload.
