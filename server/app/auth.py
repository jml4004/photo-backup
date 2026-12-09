"""Bearer API token generation and constant-time verification."""

from __future__ import annotations

import hashlib
import hmac
import secrets
import uuid
from dataclasses import dataclass

from app.config import SecurityConfig
from app.database import Database, TokenRecord
from app.errors import UnauthorizedError


@dataclass(frozen=True)
class AuthContext:
    token_id: str
    label: str
    is_admin: bool


def generate_api_token() -> str:
    """Generate a high-entropy bearer token with a recognizable prefix."""
    return f"pb_{secrets.token_urlsafe(32)}"


def hash_api_token(raw_token: str) -> str:
    """Hash a raw bearer token using SHA-256 for storage."""
    return hashlib.sha256(raw_token.encode("utf-8")).hexdigest()


class AuthManager:
    """Authenticates incoming Bearer tokens against bootstrap token and SQLite tokens."""

    def __init__(self, security_config: SecurityConfig, db: Database):
        self._security = security_config
        self._db = db

    def create_device_token(self, label: str, *, is_admin: bool = True) -> tuple[TokenRecord, str]:
        cleaned_label = label.strip() or "android-device"
        raw_token = generate_api_token()
        token_hash = hash_api_token(raw_token)
        record = self._db.create_token(
            token_id=str(uuid.uuid4()),
            label=cleaned_label,
            token_hash=token_hash,
            is_admin=is_admin,
        )
        return record, raw_token

    def verify_token(self, raw_token: str | None) -> AuthContext:
        if not raw_token or not raw_token.strip():
            raise UnauthorizedError("Missing API token.")

        candidate = raw_token.strip()

        # 1. Check optional bootstrap token configured in config.yaml / env
        bootstrap = self._security.bootstrap_token
        if bootstrap and hmac.compare_digest(candidate, bootstrap):
            return AuthContext(token_id="bootstrap", label="bootstrap", is_admin=True)

        # 2. Check active device tokens stored as SHA-256 hashes in SQLite
        token_hash = hash_api_token(candidate)
        record = self._db.find_active_token_by_hash(token_hash)
        if record is not None:
            self._db.touch_token_last_used(record.id)
            return AuthContext(
                token_id=record.id,
                label=record.label,
                is_admin=record.is_admin,
            )

        raise UnauthorizedError("Invalid or revoked API token.")

    def parse_authorization_header(self, authorization: str | None) -> AuthContext:
        if not authorization:
            raise UnauthorizedError("Missing Authorization header.")
        parts = authorization.strip().split(None, 1)
        if len(parts) != 2 or parts[0].lower() != "bearer":
            raise UnauthorizedError("Authorization header must use 'Bearer <token>'.")
        return self.verify_token(parts[1])
