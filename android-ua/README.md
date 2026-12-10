# Breathspace UA — Android app

The Ukrainian Breathspace web app (`index_vuaXX.html`) wrapped in a small Android app.

- The page is packed **inside** the APK: works offline from install, no hosting.
- **No internet permission.** Only vibration.
- Screen stays on during an exercise; vibration goes through the phone's own vibrator.
- Garmin (Web Bluetooth) is not available inside the app; it works in the browser version.

## New APK
1. Put the new web file in the repo root (e.g. `index_vua09.html`).
2. In `version.properties`: raise `versionCode` by 1, set `versionName` and `webFile`.
3. Push. GitHub Actions builds the APK and publishes it as a release (`vua09`).

Build log and APK copy: branch `apk-builds`.

Made by Jelle (Bricolage AI).

Signed with the fixed Breathspace key when the `BS_KS_PASS` secret is set (see `android-signing/`).
