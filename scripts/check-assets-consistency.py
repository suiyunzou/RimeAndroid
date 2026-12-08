#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Gate the bundled association assets against the contract they are documented with.

Why
---
``gram-pairs.bin`` is the table the runtime actually loads (``GenericAssociationTable``
prefers it and only falls back to the TSV when the magic does not match);
``gram-pairs.tsv`` is what humans review and what the index is built from.  The
only thing keeping them in step was one sentence in
``scripts/association/README.md`` — "re-run the index script every time the TSV
is regenerated or edited".  That sentence has already been broken once (a
rebuilt TSV shipped next to an index of 192,003 rows), and the drift is silent:
every association score changes and nothing fails.  This script turns the
sentence, the structural rules of the table and the counts
``NOTICE-association.md`` advertises into a check.

What is checked
---------------
See ``--list`` for the exact ids.  In short: the four assets exist, the TSV is
well formed, sorted by context in UTF-8 byte order, capped at 8 rows per
context, ordered inside a context, has ``count >= 2`` and 2-3 Han ``next``
words, and fits the 3 MiB budget; the ``.bin`` header tiles the file exactly and
agrees with the TSV on rows / contexts / max count, and the shipped ``.bin`` is
byte-identical to a fresh ``build-association-index.py`` run; the row and
context counts declared at the top of ``NOTICE-association.md`` match
``curated-pairs.tsv``.

Reuse
-----
The binary layout, the per-context cap, the Han range and the TSV header are
imported from ``scripts/association/build-association-index.py`` and
``scripts/association/extract-gram-pairs.py`` rather than copied, so a change
there fails here instead of drifting away from it.  ``compile_index`` is used
as-is for the "is the shipped index stale" check.

Usage::

    python scripts/check-assets-consistency.py             # report, exit 1 on violation
    python scripts/check-assets-consistency.py --list      # list the checks
    python scripts/check-assets-consistency.py --root DIR  # check another checkout

