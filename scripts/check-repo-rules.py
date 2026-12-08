#!/usr/bin/env python3
"""Machine-check the repository rules that used to live only in prose.

Why: `AGENTS.md`, `docs/INDEX.md`, `docs/ARCHIVE.md` and `docs/PUBLICATION.md` told
agents to keep indexes complete, keep the prebuilt receipt honest and keep the shipped
JNI ABI intact. Nothing enforced those sentences, and two of them had already
drifted (a missing index row set and a stale `jniExports` count). Each rule below
replaces one such sentence; the prose keeps only the judgement that code cannot
express. The last rule is the budget on that prose: `AGENTS.md` may not grow past
4 KiB, and must name this repository's single check entry point.

Usage:
    python scripts/check-repo-rules.py             # check the repository
    python scripts/check-repo-rules.py --list      # print rule ids and prose
    python scripts/check-repo-rules.py --root DIR  # check another checkout

Exit codes: 0 every rule holds, 1 at least one violation.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import struct
import sys
from dataclasses import dataclass
from pathlib import Path

DEFAULT_ROOT = Path(__file__).resolve().parents[1]
JNI_PREFIX = "Java_com_osfans_trime_"
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
SKIP_MD_DIRS = ("licenses",)


@dataclass
class Rule:
    rule_id: str
    prose: str
    check: object  # Callable[[Path], list[str]]


def _read(path: Path) -> str:
    return path.read_text(encoding="utf-8", errors="replace")


def _docs_markdown(root: Path) -> list[Path]:
    docs = root / "docs"
    if not docs.is_dir():
        return []
    files = []
    for path in sorted(docs.rglob("*.md")):
        if any(part in SKIP_MD_DIRS for part in path.parts):
            continue
        files.append(path)
    return files


# ---------------------------------------------------------------- R1: index
def rule_docs_index(root: Path) -> list[str]:
    """Every document under docs/ has a row in docs/INDEX.md."""
    index = root / "docs" / "INDEX.md"
    if not index.is_file():
        return ["docs/INDEX.md is missing"]
    text = _read(index)
    problems = []
    for path in _docs_markdown(root):
        rel = path.relative_to(root / "docs").as_posix()
        if rel in ("INDEX.md", "ARCHIVE.md"):
            continue
        # A report's `evidence/` bundle is reached through its REPORT.md, which the index
        # already routes to; those files are attachments, not separate entry points.
        if "evidence" in path.relative_to(root / "docs").parts:
            continue
        if rel not in text:
            problems.append(f"{path.relative_to(root).as_posix()} has no docs/INDEX.md entry")
    return problems


# --------------------------------------------------------------- R2: readme
README_FORBIDDEN = ("BUILD_ABI", "buildABI", "CMakeLists", "cmake", "NDK ", "ndk-", "submodule")
README_NEEDLE = "docs/BUILD.md"


def rule_readme_boundary(root: Path) -> list[str]:
    """README is the public front page: one quickstart block, details in docs/."""
    readme = root / "README.md"
    if not readme.is_file():
        return ["README.md is missing"]
    text = _read(readme)
    problems = []
    if README_NEEDLE not in text:
        problems.append(f"README.md must link {README_NEEDLE}")
    for token in README_FORBIDDEN:
        if token in text:
            problems.append(f"README.md contains build internals {token!r}; move it to docs/BUILD.md")
    fences = text.count("```")
    if fences > 2:
        problems.append(f"README.md has {fences // 2} fenced blocks; keep one quickstart block")
    return problems


# ------------------------------------------------------------ R3: figures
# Research and audit reports no longer ship in this repository (2026-12-08 release
# prune: `docs/reports/`, `docs/wetype-eval/` and their figure checkers are gone), so
# only the spec-typing rule survives: it still guards any figure spec that comes back.
FIGURE_SPEC_KEYS = {"panels", "chips", "footnote"}
FLOW_SPEC_KEYS = {"lanes", "legend", "footnote"}
SCREENSHOT_SPEC_KEYS = {"source", "original", "pixels", "sha256"}


def rule_figure_specs_typed(root: Path) -> list[str]:
    """Every committed figure spec parses, and belongs to one of the three families.

    The guide used to describe the spec schema field by field; the renderers'
    dataclasses are the schema now (`render_figure` for charts, `render_flow` for
    lanes, and a metadata-only record for device screenshots). What types cannot
    say is *which* family a file belongs to, so each spec must satisfy exactly one
    family's required keys.
    """
    docs = root / "docs"
    if not docs.is_dir():
        return []
    problems = []
    for path in sorted(docs.rglob("*.spec.json")):
        rel = path.relative_to(root).as_posix()
        try:
            data = json.loads(_read(path))
        except json.JSONDecodeError as exc:
            problems.append(f"{rel} is not valid JSON: {exc}")
            continue
        if not isinstance(data, dict):
            problems.append(f"{rel} must be a JSON object")
            continue
        keys = set(data)
        if "/evidence/" in rel:
            missing = SCREENSHOT_SPEC_KEYS - keys
            if missing:
                problems.append(f"{rel} is a screenshot spec but lacks {sorted(missing)}")
        elif not (FIGURE_SPEC_KEYS <= keys or FLOW_SPEC_KEYS <= keys):
            problems.append(
                f"{rel} is neither a chart spec {sorted(FIGURE_SPEC_KEYS)}"
                f" nor a flow spec {sorted(FLOW_SPEC_KEYS)}; move screenshots under evidence/"
            )
    return problems


# --------------------------------------------------------- R5: receipt
def _sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def rule_prebuilt_receipt(root: Path) -> list[str]:
    """app/prebuilt bytes match app/prebuilt/build-receipt.json."""
    receipt_path = root / "app" / "prebuilt" / "build-receipt.json"
    if not receipt_path.is_file():
        return ["app/prebuilt/build-receipt.json is missing"]
    try:
        receipt = json.loads(_read(receipt_path))
    except json.JSONDecodeError as exc:
        return [f"build-receipt.json is not valid JSON: {exc}"]
    libraries = receipt.get("libraries") or []
    if not libraries:
        return ["build-receipt.json declares no libraries"]
    problems = []
    abis = set()
    for entry in libraries:
        abi = entry.get("abi", "?")
        abis.add(abi)
        rel = entry.get("path", "")
        target = root / rel
        if not rel or not target.is_file():
            problems.append(f"receipt path missing on disk: {rel!r}")
            continue
        if target.stat().st_size != entry.get("size"):
            problems.append(f"{rel} size {target.stat().st_size} != receipt {entry.get('size')}")
        if _sha256(target) != entry.get("sha256"):
            problems.append(f"{rel} sha256 does not match the receipt")
    missing = {"arm64-v8a", "x86_64"} - abis
    if missing:
        problems.append(f"receipt does not cover ABI(s) {sorted(missing)}")
    return problems


# ------------------------------------------------------------- R6: JNI ABI
def _elf_dynsym(path: Path) -> list[tuple[str, int, int]]:
    """Return (name, type, shndx) for ELF64 little-endian dynamic symbols."""
    blob = path.read_bytes()
    if blob[:4] != b"\x7fELF" or blob[4] != 2 or blob[5] != 1:
        raise ValueError("not an ELF64 little-endian file")
    shoff = struct.unpack_from("<Q", blob, 0x28)[0]
    shentsize = struct.unpack_from("<H", blob, 0x3A)[0]
    shnum = struct.unpack_from("<H", blob, 0x3C)[0]
    shstrndx = struct.unpack_from("<H", blob, 0x3E)[0]
    if not shoff or not shnum:
        raise ValueError("no section headers")
    sections = []
    for index in range(shnum):
        base = shoff + index * shentsize
        _, sh_type, _, _, offset, size, link, _, _, entsize = struct.unpack_from("<IIQQQQIIQQ", blob, base)
        sections.append({"type": sh_type, "offset": offset, "size": size, "link": link, "entsize": entsize})
    symbols = []
    for section in sections:
        if section["type"] != 11:  # SHT_DYNSYM
            continue
        strtab = sections[section["link"]]
        entsize = section["entsize"] or 24
        for index in range(section["size"] // entsize):
            base = section["offset"] + index * entsize
            name_off, info, _, shndx, _, _ = struct.unpack_from("<IBBHQQ", blob, base)
            start = strtab["offset"] + name_off
            end = blob.index(b"\x00", start)
            name = blob[start:end].decode("utf-8", "replace")
            symbols.append((name, info & 0xF, shndx))
    return symbols


def rule_jni_exports(root: Path) -> list[str]:
    """The shipped .so still exports the com.osfans.trime JNI ABI the receipt counts."""
    receipt_path = root / "app" / "prebuilt" / "build-receipt.json"
    if not receipt_path.is_file():
        return ["app/prebuilt/build-receipt.json is missing"]
    try:
        receipt = json.loads(_read(receipt_path))
    except json.JSONDecodeError as exc:
        return [f"build-receipt.json is not valid JSON: {exc}"]
    problems = []
    for entry in receipt.get("libraries") or []:
        rel = entry.get("path", "")
        target = root / rel
        if not rel or not target.is_file():
            problems.append(f"receipt path missing on disk: {rel!r}")
            continue
        try:
            symbols = _elf_dynsym(target)
        except (ValueError, IndexError, struct.error) as exc:
            problems.append(f"{rel}: cannot read dynamic symbols ({exc})")
            continue
        exports = [name for name, kind, shndx in symbols if name.startswith(JNI_PREFIX) and shndx != 0]
        if not exports:
            problems.append(f"{rel} exports no {JNI_PREFIX}* symbol; the package name is the ABI")
        expected = entry.get("jniExports")
        if expected is not None and expected != len(exports):
            problems.append(f"{rel} exports {len(exports)} {JNI_PREFIX}* symbols, receipt says {expected}")
        if not any(kind == 2 and shndx != 0 for _, kind, shndx in symbols):
            problems.append(f"{rel} declares no exported function")
        if "JNI_OnLoad" not in {name for name, _, shndx in symbols if shndx != 0}:
            problems.append(f"{rel} does not export JNI_OnLoad")
    return problems


# ---------------------------------------------------------- R7: gradle
# Why these are pinned: BUILD.md records that the 12-core host really crashed
# (C2 compiler thread, GC, R8, packaging) until the daemon heap and code cache
# were bounded this way; "restore the defaults" is the tempting edit that breaks
# the build on this machine. The values are data, not a preference.
GRADLE_JVMARGS = (
    "-Xmx4096M",
    "-XX:+HeapDumpOnOutOfMemoryError",
    "-XX:ReservedCodeCacheSize=512m",
    "-XX:+UseCodeCacheFlushing",
    "-XX:CICompilerCount=2",
)
def rule_gradle_contract(root: Path) -> list[str]:
    """Application ids, the debug suffix, the default ABI and the JVM tuning stay put."""
    problems = []
    app_gradle = root / "app" / "build.gradle.kts"
    properties = root / "gradle.properties"
    extensions = root / "build-logic" / "convention" / "src" / "main" / "kotlin" / "ProjectExtensions.kt"
    for path in (app_gradle, properties, extensions):
        if not path.is_file():
            problems.append(f"{path.relative_to(root).as_posix()} is missing")
    if problems:
        return problems
    gradle_text = _read(app_gradle)
    for expected in ('namespace = "com.liyu.ime"', 'applicationId = "com.liyu.ime"', 'applicationIdSuffix = ".debug"'):
        if expected not in gradle_text:
            problems.append(f"app/build.gradle.kts lost {expected}")
    props = _read(properties)
    if not re.search(r"(?m)^buildABI=x86_64$", props):
        problems.append("gradle.properties must default buildABI=x86_64")
    for flag in GRADLE_JVMARGS:
        if flag not in props:
            problems.append(f"gradle.properties lost {flag}; BUILD.md explains why the build needs it")
    if 'envOrPropOrNull("BUILD_ABI", "buildABI")' not in _read(extensions):
        problems.append("ProjectExtensions.kt must read BUILD_ABI before the buildABI property")
    return problems


# ------------------------------------------------------------ R8: checksums
def rule_assets_checksums(root: Path) -> list[str]:
    """assets/checksums.json keys stay relative paths with sha256 values."""
    path = root / "app" / "src" / "main" / "assets" / "checksums.json"
    if not path.is_file():
        return []  # generated at build time; the Gradle task owns its absence
    try:
        data = json.loads(_read(path))
    except json.JSONDecodeError as exc:
        return [f"assets/checksums.json is not valid JSON: {exc}"]
    problems = []
    entries = data.get("files", data) if isinstance(data, dict) else {}
    if not isinstance(entries, dict) or not entries:
        return ["assets/checksums.json has no file entries"]
    for key, value in entries.items():
        if key.startswith(("/", "\\")) or "\\" in key or re.match(r"^[A-Za-z]:", key):
            problems.append(f"checksums key must be a relative POSIX path: {key!r}")
        digest = value if isinstance(value, str) else (value or {}).get("sha256", "")
        if not SHA256_RE.match(str(digest)):
            problems.append(f"checksums entry {key!r} is not a sha256")
    return problems


# ------------------------------------------------- R8: agent guide budget
AGENT_GUIDE = "AGENTS.md"
AGENT_GUIDE_BUDGET = 4096
AGENT_GUIDE_ENTRY = "scripts/verify.py"


def rule_agent_guide_budget(root: Path) -> list[str]:
    """The root agent guide stays small and names the machine check it relies on.

    The 2026-12-04 audit found the guide had grown to 5,751 B of prose that
    mostly restated code, and that it was not even tracked by git, so nothing
    could stop it from growing back. This rule is that budget: enforceable
    detail belongs in the rules above, not in the guide.
    """
    path = root / AGENT_GUIDE
    if not path.is_file():
        return [f"{AGENT_GUIDE} is missing; agents would lose the repository rules"]
    raw = path.read_bytes()
    problems = []
    if len(raw) > AGENT_GUIDE_BUDGET:
        problems.append(
            f"{AGENT_GUIDE} is {len(raw)} B, over the {AGENT_GUIDE_BUDGET} B budget;"
            " move the enforceable part into scripts/check-repo-rules.py"
        )
    if AGENT_GUIDE_ENTRY not in raw.decode("utf-8", errors="replace"):
        problems.append(f"{AGENT_GUIDE} must name the machine check {AGENT_GUIDE_ENTRY}")
    return problems


# ------------------------------------------- R9: spec claims point at a test
VERIFIED_BY_RE = re.compile(r"<!--\s*verified-by:\s*([^#\s]+)(?:#([^\r\n]*?))?\s*-->")
VERIFIED_BY_ROOTS = ("app/src/test/", "app/src/androidTest/", "scripts/")


def rule_spec_claims_verified(root: Path) -> list[str]:
    """Every `<!-- verified-by: path#symbol -->` must name a test that still exists.

    A spec sentence that restates a behaviour is worth keeping only as a pointer to
    the check that fails when the behaviour changes. Without this rule the pointers
    rot silently and the spec goes back to being prose nobody verifies -- which is
    exactly how the acceptance table in `candidate-pool-stream.md` came to cite a
    native self-test that had never been implemented.
    """
    problems = []
    for path in _docs_markdown(root):
        text = _read(path)
        for match in VERIFIED_BY_RE.finditer(text):
            # A marker quoted inside an inline code span documents the format; it
            # is not a pointer and must not be resolved.
            if match.start() > 0 and text[match.start() - 1] == "`":
                continue
            rel_target = match.group(1)
            symbol = (match.group(2) or "").strip()
            where = path.relative_to(root).as_posix()
            if not any(rel_target.startswith(prefix) for prefix in VERIFIED_BY_ROOTS):
                problems.append(
                    f"{where}: verified-by must point inside {' / '.join(VERIFIED_BY_ROOTS)}, got {rel_target}"
                )
                continue
            target = root / rel_target
            if not target.is_file():
                problems.append(f"{where}: verified-by target does not exist: {rel_target}")
                continue
            if symbol and symbol not in _read(target):
                problems.append(
                    f"{where}: verified-by symbol {symbol!r} is not in {rel_target}"
                )
    return problems


# ------------------------------------- R10: retired Lua components stay unmounted
LUA_MOUNT_RE = re.compile(r"^\s*-\s*(lua_filter|lua_translator|lua_processor|lua_segmentor)@", re.M)


def rule_lua_components_retired(root: Path) -> list[str]:
    """No shipped schema mounts a `lua_*` component; the C++ port replaced them.

    The retired sources used to sit in `work/lua-sources/` as a porting reference
    (deleted in the 2026-12-08 release prune), and specs kept saying "those scripts
    no longer take part in runtime" long after nothing checked it.
    """
    problems = []
    assets = root / "app" / "src" / "main" / "assets"
    if not assets.is_dir():
        return problems
    for path in sorted(assets.rglob("*.yaml")):
        text = _read(path)
        for match in LUA_MOUNT_RE.finditer(text):
            line = text.count("\n", 0, match.start()) + 1
            problems.append(
                f"{path.relative_to(root).as_posix()}:{line} still mounts a Lua component: {match.group(1)}"
            )
    return problems


# ------------------------------- R11: extra_main stays a dictionary-only channel
EXTRA_MAIN_FALSE = (
    "enable_completion",
    "enable_word_completion",
    "enable_correction",
    "enable_sentence",
    "enable_user_dict",
)


def rule_extra_main_flags(root: Path) -> list[str]:
    """`extra_main` must stay dictionary-only: its five flags false, spelling strict.

    It is the only channel that supplies sub-span rows. Letting it guess sentences
    re-introduces exactly the noise the partial-span design exists to avoid.
    """
    schema = root / "app" / "src" / "main" / "assets" / "shared" / "wanxiang.schema.yaml"
    if not schema.is_file():
        return []
    block: list[str] = []
    inside = False
    for line in _read(schema).splitlines():
        if line.startswith("extra_main:"):
            inside = True
            continue
        if inside:
            if line and not line[0].isspace():
                break
            block.append(line)
    if not inside:
        return ["wanxiang.schema.yaml has no extra_main block"]
    body = "\n".join(block)
    problems = []
    for flag in EXTRA_MAIN_FALSE:
        if not re.search(rf"(?m)^\s*{flag}:\s*false\s*$", body):
            problems.append(f"extra_main.{flag} must be false")
    if not re.search(r"(?m)^\s*strict_spelling:\s*true\s*$", body):
        problems.append("extra_main.strict_spelling must be true")
    return problems


# ------------------------------------- R12: every spec stays machine-checkable
SPEC_FOLDER = "docs"
VERIFIED_BY_ROOTS = ("app/src/test/", "app/src/androidTest/", "scripts/")
DIAGNOSTIC_LINE_RE = re.compile(r"(?m)^[ \t]*diagnostic:[ \t]*([a-z0-9][a-z0-9._-]*)[ \t]*$")


def rule_specs_carry_evidence(root: Path) -> list[str]:
    """Every shipped contract under docs/specs/ carries both kinds of proof pointer.

    A contract that states behaviour without pointing at a test and at a
    diagnostic label is prose again: `docs/reports/doc-audit-20261204` found a
    spec citing a self-test that had never been implemented. `spec-claims-verified`
    checks the pointers that exist; this rule checks that each spec has at least
    one of each, and that labels are unique so a `dumpsys` line names one spec.
    """
    folder = root / SPEC_FOLDER / "specs"
    if not folder.is_dir():
        return []
    problems: list[str] = []
    owners: dict[str, str] = {}
    for path in sorted(folder.glob("*.md")):
        rel = path.relative_to(root).as_posix()
        text = _read(path)
        if not VERIFIED_BY_RE.search(text):
            problems.append(f"{rel} has no <!-- verified-by: path#symbol --> pointer")
        labels = DIAGNOSTIC_LINE_RE.findall(text)
        if not labels:
            problems.append(f"{rel} has no `diagnostic: <label>` line")
        for label in labels:
            if label in owners:
                problems.append(f"{rel} reuses diagnostic label {label!r} from {owners[label]}")
            else:
                owners[label] = rel
    return problems


# ------------------------- R13/R14: archive index completeness, scratch footers
ARCHIVE_FILE = "docs/ARCHIVE.md"
ARCHIVE_ROW_RE = re.compile(r"^\|\s*(\d{4}-\d{2}-\d{2})[^|]*\|", re.M)
ARCHIVE_NOTE_GLOBS = ("docs/**/*.md", "app/src/**/*.md", "scripts/**/*.md", "work/**/*.md", "README.md")
SCRATCH_TOKEN_RE = re.compile(r"scratch/[^\s`'\")\]，。；]*/?")
SCRATCH_NOTE_TOKENS = ("已清理", "归档", "ARCHIVE", "缓存目录", "可重建")
# A cache directory a tool recreates on every run is not a sandbox a reader has to
# find later, so naming it needs no fate note.
SCRATCH_TEMPORARY = ("scratch/association-cache",)


def rule_archive_index(root: Path) -> list[str]:
    """Every row of the archive index starts with the date the archive was made.

    The section used to say "new archives must add a row"; the rows drifted anyway
    (two different placeholder roots for one concept), so what a machine can check
    is checked: a date-first first cell, which is what makes the table sortable and
    lets a reader resolve every row the same way.
    """
    path = root / ARCHIVE_FILE
    if not path.is_file():
        return [f"{ARCHIVE_FILE} is missing"]
    text = _read(path)
    problems = []
    rows = list(ARCHIVE_ROW_RE.finditer(text))
    if not rows:
        problems.append(f"{ARCHIVE_FILE} has no date-first archive rows")
    for match in rows:
        date = match.group(1)
        if not re.fullmatch(r"\d{4}-(?:0[1-9]|1[0-2])-(?:0[1-9]|[12]\d|3[01])", date):
            line = text.count("\n", 0, match.start()) + 1
            problems.append(f"{ARCHIVE_FILE}:{line} archive row date {date!r} is not a real day")
    return problems


def rule_scratch_references(root: Path) -> list[str]:
    """A document that names a `scratch/` path must say where that sandbox went.

    Sandboxes are deleted after acceptance, so a bare path is a dead reference: the
    reader cannot tell whether the data moved to the backup root or was discarded.
    The footer names that fate; without a footer the rule asks for one.
    """
    problems = []
    for pattern in ARCHIVE_NOTE_GLOBS:
        for path in sorted(root.glob(pattern)):
            if not path.is_file():
                continue
            rel = path.relative_to(root).as_posix()
            if rel.startswith("scratch/"):
                continue
            text = _read(path)
            tokens = [token for token in SCRATCH_TOKEN_RE.findall(text) if not token.startswith(SCRATCH_TEMPORARY)]
            if not tokens:
                continue
            if not any(token in text for token in SCRATCH_NOTE_TOKENS):
                problems.append(f"{rel} cites {tokens[0]} but never says what happened to the sandbox")
    return problems


# ----------------------- shared helpers for the schema and Kotlin rules
def _strip_slash_comments(text: str) -> str:
    """Blank out `//` and `/* */` comments, keeping line numbers intact.

    C/C++ and Kotlin share both comment forms, and the rules below must not
    mistake a commented-out mention for a live reference. String and character
    literals are tracked so a `//` inside a URL does not open a comment.
    """
    out: list[str] = []
    index = 0
    length = len(text)
    while index < length:
        char = text[index]
        if char in "\"'":
            quote = char
            out.append(char)
            index += 1
            while index < length:
                out.append(text[index])
                if text[index] == "\\":
                    index += 1
                    if index < length:
                        out.append(text[index])
                        index += 1
                    continue
                if text[index] == quote:
                    index += 1
                    break
                index += 1
            continue
        if char == "/" and index + 1 < length and text[index + 1] == "/":
            while index < length and text[index] != "\n":
                index += 1
            continue
        if char == "/" and index + 1 < length and text[index + 1] == "*":
            index += 2
            while index + 1 < length and not (text[index] == "*" and text[index + 1] == "/"):
                if text[index] == "\n":
                    out.append("\n")
                index += 1
            index = min(index + 2, length)
            continue
        out.append(char)
        index += 1
    return "".join(out)


def _yaml_section(text: str, path: tuple[str, ...]) -> list[str] | None:
    """Lines under `a:` / `  b:` in a block-style YAML file, or None when absent.

    Only indentation and `- ` sequence markers are interpreted, which is all the
    shipped schemas need; a flow-style or quoted document would need a parser.
    A comment line never ends a section, because the schemas carry column-0
    comments in the middle of a block.
    """
    lines = text.splitlines()
    start, end = 0, len(lines)
    for depth, key in enumerate(path):
        head = "  " * depth + key + ":"
        index = next(
            (
                i
                for i in range(start, end)
                if lines[i].rstrip() == head or lines[i].startswith(head + " ")
            ),
            None,
        )
        if index is None:
            return None
        start = index + 1
        end = len(lines)
        for i in range(start, len(lines)):
            line = lines[i]
            stripped = line.strip()
            if not stripped or stripped.startswith("#"):
                continue
            pad = len(line) - len(line.lstrip(" "))
            if pad > depth * 2 or (pad == depth * 2 and stripped.startswith("-")):
                continue
            end = i
            break
    return lines[start:end]


def _brace_block(text: str, start: int) -> str | None:
    """The brace-balanced body that opens at or after `start`."""
    open_index = text.find("{", start)
    if open_index == -1:
        return None
    depth = 0
    for index in range(open_index, len(text)):
        if text[index] == "{":
            depth += 1
        elif text[index] == "}":
            depth -= 1
            if depth == 0:
                return text[open_index + 1 : index]
    return None


def _kotlin_class_body(text: str, name: str) -> str | None:
    head = re.search(rf"\bclass\s+{re.escape(name)}\b", text)
    return None if head is None else _brace_block(text, head.end())


def _kotlin_function_body(text: str, name: str) -> str | None:
    head = re.search(rf"\bfun\s+{re.escape(name)}\s*\(", text)
    return None if head is None else _brace_block(text, head.end())


# ----------------------------------- R15: dead schema keys stay unread
# `char_grammar/repair_margin` still ships in the schema and `candidate_key_repair`
# survives only as a name inside comments. The 2026-12-04 audit measured 0 C++
# readers for both, so the specs were corrected to stop citing them; a key with no
# reader is inert, and wiring one back up changes the shipped menu without anyone
# re-reading those sentences. The list is data: add a key here when it is retired.
DEAD_SCHEMA_KEYS = ("repair_margin", "candidate_key_repair")
SHARED_SCHEMA_DIR = "app/src/main/assets/shared"
JNI_DIR = "app/src/main/jni"
JNI_SOURCE_SUFFIXES = frozenset(
    {".c", ".cc", ".cpp", ".cxx", ".h", ".hh", ".hpp", ".hxx", ".ipp", ".inc", ".inl", ".cu", ".cuh"}
)


def _declared_schema_keys(root: Path, key: str) -> list[str]:
    """`file:line` for every shared schema that declares `key` as a mapping key."""
    folder = root / SHARED_SCHEMA_DIR
    if not folder.is_dir():
        return []
    pattern = re.compile(rf"^\s*{re.escape(key)}\s*:")
    found = []
    for path in sorted(folder.glob("*.yaml")):
        for number, line in enumerate(_read(path).splitlines(), start=1):
            if line.lstrip().startswith("#"):
                continue
            if pattern.match(line):
                found.append(f"{path.relative_to(root).as_posix()}:{number}")
    return found


def _jni_readers(root: Path) -> dict[str, list[str]]:
    """`key -> [file:line]` for every C/C++ mention of a dead key outside a comment."""
    folder = root / JNI_DIR
    readers: dict[str, list[str]] = {key: [] for key in DEAD_SCHEMA_KEYS}
    if not folder.is_dir():
        return readers
    needles = {
        key: re.compile(rf"(?<![0-9A-Za-z_]){re.escape(key)}(?![0-9A-Za-z_])")
        for key in DEAD_SCHEMA_KEYS
    }
    raw = {key: key.encode("utf-8") for key in DEAD_SCHEMA_KEYS}
    for path in sorted(folder.rglob("*")):
        if path.suffix.lower() not in JNI_SOURCE_SUFFIXES or not path.is_file():
            continue
        try:
            blob = path.read_bytes()
        except OSError:
            continue
        if not any(needle in blob for needle in raw.values()):
            continue
        where = path.relative_to(root).as_posix()
        for number, line in enumerate(_strip_slash_comments(blob.decode("utf-8", "replace")).splitlines(), start=1):
            for key, pattern in needles.items():
                if pattern.search(line):
                    readers[key].append(f"{where}:{number}")
    return readers


def rule_dead_schema_keys(root: Path) -> list[str]:
    """A schema key with no C++ reader must stay without one.

    Replaces the sentence in `docs/specs/long-sentence-correction.md` that asks a
    reader not to score by `char_grammar/repair_margin` any more: the key is still
    declared, so the only thing that keeps it inert is that nothing reads it.
    """
    problems = []
    readers = _jni_readers(root)
    for key in DEAD_SCHEMA_KEYS:
        declared = _declared_schema_keys(root, key)
        where_declared = ", ".join(declared) if declared else "no shared schema declares it"
        for where in readers[key]:
            problems.append(
                f"{where} reads the dead schema key {key!r} (declared at {where_declared});"
                " the key is retired and must not be wired back up"
            )
    return problems


# ------------------------------ R16: JUnit cases reach the platform runner
CANDIDATE_STREAM_TEST = "app/src/test/java/com/liyu/core/CandidateStreamTest.kt"
CANDIDATE_STREAM_CLASS = "CandidateStreamTest"
JUNIT_TEST_RE = re.compile(r"@Test\b(?:\s*@\w+(?:\([^()]*\))?)*\s*fun\s+(\w+)\s*\(")
KOTEST_SPEC_RE = re.compile(r"\bclass\s+(\w+)\s*:\s*\w*Spec\s*\(")
REFLECT_METHODS_RE = re.compile(r"(\w+)::class\.java\.methods")
FILTER_RE = re.compile(r"\.filter\s*\{(.*?)\}", re.S)
ANNOTATION_FILTER_RE = re.compile(r"isAnnotationPresent\s*\(\s*Test::class\.java\s*\)")
EXPLICIT_TEST_RE = re.compile(r"\btest\s*\(\s*\"(\w+)\"\s*\)")


def _kotest_forwarders(root: Path) -> list[tuple[str, str, str]]:
    """(file, class, body) for every Kotest spec under app/src/test that forwards the JUnit class."""
    folder = root / "app" / "src" / "test"
    found = []
    if not folder.is_dir():
        return found
    for path in sorted(folder.rglob("*.kt")):
        text = _strip_slash_comments(_read(path))
        if CANDIDATE_STREAM_CLASS not in text:
            continue
        for match in KOTEST_SPEC_RE.finditer(text):
            body = _kotlin_class_body(text, match.group(1))
            if body is not None and CANDIDATE_STREAM_CLASS in body:
                found.append((path.relative_to(root).as_posix(), match.group(1), body))
    return found


def _forwarded_names(body: str) -> tuple[str, set[str], str]:
    """(mode, names, note) for one Kotest spec body.

    mode "all"     -- the spec reflectively forwards every `@Test` method of the JUnit class
    mode "list"    -- the spec names the cases it forwards
    mode "unknown" -- the mechanism cannot be resolved; `note` says why
    """
    reflection = REFLECT_METHODS_RE.search(body)
    if reflection:
        target = reflection.group(1)
        if target != CANDIDATE_STREAM_CLASS:
            return "unknown", set(), f"it reflects over {target}, not {CANDIDATE_STREAM_CLASS}"
        filters = FILTER_RE.findall(body)
        if len(filters) != 1 or not ANNOTATION_FILTER_RE.search(filters[0]):
            return "unknown", set(), (
                "its reflection filter is not a single `isAnnotationPresent(Test::class.java)`,"
                f" so the forwarded set is {filters or 'empty'}"
            )
        return "all", set(), ""
    names = set(EXPLICIT_TEST_RE.findall(body))
    if names:
        return "list", names, ""
    return "unknown", set(), "it forwards nothing this checker can resolve"


def rule_test_forwarding_parity(root: Path) -> list[str]:
    """Every `@Test` case of CandidateStreamTest is forwarded by a Kotest spec.

    `:app:testDebugUnitTest` runs `useJUnitPlatform()` with no junit-vintage-engine,
    so a case the platform spec stops forwarding is compiled and then never
    executed. The spec used to be a hand-written list; the reflection form that
    replaced it is only as good as the class and the annotation it reflects over.
    """
    path = root / CANDIDATE_STREAM_TEST
    if not path.is_file():
        return [f"{CANDIDATE_STREAM_TEST} is missing"]
    body = _kotlin_class_body(_strip_slash_comments(_read(path)), CANDIDATE_STREAM_CLASS)
    if body is None:
        return [f"{CANDIDATE_STREAM_TEST} has no `class {CANDIDATE_STREAM_CLASS}`"]
    declared = set(JUNIT_TEST_RE.findall(body))
    problems = []
    if not declared:
        problems.append(f"{CANDIDATE_STREAM_TEST}: {CANDIDATE_STREAM_CLASS} declares no @Test method")
    forwarders = _kotest_forwarders(root)
    if not forwarders:
        problems.append(
            f"no Kotest spec under app/src/test forwards {CANDIDATE_STREAM_CLASS};"
            f" its {len(declared)} @Test case(s) would be compiled and never run"
        )
        return problems
    labels = ", ".join(f"{name} in {where}" for where, name, _ in forwarders)
    forwarded: set[str] = set()
    for where, name, spec_body in forwarders:
        mode, names, note = _forwarded_names(spec_body)
        if mode == "unknown":
            problems.append(f"{where}: {name} does not forward {CANDIDATE_STREAM_CLASS}: {note}")
            continue
        forwarded |= declared if mode == "all" else names
    for name in sorted(declared - forwarded):
        problems.append(
            f"{CANDIDATE_STREAM_TEST}: {CANDIDATE_STREAM_CLASS}.{name}() is not forwarded by"
            f" {labels}; :app:testDebugUnitTest has no junit-vintage-engine, so it would never run"
        )
    for name in sorted(forwarded - declared):
        problems.append(
            f"{labels}: forwards {name!r}, which is not a @Test method of {CANDIDATE_STREAM_CLASS}"
        )
    return problems


# --------------------------- R17: schema switches and host mapping agree
SWITCH_SCHEMA = "app/src/main/assets/shared/wanxiang.schema.yaml"
SMART_OPTIONS_OBJECT = "SmartLanguageOptions"
SWITCH_NAME_RE = re.compile(r"(?m)^\s*-\s*name:\s*([^\s#]+)")
RUNTIME_OPTION_ARG_RE = re.compile(r"setRuntimeOption\s*\(\s*([^,\n)]+)")


def _schema_switch_names(root: Path) -> tuple[set[str], str | None]:
    path = root / SWITCH_SCHEMA
    if not path.is_file():
        return set(), f"{SWITCH_SCHEMA} is missing"
    section = _yaml_section(_read(path), ("switches",))
    if section is None:
        return set(), f"{SWITCH_SCHEMA} has no top-level switches: block"
    names = set(SWITCH_NAME_RE.findall("\n".join(section)))
    if not names:
        return set(), f"{SWITCH_SCHEMA} switches: declares no `- name:` entry"
    return names, None


def _smart_options_apply_keys(root: Path) -> tuple[set[str], list[str]]:
    """Literal option keys `SmartLanguageOptions.apply()` pushes.

    `apply()` runs for every schema, so each key it pushes must exist in the
    shipped schema's `switches:`; otherwise librime drops it and the setting is a
    silent no-op. Schema-specific options pushed elsewhere in the file (the
    `zh_simp` / `simplification` / `traditionalization` switch) are out of scope:
    they belong to schemas this repository does not ship.
    """
    folder = root / "app" / "src" / "main" / "java"
    source = where = None
    if folder.is_dir():
        for path in sorted(folder.rglob("*.kt")):
            text = _read(path)
            if re.search(rf"\bobject\s+{SMART_OPTIONS_OBJECT}\b", text):
                source, where = _strip_slash_comments(text), path.relative_to(root).as_posix()
                break
    if source is None:
        return set(), [f"app/src/main/java has no `object {SMART_OPTIONS_OBJECT}`"]
    body = _kotlin_function_body(source, "apply")
    if body is None:
        return set(), [f"{where}: {SMART_OPTIONS_OBJECT} has no apply() function"]
    keys: set[str] = set()
    problems = []
    for argument in RUNTIME_OPTION_ARG_RE.findall(body):
        argument = argument.strip()
        if argument.startswith('"') and argument.endswith('"'):
            keys.add(argument[1:-1])
        # A computed argument (setRuntimeOption(switch.option)) belongs to a schema this
        # repository does not ship, so there is no local `switches:` entry to compare to.
    if not keys and not problems:
        problems.append(f"{where}: apply() pushes no runtime option")
    return keys, problems


def rule_schema_switch_parity(root: Path) -> list[str]:
    """Every option `SmartLanguageOptions.apply()` pushes exists in schema `switches`.

    Replaces the checkable half of C6 in `docs/specs/candidate-caret-touch.md`:
    a key pushed but not declared is dropped by librime without an error, so the
    setting silently does nothing. The other direction (declared but never pushed)
    is legitimate here: the schema also declares core librime options and
    native-only options that no Kotlin code pushes.
    """
    problems = []
    schema_keys, schema_problem = _schema_switch_names(root)
    if schema_problem:
        problems.append(schema_problem)
    apply_keys, apply_problems = _smart_options_apply_keys(root)
    problems.extend(apply_problems)
    if problems:
        return problems
    for key in sorted(apply_keys - schema_keys):
        problems.append(
            f"{SMART_OPTIONS_OBJECT}.apply() pushes {key!r} but {SWITCH_SCHEMA} switches does not declare it"
            " (librime drops undeclared options silently)"
        )
    return problems


# ------------------------------- R18: processor order is load-bearing
NUMBER_MEMORY_PROCESSOR = "liyu_number_memory_processor"
PROCESSOR_ANCHORS = ("speller", "selector")


def rule_number_memory_order(root: Path) -> list[str]:
    """`liyu_number_memory_processor` precedes `speller` and `selector`.

    `engine.cc` breaks out of the processor loop on `kRejected`, and `speller`
    rejects digits outright, so a later position would never see the key. Only a
    comment in the schema said so; this rule is the comment.
    """
    path = root / SWITCH_SCHEMA
    if not path.is_file():
        return [f"{SWITCH_SCHEMA} is missing"]
    section = _yaml_section(_read(path), ("engine", "processors"))
    if section is None:
        return [f"{SWITCH_SCHEMA} has no engine.processors block"]
    order = re.findall(r"(?m)^\s*-\s*([^\s#]+)", "\n".join(section))
    if NUMBER_MEMORY_PROCESSOR not in order:
        return [f"{SWITCH_SCHEMA} engine.processors does not mount {NUMBER_MEMORY_PROCESSOR}"]
    position = order.index(NUMBER_MEMORY_PROCESSOR)
    problems = []
    for anchor in PROCESSOR_ANCHORS:
        if anchor not in order:
            problems.append(
                f"{SWITCH_SCHEMA} engine.processors does not mount {anchor!r};"
                f" the order {NUMBER_MEMORY_PROCESSOR} depends on cannot hold"
            )
            continue
        if position > order.index(anchor):
            problems.append(
                f"{SWITCH_SCHEMA} engine.processors puts {NUMBER_MEMORY_PROCESSOR} at position"
                f" {position + 1}, after {anchor!r} at position {order.index(anchor) + 1};"
                " engine.cc breaks the processor chain on kRejected, so the key never reaches it"
            )
    return problems


# --------------- R19/R20: documented versions are transcriptions of the build
# `docs/BUILD.md` copies compileSdk, the build tools, the wrapper distribution and
# the AGP/Kotlin versions out of the build files; `docs/VALIDATION.md` copies
# versionCode/versionName out of `app/build.gradle.kts`. Both are pure
# transcription, so they drift the first time a build file moves and nothing fails
# when they do. The two rules below compare each transcription with its source.
# Only the items a document actually declares are compared (intersection): a row or
# sentence that is absent is not a violation, but a declared value that disagrees is.
APP_GRADLE = "app/build.gradle.kts"
WRAPPER_PROPERTIES = "gradle/wrapper/gradle-wrapper.properties"
VERSIONS_TOML = "gradle/libs.versions.toml"
BUILD_DOC = "docs/BUILD.md"
VALIDATION_DOC = "docs/VALIDATION.md"
ENVIRONMENT_MARKER = "需要的环境"
ENVIRONMENT_HEADER = "| 组件 | 项目配置 |"
AGP_VERSION_KEY = "androidGradlePlugin"
KOTLIN_VERSION_KEY = "kotlin"
GRADLE_VERSION_KEYS = ("compileSdk", "buildToolsVersion", "versionCode", "versionName")
DISTRIBUTION_URL_RE = re.compile(r"(?m)^[ \t]*distributionUrl[ \t]*=[ \t]*(.+)$")
DISTRIBUTION_ARCHIVE_RE = re.compile(r"gradle-([0-9][0-9A-Za-z.\-]+?)\.zip")
VERSION_TOKEN_RE = re.compile(r"[0-9]+(?:\.[0-9]+)+(?:-[0-9A-Za-z.]+)?")
INT_TOKEN_RE = re.compile(r"[0-9]+")
TOML_SECTION_RE = re.compile(r"^\[([^\]]+)\]$")
TOML_STRING_RE = re.compile(r'^([0-9A-Za-z_.\-]+)[ \t]*=[ \t]*"([^"]*)"[ \t]*$')
VALIDATION_VERSION_CODE_RE = re.compile(r"versionCode[ \t]*=[ \t]*([0-9]+)")
VALIDATION_VERSION_NAME_RE = re.compile(r'versionName[ \t]*=[ \t]*["“]?([0-9A-Za-z._\-]+)')


def _gradle_scalars(root: Path) -> tuple[dict[str, str], str | None]:
    """`key -> value` for the version-bearing scalars of `app/build.gradle.kts`.

    Comments are stripped first so a commented-out `compileSdk = 36` cannot be read
    as the live declaration.
    """
    path = root / APP_GRADLE
    if not path.is_file():
        return {}, f"{APP_GRADLE} is missing"
    text = _strip_slash_comments(_read(path))
    values: dict[str, str] = {}
    for key in GRADLE_VERSION_KEYS:
        match = re.search(
            rf'(?m)^[ \t]*{re.escape(key)}[ \t]*=[ \t]*(?:"([^"]*)"|([0-9]+))[ \t]*$',
            text,
        )
        if match is not None:
            values[key] = match.group(1) if match.group(1) is not None else match.group(2)
    return values, None


def _wrapper_gradle_version(root: Path) -> tuple[str | None, str | None]:
    """The Gradle version the wrapper downloads, parsed out of `distributionUrl`."""
    path = root / WRAPPER_PROPERTIES
    if not path.is_file():
        return None, f"{WRAPPER_PROPERTIES} is missing"
    match = DISTRIBUTION_URL_RE.search(_read(path))
    if match is None:
        return None, f"{WRAPPER_PROPERTIES} has no distributionUrl line"
    url = match.group(1).replace("\\", "")  # .properties escapes the scheme colon
    archive = DISTRIBUTION_ARCHIVE_RE.search(url)
    if archive is None:
        return None, f"{WRAPPER_PROPERTIES} distributionUrl names no gradle-<version>.zip: {url}"
    return re.sub(r"-(?:bin|all)$", "", archive.group(1)), None


def _toml_version(root: Path, key: str) -> tuple[str | None, str | None]:
    """A string entry under `[versions]` in `gradle/libs.versions.toml`."""
    path = root / VERSIONS_TOML
    if not path.is_file():
        return None, f"{VERSIONS_TOML} is missing"
    inside = False
    for line in _read(path).splitlines():
        stripped = line.strip()
        section = TOML_SECTION_RE.match(stripped)
        if section is not None:
            inside = section.group(1) == "versions"
            continue
        if not inside:
            continue
        entry = TOML_STRING_RE.match(stripped)
        if entry is not None and entry.group(1) == key:
            return entry.group(2), None
    return None, f"{VERSIONS_TOML} [versions] declares no {key}"


def _table_cells(line: str) -> list[str]:
    return [cell.strip() for cell in line.strip().strip("|").split("|")]


def _environment_table(root: Path) -> tuple[list[tuple[str, str]], list[str]]:
    """Rows of the `需要的环境` table in `docs/BUILD.md`, as (组件, 项目配置)."""
    path = root / BUILD_DOC
    if not path.is_file():
        return [], [f"{BUILD_DOC} is missing"]
    lines = _read(path).splitlines()
    start = next((index for index, line in enumerate(lines) if ENVIRONMENT_MARKER in line), None)
    if start is None:
        return [], [
            f"{BUILD_DOC} has no 「{ENVIRONMENT_MARKER}」 table; expected a Markdown table headed"
            f" {ENVIRONMENT_HEADER} with rows like `| Android SDK Platform | 37 |`"
        ]
    header = next(
        (index for index in range(start + 1, len(lines)) if lines[index].lstrip().startswith("|")),
        None,
    )
    if header is None:
        return [], [
            f"{BUILD_DOC}: 「{ENVIRONMENT_MARKER}」 is followed by no Markdown table; expected"
            f" {ENVIRONMENT_HEADER} with rows like `| Android SDK Platform | 37 |`"
        ]
    cells = _table_cells(lines[header])
    if len(cells) < 2 or "组件" not in cells[0] or "配置" not in cells[1]:
        return [], [
            f"{BUILD_DOC}:{header + 1} environment table header is {lines[header].strip()!r};"
            f" expected {ENVIRONMENT_HEADER}"
        ]
    rows: list[tuple[str, str]] = []
    body = lines[header + 1 :]
    # A Markdown table's separator row carries no data; skip it only when it really
    # is one, so a table missing its separator still yields its first row.
    if body and all(re.fullmatch(r":?-{1,}:?", cell) for cell in _table_cells(body[0])):
        body = body[1:]
    for line in body:
        if not line.lstrip().startswith("|"):
            break
        cells = _table_cells(line)
        if len(cells) >= 2:
            rows.append((cells[0], cells[1]))
    if not rows:
        return [], [
            f"{BUILD_DOC} 「{ENVIRONMENT_MARKER}」 table has no rows; expected e.g."
            f" {ENVIRONMENT_HEADER} with `| Android SDK Platform | 37 |`"
        ]
    return rows, []


def _environment_row_family(label: str) -> str | None:
    """Which build-config value a `需要的环境` row claims to restate, if any.

    JDK, CPU 架构 and 原生库 carry no value that a build file declares, so they map
    to None and are never compared: the rule checks the intersection of the table
    and the build configuration, not every row.
    """
    lowered = label.lower()
    if "gradle plugin" in lowered or "agp" in lowered or "kotlin" in lowered:
        return "agp-kotlin"
    if "sdk" in lowered and "platform" in lowered:
        return "sdk-platform"
    if "build tools" in lowered or "buildtools" in lowered:
        return "build-tools"
    if lowered.startswith("gradle"):
        return "gradle"
    return None


def _documented_version(cell: str, pattern: re.Pattern[str]) -> str | None:
    match = pattern.search(cell)
    return None if match is None else match.group(0)


def _agp_kotlin_row_problems(
    label: str,
    cell: str,
    agp: str | None,
    kotlin_version: str | None,
    agp_problem: str | None,
    kotlin_problem: str | None,
) -> list[str]:
    tokens = VERSION_TOKEN_RE.findall(cell)
    if len(tokens) < 2:
        return [
            f"{BUILD_DOC} 「{label}」 must declare both versions as `9.4.1 / 2.3.21`; got {cell!r}"
        ]
    problems = []
    for documented, actual, name, unavailable in (
        (tokens[0], agp, AGP_VERSION_KEY, agp_problem),
        (tokens[1], kotlin_version, KOTLIN_VERSION_KEY, kotlin_problem),
    ):
        if actual is None:
            problems.append(
                f"{unavailable or VERSIONS_TOML}; cannot verify {BUILD_DOC} 「{label}」"
            )
        elif documented != actual:
            problems.append(
                f"{BUILD_DOC} 「{label}」 says {documented},"
                f" {VERSIONS_TOML} [versions] {name} = {actual}"
            )
    return problems


def rule_build_version_parity(root: Path) -> list[str]:
    """The `需要的环境` table in `docs/BUILD.md` matches the build configuration.

    Replaces the sentence "这些版本来自项目当前配置" in `docs/BUILD.md`: the table is a
    transcription of `app/build.gradle.kts`, the wrapper properties and
    `gradle/libs.versions.toml`, so the only thing that keeps it true is comparing
    it with those files. A row the table does not declare is not required; a row it
    does declare must agree item by item.
    """
    rows, problems = _environment_table(root)
    if problems:
        return problems
    scalars, scalars_problem = _gradle_scalars(root)
    gradle_version, gradle_problem = _wrapper_gradle_version(root)
    agp_version, agp_problem = _toml_version(root, AGP_VERSION_KEY)
    kotlin_version, kotlin_problem = _toml_version(root, KOTLIN_VERSION_KEY)
    for label, cell in rows:
        family = _environment_row_family(label)
        if family is None:
            continue
        if family == "agp-kotlin":
            problems.extend(
                _agp_kotlin_row_problems(
                    label, cell, agp_version, kotlin_version, agp_problem, kotlin_problem
                )
            )
            continue
        documented = _documented_version(
            cell, INT_TOKEN_RE if family == "sdk-platform" else VERSION_TOKEN_RE
        )
        if documented is None:
            problems.append(f"{BUILD_DOC} 「{label}」 declares no version number: {cell!r}")
            continue
        if family == "sdk-platform":
            actual, source, name, unavailable = scalars.get("compileSdk"), APP_GRADLE, "compileSdk", scalars_problem
        elif family == "build-tools":
            actual, source, name, unavailable = (
                scalars.get("buildToolsVersion"),
                APP_GRADLE,
                "buildToolsVersion",
                scalars_problem,
            )
        else:
            actual, source, name, unavailable = (
                gradle_version,
                WRAPPER_PROPERTIES,
                "distributionUrl",
                gradle_problem,
            )
        if actual is None:
            problems.append(f"{unavailable or source}; cannot verify {BUILD_DOC} 「{label}」")
        elif documented != actual:
            problems.append(f"{BUILD_DOC} 「{label}」 says {documented}, {source} {name} = {actual}")
    return problems


def rule_validation_version_parity(root: Path) -> list[str]:
    """The version declared at the top of `docs/VALIDATION.md` is the built one.

    Replaces the hand-copied `versionCode = 10014` / `versionName = "V1.0.14"` in
    `docs/VALIDATION.md`: a validation record that names a different build than the
    one `app/build.gradle.kts` produces is worse than no record, because the device
    evidence it cites then belongs to another APK.
    """
    path = root / VALIDATION_DOC
    if not path.is_file():
        return [f"{VALIDATION_DOC} is missing"]
    text = _read(path)
    problems: list[str] = []
    declared: dict[str, str] = {}
    for key, pattern, hint in (
        ("versionCode", VALIDATION_VERSION_CODE_RE, "`versionCode = 10014`"),
        ("versionName", VALIDATION_VERSION_NAME_RE, '`versionName = "V1.0.14"`'),
    ):
        match = pattern.search(text)
        if match is None:
            problems.append(
                f"{VALIDATION_DOC} declares no top-of-page {hint}; the record must state"
                " the shipped version"
            )
        else:
            declared[key] = match.group(1)
    scalars, scalars_problem = _gradle_scalars(root)
    if scalars_problem:
        problems.append(scalars_problem)
        return problems
    for key in ("versionCode", "versionName"):
        if key not in declared:
            continue
        actual = scalars.get(key)
        if actual is None:
            problems.append(f"{APP_GRADLE} declares no `{key} = ...`; cannot verify {VALIDATION_DOC}")
        elif declared[key] != actual:
            problems.append(
                f"{VALIDATION_DOC} says {key} = {declared[key]}, {APP_GRADLE} says {key} = {actual}"
            )
    return problems


DOCS_IMAGE_GLOB = "docs/images/*.png"
PUBLICATION_SCRIPT = "scripts/verify-publication.py"


def rule_docs_images_registered(root: Path) -> list[str]:
    """Every image under `docs/images` is named in the publication allow-list.

    `docs/PUBLICATION.md` says images enter the published set only by explicit
    path; the list lives in `verify-publication.py`'s `IMAGES`. A screenshot added
    to `docs/images/` but not to the list is silently dropped from the release,
    and the page keeps pointing at a file users never receive.
    """
    images = sorted(root.glob(DOCS_IMAGE_GLOB))
    script = root / PUBLICATION_SCRIPT
    if not images or not script.is_file():
        return []
    text = _read(script)
    problems = []
    for path in images:
        rel = path.relative_to(root).as_posix()
        if f'"{rel}"' not in text:
            problems.append(
                f"{rel} is not listed in {PUBLICATION_SCRIPT}'s IMAGES;"
                " a published page links it but the release would not carry it"
            )
    return problems


# --------------------- R22-R25: leftovers the prose used to carry by hand
COPY_SUFFIX_RE = re.compile(r"_(?:v\d+|new|fixed|copy|final|old)$")
DP_PAIR_RE = re.compile(r"(\d+(?:\.\d+)?)\s*px\s*[=≈]\s*(\d+(?:\.\d+)?)\s*dp")


def rule_no_doc_copies(root: Path) -> list[str]:
    """`docs/` carries one file per topic, never a `_v2` / `_new` / dated copy.

    `docs/INDEX.md` used to say "the repository only keeps what is currently
    valid"; nothing checked it, and a copy is how two sources of truth start.
    """
    docs = root / "docs"
    if not docs.is_dir():
        return []
    problems = []
    for path in sorted(docs.rglob("*.md")):
        if COPY_SUFFIX_RE.search(path.stem):
            problems.append(
                f"{path.relative_to(root).as_posix()} looks like a copy of another document;"
                " replace the original in place instead of adding a suffix"
            )
    return problems


def rule_validation_dp_arithmetic(root: Path) -> list[str]:
    """`docs/VALIDATION.md`'s px↔dp pairs use the page's own declared scale."""
    path = root / "docs" / "VALIDATION.md"
    if not path.is_file():
        return []
    text = _read(path)
    scale_match = re.search(r"1 dp\s*=\s*(\d+(?:\.\d+)?)\s*px", text)
    if scale_match is None:
        return ["docs/VALIDATION.md declares no `1 dp = N px` scale line"]
    scale = float(scale_match.group(1))
    problems = []
    for px, dp in DP_PAIR_RE.findall(text):
        ratio = float(px) / float(dp)
        if abs(ratio - scale) > 0.06:
            problems.append(
                f"docs/VALIDATION.md: {px} px = {dp} dp implies {ratio:.2f} px/dp,"
                f" but the page declares 1 dp = {scale} px"
            )
    return problems


RULES = [
    Rule("docs-index-completeness", "新增文档后必须在 docs/INDEX.md 补一行", rule_docs_index),
    Rule("readme-boundary", "README 只做对外介绍，构建细节归 docs/BUILD.md", rule_readme_boundary),
    Rule("prebuilt-receipt", "app/prebuilt 的字节与 build-receipt.json 一致", rule_prebuilt_receipt),
    Rule("jni-abi", "com.osfans.trime 包名是随 .so 出货的 JNI ABI", rule_jni_exports),
    Rule("gradle-contract", "正式包 com.liyu.ime、调试后缀 .debug、默认 buildABI=x86_64 且 BUILD_ABI 优先", rule_gradle_contract),
    Rule("assets-checksums", "checksums.json 用相对路径键和 sha256 值", rule_assets_checksums),
    Rule("agent-guide-budget", "根 AGENTS.md 保持精简，且必须点名 scripts/verify.py", rule_agent_guide_budget),
    Rule("spec-claims-verified", "spec 里写行为断言的句子必须指向真正覆盖它的测试", rule_spec_claims_verified),
    Rule("lua-components-retired", "lua-sources 已不参与运行时，出货 schema 不得再挂 lua_* 组件", rule_lua_components_retired),
    Rule("extra-main-flags", "extra_main 是纯词典通道，五项必须全 false 且 strict_spelling", rule_extra_main_flags),
    Rule("specs-carry-evidence", "每份 spec 至少一个 verified-by 指针和一个唯一的 diagnostic 标签", rule_specs_carry_evidence),
    Rule("archive-index-completeness", "新归档必须在 docs/ARCHIVE.md 的现行归档索引补一行", rule_archive_index),
    Rule("scratch-references-annotated", "引用 scratch/ 路径的文档必须同处注明沙盒已清理及归档位置", rule_scratch_references),
    Rule("figure-specs-typed", "每份图的 spec 必须是可渲染的图 spec 或带来源与摘要的截图 spec", rule_figure_specs_typed),
    Rule("dead-schema-keys", "repair_margin / candidate_key_repair 是已退役的 schema 键，不得重新接上读取方", rule_dead_schema_keys),
    Rule("test-forwarding-parity", "CandidateStreamTest 的每个 @Test 都必须被平台 spec 转发，否则编译了也永远不跑", rule_test_forwarding_parity),
    Rule("schema-switch-parity", "schema switches 与 SmartLanguageOptions.apply() 的键必须一致，二者缺一不可", rule_schema_switch_parity),
    Rule("number-memory-order", "liyu_number_memory_processor 必须排在 speller 与 selector 之前", rule_number_memory_order),
    Rule("build-version-parity", "docs/BUILD.md 的「需要的环境」表是构建配置的抄本，声明的每一项都必须与配置一致，取代「这些版本来自项目当前配置」", rule_build_version_parity),
    Rule("validation-version-parity", "docs/VALIDATION.md 顶部声明的 versionCode / versionName 必须与 app/build.gradle.kts 一致，取代手抄的 V1.0.14 版本行", rule_validation_version_parity),
    Rule("no-doc-copies", "docs/ 只留当前有效的一份，不得出现 _v2/_new/日期后缀副本", rule_no_doc_copies),
    Rule("validation-dp-arithmetic", "VALIDATION.md 的 px↔dp 换算必须与页面自己声明的比例一致", rule_validation_dp_arithmetic),
    Rule("docs-images-registered", "docs/images 的每张图都必须出现在 verify-publication.py 的 IMAGES 白名单里", rule_docs_images_registered),
]


def check_root(root: Path) -> list[tuple[str, str]]:
    problems = []
    for rule in RULES:
        for message in rule.check(root):
            problems.append((rule.rule_id, message))
    return problems


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description="Check repository-level rules that replaced prose.")
    parser.add_argument("--root", default=str(DEFAULT_ROOT), help="checkout to check")
    parser.add_argument("--list", action="store_true", help="print rule ids and the prose they replaced")
    args = parser.parse_args(argv)

    if args.list:
        for rule in RULES:
            print(f"{rule.rule_id}\t{rule.prose}")
        return 0

    root = Path(args.root).resolve()
    if not (root / "docs").is_dir():
        print(f"not a repository checkout: {root}", file=sys.stderr)
        return 2
    problems = check_root(root)
    print(f"checked {len(RULES)} rules in {root}")
    if not problems:
        print("OK: every repository rule holds")
        return 0
    print(f"FAILED: {len(problems)} violation(s)", file=sys.stderr)
    for rule_id, message in problems:
        print(f"  [{rule_id}] {message}", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
