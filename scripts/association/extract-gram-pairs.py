#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Mine ``context -> next word`` pairs out of a bundled Rime grammar model.

Input is a ``Rime::Grammar/1.0`` mapped file (``librime``'s ``.gram``): a
``MappedFile`` header followed by one ``darts`` double array. Keys are
continuous Han sequences (2-6 characters in the shipped model); the stored
value is the model score, which in ``wanxiang-top10m.gram`` saturates, so the
value carries no ranking information. What *is* usable is **coverage**: how many
distinct keys share the prefix ``context + next``.

The output is a compact TSV table shipped as ``assets/association/gram-pairs.tsv``
and read at runtime by ``GenericAssociationTable`` (see
``app/src/main/java/com/liyu/ime/smart/GenericAssociationTable.kt``).

``next`` must be a dictionary word *and* not a phrase cut (``is_fragment``):
the grammar keys are whole phrases, so a cut such as ``都不`` (from 什么都不) or
``样的`` (from 什么样的) is common even though both are dictionary entries. The
fragment rule is structural — it never looks at word frequency — and its
measurements live in ``scripts/association/analyze-next-quality.py``.

Usage (from the repository root)::

    python scripts/association/extract-gram-pairs.py \\
        --gram app/src/main/assets/local-models/wanxiang-top10m.gram \\
        --out  app/src/main/assets/association/gram-pairs.tsv

Pure standard library; no network access, no third-party packages.
"""

from __future__ import annotations

import argparse
import gc
import os
import struct
import sys
import tempfile
import time
from array import array

LEAF = 0x80000000

# Han code points accepted as key characters. The model's own encoding covers
# U+4000..U+A000 in exactly two bytes per character, so a 2-6 character key is
# 4-12 bytes; anything outside that range is skipped.
HAN_MIN = 0x4E00
HAN_MAX = 0x9FFF

TAB = 0x09
NL = 0x0A

HEADER = "context\tnext\tcount"

# --------------------------------------------------------------------------- #
# Fragment filter for the ``next`` column
# --------------------------------------------------------------------------- #
#
# The grammar is a phrase trie: every 2-6 character Han sequence is a key, so a
# (context, next) pair is often a *cut* through a longer phrase instead of a
# word boundary. ``next`` already has to be a dictionary word (``load_words``),
# but the phrase cuts still win for two shapes that are not standalone words:
#
# 1. a **clause tail** that starts with an adverb/particle: ``都不``、``也没``、
#    ``都能``、``是不`` — the cut divides ``什么都不`` after 什么;
# 2. an **attributive ``X的``**: ``样的``、``今天的`` — the cut divides
#    ``什么样的`` after 什么.
#
# The test is structural, deliberately not a frequency floor: the bundled
# dictionary *does* contain ``都不`` (weight 26,853) and ``样的`` (4,569), and
# both sit **above** excellent nexts such as ``三点`` (14,504) and ``联通``
# (4,534), so "exists in the dictionary" or "is frequent enough" cannot tell
# them apart. See ``scripts/association/analyze-next-quality.py`` for the
# measurements behind these lists.
#
# A clause tail is recognised by *both* leading characters belonging to the
# closed class below: ``都不`` yes, ``很好`` (很 + content 好) no. That keeps
# real words that merely start with a particle-ish character — ``地方``、
# ``觉得``、``过去``、``了解``、``着急``、``可以``、``没有`` — in the table.
FRAGMENT_LEAD = "的是都不也就很还才又再只并却且则而或及与被把让从于"

# Characters that may *follow* the leading one inside a clause tail. The modal
# and existential verbs are added here only: ``不会``/``都要`` are tails,
# ``门``/``好`` are not.
FRAGMENT_FOLLOW = FRAGMENT_LEAD + "会要可能没有在和"

# ``一`` opens numerals and measure phrases; only standalone words survive.
ONE_WORDS = frozenset((
    "一个", "一下", "一点", "一起", "一般", "一年", "一些", "一次", "一直", "一天",
    "一样", "一定", "一种", "一边", "一家", "一块", "一段", "一张", "一句", "一份",
    "一片", "一周", "一场", "一半", "一生", "一切", "一回", "一会", "一会儿", "一两",
))

# ``X的`` is an attributive phrase; these few are lexical units on their own.
TAIL_WORDS = frozenset(("目的", "真的", "似的", "别的", "有的", "的话"))


def is_fragment(text: str) -> bool:
    """True when ``text`` is a phrase cut rather than a usable next word."""
    if text[-1] == "的" and text not in TAIL_WORDS:
        return True
    if text[0] == "一":
        return text not in ONE_WORDS
    return text[0] in FRAGMENT_LEAD and all(ch in FRAGMENT_FOLLOW for ch in text[1:])


def log(message: str) -> None:
    print(message, flush=True)


def elapsed(start: float) -> str:
    return "%.1fs" % (time.perf_counter() - start)


# --------------------------------------------------------------------------- #
# Grammar file
# --------------------------------------------------------------------------- #


def load_grammar(path: str) -> "tuple[array, int]":
    """Read the mapped file: 32 B format, u32 checksum, u32 size, OffsetPtr."""
    with open(path, "rb") as handle:
        raw = handle.read()
    fmt = raw[:32].split(b"\0")[0].decode("ascii", "replace")
    if fmt != "Rime::Grammar/1.0":
        raise SystemExit("unsupported grammar format: %r" % fmt)
    units_n = struct.unpack_from("<I", raw, 36)[0]
    array_offset = 40 + struct.unpack_from("<I", raw, 40)[0]
    if array_offset + units_n * 4 != len(raw):
        raise SystemExit(
            "grammar size mismatch: header says %d units at %d (file %d bytes)"
            % (units_n, array_offset, len(raw))
        )
    units = array("I")
    units.frombytes(raw[array_offset:array_offset + units_n * 4])
    del raw
    gc.collect()
    log("grammar: %s units=%d array_offset=%d" % (fmt, units_n, array_offset))
    return units, units_n


def unit_offset(unit: int) -> int:
    """darts offset: stored >>8 when the 0x200 flag is set."""
    return (unit >> 10) << ((unit & (1 << 9)) >> 6)


def unit_label(unit: int) -> int:
    return unit & 0xFF


def has_leaf(unit: int) -> bool:
    return (unit >> 8) & 1 == 1


def build_child_index(units: "array", units_n: int) -> "tuple[array, array]":
    """Group every node unit by its base (``pos ^ label``) with a counting sort.

    ``starts[b]`` is the first index of base ``b``'s block in ``kids``; the block
    length is ``starts[b + 1] - starts[b]``. Value units (top bit set) are not
    transitions and are skipped. Memory: two ``uint32`` arrays of
    ``node_count`` + one ``uint32`` array of ``units_n + 256``.
    """
    started = time.perf_counter()
    size = units_n + 256
    counts = array("B", bytes(1)) * size
    nodes = 0
    for pos in range(1, units_n):
        unit = units[pos]
        if unit & LEAF:
            continue
        counts[pos ^ unit_label(unit)] += 1
        nodes += 1
    log("index: %d node units, %s" % (nodes, elapsed(started)))

    starts = array("I", bytes(4)) * (size + 1)
    total = 0
    for base in range(size):
        starts[base] = total
        total += counts[base]
    starts[size] = total
    if total != nodes:
        raise SystemExit("index: counted %d edges but %d nodes" % (total, nodes))

    kids = array("I", bytes(4)) * total
    for pos in range(units_n - 1, 0, -1):
        unit = units[pos]
        if unit & LEAF:
            continue
        base = pos ^ unit_label(unit)
        counts[base] -= 1
        kids[starts[base] + counts[base]] = pos
    log("index: %d edges, %s" % (total, elapsed(started)))
    return starts, kids


# --------------------------------------------------------------------------- #
# Han decoding
# --------------------------------------------------------------------------- #


def decode_pair(lead: int, trail: int):
    """One Han character from the model's two-byte code, or ``None``."""
    if lead == 0xE1:  # escape form for code points whose low byte is zero
        value = (trail - 0x40) << 8
        if HAN_MIN <= value <= 0x9F00 and (value & 0xFF) == 0:
            return chr(value)
        return None
    if 0x80 <= lead <= 0xDF and trail != 0:
        value = ((lead - 0x40) << 8) | trail
        if HAN_MIN <= value <= HAN_MAX:
            return chr(value)
    return None


def is_lead_byte(label: int) -> bool:
    return 0x80 <= label <= 0xDF or label == 0xE1


# --------------------------------------------------------------------------- #
# Word list (optional precision filter)
# --------------------------------------------------------------------------- #


def load_words(paths: "list[str]", max_length: int) -> "set[str]":
    """Han words of length 2..``max_length`` from Rime ``.dict.yaml`` files."""
    words = set()
    for path in paths:
        if not os.path.isfile(path):
            log("word list: %s missing, skipped" % path)
            continue
        kept = 0
        with open(path, encoding="utf-8") as handle:
            for line in handle:
                if not line or line[0] == "#" or "\t" not in line:
                    continue
                word = line.split("\t", 1)[0]
                if not 2 <= len(word) <= max_length:
                    continue
                if not all(HAN_MIN <= ord(ch) <= HAN_MAX for ch in word):
                    continue
                words.add(word)
                kept += 1
        log("word list: %s -> %d candidates" % (os.path.basename(path), kept))
    return words


# --------------------------------------------------------------------------- #
# Trie walk
# --------------------------------------------------------------------------- #


class Extractor:
    def __init__(self, units, units_n, starts, kids, args, words):
        self.units = units
        self.n = units_n
        self.starts = starts
        self.kids = kids
        self.args = args
        self.words = words
        self.context_min = args.context_min
        self.context_max = args.context_max
        self.next_min = args.next_min
        self.next_max = args.next_max
        self.min_count = args.min_count
        self.per_context = args.per_context
        self.max_key_chars = args.max_key_chars
        self.fragment_filter = not args.no_fragment_filter
        self.out = None
        # stats
        self.keys = 0
        self.rows_kept = 0
        self.rows_dropped_count = 0
        self.rows_dropped_word = 0
        self.rows_dropped_fragment = 0
        self.contexts_all_fragment = 0
        self.contexts = [0] * (self.context_max + 1)
        self.bytes_by_count = {}
        self.max_count = 0
        # state
        self.agg = [None] * (self.context_max + 1)
        self.chars = []
        self.depth = 0            # bytes on the current path
        self.last_lead = -1

    # -- aggregation -------------------------------------------------------- #

    def _flush(self, context_length: int) -> None:
        bucket = self.agg[context_length]
        self.agg[context_length] = None
        if bucket is None:
            return
        context = "".join(self.chars)
        self.contexts[context_length] += 1
        eligible = []
        for text, count in bucket.items():
            if count < self.min_count:
                self.rows_dropped_count += 1
                continue
            if self.words and text not in self.words:
                self.rows_dropped_word += 1
                continue
            eligible.append((count, text))
        if not eligible:
            return
        kept = eligible
        if self.fragment_filter:
            kept = [item for item in eligible if not is_fragment(item[1])]
            if kept:
                self.rows_dropped_fragment += len(eligible) - len(kept)
            else:
                # Never empty a context: a context whose *only* evidence is a
                # clause tail (``一定`` -> ``不要``/``要去``) keeps it, because
                # the alternative is no suggestion at all. Such contexts are
                # rare and mostly phrase prefixes nobody commits on their own.
                self.contexts_all_fragment += 1
                kept = eligible
        kept.sort(key=lambda item: (-item[0], -len(item[1]), item[1]))
        if len(kept) > self.per_context:
            kept = kept[:self.per_context]
        for count, text in kept:
            line = "%s\t%s\t%d\n" % (context, text, count)
            self.out.write(line)
            self.rows_kept += 1
            width = len(line.encode("utf-8"))
            self.bytes_by_count[count] = self.bytes_by_count.get(count, 0) + width
            if count > self.max_count:
                self.max_count = count

    # -- traversal ---------------------------------------------------------- #

    def run(self, out) -> None:
        self.out = out
        units, starts, kids = self.units, self.starts, self.kids
        root = units[0]
        base = unit_offset(root)
        stack = [[0, starts[base], starts[base + 1] - starts[base], 0,
                  1 if has_leaf(root) else 0, -1, False]]
        chars = self.chars
        agg = self.agg
        keys = 0
        started = time.perf_counter()
        progress = started
        while stack:
            frame = stack[-1]
            if frame[3] < frame[2]:
                pos = kids[frame[1] + frame[3]]
                frame[3] += 1
                unit = units[pos]
                label = unit_label(unit)
                if self.depth & 1:
                    ch = decode_pair(self.last_lead, label)
                    if ch is None:
                        continue
                    chars.append(ch)
                    if len(chars) > self.max_key_chars:
                        chars.pop()
                        continue
                    length = len(chars)
                    if length <= self.context_max:
                        agg[length] = {}
                    completes = True
                else:
                    if not is_lead_byte(label):
                        continue
                    ch = None
                    completes = False
                offset = unit_offset(unit)
                child_base = pos ^ offset
                stack.append([pos, starts[child_base], starts[child_base + 1] - starts[child_base],
                              0, 1 if has_leaf(unit) else 0, label, completes])
                self.depth += 1
                self.last_lead = -1 if completes else label
            else:
                count = frame[4]
                length = len(chars)
                # A value/leaf frame carries the parent's character depth: only
                # character-complete frames are real nodes of the key trie.
                if frame[6]:
                    if length >= 2 and count:
                        keys += 1
                        text = "".join(chars)
                        lowest = max(self.context_min, length - self.next_max)
                        highest = min(self.context_max, length - self.next_min)
                        for context_length in range(lowest, highest + 1):
                            bucket = agg[context_length]
                            if bucket is None:
                                bucket = {}
                                agg[context_length] = bucket
                            nxt = text[context_length:]
                            bucket[nxt] = bucket.get(nxt, 0) + count
                    if self.context_min <= length <= self.context_max:
                        self._flush(length)
                stack.pop()
                self.depth -= 1
                if frame[6]:
                    chars.pop()
                if stack:
                    self.last_lead = stack[-1][5] if (self.depth & 1) else -1
                    stack[-1][4] += count
            now = time.perf_counter()
            if now - progress > 30.0:
                progress = now
                log("walk: depth=%d nodes=%d keys=%d rows=%d %s"
                    % (self.depth, frame[0], keys, self.rows_kept, elapsed(started)))
        self.keys = keys
        log("walk: %d key ends, %d rows, %s" % (keys, self.rows_kept, elapsed(started)))


# --------------------------------------------------------------------------- #
# Output
# --------------------------------------------------------------------------- #


def choose_threshold(bytes_by_count, budget: int) -> "tuple[int, int, list]":
    """Pick the lowest count threshold whose rows fit ``budget``.

    Returns ``(threshold, bytes, counts_desc)``; ``counts_desc`` lets the caller
    raise the threshold to the next populated count value instead of adding 1
    one at a time.
    """
    counts_desc = sorted(bytes_by_count, reverse=True)
    total = sum(bytes_by_count.values())
    if total <= budget:
        return 0, total, counts_desc
    used = 0
    threshold = 0
    for count in counts_desc:
        used += bytes_by_count[count]
        if used > budget:
            # Drop this count level as well: its rows alone overflow the budget.
            used -= bytes_by_count[count]
            break
        threshold = count
    return threshold, used, counts_desc


def write_final(temp_path: str, out_path: str, threshold: int) -> "tuple[int, int]":
    rows = []
    with open(temp_path, encoding="utf-8") as handle:
        for line in handle:
            context, _, rest = line.rstrip("\n").partition("\t")
            text, _, count = rest.rpartition("\t")
            value = int(count)
            if value < threshold:
                continue
            rows.append((context, text, value))
    rows.sort(key=lambda row: (row[0], -row[2], row[1]))
    os.makedirs(os.path.dirname(out_path) or ".", exist_ok=True)
    with open(out_path, "w", encoding="utf-8", newline="\n") as handle:
        handle.write(HEADER + "\n")
        for context, text, value in rows:
            handle.write("%s\t%s\t%d\n" % (context, text, value))
    return len(rows), os.path.getsize(out_path)


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[1])
    parser.add_argument("--gram", default="app/src/main/assets/local-models/wanxiang-top10m.gram")
    parser.add_argument("--out", default="app/src/main/assets/association/gram-pairs.tsv")
    parser.add_argument("--words", nargs="*", default=[
        "app/src/main/assets/shared/dicts/jichu.dict.yaml",
        "app/src/main/assets/shared/dicts/zi.dict.yaml",
    ], help="word lists used to drop fragments; pass an empty list to disable")
    parser.add_argument("--no-word-filter", action="store_true")
    parser.add_argument(
        "--no-fragment-filter", action="store_true",
        help="keep clause tails (``都不``) and ``X的`` phrase cuts in the table")
    parser.add_argument("--limit-mb", type=float, default=3.0)
    parser.add_argument("--min-count", type=int, default=2)
    parser.add_argument("--per-context", type=int, default=8)
    parser.add_argument("--context-min", type=int, default=1)
    parser.add_argument("--context-max", type=int, default=4)
    parser.add_argument("--next-min", type=int, default=2)
    parser.add_argument("--next-max", type=int, default=3)
    parser.add_argument("--max-key-chars", type=int, default=6)
    parser.add_argument("--work-dir", default=None)
    args = parser.parse_args(argv)

    if not os.path.isfile(args.gram):
        raise SystemExit("grammar not found: %s" % args.gram)

    started = time.perf_counter()
    units, units_n = load_grammar(args.gram)
    starts, kids = build_child_index(units, units_n)
    words = set() if args.no_word_filter else load_words(args.words, args.next_max)
    if words:
        log("word list: %d words" % len(words))

    work_dir = args.work_dir or tempfile.mkdtemp(prefix="association-")
    temp_path = os.path.join(work_dir, "rows.tsv")
    handle = open(temp_path, "w", encoding="utf-8", newline="\n")
    try:
        extractor = Extractor(units, units_n, starts, kids, args, words)
        extractor.run(handle)
    finally:
        handle.close()

    log("candidates: %d rows (dropped: %d below min-count, %d not a word, %d fragments)"
        % (extractor.rows_kept, extractor.rows_dropped_count,
           extractor.rows_dropped_word, extractor.rows_dropped_fragment))
    log("fragment filter: %d contexts kept whole (all their rows are fragments)"
        % extractor.contexts_all_fragment)
    log("contexts: %s" % dict((index, value) for index, value in enumerate(extractor.contexts) if value))
    log("max count: %d" % extractor.max_count)

    budget = int(args.limit_mb * 1024 * 1024)
    threshold, estimated, counts_desc = choose_threshold(extractor.bytes_by_count, budget)
    rows, size = write_final(temp_path, args.out, threshold)
    guard = 0
    while size > budget and guard < 64:
        guard += 1
        # Jump to the next populated count level above the current threshold.
        higher = [value for value in counts_desc if value > threshold]
        if not higher:
            break
        threshold = higher[0]
        rows, size = write_final(temp_path, args.out, threshold)
        log("over budget (%d > %d bytes), raising min count to %d" % (size, budget, threshold))

    log("wrote %s: %d rows, %d bytes (min count %d, rows before truncation %d)"
        % (args.out, rows, size, threshold, extractor.rows_kept))
    log("elapsed: %s" % elapsed(started))
    try:
        os.unlink(temp_path)
        if args.work_dir is None:
            os.rmdir(work_dir)
    except OSError:
        pass
    return 0


if __name__ == "__main__":
    sys.exit(main())
