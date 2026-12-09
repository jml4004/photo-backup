"""Core unit & service tests (runs with Python stdlib unittest + PyYAML)."""

from __future__ import annotations

import hashlib
import os
import tempfile
import unittest
from datetime import datetime, timezone
from pathlib import Path

from app.auth import AuthManager
from app.config import (
    AppConfig,
    DestinationSeed,
    SecurityConfig,
    ServerConfig,
    StorageConfig,
    load_config,
)
from app.database import Database
from app.errors import (
    ChecksumMismatchError,
    ConflictError,
    ForbiddenError,
    InvalidPathError,
    NotFoundError,
    PayloadTooLargeError,
    UnauthorizedError,
)
from app.service import BackupService
from app.storage import sanitize_relative_path


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


class BackupServerCoreTests(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)
        self.allowed_root = self.root / "backups"
        self.staging_dir = self.root / "staging"
        self.db_path = self.root / "backup.db"

        self.config = AppConfig(
            server=ServerConfig(
                name="Test Backup Server",
                max_single_upload_bytes=1024,
                chunk_size_bytes=256,
                max_file_size_bytes=4096,
                upload_session_ttl_hours=1,
            ),
            security=SecurityConfig(
                bootstrap_token="bootstrap-secret-token",
                allow_dynamic_destinations=True,
            ),
            storage=StorageConfig(
                database_path=self.db_path,
                staging_dir=self.staging_dir,
                allowed_roots=(self.allowed_root,),
            ),
            destinations=(
                DestinationSeed(
                    id="pictures",
                    name="Pictures",
                    path=self.allowed_root / "pictures",
                    organize_by="year_month",
                    enabled=True,
                ),
                DestinationSeed(
                    id="documents",
                    name="Documents",
                    path=self.allowed_root / "documents",
                    organize_by="preserve_subpath",
                    enabled=True,
                ),
            ),
        )
        self.db = Database(self.db_path)
        self.auth = AuthManager(self.config.security, self.db)
        self.service = BackupService(self.config, self.db, self.auth)
        self.service.initialize()

    def tearDown(self) -> None:
        self._tmp.cleanup()

    # ── Auth ────────────────────────────────────────────────────────────────

    def test_auth_bootstrap_and_device_tokens(self) -> None:
        ctx = self.auth.parse_authorization_header("Bearer bootstrap-secret-token")
        self.assertEqual(ctx.token_id, "bootstrap")
        self.assertTrue(ctx.is_admin)

        rec, raw = self.auth.create_device_token("Pixel 9", is_admin=False)
        ctx2 = self.auth.parse_authorization_header(f"Bearer {raw}")
        self.assertEqual(ctx2.token_id, rec.id)
        self.assertEqual(ctx2.label, "Pixel 9")
        self.assertFalse(ctx2.is_admin)

        self.assertTrue(self.db.revoke_token(rec.id))
        with self.assertRaises(UnauthorizedError):
            self.auth.parse_authorization_header(f"Bearer {raw}")

        with self.assertRaises(UnauthorizedError):
            self.auth.parse_authorization_header("Basic abc123")

    # ── Dynamic Destinations & Security ─────────────────────────────────────

    def test_dynamic_destination_crud_and_root_confinement(self) -> None:
        dests = self.service.list_destinations()
        self.assertEqual([d["id"] for d in dests], ["documents", "pictures"])

        # Create relative to allowed_roots[0]
        created = self.service.create_destination(
            dest_id="receipts",
            name="Tax Receipts",
            path="receipts/2026",
            organize_by="none",
        )
        self.assertEqual(created["id"], "receipts")
        self.assertTrue(Path(created["path"]).is_dir())
        self.assertTrue(Path(created["path"]).is_relative_to(self.allowed_root))

        # Reject path escaping allowed_roots
        outside = self.root / "outside_secret"
        with self.assertRaises(InvalidPathError):
            self.service.create_destination(
                dest_id="escape",
                name="Escape",
                path=str(outside),
            )
        with self.assertRaises(InvalidPathError):
            self.service.create_destination(
                dest_id="traversal",
                name="Traversal",
                path="../../etc",
            )

        # Update & delete destination (keeps files on disk)
        updated = self.service.update_destination("receipts", name="Receipts Renamed", enabled=False)
        self.assertEqual(updated["name"], "Receipts Renamed")
        self.assertFalse(updated["enabled"])

        marker = Path(created["path"]) / "keep.txt"
        marker.write_text("do not delete", encoding="utf-8")
        self.service.delete_destination("receipts")
        self.assertTrue(marker.is_file())
        with self.assertRaises(NotFoundError):
            self.service.get_destination_details("receipts")

        # Deleting a seeded destination stays deleted across restarts
        self.service.delete_destination("documents")
        self.service.initialize()
        self.assertEqual([d["id"] for d in self.service.list_destinations()], ["pictures"])

    def test_sanitize_relative_path_rejects_traversal(self) -> None:
        self.assertEqual(
            sanitize_relative_path("/work/2026/invoice.pdf", "fallback.pdf"),
            Path("work/2026/invoice.pdf"),
        )
        with self.assertRaises(InvalidPathError):
            sanitize_relative_path("../secret.txt", "fallback.txt")
        with self.assertRaises(InvalidPathError):
            sanitize_relative_path("a/b/../../c.txt", "fallback.txt")
        with self.assertRaises(InvalidPathError):
            sanitize_relative_path("bad\x00name.jpg", "fallback.jpg")

    # ── Direct Upload, Deduplication, Checksum & Safe-to-Delete ─────────────

    def test_direct_upload_year_month_dedup_and_mtime(self) -> None:
        payload = b"fake-jpeg-binary-data-1234567890"
        digest = sha256_bytes(payload)
        mtime = datetime(2026, 3, 15, 10, 30, 0, tzinfo=timezone.utc).timestamp()

        res = self.service.handle_direct_upload(
            destination_id="pictures",
            filename="IMG_0001.jpg",
            relative_path="DCIM/Camera/IMG_0001.jpg",
            expected_sha256=digest,
            modified_at=mtime,
            device_id="pixel-9",
            chunks=[payload[:10], payload[10:]],
        )
        self.assertEqual(res["status"], "uploaded")
        self.assertTrue(res["verified"])
        self.assertTrue(res["safe_to_delete"])

        stored = Path(res["stored_path"])
        self.assertTrue(stored.is_file())
        self.assertEqual(stored.read_bytes(), payload)
        # Organized into 2026/03/IMG_0001.jpg
        self.assertEqual(stored.parent.name, "03")
        self.assertEqual(stored.parent.parent.name, "2026")
        self.assertAlmostEqual(stored.stat().st_mtime, mtime, delta=1.0)

        # Duplicate upload is skipped and still reports safe_to_delete=True
        dup = self.service.handle_direct_upload(
            destination_id="pictures",
            filename="IMG_0001.jpg",
            relative_path="DCIM/Camera/IMG_0001.jpg",
            expected_sha256=digest,
            modified_at=mtime,
            device_id="pixel-9",
            chunks=[payload],
        )
        self.assertEqual(dup["status"], "duplicate")
        self.assertTrue(dup["safe_to_delete"])

        # Same filename with DIFFERENT content never overwrites original
        payload2 = b"different-photo-same-name"
        res2 = self.service.handle_direct_upload(
            destination_id="pictures",
            filename="IMG_0001.jpg",
            relative_path="IMG_0001.jpg",
            expected_sha256=sha256_bytes(payload2),
            modified_at=mtime,
            device_id="pixel-9",
            chunks=[payload2],
        )
        stored2 = Path(res2["stored_path"])
        self.assertNotEqual(stored, stored2)
        self.assertEqual(stored2.name, "IMG_0001_1.jpg")
        self.assertEqual(stored.read_bytes(), payload)
        self.assertEqual(stored2.read_bytes(), payload2)

    def test_direct_upload_checksum_mismatch_and_size_limit(self) -> None:
        payload = b"corrupted-in-transit"
        wrong_sha = "0" * 64
        with self.assertRaises(ChecksumMismatchError):
            self.service.handle_direct_upload(
                destination_id="documents",
                filename="report.pdf",
                relative_path="work/report.pdf",
                expected_sha256=wrong_sha,
                modified_at=None,
                device_id="pixel-9",
                chunks=[payload],
            )
        # Staging dir should have no leftover .part files
        self.assertEqual(list(self.staging_dir.glob("*.part")), [])

        # Exceeds max_single_upload_bytes (1024 in test config)
        oversized = b"x" * 2048
        with self.assertRaises(PayloadTooLargeError):
            self.service.handle_direct_upload(
                destination_id="documents",
                filename="big.bin",
                relative_path="big.bin",
                expected_sha256=sha256_bytes(oversized),
                modified_at=None,
                device_id="pixel-9",
                chunks=[oversized],
            )
        self.assertEqual(list(self.staging_dir.glob("*.part")), [])

    def test_check_files_verifies_disk_existence_before_approving_delete(self) -> None:
        payload = b"important-receipt-pdf"
        digest = sha256_bytes(payload)
        uploaded = self.service.handle_direct_upload(
            destination_id="documents",
            filename="receipt.pdf",
            relative_path="taxes/receipt.pdf",
            expected_sha256=digest,
            modified_at=None,
            device_id="pixel-9",
            chunks=[payload],
        )

        # Exists on disk -> already_backed_up & safe_to_delete=True
        checked = self.service.check_files(
            [{"destination_id": "documents", "sha256": digest, "relative_path": "taxes/receipt.pdf"}]
        )
        self.assertEqual(checked[0]["status"], "already_backed_up")
        self.assertTrue(checked[0]["safe_to_delete"])

        # Simulate manual deletion on Ubuntu server -> MUST NOT report safe_to_delete!
        Path(uploaded["stored_path"]).unlink()
        checked_after_delete = self.service.check_files(
            [{"destination_id": "documents", "sha256": digest, "relative_path": "taxes/receipt.pdf"}]
        )
        self.assertEqual(checked_after_delete[0]["status"], "needs_upload")
        self.assertFalse(checked_after_delete[0]["safe_to_delete"])

    # ── Chunked / Resumable Uploads ─────────────────────────────────────────

    def test_chunked_upload_resume_and_complete(self) -> None:
        payload = os.urandom(900)
        digest = sha256_bytes(payload)

        init = self.service.init_upload_session(
            destination_id="documents",
            filename="video.mp4",
            relative_path="clips/video.mp4",
            expected_size=len(payload),
            expected_sha256=digest,
            device_id="pixel-9",
        )
        self.assertEqual(init["status"], "ready")
        upload_id = init["upload_id"]

        # Send chunk 1
        c1 = self.service.append_upload_chunk(upload_id, offset=0, data=payload[:300])
        self.assertEqual(c1["bytes_received"], 300)
        self.assertFalse(c1["complete"])

        # Wrong offset raises ConflictError so client can resync
        with self.assertRaises(ConflictError):
            self.service.append_upload_chunk(upload_id, offset=0, data=payload[:300])

        # Client queries status to resume
        status_info = self.service.get_upload_session_status(upload_id)
        self.assertEqual(status_info["bytes_received"], 300)

        # Send remaining chunks
        self.service.append_upload_chunk(upload_id, offset=300, data=payload[300:700])
        c3 = self.service.append_upload_chunk(upload_id, offset=700, data=payload[700:])
        self.assertTrue(c3["complete"])

        completed = self.service.complete_upload_session(upload_id)
        self.assertEqual(completed["status"], "uploaded")
        self.assertTrue(completed["verified"])
        self.assertTrue(completed["safe_to_delete"])
        stored = Path(completed["stored_path"])
        self.assertEqual(stored.read_bytes(), payload)
        self.assertTrue(str(stored).endswith("clips/video.mp4"))

        # Second init for same file returns already_backed_up immediately
        init_again = self.service.init_upload_session(
            destination_id="documents",
            filename="video.mp4",
            relative_path="clips/video.mp4",
            expected_size=len(payload),
            expected_sha256=digest,
        )
        self.assertEqual(init_again["status"], "already_backed_up")
        self.assertTrue(init_again["safe_to_delete"])

    # ── Existing Ubuntu Pictures Reindex ────────────────────────────────────

    def test_reindex_existing_pictures_folder(self) -> None:
        pics_dir = self.allowed_root / "pictures"
        existing_photo = pics_dir / "2024" / "holiday.jpg"
        existing_photo.parent.mkdir(parents=True, exist_ok=True)
        photo_bytes = b"pre-existing-ubuntu-photo"
        existing_photo.write_bytes(photo_bytes)

        summary = self.service.reindex_destination("pictures")
        self.assertEqual(summary["scanned"], 1)
        self.assertEqual(summary["newly_indexed"], 1)
        self.assertEqual(summary["errors"], 0)

        # Phone checking that exact photo gets already_backed_up immediately
        check = self.service.check_files(
            [{"destination_id": "pictures", "sha256": sha256_bytes(photo_bytes)}]
        )
        self.assertEqual(check[0]["status"], "already_backed_up")
        self.assertTrue(check[0]["safe_to_delete"])

        # Re-running reindex skips already indexed file
        summary2 = self.service.reindex_destination("pictures")
        self.assertEqual(summary2["newly_indexed"], 0)
        self.assertEqual(summary2["already_indexed"], 1)

    # ── Config File Loading ─────────────────────────────────────────────────

    def test_load_yaml_config_with_relative_paths(self) -> None:
        cfg_file = self.root / "custom_config.yaml"
        cfg_file.write_text(
            """
server:
  name: "Home Ubuntu"
  port: 9090
security:
  bootstrap_token: "tok123"
  allow_dynamic_destinations: false
storage:
  database_path: "./state/meta.db"
  staging_dir: "./state/stage"
  allowed_roots:
    - "./photos_root"
destinations:
  - id: "cam"
    name: "Camera"
    path: "./photos_root/cam"
    organize_by: "year_month_day"
""",
            encoding="utf-8",
        )
        cfg = load_config(cfg_file)
        self.assertEqual(cfg.server.name, "Home Ubuntu")
        self.assertEqual(cfg.server.port, 9090)
        self.assertFalse(cfg.security.allow_dynamic_destinations)
        self.assertEqual(cfg.storage.database_path, (self.root / "state/meta.db").resolve())
        self.assertEqual(cfg.destinations[0].organize_by, "year_month_day")

        db = Database(cfg.storage.database_path)
        auth = AuthManager(cfg.security, db)
        svc = BackupService(cfg, db, auth)
        svc.initialize()
        with self.assertRaises(ForbiddenError):
            svc.create_destination(dest_id="blocked", name="Blocked", path="blocked")


if __name__ == "__main__":
    unittest.main()
