#!/usr/bin/env python3
"""Machine-check three architecture invariants that used to live only in prose.

Why: `docs/specs/architecture.md` says the main thread must not call the native
engine and that `RimeDispatcher` is the only entry; `docs/specs/candidate-caret-touch.md`
says offset conversion happens in exactly one place (E4) and that `KeyView.onDraw`
may not do per-frame allocation work (T6). All three were human-review only, and
all three had already drifted (a settings Activity talks to the JNI object
directly, five call sites convert offsets themselves, and the draw-pass rules were
restored by hand). Each check below replaces one of those sentences with code.

The checks are deliberately narrow, because a rule that cries wolf gets deleted:

* `main-thread-rime-call` only looks at files whose *name* marks them as main-thread
  UI (`*Ui.kt`, `*Activity.kt`, `*Fragment.kt`, `*View.kt`) and only flags calls to
  methods that the JNI declaration file really declares as `external`. Calls that
  go through `RimeDaemon` / the facade's suspend API (which wrap `RimeDispatcher`)
  are not reported, and neither are the session lookups (`getFirstSessionOrNull()`),
  which are an in-process locked snapshot rather than a native call; the per-frame
  repetition of those is `ondraw-allocations`' business instead.
* `offset-conversion-single-point` only flags `…toByteArray(...).size` on Kotlin
  strings and `utf8::unchecked::distance()/advance()` in the repository-owned JNI
  bridge. `codePointCount` is *not* flagged: the repository uses it to ask "is this
  one character", which is not an offset conversion.
* `ondraw-allocations` only inspects the literal bodies of `onDraw` functions. It
  reports a preferences lookup/type, an unconditional `contentDescription` write,
  a `setStateDescription` write without a `getStateDescription` guard, more than one
  session lookup, and any session creation. Draw helpers called *from* `onDraw`
  are out of scope on purpose (narrow beats complete here).

Existing violations are recorded in `ACCEPTED` below, one entry per *site* (file +
matched symbol/snippet), so a *new* call in the same file still fails; `--list`
prints every accepted site with its reason and `--strict` disables the baseline.
A normal run stays green on the current checkout and fails on new drift.

Usage:
    python scripts/check-static-invariants.py             # check this checkout
    python scripts/check-static-invariants.py --list      # ids, rules, thresholds, accepted sites
    python scripts/check-static-invariants.py --root DIR  # check another checkout
    python scripts/check-static-invariants.py --strict    # also fail on accepted baseline sites

Exit codes: 0 no new violation, 1 at least one new violation (or a missing tree).
"""

from __future__ import annotations

import argparse
import re
import sys
from dataclasses import dataclass
from pathlib import Path

DEFAULT_ROOT = Path(__file__).resolve().parents[1]

KOTLIN_ROOT = "app/src/main/java"
JNI_BRIDGE_ROOT = "app/src/main/jni/librime_jni"
JNI_DECLARATION_FILE = "app/src/main/java/com/osfans/trime/core/Rime.kt"
NATIVE_CONVERSION_HEADER = "app/src/main/jni/librime_jni/helper-types.h"
KOTLIN_CONVERSION_ANCHOR = "PreeditOffsets"
RIME_TYPES = ("com.osfans.trime.core.Rime", "com.liyu.core.Rime")
MAIN_THREAD_SUFFIXES = ("Ui.kt", "Activity.kt", "Fragment.kt", "View.kt")
# `ensureLoaded()` only runs System.loadLibrary; it touches no engine state.
SAFE_EXTERNALS = frozenset({"ensureLoaded"})
MAX_SESSION_QUERIES_PER_DRAW = 1

