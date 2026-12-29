# KeepAlive Studio — Full Android Project (v2.0)

Upgraded drop-in package ready for **lunarlogue/KeepAppAlive** and GitHub Actions APK builds.

## What Was Fixed & Upgraded
- **Real Installed App Picker**: `MainActivity.kt` now queries `PackageManager` for every launchable app on your phone, with live search, filter chips, and configured favorites pinned at the top.
- **Persistent Service State**: `KeepAliveService` exposes a live `StateFlow` and saves active state to `SharedPreferences`, so reopening the app shows the exact running guard and elapsed uptime.
- **Android 13+ Runtime Notifications**: Requests `POST_NOTIFICATIONS` directly from the UI so the ongoing foreground service notification stays visible.
- **Working UsageStatsManager Watchdog**: Replaced the stub with real `UsageStatsManager` checks, `SYSTEM_ALERT_WINDOW` checks, and a 20s relaunch cooldown.
- **Full Material 3 Compose UI (3 Tabs)**: `Apps`, `Cloner` (Work Profile detection + copyable Shizuku ADB commands), and `Setup` (real permission status & settings intents + Samsung tuning steps).
- **Complete Resources & CI**: Includes `ic_launcher.xml`, `strings.xml`, `themes.xml`, `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`, and `.github/workflows/build.yml`.

## Drop Into Your Existing GitHub Repo
Keep your existing `gradlew`, `gradle/wrapper/*` folder, and replace/add the files from this ZIP inside `lunarlogue/KeepAppAlive`. Push to `main` and GitHub Actions will build the new `app-debug.apk`.

## Device Tuning (Samsung)
1. Open Settings > Device care > Battery > Background usage limits.
2. Turn off "Put unused apps to sleep" or add both KeepAlive and Roblox to "Never sleeping apps".
3. Open Roblox App Info > Battery > select "Unrestricted".
4. In Recents, tap the Roblox icon and choose "Keep open" (padlock icon).
