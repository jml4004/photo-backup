"""Configuration loading and validation for the Photo Backup Server."""

from __future__ import annotations

import os
import re
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

import yaml

from app.errors import ValidationError

VALID_ORGANIZE_MODES = frozenset({"none", "preserve_subpath", "year_month", "year_month_day"})
SLUG_RE = re.compile(r"^[a-z0-9][a-z0-9_-]{0,63}$")


@dataclass(frozen=True)
class ServerConfig:
    name: str = "Ubuntu Photo Backup"
    host: str = "0.0.0.0"
    port: int = 8000
    max_single_upload_bytes: int = 50 * 1024 * 1024
    chunk_size_bytes: int = 5 * 1024 * 1024
    max_file_size_bytes: int = 10 * 1024 * 1024 * 1024
    upload_session_ttl_hours: int = 24


@dataclass(frozen=True)
class SecurityConfig:
    bootstrap_token: str = ""
    allow_dynamic_destinations: bool = True


@dataclass(frozen=True)
class StorageConfig:
    database_path: Path = Path("./data/backup.db")
    staging_dir: Path = Path("./data/staging")
    allowed_roots: tuple[Path, ...] = (Path("./data/backups"),)


@dataclass(frozen=True)
class DestinationSeed:
    id: str
    name: str
    path: Path
    organize_by: str = "preserve_subpath"
    enabled: bool = True


@dataclass(frozen=True)
class AppConfig:
    server: ServerConfig = field(default_factory=ServerConfig)
    security: SecurityConfig = field(default_factory=SecurityConfig)
    storage: StorageConfig = field(default_factory=StorageConfig)
    destinations: tuple[DestinationSeed, ...] = field(default_factory=tuple)
    config_path: Path | None = None


def _resolve_path(raw: str | Path, base_dir: Path) -> Path:
    p = Path(raw).expanduser()
    if not p.is_absolute():
        p = base_dir / p
    return p.resolve()


def validate_destination_slug(slug: str) -> str:
    cleaned = slug.strip().lower()
    if not SLUG_RE.match(cleaned):
        raise ValidationError(
            "Destination id must be 1-64 chars, starting with a-z/0-9 and containing only a-z, 0-9, '-', '_'."
        )
    return cleaned


def validate_organize_mode(mode: str) -> str:
    cleaned = mode.strip().lower()
    if cleaned not in VALID_ORGANIZE_MODES:
        allowed = ", ".join(sorted(VALID_ORGANIZE_MODES))
        raise ValidationError(f"Invalid organize_by mode '{mode}'. Allowed values: {allowed}.")
    return cleaned


def _parse_int(value: Any, name: str, minimum: int = 1) -> int:
    try:
        parsed = int(value)
    except (TypeError, ValueError) as exc:
        raise ValidationError(f"Configuration value '{name}' must be an integer.") from exc
    if parsed < minimum:
        raise ValidationError(f"Configuration value '{name}' must be >= {minimum}.")
    return parsed


def load_config(config_path: str | Path | None = None) -> AppConfig:
    """Load YAML configuration and apply environment variable overrides."""
    env_path = os.environ.get("PHOTO_BACKUP_CONFIG")
    resolved_cfg_path: Path | None = None
    raw_data: dict[str, Any] = {}

    candidate = config_path or env_path
    if candidate:
        resolved_cfg_path = Path(candidate).expanduser().resolve()
        if not resolved_cfg_path.is_file():
            raise ValidationError(f"Config file not found: {resolved_cfg_path}")
        with resolved_cfg_path.open("r", encoding="utf-8") as fh:
            raw_data = yaml.safe_load(fh) or {}
        if not isinstance(raw_data, dict):
            raise ValidationError("Config file root must be a YAML mapping.")
        base_dir = resolved_cfg_path.parent
    else:
        default_local = Path("config.yaml")
        if default_local.is_file():
            resolved_cfg_path = default_local.resolve()
            with resolved_cfg_path.open("r", encoding="utf-8") as fh:
                raw_data = yaml.safe_load(fh) or {}
            base_dir = resolved_cfg_path.parent
        else:
            base_dir = Path.cwd()

    srv_raw = raw_data.get("server") or {}
    sec_raw = raw_data.get("security") or {}
    sto_raw = raw_data.get("storage") or {}
    dests_raw = raw_data.get("destinations") or []

    host = os.environ.get("PHOTO_BACKUP_HOST") or str(srv_raw.get("host", "0.0.0.0"))
    port = _parse_int(
        os.environ.get("PHOTO_BACKUP_PORT", srv_raw.get("port", 8000)),
        "server.port",
        minimum=1,
    )
    server = ServerConfig(
        name=str(srv_raw.get("name", "Ubuntu Photo Backup")).strip() or "Ubuntu Photo Backup",
        host=host,
        port=port,
        max_single_upload_bytes=_parse_int(
            srv_raw.get("max_single_upload_bytes", 50 * 1024 * 1024),
            "server.max_single_upload_bytes",
        ),
        chunk_size_bytes=_parse_int(
            srv_raw.get("chunk_size_bytes", 5 * 1024 * 1024),
            "server.chunk_size_bytes",
        ),
        max_file_size_bytes=_parse_int(
            srv_raw.get("max_file_size_bytes", 10 * 1024 * 1024 * 1024),
            "server.max_file_size_bytes",
        ),
        upload_session_ttl_hours=_parse_int(
            srv_raw.get("upload_session_ttl_hours", 24),
            "server.upload_session_ttl_hours",
        ),
    )

    bootstrap_token = os.environ.get(
        "PHOTO_BACKUP_API_TOKEN",
        str(sec_raw.get("bootstrap_token", "")),
    ).strip()
    security = SecurityConfig(
        bootstrap_token=bootstrap_token,
        allow_dynamic_destinations=bool(sec_raw.get("allow_dynamic_destinations", True)),
    )

    db_raw = os.environ.get("PHOTO_BACKUP_DB_PATH") or str(
        sto_raw.get("database_path", "./data/backup.db")
    )
    staging_raw = str(sto_raw.get("staging_dir", "./data/staging"))
    roots_raw = sto_raw.get("allowed_roots") or ["./data/backups"]
    if not isinstance(roots_raw, list) or not roots_raw:
        raise ValidationError("storage.allowed_roots must be a non-empty list of directories.")

    allowed_roots = tuple(_resolve_path(r, base_dir) for r in roots_raw)
    storage = StorageConfig(
        database_path=_resolve_path(db_raw, base_dir),
        staging_dir=_resolve_path(staging_raw, base_dir),
        allowed_roots=allowed_roots,
    )

    seeds: list[DestinationSeed] = []
    for item in dests_raw:
        if not isinstance(item, dict):
            raise ValidationError("Each entry in 'destinations' must be a mapping.")
        dest_id = validate_destination_slug(str(item.get("id", "")))
        name = str(item.get("name") or dest_id).strip()
        raw_path = item.get("path")
        if not raw_path:
            raise ValidationError(f"Destination '{dest_id}' is missing 'path'.")
        organize_by = validate_organize_mode(str(item.get("organize_by", "preserve_subpath")))
        seeds.append(
            DestinationSeed(
                id=dest_id,
                name=name,
                path=_resolve_path(str(raw_path), base_dir),
                organize_by=organize_by,
                enabled=bool(item.get("enabled", True)),
            )
        )

    return AppConfig(
        server=server,
        security=security,
        storage=storage,
        destinations=tuple(seeds),
        config_path=resolved_cfg_path,
    )
