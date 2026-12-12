# Photo Backup (Ubuntu Server + Android App)

Self-hosted, 1-way automatic backup system for Android photos and documents to an Ubuntu server — with dynamic multiple destinations, SHA-256 verification, optional local cleanup after verified backup, and per-rule Wi-Fi vs. Remote Internet controls.

## Project Structure

- [`server/`](server/README.md) — Python FastAPI + SQLite + `systemd` backend for Ubuntu (packaged as `.deb`).
- [`android/`](android/README.md) — Native Kotlin + Jetpack Compose Android phone backup app (`WorkManager`, `ContentUriTrigger`, Storage Access Framework).
- [`tv/`](tv/README.md) — Native Google TV / Android TV `DreamService` photo screensaver streaming directly from your Ubuntu server.
- [`.github/workflows/ci-build.yml`](.github/workflows/ci-build.yml) — GitHub Actions workflow that tests and builds the Ubuntu `.deb`, Android phone `.apk`, and Google TV screensaver `.apk`.

## Quick Start

1. **Install the Ubuntu server** via the `.deb` package (download `photo-backup-server-deb` from GitHub Actions / Releases, or build with `bash server/deploy/build-deb.sh`):
   ```bash
   sudo apt install ./photo-backup-server_0.1.0_all.deb
   sudo photo-backup-admin create-token "My Android Phone"
   ```
   *(Or install from source via `sudo SERVICE_USER=$USER PICTURES_DIR=/home/$USER/Pictures bash server/deploy/install.sh` — see [`server/README.md`](server/README.md).)*
2. **Download the Android APK** from the latest GitHub Actions run (`Actions` → `Build & Test` → `photo-backup-debug-apk` artifact) and install it on your phone.
3. **Connect & configure rules** in the Android app:
   - Add your Ubuntu server (Local Wi-Fi URL, optional Remote Internet URL, and Bearer token).
   - Map any Android folder to any Ubuntu destination, pick Wi-Fi Only vs. Remote Internet, and optionally enable **Delete local file after backup**.
