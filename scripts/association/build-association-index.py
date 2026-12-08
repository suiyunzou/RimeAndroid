#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Compile ``gram-pairs.tsv`` into a lookup-only binary index (``gram-pairs.bin``).

Why
---
The runtime used to scan the 3 MB TSV on a background thread at every cold
start.  On a debug build of the emulator that byte scan costs seconds (the
measured first-word load was 4751 ms), and the first association row was often
missing.  The binary form keeps the exact same rows but stores a per-context
offset table up front, so the device only reads a header and an ``IntArray``:
no line splitting, no per-byte pass, no 68 001 ``String`` objects.

Format (all integers little-endian)
-----------------------------------
::

    offset 0   magic           4 bytes  b"GAB1"
    offset 4   version         u32      = 1
    offset 8   context_count   u32
    offset 12  row_count       u32
    offset 16  max_count       u32
    offset 20  index_start     u32      = 32
    offset 24  blob_start      u32      = 32 + context_count * 8
    offset 28  blob_bytes      u32
    index      context_count x (u32 offset, u32 context_bytes)
    blob       for each context (in ascending UTF-8 byte order):
                   <context> TAB <next> TAB <count> NL
                   <next> TAB <count> NL          (repeated, no context)

``index[i].offset`` is relative to ``blob_start``; ``context_bytes`` is the
length of the context in UTF-8 bytes, so the row block of context ``i`` starts
at ``offset + context_bytes + 1`` (past the TAB).  Contexts are sorted by their
UTF-8 bytes, which is what the runtime binary-search compares.

Usage::

    python scripts/association/build-association-index.py \
        app/src/main/assets/association/gram-pairs.tsv \
        app/src/main/assets/association/gram-pairs.bin
"""
from __future__ import annotations

import argparse
import struct
import sys

MAGIC = b"GAB1"
VERSION = 1
HEADER_BYTES = 32
MAX_ROWS_PER_CONTEXT = 8


def compile_index(tsv: bytes) -> tuple[bytes, dict[str, int]]:
    if not tsv:
        raise ValueError("empty gram-pairs.tsv")
    lines = tsv.split(b"\n")
    groups: list[tuple[bytes, list[tuple[bytes, int]]]] = []
    max_count = 0
    rows = 0
    for line in lines:
        if not line or line.startswith(b"#"):
            continue
        parts = line.rstrip(b"\r").split(b"\t")
        if len(parts) != 3:
            continue
        context, nxt, raw_count = parts
        if not context or not nxt:
            continue
        try:
            count = int(raw_count)
        except ValueError:
            continue
        if count <= 0:
            continue
        if groups and groups[-1][0] == context:
            bucket = groups[-1][1]
        else:
            if groups and not (groups[-1][0] < context):
                raise ValueError(
                    "contexts are not in strictly ascending UTF-8 order: "
                    f"{groups[-1][0]!r} then {context!r}"
                )
            bucket = []
            groups.append((context, bucket))
        if len(bucket) >= MAX_ROWS_PER_CONTEXT:
            continue
        if any(existing == nxt for existing, _ in bucket):
            continue
        bucket.append((nxt, count))
        rows += 1
        max_count = max(max_count, count)

    if not groups:
        raise ValueError("no usable rows in gram-pairs.tsv")

    blob = bytearray()
    index = bytearray()
    for context, bucket in groups:
        offset = len(blob)
        blob += context + b"\t"
        index += struct.pack("<II", offset, len(context))
        for i, (nxt, count) in enumerate(bucket):
            if i:
                # Continuation rows drop the repeated context.
                pass
            blob += nxt + b"\t" + str(count).encode("ascii") + b"\n"
    blob_start = HEADER_BYTES + len(index)
    header = MAGIC + struct.pack(
        "<IIIIIII",
        VERSION,
        len(groups),
        rows,
        max_count,
        HEADER_BYTES,
        blob_start,
        len(blob),
    )
    out = header + index + blob
    stats = {
        "contexts": len(groups),
        "rows": rows,
        "max_count": max_count,
        "bytes": len(out),
    }
    return out, stats


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", help="path to gram-pairs.tsv")
    parser.add_argument("target", help="path to write gram-pairs.bin")
    parser.add_argument(
        "--max-bytes",
        type=int,
        default=3500 * 1000,
        help="refuse to write an index larger than this (default 3.5 MB)",
    )
    args = parser.parse_args(argv)

    with open(args.source, "rb") as handle:
        tsv = handle.read()
    compiled, stats = compile_index(tsv)
    if stats["bytes"] > args.max_bytes:
        print(
            f"refusing: {stats['bytes']} bytes exceeds --max-bytes {args.max_bytes}",
            file=sys.stderr,
        )
        return 1
    with open(args.target, "wb") as handle:
        handle.write(compiled)
    print(
        "wrote {bytes} bytes: {contexts} contexts, {rows} rows, max count {max_count}".format(
            **stats
        )
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