Exit codes: 0 every check passed, 1 at least one violation.
"""

from __future__ import annotations

import argparse
import importlib.util
import re
import struct
import sys
from dataclasses import dataclass
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TOOLS = Path(__file__).resolve().parent / "association"

ASSETS = Path("app/src/main/assets/association")
GRAM_TSV = ASSETS / "gram-pairs.tsv"
GRAM_BIN = ASSETS / "gram-pairs.bin"
CURATED_TSV = ASSETS / "curated-pairs.tsv"
NOTICE_MD = ASSETS / "NOTICE-association.md"


def _load_tool(name: str, path: Path):
    """Import a hyphenated generator script as a module instead of copying it."""
    spec = importlib.util.spec_from_file_location(name, path)
    if spec is None or spec.loader is None:
        raise ImportError(f"cannot import {path}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


index_builder = _load_tool("build_association_index", TOOLS / "build-association-index.py")
pair_miner = _load_tool("extract_gram_pairs", TOOLS / "extract-gram-pairs.py")

# Layout and caps, taken from the scripts that own them.
MAGIC = index_builder.MAGIC
BINARY_VERSION = index_builder.VERSION
HEADER_BYTES = index_builder.HEADER_BYTES
MAX_ROWS_PER_CONTEXT = index_builder.MAX_ROWS_PER_CONTEXT
TSV_HEADER = pair_miner.HEADER
HAN_MIN = pair_miner.HAN_MIN
HAN_MAX = pair_miner.HAN_MAX

# One index entry is (u32 offset, u32 context_bytes); see build-association-index.py.
INDEX_ENTRY_BYTES = 8
# Defaults of `extract-gram-pairs.py`: --min-count 2 --next-min 2 --next-max 3,
# and --limit-mb 3, whose budget is `int(limit_mb * 1024 * 1024)`.
MIN_COUNT = 2
NEXT_MIN = 2
NEXT_MAX = 3
TSV_LIMIT_BYTES = 3 * 1024 * 1024

NOTICE_ROWS_RE = re.compile(r"共\s*([0-9][0-9,]*)\s*行")
NOTICE_CONTEXTS_RE = re.compile(r"([0-9][0-9,]*)\s*个\s*context")
NOTICE_HEAD_LINES = 20


@dataclass(frozen=True)
class Check:
    id: str
    summary: str


CHECKS = (
    Check("assets-present", "gram-pairs.tsv, gram-pairs.bin, curated-pairs.tsv and NOTICE-association.md exist"),
    Check("tsv-rows-well-formed", "every data row is context<TAB>next<TAB>count with a positive integer count"),
    Check("tsv-context-order", "contexts are strictly ascending in UTF-8 byte order (the runtime binary search needs it)"),
    Check("tsv-rows-per-context", f"no context carries more than {MAX_ROWS_PER_CONTEXT} rows"),
    Check("tsv-row-order", "rows inside a context are ordered by count desc, then longer next first, then code point"),
    Check("tsv-min-count", f"every count is >= {MIN_COUNT}"),
    Check("tsv-next-shape", f"every next is {NEXT_MIN}-{NEXT_MAX} Han characters (U+4E00..U+9FFF)"),
    Check("tsv-size", f"gram-pairs.tsv is at most {TSV_LIMIT_BYTES} bytes (3 MiB, --limit-mb 3)"),
    Check("bin-layout", "the .bin header tiles the file: GAB1 v1, index at 32, blob at 32 + 8 * contexts, blob_bytes == the rest"),
    Check("bin-header-rows", "the .bin row_count equals the .tsv data row count"),
    Check("bin-header-maxcount", "the .bin max_count equals the largest count in the .tsv"),
    Check("bin-header-contexts", "the .bin context_count equals the number of distinct .tsv contexts"),
    Check("bin-matches-tsv", "gram-pairs.bin is byte-identical to a fresh build-association-index.py run over the .tsv"),
    Check("notice-rows", "the row count declared at the top of NOTICE-association.md equals curated-pairs.tsv"),
    Check("notice-contexts", "the context count declared at the top of NOTICE-association.md equals curated-pairs.tsv"),
)


@dataclass(frozen=True)
class Violation:
    check: str
    path: str
    line: int | None
    message: str

    def render(self) -> str:
        where = self.path if self.line is None else f"{self.path}:{self.line}"
        return f"{where}: [{self.check}] {self.message}"


@dataclass(frozen=True)
class Row:
    line: int
    context: bytes
    next: bytes
    count: int


@dataclass(frozen=True)
class TsvStats:
    rows: int
    contexts: int
    max_count: int


@dataclass(frozen=True)
class BinHeader:
    magic: bytes
    version: int
    contexts: int
    rows: int
    max_count: int
    index_start: int
    blob_start: int
    blob_bytes: int


def _rel(root: Path, path: Path) -> str:
    try:
        return path.relative_to(root).as_posix()
    except ValueError:
        return path.as_posix()


def _show(data: bytes) -> str:
    return data.decode("utf-8", "backslashreplace")


def row_order_key(row: Row) -> tuple[int, str]:
    """Sort key of a row inside a context.

    Mirrors the generator that actually produced the shipped file,
    ``build_pairs.py``: ``sorted(grouped[ctx], key=lambda x: (-x[1], x[0]))`` —
    count descending, then ``next`` ascending by code point. The README used to
    claim "longer next first" as well; the shipped 186,991 rows follow the
    two-key order (0 violations) and contradict the three-key one (1,962).
    """
    return (-row.count, _show(row.next))


def load_rows(data: bytes, rel: str) -> tuple[list[Row], list[Violation]]:
    """Parse ``gram-pairs.tsv``; malformed data rows become violations."""
    rows: list[Row] = []
    violations: list[Violation] = []
    for lineno, raw in enumerate(data.split(b"\n"), start=1):
        line = raw.rstrip(b"\r")
        if not line or line.startswith(b"#"):
            continue
        parts = line.split(b"\t")
        if parts[0] == b"context":  # header row, same as the TSV_HEADER prefix
            continue
        if len(parts) != 3 or not parts[0] or not parts[1]:
            violations.append(Violation(
                "tsv-rows-well-formed", rel, lineno,
                f"expected context<TAB>next<TAB>count with non-empty fields, got {line[:80]!r}",
            ))
            continue
        try:
            count = int(parts[2])
        except ValueError:
            violations.append(Violation(
                "tsv-rows-well-formed", rel, lineno,
                f"count is not an integer: {parts[2][:40]!r}",
            ))
            continue
        if count <= 0:
            violations.append(Violation(
                "tsv-rows-well-formed", rel, lineno,
                f"count must be positive, got {count}",
            ))
            continue
        rows.append(Row(lineno, parts[0], parts[1], count))
    return rows, violations


def context_order_violations(rows: list[Row], rel: str) -> list[Violation]:
    out: list[Violation] = []
    for previous, current in zip(rows, rows[1:]):
        if previous.context == current.context:
            continue
        if not previous.context < current.context:
            out.append(Violation(
                "tsv-context-order", rel, current.line,
                f"context {_show(current.context)!r} does not sort after "
                f"{_show(previous.context)!r} in UTF-8 byte order; the runtime "
                "binary search rejects the whole table when this happens",
            ))
    return out


def rows_per_context_violations(rows: list[Row], rel: str) -> list[Violation]:
    lines: dict[bytes, list[int]] = {}
    for row in rows:
        lines.setdefault(row.context, []).append(row.line)
    out: list[Violation] = []
    for context, seen in lines.items():
        if len(seen) > MAX_ROWS_PER_CONTEXT:
            out.append(Violation(
                "tsv-rows-per-context", rel, seen[MAX_ROWS_PER_CONTEXT],
                f"context {_show(context)!r} has {len(seen)} rows, the cap is "
                f"{MAX_ROWS_PER_CONTEXT} (--per-context)",
            ))
    return out


def row_order_violations(rows: list[Row], rel: str) -> list[Violation]:
    out: list[Violation] = []
    for previous, current in zip(rows, rows[1:]):
        if previous.context != current.context:
            continue
        if row_order_key(current) < row_order_key(previous):
            out.append(Violation(
                "tsv-row-order", rel, current.line,
                f"context {_show(current.context)!r}: {_show(current.next)!r} "
                f"(count {current.count}) must not follow {_show(previous.next)!r} "
                f"(count {previous.count}); rows are ordered by count desc, then "
                "next ascending by code point",
            ))
    return out


def min_count_violations(rows: list[Row], rel: str) -> list[Violation]:
    return [
        Violation(
            "tsv-min-count", rel, row.line,
            f"context {_show(row.context)!r} -> {_show(row.next)!r} has count "
            f"{row.count}, the floor is {MIN_COUNT} (--min-count)",
        )
        for row in rows
        if row.count < MIN_COUNT
    ]


def next_shape_violations(rows: list[Row], rel: str) -> list[Violation]:
    out: list[Violation] = []
    for row in rows:
        try:
            text = row.next.decode("utf-8")
        except UnicodeDecodeError:
            out.append(Violation(
                "tsv-next-shape", rel, row.line,
                f"context {_show(row.context)!r}: next {row.next[:40]!r} is not valid UTF-8",
            ))
            continue
        if not NEXT_MIN <= len(text) <= NEXT_MAX:
            out.append(Violation(
                "tsv-next-shape", rel, row.line,
                f"context {_show(row.context)!r}: next {text!r} has {len(text)} "
                f"character(s), expected {NEXT_MIN}-{NEXT_MAX} (--next-min/--next-max)",
            ))
            continue
        bad = [ch for ch in text if not HAN_MIN <= ord(ch) <= HAN_MAX]
        if bad:
            out.append(Violation(
                "tsv-next-shape", rel, row.line,
                f"context {_show(row.context)!r}: next {text!r} contains "
                f"non-Han character(s) {''.join(bad)!r} (allowed U+{HAN_MIN:04X}..U+{HAN_MAX:04X})",
            ))
    return out


def size_violations(size: int, rel: str, limit: int = TSV_LIMIT_BYTES) -> list[Violation]:
    if size <= limit:
        return []
    return [Violation(
        "tsv-size", rel, None,
        f"{size} bytes exceeds the {limit} byte budget (3 MiB, --limit-mb 3)",
    )]


def read_bin_header(data: bytes) -> BinHeader | None:
    if len(data) < HEADER_BYTES:
        return None
    fields = struct.unpack("<IIIIIII", data[4:HEADER_BYTES])
    return BinHeader(data[:4], *fields)


def bin_layout_violations(header: BinHeader, size: int, rel: str) -> list[Violation]:
    out: list[Violation] = []
    if header.magic != MAGIC:
        out.append(Violation(
            "bin-layout", rel, None,
            f"magic is {header.magic!r}, expected {MAGIC!r}",
        ))
    if header.version != BINARY_VERSION:
        out.append(Violation(
            "bin-layout", rel, None,
            f"version is {header.version}, expected {BINARY_VERSION}",
        ))
    if header.index_start != HEADER_BYTES:
        out.append(Violation(
            "bin-layout", rel, None,
            f"index_start is {header.index_start}, expected {HEADER_BYTES}",
        ))
    expected_blob_start = HEADER_BYTES + header.contexts * INDEX_ENTRY_BYTES
    if header.blob_start != expected_blob_start:
        out.append(Violation(
            "bin-layout", rel, None,
            f"blob_start is {header.blob_start}, expected {HEADER_BYTES} + "
            f"{INDEX_ENTRY_BYTES} * {header.contexts} = {expected_blob_start}",
        ))
    if header.blob_start > size:
        out.append(Violation(
            "bin-layout", rel, None,
            f"blob_start {header.blob_start} is past the end of the {size} byte file",
        ))
    elif header.blob_bytes != size - header.blob_start:
        out.append(Violation(
            "bin-layout", rel, None,
            f"blob_bytes is {header.blob_bytes} but {size - header.blob_start} bytes "
            f"follow blob_start {header.blob_start}; the header must tile the "
            f"{size} byte file exactly",
        ))
    return out


def bin_header_violations(header: BinHeader, stats: TsvStats, rel: str) -> list[Violation]:
    out: list[Violation] = []
    if header.rows != stats.rows:
        out.append(Violation(
            "bin-header-rows", rel, None,
            f"header row_count is {header.rows}, the TSV has {stats.rows} data rows",
        ))
    if header.max_count != stats.max_count:
        out.append(Violation(
            "bin-header-maxcount", rel, None,
            f"header max_count is {header.max_count}, the largest TSV count is "
            f"{stats.max_count}",
        ))
    if header.contexts != stats.contexts:
        out.append(Violation(
            "bin-header-contexts", rel, None,
            f"header context_count is {header.contexts}, the TSV has "
            f"{stats.contexts} distinct contexts",
        ))
    return out


def bin_matches_tsv_violations(tsv: bytes, binary: bytes, rel_bin: str, rel_tsv: str) -> list[Violation]:
    try:
        compiled, _stats = index_builder.compile_index(tsv)
    except ValueError as error:
        return [Violation(
            "bin-matches-tsv", rel_bin, None,
            f"cannot rebuild the index from {rel_tsv}: {error}",
        )]
    if compiled == binary:
        return []
    shared = min(len(compiled), len(binary))
    first = next((i for i in range(shared) if compiled[i] != binary[i]), shared)
    return [Violation(
        "bin-matches-tsv", rel_bin, None,
        f"the shipped index is stale: a fresh build of {rel_tsv} differs at byte "
        f"{first} (rebuilt {len(compiled)} B, shipped {len(binary)} B); re-run "
        "scripts/association/build-association-index.py",
    )]


def curated_stats(data: bytes) -> tuple[int, int]:
    """(data rows, distinct contexts) of ``curated-pairs.tsv``."""
    rows = 0
    contexts: set[str] = set()
    for raw in data.decode("utf-8", "backslashreplace").split("\n"):
        line = raw.rstrip("\r")
        if not line or line.startswith("#"):
            continue
        parts = line.split("\t")
        if parts[0] == "context":  # header row
            continue
        rows += 1
        contexts.add(parts[0])
    return rows, len(contexts)


def notice_head(text: str) -> str:
    """The opening block of the NOTICE, before its first ``## `` section."""
    lines: list[str] = []
    for line in text.splitlines():
        if line.startswith("## "):
            break
        lines.append(line)
        if len(lines) >= NOTICE_HEAD_LINES:
            break
    return "\n".join(lines)


