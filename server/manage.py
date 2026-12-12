#!/usr/bin/env python3
"""Admin CLI for Photo Backup Server (tokens, destinations, reindexing, status)."""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

from app.auth import AuthManager
from app.config import load_config
from app.database import Database
from app.errors import BackupError
from app.service import BackupService


def _build_service(config_path: str | None) -> BackupService:
    cfg = load_config(config_path)
    db = Database(cfg.storage.database_path)
    auth = AuthManager(cfg.security, db)
    svc = BackupService(cfg, db, auth)
    svc.initialize()
    return svc


def cmd_create_token(args: argparse.Namespace) -> int:
    svc = _build_service(args.config)
    record, raw_token = svc.auth.create_device_token(
        args.label, is_admin=not args.non_admin
    )
    print(f"Token created for '{record.label}' (id={record.id}, admin={record.is_admin})")
    print(f"Bearer Token (save this now, it will not be shown again):\n{raw_token}")
    return 0


def cmd_list_tokens(args: argparse.Namespace) -> int:
    svc = _build_service(args.config)
    tokens = svc.db.list_tokens()
    if not tokens:
        print("No device tokens created yet.")
        return 0
    for t in tokens:
        state = "REVOKED" if t.revoked_at else "ACTIVE"
        role = "admin" if t.is_admin else "client"
        print(f"{t.id}  [{state}] ({role})  label={t.label}  last_used={t.last_used_at or 'never'}")
    return 0


def cmd_revoke_token(args: argparse.Namespace) -> int:
    svc = _build_service(args.config)
    if svc.db.revoke_token(args.token_id):
        print(f"Revoked token {args.token_id}")
        return 0
    print(f"Active token not found: {args.token_id}", file=sys.stderr)
    return 1


def cmd_add_destination(args: argparse.Namespace) -> int:
    svc = _build_service(args.config)
    created = svc.create_destination(
        dest_id=args.id,
        name=args.name or args.id,
        path=args.path,
        organize_by=args.organize_by,
        enabled=not args.disabled,
        enforce_dynamic_flag=False,
    )
    print(json.dumps(created, indent=2))
    return 0


def cmd_update_destination(args: argparse.Namespace) -> int:
    svc = _build_service(args.config)
    enabled: bool | None = None
    if args.enable:
        enabled = True
    elif args.disable:
        enabled = False

    updated = svc.update_destination(
        args.id,
        name=args.name,
        path=args.path,
        organize_by=args.organize_by,
        enabled=enabled,
        enforce_dynamic_flag=False,
    )
    print(json.dumps(updated, indent=2))
    return 0


def cmd_delete_destination(args: argparse.Namespace) -> int:
    svc = _build_service(args.config)
    svc.delete_destination(args.id, enforce_dynamic_flag=False)
    print(f"Unregistered destination '{args.id}' (files on disk were NOT deleted).")
    return 0


def cmd_list_destinations(args: argparse.Namespace) -> int:
    svc = _build_service(args.config)
    dests = svc.list_destinations()
    if not dests:
        print("No destinations configured.")
        return 0
    for d in dests:
        state = "enabled" if d["enabled"] else "disabled"
        print(
            f"{d['id']}  [{state}]  name={d['name']!r}  path={d['path']}  "
            f"organize={d['organize_by']}  files={d['file_count']}"
        )
    return 0


def cmd_reindex(args: argparse.Namespace) -> int:
    svc = _build_service(args.config)
    if args.dest_id == "--all" or args.all:
        targets = [d["id"] for d in svc.list_destinations()]
    else:
        targets = [args.dest_id]

    for dest_id in targets:
        summary = svc.reindex_destination(dest_id)
        print(json.dumps(summary, indent=2))
    return 0


def cmd_organize(args: argparse.Namespace) -> int:
    svc = _build_service(args.config)
    summary = svc.organize_destination(
        args.dest_id,
        dry_run=args.dry_run,
        prune_empty_dirs=args.prune_empty_dirs,
        use_mtime_only=args.use_mtime_only,
    )
    print(json.dumps(summary, indent=2))
    return 0


def cmd_status(args: argparse.Namespace) -> int:
    svc = _build_service(args.config)
    print(json.dumps(svc.get_server_info(), indent=2))
    return 0


