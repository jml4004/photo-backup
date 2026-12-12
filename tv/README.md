# Photo Backup Google TV Screensaver (`tv/`)

Native Android TV / Google TV `DreamService` screensaver that streams photos directly from your Ubuntu Photo Backup server (`0.2.0+`).

## Features

- **System-wide Google TV Screensaver (`DreamService`)** + in-app **Preview Slideshow** mode.
- **Living-Room Photo Frame Polish:**
  - EXIF rotation correction (portrait photos are never sideways).
  - Memory-safe downsampling to TV resolution (handles 48MP phone photos without OOM on Chromecast sticks).
  - Smooth crossfade transitions + blurred ambient backdrop behind portrait photos (or optional Fill Crop).
  - Toggleable subtle Ken Burns zoom, live clock, and photo date overlay with gentle anti-burn-in shift.
- **TV Remote (D-pad) Setup UI:** Enter your Ubuntu server URL & token, pick any destination with **Test & Pick Destination**, and customize interval/order/overlays.

## Setup on Google TV

### 1. Upgrade Ubuntu Server to `0.2.0+` & Create a Read-Only TV Token
```bash
sudo apt install ./photo-backup-server_0.2.0_all.deb
sudo photo-backup-admin create-token "Google TV" --non-admin
```
*(Using `--non-admin` creates a safe read-only token for your TV.)*

### 2. Install the TV APK on Google TV
Download `photo-backup-tv-screensaver-debug-apk` from GitHub Actions, unzip `photo-backup-tv-screensaver-debug.apk`, and install via ADB:
```bash
adb connect <google-tv-ip>:5555
adb install -r photo-backup-tv-screensaver-debug.apk
```
*(Or sideload using a file manager / Downloader app on Google TV.)*

### 3. Configure in the App
Open **Photo Backup TV** on your Google TV:
1. Enter your Ubuntu Server URL (`http://<ubuntu-lan-ip>:8000`) and the `pb_...` token.
   *(Tip: Use the Google TV phone remote app or `adb shell input text "..."` to paste the token easily!)*
2. Select **Test & Pick Destination** → choose `jellyfin-photos` (or whichever destination you want).
3. Select **Preview Slideshow** to test immediately (press D-pad Right to skip to the next photo).

### 4. Activate as the System Google TV Screensaver (via ADB)
Google TV hides third-party screensavers from its Ambient Mode menu, so enable it once via ADB:
```bash
# Optional: save your current default first
adb shell settings get secure screensaver_components

# Set Photo Backup TV as the system screensaver
adb shell settings put secure screensaver_enabled 1
adb shell settings put secure screensaver_components com.photobackup.tv/.dream.PhotoDreamService
adb shell settings put secure screensaver_activate_on_sleep 1
```

To test the system screensaver immediately without waiting for idle timeout:
```bash
adb shell am start -n com.android.systemui/.Somnambulator
```
