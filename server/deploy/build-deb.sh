#!/usr/bin/env bash
# Build an Ubuntu/Debian .deb package for Photo Backup Server.
# Usage:
#   bash server/deploy/build-deb.sh [version]
# Output:
#   server/dist/photo-backup-server_<version>_all.deb

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SERVER_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
DIST_DIR="${SERVER_DIR}/dist"

if [[ $# -ge 1 ]]; then
  VERSION="$1"
else
  VERSION="$(python3 -c "import re, pathlib; m = re.search(r'__version__\s*=\s*\"([^\"]+)\"', pathlib.Path('${SERVER_DIR}/app/__init__.py').read_text()); print(m.group(1))")"
fi

PKG_NAME="photo-backup-server"
ARCH="all"
STAGE_DIR="$(mktemp -d)"
trap 'rm -rf "${STAGE_DIR}"' EXIT

PKG_ROOT="${STAGE_DIR}/${PKG_NAME}_${VERSION}_${ARCH}"
mkdir -p \
  "${PKG_ROOT}/DEBIAN" \
  "${PKG_ROOT}/opt/photo-backup/app" \
  "${PKG_ROOT}/etc/photo-backup" \
  "${PKG_ROOT}/lib/systemd/system" \
  "${PKG_ROOT}/usr/bin" \
  "${PKG_ROOT}/usr/share/doc/${PKG_NAME}"

# Copy Python application sources (excluding caches and runtime data)
cp "${SERVER_DIR}/run.py" "${SERVER_DIR}/manage.py" "${SERVER_DIR}/requirements.txt" "${SERVER_DIR}/config.example.yaml" \
  "${PKG_ROOT}/opt/photo-backup/"
cp "${SERVER_DIR}"/app/*.py "${PKG_ROOT}/opt/photo-backup/app/"
chmod 0755 "${PKG_ROOT}/opt/photo-backup/run.py" "${PKG_ROOT}/opt/photo-backup/manage.py"
chmod 0644 "${PKG_ROOT}/opt/photo-backup/requirements.txt" "${PKG_ROOT}/opt/photo-backup/config.example.yaml"
chmod 0644 "${PKG_ROOT}/opt/photo-backup/app/"*.py

# Copy docs and reverse proxy examples
cp "${SERVER_DIR}/README.md" "${SERVER_DIR}/deploy/Caddyfile.example" "${SERVER_DIR}/deploy/nginx.conf.example" \
  "${PKG_ROOT}/usr/share/doc/${PKG_NAME}/"
chmod 0644 "${PKG_ROOT}/usr/share/doc/${PKG_NAME}/"*

# Default production config (preserved across upgrades via DEBIAN/conffiles)
cat > "${PKG_ROOT}/etc/photo-backup/config.yaml" <<'EOF'
# Photo Backup Server Configuration
# After editing this file, restart the service:
#   sudo systemctl restart photo-backup
#
# To point at an existing user directory (e.g. /home/youruser/Pictures):
#   1. Add its parent folder (e.g. /home/youruser) to storage.allowed_roots below.
#   2. Run `sudo systemctl edit photo-backup` and add:
#        [Service]
#        User=youruser
#        Group=youruser
#        ProtectHome=false
#        ReadWritePaths=/var/lib/photo-backup /home/youruser/Pictures
#   3. Run:
#        sudo systemctl restart photo-backup
#        sudo photo-backup-admin update-destination pictures --path /home/youruser/Pictures
#        sudo photo-backup-admin reindex pictures

server:
  name: "Ubuntu Photo Backup"
  host: "0.0.0.0"
  port: 8000
  max_single_upload_bytes: 52428800
  chunk_size_bytes: 5242880
  max_file_size_bytes: 10737418240
  upload_session_ttl_hours: 24

security:
  bootstrap_token: ""
  allow_dynamic_destinations: true

storage:
  database_path: "/var/lib/photo-backup/backup.db"
  staging_dir: "/var/lib/photo-backup/staging"
  allowed_roots:
    - "/var/lib/photo-backup/backups"

destinations:
  - id: "pictures"
    name: "Pictures"
    path: "/var/lib/photo-backup/backups/pictures"
    organize_by: "year_month"
    enabled: true

  - id: "documents"
    name: "Documents"
    path: "/var/lib/photo-backup/backups/documents"
    organize_by: "preserve_subpath"
    enabled: true
EOF
chmod 0640 "${PKG_ROOT}/etc/photo-backup/config.yaml"

# systemd unit file
cp "${SERVER_DIR}/deploy/photo-backup.service" "${PKG_ROOT}/lib/systemd/system/photo-backup.service"
chmod 0644 "${PKG_ROOT}/lib/systemd/system/photo-backup.service"

# Convenience admin CLI wrapper in /usr/bin
cat > "${PKG_ROOT}/usr/bin/photo-backup-admin" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail

CONFIG_FILE="${PHOTO_BACKUP_CONFIG:-/etc/photo-backup/config.yaml}"
PYTHON_BIN="/opt/photo-backup/.venv/bin/python"
MANAGE_PY="/opt/photo-backup/manage.py"

if [[ ! -x "${PYTHON_BIN}" ]]; then
  echo "Error: virtualenv not found at ${PYTHON_BIN}. Reconfigure package: sudo dpkg --configure -a" >&2
  exit 1
fi

export PHOTO_BACKUP_CONFIG="${CONFIG_FILE}"

# When run via sudo/root, drop privileges to the configured systemd service user if possible
if [[ "${EUID}" -eq 0 ]]; then
  SVC_USER="$(systemctl show -p User --value photo-backup.service 2>/dev/null || true)"
  SVC_USER="${SVC_USER:-photobackup}"
  if id -u "${SVC_USER}" >/dev/null 2>&1; then
    if command -v runuser >/dev/null 2>&1; then
      exec runuser -u "${SVC_USER}" -- env "PHOTO_BACKUP_CONFIG=${CONFIG_FILE}" "${PYTHON_BIN}" "${MANAGE_PY}" "$@"
    fi
    exec su -s /bin/bash "${SVC_USER}" -c 'PHOTO_BACKUP_CONFIG="$1" exec "$2" "$3" "${@:4}"' -- \
      photo-backup-admin "${CONFIG_FILE}" "${PYTHON_BIN}" "${MANAGE_PY}" "$@"
  fi
fi

exec "${PYTHON_BIN}" "${MANAGE_PY}" "$@"
EOF
chmod 0755 "${PKG_ROOT}/usr/bin/photo-backup-admin"

# Installed size (KiB)
INSTALLED_SIZE="$(du -sk "${PKG_ROOT}" | awk '{print $1}')"

# DEBIAN/control
cat > "${PKG_ROOT}/DEBIAN/control" <<EOF
Package: ${PKG_NAME}
Version: ${VERSION}
Section: net
Priority: optional
Architecture: ${ARCH}
Installed-Size: ${INSTALLED_SIZE}
Maintainer: Jamal <jml4004@gmail.com>
Depends: python3 (>= 3.10), python3-venv, python3-pip, systemd
Homepage: https://github.com/jml4004/photo-backup
Description: Self-hosted 1-way photo and file backup server for Ubuntu
 FastAPI-based backup server designed for automatic Android photo and document
 backups with dynamic destinations, SHA-256 verification, deduplication,
 resumable chunked uploads, and systemd integration.
EOF

# Mark config file so upgrades never overwrite user edits
cat > "${PKG_ROOT}/DEBIAN/conffiles" <<'EOF'
/etc/photo-backup/config.yaml
EOF

# DEBIAN/postinst
cat > "${PKG_ROOT}/DEBIAN/postinst" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail

case "${1:-}" in
  configure)
    if ! id -u photobackup >/dev/null 2>&1; then
      useradd --system --home-dir /var/lib/photo-backup --shell /usr/sbin/nologin photobackup
    fi

    mkdir -p \
      /var/lib/photo-backup/staging \
      /var/lib/photo-backup/backups/pictures \
      /var/lib/photo-backup/backups/documents

    if [[ ! -d /opt/photo-backup/.venv ]]; then
      echo "photo-backup-server: creating Python virtual environment..."
      python3 -m venv /opt/photo-backup/.venv
    fi

    echo "photo-backup-server: installing Python dependencies..."
    /opt/photo-backup/.venv/bin/pip install --upgrade pip -q
    /opt/photo-backup/.venv/bin/pip install -r /opt/photo-backup/requirements.txt -q

    SVC_USER="photobackup"
    SVC_GROUP="photobackup"
    if command -v systemctl >/dev/null 2>&1 && [[ -d /run/systemd/system ]]; then
      systemctl daemon-reload || true
      DETECTED_USER="$(systemctl show -p User --value photo-backup.service 2>/dev/null || true)"
      DETECTED_GROUP="$(systemctl show -p Group --value photo-backup.service 2>/dev/null || true)"
      if [[ -n "${DETECTED_USER}" ]] && id -u "${DETECTED_USER}" >/dev/null 2>&1; then
        SVC_USER="${DETECTED_USER}"
      fi
      if [[ -n "${DETECTED_GROUP}" ]] && getent group "${DETECTED_GROUP}" >/dev/null 2>&1; then
        SVC_GROUP="${DETECTED_GROUP}"
      fi
    fi

    chown -R "${SVC_USER}:${SVC_GROUP}" /opt/photo-backup /var/lib/photo-backup
    if [[ -f /etc/photo-backup/config.yaml ]]; then
      chown root:"${SVC_GROUP}" /etc/photo-backup/config.yaml
      chmod 0640 /etc/photo-backup/config.yaml
    fi

    if command -v systemctl >/dev/null 2>&1 && [[ -d /run/systemd/system ]]; then
      systemctl daemon-reload
      systemctl enable photo-backup.service >/dev/null 2>&1 || true
      systemctl restart photo-backup.service || true
    fi

    echo ""
    echo "photo-backup-server installed!"
    echo "  Config : /etc/photo-backup/config.yaml"
    echo "  Status : sudo systemctl status photo-backup"
    echo "  Token  : sudo photo-backup-admin create-token 'My Android Phone'"
    echo "  Reindex: sudo photo-backup-admin reindex pictures"
    echo ""
    ;;
esac

exit 0
EOF
chmod 0755 "${PKG_ROOT}/DEBIAN/postinst"

# DEBIAN/prerm
cat > "${PKG_ROOT}/DEBIAN/prerm" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail

case "${1:-}" in
  remove|deconfigure)
    if command -v systemctl >/dev/null 2>&1 && [[ -d /run/systemd/system ]]; then
      systemctl stop photo-backup.service >/dev/null 2>&1 || true
      systemctl disable photo-backup.service >/dev/null 2>&1 || true
    fi
    ;;
esac

exit 0
EOF
chmod 0755 "${PKG_ROOT}/DEBIAN/prerm"

# DEBIAN/postrm
cat > "${PKG_ROOT}/DEBIAN/postrm" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail

if command -v systemctl >/dev/null 2>&1 && [[ -d /run/systemd/system ]]; then
  systemctl daemon-reload || true
fi

if [[ "${1:-}" == "purge" ]]; then
  # Remove virtualenv only; NEVER delete /var/lib/photo-backup/backups (user photos)
  rm -rf /opt/photo-backup/.venv
fi

exit 0
EOF
chmod 0755 "${PKG_ROOT}/DEBIAN/postrm"

mkdir -p "${DIST_DIR}"
find "${PKG_ROOT}" -type d -exec chmod 0755 {} +
chmod 0644 "${PKG_ROOT}/DEBIAN/control" "${PKG_ROOT}/DEBIAN/conffiles"
chmod 0755 "${PKG_ROOT}/DEBIAN/postinst" "${PKG_ROOT}/DEBIAN/prerm" "${PKG_ROOT}/DEBIAN/postrm"
OUT_DEB="${DIST_DIR}/${PKG_NAME}_${VERSION}_${ARCH}.deb"
dpkg-deb --build --root-owner-group "${PKG_ROOT}" "${OUT_DEB}"

echo "Built package: ${OUT_DEB}"
