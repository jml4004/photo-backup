# Photo Backup Server (Ubuntu + Python + FastAPI + systemd)

Self-hosted, 1-way backup API server designed for automatic Android photo and document backups.

## Key Features

- **Dynamic Multiple Destinations (No Hardcoded Paths):** Configure destinations in `config.yaml`, via the CLI (`manage.py`), or dynamically from the Android app over the REST API. All destination paths are confined inside `storage.allowed_roots` to prevent directory traversal.
- **Pre-existing Pictures Support (`reindex`):** Already have a folder of pictures on your Ubuntu server? Run `manage.py reindex <dest_id>` (or `POST /api/v1/destinations/{id}/reindex`) to hash existing files so your phone skips duplicates on first backup.
- **Safe "Delete After Backup" Verification:** Every upload is streamed to a `.part` temp file, verified against its SHA-256 checksum, atomically moved into place (never overwriting a different file), and persisted in SQLite. Only then does the server return `"verified": true, "safe_to_delete": true`. Pre-checks also verify the file still exists on disk before approving deletion.
- **Direct & Chunked Resumable Uploads:** Fast single-request upload for photos/documents, plus resumable chunked uploads for large videos or unstable cellular/remote connections.
- **LAN Wi-Fi & Remote Internet Ready:** Bearer token authentication per device, Uvicorn `--proxy-headers` support, and example Caddy / Nginx HTTPS reverse-proxy configs.

---

## Quick Start on Ubuntu (with `systemd`)

### Option 1: Install the `.deb` Package (Recommended)

Download `photo-backup-server_<version>_all.deb` from GitHub Actions (`photo-backup-server-deb` artifact) or GitHub Releases (or build it locally with `bash deploy/build-deb.sh`), then install:

```bash
sudo apt install ./photo-backup-server_0.1.0_all.deb
```

This sets up `/opt/photo-backup`, `/etc/photo-backup/config.yaml` (preserved on upgrades), the `photo-backup.service` systemd unit, and the `photo-backup-admin` CLI command:

```bash
# Create an API token for your Android phone
sudo photo-backup-admin create-token "My Android Phone"

# Index existing photos so your phone skips duplicates
sudo photo-backup-admin reindex pictures

# Optional: sort pre-existing loose photos into YYYY/MM/DD/ folders (preview first with --dry-run)
sudo photo-backup-admin organize pictures --dry-run
sudo photo-backup-admin organize pictures --prune-empty-dirs

# Check server status
sudo systemctl status photo-backup
```

> **Using an existing folder like `/home/$USER/Pictures`?**
> 1. Edit `/etc/photo-backup/config.yaml` to add `/home/$USER` under `storage.allowed_roots`.
> 2. Run `sudo systemctl edit photo-backup` and add:
>    ```ini
>    [Service]
>    User=your_ubuntu_username
>    Group=your_ubuntu_username
>    ProtectHome=false
>    ReadWritePaths=/var/lib/photo-backup /home/your_ubuntu_username/Pictures
>    ```
> 3. Restart and point the `pictures` destination at your folder:
>    ```bash
>    sudo systemctl restart photo-backup
>    sudo photo-backup-admin update-destination pictures --path /home/$USER/Pictures
>    sudo photo-backup-admin reindex pictures
>    ```

### Option 2: Install from Source with `deploy/install.sh`

Copy the `server/` directory to your Ubuntu server, then run the installer.

#### Point directly at your existing Ubuntu Pictures folder

```bash
cd server
sudo SERVICE_USER=$USER PICTURES_DIR=/home/$USER/Pictures bash deploy/install.sh
```

#### Use the dedicated `photobackup` system user

```bash
cd server
sudo bash deploy/install.sh
```

### Create a Bearer Token for Your Android Phone

```bash
sudo -u photobackup PHOTO_BACKUP_CONFIG=/etc/photo-backup/config.yaml \
  /opt/photo-backup/.venv/bin/python /opt/photo-backup/manage.py create-token "My Android Phone"
```
*(Replace `photobackup` with your `SERVICE_USER` if you used Option A.)*

### Index Existing Photos Already on the Server

```bash
sudo -u photobackup PHOTO_BACKUP_CONFIG=/etc/photo-backup/config.yaml \
  /opt/photo-backup/.venv/bin/python /opt/photo-backup/manage.py reindex pictures
```

### Manage the `systemd` Service

```bash
sudo systemctl status photo-backup
sudo systemctl restart photo-backup
sudo journalctl -u photo-backup -f
```

---

## Local Development Run

```bash
cd server
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements-dev.txt
cp config.example.yaml config.yaml
python3 manage.py create-token "Dev Phone"
python3 run.py
```

Interactive OpenAPI docs will be available at `http://localhost:8000/docs`.

---

## Remote Internet Access

- **Easiest & safest (no open ports):** Install [Tailscale](https://tailscale.com/) or WireGuard on your Ubuntu server and Android phone, and enter the Tailscale IP (`http://100.x.y.z:8000`) as the Remote URL in the Android app.
- **Public HTTPS domain:** Use Caddy (`deploy/Caddyfile.example`) or Nginx (`deploy/nginx.conf.example`) in front of `127.0.0.1:8000` (set `server.host: "127.0.0.1"` in `/etc/photo-backup/config.yaml` if only accessed through the proxy).

---

## API Endpoints Overview

All endpoints except `/api/v1/health` require `Authorization: Bearer <token>`.

| Method | Endpoint | Purpose |
|---|---|---|
| `GET` | `/api/v1/health` | Unauthenticated liveness check |
| `GET` | `/api/v1/server/info` | Server name, limits, disk usage, stats |
| `GET` | `/api/v1/destinations` | List backup destinations |
| `POST` | `/api/v1/destinations` | Create a new destination inside `allowed_roots` |
| `PATCH` | `/api/v1/destinations/{id}` | Update destination name/path/organize mode/enabled |
| `DELETE` | `/api/v1/destinations/{id}` | Unregister destination (keeps files on disk) |
| `POST` | `/api/v1/destinations/{id}/reindex` | Hash & index existing Ubuntu folder contents |
| `POST` | `/api/v1/backups/check` | Batch check SHA-256 hashes (`already_backed_up` + `safe_to_delete` vs `needs_upload`) |
| `POST` | `/api/v1/backups/upload` | Single-request multipart upload with SHA-256 verification |
| `POST` | `/api/v1/backups/uploads/init` | Start resumable chunked upload session |
| `GET` | `/api/v1/backups/uploads/{upload_id}` | Query current received byte offset for resume |
| `PUT` | `/api/v1/backups/uploads/{upload_id}/chunk?offset=N` | Append next raw byte chunk |
| `POST` | `/api/v1/backups/uploads/{upload_id}/complete` | Verify full SHA-256 and commit atomically |
| `DELETE` | `/api/v1/backups/uploads/{upload_id}` | Abort and clean up partial upload |
| `GET` | `/api/v1/backups/files` | List recently backed-up files |
| `GET/POST/DELETE` | `/api/v1/tokens` | Manage device API tokens |

---

## Running Tests

Core unit tests (runs with stdlib `unittest`, no extra deps beyond PyYAML):
```bash
python3 -m unittest discover -s tests -p "test_core.py" -v
```

Full test suite including FastAPI HTTP integration tests (requires `requirements-dev.txt`):
```bash
pytest -v
```
