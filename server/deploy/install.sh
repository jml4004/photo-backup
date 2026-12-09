#!/usr/bin/env bash
# Ubuntu installer for Photo Backup Server + systemd service.
# Usage:
#   sudo bash deploy/install.sh
# Optional environment overrides:
#   SERVICE_USER=photobackup   (set to your Ubuntu username to write to ~/Pictures)
#   INSTALL_DIR=/opt/photo-backup
#   CONFIG_DIR=/etc/photo-backup
#   DATA_DIR=/var/lib/photo-backup
#   PICTURES_DIR=/var/lib/photo-backup/backups/pictures

set -euo pipefail

if [[ "${EUID}" -ne 0 ]]; then
  echo "Please run as root: sudo bash deploy/install.sh" >&2
  exit 1
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SRC_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"

SERVICE_USER="${SERVICE_USER:-photobackup}"
SERVICE_GROUP="${SERVICE_GROUP:-${SERVICE_USER}}"
INSTALL_DIR="${INSTALL_DIR:-/opt/photo-backup}"
CONFIG_DIR="${CONFIG_DIR:-/etc/photo-backup}"
DATA_DIR="${DATA_DIR:-/var/lib/photo-backup}"
PICTURES_DIR="${PICTURES_DIR:-${DATA_DIR}/backups/pictures}"
DOCUMENTS_DIR="${DOCUMENTS_DIR:-${DATA_DIR}/backups/documents}"

echo "==> Installing Ubuntu system packages (python3, python3-venv, python3-pip)..."
apt-get update -qq
apt-get install -y -qq python3 python3-venv python3-pip rsync

if ! id -u "${SERVICE_USER}" >/dev/null 2>&1; then
  echo "==> Creating system user '${SERVICE_USER}'..."
  useradd --system --home-dir "${DATA_DIR}" --shell /usr/sbin/nologin "${SERVICE_USER}"
fi

echo "==> Copying application files to ${INSTALL_DIR}..."
mkdir -p "${INSTALL_DIR}" "${CONFIG_DIR}" "${DATA_DIR}/staging" "${PICTURES_DIR}" "${DOCUMENTS_DIR}"
rsync -a --delete \
  --exclude '.venv' \
  --exclude '__pycache__' \
  --exclude '.pytest_cache' \
  --exclude 'data' \
  --exclude 'config.yaml' \
  "${SRC_DIR}/" "${INSTALL_DIR}/"

echo "==> Creating Python virtual environment and installing dependencies..."
python3 -m venv "${INSTALL_DIR}/.venv"
"${INSTALL_DIR}/.venv/bin/pip" install --upgrade pip -q
"${INSTALL_DIR}/.venv/bin/pip" install -r "${INSTALL_DIR}/requirements.txt" -q

CONFIG_FILE="${CONFIG_DIR}/config.yaml"
if [[ ! -f "${CONFIG_FILE}" ]]; then
  echo "==> Creating initial ${CONFIG_FILE}..."
  ALLOWED_ROOT_PICTURES="$(dirname "${PICTURES_DIR}")"
  cat > "${CONFIG_FILE}" <<EOF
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
  database_path: "${DATA_DIR}/backup.db"
  staging_dir: "${DATA_DIR}/staging"
  allowed_roots:
    - "${DATA_DIR}/backups"
    - "${ALLOWED_ROOT_PICTURES}"

destinations:
  - id: "pictures"
    name: "Pictures"
    path: "${PICTURES_DIR}"
    organize_by: "year_month"
    enabled: true

  - id: "documents"
    name: "Documents"
    path: "${DOCUMENTS_DIR}"
    organize_by: "preserve_subpath"
    enabled: true
EOF
else
  echo "==> Keeping existing ${CONFIG_FILE}"
fi

chown -R "${SERVICE_USER}:${SERVICE_GROUP}" "${INSTALL_DIR}" "${DATA_DIR}"
chmod 640 "${CONFIG_FILE}"
chown root:"${SERVICE_GROUP}" "${CONFIG_FILE}"

echo "==> Installing systemd unit /etc/systemd/system/photo-backup.service..."
RW_PATHS="${DATA_DIR}"
if [[ "${PICTURES_DIR}" != "${DATA_DIR}"* ]]; then
  RW_PATHS="${RW_PATHS} $(dirname "${PICTURES_DIR}")"
fi
PROTECT_HOME="read-only"
if [[ "${PICTURES_DIR}" == /home/* ]]; then
  PROTECT_HOME="false"
fi

cat > /etc/systemd/system/photo-backup.service <<EOF
[Unit]
Description=Photo Backup Server (FastAPI)
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
User=${SERVICE_USER}
Group=${SERVICE_GROUP}
WorkingDirectory=${INSTALL_DIR}
Environment="PHOTO_BACKUP_CONFIG=${CONFIG_FILE}"
Environment="PYTHONUNBUFFERED=1"
ExecStart=${INSTALL_DIR}/.venv/bin/python ${INSTALL_DIR}/run.py
Restart=on-failure
RestartSec=5
TimeoutStopSec=30

NoNewPrivileges=true
PrivateTmp=true
ProtectSystem=strict
ProtectHome=${PROTECT_HOME}
ReadWritePaths=${RW_PATHS}

[Install]
WantedBy=multi-user.target
EOF

systemctl daemon-reload
systemctl enable --now photo-backup.service

echo ""
echo "===================================================================="
echo "Photo Backup Server installed and started!"
echo "  Config file : ${CONFIG_FILE}"
echo "  Service     : systemctl status photo-backup"
echo "  Logs        : journalctl -u photo-backup -f"
echo ""
echo "Next steps:"
echo "  1. Generate an API token for your Android phone:"
echo "     sudo -u ${SERVICE_USER} PHOTO_BACKUP_CONFIG=${CONFIG_FILE} ${INSTALL_DIR}/.venv/bin/python ${INSTALL_DIR}/manage.py create-token 'My Android Phone'"
echo ""
echo "  2. If your Pictures folder already has existing photos, index them so"
echo "     your phone skips duplicates:"
echo "     sudo -u ${SERVICE_USER} PHOTO_BACKUP_CONFIG=${CONFIG_FILE} ${INSTALL_DIR}/.venv/bin/python ${INSTALL_DIR}/manage.py reindex pictures"
echo "===================================================================="
