#!/usr/bin/env python3
"""Tests for scripts/check-static-invariants.py.

Each rule gets two kinds of case: a throwaway tree that seeds one violation (so the
rule can fail at all), and one that seeds the shapes the rule must *not* report
(the guarded accessibility write, the single session query per draw, the conversion
inside `PreeditOffsets`, …). The narrowness is the contract here: a rule that fires
on the current code shape would be deleted instead of fixed.
"""

from __future__ import annotations

import ast
import contextlib
import importlib.util
import io
import pathlib
import re
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
KOTLIN = "app/src/main/java/com/liyu/ime"
VIOLATION_RE = re.compile(r"^(?P<path>[^:\n]+):(?P<line>\d+): \[(?P<id>[a-z-]+)\] (?P<message>.+)$")


def load_checks():
    spec = importlib.util.spec_from_file_location(
        "check_static_invariants", ROOT / "scripts" / "check-static-invariants.py"
    )
    module = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


checks = load_checks()


def write(root: pathlib.Path, rel: str, text: str) -> pathlib.Path:
    path = root / rel
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")
    return path


def seed_jni_declaration(root: pathlib.Path, names: tuple[str, ...] = ("processRimeKey", "ensureLoaded")) -> None:
    body = "\n".join(f"    external fun {name}()" for name in names)
    write(root, checks.JNI_DECLARATION_FILE, f"internal object Rime {{\n{body}\n}}\n")


def seed_conversion_anchor(root: pathlib.Path) -> None:
    write(
        root,
        f"{KOTLIN}/composition/PreeditUi.kt",
        "internal object PreeditOffsets {\n"
        "    fun bytes(text: CharSequence): Int = text.toString().toByteArray(Charsets.UTF_8).size\n"
        "}\n",
    )


def seed_clean_tree(root: pathlib.Path) -> None:
    """Everything a rule needs to see, with no violation anywhere."""
    seed_jni_declaration(root)
    seed_conversion_anchor(root)


def run_main(argv: list[str]) -> tuple[int, str, str]:
    out, err = io.StringIO(), io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
        code = checks.main(argv)
    return code, out.getvalue(), err.getvalue()


class RepositoryIsCleanTest(unittest.TestCase):
    def test_no_new_violation_in_this_checkout(self):
        known, fresh, stale = checks.partition(checks.check_root(ROOT))
        self.assertEqual([], fresh)
        self.assertEqual([], stale)

    def test_baseline_points_at_real_files(self):
        for entry in checks.ACCEPTED:
            with self.subTest(path=entry.path):
                self.assertTrue((ROOT / entry.path).is_file())

    def test_accepted_sites_still_match_the_code(self):
        """A baseline entry that no longer matches would hide a rewarded fix."""
        known, _, stale = checks.partition(checks.check_root(ROOT))
        self.assertEqual([], stale)
        self.assertEqual(len(checks.ACCEPTED), len(known))

    def test_check_ids_are_unique(self):
        ids = [check.check_id for check in checks.CHECKS]
        self.assertEqual(len(ids), len(set(ids)))

    def test_every_check_documents_its_contract_and_threshold(self):
        for check in checks.CHECKS:
            with self.subTest(check=check.check_id):
                self.assertGreater(len(check.contract), 10)
                self.assertGreater(len(check.flags), 10)
                self.assertGreater(len(check.scope), 10)
                self.assertGreater(len(check.ignores), 10)
                self.assertGreater(len(check.threshold), 5)

    def test_accepted_entries_reference_a_registered_check(self):
        registered = {check.check_id for check in checks.CHECKS}
        for entry in checks.ACCEPTED:
            with self.subTest(site=entry.site):
                self.assertIn(entry.check_id, registered)
                self.assertGreater(len(entry.reason), 5)

    def test_default_run_is_green_and_surfaces_the_baseline(self):
        code, out, _ = run_main(["--root", str(ROOT)])
        self.assertEqual(0, code)
        self.assertIn("OK: no new violation", out)
        self.assertIn(f"accepted baseline: {len(checks.ACCEPTED)}", out)

    def test_strict_run_fails_on_the_baseline(self):
        code, _, err = run_main(["--root", str(ROOT), "--strict"])
        self.assertEqual(1, code)
        self.assertIn("baseline disabled by --strict", err)


