#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Build the compact cased-English index shipped as ``assets/english/word-index.txt``.

Why
---
Chinese-mode English candidates only need the entries that carry **dictionary
casing** (``ChatGPT`` / ``GitHub`` / ``iPhone`` / ``MacBook``): all-lowercase
words are indistinguishable from Pinyin and stay in the English schema.  The
runtime used to parse the whole 1.5 MB ``en.dict.yaml`` for that, which cost
3.8 s on a debug emulator build and delayed the first English row.

This script keeps only the cased rows and writes them sorted by lower-case key,
so the device just splits ``text<TAB>key<TAB>weight`` lines and binary-searches
a sorted key array.  The dictionary stays the single source of truth; the index
is regenerated from it and a JVM test compares both.

Format
------
::

    # comments (no TAB, skipped by the runtime parser)
    <text> TAB <cased key lowercased> TAB <weight> NL
    ... ascending by key, then weight descending, then text

Usage::

    python scripts/build_english_word_index.py            # rewrite the asset
    python scripts/build_english_word_index.py --check    # fail if stale
"""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DICT = ROOT / "app/src/main/assets/shared/dicts/en.dict.yaml"
OUTPUT = ROOT / "app/src/main/assets/english/word-index.txt"

MIN_KEY = 3
MAX_KEY = 32
MAX_TEXT = 48

HEADER = (
    "# 万象英文词表的大小写索引，由 scripts/build_english_word_index.py 从\n"
    "# app/src/main/assets/shared/dicts/en.dict.yaml 生成，按小写键升序。\n"
    "# 格式：文字<TAB>小写键<TAB>词频。只收带大小写信息（含空格或大写）的词条。\n"
)


def key_of_code(code: str) -> str | None:
    """编码 → 小写键；与 Kotlin 侧 ``EnglishWordIndex.keyOfCode`` 同一口径。"""
    out: list[str] = []
    for ch in code:
        if "a" <= ch <= "z":
            out.append(ch)
        elif "A" <= ch <= "Z":
            out.append(ch.lower())
        elif ch in " '-":
            continue
        else:
            return None
    key = "".join(out)
    if len(key) < MIN_KEY or len(key) > MAX_KEY:
        return None
    return key


def carries_case(text: str, key: str) -> bool:
    """与 Kotlin 侧 ``EnglishWordIndex.carriesCase`` 同一口径。"""
    if not text or text == key:
        return False
    if not (text[0].isalnum() and text[0].isascii()):
        return False
    if not any("A" <= ch <= "Z" for ch in text) and " " not in text:
        return False
    return len(text) <= MAX_TEXT


def build(dict_path: Path) -> list[tuple[str, str, int]]:
    rows: list[tuple[str, str, int]] = []
    for raw in dict_path.read_text(encoding="utf-8").splitlines():
        if not raw or raw.startswith("#") or "\t" not in raw:
            continue
        fields = raw.split("\t")
        if len(fields) < 2:
            continue
        text, code = fields[0], fields[1]
        key = key_of_code(code)
        if key is None or not carries_case(text, key):
            continue
        weight = 0
        if len(fields) > 2 and fields[2].strip().lstrip("-").isdigit():
            weight = int(fields[2].strip())
        rows.append((key, text, weight))
    rows.sort(key=lambda row: (row[0], -row[2], row[1]))
    return rows


def render(rows: list[tuple[str, str, int]]) -> str:
    body = "".join(f"{text}\t{key}\t{weight}\n" for key, text, weight in rows)
    return HEADER + body


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dict", type=Path, default=DICT, help="source dictionary")
    parser.add_argument("--output", type=Path, default=OUTPUT, help="generated index")
    parser.add_argument("--check", action="store_true", help="fail instead of writing when stale")
    args = parser.parse_args(argv)

    rows = build(args.dict)
    if not rows:
        print(f"no cased entries in {args.dict}", file=sys.stderr)
        return 1
    text = render(rows)
    if args.check:
        current = args.output.read_text(encoding="utf-8") if args.output.is_file() else ""
        if current != text:
            print(f"{args.output} is stale; run scripts/build_english_word_index.py", file=sys.stderr)
            return 1
        print(f"{args.output}: {len(rows)} entries, up to date")
        return 0
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(text, encoding="utf-8", newline="\n")
    print(f"{args.output}: {len(rows)} entries, {len(text.encode('utf-8'))} bytes")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
