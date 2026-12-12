"""FastAPI application factory and REST API routes for the Photo Backup Server."""

from __future__ import annotations

from contextlib import asynccontextmanager
import logging
import mimetypes
from pathlib import Path
import sqlite3
from typing import Any, Iterator

from fastapi import Depends, FastAPI, File, Form, Header, Query, Request, UploadFile, status
from fastapi.responses import FileResponse, JSONResponse

from app import __version__
from app.auth import AuthContext, AuthManager
from app.config import AppConfig, load_config
from app.database import Database
from app.errors import BackupError, ForbiddenError
from app.schemas import (
    BatchDeleteRequest,
    CheckFilesRequest,
    DestinationCreateRequest,
    DestinationUpdateRequest,
    FavoriteRequest,
    InitUploadSessionRequest,
    TokenCreateRequest,
)
from app.service import BackupService

UPLOAD_READ_CHUNK_BYTES = 1024 * 1024  # 1 MiB


def _iter_upload_file(upload: UploadFile) -> Iterator[bytes]:
    """Read an incoming UploadFile synchronously in bounded chunks."""
    while True:
        chunk = upload.file.read(UPLOAD_READ_CHUNK_BYTES)
        if not chunk:
            break
        yield chunk


def create_app(config_path: str | Path | None = None, *, config: AppConfig | None = None) -> FastAPI:
    """Create and configure the FastAPI application instance."""
    resolved_config = config or load_config(config_path)
    db = Database(resolved_config.storage.database_path)
    auth_manager = AuthManager(resolved_config.security, db)
    service = BackupService(resolved_config, db, auth_manager)

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        service.initialize()
        yield

    app = FastAPI(
        title=resolved_config.server.name,
        version=__version__,
        description="Self-hosted 1-way photo and file backup API with dynamic destinations and SHA-256 verification.",
        lifespan=lifespan,
    )
    app.state.config = resolved_config
    app.state.db = db
    app.state.auth = auth_manager
    app.state.service = service

    logger = logging.getLogger("photo_backup")

    @app.exception_handler(BackupError)
    async def backup_error_handler(_request: Request, exc: BackupError) -> JSONResponse:
        return JSONResponse(
            status_code=exc.status_code,
            content={
                "error": {
                    "code": exc.code,
                    "message": exc.message,
                }
            },
        )

    @app.exception_handler(OSError)
    async def os_error_handler(_request: Request, exc: OSError) -> JSONResponse:
        logger.exception("Filesystem error while handling request")
        return JSONResponse(
            status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
            content={
                "error": {
                    "code": "storage_error",
                    "message": f"{type(exc).__name__}: {exc}",
                }
            },
        )

    @app.exception_handler(sqlite3.Error)
    async def sqlite_error_handler(_request: Request, exc: sqlite3.Error) -> JSONResponse:
        logger.exception("Database error while handling request")
        return JSONResponse(
            status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
            content={
                "error": {
                    "code": "database_error",
                    "message": f"{type(exc).__name__}: {exc}",
                }
            },
        )

    def require_auth(authorization: str | None = Header(default=None)) -> AuthContext:
        return auth_manager.parse_authorization_header(authorization)

    def require_admin(ctx: AuthContext = Depends(require_auth)) -> AuthContext:
        if not ctx.is_admin:
            raise ForbiddenError("Admin token required for this operation.")
        return ctx

    # ── Health & Server Info ────────────────────────────────────────────────

    @app.get("/api/v1/health", tags=["system"])
    def health_check() -> dict[str, str]:
        return {"status": "ok", "version": __version__}

    @app.get("/api/v1/server/info", tags=["system"])
    def server_info(_ctx: AuthContext = Depends(require_auth)) -> dict[str, Any]:
        return service.get_server_info()

    # ── Destinations ────────────────────────────────────────────────────────

    @app.get("/api/v1/destinations", tags=["destinations"])
    def list_destinations(
        enabled_only: bool = Query(default=False),
        _ctx: AuthContext = Depends(require_auth),
    ) -> dict[str, Any]:
        return {"destinations": service.list_destinations(enabled_only=enabled_only)}

    @app.get("/api/v1/destinations/{dest_id}", tags=["destinations"])
    def get_destination(
        dest_id: str,
        _ctx: AuthContext = Depends(require_auth),
    ) -> dict[str, Any]:
        return service.get_destination_details(dest_id)

    @app.post(
        "/api/v1/destinations",
        status_code=status.HTTP_201_CREATED,
        tags=["destinations"],
    )
    def create_destination(
        payload: DestinationCreateRequest,
        _ctx: AuthContext = Depends(require_admin),
    ) -> dict[str, Any]:
        return service.create_destination(
            dest_id=payload.id,
            name=payload.name,
            path=payload.path,
            organize_by=payload.organize_by,
            enabled=payload.enabled,
        )

    @app.patch("/api/v1/destinations/{dest_id}", tags=["destinations"])
    def update_destination(
        dest_id: str,
        payload: DestinationUpdateRequest,
        _ctx: AuthContext = Depends(require_admin),
    ) -> dict[str, Any]:
        return service.update_destination(
            dest_id,
            name=payload.name,
            path=payload.path,
            organize_by=payload.organize_by,
            enabled=payload.enabled,
        )

    @app.delete(
        "/api/v1/destinations/{dest_id}",
        status_code=status.HTTP_204_NO_CONTENT,
        tags=["destinations"],
    )
    def delete_destination(
        dest_id: str,
        _ctx: AuthContext = Depends(require_admin),
    ) -> None:
        service.delete_destination(dest_id)

    @app.post("/api/v1/destinations/{dest_id}/reindex", tags=["destinations"])
    def reindex_destination(
        dest_id: str,
        _ctx: AuthContext = Depends(require_admin),
    ) -> dict[str, Any]:
        return service.reindex_destination(dest_id)

    @app.post("/api/v1/destinations/{dest_id}/organize", tags=["destinations"])
    def organize_destination(
        dest_id: str,
        dry_run: bool = Query(default=False),
        prune_empty_dirs: bool = Query(default=False),
        use_mtime_only: bool = Query(default=False),
        _ctx: AuthContext = Depends(require_admin),
    ) -> dict[str, Any]:
        return service.organize_destination(
            dest_id,
            dry_run=dry_run,
            prune_empty_dirs=prune_empty_dirs,
            use_mtime_only=use_mtime_only,
        )

    @app.get("/api/v1/destinations/{dest_id}/photos", tags=["destinations"])
    def list_destination_photos(
        dest_id: str,
        order: str = Query(default="random", pattern="^(random|newest)$"),
        limit: int = Query(default=50, ge=1, le=200),
        offset: int = Query(default=0, ge=0),
        include_videos: bool = Query(default=False),
        media_filter: str = Query(default="all", pattern="^(all|photos|videos)$"),
        favorites_only: bool = Query(default=False),
        year: int | None = Query(default=None, ge=1990, le=2099),
        month: int | None = Query(default=None, ge=1, le=12),
        query: str | None = Query(default=None, max_length=120),
        _ctx: AuthContext = Depends(require_auth),
    ) -> dict[str, Any]:
        photos, total_count, available_years = service.list_destination_photos(
            dest_id,
            order=order,
            limit=limit,
            offset=offset,
            include_videos=include_videos,
            media_filter=media_filter,
            favorites_only=favorites_only,
            year=year,
            month=month,
            query=query,
        )
        return {
            "destination_id": dest_id,
            "total_count": total_count,
            "offset": offset,
            "limit": limit,
            "available_years": available_years,
            "photos": photos,
        }

    # ── Backups: Pre-check, Direct Upload, Chunked/Resumable Upload ─────────

    @app.post("/api/v1/backups/check", tags=["backups"])
    def check_files(
        payload: CheckFilesRequest,
        _ctx: AuthContext = Depends(require_auth),
    ) -> dict[str, Any]:
        results = service.check_files([item.model_dump() for item in payload.files])
        return {"results": results}

    @app.post("/api/v1/backups/upload", tags=["backups"])
    def direct_upload(
        destination_id: str = Form(...),
        file: UploadFile = File(...),
        relative_path: str | None = Form(default=None),
        sha256: str | None = Form(default=None),
        modified_at: float | None = Form(default=None),
        device_id: str | None = Form(default=None),
        ctx: AuthContext = Depends(require_auth),
    ) -> dict[str, Any]:
        try:
            return service.handle_direct_upload(
                destination_id=destination_id,
                filename=file.filename or "unnamed",
                relative_path=relative_path,
                expected_sha256=sha256,
                modified_at=modified_at,
                device_id=device_id or ctx.label,
                chunks=_iter_upload_file(file),
            )
        finally:
            file.file.close()

    @app.post("/api/v1/backups/uploads/init", tags=["backups"])
    def init_upload_session(
        payload: InitUploadSessionRequest,
        ctx: AuthContext = Depends(require_auth),
    ) -> dict[str, Any]:
        return service.init_upload_session(
            destination_id=payload.destination_id,
            filename=payload.filename,
            relative_path=payload.relative_path,
            expected_size=payload.expected_size,
            expected_sha256=payload.expected_sha256,
            modified_at=payload.modified_at,
            device_id=payload.device_id or ctx.label,
        )

    @app.get("/api/v1/backups/uploads/{upload_id}", tags=["backups"])
    def get_upload_session(
        upload_id: str,
        _ctx: AuthContext = Depends(require_auth),
    ) -> dict[str, Any]:
        return service.get_upload_session_status(upload_id)

    @app.put("/api/v1/backups/uploads/{upload_id}/chunk", tags=["backups"])
    async def upload_chunk(
        upload_id: str,
        request: Request,
        offset: int = Query(..., ge=0),
        _ctx: AuthContext = Depends(require_auth),
    ) -> dict[str, Any]:
        data = await request.body()
        return service.append_upload_chunk(upload_id, offset=offset, data=data)

    @app.post("/api/v1/backups/uploads/{upload_id}/complete", tags=["backups"])
    def complete_upload(
        upload_id: str,
        _ctx: AuthContext = Depends(require_auth),
    ) -> dict[str, Any]:
        return service.complete_upload_session(upload_id)

    @app.delete(
        "/api/v1/backups/uploads/{upload_id}",
        status_code=status.HTTP_204_NO_CONTENT,
        tags=["backups"],
    )
    def abort_upload(
        upload_id: str,
        _ctx: AuthContext = Depends(require_auth),
    ) -> None:
        service.abort_upload_session(upload_id)

    @app.get("/api/v1/backups/files", tags=["backups"])
    def list_files(
        destination_id: str | None = Query(default=None),
        limit: int = Query(default=50, ge=1, le=500),
        offset: int = Query(default=0, ge=0),
        _ctx: AuthContext = Depends(require_auth),
    ) -> dict[str, Any]:
        return {
            "files": service.list_backed_up_files(
                destination_id=destination_id, limit=limit, offset=offset
            )
        }

    @app.get("/api/v1/backups/files/{file_id}/content", tags=["backups"])
    def download_file_content(
        file_id: int,
        _ctx: AuthContext = Depends(require_auth),
    ) -> FileResponse:
        record, file_path = service.resolve_backed_up_file_path(file_id)
        guessed, _ = mimetypes.guess_type(record.original_filename)
        return FileResponse(
            path=file_path,
            media_type=guessed or "application/octet-stream",
            filename=record.original_filename,
            headers={"Cache-Control": "private, max-age=3600"},
        )

    @app.get("/api/v1/backups/files/{file_id}/thumbnail", tags=["backups"])
    def download_file_thumbnail(
        file_id: int,
        max_size: int = Query(default=400, ge=128, le=1024),
        _ctx: AuthContext = Depends(require_auth),
    ) -> FileResponse:
        thumb_path, media_type = service.get_or_create_thumbnail(file_id, max_size=max_size)
        return FileResponse(
            path=thumb_path,
            media_type=media_type,
            headers={"Cache-Control": "private, max-age=86400"},
        )

    @app.get("/api/v1/backups/files/{file_id}/info", tags=["backups"])
    def get_file_info(
        file_id: int,
        _ctx: AuthContext = Depends(require_auth),
    ) -> dict[str, Any]:
        return service.get_file_info(file_id)

    @app.put("/api/v1/backups/files/{file_id}/favorite", tags=["backups"])
    def set_file_favorite(
        file_id: int,
        payload: FavoriteRequest,
        _ctx: AuthContext = Depends(require_auth),
    ) -> dict[str, Any]:
        return service.set_file_favorite(file_id, payload.is_favorite)

    @app.delete(
        "/api/v1/backups/files/{file_id}",
        status_code=status.HTTP_204_NO_CONTENT,
        tags=["backups"],
    )
    def delete_file(
        file_id: int,
        _ctx: AuthContext = Depends(require_admin),
    ) -> None:
        service.delete_backed_up_file(file_id)

    @app.post("/api/v1/backups/files/batch-delete", tags=["backups"])
    def batch_delete_files(
        payload: BatchDeleteRequest,
        _ctx: AuthContext = Depends(require_admin),
    ) -> dict[str, Any]:
        return service.batch_delete_backed_up_files(payload.file_ids)

    # ── Device Token Management ─────────────────────────────────────────────

    @app.get("/api/v1/tokens", tags=["tokens"])
    def list_tokens(_ctx: AuthContext = Depends(require_admin)) -> dict[str, Any]:
        tokens = db.list_tokens()
        return {
            "tokens": [
                {
                    "id": t.id,
                    "label": t.label,
                    "is_admin": t.is_admin,
                    "created_at": t.created_at,
                    "last_used_at": t.last_used_at,
                    "revoked_at": t.revoked_at,
                }
                for t in tokens
            ]
        }

    @app.post(
        "/api/v1/tokens",
        status_code=status.HTTP_201_CREATED,
        tags=["tokens"],
    )
    def create_token(
        payload: TokenCreateRequest,
        _ctx: AuthContext = Depends(require_admin),
    ) -> dict[str, Any]:
        record, raw_token = auth_manager.create_device_token(
            payload.label, is_admin=payload.is_admin
        )
        return {
            "id": record.id,
            "label": record.label,
            "is_admin": record.is_admin,
            "created_at": record.created_at,
            "token": raw_token,
        }

    @app.delete(
        "/api/v1/tokens/{token_id}",
        status_code=status.HTTP_204_NO_CONTENT,
        tags=["tokens"],
    )
    def revoke_token(
        token_id: str,
        _ctx: AuthContext = Depends(require_admin),
    ) -> None:
        if not db.revoke_token(token_id):
            from app.errors import NotFoundError

            raise NotFoundError(f"Active token '{token_id}' not found.")

    return app


def get_asgi_app() -> FastAPI:
    """Entrypoint used by Uvicorn (`uvicorn app.main:get_asgi_app --factory`)."""
    return create_app()
