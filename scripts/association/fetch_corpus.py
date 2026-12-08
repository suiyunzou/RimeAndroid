#!/usr/bin/env python3
"""下载搭配调研所需的两份公开数据，落到本地缓存目录。

来源与许可（均为可再分发的开放许可，详见 assets/association/NOTICE-association.md）：

1. Tatoeba 中文句子导出（CC BY 2.0 FR）
   https://downloads.tatoeba.org/exports/per_language/cmn/cmn_sentences.tsv.bz2
2. OpenCC 繁简单字映射表（Apache-2.0）
   https://raw.githubusercontent.com/BYVoid/OpenCC/master/data/dictionary/TSCharacters.txt

脚本只做下载与校验，不改写内容；缓存目录默认放在仓库的 scratch/association-cache/
（已被 .gitignore 忽略），可用 --cache-dir 指向任意目录。

用法：
    python scripts/association/fetch_corpus.py
    python scripts/association/fetch_corpus.py --cache-dir D:/tmp/assoc-cache
"""

from __future__ import annotations

import argparse
import hashlib
import sys
import urllib.request
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
DEFAULT_CACHE = REPO_ROOT / "scratch" / "association-cache"

SOURCES = {
    "cmn_sentences.tsv.bz2": (
        "https://downloads.tatoeba.org/exports/per_language/cmn/cmn_sentences.tsv.bz2",
        "Tatoeba cmn sentences (CC BY 2.0 FR)",
    ),
    "TSCharacters.txt": (
        "https://raw.githubusercontent.com/BYVoid/OpenCC/master/data/dictionary/TSCharacters.txt",
        "OpenCC TSCharacters table (Apache-2.0)",
    ),
}


def download(url: str, dest: Path, force: bool) -> None:
    if dest.exists() and not force:
        print(f"skip (exists): {dest.name}")
        return
    req = urllib.request.Request(url, headers={"User-Agent": "rimeandroid-assoc-research/1.0"})
    with urllib.request.urlopen(req, timeout=120) as resp:
        data = resp.read()
    dest.write_bytes(data)
    print(f"downloaded {dest.name}: {len(data)} bytes")


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--cache-dir", type=Path, default=DEFAULT_CACHE,
                    help="缓存目录（默认仓库下的 scratch/association-cache）")
    ap.add_argument("--force", action="store_true", help="已存在也重新下载")
    args = ap.parse_args()

    cache = args.cache_dir.expanduser().resolve()
    cache.mkdir(parents=True, exist_ok=True)

    for name, (url, label) in SOURCES.items():
        dest = cache / name
        print(f"[{label}]")
        download(url, dest, args.force)
        digest = hashlib.sha256(dest.read_bytes()).hexdigest()
        print(f"  sha256 {digest}")
        print(f"  url    {url}")

    print(f"\ncache: {cache}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