IMPORT_RE = re.compile(r"^\s*import\s+([\w.]+)(?:\s+as\s+(\w+))?\s*$")
EXTERNAL_DECL_RE = re.compile(r"\bexternal\s+fun\s+([A-Za-z_][A-Za-z0-9_]*)")
# `receiver.toByteArray(...).size`: the receiver is kept so the site is identifiable.
KOTLIN_BYTE_SIZE_RE = re.compile(
    r"[A-Za-z_][\w]*(?:\.[A-Za-z_][\w]*|\([^()]*\)|\[\d*\])*\.toByteArray\s*\([^()]*\)\s*\.\s*size"
)
NATIVE_CONVERSION_RE = re.compile(r"\butf8::unchecked::(?:distance|advance)\s*\(")
PREFS_LOOKUP_RE = re.compile(r"\bgetSharedPreferences\s*\(")
PREFS_TYPE_RE = re.compile(r"\bSharedPreferences\b")
CONTENT_DESCRIPTION_ASSIGN_RE = re.compile(r"(?<![\w.])contentDescription\s*=(?!=)")
CONTENT_DESCRIPTION_GUARD_RE = re.compile(r"\bcontentDescription\s*[!=]=")
STATE_DESCRIPTION_WRITE_RE = re.compile(r"\bsetStateDescription\s*\(")
STATE_DESCRIPTION_GUARD_RE = re.compile(r"\bgetStateDescription\s*\(")
SESSION_QUERY_RE = re.compile(r"\bgetFirstSessionOrNull\s*\(")
SESSION_CREATE_RE = re.compile(r"\bcreateSession\s*\(")


@dataclass(frozen=True)
class Violation:
    check_id: str
    path: str
    line: int
    site: str
    message: str

    def render(self) -> str:
        return f"{self.path}:{self.line}: [{self.check_id}] {self.message}"


@dataclass(frozen=True)
class Accepted:
    """One pre-existing site the check knows about, with the reason it survives."""

    check_id: str
    path: str
    site: str
    reason: str


@dataclass(frozen=True)
class Check:
    check_id: str
    contract: str
    flags: str
    scope: str
    ignores: str
    threshold: str
    check: object  # Callable[[Path], list[Violation]]


# --------------------------------------------------------------------- helpers
def _read(path: Path) -> str:
    return path.read_text(encoding="utf-8", errors="replace")


def _normalise(expression: str) -> str:
    return re.sub(r"\s+", "", expression.strip())


def _code_lines(text: str):
    """Yield (lineno, line) for lines that carry code, not just commentary."""
    for lineno, line in enumerate(text.splitlines(), start=1):
        stripped = line.strip()
        if not stripped or stripped.startswith(("//", "/*", "*")):
            continue
        yield lineno, line


def _kotlin_files(root: Path):
    base = root / KOTLIN_ROOT
    if not base.is_dir():
        return []
    return sorted(base.rglob("*.kt"))


def _relative(root: Path, path: Path) -> str:
    return path.relative_to(root).as_posix()


def _line_of(text: str, offset: int) -> int:
    return text.count("\n", 0, offset) + 1


def _skip_literal(text: str, index: int) -> int:
    """Return the index just past the string/char literal that starts at `index`."""
    if text.startswith('"""', index):
        end = text.find('"""', index + 3)
        return len(text) if end < 0 else end + 3
    quote = text[index]
    cursor = index + 1
    while cursor < len(text):
        char = text[cursor]
        if char == "\\":
            cursor += 2
            continue
        if char == quote:
            return cursor + 1
        cursor += 1
    return cursor


def _matching(text: str, open_index: int, opener: str, closer: str) -> int:
    """Index of the bracket closing the one at `open_index`, or -1."""
    depth = 0
    cursor = open_index
    while cursor < len(text):
        char = text[cursor]
        if char in "\"'":
            cursor = _skip_literal(text, cursor)
            continue
        if text.startswith("//", cursor):
            newline = text.find("\n", cursor)
            cursor = len(text) if newline < 0 else newline
            continue
        if text.startswith("/*", cursor):
            end = text.find("*/", cursor + 2)
            cursor = len(text) if end < 0 else end + 2
            continue
        if char == opener:
            depth += 1
        elif char == closer:
            depth -= 1
            if depth == 0:
                return cursor
        cursor += 1
    return -1


def _function_bodies(text: str, name: str):
    """Yield (start offset, body text) for every `fun <name>(…) { … }` in `text`."""
    pattern = re.compile(rf"\bfun\s+{re.escape(name)}\s*\(")
    for match in pattern.finditer(text):
        params_open = text.index("(", match.start())
        params_close = _matching(text, params_open, "(", ")")
        if params_close < 0:
            continue
        body_open = text.find("{", params_close)
        if body_open < 0:
            continue
        # An expression-body function (`fun onDraw(c) = …`) has no block and no draw loop code.
        if "=" in text[params_close:body_open]:
            continue
        body_close = _matching(text, body_open, "{", "}")
        if body_close < 0:
            continue
        yield body_open + 1, text[body_open + 1 : body_close]


