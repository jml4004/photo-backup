"""Pydantic request and response schemas for the FastAPI layer."""

from __future__ import annotations

from pydantic import BaseModel, Field


class DestinationCreateRequest(BaseModel):
    id: str = Field(..., min_length=1, max_length=64, examples=["camera"])
    name: str = Field(..., min_length=1, max_length=120, examples=["Camera Photos"])
    path: str = Field(
        ...,
        min_length=1,
        description="Relative to the first allowed_root or an absolute path inside allowed_roots.",
        examples=["camera"],
    )
    organize_by: str = Field(
        default="preserve_subpath",
        description="One of: none, preserve_subpath, year_month, year_month_day",
    )
    enabled: bool = True


class DestinationUpdateRequest(BaseModel):
    name: str | None = Field(default=None, min_length=1, max_length=120)
    path: str | None = Field(default=None, min_length=1)
    organize_by: str | None = None
    enabled: bool | None = None


class CheckFileItem(BaseModel):
    destination_id: str
    sha256: str
    filename: str | None = None
    relative_path: str | None = None
    size_bytes: int | None = None


class CheckFilesRequest(BaseModel):
    files: list[CheckFileItem] = Field(..., min_length=1, max_length=500)


class InitUploadSessionRequest(BaseModel):
    destination_id: str
    filename: str = Field(..., min_length=1)
    relative_path: str | None = None
    expected_size: int = Field(..., ge=0)
    expected_sha256: str
    modified_at: float | None = None
    device_id: str | None = None


class TokenCreateRequest(BaseModel):
    label: str = Field(..., min_length=1, max_length=120, examples=["Pixel 9 Pro"])
    is_admin: bool = True


class FavoriteRequest(BaseModel):
    is_favorite: bool


class BatchDeleteRequest(BaseModel):
    file_ids: list[int] = Field(..., min_length=1, max_length=200)
