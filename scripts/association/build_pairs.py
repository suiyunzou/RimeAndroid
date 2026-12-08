#!/usr/bin/env python3
"""把人工整理的搭配种子表编译成随包资产，并做格式与质量门禁。

种子表（scripts/association/seed-pairs.tsv）只写三列：
    context <TAB> next <TAB> weight
其中 weight 是编辑判断的常用度分（1–100）。编译器负责：

1. 校验字形/长度（context、next 均 1–4 个汉字，next ≠ context）；
2. 去重（同一 context+next 只留一行）；
3. 每个 context 最多 8 个 next，按 weight 降序写出；
4. 对照 Tatoeba bigram 统计，给每行打来源代号：
   - tatoeba  该词对在 Tatoeba 中文语料中确实相邻出现过；
   - curated  编辑撰写、该小语料未观察到（不代表搭配不成立）；
5. 输出 assets 表：context<TAB>next<TAB>weight<TAB>source（UTF-8、LF）。

--check 模式不生成文件，只复检已有资产表（表头、列数、编码换行、排序、上限）。

用法：
    python scripts/association/build_pairs.py            # 生成资产
    python scripts/association/build_pairs.py --check     # 复检资产
"""

from __future__ import annotations

import argparse
import re
import sys
from collections import Counter, defaultdict
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
DEFAULT_SEED = REPO_ROOT / "scripts" / "association" / "seed-pairs.tsv"
DEFAULT_ASSET = REPO_ROOT / "app" / "src" / "main" / "assets" / "association" / "curated-pairs.tsv"
DEFAULT_STATS = REPO_ROOT / "scratch" / "association-cache" / "bigrams.tsv"
HEADER = ["context", "next", "weight", "source"]
MAX_NEXT_PER_CONTEXT = 8
SOURCES = {"tatoeba", "curated"}
HAN_WORD = re.compile(r"^[\u3400-\u4dbf\u4e00-\u9fff\uf900-\ufaff]{1,4}$")


def fail(msg: str) -> None:
    print(f"ERROR: {msg}", file=sys.stderr)
    raise SystemExit(1)


def read_seed(path: Path) -> list[tuple[str, str, int]]:
    if not path.exists():
        fail(f"seed 不存在: {path}")
    rows: list[tuple[str, str, int]] = []
    for lineno, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        if not line.strip() or line.startswith("#"):
            continue
        cols = line.split("\t")
        if len(cols) != 3:
            fail(f"{path.name}:{lineno} 需要 3 列（context/next/weight），实际 {len(cols)} 列")
        ctx, nxt, w = cols
        if not HAN_WORD.match(ctx):
            fail(f"{path.name}:{lineno} context 必须是 1–4 个汉字: {ctx!r}")
        if not HAN_WORD.match(nxt):
            fail(f"{path.name}:{lineno} next 必须是 1–4 个汉字: {nxt!r}")
        if ctx == nxt:
            fail(f"{path.name}:{lineno} next 不能等于 context: {ctx}")
        try:
            weight = int(w)
        except ValueError:
            fail(f"{path.name}:{lineno} weight 不是整数: {w!r}")
        if not 1 <= weight <= 100:
            fail(f"{path.name}:{lineno} weight 越界（1–100）: {weight}")
        if len(nxt) == 1 and weight > 20:
            fail(f"{path.name}:{lineno} 单字 next 仅允许 weight <= 20: {ctx}->{nxt} ({weight})")
        rows.append((ctx, nxt, weight))
    return rows


def load_stats(path: Path) -> set[tuple[str, str]]:
    pairs: set[tuple[str, str]] = set()
    if not path.exists():
        print(f"WARN: 缺少统计文件 {path}，全部行标为 curated", file=sys.stderr)
        return pairs
    for line in path.read_text(encoding="utf-8").splitlines()[1:]:
        cols = line.split("\t")
        if len(cols) >= 2:
            pairs.add((cols[0], cols[1]))
    return pairs


def compile_asset(rows: list[tuple[str, str, int]], stats: set[tuple[str, str]]) -> list[tuple[str, str, int, str]]:
    seen: dict[tuple[str, str], int] = {}
    for ctx, nxt, weight in rows:
        key = (ctx, nxt)
        if key in seen:
            if seen[key] != weight:
                fail(f"重复行权重不一致: {ctx}->{nxt} ({seen[key]} vs {weight})")
            continue
        seen[key] = weight

    grouped: dict[str, list[tuple[str, int]]] = defaultdict(list)
    for (ctx, nxt), weight in seen.items():
        grouped[ctx].append((nxt, weight))
    over = {c: len(v) for c, v in grouped.items() if len(v) > MAX_NEXT_PER_CONTEXT}
    if over:
        fail(f"以下 context 超过 {MAX_NEXT_PER_CONTEXT} 个 next: {over}")

    out: list[tuple[str, str, int, str]] = []
    for ctx in sorted(grouped):
        for nxt, weight in sorted(grouped[ctx], key=lambda x: (-x[1], x[0])):
            source = "tatoeba" if (ctx, nxt) in stats else "curated"
            out.append((ctx, nxt, weight, source))
    return out