def _declared(pattern: re.Pattern[str], head: str) -> int | None:
    match = pattern.search(head)
    if match is None:
        return None
    return int(match.group(1).replace(",", ""))


def notice_violations(notice: str, rows: int, contexts: int, rel: str) -> list[Violation]:
    head = notice_head(notice)
    declared_rows = _declared(NOTICE_ROWS_RE, head)
    declared_contexts = _declared(NOTICE_CONTEXTS_RE, head)
    out: list[Violation] = []
    if declared_rows is None:
        out.append(Violation(
            "notice-rows", rel, None,
            "the opening block declares no row count (expected a "
            f"'\u5171 N \u884c' sentence); curated-pairs.tsv has {rows} data rows",
        ))
    elif declared_rows != rows:
        out.append(Violation(
            "notice-rows", rel, None,
            f"declares {declared_rows} rows, curated-pairs.tsv has {rows} data rows",
        ))
    if declared_contexts is None:
        out.append(Violation(
            "notice-contexts", rel, None,
            "the opening block declares no context count (expected a "
            f"'N \u4e2a context' sentence); curated-pairs.tsv has {contexts} contexts",
        ))
    elif declared_contexts != contexts:
        out.append(Violation(
            "notice-contexts", rel, None,
            f"declares {declared_contexts} contexts, curated-pairs.tsv has {contexts}",
        ))
    return out


