# Photo Backup Android App (Kotlin + Jetpack Compose)

Native Android 1-way automatic backup client for the Ubuntu Python Photo Backup Server (`../server`).

## Key Features

- **Multiple Ubuntu Servers & Dynamic Destinations (Nothing Hardcoded):**
  - Add one or more Ubuntu servers with both a **Local Wi-Fi URL** (`http://192.168.x.x:8000`) and an optional **Remote Internet URL** (`https://backup.yourdomain.com` or Tailscale IP).
  - Fetch existing server destinations, create new destination folders directly from the app, or trigger a server-side `reindex` on your existing Ubuntu pictures folder.
- **Multiple Folder → Destination Rules:**
  - Use Android's folder picker (Storage Access Framework) to map any phone folder (`DCIM/Camera`, `Documents`, `Download`, etc.) to any destination on any server.
- **Automatic Backups:**
  - `WorkManager` **`ContentUriTrigger`** watches `MediaStore` for newly created photos, videos, and files and automatically triggers a backup.
  - Periodic 15-minute `WorkManager` scan catches new files in arbitrary SAF document folders and retries anything deferred while offline.
  - `BootReceiver` re-arms watchers automatically after a phone restart.
- **Network Mode Choice per Rule:**
  - **Wi-Fi Only (Local LAN):** Only runs on Wi-Fi using the Local LAN URL.
  - **Any Wi-Fi (Local + Remote):** Only runs on Wi-Fi; tries Local URL first, then falls back to Remote Internet URL.
  - **Wi-Fi + Cellular (Remote Internet):** Runs anywhere—uses Local URL on home Wi-Fi and Remote URL on cellular/away Wi-Fi.
- **Safe 1-Way Backup + Optional Local Deletion:**
  - Computes SHA-256 locally, checks the server to skip duplicates, streams direct or chunked uploads, and **only** removes the local file (when enabled per rule) after the server returns `verified = true`, `safe_to_delete = true`, and a matching SHA-256 digest.

## Building & Running

### Option 1: Android Studio (Recommended)
1. Open the `android/` directory in **Android Studio Ladybug (2024.2+)** or newer.
2. Let Gradle sync download dependencies (JDK 17+ and Android SDK 35).
3. Run unit tests (`./gradlew testDebugUnitTest`) or install directly to your Android phone via USB/Wi-Fi debugging.

### Option 2: Command Line (with Android SDK & Gradle installed)
```bash
cd android
gradle wrapper   # generates gradlew / gradlew.bat once if not already present
./gradlew testDebugUnitTest
./gradlew assembleDebug
```
The debug APK is generated at `android/app/build/outputs/apk/debug/app-debug.apk`.

## First-Time Setup on Your Phone

1. Open the **Servers** tab → tap **+** → enter your Ubuntu server's Local Wi-Fi URL, optional Remote Internet URL, and the Bearer token generated on Ubuntu (`manage.py create-token "My Phone"`).
2. Tap **Test & Load** to verify connectivity and load your server destinations (tap **Reindex** on `pictures` if your Ubuntu folder already has existing photos).
3. Open the **Rules** tab → tap **+** → pick an Android folder, choose your destination, pick your Network Mode (Wi-Fi Only vs. Remote Internet), and optionally enable **Delete local file after backup**.
4. Tap **Sync All** (or let automatic triggers handle every new picture and document going forward).
