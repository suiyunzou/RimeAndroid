# scripts/association

Offline mining of the bundled Rime grammar model into the **通用后续词表** that the
keyboard ships as `app/src/main/assets/association/gram-pairs.tsv` and reads at
runtime through `GenericAssociationTable` / `GenericAssociationStore`
(`app/src/main/java/com/liyu/ime/smart/`).

Two scripts, Python standard library only, no network access:

| file | role |
| --- | --- |
| `extract-gram-pairs.py` | parse `wanxiang-top10m.gram` → `context<TAB>next<TAB>count` TSV |
| `analyze-next-quality.py` | read-only: measure how many `next` rows are phrase fragments, before/after |

## Reproduce

From the repository root (the `.gram` and the word lists are already in the tree —
the grammar itself is gitignored, see `docs/BUILD.md`):

```powershell
python scripts/association/extract-gram-pairs.py
python scripts/association/analyze-next-quality.py --before <old.tsv> --json out.json
```

Defaults: `--gram app/src/main/assets/local-models/wanxiang-top10m.gram`,
`--out app/src/main/assets/association/gram-pairs.tsv`, `--limit-mb 3`,
`--min-count 2`, `--per-context 8`, contexts 1–4 characters, next 2–3 characters.
Pass `--no-word-filter` to drop the word-list precision filter, `--no-fragment-filter`
to keep phrase cuts such as `都不`, or `--words a.dict.yaml b.dict.yaml` to use other
word lists. `--help` lists every knob.

Wall clock on the reference machine: ~172 s (index 19 s, walk 151 s, output 2 s),
peak RSS ~350 MB (the double array alone is 68 MB as `array('I')`). The first
measurement after a cold page cache is slower; the walk dominates either way.

## What the model actually contains

`wanxiang-top10m.gram` is a librime `Rime::Grammar/1.0` mapped file:

```
0   char[32]   format "Rime::Grammar/1.0" (NUL padded)
32  uint32     checksum
36  uint32     double_array_size  (17,721,344 units = 4 B each)
40  OffsetPtr  self-relative uint32 -> 40 + value == 44: the double array
```

`44 + double_array_size * 4` equals the file length exactly, so **this grammar
version has no string table**: every key is materialised as a trie path and each
key stores one `uint32` value. (That is different from `Rime::Predict/1.0`, which
does carry a string table; do not reuse this layout for `.db` files.)

Units use the `darts` double-array layout:

| fact | expression |
| --- | --- |
| transit node | top bit clear, `label = unit & 0xFF` |
| value slot | top bit set, `value = unit & 0x7FFFFFFF` |
| transition to byte `c` | `child = (pos ^ offset(pos)) ^ c`, accepted when `label(child) == c` |
| `offset(pos)` | `(unit >> 10) << 8` when bit 9 is set, else `unit >> 10` |

The bit-9 shift is the classic `darts` offset compression and is easy to get
wrong (a shift of 1 instead of 8 still works for small offsets and then silently
walks the wrong blocks for large ones).

In the shipped model the values are **saturated at 223327** (the upstream score
ceiling) — they cannot rank candidates. What can is *coverage*: how many distinct
keys share the prefix `context + next`. `今天` has 913 keys starting with `今天的`,
and 38 starting with `今天这一`, so `这一` covers 38 of them.

Keys are 2–6 Han characters, and each Han character is exactly two bytes in this
model's code: `(0x80..0xDF, 0x01..0xFF)` for `U+4E00..U+9FFF`, plus the `(0xE1, x)`
escape for the `U+xx00` code points. Anything else is skipped, which is also the
cheap pruning rule for the walk.

## How the walk works

Enumerating 17.6 M transits by scanning 255 labels per node would be ~4.5 billion
comparisons, so the script first builds a child index with a counting sort over
`pos ^ label(pos)` (all children of a base are contiguous), then walks the trie
once, post-order, accumulating per subtree the number of keys it contains. A node
at character depth `d` therefore knows `cover(context, next)` for every split
`|context| = c`, `|next| = d - c`.

Two pitfalls, both load-bearing:

* Byte-level "lead" frames are **not** trie nodes. A 2-byte character produces an
  intermediate frame after its lead byte; that frame has the same character depth
  as its parent, so it must not aggregate or flush — otherwise it resets the
  context bucket of its own ancestor and the output collapses to a few rows.
* `next` is the *first* 1–3 characters after the context, not the whole remainder:
  the remainder of a 5–6 character key is a phrase continuation (`今天脚疼吗`), and
  the word a user wants next is its first word.

## Output contract

```
context<TAB>next<TAB>count
```

UTF-8, LF, one header line, **sorted by `context` in UTF-8 byte order**, at most 8
rows per context, ordered by `count` descending. `count` is the coverage defined
above (`count >= 2` always). The runtime binary-searches the file by context and
normalises `count` to `ln(1+count) / ln(1+maxCount)`; it rejects the whole table
if the file is not sorted, so keep that property when hand-editing.

The app also ships a precompiled index of this table
(`app/src/main/assets/association/gram-pairs.bin`, produced by
`build-association-index.py`). **Re-run the index script every time the TSV is
regenerated or edited**: the runtime prefers the `.bin`, and
`GenericAssociationIndexTest` fails when the two disagree on row count, so a
stale index would ship an old table to devices.

## Truncation rules

The table is generated with these narrowing steps, in order. Each one is recorded
here because it changes what a user sees, not just the file size:

