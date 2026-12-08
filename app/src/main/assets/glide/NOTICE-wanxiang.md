# Wanxiang public dictionary library

Dictionary data and the full-Pinyin spelling rules come from
[amzxyz/rime-wanxiang](https://github.com/amzxyz/rime-wanxiang), under Creative
Commons Attribution 4.0 International; the upstream license is included unchanged
as `LICENSE-wanxiang.txt`. Release identity, per-file source hashes and the
extraction counts are recorded in `source-receipt.json`. The upstream authors and
dictionary contributors retain their attribution in the shipped source headers.

This package carries a mobile full-Pinyin configuration extracted from the upstream
base algebra. It includes Chinese, English and mixed tables, and no upstream Lua
script or grammar model. Its behavior is a mobile adaptation, not the complete
upstream desktop input scheme.

OpenCC simplified-to-traditional resources retain their Apache 2.0 license in
`opencc/LICENSE`. Personal entries and learning are produced on the device and are
never part of this package.

Symbol and word-triggered Emoji inputs come from the pinned revision
`3e0ab702725ffeec790bce5959fdd8319fe4bf64`. The upstream symbol file retains its
Rime/Squirrel attribution, and its Codex symbol data credits typst/codex.

Emoji rows are converted to OpenCC at build time, keeping the original word
followed by upstream alternatives; no alias table from another input method is
merged. Color Emoji is allowed for these candidates. Symbols use native glyph
qualification, exclude unsupported or actual color Emoji items, preserve source
order, and keep a finite name lookup. Punctuation-only upstream command aliases
outside the native command grammar are not imported.

English table codes use ASCII lowercase for case-compatible local learning;
candidate display text and public weights remain unchanged.
