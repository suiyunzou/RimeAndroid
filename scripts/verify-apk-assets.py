#!/usr/bin/env python3
"""Verify selected source assets against entries embedded in an APK."""

from __future__ import annotations

import argparse
import hashlib
from pathlib import Path
import re
import sys
import zipfile


DEFAULT_SOURCE = "app/src/main/assets"
DEFAULT_ASSETS = (
    "shared/wanxiang.schema.yaml",
)


def normalize_asset_path(raw: str) -> str:
    """Return a safe POSIX asset path relative to the assets directory."""
    value = raw.replace("\\", "/")
    if not value or value.startswith("/") or re.match(r"^[A-Za-z]:", value):
        raise ValueError(f"asset path must be relative: {raw!r}")
    parts: list[str] = []
    for part in value.split("/"):
        if part in ("", "."):
            continue
        if part == "..":
            raise ValueError(f"asset path escapes assets root: {raw!r}")
        parts.append(part)
    if not parts:
        raise ValueError(f"asset path is empty: {raw!r}")
    return "/".join(parts)


def normalize_asset_paths(values: list[str]) -> list[str]:
    result: list[str] = []
    seen: set[str] = set()
    for value in values:
        normalized = normalize_asset_path(value)
        if normalized not in seen:
            seen.add(normalized)
            result.append(normalized)
    return result


def file_sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def verify_assets(apk: Path, source_root: Path, assets: list[str]) -> int:
    if not source_root.is_dir():
        print(f"ERROR: source directory not found: {source_root}", file=sys.stderr)
        return 1
    if not apk.is_file():
        print(f"ERROR: APK not found: {apk}", file=sys.stderr)
        return 1

    passed = 0
    failed = 0
    try:
        with zipfile.ZipFile(apk) as archive:
            for asset in assets:
                entry = f"assets/{asset}"
                source_file = source_root / asset
                if not source_file.is_file():
                    print(f"FAIL {asset} source missing: {source_file}")
                    failed += 1
                    continue
                try:
                    source_bytes = source_file.read_bytes()
                except OSError as error:
                    print(f"FAIL {asset} source read error: {error}")
                    failed += 1
                    continue
                try:
                    apk_bytes = archive.read(entry)
                except KeyError:
                    print(f"FAIL {asset} APK entry missing: {entry}")
                    failed += 1
                    continue
                except (OSError, RuntimeError) as error:
                    print(f"FAIL {asset} APK entry read error: {entry}: {error}")
                    failed += 1
                    continue

                source_hash = file_sha256(source_bytes)
                apk_hash = file_sha256(apk_bytes)
                if source_bytes == apk_bytes:
                    print(
                        f"PASS {asset} size={len(source_bytes)} "
                        f"sha256={source_hash}"
                    )
                    passed += 1
                else:
                    print(
                        f"FAIL {asset} source_size={len(source_bytes)} "
                        f"apk_size={len(apk_bytes)} "
                        f"source_sha256={source_hash} "
                        f"apk_sha256={apk_hash}"
                    )
                    failed += 1
    except (OSError, zipfile.BadZipFile) as error:
        print(f"ERROR: cannot read APK {apk}: {error}", file=sys.stderr)
        return 1

    print(f"SUMMARY: checked={len(assets)} passed={passed} failed={failed}")
    return 0 if failed == 0 else 1


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Compare source assets with entries embedded in an APK."
    )
    parser.add_argument("--apk", required=True, help="APK path")
    parser.add_argument(
        "--source",
        default=DEFAULT_SOURCE,
        help=f"source assets directory (default: {DEFAULT_SOURCE})",
    )
    parser.add_argument(
        "--asset",
        action="append",
        default=None,
        help=(
            "asset path relative to assets; repeat to check multiple assets "
            "(default: the correction pipeline assets)"
        ),
    )
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    values = args.asset if args.asset is not None else list(DEFAULT_ASSETS)
    try:
        assets = normalize_asset_paths(values)
    except ValueError as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 1
    return verify_assets(Path(args.apk), Path(args.source), assets)


if __name__ == "__main__":
    sys.exit(main())
