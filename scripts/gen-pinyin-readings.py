#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Generate app/src/main/assets/candidate-policy/pinyin-readings.txt from the in-repo 单字表.

Input (never modified):
  * app/src/main/assets/shared/dicts/zi.dict.yaml   (单字表, body rows: 词语<TAB>拼音<TAB>权重)

Output:
  * app/src/main/assets/candidate-policy/pinyin-readings.txt
        "<汉字>\\t<读音1> <读音2> ...", 读音按字典序排序，数据行按汉字码位升序。
        Only body rows whose 词语 column is a single Han character in the CJK
        Unified Ideographs block (U+4E00..U+9FFF) are kept; multi-character words
        and non-Han rows are dropped.

Reading normalization (must stay identical to the app-side Kotlin normalizer, so the
generated table can be compared with a user word's code when importing a dictionary):
  1. lowercase;
  2. `u:` -> `v`, and `ü/ǖǘǚǜ` -> `v` (NFD alone would turn ü into plain u);
  3. NFD, then strip every combining mark (tone diacritics: ā á ǎ à, ǹ ń ň ...);
  4. drop a trailing tone digit 1-5;
  5. keep only readings matching ^[a-z]+$, anything else is discarded.

Reading sets are merged per character and deduplicated, so the output is a pure
function of the input (same input -> same bytes).

Run from the repository root:
    python scripts/gen-pinyin-readings.py
"""
import os
import re
import unicodedata

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DICT = os.path.join(ROOT, "app", "src", "main", "assets", "shared", "dicts", "zi.dict.yaml")
OUT_DIR = os.path.join(ROOT, "app", "src", "main", "assets", "candidate-policy")
OUT_NAME = "pinyin-readings.txt"

HEADER = """\
# SPDX-License-Identifier: GPL-3.0-or-later
# 汉字 -> 去声调读音集合，由 scripts/gen-pinyin-readings.py 从 dicts/zi.dict.yaml 生成，勿手改。
# 每行：<汉字>\\t<读音1> <读音2> ...
"""

VALID_READING = re.compile(r"^[a-z]+$")
TRAILING_TONE = re.compile(r"[1-5]+$")
U_UMLAUT = {"ü": "v", "ǖ": "v", "ǘ": "v", "ǚ": "v", "ǜ": "v"}
CJK_FIRST = 0x4E00
CJK_LAST = 0x9FFF


def normalize_reading(raw):
    """Return the tone-stripped lowercase reading, or None if it is not plain a-z."""
    text = raw.strip().lower()
    text = text.replace("u:", "v")
    for source, target in U_UMLAUT.items():
        text = text.replace(source, target)
    text = unicodedata.normalize("NFD", text)
    text = "".join(ch for ch in text if not unicodedata.combining(ch))
    text = TRAILING_TONE.sub("", text)
    if not VALID_READING.match(text):
        return None
    return text


def is_single_han(text):
    return len(text) == 1 and CJK_FIRST <= ord(text) <= CJK_LAST


def parse_dict(path):
    """Return {汉字: set(读音)} from the YAML body rows of a Rime dictionary."""
    readings = {}
    in_preamble = True
    with open(path, encoding="utf-8") as handle:
        for line in handle:
            body = line.rstrip("\r\n")
            # `---` opens a YAML document and `...` ends its header; the dictionary
            # body follows every `...`, so only body rows are parsed.
            if body.startswith("---"):
                in_preamble = True
                continue
            if body.startswith("..."):
                in_preamble = False
                continue
            if in_preamble or not body or body.startswith("#"):
                continue
            fields = body.split("\t")
            if len(fields) < 2:
                continue
            word, pinyin = fields[0], fields[1]
            if not is_single_han(word):
                continue
            reading = normalize_reading(pinyin)
            if reading is None:
                continue
            readings.setdefault(word, set()).add(reading)
    return readings


def write_readings(readings):
    os.makedirs(OUT_DIR, exist_ok=True)
    path = os.path.join(OUT_DIR, OUT_NAME)
    with open(path, "w", encoding="utf-8", newline="\n") as handle:
        handle.write(HEADER)
        for char in sorted(readings, key=ord):
            handle.write("%s\t%s\n" % (char, " ".join(sorted(readings[char]))))
    return path


def main():
    readings = parse_dict(DICT)
    if not readings:
        raise SystemExit("%s 中没有解析到单字读音" % DICT)
    path = write_readings(readings)
    sample = "\u55ef\u957f\u5471\u53fd\u4f60"  # 嗯 长 呱 叽 你
    if not all(char in readings for char in sample):
        raise SystemExit("缺少预期单字：%s" % [c for c in sample if c not in readings])
    assert {"n", "ng"} <= readings["\u55ef"], "嗯 缺少 n/ng"
    assert {"chang", "zhang"} <= readings["\u957f"], "长 缺少 chang/zhang"
    assert {"gu", "gua"} <= readings["\u5471"], "呱 缺少 gu/gua"
    assert "ji" in readings["\u53fd"], "叽 缺少 ji"
    assert "ni" in readings["\u4f60"], "你 缺少 ni"
    multi = sum(1 for values in readings.values() if len(values) > 1)
    print(
        "pinyin readings: %d chars (%d multi-reading) -> %s (%d bytes)"
        % (len(readings), multi, path, os.path.getsize(path))
    )


if __name__ == "__main__":
    main()
