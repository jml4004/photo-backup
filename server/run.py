#!/usr/bin/env python3
"""Server entrypoint that reads host/port from config.yaml and launches Uvicorn."""

from __future__ import annotations

import os
import uvicorn

from app.config import load_config


def main() -> None:
    cfg = load_config()
    forwarded_ips = os.environ.get("PHOTO_BACKUP_FORWARDED_ALLOW_IPS", "127.0.0.1")
    uvicorn.run(
        "app.main:get_asgi_app",
        factory=True,
        host=cfg.server.host,
        port=cfg.server.port,
        proxy_headers=True,
        forwarded_allow_ips=forwarded_ips,
    )


if __name__ == "__main__":
    main()
