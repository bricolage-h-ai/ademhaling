# Breathspace — Android app

The Breathspace web app (`index_vXX.html`) wrapped in a small Android app.

- The page is packed **inside** the APK: works offline, no hosting. **No internet permission.**
- At start the app adds `bridge.js` and the Inter font (`fonts.css`) to the page; the web file itself stays unchanged.
- Bridge: vibration, screen on during an exercise, Android back button asks to stop, and **heart rate from a Bluetooth watch** (standard Heart Rate service, e.g. Garmin "Broadcast heart rate") in place of Web Bluetooth.
- Permissions: vibration and Bluetooth ("Nearby devices"; on Android 11 and older also location, needed for a Bluetooth scan).

## New APK
1. Put the new web file in the repo root (e.g. `index_v67.html`).
2. In `version.properties`: raise `versionCode` by 1, set `versionName` and `webFile`.
3. Push. GitHub Actions builds the APK and publishes it as release `breathspace-v67`.

Build log and APK copy: branch `apk-builds`.

Made by Jelle (Bricolage AI).

Signed with the fixed Breathspace key when the `BS_KS_PASS` secret is set (see `android-signing/`).