def _rime_aliases(text: str) -> set[str]:
    aliases: set[str] = set()
    for line in text.splitlines():
        match = IMPORT_RE.match(line)
        if not match:
            continue
        target, alias = match.group(1), match.group(2)
        if target in RIME_TYPES:
            aliases.add(alias or target.rsplit(".", 1)[-1])
    return aliases


def _jni_externals(root: Path) -> tuple[set[str], list[Violation]]:
    """Method names declared `external` by the JNI declaration file."""
    path = root / JNI_DECLARATION_FILE
    check_id = "main-thread-rime-call"
    if not path.is_file():
        return set(), [
            Violation(check_id, JNI_DECLARATION_FILE, 0, "declaration",
                      f"{JNI_DECLARATION_FILE} is missing; the external method list cannot be read")
        ]
    names = set(EXTERNAL_DECL_RE.findall(_read(path)))
    if not names:
        return set(), [
            Violation(check_id, JNI_DECLARATION_FILE, 0, "declaration",
                      f"{JNI_DECLARATION_FILE} declares no `external fun`; the JNI ABI drifted")
        ]
    return names, []


# ------------------------------------------------- R1: main-thread-rime-call
def check_main_thread_rime_calls(root: Path) -> list[Violation]:
    check_id = "main-thread-rime-call"
    if not (root / KOTLIN_ROOT).is_dir():
        return [Violation(check_id, KOTLIN_ROOT, 0, "tree",
                          f"{KOTLIN_ROOT} is missing; main-thread UI code cannot be scanned")]
    externals, problems = _jni_externals(root)
    problems = list(problems)
    if not externals:
        return problems
    externals = {name for name in externals if name not in SAFE_EXTERNALS}
    if not externals:
        return problems
    receivers = set(RIME_TYPES)
    # One alternation per file: compiling the receiver/name pair in the inner loop is
    # what makes a naive scan of ~500 Kotlin files take seconds.
    alternatives = "|".join(re.escape(name) for name in sorted(externals))
    for path in _kotlin_files(root):
        if not path.name.endswith(MAIN_THREAD_SUFFIXES):
            continue
        text = _read(path)
        patterns = {
            receiver: re.compile(rf"\b{re.escape(receiver)}\s*\.\s*({alternatives})\s*\(")
            for receiver in receivers | _rime_aliases(text)
        }
        rel = _relative(root, path)
        for lineno, line in _code_lines(text):
            for receiver, pattern in patterns.items():
                for match in pattern.finditer(line):
                    name = match.group(1)
                    problems.append(
                        Violation(
                            check_id, rel, lineno, name,
                            f"main-thread code calls the JNI entry {receiver}.{name}();"
                            " native work must go through RimeDispatcher (or the facade's suspend API)",
                        )
                    )
    return problems


# ----------------------------------------- R2: offset-conversion-single-point
def _conversion_anchors(root: Path) -> tuple[list[Path], list[Violation]]:
    check_id = "offset-conversion-single-point"
    anchors = []
    for path in _kotlin_files(root):
        if re.search(rf"\bobject\s+{KOTLIN_CONVERSION_ANCHOR}\b", _read(path)):
            anchors.append(path)
    if not anchors:
        return [], [
            Violation(check_id, KOTLIN_ROOT, 0, "anchor",
                      f"no `object {KOTLIN_CONVERSION_ANCHOR}` found; the single conversion point is gone")
        ]
    if len(anchors) > 1:
        return anchors, [
            Violation(check_id, _relative(root, anchors[-1]), 0, "anchor",
                      f"`{KOTLIN_CONVERSION_ANCHOR}` is declared in {len(anchors)} files;"
                      " offset conversion must have exactly one home")
        ]
    return anchors, []


