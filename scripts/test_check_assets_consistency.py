#!/usr/bin/env python3
"""Tests for scripts/check-assets-consistency.py.

Every case seeds one violation in a throwaway tree and asserts the matching check
reports it, so a check that cannot fail is caught here instead of reading like a
guarantee. The valid fixture builds its `.bin` with the repository's own
`build-association-index.py`, which is also what the checker compares against.
"""

from __future__ import annotations

import importlib.util
import pathlib
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]


def load_checker():
    spec = importlib.util.spec_from_file_location(
        "check_assets_consistency", ROOT / "scripts" / "check-assets-consistency.py"
    )
    module = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


checker = load_checker()
ASSETS = "app/src/main/assets/association"


def write(root: pathlib.Path, rel: str, data: bytes | str) -> pathlib.Path:
    path = root / rel
    path.parent.mkdir(parents=True, exist_ok=True)
    if isinstance(data, str):
        data = data.encode("utf-8")
    path.write_bytes(data)
    return path


VALID_TSV = (
    "context\tnext\tcount\n"
    "一二\t三四\t5\n"
    "一二\t五六\t3\n"
    "三七\t二一\t2\n"
)
CURATED_TSV = "context\tnext\tweight\n甲\t乙丙\t7\n丁\t戊己\t4\n"
NOTICE = (
    "# 续词搭配表 · 来源与许可说明\n\n"
    "本目录的 `curated-pairs.tsv` 共 2 行、2 个 context，说明如下。\n\n"
    "## 1. 许可\n\nCC BY 4.0\n"
)


def seed(root: pathlib.Path, *, tsv: str = VALID_TSV, notice: str = NOTICE, mutate_bin=None) -> None:
    tsv_bytes = tsv.encode("utf-8")
    write(root, f"{ASSETS}/gram-pairs.tsv", tsv_bytes)
    compiled, _stats = checker.index_builder.compile_index(tsv_bytes)
    if mutate_bin is not None:
        compiled = mutate_bin(compiled)
    write(root, f"{ASSETS}/gram-pairs.bin", compiled)
    write(root, f"{ASSETS}/curated-pairs.tsv", CURATED_TSV)
    write(root, f"{ASSETS}/NOTICE-association.md", notice)


def ids(violations) -> set[str]:
    return {item.check for item in violations}


class ValidFixtureTest(unittest.TestCase):
    def test_valid_assets_pass(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed(root)
            self.assertEqual([], checker.check_root(root))


class TsvStructureTest(unittest.TestCase):
    def test_broken_row_order_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed(root, tsv="context\tnext\tcount\n一二\t五六\t5\n一二\t三四\t5\n")
            self.assertIn("tsv-row-order", ids(checker.check_root(root)))

    def test_unsorted_contexts_are_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            # Seed a valid bin first: the index builder refuses to compile unsorted input.
            seed(root)
            write(root, f"{ASSETS}/gram-pairs.tsv",
                  "context\tnext\tcount\n三七\t二一\t2\n一二\t三四\t5\n")
            self.assertIn("tsv-context-order", ids(checker.check_root(root)))

    def test_more_than_eight_rows_per_context_is_reported(self):
        rows = "".join(f"一二\t字符{chr(0x4E00 + i)}{chr(0x4E01 + i)}\t2\n" for i in range(9))
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed(root, tsv="context\tnext\tcount\n" + rows)
            self.assertIn("tsv-rows-per-context", ids(checker.check_root(root)))

    def test_count_below_two_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed(root, tsv="context\tnext\tcount\n一二\t三四\t1\n")
            self.assertIn("tsv-min-count", ids(checker.check_root(root)))

    def test_single_character_next_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed(root, tsv="context\tnext\tcount\n一二\t三\t9\n")
            self.assertIn("tsv-next-shape", ids(checker.check_root(root)))

    def test_size_budget_is_enforced(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed(root)
            violations = checker.check_root(root, tsv_limit_bytes=8)
            self.assertIn("tsv-size", ids(violations))


class BinaryTest(unittest.TestCase):
    def test_stale_bin_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed(root, mutate_bin=lambda blob: blob[:-1] + bytes([blob[-1] ^ 0xFF]))
            self.assertIn("bin-matches-tsv", ids(checker.check_root(root)))

    def test_bad_magic_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed(root, mutate_bin=lambda blob: b"XXXX" + blob[4:])
            self.assertIn("bin-layout", ids(checker.check_root(root)))


class NoticeTest(unittest.TestCase):
    def test_row_count_mismatch_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed(root, notice=NOTICE.replace("共 2 行", "共 3 行"))
            self.assertIn("notice-rows", ids(checker.check_root(root)))

    def test_context_count_mismatch_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed(root, notice=NOTICE.replace("2 个 context", "5 个 context"))
            self.assertIn("notice-contexts", ids(checker.check_root(root)))


class MissingAssetTest(unittest.TestCase):
    def test_missing_bin_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed(root)
            (root / ASSETS / "gram-pairs.bin").unlink()
            self.assertIn("assets-present", ids(checker.check_root(root)))


if __name__ == "__main__":
    unittest.main()