class CheckerShapeTest(unittest.TestCase):
    """The checker is code too: a duplicate definition silently shadows a check."""

    def _tree(self) -> ast.Module:
        source = (ROOT / "scripts" / "check-static-invariants.py").read_text(encoding="utf-8")
        return ast.parse(source)

    def test_no_duplicate_top_level_definitions(self):
        names = [node.name for node in self._tree().body if isinstance(node, ast.FunctionDef)]
        duplicates = sorted({name for name in names if names.count(name) > 1})
        self.assertEqual([], duplicates)

    def test_every_rule_function_is_registered(self):
        tree = self._tree()
        defined = {
            node.name
            for node in tree.body
            if isinstance(node, ast.FunctionDef) and node.name.startswith("check_")
        }
        # `check_root` is the dispatcher, not a rule.
        defined.discard("check_root")
        registered = set()
        for node in ast.walk(tree):
            if isinstance(node, ast.Call) and getattr(node.func, "id", "") == "Check":
                for keyword in node.keywords:
                    if keyword.arg == "check" and isinstance(keyword.value, ast.Name):
                        registered.add(keyword.value.id)
        self.assertEqual(set(), defined - registered)
        self.assertEqual(set(), registered - defined)


class MainThreadRimeCallTest(unittest.TestCase):
    def _view(self, root: pathlib.Path, body: str, name: str = "KeyboardView") -> None:
        write(
            root,
            f"{KOTLIN}/keyboard/{name}.kt",
            "import com.osfans.trime.core.Rime as NativeRime\n"
            f"class {name} : View() {{\n{body}\n}}\n",
        )

    def test_direct_jni_call_in_an_activity_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed_jni_declaration(root, ("listNumberMemory",))
            write(root, f"{KOTLIN}/smart/NumberMemoryActivity.kt",
                  "import com.osfans.trime.core.Rime as NativeRime\n"
                  "class NumberMemoryActivity : Activity() {\n"
                  "    override fun onCreate(state: Bundle?) {\n"
                  "        entries(NativeRime.listNumberMemory())\n"
                  "    }\n}\n")
            problems = checks.check_main_thread_rime_calls(root)
            self.assertEqual(1, len(problems))
            self.assertEqual("listNumberMemory", problems[0].site)
            self.assertEqual(4, problems[0].line)

    def test_fully_qualified_call_in_a_view_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed_jni_declaration(root, ("processRimeKey",))
            self._view(root, "    fun press() { com.liyu.core.Rime.processRimeKey(4, 0) }")
            problems = checks.check_main_thread_rime_calls(root)
            self.assertEqual(1, len(problems))
            self.assertEqual("processRimeKey", problems[0].site)

    def test_two_calls_are_both_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed_jni_declaration(root, ("processRimeKey", "exitRime"))
            self._view(root, "    fun press() { NativeRime.processRimeKey(4, 0); NativeRime.exitRime() }")
            problems = checks.check_main_thread_rime_calls(root)
            self.assertEqual({"processRimeKey", "exitRime"}, {item.site for item in problems})

    def test_queue_and_session_shapes_are_not_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed_jni_declaration(root)
            self._view(
                root,
                "    private val rime = RimeDaemon.getFirstSessionOrNull()\n"
                "    fun press() { RimeDaemon.getFirstSessionOrNull()?.runOnReady { it.processKey() } }\n"
                "    fun post() { com.liyu.core.Rime.enqueueEditorAction { } }",
            )
            self.assertEqual([], checks.check_main_thread_rime_calls(root))

    def test_ensure_loaded_is_safe(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed_jni_declaration(root, ("ensureLoaded", "exitRime"))
            self._view(root, "    fun boot() { NativeRime.ensureLoaded() }")
            self.assertEqual([], checks.check_main_thread_rime_calls(root))

    def test_comment_mention_is_not_a_call(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed_jni_declaration(root, ("exitRime",))
            self._view(root, "    // NativeRime.exitRime() must stay on rime-main\n    fun press() = Unit")
            self.assertEqual([], checks.check_main_thread_rime_calls(root))

    def test_non_main_thread_file_is_out_of_scope(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed_jni_declaration(root, ("exitRime",))
            write(root, f"{KOTLIN}/smart/EngineHelper.kt",
                  "import com.osfans.trime.core.Rime as NativeRime\n"
                  "internal object EngineHelper {\n    fun stop() = NativeRime.exitRime()\n}\n")
            self.assertEqual([], checks.check_main_thread_rime_calls(root))

    def test_missing_jni_declaration_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, f"{KOTLIN}/keyboard/KeyboardView.kt", "class KeyboardView\n")
            problems = checks.check_main_thread_rime_calls(root)
            self.assertEqual(1, len(problems))
            self.assertIn(checks.JNI_DECLARATION_FILE, problems[0].path)


class OffsetConversionTest(unittest.TestCase):
    COORDINATE = re.compile(r"\.toByteArray\(.*\)\.size")

    def test_inline_conversion_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed_conversion_anchor(root)
            write(root, f"{KOTLIN}/composition/PreeditTextView.kt",
                  "class PreeditTextView {\n"
                  "    fun caret(text: String, end: Int): Int =\n"
                  "        text.substring(0, end).toByteArray(Charsets.UTF_8).size\n"
                  "}\n")
            problems = checks.check_offset_conversion(root)
            self.assertEqual(1, len(problems))
            self.assertIn("substring", problems[0].site)
            self.assertEqual(3, problems[0].line)

    def test_conversion_inside_the_anchor_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            seed_conversion_anchor(pathlib.Path(folder))
            self.assertEqual([], checks.check_offset_conversion(pathlib.Path(folder)))

    def test_two_anchors_are_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed_conversion_anchor(root)
            write(root, f"{KOTLIN}/composition/OtherOffsets.kt",
                  "internal object PreeditOffsets {\n    fun again() = 0\n}\n")
            problems = checks.check_offset_conversion(root)
            self.assertTrue(any("exactly one home" in item.message for item in problems))

    def test_missing_anchor_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, f"{KOTLIN}/composition/PreeditTextView.kt", "class PreeditTextView\n")
            problems = checks.check_offset_conversion(root)
            self.assertEqual(1, len(problems))
            self.assertIn("PreeditOffsets", problems[0].message)

    def test_code_point_counting_is_not_a_conversion(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed_conversion_anchor(root)
            write(root, f"{KOTLIN}/smart/KeyBindingHint.kt",
                  "internal object KeyBindingHint {\n"
                  "    fun single(text: String) = text.codePointCount(0, text.length) == 1\n"
                  "}\n")
            self.assertEqual([], checks.check_offset_conversion(root))

    def test_native_conversion_outside_the_header_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed_conversion_anchor(root)
            write(root, "app/src/main/jni/librime_jni/objconv.h",
                  "inline int caret(const char* t, int bytes) {\n"
                  "  return static_cast<int>(utf8::unchecked::distance(t, t + bytes));\n}\n")
            problems = checks.check_offset_conversion(root)
            self.assertEqual(1, len(problems))
            self.assertEqual("app/src/main/jni/librime_jni/objconv.h", problems[0].path)

    def test_native_conversion_inside_the_header_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed_conversion_anchor(root)
            write(root, checks.NATIVE_CONVERSION_HEADER,
                  "static inline int distance(const char* s, const char* e) {\n"
                  "  return static_cast<int>(utf8::unchecked::distance(s, e));\n}\n")
            self.assertEqual([], checks.check_offset_conversion(root))

    def test_vendored_librime_tree_is_out_of_scope(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed_conversion_anchor(root)
            write(root, "app/src/main/jni/librime/src/rime/gear/single_char_filter.cc",
                  "int n = utf8::unchecked::distance(text.c_str(), text.c_str() + text.length());\n")
            self.assertEqual([], checks.check_offset_conversion(root))


class OnDrawAllocationsTest(unittest.TestCase):
    def _draw(self, root: pathlib.Path, body: str) -> None:
        write(
            root,
            f"{KOTLIN}/keyboard/KeyView.kt",
            "class KeyView : View() {\n"
            "    override fun onDraw(canvas: Canvas) {\n"
            f"{body}\n"
            "    }\n}\n",
        )

    def test_preferences_lookup_per_frame_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._draw(root, '        val prefs = context.getSharedPreferences("smart", 0)')
            problems = checks.check_ondraw_allocations(root)
            self.assertEqual(["getSharedPreferences"], [item.site for item in problems])

    def test_preferences_type_per_frame_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._draw(root, "        val prefs: SharedPreferences = load()")
            problems = checks.check_ondraw_allocations(root)
            self.assertEqual(["SharedPreferences"], [item.site for item in problems])

    def test_unconditional_content_description_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._draw(root, "        contentDescription = label")
            problems = checks.check_ondraw_allocations(root)
            self.assertEqual(["contentDescription"], [item.site for item in problems])

    def test_guarded_content_description_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._draw(root, "        if (contentDescription != label) contentDescription = label")
            self.assertEqual([], checks.check_ondraw_allocations(root))

    def test_state_description_without_a_guard_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._draw(root, "        ViewCompat.setStateDescription(this, hint)")
            problems = checks.check_ondraw_allocations(root)
            self.assertEqual(["setStateDescription"], [item.site for item in problems])

    def test_state_description_with_a_guard_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._draw(
                root,
                "        if (ViewCompat.getStateDescription(this) != hint) {\n"
                "            ViewCompat.setStateDescription(this, hint)\n"
                "        }",
            )
            self.assertEqual([], checks.check_ondraw_allocations(root))

    def test_one_session_query_per_frame_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._draw(
                root,
                "        val session = RimeDaemon.getFirstSessionOrNull()\n"
                "        val ascii = session?.run { statusCached.isAsciiMode } == true",
            )
            self.assertEqual([], checks.check_ondraw_allocations(root))

    def test_repeated_session_query_is_reported_once(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._draw(
                root,
                "        val a = RimeDaemon.getFirstSessionOrNull()\n"
                "        val b = RimeDaemon.getFirstSessionOrNull()",
            )
            problems = checks.check_ondraw_allocations(root)
            self.assertEqual(1, len(problems))
            self.assertEqual("getFirstSessionOrNull", problems[0].site)
            self.assertEqual(4, problems[0].line)

    def test_session_creation_inside_draw_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._draw(root, '        val session = RimeDaemon.createSession("draw")')
            problems = checks.check_ondraw_allocations(root)
            self.assertEqual(["createSession"], [item.site for item in problems])

    def test_draw_helpers_are_out_of_scope(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(
                root,
                f"{KOTLIN}/smart/SmartKeyboardPreview.kt",
                "class SmartKeyboardPreview : View() {\n"
                "    override fun onDraw(canvas: Canvas) { drawKey(canvas, \"space\") }\n"
                "    private fun drawKey(canvas: Canvas, key: String) {\n"
                "        if (key == \"space\") {\n"
                "            com.liyu.daemon.RimeDaemon.getFirstSessionOrNull()\n"
                "            com.liyu.daemon.RimeDaemon.getFirstSessionOrNull()\n"
                "        }\n"
                "    }\n}\n",
            )
            self.assertEqual([], checks.check_ondraw_allocations(root))

    def test_well_behaved_draw_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._draw(
                root,
                "        val session = RimeDaemon.getFirstSessionOrNull()\n"
                "        val ascii = session?.run { statusCached.isAsciiMode } == true\n"
                "        if (contentDescription != label) contentDescription = label\n"
                "        if (ViewCompat.getStateDescription(this) != hint) {\n"
                "            ViewCompat.setStateDescription(this, hint)\n"
                "        }",
            )
            self.assertEqual([], checks.check_ondraw_allocations(root))


class BaselineScopeTest(unittest.TestCase):
    """The baseline is per site, so new drift inside an accepted file still fails."""

    def test_new_site_in_an_accepted_file_is_reported(self):
        entry = checks.ACCEPTED[0]
        violation = checks.Violation(entry.check_id, entry.path, 1, "syncNumberMemory", "new call")
        known, fresh, _ = checks.partition([violation])
        self.assertEqual([], known)
        self.assertEqual([violation], fresh)

    def test_an_accepted_site_is_matched_only_once(self):
        entry = checks.ACCEPTED[0]
        violation = checks.Violation(entry.check_id, entry.path, 1, entry.site, "same site twice")
        known, fresh, _ = checks.partition([violation, violation])
        self.assertEqual(1, len(known))
        self.assertEqual(1, len(fresh))


class CommandLineTest(unittest.TestCase):
    def test_list_prints_every_id_rule_and_baseline(self):
        code, out, _ = run_main(["--list"])
        self.assertEqual(0, code)
        for check in checks.CHECKS:
            self.assertIn(check.check_id, out)
            self.assertIn(check.threshold, out)
        self.assertIn("accepted baseline (", out)

    def test_new_violation_fails_with_the_required_format(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed_clean_tree(root)
            write(
                root,
                f"{KOTLIN}/keyboard/KeyView.kt",
                "import com.osfans.trime.core.Rime as NativeRime\n"
                "class KeyView : View() {\n"
                "    fun press() = NativeRime.processRimeKey(4, 0)\n}\n",
            )
            code, out, err = run_main(["--root", str(root)])
            self.assertEqual(1, code)
            self.assertNotIn("accepted baseline", out)  # no baseline entry matched this tree
            line = next(item for item in err.splitlines() if "main-thread-rime-call" in item)
            match = VIOLATION_RE.match(line.strip())
            self.assertIsNotNone(match, line)
            self.assertEqual("main-thread-rime-call", match.group("id"))
            self.assertEqual(f"{KOTLIN}/keyboard/KeyView.kt", match.group("path"))
            self.assertNotIn(str(root), line)  # the violation line carries a repo-relative path

    def test_clean_fixture_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            seed_clean_tree(root)
            code, out, _ = run_main(["--root", str(root)])
            self.assertEqual(0, code)
            self.assertIn("OK: no new violation", out)

    def test_missing_kotlin_tree_is_a_violation_not_a_crash(self):
        with tempfile.TemporaryDirectory() as folder:
            code, _, err = run_main(["--root", folder])
            self.assertEqual(1, code)
            self.assertIn("app/src/main/java", err)


if __name__ == "__main__":
    unittest.main()