1. **Pure Han keys of 2–6 characters.** Everything else is skipped.
2. **Contexts of 1–4 characters, next of 2–3 characters.** 1-character nexts are
   excluded: coverage ranks them first by construction (every `今天X…` key also
   covers `今天X`), so they would fill all three slots with the *first character*
   of the 2-character word — `今天` would suggest `的 / 是 / 我` instead of
   `这一 / 我们 / 下午`.
3. **`next` must be a word in the bundled `jichu.dict.yaml`** (2–3 characters,
   Han only). Word *frequencies* are deliberately not used for ranking — coverage
   alone ranks the shipped table, and the frequency prior the first survey used was
   reverse-engineered from this same result rather than measured independently.
4. **`next` must not be a phrase cut** (`is_fragment` in the script). The grammar
   keys are whole phrases, so a `(context, next)` pair is often a cut *inside* a
   phrase instead of at a word boundary. Two shapes are rejected:

   | shape | example | where the cut comes from |
   | --- | --- | --- |
   | clause tail: every character is a function character | `都不`、`也没`、`都能`、`是不` | `什么` + `都不` + … (from 什么都不…) |
   | attributive `X的` | `样的`、`今天的` | `什么` + `样的` + … (from 什么样的…) |

   The test is **structural, never frequency based**: `都不` (weight 26,853) and
   `样的` (4,569) both outrank `三点` (14,504) and `联通` (4,534) in the dictionary,
   so "exists" or "frequent enough" cannot separate them. Only a clause tail (both
   leading characters in the closed class) is dropped, which keeps real words that
   merely start with a particle-ish character — `地方`、`觉得`、`过去`、`了解`、
   `着急`、`可以`、`没有`、`会议` — in the table. `一`-initial candidates must be in a
   whitelist (`一个`、`一起`、`一下`、`一样`、`一直`…), and `X的` keeps six real words
   (`目的`、`真的`、`似的`、`别的`、`有的`、`的话`).
   A context whose **only** rows are fragments keeps them (`一定` → `要去`): no
   suggestion at all is worse than an imperfect one. The same rule is re-applied at
   runtime by `GenericAssociationStore.isFragment`, so a stale or hand-edited asset
   cannot push a fragment into the 3-slot association row.
5. **`count >= 2` by default** (`--min-count`, default 2). A single-key prefix is
   a phrase fragment, not evidence of a collocation; raising the default drops rows,
   lowering it admits them.
6. **At most 8 rows per context**, ordered by `count` descending, then `next`
   ascending by code point (`build_pairs.py`'s `(-count, next)` sort). The runtime
   takes 3 and re-sorts by score with a stable sort, so this order is the tie-break.
   Filtering happens *before* the truncation, so rows 9+ of the raw candidate list
   can move into the visible slots.
7. **Size cap.** If the file still exceeds `--limit-mb` (default 3 MiB), the script
   raises the `count` threshold to the next populated count value and re-emits,
   until the file fits. The threshold is printed. With the shipped model the cap is
   *not* reached: all qualifying rows fit in 2.84 MB.

## Shipped result

| metric | value |
| --- | --- |
| key ends in the model (2–6 chars) | 22,557,469 |
| (context, next) pairs below `count >= 2` | 37,647,407 dropped |
| non-word `next` | 1,752,113 dropped |
| phrase-cut `next` (fragment rule) | 57,743 dropped |
| contexts whose every row was a fragment (kept whole) | 2,592 |
| rows written | 186,991 |
| contexts | 68,001 (58,202 two-character, 6,040 three-character, 3,759 one-character) |
| max `count` | 5,212 |
| file size | 2,981,032 bytes |
| coverage of the top 2,000 two-character words (`jichu`, by weight) | 98.8 % |

`scripts/association/analyze-next-quality.py` measures what the fragment rule
buys, on the 300 two-character contexts with the most coverage (top 5 rows each):
15.5 % of their rows were fragments before, 0 % after; 134 of the 300 contexts
(44.7 %) had at least one fragment in their top 5, 0 after. The same analysis
shows why the naive "`next` must not start with a function character" rule is not
usable: on that population it would drop 495 rows, 299 of which are real words
(`没有`、`可以`、`才能`、`有点`).

Runtime cost on the JVM (measured by `GenericAssociationStoreTest`):

| metric | value |
| --- | --- |
| resident memory (`blob` + 4 B per context) | 3,253,036 bytes ≈ 3.1 MiB |
| reading the asset (JVM, warm cache) | 2.2 ms |
| parsing the table (single pass, background thread) | 10 ms |
| one lookup (10 contexts × 200 iterations) | 9.2 µs |

Sample rows (first six for the context):

```
今天   这一 38 / 我们 35 / 下午 31 / 晚上 28 / 这个 26 / 开始 23
我们   一起 146 / 可以 128 / 需要 76 / 没有 72 / 自己 72 / 现在 57
中国   第一 99 / 移动 35 / 联通 35 / 银行 34 / 大陆 33 / 市场 32
可以   选择 155 / 直接 125 / 使用 112 / 通过 92 / 考虑 90 / 自己 90
什么   时候 194 / 意思 45 / 时间 44 / 叫做 39 / 原因 38 / 心理 34
下午   三点 21 / 一点 19 / 两点 19 / 四点 17 / 五点 11 / 六点 11
```

## Limitations

* Coverage is a proxy for co-occurrence: a context whose keys all happen to be
  long phrases gets a thin table even if it is common in real typing.
* Contexts are matched as a whole string. Committing a 3–4 character word only
  hits the table when that exact string was mined; there is no back-off to the
  last two characters.
* The table is textual and reviewable, but it is derived data: regenerating it
  after replacing the grammar is a full run of this script, and the `.gram` itself
  stays out of the repository.