def write_asset(rows: list[tuple[str, str, int, str]], path: Path) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8", newline="\n") as f:
        f.write("\t".join(HEADER) + "\n")
        for ctx, nxt, weight, source in rows:
            f.write(f"{ctx}\t{nxt}\t{weight}\t{source}\n")


def summarize(rows: list[tuple[str, str, int, str]], path: Path) -> None:
    contexts = Counter(r[0] for r in rows)
    weights = [r[2] for r in rows]
    tatoeba = sum(1 for r in rows if r[3] == "tatoeba")
    print(f"file       {path}")
    print(f"rows       {len(rows)}")
    print(f"contexts   {len(contexts)}  (avg {len(rows) / max(1, len(contexts)):.2f} next/context)")
    print(f"  ctx len  " + " ".join(f"{k}字={sum(1 for c in contexts if len(c) == k)}" for k in (1, 2, 3, 4)))
    print(f"weight     min={min(weights)} max={max(weights)} mean={sum(weights) / len(weights):.1f}")
    print(f"source     tatoeba={tatoeba} ({tatoeba * 100 / len(rows):.1f}%) curated={len(rows) - tatoeba}")
    raw = path.read_bytes()
    print(f"bytes      {len(raw)}")
    try:
        import gzip
        print(f"gzip       {len(gzip.compress(raw, 9, mtime=0))}")
    except Exception:  # pragma: no cover - gzip 恒可用
        pass


def check_asset(path: Path) -> int:
    if not path.exists():
        fail(f"资产不存在: {path}")
    raw = path.read_bytes()
    if raw.startswith(b"\xef\xbb\xbf"):
        fail("资产带 UTF-8 BOM")
    if b"\r" in raw:
        fail("资产包含 CR（要求 LF）")
    text = raw.decode("utf-8")
    lines = text.split("\n")
    if lines and lines[-1] == "":
        lines.pop()
    if not lines or lines[0].split("\t") != HEADER:
        fail(f"表头必须是 {HEADER}")
    per_ctx: Counter[str] = Counter()
    seen: set[tuple[str, str]] = set()
    last_ctx, last_weight = "", 1000
    for lineno, line in enumerate(lines[1:], 2):
        cols = line.split("\t")
        if len(cols) != 4:
            fail(f"第 {lineno} 行列数为 {len(cols)}，应为 4")
        ctx, nxt, w, source = cols
        if not HAN_WORD.match(ctx) or not HAN_WORD.match(nxt):
            fail(f"第 {lineno} 行含非 1–4 汉字字段: {ctx!r} / {nxt!r}")
        if ctx == nxt:
            fail(f"第 {lineno} 行 next 等于 context: {ctx}")
        if not w.isdigit() or not 1 <= int(w) <= 100:
            fail(f"第 {lineno} 行 weight 非法: {w!r}")
        if len(nxt) == 1 and int(w) > 20:
            fail(f"第 {lineno} 行单字 next weight > 20")
        if source not in SOURCES:
            fail(f"第 {lineno} 行 source 非法: {source!r}")
        if (ctx, nxt) in seen:
            fail(f"第 {lineno} 行重复 context+next: {ctx}->{nxt}")
        seen.add((ctx, nxt))
        if ctx != last_ctx:
            last_ctx, last_weight = ctx, 1000
        elif int(w) > last_weight:
            fail(f"第 {lineno} 行未按 weight 降序: {ctx}->{nxt}")
        last_weight = int(w)
        per_ctx[ctx] += 1
        if per_ctx[ctx] > MAX_NEXT_PER_CONTEXT:
            fail(f"context {ctx} 超过 {MAX_NEXT_PER_CONTEXT} 个 next")
    if not 1500 <= len(lines) - 1 <= 4000:
        print(f"WARN: 行数 {len(lines) - 1} 不在目标区间 1500–4000", file=sys.stderr)
    rows = [tuple(l.split("\t")) for l in lines[1:]]
    summarize([(r[0], r[1], int(r[2]), r[3]) for r in rows], path)
    print("check OK")
    return 0


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--seed", type=Path, default=DEFAULT_SEED)
    ap.add_argument("--stats", type=Path, default=DEFAULT_STATS)
    ap.add_argument("--asset", type=Path, default=DEFAULT_ASSET)
    ap.add_argument("--check", action="store_true", help="只复检已有资产")
    args = ap.parse_args()

    if args.check:
        return check_asset(args.asset.expanduser().resolve())

    seed = args.seed.expanduser().resolve()
    asset = args.asset.expanduser().resolve()
    rows = read_seed(seed)
    stats = load_stats(args.stats.expanduser().resolve())
    compiled = compile_asset(rows, stats)
    write_asset(compiled, asset)
    summarize(compiled, asset)
    return 0


if __name__ == "__main__":
    sys.exit(main())