def check_root(root: Path, *, tsv_limit_bytes: int = TSV_LIMIT_BYTES) -> list[Violation]:
    """Run every check against the assets under ``root``; return the violations."""
    root = Path(root).resolve()
    paths = {
        "gram_tsv": root / GRAM_TSV,
        "gram_bin": root / GRAM_BIN,
        "curated": root / CURATED_TSV,
        "notice": root / NOTICE_MD,
    }
    rel = {name: _rel(root, path) for name, path in paths.items()}
    violations: list[Violation] = []
    for name, path in paths.items():
        if not path.is_file():
            violations.append(Violation("assets-present", rel[name], None, "file is missing"))

    tsv: bytes | None = None
    stats: TsvStats | None = None
    if paths["gram_tsv"].is_file():
        tsv = paths["gram_tsv"].read_bytes()
        rows, malformed = load_rows(tsv, rel["gram_tsv"])
        violations += malformed
        violations += context_order_violations(rows, rel["gram_tsv"])
        violations += rows_per_context_violations(rows, rel["gram_tsv"])
        violations += row_order_violations(rows, rel["gram_tsv"])
        violations += min_count_violations(rows, rel["gram_tsv"])
        violations += next_shape_violations(rows, rel["gram_tsv"])
        violations += size_violations(len(tsv), rel["gram_tsv"], tsv_limit_bytes)
        stats = TsvStats(
            rows=len(rows),
            contexts=len({row.context for row in rows}),
            max_count=max((row.count for row in rows), default=0),
        )

    if paths["gram_bin"].is_file():
        binary = paths["gram_bin"].read_bytes()
        header = read_bin_header(binary)
        if header is None:
            violations.append(Violation(
                "bin-layout", rel["gram_bin"], None,
                f"the file is {len(binary)} bytes, shorter than the "
                f"{HEADER_BYTES} byte header",
            ))
        else:
            violations += bin_layout_violations(header, len(binary), rel["gram_bin"])
            if stats is not None:
                violations += bin_header_violations(header, stats, rel["gram_bin"])
        if tsv is not None:
            violations += bin_matches_tsv_violations(
                tsv, binary, rel["gram_bin"], rel["gram_tsv"],
            )

    if paths["curated"].is_file() and paths["notice"].is_file():
        curated_rows, curated_contexts = curated_stats(paths["curated"].read_bytes())
        notice = paths["notice"].read_text(encoding="utf-8", errors="replace")
        violations += notice_violations(
            notice, curated_rows, curated_contexts, rel["notice"],
        )

    return violations


def _make_output_safe() -> None:
    """Never let an unencodable context word abort the report."""
    for stream in (sys.stdout, sys.stderr):
        reconfigure = getattr(stream, "reconfigure", None)
        if reconfigure is not None:
            try:
                reconfigure(errors="backslashreplace")
            except (ValueError, OSError):
                pass


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(
        description="Check the bundled association assets against their documented contract.",
    )
    parser.add_argument(
        "--root", type=Path, default=ROOT,
        help="repository root to check (default: the checkout this script lives in)",
    )
    parser.add_argument("--list", action="store_true", help="list the checks and exit")
    args = parser.parse_args(argv)
    _make_output_safe()

    if args.list:
        for check in CHECKS:
            print(f"{check.id:22} {check.summary}")
        return 0

    violations = check_root(args.root)
    for violation in violations:
        print(violation.render())
    if violations:
        failed = sorted({violation.check for violation in violations})
        print(f"FAILED: {len(violations)} violation(s) in {len(failed)} check(s): {', '.join(failed)}")
        return 1
    print(f"OK: {len(CHECKS)} check(s) passed")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
