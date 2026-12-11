"""Safe filesystem storage helpers: root confinement, sanitization, hashing, and atomic writes."""

from __future__ import annotations

import hashlib
import os
import re
import shutil
import uuid
from datetime import datetime, timezone
from pathlib import Path

from app.errors import InvalidPathError, ValidationError

SHA256_RE = re.compile(r"^[0-9a-fA-F]{64}$")
HASH_BUFFER_BYTES = 1024 * 1024  # 1 MiB


def validate_sha256(digest: str) -> str:
    cleaned = digest.strip().lower()
    if not SHA256_RE.match(cleaned):
        raise ValidationError("Invalid sha256 digest: expected 64 hexadecimal characters.")
    return cleaned


def validate_path_in_allowed_roots(target: Path, allowed_roots: tuple[Path, ...]) -> Path:
    """Resolve target and guarantee it resides inside one of the configured allowed_roots."""
    resolved_target = target.expanduser().resolve()
    for root in allowed_roots:
        resolved_root = root.expanduser().resolve()
        try:
            resolved_target.relative_to(resolved_root)
            return resolved_target
        except ValueError:
            continue
    roots_str = ", ".join(str(r) for r in allowed_roots)
    raise InvalidPathError(
        f"Path '{resolved_target}' is outside configured allowed_roots ({roots_str})."
    )


def sanitize_relative_path(relative_path: str | None, fallback_filename: str) -> Path:
    """Normalize a client-supplied relative path and reject traversal attempts."""
    raw = (relative_path or "").strip() or (fallback_filename or "").strip()
    if not raw:
        raise InvalidPathError("Filename/relative_path cannot be empty.")
    if "\x00" in raw:
        raise InvalidPathError("Path contains illegal null byte.")

    normalized = raw.replace("\\", "/").lstrip("/")
    raw_parts = [p for p in normalized.split("/") if p not in ("", ".")]
    if not raw_parts:
        raise InvalidPathError("Filename/relative_path cannot be empty.")

    safe_parts: list[str] = []
    for part in raw_parts:
        if part == "..":
            raise InvalidPathError("Path traversal ('..') is not allowed.")
        # Strip ASCII control chars
        if any(ord(ch) < 32 for ch in part):
            raise InvalidPathError("Path contains illegal control characters.")
        safe_parts.append(part)

    return Path(*safe_parts)


def compute_destination_path(
    dest_root: Path,
    organize_by: str,
    safe_rel_path: Path,
    modified_at: float | None = None,
) -> Path:
    """Compute the final file path inside dest_root according to organize_by mode."""
    resolved_root = dest_root.resolve()
    filename = safe_rel_path.name

    if organize_by == "none":
        candidate = resolved_root / filename
    elif organize_by == "preserve_subpath":
        candidate = resolved_root / safe_rel_path
    elif organize_by in ("year_month", "year_month_day"):
        if modified_at is not None and modified_at > 0:
            dt = datetime.fromtimestamp(modified_at, tz=timezone.utc)
        else:
            dt = datetime.now(timezone.utc)
        if organize_by == "year_month":
            candidate = resolved_root / f"{dt.year:04d}" / f"{dt.month:02d}" / filename
        else:
            candidate = (
                resolved_root / f"{dt.year:04d}" / f"{dt.month:02d}" / f"{dt.day:02d}" / filename
            )
    else:
        raise ValidationError(f"Unsupported organize_by mode: {organize_by}")

    resolved_candidate = candidate.resolve()
    try:
        resolved_candidate.relative_to(resolved_root)
    except ValueError as exc:
        raise InvalidPathError("Resolved destination path escapes destination root.") from exc

    return resolved_candidate


def resolve_collision_free_path(target_path: Path) -> Path:
    """Avoid overwriting an existing file with different content by appending _1, _2, ..."""
    if not target_path.exists():
        return target_path

    stem = target_path.stem
    suffix = target_path.suffix
    parent = target_path.parent
    counter = 1
    while True:
        candidate = parent / f"{stem}_{counter}{suffix}"
        if not candidate.exists():
            return candidate
        counter += 1


def atomic_commit_file(
    staged_file: Path,
    target_path: Path,
    *,
    modified_at: float | None = None,
) -> Path:
    """Atomically move a staged file to a collision-free final path and preserve mtime."""
    target_path.parent.mkdir(parents=True, exist_ok=True)
    final_path = resolve_collision_free_path(target_path)

    if modified_at is not None and modified_at > 0:
        try:
            os.utime(staged_file, (modified_at, modified_at))
        except OSError:
            pass

    try:
        # Fast path when staging and destination are on the same filesystem
        os.replace(staged_file, final_path)
    except OSError:
        # Cross-filesystem move: copy bytes only (avoid copy2 chmod/copystat failures on
        # NTFS/exFAT/SMB/shared mounts), then preserve mtime best-effort and atomically replace.
        sibling_tmp = final_path.parent / f".{final_path.name}.{uuid.uuid4().hex}.tmp"
        try:
            shutil.copyfile(staged_file, sibling_tmp)
            if modified_at is not None and modified_at > 0:
                try:
                    os.utime(sibling_tmp, (modified_at, modified_at))
                except OSError:
                    pass
            os.replace(sibling_tmp, final_path)
            staged_file.unlink(missing_ok=True)
        except Exception:
            sibling_tmp.unlink(missing_ok=True)
            raise

    return final_path


def hash_file(path: Path) -> tuple[str, int]:
    """Compute SHA-256 hex digest and byte size of a file on disk."""
    hasher = hashlib.sha256()
    total = 0
    with path.open("rb") as fh:
        while True:
            chunk = fh.read(HASH_BUFFER_BYTES)
            if not chunk:
                break
            hasher.update(chunk)
            total += len(chunk)
    return hasher.hexdigest(), total


def verify_stored_file_exists(stored_path: str, expected_size: int) -> bool:
    """Confirm a previously backed-up file is still present on disk with matching size."""
    p = Path(stored_path)
    try:
        st = p.stat()
        return p.is_file() and st.st_size == expected_size
    except OSError:
        return False


def get_disk_usage(path: Path) -> dict[str, int]:
    """Return total, used, and free bytes for the volume containing path."""
    target = path
    while not target.exists() and target.parent != target:
        target = target.parent
    usage = shutil.disk_usage(target)
    return {
        "total_bytes": usage.total,
        "used_bytes": usage.used,
        "free_bytes": usage.free,
    }
