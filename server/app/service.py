"""Core backup service orchestrating destinations, verification, direct & chunked uploads."""

from __future__ import annotations

import hashlib
import os
import shutil
import sqlite3
import subprocess
import uuid
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Iterable

from app import __version__
from app.auth import AuthManager
from app.config import (
    AppConfig,
    validate_destination_slug,
    validate_organize_mode,
)
from app.database import (
    BackedUpFileRecord,
    Database,
    DestinationRecord,
    UploadSessionRecord,
    utc_now_iso,
)
from app.errors import (
    ChecksumMismatchError,
    ConflictError,
    ForbiddenError,
    NotFoundError,
    PayloadTooLargeError,
    ValidationError,
)
from app.storage import (
    atomic_commit_file,
    compute_destination_path,
    get_disk_usage,
    hash_file,
    resolve_collision_free_path,
    resolve_file_sort_timestamp,
    sanitize_relative_path,
    validate_path_in_allowed_roots,
    validate_sha256,
    verify_stored_file_exists,
)


class BackupService:
    """Stateless business-logic façade over SQLite and filesystem storage."""

    def __init__(self, config: AppConfig, db: Database, auth: AuthManager):
        self.config = config
        self.db = db
        self.auth = auth

    def initialize(self) -> None:
        """Prepare directories, initialize SQLite schema, and seed configured destinations."""
        self.config.storage.staging_dir.mkdir(parents=True, exist_ok=True)
        for root in self.config.storage.allowed_roots:
            root.mkdir(parents=True, exist_ok=True)

        self.db.initialize()

        if self.db.get_meta("destinations_seeded") != "1":
            for seed in self.config.destinations:
                if self.db.get_destination(seed.id) is not None:
                    continue
                validated = validate_path_in_allowed_roots(
                    seed.path, self.config.storage.allowed_roots
                )
                validated.mkdir(parents=True, exist_ok=True)
                self.db.create_destination(
                    dest_id=seed.id,
                    name=seed.name,
                    path=str(validated),
                    organize_by=seed.organize_by,
                    enabled=seed.enabled,
                )
            self.db.set_meta("destinations_seeded", "1")

        self.cleanup_expired_sessions()

    # ── Server Info ─────────────────────────────────────────────────────────

    def get_server_info(self) -> dict[str, Any]:
        dests = self.db.list_destinations()
        total_files = 0
        total_bytes = 0
        for d in dests:
            cnt, size = self.db.destination_stats(d.id)
            total_files += cnt
            total_bytes += size

        roots_disk = [
            {
                "path": str(root),
                **get_disk_usage(root),
            }
            for root in self.config.storage.allowed_roots
        ]

        return {
            "name": self.config.server.name,
            "version": __version__,
            "allow_dynamic_destinations": self.config.security.allow_dynamic_destinations,
            "limits": {
                "max_single_upload_bytes": self.config.server.max_single_upload_bytes,
                "chunk_size_bytes": self.config.server.chunk_size_bytes,
                "max_file_size_bytes": self.config.server.max_file_size_bytes,
                "upload_session_ttl_hours": self.config.server.upload_session_ttl_hours,
            },
            "allowed_roots": roots_disk,
            "stats": {
                "destination_count": len(dests),
                "backed_up_files": total_files,
                "backed_up_bytes": total_bytes,
            },
        }

    # ── Destination Management ──────────────────────────────────────────────

    def _serialize_destination(self, dest: DestinationRecord) -> dict[str, Any]:
        file_count, total_bytes = self.db.destination_stats(dest.id)
        dest_path = Path(dest.path)
        return {
            "id": dest.id,
            "name": dest.name,
            "path": dest.path,
            "organize_by": dest.organize_by,
            "enabled": dest.enabled,
            "file_count": file_count,
            "total_bytes": total_bytes,
            "disk": get_disk_usage(dest_path),
            "created_at": dest.created_at,
            "updated_at": dest.updated_at,
        }

    def _resolve_destination_path(self, raw_path: str) -> Path:
        cleaned = raw_path.strip()
        if not cleaned:
            raise ValidationError("Destination path cannot be empty.")
        candidate = Path(cleaned).expanduser()
        if not candidate.is_absolute():
            candidate = self.config.storage.allowed_roots[0] / candidate
        return validate_path_in_allowed_roots(candidate, self.config.storage.allowed_roots)

    def list_destinations(self, *, enabled_only: bool = False) -> list[dict[str, Any]]:
        return [
            self._serialize_destination(d)
            for d in self.db.list_destinations(enabled_only=enabled_only)
        ]

    def get_destination_details(self, dest_id: str) -> dict[str, Any]:
        dest = self.db.get_destination(dest_id)
        if dest is None:
            raise NotFoundError(f"Destination '{dest_id}' not found.")
        return self._serialize_destination(dest)

    def _require_enabled_destination(self, dest_id: str) -> DestinationRecord:
        dest = self.db.get_destination(dest_id)
        if dest is None:
            raise NotFoundError(f"Destination '{dest_id}' not found.")
        if not dest.enabled:
            raise ForbiddenError(f"Destination '{dest_id}' is currently disabled.")
        return dest

    def create_destination(
        self,
        *,
        dest_id: str,
        name: str,
        path: str,
        organize_by: str = "preserve_subpath",
        enabled: bool = True,
        enforce_dynamic_flag: bool = True,
    ) -> dict[str, Any]:
        if enforce_dynamic_flag and not self.config.security.allow_dynamic_destinations:
            raise ForbiddenError("Dynamic destination management is disabled on this server.")

        slug = validate_destination_slug(dest_id)
        mode = validate_organize_mode(organize_by)
        cleaned_name = name.strip() or slug
        resolved_path = self._resolve_destination_path(path)
        resolved_path.mkdir(parents=True, exist_ok=True)

        try:
            record = self.db.create_destination(
                dest_id=slug,
                name=cleaned_name,
                path=str(resolved_path),
                organize_by=mode,
                enabled=enabled,
            )
        except sqlite3.IntegrityError as exc:
            raise ConflictError(f"Destination '{slug}' already exists.") from exc

        return self._serialize_destination(record)

    def update_destination(
        self,
        dest_id: str,
        *,
        name: str | None = None,
        path: str | None = None,
        organize_by: str | None = None,
        enabled: bool | None = None,
        enforce_dynamic_flag: bool = True,
    ) -> dict[str, Any]:
        if enforce_dynamic_flag and not self.config.security.allow_dynamic_destinations:
            raise ForbiddenError("Dynamic destination management is disabled on this server.")

        existing = self.db.get_destination(dest_id)
        if existing is None:
            raise NotFoundError(f"Destination '{dest_id}' not found.")

        resolved_path_str: str | None = None
        if path is not None:
            resolved_path = self._resolve_destination_path(path)
            resolved_path.mkdir(parents=True, exist_ok=True)
            resolved_path_str = str(resolved_path)

        mode: str | None = None
        if organize_by is not None:
            mode = validate_organize_mode(organize_by)

        cleaned_name = name.strip() if name is not None else None
        if cleaned_name == "":
            raise ValidationError("Destination name cannot be empty.")

        updated = self.db.update_destination(
            dest_id,
            name=cleaned_name,
            path=resolved_path_str,
            organize_by=mode,
            enabled=enabled,
        )
        if updated is None:
            raise NotFoundError(f"Destination '{dest_id}' not found.")
        return self._serialize_destination(updated)

    def delete_destination(
        self,
        dest_id: str,
        *,
        enforce_dynamic_flag: bool = True,
    ) -> None:
        """Unregister a destination from the server without deleting any files on disk."""
        if enforce_dynamic_flag and not self.config.security.allow_dynamic_destinations:
            raise ForbiddenError("Dynamic destination management is disabled on this server.")
        if not self.db.delete_destination(dest_id):
            raise NotFoundError(f"Destination '{dest_id}' not found.")

    def reindex_destination(self, dest_id: str) -> dict[str, Any]:
        """Scan existing files in a destination folder on Ubuntu and index their SHA-256 hashes."""
        dest = self.db.get_destination(dest_id)
        if dest is None:
            raise NotFoundError(f"Destination '{dest_id}' not found.")

        root = Path(dest.path)
        if not root.is_dir():
            raise NotFoundError(f"Destination directory does not exist on disk: {root}")

        scanned = 0
        newly_indexed = 0
        already_indexed = 0
        errors = 0

        for dirpath, _, filenames in os.walk(root):
            for fname in filenames:
                if fname.startswith(".") and fname.endswith(".tmp"):
                    continue
                full_path = Path(dirpath) / fname
                if not full_path.is_file() or full_path.is_symlink():
                    continue
                scanned += 1
                try:
                    existing_by_path = self.db.get_file_by_stored_path(dest.id, str(full_path))
                    st = full_path.stat()
                    if existing_by_path and existing_by_path.size_bytes == st.st_size:
                        already_indexed += 1
                        continue

                    digest, size_bytes = hash_file(full_path)
                    existing_by_hash = self.db.get_file_by_hash(dest.id, digest)
                    if existing_by_hash and verify_stored_file_exists(
                        existing_by_hash.stored_path, existing_by_hash.size_bytes
                    ):
                        already_indexed += 1
                        continue

                    rel = full_path.relative_to(root).as_posix()
                    self.db.record_backed_up_file(
                        destination_id=dest.id,
                        sha256=digest,
                        size_bytes=size_bytes,
                        original_filename=fname,
                        relative_path=rel,
                        stored_path=str(full_path),
                        modified_at=st.st_mtime,
                        device_id="server-reindex",
                    )
                    newly_indexed += 1
                except OSError:
                    errors += 1

        return {
            "destination_id": dest.id,
            "scanned": scanned,
            "newly_indexed": newly_indexed,
            "already_indexed": already_indexed,
            "errors": errors,
        }

    def organize_destination(
        self,
        dest_id: str,
        *,
        dry_run: bool = False,
        prune_empty_dirs: bool = False,
        use_mtime_only: bool = False,
    ) -> dict[str, Any]:
        """Reorganize existing files in a destination into its configured organize_by layout
        (e.g. YYYY/MM/DD/) and update SQLite index paths without overwriting any files.
        """
        dest = self.db.get_destination(dest_id)
        if dest is None:
            raise NotFoundError(f"Destination '{dest_id}' not found.")

        root = Path(dest.path).resolve()
        if not root.is_dir():
            raise NotFoundError(f"Destination directory does not exist on disk: {root}")

        if dest.organize_by == "preserve_subpath":
            return {
                "destination_id": dest.id,
                "organize_by": dest.organize_by,
                "dry_run": dry_run,
                "scanned": 0,
                "moved": 0,
                "already_organized": 0,
                "skipped_duplicates": 0,
                "pruned_dirs": 0,
                "errors": 0,
                "error_details": [],
                "planned_moves": [],
                "note": "Destination uses preserve_subpath; nothing to reorganize.",
            }

        # Collect files upfront so moves do not disturb os.walk traversal
        discovered: list[Path] = []
        for dirpath, _, filenames in os.walk(root):
            for fname in filenames:
                if fname.startswith(".") and fname.endswith(".tmp"):
                    continue
                full_path = Path(dirpath) / fname
                if not full_path.is_file() or full_path.is_symlink():
                    continue
                discovered.append(full_path)

        scanned = len(discovered)
        moved = 0
        already_organized = 0
        skipped_duplicates = 0
        errors = 0
        error_details: list[dict[str, str]] = []
        planned_moves: list[dict[str, str]] = []

        for full_path in discovered:
            try:
                st = full_path.stat()
                sort_ts = resolve_file_sort_timestamp(full_path, use_mtime_only=use_mtime_only)
                target_path = compute_destination_path(
                    root, dest.organize_by, Path(full_path.name), sort_ts
                )

                if full_path.resolve() == target_path.resolve():
                    already_organized += 1
                    if not dry_run:
                        existing_by_path = self.db.get_file_by_stored_path(dest.id, str(full_path))
                        if existing_by_path is None or existing_by_path.size_bytes != st.st_size:
                            digest, size_bytes = hash_file(full_path)
                            rel = full_path.relative_to(root).as_posix()
                            self.db.record_backed_up_file(
                                destination_id=dest.id,
                                sha256=digest,
                                size_bytes=size_bytes,
                                original_filename=full_path.name,
                                relative_path=rel,
                                stored_path=str(full_path),
                                modified_at=st.st_mtime,
                                device_id="server-organize",
                            )
                    continue

                digest, size_bytes = hash_file(full_path)

                # If target already exists with identical content, skip to avoid creating _1 duplicates
                if target_path.exists() and target_path.is_file():
                    target_digest, _ = hash_file(target_path)
                    if target_digest == digest:
                        skipped_duplicates += 1
                        continue

                final_path = resolve_collision_free_path(target_path)

                if dry_run:
                    moved += 1
                    if len(planned_moves) < 100:
                        planned_moves.append(
                            {
                                "from": str(full_path),
                                "to": str(final_path),
                            }
                        )
                    continue

                final_path.parent.mkdir(parents=True, exist_ok=True)
                os.replace(full_path, final_path)

                rel = final_path.relative_to(root).as_posix()
                self.db.record_backed_up_file(
                    destination_id=dest.id,
                    sha256=digest,
                    size_bytes=size_bytes,
                    original_filename=final_path.name,
                    relative_path=rel,
                    stored_path=str(final_path),
                    modified_at=st.st_mtime,
                    device_id="server-organize",
                )
                moved += 1
            except OSError as exc:
                errors += 1
                if len(error_details) < 25:
                    error_details.append({"path": str(full_path), "error": str(exc)})

        pruned_dirs = 0
        if prune_empty_dirs and not dry_run:
            for dirpath, dirnames, filenames in os.walk(root, topdown=False):
                current = Path(dirpath).resolve()
                if current == root:
                    continue
                try:
                    if not any(current.iterdir()):
                        current.rmdir()
                        pruned_dirs += 1
                except OSError:
                    pass

        return {
            "destination_id": dest.id,
            "organize_by": dest.organize_by,
            "dry_run": dry_run,
            "scanned": scanned,
            "moved": moved,
            "already_organized": already_organized,
            "skipped_duplicates": skipped_duplicates,
            "pruned_dirs": pruned_dirs,
            "errors": errors,
            "error_details": error_details,
            "planned_moves": planned_moves,
        }

    # ── Verification & Pre-Check ────────────────────────────────────────────

    def _find_verified_existing(
        self, destination_id: str, sha256: str
    ) -> BackedUpFileRecord | None:
        record = self.db.get_file_by_hash(destination_id, sha256)
        if record is None:
            return None
        if verify_stored_file_exists(record.stored_path, record.size_bytes):
            return record
        # File vanished on disk; purge stale index row so client re-uploads it!
        self.db.delete_file_record(record.id)
        return None

    def check_files(self, items: list[dict[str, Any]]) -> list[dict[str, Any]]:
        """Batch check which files are already safely backed up on disk vs need upload."""
        results: list[dict[str, Any]] = []
        dest_cache: dict[str, DestinationRecord] = {}

        for item in items:
            dest_id = str(item["destination_id"])
            if dest_id not in dest_cache:
                dest_cache[dest_id] = self._require_enabled_destination(dest_id)

            sha = validate_sha256(str(item["sha256"]))
            existing = self._find_verified_existing(dest_id, sha)
            if existing is not None:
                results.append(
                    {
                        "destination_id": dest_id,
                        "sha256": sha,
                        "relative_path": item.get("relative_path") or existing.relative_path,
                        "status": "already_backed_up",
                        "safe_to_delete": True,
                        "stored_path": existing.stored_path,
                    }
                )
            else:
                results.append(
                    {
                        "destination_id": dest_id,
                        "sha256": sha,
                        "relative_path": item.get("relative_path") or item.get("filename") or "",
                        "status": "needs_upload",
                        "safe_to_delete": False,
                        "stored_path": None,
                    }
                )

        return results

    # ── Direct Single-Request Upload ────────────────────────────────────────

    def handle_direct_upload(
        self,
        *,
        destination_id: str,
        filename: str,
        relative_path: str | None,
        expected_sha256: str | None,
        modified_at: float | None,
        device_id: str | None,
        chunks: Iterable[bytes],
    ) -> dict[str, Any]:
        dest = self._require_enabled_destination(destination_id)
        safe_rel = sanitize_relative_path(relative_path, filename)
        norm_expected = validate_sha256(expected_sha256) if expected_sha256 else None

        # Fast-path dedup if client sent SHA-256 and we already have a verified copy
        if norm_expected:
            existing = self._find_verified_existing(dest.id, norm_expected)
            if existing is not None:
                return {
                    "status": "duplicate",
                    "verified": True,
                    "safe_to_delete": True,
                    "destination_id": dest.id,
                    "sha256": existing.sha256,
                    "size_bytes": existing.size_bytes,
                    "stored_path": existing.stored_path,
                }

        self.config.storage.staging_dir.mkdir(parents=True, exist_ok=True)
        staged = self.config.storage.staging_dir / f"direct_{uuid.uuid4().hex}.part"
        max_bytes = self.config.server.max_single_upload_bytes
        hasher = hashlib.sha256()
        total_bytes = 0

        try:
            with staged.open("wb") as out:
                for chunk in chunks:
                    if not chunk:
                        continue
                    total_bytes += len(chunk)
                    if total_bytes > max_bytes:
                        raise PayloadTooLargeError(
                            f"Direct upload exceeds limit ({max_bytes} bytes). Use chunked upload API."
                        )
                    hasher.update(chunk)
                    out.write(chunk)

            actual_sha256 = hasher.hexdigest()
            if norm_expected and actual_sha256 != norm_expected:
                raise ChecksumMismatchError(
                    f"SHA-256 mismatch: expected {norm_expected}, received {actual_sha256}."
                )

            # Second dedup check (handles missing expected_sha256 or concurrent upload race)
            existing = self._find_verified_existing(dest.id, actual_sha256)
            if existing is not None:
                staged.unlink(missing_ok=True)
                return {
                    "status": "duplicate",
                    "verified": True,
                    "safe_to_delete": True,
                    "destination_id": dest.id,
                    "sha256": existing.sha256,
                    "size_bytes": existing.size_bytes,
                    "stored_path": existing.stored_path,
                }

            target_path = compute_destination_path(
                Path(dest.path), dest.organize_by, safe_rel, modified_at
            )
            final_path = atomic_commit_file(staged, target_path, modified_at=modified_at)

            record = self.db.record_backed_up_file(
                destination_id=dest.id,
                sha256=actual_sha256,
                size_bytes=total_bytes,
                original_filename=safe_rel.name,
                relative_path=safe_rel.as_posix(),
                stored_path=str(final_path),
                modified_at=modified_at,
                device_id=device_id,
            )

            return {
                "status": "uploaded",
                "verified": True,
                "safe_to_delete": True,
                "destination_id": record.destination_id,
                "sha256": record.sha256,
                "size_bytes": record.size_bytes,
                "stored_path": record.stored_path,
            }
        except Exception:
            staged.unlink(missing_ok=True)
            raise

    # ── Chunked / Resumable Uploads ─────────────────────────────────────────

    def _is_expired(self, session: UploadSessionRecord) -> bool:
        expires = datetime.fromisoformat(session.expires_at)
        return datetime.now(timezone.utc) > expires

    def _require_active_session(self, upload_id: str) -> UploadSessionRecord:
        session = self.db.get_upload_session(upload_id)
        if session is None:
            raise NotFoundError(f"Upload session '{upload_id}' not found.")
        if self._is_expired(session):
            self._remove_session_artifacts(session)
            raise NotFoundError(f"Upload session '{upload_id}' has expired.")
        return session

    def _remove_session_artifacts(self, session: UploadSessionRecord) -> None:
        Path(session.temp_path).unlink(missing_ok=True)
        self.db.delete_upload_session(session.upload_id)

    def init_upload_session(
        self,
        *,
        destination_id: str,
        filename: str,
        relative_path: str | None,
        expected_size: int,
        expected_sha256: str,
        modified_at: float | None = None,
        device_id: str | None = None,
    ) -> dict[str, Any]:
        dest = self._require_enabled_destination(destination_id)
        safe_rel = sanitize_relative_path(relative_path, filename)
        norm_sha = validate_sha256(expected_sha256)

        if expected_size < 0:
            raise ValidationError("expected_size must be >= 0.")
        if expected_size > self.config.server.max_file_size_bytes:
            raise PayloadTooLargeError(
                f"File size {expected_size} exceeds server limit ({self.config.server.max_file_size_bytes} bytes)."
            )

        existing = self._find_verified_existing(dest.id, norm_sha)
        if existing is not None:
            return {
                "status": "already_backed_up",
                "safe_to_delete": True,
                "upload_id": None,
                "offset": existing.size_bytes,
                "chunk_size_bytes": self.config.server.chunk_size_bytes,
                "stored_path": existing.stored_path,
                "expires_at": None,
            }

        self.config.storage.staging_dir.mkdir(parents=True, exist_ok=True)
        upload_id = uuid.uuid4().hex
        temp_path = self.config.storage.staging_dir / f"session_{upload_id}.part"
        temp_path.touch()

        expires_at = (
            datetime.now(timezone.utc)
            + timedelta(hours=self.config.server.upload_session_ttl_hours)
        ).isoformat()

        session = self.db.create_upload_session(
            upload_id=upload_id,
            destination_id=dest.id,
            filename=safe_rel.name,
            relative_path=safe_rel.as_posix(),
            expected_size=expected_size,
            expected_sha256=norm_sha,
            modified_at=modified_at,
            device_id=device_id,
            temp_path=str(temp_path),
            expires_at=expires_at,
        )

        return {
            "status": "ready",
            "safe_to_delete": False,
            "upload_id": session.upload_id,
            "offset": session.bytes_received,
            "chunk_size_bytes": self.config.server.chunk_size_bytes,
            "stored_path": None,
            "expires_at": session.expires_at,
        }

    def get_upload_session_status(self, upload_id: str) -> dict[str, Any]:
        session = self._require_active_session(upload_id)
        return {
            "upload_id": session.upload_id,
            "destination_id": session.destination_id,
            "filename": session.filename,
            "bytes_received": session.bytes_received,
            "expected_size": session.expected_size,
            "expires_at": session.expires_at,
        }

    def append_upload_chunk(self, upload_id: str, *, offset: int, data: bytes) -> dict[str, Any]:
        session = self._require_active_session(upload_id)
        if offset != session.bytes_received:
            raise ConflictError(
                f"Offset mismatch: expected {session.bytes_received}, got {offset}.",
                code="offset_mismatch",
            )
        new_total = session.bytes_received + len(data)
        if new_total > session.expected_size:
            raise PayloadTooLargeError(
                f"Chunk exceeds expected file size ({session.expected_size} bytes)."
            )

        temp_file = Path(session.temp_path)
        with temp_file.open("r+b") as fh:
            fh.seek(offset)
            fh.write(data)
            fh.flush()

        self.db.update_upload_session_bytes(upload_id, new_total)
        return {
            "upload_id": upload_id,
            "bytes_received": new_total,
            "expected_size": session.expected_size,
            "complete": new_total == session.expected_size,
        }

    def complete_upload_session(self, upload_id: str) -> dict[str, Any]:
        session = self._require_active_session(upload_id)
        dest = self._require_enabled_destination(session.destination_id)

        if session.bytes_received != session.expected_size:
            raise ValidationError(
                f"Upload incomplete: received {session.bytes_received} of {session.expected_size} bytes."
            )

        temp_file = Path(session.temp_path)
        actual_sha256, actual_size = hash_file(temp_file)
        if actual_size != session.expected_size:
            self._remove_session_artifacts(session)
            raise ValidationError(
                f"Staged size mismatch: expected {session.expected_size}, got {actual_size}."
            )
        if actual_sha256 != session.expected_sha256:
            self._remove_session_artifacts(session)
            raise ChecksumMismatchError(
                f"SHA-256 mismatch: expected {session.expected_sha256}, computed {actual_sha256}."
            )

        # Dedup check in case another upload of the same file finished concurrently
        existing = self._find_verified_existing(dest.id, actual_sha256)
        if existing is not None:
            self._remove_session_artifacts(session)
            return {
                "status": "duplicate",
                "verified": True,
                "safe_to_delete": True,
                "destination_id": dest.id,
                "sha256": existing.sha256,
                "size_bytes": existing.size_bytes,
                "stored_path": existing.stored_path,
            }

        safe_rel = sanitize_relative_path(session.relative_path, session.filename)
        target_path = compute_destination_path(
            Path(dest.path), dest.organize_by, safe_rel, session.modified_at
        )
        final_path = atomic_commit_file(
            temp_file, target_path, modified_at=session.modified_at
        )
        self.db.delete_upload_session(session.upload_id)

        record = self.db.record_backed_up_file(
            destination_id=dest.id,
            sha256=actual_sha256,
            size_bytes=actual_size,
            original_filename=safe_rel.name,
            relative_path=safe_rel.as_posix(),
            stored_path=str(final_path),
            modified_at=session.modified_at,
            device_id=session.device_id,
        )

        return {
            "status": "uploaded",
            "verified": True,
            "safe_to_delete": True,
            "destination_id": record.destination_id,
            "sha256": record.sha256,
            "size_bytes": record.size_bytes,
            "stored_path": record.stored_path,
        }

    def abort_upload_session(self, upload_id: str) -> None:
        session = self.db.get_upload_session(upload_id)
        if session is None:
            raise NotFoundError(f"Upload session '{upload_id}' not found.")
        self._remove_session_artifacts(session)

    def cleanup_expired_sessions(self) -> int:
        expired = self.db.list_expired_sessions(utc_now_iso())
        for session in expired:
            self._remove_session_artifacts(session)
        return len(expired)

    # ── History / Listing & TV/Phone Photo Gallery ──────────────────────────

    PHOTO_EXTENSIONS = (".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".heic", ".heif")
    VIDEO_EXTENSIONS = (".mp4", ".mov", ".mkv", ".webm", ".3gp", ".m4v")

    @classmethod
    def _media_type_for_name(cls, filename: str) -> str:
        lower = filename.lower()
        return "video" if lower.endswith(cls.VIDEO_EXTENSIONS) else "image"

    def list_destination_photos(
        self,
        dest_id: str,
        *,
        order: str = "random",
        limit: int = 50,
        offset: int = 0,
        include_videos: bool = False,
        media_filter: str = "all",
        favorites_only: bool = False,
        year: int | None = None,
        month: int | None = None,
        query: str | None = None,
    ) -> tuple[list[dict[str, Any]], int, list[int]]:
        dest = self.db.get_destination(dest_id)
        if dest is None:
            raise NotFoundError(f"Destination '{dest_id}' not found.")

        if media_filter == "videos":
            extensions = self.VIDEO_EXTENSIONS
        elif media_filter == "photos" or not include_videos:
            extensions = self.PHOTO_EXTENSIONS
        else:
            extensions = self.PHOTO_EXTENSIONS + self.VIDEO_EXTENSIONS

        norm_order = "newest" if order == "newest" else "random"
        clamped_limit = max(1, min(limit, 200))
        clamped_offset = max(0, offset)
        total_count = self.db.count_photos_for_destination(
            dest.id,
            extensions=extensions,
            favorites_only=favorites_only,
            year=year,
            month=month,
            query=query,
        )
        available_years = self.db.list_available_years(dest.id, extensions=extensions)

        fetch_limit = clamped_limit if norm_order == "newest" else min(clamped_limit * 2, 400)
        records = self.db.list_photos_for_destination(
            dest.id,
            extensions=extensions,
            order=norm_order,
            limit=fetch_limit,
            offset=clamped_offset,
            favorites_only=favorites_only,
            year=year,
            month=month,
            query=query,
        )

        photos: list[dict[str, Any]] = []
        for r in records:
            if not verify_stored_file_exists(r.stored_path, r.size_bytes):
                continue
            photos.append(
                {
                    "id": r.id,
                    "destination_id": r.destination_id,
                    "filename": r.original_filename,
                    "relative_path": r.relative_path,
                    "size_bytes": r.size_bytes,
                    "sha256": r.sha256,
                    "modified_at": r.modified_at,
                    "uploaded_at": r.uploaded_at,
                    "media_type": self._media_type_for_name(r.original_filename),
                    "is_favorite": r.is_favorite,
                    "content_url": f"/api/v1/backups/files/{r.id}/content",
                    "thumbnail_url": f"/api/v1/backups/files/{r.id}/thumbnail",
                }
            )
            if len(photos) >= clamped_limit:
                break

        return photos, total_count, available_years

    def set_file_favorite(self, file_id: int, is_favorite: bool) -> dict[str, Any]:
        updated = self.db.set_file_favorite(file_id, is_favorite)
        if updated is None:
            raise NotFoundError(f"Backed-up file '{file_id}' not found.")
        return {
            "id": updated.id,
            "is_favorite": updated.is_favorite,
        }

    def get_file_info(self, file_id: int) -> dict[str, Any]:
        record, file_path = self.resolve_backed_up_file_path(file_id)
        media_type = self._media_type_for_name(record.original_filename)
        width: int | None = None
        height: int | None = None
        camera_model: str | None = None

        if media_type == "image":
            try:
                from PIL import Image, ImageOps  # type: ignore

                with Image.open(file_path) as img:
                    exif = img.getexif()
                    if exif:
                        make = str(exif.get(271, "")).strip()
                        model = str(exif.get(272, "")).strip()
                        combined = f"{make} {model}".strip() if make and make.lower() not in model.lower() else model
                        camera_model = combined or None
                    transposed = ImageOps.exif_transpose(img)
                    width, height = transposed.size
            except Exception:
                pass

        return {
            "id": record.id,
            "destination_id": record.destination_id,
            "filename": record.original_filename,
            "relative_path": record.relative_path,
            "stored_path": record.stored_path,
            "size_bytes": record.size_bytes,
            "sha256": record.sha256,
            "modified_at": record.modified_at,
            "uploaded_at": record.uploaded_at,
            "device_id": record.device_id,
            "media_type": media_type,
            "is_favorite": record.is_favorite,
            "width": width,
            "height": height,
            "camera_model": camera_model,
        }

    def delete_backed_up_file(self, file_id: int) -> None:
        record, file_path = self.resolve_backed_up_file_path(file_id)
        file_path.unlink(missing_ok=True)
        # Clean up any cached thumbnails for this file
        thumbs_dir = self.config.storage.staging_dir.parent / "thumbs"
        if thumbs_dir.is_dir():
            for thumb in thumbs_dir.glob(f"{record.sha256}_*.jpg"):
                thumb.unlink(missing_ok=True)
        self.db.delete_file_record(record.id)

    def batch_delete_backed_up_files(self, file_ids: list[int]) -> dict[str, Any]:
        deleted_ids: list[int] = []
        errors: list[dict[str, Any]] = []
        for fid in file_ids:
            try:
                self.delete_backed_up_file(fid)
                deleted_ids.append(fid)
            except Exception as exc:
                errors.append({"id": fid, "error": str(exc)})
        return {"deleted_ids": deleted_ids, "errors": errors}

    def get_or_create_thumbnail(self, file_id: int, *, max_size: int = 400) -> tuple[Path, str]:
        """Generate and cache a JPEG thumbnail (Pillow for images, ffmpeg for videos)."""
        record, source_path = self.resolve_backed_up_file_path(file_id)
        clamped = max(128, min(max_size, 1024))
        thumbs_dir = self.config.storage.staging_dir.parent / "thumbs"
        thumbs_dir.mkdir(parents=True, exist_ok=True)
        cache_path = thumbs_dir / f"{record.sha256}_{clamped}.jpg"

        if cache_path.is_file() and cache_path.stat().st_size > 0:
            return cache_path, "image/jpeg"

        media_type = self._media_type_for_name(record.original_filename)
        if media_type == "video":
            ffmpeg_bin = shutil.which("ffmpeg")
            if not ffmpeg_bin:
                raise NotFoundError("Video thumbnail unavailable (ffmpeg not installed on server).")
            tmp_thumb = thumbs_dir / f".{record.sha256}_{clamped}_{uuid.uuid4().hex}.jpg"
            try:
                cmd = [
                    ffmpeg_bin,
                    "-y",
                    "-ss",
                    "00:00:01",
                    "-i",
                    str(source_path),
                    "-vframes",
                    "1",
                    "-vf",
                    f"scale='min({clamped},iw)':-2",
                    str(tmp_thumb),
                ]
                proc = subprocess.run(cmd, capture_output=True, timeout=15)
                if proc.returncode != 0 or not tmp_thumb.is_file() or tmp_thumb.stat().st_size == 0:
                    # Retry at t=0 for very short clips (< 1s)
                    cmd[3] = "00:00:00"
                    proc = subprocess.run(cmd, capture_output=True, timeout=15)
                if proc.returncode == 0 and tmp_thumb.is_file() and tmp_thumb.stat().st_size > 0:
                    os.replace(tmp_thumb, cache_path)
                    return cache_path, "image/jpeg"
            except Exception:
                pass
            finally:
                tmp_thumb.unlink(missing_ok=True)
            raise NotFoundError("Could not extract video thumbnail.")

        try:
            from PIL import Image, ImageOps  # type: ignore

            with Image.open(source_path) as img:
                img = ImageOps.exif_transpose(img)
                if img.mode not in ("RGB", "L"):
                    img = img.convert("RGB")
                elif img.mode == "L":
                    img = img.convert("RGB")
                img.thumbnail((clamped, clamped))
                tmp_thumb = thumbs_dir / f".{record.sha256}_{clamped}_{uuid.uuid4().hex}.tmp"
                try:
                    img.save(tmp_thumb, format="JPEG", quality=82, optimize=True)
                    os.replace(tmp_thumb, cache_path)
                except Exception:
                    tmp_thumb.unlink(missing_ok=True)
                    raise
            return cache_path, "image/jpeg"
        except Exception:
            import mimetypes

            guessed, _ = mimetypes.guess_type(record.original_filename)
            return source_path, guessed or "application/octet-stream"

    def resolve_backed_up_file_path(self, file_id: int) -> tuple[BackedUpFileRecord, Path]:
        record = self.db.get_file_by_id(file_id)
        if record is None:
            raise NotFoundError(f"Backed-up file '{file_id}' not found.")
        dest = self.db.get_destination(record.destination_id)
        if dest is None:
            raise NotFoundError(f"Destination '{record.destination_id}' not found.")

        stored = Path(record.stored_path).resolve()
        dest_root = Path(dest.path).resolve()
        try:
            stored.relative_to(dest_root)
        except ValueError as exc:
            raise ForbiddenError("Stored file path is outside its destination root.") from exc

        if not stored.is_file():
            raise NotFoundError(f"File no longer exists on disk: {record.original_filename}")

        return record, stored

    def list_backed_up_files(
        self,
        *,
        destination_id: str | None = None,
        limit: int = 50,
        offset: int = 0,
    ) -> list[dict[str, Any]]:
        clamped_limit = max(1, min(limit, 500))
        clamped_offset = max(0, offset)
        records = self.db.list_files(
            destination_id=destination_id,
            limit=clamped_limit,
            offset=clamped_offset,
        )
        return [
            {
                "id": r.id,
                "destination_id": r.destination_id,
                "sha256": r.sha256,
                "size_bytes": r.size_bytes,
                "original_filename": r.original_filename,
                "relative_path": r.relative_path,
                "stored_path": r.stored_path,
                "modified_at": r.modified_at,
                "device_id": r.device_id,
                "uploaded_at": r.uploaded_at,
            }
            for r in records
        ]
