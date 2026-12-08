#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Keep ``packs/manifest.json`` in step with the files it publishes.

Why
---
``PacksInstaller`` on the client (``app/src/main/java/com/liyu/ime/smart/PackInstaller.kt``)
downloads each entry, checks the byte count and the SHA-256 against the manifest, and only
then replaces the local copy. A manifest whose hash is stale therefore fails every download —
and it fails *closed*, so nothing tells you until a user taps 检查更新. This script is the
offline check: each entry must point at a file in this repository whose bytes match the
declared ``bytes``/``sha256``.

Usage::

    python scripts/packs-manifest.py --check          # verify every entry (exit 1 on drift)
    python scripts/packs-manifest.py --update         # rewrite bytes/sha256 from the files
    python scripts/packs-manifest.py --bump mingren   # version + 1 after changing the content
    python scripts/packs-manifest.py --list           # print id / version / bytes

The manifest URL a client uses is ``packs/manifest.json`` on the default branch; a user may
override it with their own manifest of the same format (see ``docs``/the app's 更新来源 row).
"""

from __future__ import annotations

import argparse
import hashlib
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MANIFEST = ROOT / "packs" / "manifest.json"
RAW_PREFIX = "https://raw.githubusercontent.com/suiyunzou/RimeAndroid/main/"

REQUIRED = ("id", "title", "version", "url", "bytes", "sha256", "minAppVersion")


def local_path(url: str) -> Path | None:
    """Map a published raw URL back to the checkout; None when it is not ours."""
    if not url.startswith(RAW_PREFIX):
        return None
    relative = url[len(RAW_PREFIX):]
    if ".." in Path(relative).parts:
        return None
    return ROOT / relative


def digest(path: Path) -> tuple[int, str]:
    data = path.read_bytes()
    return len(data), hashlib.sha256(data).hexdigest()


def load() -> dict:
    manifest = json.loads(MANIFEST.read_text(encoding="utf-8"))
    packs = manifest.get("packs")
    if not isinstance(packs, list) or not packs:
        raise SystemExit("manifest 里没有 packs")
    seen = set()
    for pack in packs:
        missing = [key for key in REQUIRED if key not in pack]
        if missing:
            raise SystemExit(f"{pack.get('id', '?')} 缺少字段：{', '.join(missing)}")
        if pack["id"] in seen:
            raise SystemExit(f"词包 id 重复：{pack['id']}")
        seen.add(pack["id"])
        if not str(pack["url"]).startswith("https://"):
            raise SystemExit(f"{pack['id']} 的地址必须是 https")
    return manifest


def save(manifest: dict) -> None:
    MANIFEST.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def check(manifest: dict) -> int:
    problems = 0
    for pack in manifest["packs"]:
        path = local_path(pack["url"])
        if path is None:
            print(f"[skip  ] {pack['id']}: 不是本仓库地址，无法离线核对")
            continue
        if not path.is_file():
            print(f"[FAILED] {pack['id']}: 文件不存在 {path.relative_to(ROOT)}")
            problems += 1
            continue
        size, sha = digest(path)
        ok = size == pack["bytes"] and sha == pack["sha256"]
        print(f"[{'ok' if ok else 'FAILED'}] {pack['id']} v{pack['version']}: {size} B {sha[:12]}…")
        if not ok:
            print(f"         清单写的是 {pack['bytes']} B {str(pack['sha256'])[:12]}…；跑 --update 修正")
            problems += 1
    if problems:
        print(f"FAILED: {problems} 个词包与清单不一致", file=sys.stderr)
        return 1
    print(f"OK: {len(manifest['packs'])} 个词包与清单一致")
    return 0


def update(manifest: dict) -> int:
    for pack in manifest["packs"]:
        path = local_path(pack["url"])
        if path is None or not path.is_file():
            print(f"[skip  ] {pack['id']}: 没有可核对的本地文件")
            continue
        pack["bytes"], pack["sha256"] = digest(path)
        print(f"[upd   ] {pack['id']}: {pack['bytes']} B {pack['sha256'][:12]}…")
    save(manifest)
    return 0


def bump(manifest: dict, pack_id: str) -> int:
    for pack in manifest["packs"]:
        if pack["id"] == pack_id:
            pack["version"] += 1
            print(f"[bump  ] {pack_id} -> v{pack['version']}")
            save(manifest)
            return 0
    print(f"没有这个词包：{pack_id}", file=sys.stderr)
    return 1


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description="维护 packs/manifest.json")
    parser.add_argument("--check", action="store_true", help="核对每个词包的字节数与 sha256")
    parser.add_argument("--update", action="store_true", help="按仓库里的文件重写 bytes/sha256")
    parser.add_argument("--bump", metavar="ID", help="把某个词包的 version 加一")
    parser.add_argument("--list", action="store_true", help="列出词包")
    args = parser.parse_args(argv)
    manifest = load()
    if args.list:
        for pack in manifest["packs"]:
            print(f"{pack['id']}\tv{pack['version']}\t{pack['bytes']} B\t{pack['title']}")
        return 0
    if args.bump:
        return bump(manifest, args.bump)
    if args.update:
        return update(manifest)
    return check(manifest)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
