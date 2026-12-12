"""FastAPI HTTP integration tests (run with `pytest` when requirements-dev.txt is installed)."""

from __future__ import annotations

import hashlib
from pathlib import Path

import pytest

fastapi = pytest.importorskip("fastapi")
pytest.importorskip("httpx")

from fastapi.testclient import TestClient  # noqa: E402

from app.config import (  # noqa: E402
    AppConfig,
    DestinationSeed,
    SecurityConfig,
    ServerConfig,
    StorageConfig,
)
from app.main import create_app  # noqa: E402


@pytest.fixture()
def client(tmp_path: Path):
    allowed = tmp_path / "backups"
    cfg = AppConfig(
        server=ServerConfig(name="API Test Server", max_single_upload_bytes=1024 * 1024),
        security=SecurityConfig(bootstrap_token="test-token", allow_dynamic_destinations=True),
        storage=StorageConfig(
            database_path=tmp_path / "backup.db",
            staging_dir=tmp_path / "staging",
            allowed_roots=(allowed,),
        ),
        destinations=(
            DestinationSeed(
                id="pictures",
                name="Pictures",
                path=allowed / "pictures",
                organize_by="year_month",
            ),
        ),
    )
    app = create_app(config=cfg)
    with TestClient(app) as tc:
        yield tc


AUTH_HEADERS = {"Authorization": "Bearer test-token"}


def test_health_and_auth_required(client: TestClient) -> None:
    r = client.get("/api/v1/health")
    assert r.status_code == 200
    assert r.json()["status"] == "ok"

    assert client.get("/api/v1/server/info").status_code == 401
    info = client.get("/api/v1/server/info", headers=AUTH_HEADERS)
    assert info.status_code == 200
    assert info.json()["name"] == "API Test Server"


def test_destinations_and_direct_upload_flow(client: TestClient) -> None:
    # Create a new dynamic destination
    created = client.post(
        "/api/v1/destinations",
        headers=AUTH_HEADERS,
        json={
            "id": "scans",
            "name": "Document Scans",
            "path": "scans",
            "organize_by": "preserve_subpath",
        },
    )
    assert created.status_code == 201
    assert created.json()["id"] == "scans"

    content = b"pdf-document-bytes-sample"
    digest = hashlib.sha256(content).hexdigest()

    # Pre-check -> needs_upload
    chk1 = client.post(
        "/api/v1/backups/check",
        headers=AUTH_HEADERS,
        json={"files": [{"destination_id": "scans", "sha256": digest, "relative_path": "a/doc.pdf"}]},
    )
    assert chk1.status_code == 200
    assert chk1.json()["results"][0]["status"] == "needs_upload"
    assert chk1.json()["results"][0]["safe_to_delete"] is False

    # Upload
    up = client.post(
        "/api/v1/backups/upload",
        headers=AUTH_HEADERS,
        data={"destination_id": "scans", "relative_path": "a/doc.pdf", "sha256": digest},
        files={"file": ("doc.pdf", content, "application/pdf")},
    )
    assert up.status_code == 200
    body = up.json()
    assert body["status"] == "uploaded"
    assert body["verified"] is True
    assert body["safe_to_delete"] is True

    # Pre-check again -> already_backed_up & safe_to_delete
    chk2 = client.post(
        "/api/v1/backups/check",
        headers=AUTH_HEADERS,
        json={"files": [{"destination_id": "scans", "sha256": digest}]},
    )
    assert chk2.json()["results"][0]["status"] == "already_backed_up"
    assert chk2.json()["results"][0]["safe_to_delete"] is True


def test_chunked_upload_api(client: TestClient) -> None:
    content = b"0123456789" * 100
    digest = hashlib.sha256(content).hexdigest()

    init = client.post(
        "/api/v1/backups/uploads/init",
        headers=AUTH_HEADERS,
        json={
            "destination_id": "pictures",
            "filename": "clip.mp4",
            "expected_size": len(content),
            "expected_sha256": digest,
        },
    )
    assert init.status_code == 200
    upload_id = init.json()["upload_id"]

    r1 = client.put(
        f"/api/v1/backups/uploads/{upload_id}/chunk?offset=0",
        headers=AUTH_HEADERS,
        content=content[:400],
    )
    assert r1.status_code == 200
    assert r1.json()["bytes_received"] == 400

    r2 = client.put(
        f"/api/v1/backups/uploads/{upload_id}/chunk?offset=400",
        headers=AUTH_HEADERS,
        content=content[400:],
    )
    assert r2.status_code == 200
    assert r2.json()["complete"] is True

    done = client.post(f"/api/v1/backups/uploads/{upload_id}/complete", headers=AUTH_HEADERS)
    assert done.status_code == 200
    assert done.json()["verified"] is True
    assert done.json()["safe_to_delete"] is True


def test_tv_screensaver_photos_and_content_api(client: TestClient) -> None:
    jpg_bytes = b"\xff\xd8\xff\xe0fake-jpeg-bytes\xff\xd9"
    sha = hashlib.sha256(jpg_bytes).hexdigest()
    up = client.post(
        "/api/v1/backups/upload",
        headers=AUTH_HEADERS,
        data={"destination_id": "pictures", "relative_path": "tv_test.jpg", "sha256": sha},
        files={"file": ("tv_test.jpg", jpg_bytes, "image/jpeg")},
    )
    assert up.status_code == 200

    photos_resp = client.get(
        "/api/v1/destinations/pictures/photos?order=newest&limit=10&offset=0",
        headers=AUTH_HEADERS,
    )
    assert photos_resp.status_code == 200
    body = photos_resp.json()
    assert body["total_count"] == 1
    photos = body["photos"]
    assert len(photos) == 1
    assert photos[0]["filename"] == "tv_test.jpg"

    content_resp = client.get(photos[0]["content_url"], headers=AUTH_HEADERS)
    assert content_resp.status_code == 200
    assert content_resp.content == jpg_bytes
    assert content_resp.headers["content-type"].startswith("image/jpeg")

    thumb_resp = client.get(photos[0]["thumbnail_url"], headers=AUTH_HEADERS)
    assert thumb_resp.status_code == 200
    assert thumb_resp.headers["content-type"].startswith("image/")

    fid = photos[0]["id"]
    fav_resp = client.put(
        f"/api/v1/backups/files/{fid}/favorite",
        headers=AUTH_HEADERS,
        json={"is_favorite": True},
    )
    assert fav_resp.status_code == 200
    assert fav_resp.json()["is_favorite"] is True

    info_resp = client.get(f"/api/v1/backups/files/{fid}/info", headers=AUTH_HEADERS)
    assert info_resp.status_code == 200
    assert info_resp.json()["filename"] == "tv_test.jpg"
    assert info_resp.json()["is_favorite"] is True

    del_resp = client.delete(f"/api/v1/backups/files/{fid}", headers=AUTH_HEADERS)
    assert del_resp.status_code == 204
    after_resp = client.get("/api/v1/destinations/pictures/photos", headers=AUTH_HEADERS)
    assert after_resp.json()["total_count"] == 0
