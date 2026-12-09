# SPDX-License-Identifier: GPL-3.0-or-later
"""Check the shipped cased-English index against its source dictionary.

The index is generated data; without this test a dictionary update could leave
the shipped file stale and the device would silently serve old casing.
"""
import unittest

from build_english_word_index import DICT, OUTPUT, build, carries_case, key_of_code, render


class EnglishWordIndexTest(unittest.TestCase):
    def test_shipped_index_is_up_to_date(self):
        latest = render(build(DICT))
        self.assertTrue(OUTPUT.is_file(), f"{OUTPUT} is missing")
        self.assertEqual(
            latest,
            OUTPUT.read_text(encoding="utf-8"),
            "app/src/main/assets/english/word-index.txt is stale; run scripts/build-english-word-index.py",
        )

    def test_index_keeps_only_cased_entries(self):
        rows = {key: text for key, text, _ in build(DICT)}
        self.assertEqual("ChatGPT", rows.get("chatgpt"))
        self.assertEqual("GitHub", rows.get("github"))
        self.assertEqual("iPhone", rows.get("iphone"))
        self.assertEqual("MacBook", rows.get("macbook"))
        self.assertNotIn("work", rows)
        self.assertNotIn("hello", rows)

    def test_keys_are_sorted_lowercase_and_weighted(self):
        rows = build(DICT)
        keys = [key for key, _, _ in rows]
        self.assertEqual(sorted(keys), keys)
        self.assertTrue(all(key.isascii() and key.islower() and key.isalpha() for key in keys))
        # 同一个键可能有多条词条；同键内按词频降序，运行时的「首条即最高权重」才成立。
        by_key = {}
        for key, _, weight in rows:
            by_key.setdefault(key, []).append(weight)
        for key, weights in by_key.items():
            self.assertEqual(sorted(weights, reverse=True), weights, key)

    def test_code_normalisation_drops_separators(self):
        self.assertEqual("githubactions", key_of_code("GitHubActions"))
        self.assertEqual("githubactions", key_of_code("GitHub Actions"))
        self.assertIsNone(key_of_code("ab"))
        self.assertIsNone(key_of_code("ab1"))

    def test_case_filter(self):
        self.assertTrue(carries_case("MacBook", "macbook"))
        self.assertFalse(carries_case("work", "work"))
        self.assertFalse(carries_case("'tis", "tis"))


if __name__ == "__main__":
    unittest.main()
