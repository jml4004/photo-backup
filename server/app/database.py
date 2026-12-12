"""SQLite persistence layer for destinations, backed-up files, tokens, and upload sessions."""

from __future__ import annotations

import sqlite3
import threading
from contextlib import contextmanager
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path
from typing import Iterator


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).isoformat()


@dataclass(frozen=True)
class DestinationRecord:
    id: str
    name: str
    path: str
    organize_by: str
    enabled: bool
    created_at: str
    updated_at: str


@dataclass(frozen=True)
class TokenRecord:
    id: str
    label: str
    token_hash: str
    is_admin: bool
    created_at: str
    last_used_at: str | None
    revoked_at: str | None


@dataclass(frozen=True)
class BackedUpFileRecord:
    id: int
    destination_id: str
    sha256: str
    size_bytes: int
    original_filename: str
    relative_path: str
    stored_path: str
    modified_at: float | None
    device_id: str | None
    uploaded_at: str
    is_favorite: bool = False


@dataclass(frozen=True)
class UploadSessionRecord:
    upload_id: str
    destination_id: str
    filename: str
    relative_path: str
    expected_size: int
    expected_sha256: str
    modified_at: float | None
    device_id: str | None
    bytes_received: int
    temp_path: str
    created_at: str
    expires_at: str


SCHEMA_SQL = """
CREATE TABLE IF NOT EXISTS server_meta (
    key TEXT PRIMARY KEY,
    value TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS destinations (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    path TEXT NOT NULL,
    organize_by TEXT NOT NULL DEFAULT 'preserve_subpath',
    enabled INTEGER NOT NULL DEFAULT 1,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS api_tokens (
    id TEXT PRIMARY KEY,
    label TEXT NOT NULL,
    token_hash TEXT NOT NULL UNIQUE,
    is_admin INTEGER NOT NULL DEFAULT 1,
    created_at TEXT NOT NULL,
    last_used_at TEXT,
    revoked_at TEXT
);

CREATE TABLE IF NOT EXISTS backed_up_files (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    destination_id TEXT NOT NULL REFERENCES destinations(id) ON DELETE CASCADE,
    sha256 TEXT NOT NULL,
    size_bytes INTEGER NOT NULL,
    original_filename TEXT NOT NULL,
    relative_path TEXT NOT NULL,
    stored_path TEXT NOT NULL,
    modified_at REAL,
    device_id TEXT,
    uploaded_at TEXT NOT NULL,
    is_favorite INTEGER NOT NULL DEFAULT 0,
    UNIQUE(destination_id, sha256)
);

CREATE INDEX IF NOT EXISTS idx_files_dest_uploaded
    ON backed_up_files(destination_id, uploaded_at DESC);

CREATE INDEX IF NOT EXISTS idx_files_dest_stored
    ON backed_up_files(destination_id, stored_path);

CREATE TABLE IF NOT EXISTS upload_sessions (
    upload_id TEXT PRIMARY KEY,
    destination_id TEXT NOT NULL REFERENCES destinations(id) ON DELETE CASCADE,
    filename TEXT NOT NULL,
    relative_path TEXT NOT NULL,
    expected_size INTEGER NOT NULL,
    expected_sha256 TEXT NOT NULL,
    modified_at REAL,
    device_id TEXT,
    bytes_received INTEGER NOT NULL DEFAULT 0,
    temp_path TEXT NOT NULL,
    created_at TEXT NOT NULL,
    expires_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_sessions_expires
    ON upload_sessions(expires_at);
"""


