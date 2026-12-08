#!/usr/bin/env python3
"""Contract tests for the documented promises that are pure functions.

Only contracts that can be checked as *construct input -> call a pure function* live
here: nothing runs a trainer, touches the network, or reads a file outside this
checkout. Each class pins one documented promise; the mapping is:

| test class | contract | source |
| :--- | :--- | :--- |
| `AssociationOutputContractTest` | 每个 context 最多 8 行、按 weight 降序、context 按码点升序、重复项只留一行 | `scripts/association/README.md` §Output contract / §Truncation rules #6 |

The evaluation contracts that used to live here (`scripts/char-grammar/eval/`,
`scripts/correction-ranker/`, `scripts/train-char-grammar/`) went away with those
scripts in the 2026-12-08 release prune; only the generated 联想 index pipeline is
still shipped, so only its contract is still worth pinning.

Import policy: the scripts are loaded with `importlib.util.spec_from_file_location`
because several file names carry hyphens (`build_pairs.py` is an underscore, but the
loader keeps one policy for every script).
"""

from __future__ import annotations

import contextlib
import importlib.util
import io
import pathlib
import sys
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]


def load_script(relative: str, name: str):
    """Load a repo script by path (hyphenated file names included) and cache it."""
    if name in sys.modules:
        return sys.modules[name]
    spec = importlib.util.spec_from_file_location(name, ROOT / relative)
    assert spec is not None and spec.loader is not None, relative
    module = importlib.util.module_from_spec(spec)
    sys.modules[name] = module
    spec.loader.exec_module(module)
    return module


build_pairs = load_script("scripts/association/build_pairs.py", "ec_build_pairs")


# --------------------------------------------------------------------------- #
# scripts/association/build_pairs.py — README §Output contract / §Truncation #6
# --------------------------------------------------------------------------- #
class AssociationOutputContractTest(unittest.TestCase):
    """README §Output contract：每 context 最多 8 行、组内 weight 降序、context 升序。"""

    ROWS = [("今天", "我们", 50), ("今天", "这一", 60), ("今天", "下午", 40),
            ("今天", "我们", 50), ("会议", "已经", 30)]

    def compile(self, rows, stats=frozenset()):
        with contextlib.redirect_stderr(io.StringIO()):
            return build_pairs.compile_asset(list(rows), set(stats))

    def test_rows_are_grouped_by_context_and_ordered_by_weight_desc(self):
        self.assertEqual(8, build_pairs.MAX_NEXT_PER_CONTEXT)
        self.assertEqual(["context", "next", "weight", "source"], build_pairs.HEADER)
        self.assertEqual(
            [("今天", "这一", 60, "curated"),
             ("今天", "我们", 50, "tatoeba"),
             ("今天", "下午", 40, "curated"),
             ("会议", "已经", 30, "curated")],
            self.compile(self.ROWS, {("今天", "我们")}))

    def test_a_duplicate_pair_is_written_once(self):
        out = self.compile(self.ROWS)
        self.assertEqual(4, len(out))
        self.assertEqual(1, sum(1 for row in out if row[:2] == ("今天", "我们")))

    def test_more_than_eight_nexts_for_one_context_is_refused(self):
        rows = [("今天", f"n{index}", 100 - index) for index in range(9)]
        with self.assertRaises(SystemExit) as raised:
            self.compile(rows)
        self.assertEqual(1, raised.exception.code)

    def test_conflicting_duplicate_weights_are_refused(self):
        with self.assertRaises(SystemExit) as raised:
            self.compile([("今天", "我们", 50), ("今天", "我们", 51)])
        self.assertEqual(1, raised.exception.code)


if __name__ == "__main__":
    unittest.main()
