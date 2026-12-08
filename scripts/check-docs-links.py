#!/usr/bin/env python3
"""Check relative Markdown links in the repository docs.

Why: `docs/INDEX.md` is the single entry point for every document, and
`docs/ARCHIVE.md` indexes everything that has been moved out. A link that
points at a missing file turns both indexes into fiction, and nothing else in
the build notices.

Scope: every Markdown file under `docs/` plus the repository-root `*.md`.
Only relative links are resolved; `http(s):`, `mailto:` and pure `#anchor`
targets are skipped. Fenced code blocks and inline code spans are ignored so
that example paths inside snippets are not reported.

Usage:
    python scripts/check-docs-links.py            # report, exit 1 on breakage
    python scripts/check-docs-links.py --list     # also list every checked link

Exit codes: 0 all links resolve, 1 at least one broken link, 2 no docs found.
"""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

# [text](target) and [text](<target>); tolerate one level of nested brackets.
LINK_RE = re.compile(r"\[(?:[^\[\]]|\[[^\[\]]*\])*\]\(\s*(<[^>]*>|[^)\s]+)(?:\s+\"[^\"]*\")?\s*\)")
FENCE_RE = re.compile(r"^(\s*)```")
INLINE_CODE_RE = re.compile(r"`[^`\n]*`")
SKIP_PREFIX = ("http://", "https://", "mailto:", "#", "tel:", "data:")


def strip_noise(text: str) -> str:
    """Blank out fenced blocks and inline code spans, preserving line numbers."""
    out, in_fence = [], False
    for line in text.splitlines():
        if FENCE_RE.match(line):
            in_fence = not in_fence
            out.append("")
            continue
        out.append("" if in_fence else INLINE_CODE_RE.sub(lambda m: " " * len(m.group(0)), line))
    return "\n".join(out)


def iter_markdown() -> list[Path]:
    files = sorted((ROOT / "docs").rglob("*.md"))
    files += sorted(p for p in ROOT.glob("*.md") if p.is_file())
    return files


def check(files: list[Path]) -> list[tuple[Path, int, str, str]]:
    broken = []
    for path in files:
        text = strip_noise(path.read_text(encoding="utf-8", errors="replace"))
        for lineno, line in enumerate(text.splitlines(), start=1):
            for match in LINK_RE.finditer(line):
                target = match.group(1).strip()
                if target.startswith("<") and target.endswith(">"):
                    target = target[1:-1].strip()
                if not target or target.lower().startswith(SKIP_PREFIX):
                    continue
                # Drop a trailing #anchor or query; the file part must exist.
                probe = target.split("#", 1)[0].split("?", 1)[0]
                if not probe:
                    continue
                resolved = (path.parent / probe).resolve()
                if resolved.exists():
                    continue
                broken.append((path, lineno, target, str(resolved)))
    return broken


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description="Check relative links in Markdown docs.")
    parser.add_argument("--list", action="store_true", help="print every relative link checked")
    args = parser.parse_args(argv)

    files = iter_markdown()
    if not files:
        print("no Markdown files found under docs/", file=sys.stderr)
        return 2

    total = 0
    for path in files:
        text = strip_noise(path.read_text(encoding="utf-8", errors="replace"))
        for line in text.splitlines():
            for match in LINK_RE.finditer(line):
                target = match.group(1).strip().strip("<>")
                if target and not target.lower().startswith(SKIP_PREFIX):
                    total += 1
                    if args.list:
                        print(f"  {path.relative_to(ROOT)} -> {target}")

    broken = check(files)
    print(f"checked {total} relative links in {len(files)} Markdown files")
    if not broken:
        print("OK: every relative link resolves")
        return 0

    print(f"BROKEN: {len(broken)} link(s)", file=sys.stderr)
    for path, lineno, target, resolved in broken:
        print(f"  {path.relative_to(ROOT)}:{lineno} -> {target}", file=sys.stderr)
        print(f"      resolved to {resolved}", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