class Database:
    """Thread-safe SQLite repository with WAL mode enabled."""

    def __init__(self, db_path: Path):
        self.db_path = db_path
        self._lock = threading.RLock()

    def initialize(self) -> None:
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        with self._connect() as conn:
            conn.executescript(SCHEMA_SQL)
            # Safe idempotent migration for pre-0.3.0 databases
            cols = {
                row["name"]
                for row in conn.execute("PRAGMA table_info(backed_up_files)").fetchall()
            }
            if "is_favorite" not in cols:
                conn.execute(
                    "ALTER TABLE backed_up_files ADD COLUMN is_favorite INTEGER NOT NULL DEFAULT 0"
                )
            conn.execute(
                """
                CREATE INDEX IF NOT EXISTS idx_files_dest_fav_mod
                    ON backed_up_files(destination_id, is_favorite, modified_at DESC)
                """
            )

    @contextmanager
    def _connect(self) -> Iterator[sqlite3.Connection]:
        with self._lock:
            conn = sqlite3.connect(self.db_path, timeout=10.0)
            conn.row_factory = sqlite3.Row
            try:
                conn.execute("PRAGMA journal_mode=WAL")
                conn.execute("PRAGMA foreign_keys=ON")
                conn.execute("PRAGMA busy_timeout=5000")
                yield conn
                conn.commit()
            except Exception:
                conn.rollback()
                raise
            finally:
                conn.close()

    # ── Server Metadata ─────────────────────────────────────────────────────

    def get_meta(self, key: str) -> str | None:
        with self._connect() as conn:
            row = conn.execute(
                "SELECT value FROM server_meta WHERE key = ?",
                (key,),
            ).fetchone()
            return str(row["value"]) if row else None

    def set_meta(self, key: str, value: str) -> None:
        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO server_meta (key, value) VALUES (?, ?)
                ON CONFLICT(key) DO UPDATE SET value = excluded.value
                """,
                (key, value),
            )

    # ── Destinations ────────────────────────────────────────────────────────

    @staticmethod
    def _row_to_dest(row: sqlite3.Row) -> DestinationRecord:
        return DestinationRecord(
            id=row["id"],
            name=row["name"],
            path=row["path"],
            organize_by=row["organize_by"],
            enabled=bool(row["enabled"]),
            created_at=row["created_at"],
            updated_at=row["updated_at"],
        )

    def list_destinations(self, *, enabled_only: bool = False) -> list[DestinationRecord]:
        sql = "SELECT * FROM destinations"
        if enabled_only:
            sql += " WHERE enabled = 1"
        sql += " ORDER BY id ASC"
        with self._connect() as conn:
            rows = conn.execute(sql).fetchall()
            return [self._row_to_dest(r) for r in rows]

    def get_destination(self, dest_id: str) -> DestinationRecord | None:
        with self._connect() as conn:
            row = conn.execute(
                "SELECT * FROM destinations WHERE id = ?",
                (dest_id,),
            ).fetchone()
            return self._row_to_dest(row) if row else None

    def create_destination(
        self,
        *,
        dest_id: str,
        name: str,
        path: str,
        organize_by: str,
        enabled: bool = True,
    ) -> DestinationRecord:
        now = utc_now_iso()
        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO destinations (id, name, path, organize_by, enabled, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                (dest_id, name, path, organize_by, int(enabled), now, now),
            )
            row = conn.execute(
                "SELECT * FROM destinations WHERE id = ?",
                (dest_id,),
            ).fetchone()
            return self._row_to_dest(row)

    def update_destination(
        self,
        dest_id: str,
        *,
        name: str | None = None,
        path: str | None = None,
        organize_by: str | None = None,
        enabled: bool | None = None,
    ) -> DestinationRecord | None:
        fields: list[str] = []
        values: list[object] = []
        if name is not None:
            fields.append("name = ?")
            values.append(name)
        if path is not None:
            fields.append("path = ?")
            values.append(path)
        if organize_by is not None:
            fields.append("organize_by = ?")
            values.append(organize_by)
        if enabled is not None:
            fields.append("enabled = ?")
            values.append(int(enabled))

        if not fields:
            return self.get_destination(dest_id)

        fields.append("updated_at = ?")
        values.append(utc_now_iso())
        values.append(dest_id)

        with self._connect() as conn:
            cursor = conn.execute(
                f"UPDATE destinations SET {', '.join(fields)} WHERE id = ?",
                values,
            )
            if cursor.rowcount == 0:
                return None
            row = conn.execute(
                "SELECT * FROM destinations WHERE id = ?",
                (dest_id,),
            ).fetchone()
            return self._row_to_dest(row)

    def delete_destination(self, dest_id: str) -> bool:
        with self._connect() as conn:
            cursor = conn.execute("DELETE FROM destinations WHERE id = ?", (dest_id,))
            return cursor.rowcount > 0

    def destination_stats(self, dest_id: str) -> tuple[int, int]:
        with self._connect() as conn:
            row = conn.execute(
                """
                SELECT COUNT(*) AS file_count, COALESCE(SUM(size_bytes), 0) AS total_bytes
                FROM backed_up_files
                WHERE destination_id = ?
                """,
                (dest_id,),
            ).fetchone()
            return int(row["file_count"]), int(row["total_bytes"])

    # ── API Tokens ──────────────────────────────────────────────────────────

    @staticmethod
    def _row_to_token(row: sqlite3.Row) -> TokenRecord:
        return TokenRecord(
            id=row["id"],
            label=row["label"],
            token_hash=row["token_hash"],
            is_admin=bool(row["is_admin"]),
            created_at=row["created_at"],
            last_used_at=row["last_used_at"],
            revoked_at=row["revoked_at"],
        )

    def create_token(
        self,
        *,
        token_id: str,
        label: str,
        token_hash: str,
        is_admin: bool = True,
    ) -> TokenRecord:
        now = utc_now_iso()
        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO api_tokens (id, label, token_hash, is_admin, created_at)
                VALUES (?, ?, ?, ?, ?)
                """,
                (token_id, label, token_hash, int(is_admin), now),
            )
            row = conn.execute("SELECT * FROM api_tokens WHERE id = ?", (token_id,)).fetchone()
            return self._row_to_token(row)

    def find_active_token_by_hash(self, token_hash: str) -> TokenRecord | None:
        with self._connect() as conn:
            row = conn.execute(
                "SELECT * FROM api_tokens WHERE token_hash = ? AND revoked_at IS NULL",
                (token_hash,),
            ).fetchone()
            return self._row_to_token(row) if row else None

    def touch_token_last_used(self, token_id: str) -> None:
        with self._connect() as conn:
            conn.execute(
                "UPDATE api_tokens SET last_used_at = ? WHERE id = ?",
                (utc_now_iso(), token_id),
            )

    def list_tokens(self) -> list[TokenRecord]:
        with self._connect() as conn:
            rows = conn.execute("SELECT * FROM api_tokens ORDER BY created_at DESC").fetchall()
            return [self._row_to_token(r) for r in rows]

    def revoke_token(self, token_id: str) -> bool:
        with self._connect() as conn:
            cursor = conn.execute(
                "UPDATE api_tokens SET revoked_at = ? WHERE id = ? AND revoked_at IS NULL",
                (utc_now_iso(), token_id),
            )
            return cursor.rowcount > 0

    def count_active_tokens(self) -> int:
        with self._connect() as conn:
            row = conn.execute(
                "SELECT COUNT(*) AS cnt FROM api_tokens WHERE revoked_at IS NULL"
            ).fetchone()
            return int(row["cnt"])

    # ── Backed-up Files ─────────────────────────────────────────────────────

    @staticmethod
    def _row_to_file(row: sqlite3.Row) -> BackedUpFileRecord:
        return BackedUpFileRecord(
            id=int(row["id"]),
            destination_id=row["destination_id"],
            sha256=row["sha256"],
            size_bytes=int(row["size_bytes"]),
            original_filename=row["original_filename"],
            relative_path=row["relative_path"],
            stored_path=row["stored_path"],
            modified_at=row["modified_at"],
            device_id=row["device_id"],
            uploaded_at=row["uploaded_at"],
            is_favorite=bool(row["is_favorite"]) if "is_favorite" in row.keys() else False,
        )

    def get_file_by_hash(self, destination_id: str, sha256: str) -> BackedUpFileRecord | None:
        with self._connect() as conn:
            row = conn.execute(
                """
                SELECT * FROM backed_up_files
                WHERE destination_id = ? AND sha256 = ?
                """,
                (destination_id, sha256.lower()),
            ).fetchone()
            return self._row_to_file(row) if row else None

    def get_file_by_stored_path(
        self, destination_id: str, stored_path: str
    ) -> BackedUpFileRecord | None:
        with self._connect() as conn:
            row = conn.execute(
                """
                SELECT * FROM backed_up_files
                WHERE destination_id = ? AND stored_path = ?
                """,
                (destination_id, stored_path),
            ).fetchone()
            return self._row_to_file(row) if row else None

    def record_backed_up_file(
        self,
        *,
        destination_id: str,
        sha256: str,
        size_bytes: int,
        original_filename: str,
        relative_path: str,
        stored_path: str,
        modified_at: float | None = None,
        device_id: str | None = None,
    ) -> BackedUpFileRecord:
        now = utc_now_iso()
        sha_norm = sha256.lower()
        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO backed_up_files (
                    destination_id, sha256, size_bytes, original_filename,
                    relative_path, stored_path, modified_at, device_id, uploaded_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(destination_id, sha256) DO UPDATE SET
                    size_bytes = excluded.size_bytes,
                    stored_path = excluded.stored_path,
                    uploaded_at = excluded.uploaded_at
                """,
                (
                    destination_id,
                    sha_norm,
                    size_bytes,
                    original_filename,
                    relative_path,
                    stored_path,
                    modified_at,
                    device_id,
                    now,
                ),
            )
            row = conn.execute(
                """
                SELECT * FROM backed_up_files
                WHERE destination_id = ? AND sha256 = ?
                """,
                (destination_id, sha_norm),
            ).fetchone()
            return self._row_to_file(row)

    def delete_file_record(self, file_id: int) -> None:
        with self._connect() as conn:
            conn.execute("DELETE FROM backed_up_files WHERE id = ?", (file_id,))

    def get_file_by_id(self, file_id: int) -> BackedUpFileRecord | None:
        with self._connect() as conn:
            row = conn.execute(
                "SELECT * FROM backed_up_files WHERE id = ?",
                (file_id,),
            ).fetchone()
            return self._row_to_file(row) if row else None

    def set_file_favorite(self, file_id: int, is_favorite: bool) -> BackedUpFileRecord | None:
        with self._connect() as conn:
            cursor = conn.execute(
                "UPDATE backed_up_files SET is_favorite = ? WHERE id = ?",
                (int(is_favorite), file_id),
            )
            if cursor.rowcount == 0:
                return None
            row = conn.execute(
                "SELECT * FROM backed_up_files WHERE id = ?",
                (file_id,),
            ).fetchone()
            return self._row_to_file(row) if row else None

    def _build_media_filter_sql(
        self,
        destination_id: str,
        *,
        extensions: tuple[str, ...],
        favorites_only: bool = False,
        year: int | None = None,
        month: int | None = None,
        query: str | None = None,
    ) -> tuple[str, list[object]]:
        clauses: list[str] = ["destination_id = ?"]
        params: list[object] = [destination_id]

        ext_sql = " OR ".join("LOWER(original_filename) LIKE ?" for _ in extensions)
        clauses.append(f"({ext_sql})")
        params.extend(f"%{ext}" for ext in extensions)

        if favorites_only:
            clauses.append("is_favorite = 1")

        if year is not None:
            if month is not None:
                ym_prefix = f"{year:04d}/{month:02d}/%"
                ym_str = f"{year:04d}-{month:02d}"
                clauses.append(
                    "(relative_path LIKE ? OR (modified_at IS NOT NULL AND strftime('%Y-%m', modified_at, 'unixepoch') = ?))"
                )
                params.extend([ym_prefix, ym_str])
            else:
                y_prefix = f"{year:04d}/%"
                y_str = f"{year:04d}"
                clauses.append(
                    "(relative_path LIKE ? OR (modified_at IS NOT NULL AND strftime('%Y', modified_at, 'unixepoch') = ?))"
                )
                params.extend([y_prefix, y_str])

        if query and query.strip():
            like_q = f"%{query.strip().lower()}%"
            clauses.append("(LOWER(original_filename) LIKE ? OR LOWER(relative_path) LIKE ?)")
            params.extend([like_q, like_q])

        return " AND ".join(clauses), params

    def list_photos_for_destination(
        self,
        destination_id: str,
        *,
        extensions: tuple[str, ...],
        order: str = "random",
        limit: int = 50,
        offset: int = 0,
        favorites_only: bool = False,
        year: int | None = None,
        month: int | None = None,
        query: str | None = None,
    ) -> list[BackedUpFileRecord]:
        where_sql, params = self._build_media_filter_sql(
            destination_id,
            extensions=extensions,
            favorites_only=favorites_only,
            year=year,
            month=month,
            query=query,
        )
        order_sql = "RANDOM()" if order == "random" else "COALESCE(modified_at, 0) DESC, id DESC"
        params.extend([limit, offset])
        sql = f"""
            SELECT * FROM backed_up_files
            WHERE {where_sql}
            ORDER BY {order_sql}
            LIMIT ? OFFSET ?
        """
        with self._connect() as conn:
            rows = conn.execute(sql, params).fetchall()
            return [self._row_to_file(r) for r in rows]

    def count_photos_for_destination(
        self,
        destination_id: str,
        *,
        extensions: tuple[str, ...],
        favorites_only: bool = False,
        year: int | None = None,
        month: int | None = None,
        query: str | None = None,
    ) -> int:
        where_sql, params = self._build_media_filter_sql(
            destination_id,
            extensions=extensions,
            favorites_only=favorites_only,
            year=year,
            month=month,
            query=query,
        )
        sql = f"SELECT COUNT(*) AS cnt FROM backed_up_files WHERE {where_sql}"
        with self._connect() as conn:
            row = conn.execute(sql, params).fetchone()
            return int(row["cnt"])

    def list_available_years(
        self,
        destination_id: str,
        *,
        extensions: tuple[str, ...],
    ) -> list[int]:
        where_sql, params = self._build_media_filter_sql(
            destination_id, extensions=extensions
        )
        sql = f"""
            SELECT DISTINCT
                CASE
                    WHEN modified_at IS NOT NULL AND modified_at > 0
                        THEN CAST(strftime('%Y', modified_at, 'unixepoch') AS INTEGER)
                    ELSE NULL
                END AS yr,
                relative_path
            FROM backed_up_files
            WHERE {where_sql}
        """
        years: set[int] = set()
        with self._connect() as conn:
            for row in conn.execute(sql, params).fetchall():
                yr = row["yr"]
                if isinstance(yr, int) and 1990 <= yr <= 2099:
                    years.add(yr)
                else:
                    rel = str(row["relative_path"] or "")
                    first_seg = rel.split("/", 1)[0]
                    if len(first_seg) == 4 and first_seg.isdigit():
                        parsed = int(first_seg)
                        if 1990 <= parsed <= 2099:
                            years.add(parsed)
        return sorted(years, reverse=True)

    def list_files(
        self,
        *,
        destination_id: str | None = None,
        limit: int = 50,
        offset: int = 0,
    ) -> list[BackedUpFileRecord]:
        with self._connect() as conn:
            if destination_id:
                rows = conn.execute(
                    """
                    SELECT * FROM backed_up_files
                    WHERE destination_id = ?
                    ORDER BY uploaded_at DESC, id DESC
                    LIMIT ? OFFSET ?
                    """,
                    (destination_id, limit, offset),
                ).fetchall()
            else:
                rows = conn.execute(
                    """
                    SELECT * FROM backed_up_files
                    ORDER BY uploaded_at DESC, id DESC
                    LIMIT ? OFFSET ?
                    """,
                    (limit, offset),
                ).fetchall()
            return [self._row_to_file(r) for r in rows]

    # ── Upload Sessions (Chunked / Resumable) ───────────────────────────────

    @staticmethod
    def _row_to_session(row: sqlite3.Row) -> UploadSessionRecord:
        return UploadSessionRecord(
            upload_id=row["upload_id"],
            destination_id=row["destination_id"],
            filename=row["filename"],
            relative_path=row["relative_path"],
            expected_size=int(row["expected_size"]),
            expected_sha256=row["expected_sha256"],
            modified_at=row["modified_at"],
            device_id=row["device_id"],
            bytes_received=int(row["bytes_received"]),
            temp_path=row["temp_path"],
            created_at=row["created_at"],
            expires_at=row["expires_at"],
        )

    def create_upload_session(
        self,
        *,
        upload_id: str,
        destination_id: str,
        filename: str,
        relative_path: str,
        expected_size: int,
        expected_sha256: str,
        modified_at: float | None,
        device_id: str | None,
        temp_path: str,
        expires_at: str,
    ) -> UploadSessionRecord:
        now = utc_now_iso()
        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO upload_sessions (
                    upload_id, destination_id, filename, relative_path,
                    expected_size, expected_sha256, modified_at, device_id,
                    bytes_received, temp_path, created_at, expires_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?)
                """,
                (
                    upload_id,
                    destination_id,
                    filename,
                    relative_path,
                    expected_size,
                    expected_sha256.lower(),
                    modified_at,
                    device_id,
                    temp_path,
                    now,
                    expires_at,
                ),
            )
            row = conn.execute(
                "SELECT * FROM upload_sessions WHERE upload_id = ?",
                (upload_id,),
            ).fetchone()
            return self._row_to_session(row)

    def get_upload_session(self, upload_id: str) -> UploadSessionRecord | None:
        with self._connect() as conn:
            row = conn.execute(
                "SELECT * FROM upload_sessions WHERE upload_id = ?",
                (upload_id,),
            ).fetchone()
            return self._row_to_session(row) if row else None

    def update_upload_session_bytes(self, upload_id: str, bytes_received: int) -> None:
        with self._connect() as conn:
            conn.execute(
                "UPDATE upload_sessions SET bytes_received = ? WHERE upload_id = ?",
                (bytes_received, upload_id),
            )

    def delete_upload_session(self, upload_id: str) -> bool:
        with self._connect() as conn:
            cursor = conn.execute(
                "DELETE FROM upload_sessions WHERE upload_id = ?",
                (upload_id,),
            )
            return cursor.rowcount > 0

    def list_expired_sessions(self, now_iso: str) -> list[UploadSessionRecord]:
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM upload_sessions WHERE expires_at < ?",
                (now_iso,),
            ).fetchall()
            return [self._row_to_session(r) for r in rows]