def cmd_cleanup(args: argparse.Namespace) -> int:
    svc = _build_service(args.config)
    removed = svc.cleanup_expired_sessions()
    print(f"Cleaned up {removed} expired upload session(s).")
    return 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="manage.py",
        description="Photo Backup Server management CLI",
    )
    parser.add_argument(
        "-c",
        "--config",
        default=None,
        help="Path to config.yaml (defaults to PHOTO_BACKUP_CONFIG or ./config.yaml)",
    )
    sub = parser.add_subparsers(dest="command", required=True)

    p_tok = sub.add_parser("create-token", help="Generate a new API bearer token for a phone")
    p_tok.add_argument("label", help="Device or user label (e.g. 'Jamal Phone')")
    p_tok.add_argument(
        "--non-admin",
        action="store_true",
        help="Restrict token to backups/reads (cannot create/delete destinations or tokens)",
    )
    p_tok.set_defaults(func=cmd_create_token)

    p_ltok = sub.add_parser("list-tokens", help="List API tokens")
    p_ltok.set_defaults(func=cmd_list_tokens)

    p_rtok = sub.add_parser("revoke-token", help="Revoke an API token by ID")
    p_rtok.add_argument("token_id")
    p_rtok.set_defaults(func=cmd_revoke_token)

    p_add = sub.add_parser("add-destination", help="Register a new backup destination folder")
    p_add.add_argument("id", help="Slug ID (e.g. camera, documents)")
    p_add.add_argument("path", help="Directory path (inside allowed_roots)")
    p_add.add_argument("--name", default=None, help="Human-friendly name")
    p_add.add_argument(
        "--organize-by",
        default="preserve_subpath",
        choices=["none", "preserve_subpath", "year_month", "year_month_day"],
    )
    p_add.add_argument("--disabled", action="store_true")
    p_add.set_defaults(func=cmd_add_destination)

    p_upd = sub.add_parser("update-destination", help="Update an existing destination's path, name, or mode")
    p_upd.add_argument("id", help="Existing destination slug ID (e.g. pictures)")
    p_upd.add_argument("--name", default=None, help="New human-friendly name")
    p_upd.add_argument("--path", default=None, help="New directory path (inside allowed_roots)")
    p_upd.add_argument(
        "--organize-by",
        default=None,
        choices=["none", "preserve_subpath", "year_month", "year_month_day"],
    )
    state_grp = p_upd.add_mutually_exclusive_group()
    state_grp.add_argument("--enable", action="store_true", help="Enable this destination")
    state_grp.add_argument("--disable", action="store_true", help="Disable this destination")
    p_upd.set_defaults(func=cmd_update_destination)

    p_del = sub.add_parser(
        "delete-destination",
        help="Unregister a destination (keeps all backed-up files on disk)",
    )
    p_del.add_argument("id", help="Destination slug ID to unregister")
    p_del.set_defaults(func=cmd_delete_destination)

    p_ldest = sub.add_parser("list-destinations", help="List all backup destinations")
    p_ldest.set_defaults(func=cmd_list_destinations)

    p_reidx = sub.add_parser(
        "reindex",
        help="Scan existing files on Ubuntu into the dedup database so phones won't re-upload them",
    )
    p_reidx.add_argument("dest_id", nargs="?", default=None, help="Destination ID to reindex")
    p_reidx.add_argument("--all", action="store_true", help="Reindex all configured destinations")
    p_reidx.set_defaults(func=cmd_reindex)

    p_org = sub.add_parser(
        "organize",
        help="Sort existing files in a destination into its configured date folders (e.g. YYYY/MM/DD/) and update the index",
    )
    p_org.add_argument("dest_id", help="Destination ID to organize (e.g. jellyfin-photos)")
    p_org.add_argument(
        "--dry-run",
        action="store_true",
        help="Preview planned moves without modifying any files or database records",
    )
    p_org.add_argument(
        "--prune-empty-dirs",
        action="store_true",
        help="Remove empty folders left behind after moving files",
    )
    p_org.add_argument(
        "--use-mtime-only",
        action="store_true",
        help="Use only file modified time instead of EXIF Date Taken / filename dates",
    )
    p_org.set_defaults(func=cmd_organize)

    p_stat = sub.add_parser("status", help="Show server info, limits, disk usage, and stats")
    p_stat.set_defaults(func=cmd_status)

    p_clean = sub.add_parser("cleanup", help="Remove expired incomplete upload sessions")
    p_clean.set_defaults(func=cmd_cleanup)

    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    if args.command == "reindex" and not args.all and not args.dest_id:
        parser.error("Provide either a destination ID or --all.")
    try:
        return args.func(args)
    except BackupError as exc:
        print(f"Error [{exc.code}]: {exc.message}", file=sys.stderr)
        return 1
    except Exception as exc:
        print(f"Unexpected error: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
