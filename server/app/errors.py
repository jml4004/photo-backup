"""Domain exceptions for the Photo Backup Server."""

from __future__ import annotations


class BackupError(Exception):
    """Base application error mapped to an HTTP status code."""

    status_code: int = 400
    code: str = "backup_error"

    def __init__(self, message: str, *, code: str | None = None, status_code: int | None = None):
        super().__init__(message)
        self.message = message
        if code is not None:
            self.code = code
        if status_code is not None:
            self.status_code = status_code


class UnauthorizedError(BackupError):
    status_code = 401
    code = "unauthorized"


class ForbiddenError(BackupError):
    status_code = 403
    code = "forbidden"


class NotFoundError(BackupError):
    status_code = 404
    code = "not_found"


class ConflictError(BackupError):
    status_code = 409
    code = "conflict"


class PayloadTooLargeError(BackupError):
    status_code = 413
    code = "payload_too_large"


class ChecksumMismatchError(BackupError):
    status_code = 422
    code = "checksum_mismatch"


class InvalidPathError(BackupError):
    status_code = 400
    code = "invalid_path"


class ValidationError(BackupError):
    status_code = 400
    code = "validation_error"
