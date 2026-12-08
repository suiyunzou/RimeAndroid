#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Convert a shipped Wanxiang dictionary into a downloadable word pack.

Why
---
The app installs a public word pack by downloading it straight into
``smart_packs/<id>.tsv`` (``PackInstaller.kt``) and the native
``local_dictionary_translator`` reads that directory as
``text<TAB>code<TAB>weight``.  Serving the raw ``.dict.yaml`` therefore gave the
client a file the engine cannot parse: the download succeeded, the candidates
never appeared.

This script is the offline half of the fix: it turns
``app/src/main/assets/shared/dicts/<id>.dict.yaml`` into
``packs/files/<id>.tsv`` in exactly that three-column format, dropping the YAML
header and every comment line.  The output is byte-stable for a given input, so
``scripts/packs-manifest.py --update`` produces the same hash on every machine.

Usage::

    python scripts/packs-to-tsv.py                 # convert mingren/yiren/duoyin
    python scripts/packs-to-tsv.py mingren         # convert only the named packs
    python scripts/packs-to-tsv.py --check         # dry run: report drift only

After converting, refresh the manifest::

    python scripts/packs-manifest.py --update && python scripts/packs-manifest.py --check

A pack whose content changed also needs ``--bump <id>`` so installed clients pick
it up (the client only downloads a pack when the manifest version is newer).
"""

from __future__ import annotations

import hashlib
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE_DIR = ROOT / "app" / "src" / "main" / "assets" / "shared" / "dicts"
OUTPUT_DIR = ROOT / "packs" / "files"
DEFAULT_PACKS = ("mingren", "yiren", "duoyin")
# A row without a weight column still is a real word; give it the lowest usable
# weight instead of dropping the entry, and report how many did that.
FALLBACK_WEIGHT = 1


def split_header(lines: list[str]) -> list[str]:
    """Return the entry lines that follow the YAML front matter."""
    started = False
    for index, line in enumerate(lines):
        stripped = line.strip()
        if stripped == "---":
            started = True
            continue
        if started and stripped == "...":
            return lines[index + 1 :]
    # No front matter: treat everything as body (the parser still skips comments).
    return lines


def convert(pack_id: str) -> tuple[bytes, dict[str, int]]:
    source = SOURCE_DIR / f"{pack_id}.dict.yaml"
    if not source.is_file():
        raise SystemExit(f"找不到词典：{source.relative_to(ROOT)}")
    body = split_header(source.read_text(encoding="utf-8").splitlines())
    stats = {"read": len(body), "written": 0, "comments": 0, "blank": 0, "defaulted": 0, "invalid": 0}
    rows: list[str] = []
    for line in body:
        if not line.strip():
            stats["blank"] += 1
            continue
        if line.lstrip().startswith("#"):
            stats["comments"] += 1
            continue
        fields = line.split("\t")
        if len(fields) not in (2, 3):
            stats["invalid"] += 1
            continue
        text, code = fields[0].strip(), fields[1].strip()
        if not text or not code:
            stats["invalid"] += 1
            continue
        weight = fields[2].strip() if len(fields) == 3 else ""
        if weight == "":
            weight = str(FALLBACK_WEIGHT)
            stats["defaulted"] += 1
        elif not weight.isdigit():
            stats["invalid"] += 1
            continue
        rows.append(f"{text}\t{code}\t{weight}")
        stats["written"] += 1
    header = (
        f"# {pack_id}: 由 app/src/main/assets/shared/dicts/{pack_id}.dict.yaml 转换，不要手改\n"
        f"# 每行「词条<TAB>拼音<TAB>权重」，与 smart_imported.tsv 同格式；"
        f"生成脚本 scripts/packs-to-tsv.py\n"
    )
    return (header + "\n".join(rows) + ("\n" if rows else "")).encode("utf-8"), stats


def main(argv: list[str]) -> int:
    check_only = "--check" in argv
    names = [arg for arg in argv if not arg.startswith("-")] or list(DEFAULT_PACKS)
    OUTPUT_DIR.mkdir(parents=True, exist_ok=True)
    changed = 0
    for pack_id in names:
        data, stats = convert(pack_id)
        target = OUTPUT_DIR / f"{pack_id}.tsv"
        digest = hashlib.sha256(data).hexdigest()
        status = "ok   "
        if target.is_file() and target.read_bytes() == data:
            status = "same "
        else:
            changed += 1
            status = "write" if not check_only else "DRIFT"
            if not check_only:
                target.write_bytes(data)
        print(
            f"[{status}] {pack_id}: {stats['written']} 条 / {len(data)} B / {digest[:12]}… "
            f"(读 {stats['read']} 行，跳过注释 {stats['comments']}、空行 {stats['blank']}，"
            f"补默认权重 {stats['defaulted']}，无效 {stats['invalid']})"
        )
    if check_only and changed:
        print(f"DRIFT: {changed} 个词包需要重新生成", file=sys.stderr)
        return 1
    if check_only:
        print("OK: 词包与词典一致")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
