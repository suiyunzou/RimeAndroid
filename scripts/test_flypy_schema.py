# SPDX-License-Identifier: GPL-3.0-or-later
"""Check the shipped schema's spelling transforms against independently written examples."""
import re
import unittest

import yaml

from build_flypy_schema import TARGET, render


def transform(values, rules):
    for rule in rules:
        parts = rule.split("/", 3)
        kind, pattern = parts[:2]
        replacement = parts[2] if len(parts) > 3 else ""
        replacement = re.sub(r"\$(\d+)", lambda m: "\\g<" + m[1] + ">", replacement)
        if kind == "xlit":
            values = {v.translate(str.maketrans(pattern, replacement)) for v in values}
        elif kind == "xform":
            values = {re.sub(pattern, replacement, v) for v in values}
        elif kind == "derive":
            values |= {re.sub(pattern, replacement, v) for v in values}
        elif kind == "erase":
            values = {v for v in values if not re.search(pattern, v)}
        else:
            raise ValueError(kind)
    return values


class FlypySchemaTest(unittest.TestCase):
    def setUp(self):
        self.schema = yaml.safe_load(TARGET.read_text(encoding="utf-8"))

    def test_toned_dictionary_spelling_reaches_two_key_codes(self):
        examples = {"nǐ": "ni", "hǎo": "hc", "zhōng": "vs", "shuāng": "ul", "xué": "xt",
                    "chuán": "ir", "yīng": "yk", "kuài": "kk", "qióng": "qs", "a": "aa",
                    "āi": "ai", "ān": "an", "áng": "ah", "ēng": "eg", "ér": "er", "nǚ": "nv", "lüè": "lt"}
        for syllable, expected in examples.items():
            with self.subTest(syllable=syllable):
                actual = transform({syllable}, self.schema["speller"]["algebra"])
                self.assertIn(expected, actual)
                self.assertTrue(all(len(item) == 2 for item in actual), actual)

    def test_full_pinyin_display_of_ambiguous_keys_and_zero_initials(self):
        examples = {"ni hc": "ni hao", "vs go": "zhong guo", "ul pb": "shuang pin", "xt xi": "xue xi",
                    "nv er": "nü er", "ah": "ang", "eg": "eng", "aa": "a", "oo": "o", "ee": "e"}
        for code, expected in examples.items():
            with self.subTest(code=code):
                self.assertEqual(transform({code}, self.schema["translator"]["preedit_format"]), {expected})

    def test_flypy_is_independent_and_v_key_cannot_be_intercepted_by_symbols(self):
        self.assertEqual(self.schema["schema"]["schema_id"], "wanxiang_flypy")
        self.assertEqual(self.schema["translator"]["dictionary"], "wanxiang")
        self.assertEqual(self.schema["translator"]["prism"], "wanxiang_flypy")
        self.assertEqual(self.schema["translator"]["user_dict"], "wanxiang_flypy")
        self.assertFalse(self.schema["translator"]["enable_correction"])
        for pattern in self.schema["recognizer"]["patterns"].values():
            self.assertIsNone(re.match(pattern, "vi"))
        self.assertNotIn("lua_translator@*clean_neighbor_correction", self.schema["engine"]["translators"])

    def test_generated_asset_is_current(self):
        self.assertEqual(TARGET.read_text(encoding="utf-8"), render())


if __name__ == "__main__":
    unittest.main()
