#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Measure the quality of the ``next`` column in ``gram-pairs.tsv``.

Read-only analysis of the mined association table. It answers three questions
with numbers instead of adjectives:

1. **How many rows are phrase fragments?** — for the highest-coverage contexts,
   split ``next`` into "usable word" and "phrase cut" (a clause tail such as
   ``都不`` or an attributive ``X的`` such as ``样的``).
2. **How many contexts are affected?** — a context with one fragment in its
   top 5 still shows two usable words; a context whose top 5 are all fragments
   shows none.
3. **What would a blunt rule cost?** — the naive "``next`` must not start with a
   function character" rule is applied to the same rows, and every row it would
   drop is checked against the hand-curated table: a curated row is evidence
   that a human considered the pairing natural, so dropping it is a false kill
   worth reporting.

The fragment predicate is **imported from the generator**
(``extract-gram-pairs.py``) so the analysis and the shipped table cannot drift
apart.

Usage (from the repository root)::

    python scripts/association/analyze-next-quality.py
    python scripts/association/analyze-next-quality.py --before <old.tsv> --json out.json

Pure standard library; reads only local files, never writes the table.
"""

from __future__ import annotations

import argparse
import collections
import importlib.util
import json
import math
import os
import re
import sys

TABLE = "app/src/main/assets/association/gram-pairs.tsv"
CURATED = "app/src/main/assets/association/curated-pairs.tsv"
JICHU = "app/src/main/assets/shared/dicts/jichu.dict.yaml"
GENERATOR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "extract-gram-pairs.py")

# The naive rule the report has to price: "next must start with a content
# character". This is the list the task statement proposed, verbatim.
NAIVE_LEAD = "的是都不也就很在有和了着过地得吗呢吧啊呀哦要会能可没别再还只才又"


def load_generator():
    """Import the generator so both sides share one ``is_fragment``."""
    spec = importlib.util.spec_from_file_location("extract_gram_pairs", GENERATOR)
    if spec is None or spec.loader is None:
        raise SystemExit("cannot load " + GENERATOR)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def read_table(path: str):
    """``context -> [(count, next)]`` in file order (which is the ranking)."""
    rows = collections.defaultdict(list)
    order = []
    with open(path, encoding="utf-8") as handle:
        for line in handle:
            if not line or line[0] == "#" or line.startswith("context\t"):
                continue
            parts = line.rstrip("\n").split("\t")
            if len(parts) != 3:
                continue
            context, text, count = parts[0], parts[1], int(parts[2])
            if context not in rows:
                order.append(context)
            rows[context].append((count, text))
    return rows, order


def read_curated(path: str):
    rows = collections.defaultdict(list)
    if not os.path.isfile(path):
        return rows
    with open(path, encoding="utf-8") as handle:
        for line in handle:
            parts = line.rstrip("\n").split("\t")
            if len(parts) < 3 or parts[0] == "context":
                continue
            try:
                weight = float(parts[2])
            except ValueError:
                continue
            rows[parts[0]].append((weight, parts[1]))
    for key in rows:
        rows[key].sort(key=lambda item: (-item[0], item[1]))
    return rows


def read_frequencies(path: str):
    """Word -> weight from a Rime ``.dict.yaml`` (``word<TAB>pinyin<TAB>weight``)."""
    weights = {}
    if not os.path.isfile(path):
        return weights
    with open(path, encoding="utf-8") as handle:
        for line in handle:
            if not line or line[0] in "#\n" or "\t" not in line:
                continue
            parts = line.split("\t")
            if len(parts) < 3:
                continue
            match = re.match(r"\d+", parts[2])
            if match:
                weights.setdefault(parts[0], int(match.group(0)))
    return weights


def top_contexts(rows, limit, order="sum", min_length=1):
    """Contexts ordered by how much data they carry, then by text.

    ``sum`` counts every row (total coverage), ``max`` the single strongest row.
    Both are reported because the two populations look different: summed
    coverage is dominated by one-character function contexts (``也``/``就``),
    while the strongest-row order surfaces the content words a user actually
    commits (``什么``/``知道``/``中国``).
    """
    usable = [ctx for ctx in rows if len(ctx) >= min_length]
    if order == "max":
        return sorted(usable, key=lambda ctx: (-max(count for count, _ in rows[ctx]), ctx))[:limit]
    return sorted(usable, key=lambda ctx: (-sum(count for count, _ in rows[ctx]), ctx))[:limit]


def analyze(rows, curated, weights, generator, context_limit, depth, naive_lead, order="sum",
            min_length=1):
    contexts = top_contexts(rows, context_limit, order, min_length)
    stats = collections.Counter()
    examples = collections.defaultdict(list)
    naive_kills = []
    lengths = collections.Counter()
    is_context = 0
    fragment_rows = 0
    affected = 0
    clean = 0
    # The high-coverage end of the table is dominated by one-character contexts
    # (也/就/就这), whose continuation is legitimately a clause tail
    # (也->就是). Reporting the two populations separately keeps the headline
    # number from claiming credit for dropping content-word evidence.
    by_length = collections.defaultdict(lambda: {"rows": 0, "fragments": 0, "contexts": 0,
                                                 "affected": 0})
    for context in contexts:
        top = rows[context][:depth]
        bucket = by_length[min(len(context), 2)]
        bucket["contexts"] += 1
        stats["rows"] += len(top)
        frag = 0
        for count, text in top:
            lengths[len(text)] += 1
            bucket["rows"] += 1
            if text in rows:
                is_context += 1
            if generator.is_fragment(text):
                fragment_rows += 1
                bucket["fragments"] += 1
                frag += 1
                if len(examples["fragment"]) < 12:
                    examples["fragment"].append([context, text, count])
            elif any(curated_word == text for _, curated_word in curated.get(context, [])[:5]):
                stats["fragment_free_but_curated"] += 1
            if text[0] in naive_lead:
                naive_kills.append((context, text, count, generator.is_fragment(text)))
        if frag:
            affected += 1
            bucket["affected"] += 1
        else:
            clean += 1
    naive_curated = [
        [context, text, count]
        for context, text, count, frag in naive_kills
        if any(word == text for _, word in curated.get(context, [])[:5])
    ]
    return {
        "contexts": len(contexts),
        "depth": depth,
        "rows": stats["rows"],
        "fragment_rows": fragment_rows,
        "fragment_rate": round(fragment_rows / stats["rows"], 4) if stats["rows"] else 0.0,
        "affected_contexts": affected,
        "affected_context_share": round(affected / len(contexts), 4) if contexts else 0.0,
        "clean_contexts": clean,
        "by_context_length": {
            str(length): {
                "contexts": bucket["contexts"],
                "rows": bucket["rows"],
                "fragments": bucket["fragments"],
                "fragment_rate": round(bucket["fragments"] / bucket["rows"], 4) if bucket["rows"] else 0.0,
                "affected_contexts": bucket["affected"],
                "affected_context_share": round(bucket["affected"] / bucket["contexts"], 4)
                if bucket["contexts"] else 0.0,
            }
            for length, bucket in sorted(by_length.items())
        },
        "next_is_context_share": round(is_context / stats["rows"], 4) if stats["rows"] else 0.0,
        "next_lengths": dict(sorted(lengths.items())),
        "naive_rule_kills": len(naive_kills),
        "naive_rule_kills_that_are_fragments": sum(1 for row in naive_kills if row[3]),
        "naive_rule_curated_kills": len(naive_curated),
        "naive_rule_curated_examples": naive_curated[:5],
        "fragment_examples": examples["fragment"],
    }


def runtime_rank(generator, context, gram, curated_rows, max_count):
    """Model of ``GenericAssociationStore.rank`` (no user history).

    Kept in step with the Kotlin implementation on purpose: the report has to
    show what the user sees, not what the table contains. ``max_count`` is the
    **whole table's** maximum, exactly as ``GenericAssociationTable`` normalises
    (a per-context maximum would inflate every weak context to 1.0).
    """
    hits = {}
    order = []
    for count, text in gram:
        if text == context or count <= 0:
            continue
        score = math.log(1 + count) / math.log(1 + max_count) if max_count > 0 else 0.0
        if text in hits:
            hits[text]["gram"] = max(hits[text]["gram"], score)
            hits[text]["best"] = max(hits[text]["best"], score)
        else:
            hits[text] = {"best": score, "gram": score, "curated": False}
            order.append(text)
    for weight, text in curated_rows:
        if text == context or weight <= 0:
            continue
        score = min(weight / 100.0, 1.0)
        if text in hits:
            hits[text]["best"] = max(hits[text]["best"], score)
            hits[text]["curated"] = True
        else:
            hits[text] = {"best": score, "gram": 0.0, "curated": True}
            order.append(text)
    if not hits:
        return []
    best_gram = max(hit["gram"] for hit in hits.values())
    decisive = best_gram >= 0.5
    merged_best = max(hit["best"] for hit in hits.values())
    # "The two sources agree on first place" -> blend by score, otherwise the
    # mined ordering leads (see GenericAssociationStore KDoc).
    agreement = any(
        hit["gram"] == best_gram and hit["best"] >= merged_best for hit in hits.values()
    )
    leads = decisive and not agreement
    score = {
        text: (hit["gram"] if (leads and hit["gram"] > 0) else hit["best"])
        for text, hit in hits.items()
    }
    primary, supplement = [], []
    for text in order:
        hit = hits[text]
        is_gram = hit["gram"] > 0
        item = (text, score[text], is_gram, hit["curated"])
        (primary if (is_gram or not leads) else supplement).append(item)
    primary.sort(key=lambda item: (-item[1], -item[3]))
    supplement.sort(key=lambda item: -item[1])
    return [item[0] for item in primary + supplement]


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[1])
    parser.add_argument("--table", default=TABLE)
    parser.add_argument("--before", default=None, help="older table to diff against")
    parser.add_argument("--curated", default=CURATED)
    parser.add_argument("--jichu", default=JICHU)
    parser.add_argument("--contexts", type=int, default=300)
    parser.add_argument("--depth", type=int, default=5)
    parser.add_argument("--json", default=None)
    parser.add_argument("--order", choices=("sum", "max"), default="sum",
                        help="rank contexts by summed coverage or by their strongest row")
    parser.add_argument("--context-min-len", type=int, default=1,
                        help="ignore shorter contexts (2 = word contexts only)")
    parser.add_argument(
        "--watch", action="append", default=None,
        help="contexts whose before/after top-5 and top-3 are printed")
    args = parser.parse_args(argv)

    generator = load_generator()
    curated = read_curated(args.curated)
    weights = read_frequencies(args.jichu)
    rows, order = read_table(args.table)
    size = os.path.getsize(args.table)
    max_count = max(count for values in rows.values() for count, _ in values)
    after = analyze(rows, curated, weights, generator, args.contexts, args.depth, NAIVE_LEAD, args.order, args.context_min_len)

    print("table: %s" % args.table)
    print("  rows=%d contexts=%d bytes=%d" % (sum(len(v) for v in rows.values()), len(order), size))
    print("  top %d contexts x top %d (%d rows): fragments=%d (%.1f%%), "
          "contexts affected=%d (%.1f%%), next-is-context=%.1f%%"
          % (after["contexts"], after["depth"], after["rows"], after["fragment_rows"],
             100.0 * after["fragment_rate"], after["affected_contexts"],
             100.0 * after["affected_context_share"], 100.0 * after["next_is_context_share"]))
    print("  next lengths: %s" % after["next_lengths"])
    for length, bucket in after["by_context_length"].items():
        label = "1-char contexts" if length == "1" else "2+-char contexts"
        print("  %s: rows=%d fragments=%d (%.1f%%), contexts affected=%d/%d"
              % (label, bucket["rows"], bucket["fragments"], 100.0 * bucket["fragment_rate"],
                 bucket["affected_contexts"], bucket["contexts"]))
    print("  naive 'no function-character lead' rule would drop %d rows "
          "(%d of them real words), and %d of those are in the curated top 5"
          % (after["naive_rule_kills"],
             after["naive_rule_kills"] - after["naive_rule_kills_that_are_fragments"],
             after["naive_rule_curated_kills"]))
    for context, text, count in after["naive_rule_curated_examples"]:
        print("    false kill: %s -> %s (%d, curated)" % (context, text, count))
    if after["fragment_examples"]:
        print("  fragment samples: %s"
              % ", ".join("%s->%s(%d)" % tuple(row) for row in after["fragment_examples"][:8]))

    report = {"table": args.table, "bytes": size, "order": args.order,
              "context_min_len": args.context_min_len, "after": after}

    if args.before:
        before_rows, _ = read_table(args.before)
        before_max = max(count for values in before_rows.values() for count, _ in values)
        before = analyze(before_rows, curated, weights, generator, args.contexts, args.depth,
                         NAIVE_LEAD, args.order, args.context_min_len)
        report["before"] = before
        print("\nbefore: %s" % args.before)
        print("  top %d contexts x top %d: fragments=%d (%.1f%%), contexts affected=%d (%.1f%%)"
              % (before["contexts"], before["depth"], before["fragment_rows"],
                 100.0 * before["fragment_rate"], before["affected_contexts"],
                 100.0 * before["affected_context_share"]))
        print("  naive 'no function-character lead' rule would drop %d rows "
              "(%d of them real words), and %d of those are in the curated top 5"
              % (before["naive_rule_kills"],
                 before["naive_rule_kills"] - before["naive_rule_kills_that_are_fragments"],
                 before["naive_rule_curated_kills"]))
        for context, text, count in before["naive_rule_curated_examples"]:
            print("    false kill: %s -> %s (%d, curated)" % (context, text, count))
        for length, bucket in before["by_context_length"].items():
            label = "1-char contexts" if length == "1" else "2+-char contexts"
            print("  %s: rows=%d fragments=%d (%.1f%%), contexts affected=%d/%d"
                  % (label, bucket["rows"], bucket["fragments"], 100.0 * bucket["fragment_rate"],
                     bucket["affected_contexts"], bucket["contexts"]))
        print("  delta: fragments %+d, affected contexts %+d"
              % (after["fragment_rows"] - before["fragment_rows"],
                 after["affected_contexts"] - before["affected_contexts"]))

        watch = args.watch or ["什么", "这个", "知道", "中国", "可以", "下午", "今天", "我们",
                               "你好", "我爱", "工作", "生活"]
        print("\n  context   before top-5 -> after top-5 (ranked top-3)")
        diffs = []
        for context in watch:
            old = [(count, text) for count, text in before_rows.get(context, [])]
            new = rows.get(context, [])
            old_rank = runtime_rank(generator, context, old, curated.get(context, []), before_max)
            new_rank = runtime_rank(generator, context, new, curated.get(context, []), max_count)
            diffs.append({"context": context,
                          "before_top5": [text for _, text in old[:5]],
                          "after_top5": [text for _, text in new[:5]],
                          "before_rank3": old_rank[:3],
                          "after_rank3": new_rank[:3]})
            print("  %-6s %-30s -> %-30s | %s -> %s"
                  % (context, "/".join(text for _, text in old[:5]),
                     "/".join(text for _, text in new[:5]),
                     "/".join(old_rank[:3]), "/".join(new_rank[:3])))
        report["watch"] = diffs

        # How much of the top-N ordering changes at all.
        changed = 0
        for context in top_contexts(before_rows, args.contexts, args.order, args.context_min_len):
            old_rank = runtime_rank(generator, context, before_rows.get(context, []),
                                    curated.get(context, []), before_max)
            new_rank = runtime_rank(generator, context, rows.get(context, []),
                                    curated.get(context, []), max_count)
            if old_rank[:3] != new_rank[:3]:
                changed += 1
        report["rank_changed_contexts"] = changed
        print("  ranked top-3 changed for %d of the top %d contexts"
              % (changed, after["contexts"]))

    if args.json:
        os.makedirs(os.path.dirname(args.json) or ".", exist_ok=True)
        with open(args.json, "w", encoding="utf-8", newline="\n") as handle:
            json.dump(report, handle, ensure_ascii=False, indent=2, sort_keys=True)
            handle.write("\n")
        print("\njson: %s" % args.json)
    return 0


if __name__ == "__main__":
    sys.exit(main())
