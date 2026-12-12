"""Safe filesystem storage helpers: root confinement, sanitization, hashing, and atomic writes."""

from __future__ import annotations

import hashlib
import os
import re
import shutil
import struct
import uuid
from datetime import datetime, timezone
from pathlib import Path

from app.errors import InvalidPathError, ValidationError

SHA256_RE = re.compile(r"^[0-9a-fA-F]{64}$")
HASH_BUFFER_BYTES = 1024 * 1024  # 1 MiB
FILENAME_DATE_RE = re.compile(
    r"(?:^|[^0-9])(199\d|20\d{2})[-_.]?(0[1-9]|1[0-2])[-_.]?(0[1-9]|[12]\d|3[01])(?:[^0-9]|$)"
)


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


def _parse_exif_datetime_str(raw: str) -> float | None:
    cleaned = raw.strip().rstrip("\x00").strip()
    if len(cleaned) < 10:
        return None
    for fmt in ("%Y:%m:%d %H:%M:%S", "%Y-%m-%d %H:%M:%S", "%Y:%m:%d"):
        try:
            dt = datetime.strptime(cleaned[: len(fmt) + 2].strip(), fmt)
            if 1990 <= dt.year <= 2099:
                return dt.replace(tzinfo=timezone.utc).timestamp()
        except ValueError:
            continue
    return None


def _extract_jpeg_exif_timestamp(path: Path) -> float | None:
    """Minimal stdlib-only JPEG EXIF DateTimeOriginal/DateTime reader."""
    try:
        with path.open("rb") as fh:
            if fh.read(2) != b"\xff\xd8":
                return None
            # Scan JPEG markers up to SOS (0xDA) or 256 KiB
            bytes_scanned = 2
            while bytes_scanned < 256 * 1024:
                marker_start = fh.read(1)
                if not marker_start:
                    return None
                if marker_start != b"\xff":
                    return None
                marker = fh.read(1)
                while marker == b"\xff":
                    marker = fh.read(1)
                if not marker or marker in (b"\xd9", b"\xda"):
                    return None
                seg_len_raw = fh.read(2)
                if len(seg_len_raw) < 2:
                    return None
                seg_len = struct.unpack(">H", seg_len_raw)[0]
                if seg_len < 2:
                    return None
                if marker == b"\xe1":  # APP1 (EXIF)
                    payload = fh.read(seg_len - 2)
                    if payload.startswith(b"Exif\x00\x00"):
                        return _parse_tiff_exif_timestamp(payload[6:])
                else:
                    fh.seek(seg_len - 2, os.SEEK_CUR)
                bytes_scanned += 2 + seg_len
    except OSError:
        return None
    return None


def _parse_tiff_exif_timestamp(tiff: bytes) -> float | None:
    if len(tiff) < 8:
        return None
    byte_order = tiff[:2]
    if byte_order == b"II":
        endian = "<"
    elif byte_order == b"MM":
        endian = ">"
    else:
        return None

    try:
        magic, ifd0_offset = struct.unpack(f"{endian}HI", tiff[2:8])
        if magic != 42 or ifd0_offset >= len(tiff):
            return None

        def read_ifd(offset: int) -> dict[int, tuple[int, int, bytes]]:
            entries: dict[int, tuple[int, int, bytes]] = {}
            if offset + 2 > len(tiff):
                return entries
            count = struct.unpack(f"{endian}H", tiff[offset : offset + 2])[0]
            pos = offset + 2
            for _ in range(count):
                if pos + 12 > len(tiff):
                    break
                tag, typ, cnt = struct.unpack(f"{endian}HHI", tiff[pos : pos + 8])
                val_raw = tiff[pos + 8 : pos + 12]
                entries[tag] = (typ, cnt, val_raw)
                pos += 12
            return entries

        def read_ascii(entry: tuple[int, int, bytes]) -> str | None:
            typ, cnt, val_raw = entry
            if typ != 2 or cnt <= 0:
                return None
            if cnt <= 4:
                raw_bytes = val_raw[:cnt]
            else:
                val_off = struct.unpack(f"{endian}I", val_raw)[0]
                if val_off + cnt > len(tiff):
                    return None
                raw_bytes = tiff[val_off : val_off + cnt]
            return raw_bytes.decode("ascii", errors="ignore")

        ifd0 = read_ifd(ifd0_offset)
        # Prefer ExifIFD DateTimeOriginal (0x9003) / DateTimeDigitized (0x9004)
        exif_ptr = ifd0.get(0x8769)
        if exif_ptr is not None:
            exif_offset = struct.unpack(f"{endian}I", exif_ptr[2])[0]
            exif_ifd = read_ifd(exif_offset)
            for tag in (0x9003, 0x9004):
                entry = exif_ifd.get(tag)
                if entry is not None:
                    text = read_ascii(entry)
                    if text:
                        ts = _parse_exif_datetime_str(text)
                        if ts is not None:
                            return ts

        # Fall back to IFD0 DateTime (0x0132)
        dt_entry = ifd0.get(0x0132)
        if dt_entry is not None:
            text = read_ascii(dt_entry)
            if text:
                return _parse_exif_datetime_str(text)
    except struct.error:
        return None
    return None


def extract_filename_timestamp(filename: str) -> float | None:
    """Extract a YYYY-MM-DD date embedded in common camera/phone filenames."""
    match = FILENAME_DATE_RE.search(filename)
    if not match:
        return None
    year, month, day = int(match.group(1)), int(match.group(2)), int(match.group(3))
    try:
        dt = datetime(year, month, day, 12, 0, 0, tzinfo=timezone.utc)
        return dt.timestamp()
    except ValueError:
        return None


def resolve_file_sort_timestamp(path: Path, *, use_mtime_only: bool = False) -> float:
    """Determine best timestamp for date-folder organization: EXIF -> filename -> file mtime."""
    if not use_mtime_only:
        if path.suffix.lower() in (".jpg", ".jpeg"):
            exif_ts = _extract_jpeg_exif_timestamp(path)
            if exif_ts is not None:
                return exif_ts
        name_ts = extract_filename_timestamp(path.name)
        if name_ts is not None:
            return name_ts
    return path.stat().st_mtime
