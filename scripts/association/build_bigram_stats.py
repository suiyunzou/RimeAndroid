#!/usr/bin/env python3
"""从 Tatoeba 中文句子统计词级 bigram，供搭配调研做「该搭配是否真的出现过」的旁证。

输入：fetch_corpus.py 下到缓存目录的两份文件；仅依赖标准库 + jieba（MIT）。
处理：繁转简（OpenCC 单字表）→ 去掉 {{...}} 占位符 → jieba 分词 → 统计相邻词对。
只保留汉字词（1–4 字），标点、数字、拉丁字母自然被过滤。

输出：
  --out-bigrams   context<TAB>next<TAB>count<TAB>pmi
  --out-unigrams  word<TAB>count

注意：Tatoeba 是双语句子库（约 8.9 万条中文句），规模远小于百科语料，
统计只用作旁证与权重参考，不做「共现即搭配」的推断。

用法：
    python scripts/association/build_bigram_stats.py
    python scripts/association/build_bigram_stats.py --cache-dir D:/tmp/assoc-cache \
        --out-bigrams D:/tmp/bigrams.tsv
"""

from __future__ import annotations

import argparse
import bz2
import math
import re
import sys
from collections import Counter
from pathlib import Path

import jieba

REPO_ROOT = Path(__file__).resolve().parents[2]
DEFAULT_CACHE = REPO_ROOT / "scratch" / "association-cache"
DEFAULT_OUT = REPO_ROOT / "scratch" / "association-cache" / "bigrams.tsv"

HAN = re.compile(r"[\u3400-\u4dbf\u4e00-\u9fff\uf900-\ufaff]")
HAN_ONLY = re.compile(r"^[\u3400-\u4dbf\u4e00-\u9fff\uf900-\ufaff]{1,4}$")
PLACEHOLDER = re.compile(r"\{\{[^}]*\}\}")
SENT_SPLIT = re.compile(r"[^\u3400-\u4dbf\u4e00-\u9fff\uf900-\ufaffA-Za-z]+")


def load_t2s(path: Path) -> dict[str, str]:
    table: dict[str, str] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        cols = line.split("\t")
        for i in range(0, len(cols) - 1, 2):
            src, dst = cols[i], cols[i + 1]
            if src and dst:
                for a, b in zip(src, dst):
                    table[a] = b
    return table


def to_simplified(text: str, table: dict[str, str]) -> str:
    return "".join(table.get(ch, ch) for ch in text)


def iter_sentences(bz2_path: Path):
    raw = bz2.decompress(bz2_path.read_bytes()).decode("utf-8")
    for line in raw.splitlines():
        cols = line.split("\t", 2)
        if len(cols) != 3:
            continue
        yield cols[2]


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--cache-dir", type=Path, default=DEFAULT_CACHE)
    ap.add_argument("--sentences", type=Path, default=None,
                    help="中文句子 bz2，默认 <cache-dir>/cmn_sentences.tsv.bz2")
    ap.add_argument("--t2s-table", type=Path, default=None,
                    help="OpenCC TSCharacters.txt，默认 <cache-dir>/TSCharacters.txt")
    ap.add_argument("--out-bigrams", type=Path, default=DEFAULT_OUT)
    ap.add_argument("--out-unigrams", type=Path, default=None)
    ap.add_argument("--min-count", type=int, default=2, help="写出时过滤小于该频次的词对")
    args = ap.parse_args()

    cache = args.cache_dir.expanduser().resolve()
    sentences = (args.sentences or cache / "cmn_sentences.tsv.bz2").resolve()
    t2s_path = (args.t2s_table or cache / "TSCharacters.txt").resolve()
    out_bigrams = args.out_bigrams.expanduser().resolve()
    out_unigrams = (args.out_unigrams or out_bigrams.with_name("unigrams.tsv")).resolve()

    for p in (sentences, t2s_path):
        if not p.exists():
            print(f"missing {p}; 先运行 scripts/association/fetch_corpus.py", file=sys.stderr)
            return 2

    jieba.setLogLevel(20)
    table = load_t2s(t2s_path)

    unigrams: Counter[str] = Counter()
    bigrams: Counter[tuple[str, str]] = Counter()
    n_docs = 0
    n_tokens = 0

    for raw in iter_sentences(sentences):
        n_docs += 1
        text = PLACEHOLDER.sub(" ", to_simplified(raw, table))
        for seg in SENT_SPLIT.split(text):
            if not seg or not HAN.search(seg):
                continue
            tokens = [t for t in jieba.cut(seg, HMM=True) if HAN_ONLY.match(t)]
            n_tokens += len(tokens)
            for tok in tokens:
                unigrams[tok] += 1
            for a, b in zip(tokens, tokens[1:]):
                bigrams[(a, b)] += 1

    rows = [(c, n, k) for (c, n), k in bigrams.items() if k >= args.min_count]
    rows.sort(key=lambda r: (-r[2], r[0], r[1]))

    with out_bigrams.open("w", encoding="utf-8", newline="\n") as f:
        f.write("context\tnext\tcount\tpmi\n")
        for ctx, nxt, count in rows:
            pmi = math.log2((count * n_tokens) / (unigrams[ctx] * unigrams[nxt]))
            f.write(f"{ctx}\t{nxt}\t{count}\t{pmi:.3f}\n")

    with out_unigrams.open("w", encoding="utf-8", newline="\n") as f:
        f.write("word\tcount\n")
        for w, c in sorted(unigrams.items(), key=lambda kv: (-kv[1], kv[0])):
            f.write(f"{w}\t{c}\n")

    print(f"sentences={n_docs} tokens={n_tokens} types={len(unigrams)} "
          f"bigram_types={len(bigrams)} kept(>= {args.min_count})={len(rows)}")
    print(f"bigrams  -> {out_bigrams}")
    print(f"unigrams -> {out_unigrams}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
