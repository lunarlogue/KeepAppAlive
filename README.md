# KeepAlive Studio (Standalone Background Keeper)

Dedicated Android app for keeping selected apps (such as Roblox or Minecraft) awake in the background. All app-cloning, Work Profile, and Shizuku code has been removed.

## Features
- Material 3 Compose UI with automatic dark/light dynamic color support.
- Lists all launchable installed apps via `PackageManager` with live search and configured favorites filter.
- Persistent `KeepAliveService` with `PARTIAL_WAKE_LOCK` / `SCREEN_DIM_WAKE_LOCK`, `WifiLock`, `StateFlow` UI sync, and `SharedPreferences` recovery.
- Real `UsageStatsManager` watchdog with `SYSTEM_ALERT_WINDOW` check and 20-second relaunch cooldown.
- Android 13+ runtime `POST_NOTIFICATIONS` prompt and **Setup** checklist tailored for **Samsung (One UI 6/7)**.

## Build With GitHub Actions
Keep your repo's binary `gradlew` and `gradle/wrapper/gradle-wrapper.jar`, add/replace the files from this ZIP (including `gradle/wrapper/gradle-wrapper.properties` pinned to Gradle `8.10.2` and `setup-android@v4`), and push to `main`.

## Vendor Setup (Samsung)
1. Open Settings > Device care > Battery > Background usage limits.
2. Turn off "Put unused apps to sleep" or add both KeepAlive and Roblox to "Never sleeping apps".
3. Open Roblox App Info > Battery > select "Unrestricted".
4. In Recents, tap the Roblox icon and choose "Keep open" (padlock icon).