def check_offset_conversion(root: Path) -> list[Violation]:
    check_id = "offset-conversion-single-point"
    if not (root / KOTLIN_ROOT).is_dir():
        return [Violation(check_id, KOTLIN_ROOT, 0, "tree",
                          f"{KOTLIN_ROOT} is missing; offset conversion cannot be scanned")]
    anchors, problems = _conversion_anchors(root)
    problems = list(problems)
    anchor = anchors[0].resolve() if anchors else None
    for path in _kotlin_files(root):
        if anchor is not None and path.resolve() == anchor:
            continue
        text = _read(path)
        rel = _relative(root, path)
        for lineno, line in _code_lines(text):
            for match in KOTLIN_BYTE_SIZE_RE.finditer(line):
                site = _normalise(match.group(0))
                shown = re.sub(r"\s+", " ", match.group(0).strip())
                problems.append(
                    Violation(
                        check_id, rel, lineno, site,
                        f"inline UTF-8/UTF-16 offset conversion `{shown}`;"
                        f" the conversion belongs in {KOTLIN_CONVERSION_ANCHOR}",
                    )
                )
    bridge = root / JNI_BRIDGE_ROOT
    if bridge.is_dir():
        for path in sorted(bridge.rglob("*")):
            if path.suffix not in (".h", ".cc", ".cpp") or not path.is_file():
                continue
            rel = _relative(root, path)
            if rel == NATIVE_CONVERSION_HEADER:
                continue
            text = _read(path)
            for lineno, line in _code_lines(text):
                match = NATIVE_CONVERSION_RE.search(line)
                if match is None:
                    continue
                problems.append(
                    Violation(
                        check_id, rel, lineno, _normalise(match.group(0)),
                        f"inline UTF-8 offset conversion `{match.group(0).strip()}`;"
                        f" the bridge converts in {NATIVE_CONVERSION_HEADER} only",
                    )
                )
    return problems


# ---------------------------------------------- R3: ondraw-allocations
def check_ondraw_allocations(root: Path) -> list[Violation]:
    check_id = "ondraw-allocations"
    if not (root / KOTLIN_ROOT).is_dir():
        return [Violation(check_id, KOTLIN_ROOT, 0, "tree",
                          f"{KOTLIN_ROOT} is missing; draw code cannot be scanned")]
    problems: list[Violation] = []
    for path in _kotlin_files(root):
        text = _read(path)
        rel = _relative(root, path)
        for start, body in _function_bodies(text, "onDraw"):

            for match in PREFS_LOOKUP_RE.finditer(body):
                problems.append(
                    Violation(check_id, rel, _line_of(text, start + match.start()), "getSharedPreferences",
                              "onDraw reads SharedPreferences per frame; hoist the lookup out of the draw pass")
                )
            for match in PREFS_TYPE_RE.finditer(body):
                problems.append(
                    Violation(check_id, rel, _line_of(text, start + match.start()), "SharedPreferences",
                              "onDraw names SharedPreferences per frame; keep one hoisted instance")
                )
            has_description_guard = CONTENT_DESCRIPTION_GUARD_RE.search(body) is not None
            if not has_description_guard:
                for match in CONTENT_DESCRIPTION_ASSIGN_RE.finditer(body):
                    problems.append(
                        Violation(check_id, rel, _line_of(text, start + match.start()), "contentDescription",
                                  "onDraw writes contentDescription on every frame;"
                                  " assign it only when the value changes")
                    )
            has_state_guard = STATE_DESCRIPTION_GUARD_RE.search(body) is not None
            if not has_state_guard:
                for match in STATE_DESCRIPTION_WRITE_RE.finditer(body):
                    problems.append(
                        Violation(check_id, rel, _line_of(text, start + match.start()), "setStateDescription",
                                  "onDraw writes the accessibility state description on every frame;"
                                  " read it first and write only on change")
                    )
            queries = list(SESSION_QUERY_RE.finditer(body))
            for match in queries[MAX_SESSION_QUERIES_PER_DRAW:]:
                problems.append(
                    Violation(check_id, rel, _line_of(text, start + match.start()), "getFirstSessionOrNull",
                              "onDraw queries the Rime session more than"
                              f" {MAX_SESSION_QUERIES_PER_DRAW} time(s) per frame;"
                              " a session query is a synchronised list snapshot")
                )
            for match in SESSION_CREATE_RE.finditer(body):
                problems.append(
                    Violation(check_id, rel, _line_of(text, start + match.start()), "createSession",
                              "onDraw creates a Rime session; session lifecycle belongs to the input queue")
                )
    return problems


CHECKS = (
    Check(
        check_id="main-thread-rime-call",
        contract="docs/specs/architecture.md §五 线程与并发约束（主线程「禁止直接调 JNI」）",
        flags="对 JNI 声明对象或其门面的 external 方法直接调用（NativeRime.<method>() /"
              " com.osfans.trime.core.Rime.<method>() / com.liyu.core.Rime.<method>()）",
        scope=f"{KOTLIN_ROOT} 下文件名以 "
              + " / ".join(suffix.lstrip("*") for suffix in MAIN_THREAD_SUFFIXES)
              + " 结尾的文件",
        ignores="注释行；ensureLoaded()（只加载 .so）；RimeDaemon.getFirstSessionOrNull() 等会话查询"
                "（由 ondraw-allocations 管每帧重复）；Rime.enqueueEditorAction 等消息投递；"
                "非主线程文件（纯数据/引擎/工具类）",
        threshold="0 个未登记的调用点",
        check=check_main_thread_rime_calls,
    ),
    Check(
        check_id="offset-conversion-single-point",
        contract="docs/specs/candidate-caret-touch.md I4/E4（UTF-8 字节、码点、UTF-16 下标只在"
                 f" {KOTLIN_CONVERSION_ANCHOR} 与 helper-types.h 换算）",
        flags="Kotlin 里的 `…toByteArray(...).size`；JNI 桥里的 `utf8::unchecked::distance()/advance()`",
        scope=f"{KOTLIN_ROOT} 下全部 *.kt 与 {JNI_BRIDGE_ROOT} 下仓内自有的 .h/.cc/.cpp",
        ignores=f"声明 `object {KOTLIN_CONVERSION_ANCHOR}` 的文件；{NATIVE_CONVERSION_HEADER}；"
                "`codePointCount` 这类「是否单字符」判断；vendored 的 librime / boost 源码树",
        threshold="0 个未登记的就地换算点",
        check=check_offset_conversion,
    ),
    Check(
        check_id="ondraw-allocations",
        contract="docs/specs/candidate-caret-touch.md T6（onDraw 不得每帧构造 prefs、"
                 "不得每帧写无障碍描述、不得每帧重复查询 Rime 会话）",
        flags="getSharedPreferences( / SharedPreferences 类型；无变更判断的 contentDescription =；"
              f"无 getStateDescription 判断的 setStateDescription(；每帧超过 "
              f"{MAX_SESSION_QUERIES_PER_DRAW} 次 getFirstSessionOrNull(；onDraw 里的 createSession(",
        scope=f"{KOTLIN_ROOT} 下所有名为 onDraw 的函数体（按花括号配对取体）",
        ignores="onDraw 调用的绘制辅助函数（如 drawKey）不在范围内；"
                "上下文里已写「值变了才写」判断的 contentDescription/stateDescription",
        threshold=f"prefs 0 次、会话查询 ≤ {MAX_SESSION_QUERIES_PER_DRAW} 次/帧",
        check=check_ondraw_allocations,
    ),
)

# Pre-existing sites, so the gate starts green and only new drift fails.
# Every entry is printed by `--list` together with its reason; `--strict` fails on
# them, which is how the debt stays visible instead of silently disappearing.
ACCEPTED = (
    Accepted(
        "main-thread-rime-call",
        "app/src/main/java/com/liyu/ime/smart/NumberMemoryActivity.kt",
        "setNumberMemoryDirectory",
        "既有违规：Activity 直接写引擎的数字记忆目录；该组 ABI 没有 RimeDispatcher 入口，登记为待迁移",
    ),
    Accepted(
        "main-thread-rime-call",
        "app/src/main/java/com/liyu/ime/smart/NumberMemoryActivity.kt",
        "listNumberMemory",
        "既有违规：Activity 同步读原生数字记忆文件；登记为待迁移到 IO 线程/分发器",
    ),
    Accepted(
        "main-thread-rime-call",
        "app/src/main/java/com/liyu/ime/smart/NumberMemoryActivity.kt",
        "deleteNumberMemory",
        "既有违规：点击回调里直接调原生删除；登记为待迁移",
    ),
    Accepted(
        "main-thread-rime-call",
        "app/src/main/java/com/liyu/ime/smart/NumberMemoryActivity.kt",
        "clearNumberMemory",
        "既有违规：清空确认里直接调原生；登记为待迁移",
    ),
    Accepted(
        "offset-conversion-single-point",
        "app/src/main/java/com/liyu/core/Rime.kt",
        "input.toByteArray(Charsets.UTF_8).size",
        "既有违规：提交原始输入时自己算 UTF-8 字节 caret；E4 要求改走 PreeditOffsets",
    ),
    Accepted(
        "offset-conversion-single-point",
        "app/src/main/java/com/liyu/core/RimeApi.kt",
        "getRawInput().toByteArray(Charsets.UTF_8).size",
        "既有违规：getRawCaret() 默认实现就地换算；E4 要求改走 PreeditOffsets",
    ),
    Accepted(
        "offset-conversion-single-point",
        "app/src/main/java/com/liyu/ime/smart/CorrectionStyle.kt",
        "original.substring(0,at).toByteArray(Charsets.UTF_8).size",
        "既有违规：纠错标记的 display offset 换算；E4 要求改走 PreeditOffsets",
    ),
    Accepted(
        "offset-conversion-single-point",
        "app/src/main/java/com/liyu/ime/smart/PinyinComposingScrubber.kt",
        "raw.substring(0,cursorIndex).toByteArray(Charsets.UTF_8).size",
        "既有违规：拖动光标时自己算字节 caret；E4 要求改走 PreeditOffsets",
    ),
    Accepted(
        "offset-conversion-single-point",
        "app/src/main/java/com/liyu/ime/smart/SmartKeyboardTouchController.kt",
        "raw.toByteArray(Charsets.UTF_8).size",
        "既有违规：触摸路径夹取字节 caret 时当场换算；E4 要求改走 PreeditOffsets",
    ),
)


# ---------------------------------------------------------------- reporting
def check_root(root: Path) -> list[Violation]:
    violations: list[Violation] = []
    for check in CHECKS:
        violations.extend(check.check(root))
    return violations


def partition(violations: list[Violation]) -> tuple[list[Violation], list[Violation], list[Accepted]]:
    """Split into accepted baseline hits, new violations, and stale baseline entries."""
    remaining = list(ACCEPTED)
    known: list[Violation] = []
    fresh: list[Violation] = []
    for violation in violations:
        match = next(
            (entry for entry in remaining
             if entry.check_id == violation.check_id
             and entry.path == violation.path
             and entry.site == violation.site),
            None,
        )
        if match is None:
            fresh.append(violation)
        else:
            remaining.remove(match)
            known.append(violation)
    return known, fresh, remaining


def _render_accepted(accepted: Accepted) -> str:
    return f"    {accepted.path} site={accepted.site} — {accepted.reason}"


def print_list() -> None:
    for check in CHECKS:
        print(f"{check.check_id}\t{check.contract}")
        print(f"    flags: {check.flags}")
        print(f"    scope: {check.scope}")
        print(f"    ignores: {check.ignores}")
        print(f"    threshold: {check.threshold}")
        entries = [entry for entry in ACCEPTED if entry.check_id == check.check_id]
        print(f"    accepted baseline ({len(entries)}):" + ("" if entries else " none"))
        for entry in entries:
            print(_render_accepted(entry))


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(
        description="Check the static architecture invariants from docs/specs/."
    )
    parser.add_argument("--root", default=str(DEFAULT_ROOT), help="checkout to check")
    parser.add_argument("--list", action="store_true",
                        help="print check ids, what each flags, thresholds and accepted baseline")
    parser.add_argument("--strict", action="store_true",
                        help="also fail on the accepted baseline sites")
    args = parser.parse_args(argv)

    if args.list:
        print_list()
        return 0

    root = Path(args.root).resolve()
    violations = check_root(root)
    known, fresh, stale = partition(violations)

    print(f"checked {len(CHECKS)} static invariants in {root}")
    if known and not args.strict:
        print(f"accepted baseline: {len(known)} pre-existing site(s), see --list")
        for violation in known:
            print(violation.render())
    if stale:
        # A baseline entry that no longer matches is baggage, not a violation: report it
        # so the list gets trimmed, but never fail the gate on a cleanup.
        print(f"stale baseline: {len(stale)} no-longer-matching ACCEPTED entr(y/ies), trim them:")
        for entry in stale:
            print(f"{entry.path} site={entry.site}")
    if args.strict:
        fresh = known + fresh
        known = []
    if not fresh:
        print("OK: no new violation")
        return 0

    print(f"FAILED: {len(fresh)} violation(s)"
          + (" (baseline disabled by --strict)" if args.strict else " (not in the accepted baseline)"),
          file=sys.stderr)
    for violation in fresh:
        print(violation.render(), file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
