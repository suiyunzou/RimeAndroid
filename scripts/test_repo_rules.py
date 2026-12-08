#!/usr/bin/env python3
"""Tests for scripts/check-repo-rules.py.

Each test seeds one violation in a throwaway tree and asserts the matching rule
reports it. That keeps the rules honest: a rule that cannot fail is worse than no
rule, because it reads like a guarantee.
"""

from __future__ import annotations

import ast
import importlib.util
import json
import pathlib
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]


def load_rules():
    spec = importlib.util.spec_from_file_location("check_repo_rules", ROOT / "scripts" / "check-repo-rules.py")
    module = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


rules = load_rules()


def write(root: pathlib.Path, rel: str, text: str) -> pathlib.Path:
    path = root / rel
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")
    return path


class RepositoryIsCleanTest(unittest.TestCase):
    def test_every_rule_holds_in_this_checkout(self):
        self.assertEqual([], rules.check_root(ROOT))

    def test_rule_ids_are_unique(self):
        ids = [rule.rule_id for rule in rules.RULES]
        self.assertEqual(len(ids), len(set(ids)))

    def test_every_rule_states_the_prose_it_replaced(self):
        for rule in rules.RULES:
            with self.subTest(rule=rule.rule_id):
                self.assertGreater(len(rule.prose), 8)


class DocsIndexTest(unittest.TestCase):
    def test_orphan_document_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "docs/INDEX.md", "# index\n")
            write(root, "docs/specs/orphan.md", "# orphan\n")
            problems = rules.rule_docs_index(root)
            self.assertEqual(1, len(problems))
            self.assertIn("docs/specs/orphan.md", problems[0])

    def test_indexed_document_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "docs/INDEX.md", "| x | [`specs/kept.md`](specs/kept.md) |\n")
            write(root, "docs/specs/kept.md", "# kept\n")
            self.assertEqual([], rules.rule_docs_index(root))


class ReadmeBoundaryTest(unittest.TestCase):
    def test_build_internals_are_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "README.md", "see docs/BUILD.md\n\n```sh\nBUILD_ABI=arm64-v8a ./gradlew\n```\n")
            problems = rules.rule_readme_boundary(root)
            self.assertTrue(any("BUILD_ABI" in item for item in problems))

    def test_missing_build_link_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "README.md", "# project\n")
            problems = rules.rule_readme_boundary(root)
            self.assertTrue(any("docs/BUILD.md" in item for item in problems))


class PrebuiltReceiptTest(unittest.TestCase):
    def _tree(self, root: pathlib.Path, digest: str, size: int, abis=("arm64-v8a", "x86_64")):
        libraries = []
        for abi in abis:
            rel = f"app/prebuilt/{abi}/librime_jni.so"
            write(root, rel, "x" * size)
            libraries.append({"abi": abi, "path": rel, "size": size, "sha256": digest})
        write(root, "app/prebuilt/build-receipt.json", json.dumps({"libraries": libraries}))

    def test_matching_bytes_pass(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            digest = rules.hashlib.sha256(b"x" * 4).hexdigest()
            self._tree(root, digest, 4)
            self.assertEqual([], rules.rule_prebuilt_receipt(root))

    def test_stale_hash_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._tree(root, "0" * 64, 4)
            problems = rules.rule_prebuilt_receipt(root)
            self.assertTrue(any("sha256" in item for item in problems))

    def test_missing_abi_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            digest = rules.hashlib.sha256(b"x" * 4).hexdigest()
            self._tree(root, digest, 4, abis=("x86_64",))
            problems = rules.rule_prebuilt_receipt(root)
            self.assertTrue(any("arm64-v8a" in item for item in problems))


class JniAbiTest(unittest.TestCase):
    def test_non_elf_payload_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "app/prebuilt/x86_64/librime_jni.so", "not an elf")
            write(root, "app/prebuilt/build-receipt.json", json.dumps({"libraries": [
                {"abi": "x86_64", "path": "app/prebuilt/x86_64/librime_jni.so", "jniExports": 53},
            ]}))
            problems = rules.rule_jni_exports(root)
            self.assertTrue(any("dynamic symbols" in item for item in problems))


class GradleContractTest(unittest.TestCase):
    def _tree(self, root: pathlib.Path, *, application_id: str = "com.liyu.ime", abi: str = "x86_64",
              env_first: str = 'envOrPropOrNull("BUILD_ABI", "buildABI")'):
        write(root, "app/build.gradle.kts",
              f'android {{\n  namespace = "com.liyu.ime"\n  defaultConfig {{\n'
              f'    applicationId = "{application_id}"\n  }}\n  buildTypes {{\n'
              f'    debug {{\n      applicationIdSuffix = ".debug"\n    }}\n  }}\n}}\n')
        write(root, "gradle.properties",
              f"buildABI={abi}\norg.gradle.jvmargs={' '.join(rules.GRADLE_JVMARGS)}\n")
        write(root, "build-logic/convention/src/main/kotlin/ProjectExtensions.kt", f"val x = {env_first}\n")

    def test_dropped_jvm_tuning_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._tree(root)
            write(root, "gradle.properties", "buildABI=x86_64\n")
            problems = rules.rule_gradle_contract(root)
            self.assertTrue(any("-Xmx4096M" in item for item in problems))

    def test_matching_contract_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._tree(root)
            self.assertEqual([], rules.rule_gradle_contract(root))

    def test_changed_application_id_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._tree(root, application_id="com.example.other")
            problems = rules.rule_gradle_contract(root)
            self.assertTrue(any("applicationId" in item for item in problems))

    def test_property_priority_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._tree(root, env_first='envOrPropOrNull("buildABI", "BUILD_ABI")')
            problems = rules.rule_gradle_contract(root)
            self.assertTrue(any("BUILD_ABI" in item for item in problems))

    def test_non_default_abi_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._tree(root, abi="arm64-v8a")
            problems = rules.rule_gradle_contract(root)
            self.assertTrue(any("buildABI" in item for item in problems))


class AssetsChecksumsTest(unittest.TestCase):
    def test_absent_file_is_skipped(self):
        with tempfile.TemporaryDirectory() as folder:
            self.assertEqual([], rules.rule_assets_checksums(pathlib.Path(folder)))

    def test_absolute_key_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "app/src/main/assets/checksums.json",
                  json.dumps({"files": {"/abs.yaml": "0" * 64}}))
            problems = rules.rule_assets_checksums(root)
            self.assertTrue(any("relative" in item for item in problems))

    def test_non_sha_value_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "app/src/main/assets/checksums.json",
                  json.dumps({"files": {"shared/a.yaml": "abc"}}))
            problems = rules.rule_assets_checksums(root)
            self.assertTrue(any("sha256" in item for item in problems))


class AgentGuideBudgetTest(unittest.TestCase):
    def test_missing_guide_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            problems = rules.rule_agent_guide_budget(pathlib.Path(folder))
            self.assertTrue(any("missing" in item for item in problems))

    def test_guide_within_budget_and_naming_the_check_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "AGENTS.md", "# rules\n\n跑 `python scripts/verify.py`。\n")
            self.assertEqual([], rules.rule_agent_guide_budget(root))

    def test_guide_over_budget_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            filler = "x" * (rules.AGENT_GUIDE_BUDGET + 1)
            write(root, "AGENTS.md", f"# rules\n\nscripts/verify.py\n\n{filler}\n")
            problems = rules.rule_agent_guide_budget(root)
            self.assertTrue(any("budget" in item for item in problems))

    def test_guide_without_the_check_entry_point_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "AGENTS.md", "# rules\n\n人工跑测试。\n")
            problems = rules.rule_agent_guide_budget(root)
            self.assertTrue(any("scripts/verify.py" in item for item in problems))


class SpecClaimsVerifiedTest(unittest.TestCase):
    def _tree(self, root: pathlib.Path, marker: str, test_body: str | None = None) -> None:
        write(root, "docs/specs/demo.md", f"# demo\n\n断言一句。\n\n{marker}\n")
        if test_body is not None:
            write(root, "app/src/test/DemoTest.kt", test_body)

    def test_resolving_pointer_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._tree(root, "<!-- verified-by: app/src/test/DemoTest.kt#namedCase -->",
                       "class DemoTest { @Test fun namedCase() {} }\n")
            self.assertEqual([], rules.rule_spec_claims_verified(root))

    def test_missing_target_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._tree(root, "<!-- verified-by: app/src/test/Gone.kt#namedCase -->")
            problems = rules.rule_spec_claims_verified(root)
            self.assertTrue(any("does not exist" in item for item in problems))

    def test_target_outside_test_roots_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._tree(root, "<!-- verified-by: docs/specs/other.md -->")
            problems = rules.rule_spec_claims_verified(root)
            self.assertTrue(any("must point inside" in item for item in problems))

    def test_stale_symbol_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._tree(root, "<!-- verified-by: app/src/test/DemoTest.kt#renamedAway -->",
                       "class DemoTest { @Test fun namedCase() {} }\n")
            problems = rules.rule_spec_claims_verified(root)
            self.assertTrue(any("renamedAway" in item for item in problems))

    def test_pointer_without_symbol_only_needs_the_file(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._tree(root, "<!-- verified-by: app/src/test/DemoTest.kt -->",
                       "class DemoTest {}\n")
            self.assertEqual([], rules.rule_spec_claims_verified(root))

    def test_marker_quoted_in_a_code_span_documents_the_format(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._tree(root, "格式：`<!-- verified-by: app/src/test/Gone.kt#any -->`")
            self.assertEqual([], rules.rule_spec_claims_verified(root))


class LuaComponentsRetiredTest(unittest.TestCase):
    def test_mounted_lua_translator_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "app/src/main/assets/shared/demo.schema.yaml",
                  "engine:\n  translators:\n  - lua_translator@*clean_short_correction\n")
            problems = rules.rule_lua_components_retired(root)
            self.assertTrue(any("lua_translator" in item for item in problems))

    def test_mounted_lua_filter_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "app/src/main/assets/shared/demo.schema.yaml",
                  "engine:\n  filters:\n  - lua_filter@*emoji_gate\n")
            problems = rules.rule_lua_components_retired(root)
            self.assertTrue(any("lua_filter" in item for item in problems))

    def test_native_only_schema_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "app/src/main/assets/shared/demo.schema.yaml",
                  "engine:\n  filters:\n  - liyu_emoji_gate\n")
            self.assertEqual([], rules.rule_lua_components_retired(root))

    def test_mentions_outside_a_mount_are_not_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "app/src/main/assets/shared/demo.schema.yaml",
                  "# lua_filter@*emoji_gate is the retired predecessor\nengine:\n  filters:\n  - liyu_emoji_gate\n")
            self.assertEqual([], rules.rule_lua_components_retired(root))


class ExtraMainFlagsTest(unittest.TestCase):
    def _schema(self, body: str) -> pathlib.Path:
        folder = tempfile.mkdtemp()
        root = pathlib.Path(folder)
        write(root, "app/src/main/assets/shared/wanxiang.schema.yaml", body)
        return root

    def _block(self, *, sentence: str = "false", strict: str = "true") -> str:
        return (
            "extra_main:\n"
            "  enable_completion: false\n"
            "  enable_word_completion: false\n"
            "  enable_correction: false\n"
            f"  enable_sentence: {sentence}\n"
            "  enable_user_dict: false\n"
            f"  strict_spelling: {strict}\n"
            "\n"
            "compatibility_main:\n"
            "  enable_sentence: true\n"
        )

    def test_dictionary_only_channel_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            self.assertEqual([], rules.rule_extra_main_flags(self._schema(self._block())))

    def test_sentence_guessing_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            problems = rules.rule_extra_main_flags(self._schema(self._block(sentence="true")))
            self.assertTrue(any("enable_sentence" in item for item in problems))

    def test_loose_spelling_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            problems = rules.rule_extra_main_flags(self._schema(self._block(strict="false")))
            self.assertTrue(any("strict_spelling" in item for item in problems))

    def test_other_presets_do_not_satisfy_the_flags(self):
        """A `true` under a different preset must not be read as extra_main's value."""
        with tempfile.TemporaryDirectory() as folder:
            body = self._block().replace("  enable_sentence: false\n", "")
            problems = rules.rule_extra_main_flags(self._schema(body))
            self.assertTrue(any("enable_sentence" in item for item in problems))


class SpecsCarryEvidenceTest(unittest.TestCase):
    POINTER = "<!-- verified-by: app/src/test/DemoTest.kt#DemoTest -->"

    def _spec(self, body: str) -> pathlib.Path:
        folder = tempfile.mkdtemp()
        root = pathlib.Path(folder)
        write(root, "docs/specs/demo.md", body)
        return root

    def test_complete_header_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = self._spec(f"# demo\n\ndiagnostic: demo.label\n\n{self.POINTER}\n")
            self.assertEqual([], rules.rule_specs_carry_evidence(root))

    def test_missing_diagnostic_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = self._spec(f"# demo\n\n{self.POINTER}\n")
            problems = rules.rule_specs_carry_evidence(root)
            self.assertTrue(any("diagnostic" in item for item in problems))

    def test_missing_verified_by_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = self._spec("# demo\n\ndiagnostic: demo.label\n")
            problems = rules.rule_specs_carry_evidence(root)
            self.assertTrue(any("verified-by" in item for item in problems))

    def test_label_reused_across_specs_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "docs/specs/one.md", f"# one\n\ndiagnostic: shared.label\n\n{self.POINTER}\n")
            write(root, "docs/specs/two.md", f"# two\n\ndiagnostic: shared.label\n\n{self.POINTER}\n")
            problems = rules.rule_specs_carry_evidence(root)
            self.assertTrue(any("shared.label" in item for item in problems))

    def test_inline_mention_does_not_count_as_the_diagnostic_line(self):
        with tempfile.TemporaryDirectory() as folder:
            root = self._spec(f"# demo\n\n设备上用 `diagnostic: demo.label` 观察。\n\n{self.POINTER}\n")
            problems = rules.rule_specs_carry_evidence(root)
            self.assertTrue(any("no `diagnostic" in item for item in problems))

    def test_subdirectory_is_not_a_contract(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "docs/specs/notes/demo/findings.md", "# findings\n")
            self.assertEqual([], rules.rule_specs_carry_evidence(root))


class ArchiveAndScratchTest(unittest.TestCase):
    def test_date_first_archive_row_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "docs/ARCHIVE.md",
                  "| 2026-12-07 审计 | `<资料根>/archives/20261207-audit/` | 证据 | `ARCHIVE-MANIFEST.md` |\n")
            self.assertEqual([], rules.rule_archive_index(root))

    def test_row_without_a_date_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "docs/ARCHIVE.md", "| 审计 | `<资料根>/archives/audit/` | 证据 | - |\n")
            self.assertTrue(rules.rule_archive_index(root))

    def test_impossible_date_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "docs/ARCHIVE.md", "| 2026-13-41 审计 | `<资料根>/archives/audit/` | 证据 | - |\n")
            self.assertTrue(any("not a real day" in item for item in rules.rule_archive_index(root)))

    def test_bare_scratch_reference_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "docs/demo/REPORT.md", "# demo\n\n做法见 `scratch/20261201-demo/tmp/x.py`。\n")
            problems = rules.rule_scratch_references(root)
            self.assertTrue(any("demo" in item for item in problems))

    def test_scratch_reference_with_archive_footer_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "docs/demo/REPORT.md",
                  "# demo\n\n做法见 `scratch/20261201-demo/tmp/x.py`。\n\n> 沙盒说明：已清理，归档位置见 ARCHIVE.md。\n")
            self.assertEqual([], rules.rule_scratch_references(root))

    def test_regenerated_build_output_is_not_a_sandbox(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "app/src/main/assets/association/README.md",
                  "# tool\n\n缓存目录默认 `scratch/association-cache/`。\n")
            self.assertEqual([], rules.rule_scratch_references(root))


class DeadSchemaKeysTest(unittest.TestCase):
    SCHEMA = "app/src/main/assets/shared/demo.schema.yaml"
    JNI = "app/src/main/jni/plugin/reader.cc"

    def test_declared_but_unread_key_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, self.SCHEMA, "char_grammar:\n  repair_margin: 0.5\n")
            write(root, self.JNI, "// repair_margin is retired\nint x = 0;\n")
            self.assertEqual([], rules.rule_dead_schema_keys(root))

    def test_reader_wired_back_up_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, self.SCHEMA, "char_grammar:\n  repair_margin: 0.5\n")
            write(root, self.JNI, 'auto v = config->GetDouble("char_grammar/repair_margin");\n')
            problems = rules.rule_dead_schema_keys(root)
            self.assertTrue(any("repair_margin" in item and "reader.cc" in item for item in problems))

    def test_mentions_inside_a_comment_do_not_count(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, self.JNI, "/* candidate_key_repair was removed */\n// candidate_key_repair\n")
            self.assertEqual([], rules.rule_dead_schema_keys(root))

    def test_absent_tree_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self.assertEqual([], rules.rule_dead_schema_keys(root))


class TestForwardingParityTest(unittest.TestCase):
    JUNIT = "app/src/test/java/com/liyu/core/CandidateStreamTest.kt"
    SPEC = "app/src/test/java/com/liyu/core/CandidateStreamPlatformTest.kt"

    def _junit(self, *names: str) -> str:
        cases = "\n".join(f"    @Test\n    fun {name}() {{}}\n" for name in names)
        return f"class CandidateStreamTest {{\n{cases}}}\n"

    def test_reflection_spec_forwards_every_case(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, self.JUNIT, self._junit("alpha", "beta"))
            write(root, self.SPEC,
                  "class CandidateStreamPlatformTest : FunSpec({\n"
                  "    CandidateStreamTest::class.java.methods\n"
                  "        .filter { it.isAnnotationPresent(Test::class.java) }\n"
                  "        .forEach { test(it.name) { it.invoke(CandidateStreamTest()) } }\n})\n")
            self.assertEqual([], rules.rule_test_forwarding_parity(root))

    def test_missing_case_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, self.JUNIT, self._junit("alpha", "beta"))
            write(root, self.SPEC,
                  "class CandidateStreamPlatformTest : FunSpec({\n"
                  '    test("alpha") { CandidateStreamTest().alpha() }\n})\n')
            problems = rules.rule_test_forwarding_parity(root)
            self.assertTrue(any("beta" in item for item in problems))

    def test_extra_forwarded_name_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, self.JUNIT, self._junit("alpha"))
            write(root, self.SPEC,
                  "class CandidateStreamPlatformTest : FunSpec({\n"
                  '    test("alpha") { CandidateStreamTest().alpha() }\n'
                  '    test("ghost") { }\n})\n')
            problems = rules.rule_test_forwarding_parity(root)
            self.assertTrue(any("ghost" in item for item in problems))

    def test_missing_spec_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, self.JUNIT, self._junit("alpha"))
            problems = rules.rule_test_forwarding_parity(root)
            self.assertTrue(any("never run" in item for item in problems))


class SchemaSwitchParityTest(unittest.TestCase):
    SCHEMA = "app/src/main/assets/shared/wanxiang.schema.yaml"
    OPTIONS = "app/src/main/java/com/liyu/ime/smart/SmartLanguageOptions.kt"

    def _root(self, root: pathlib.Path, *, declared: str, pushed: str) -> None:
        write(root, self.SCHEMA, f"switches:\n{declared}\n")
        write(root, self.OPTIONS,
              "object SmartLanguageOptions {\n"
              f"    suspend fun apply(api: RimeApi, prefs: SmartInputPrefs) {{\n{pushed}\n    }}\n}}\n")

    def test_every_pushed_option_is_declared(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._root(root, declared="- name: emoji\n  reset: 1", pushed='        api.setRuntimeOption("emoji", true)')
            self.assertEqual([], rules.rule_schema_switch_parity(root))

    def test_undeclared_push_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._root(root, declared="- name: emoji", pushed='        api.setRuntimeOption("ghost_option", true)')
            problems = rules.rule_schema_switch_parity(root)
            self.assertTrue(any("ghost_option" in item for item in problems))

    def test_schema_only_switch_is_not_reported(self):
        """The schema also declares core and native-only options; that is legitimate."""
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._root(root, declared="- name: emoji\n- name: ascii_mode",
                       pushed='        api.setRuntimeOption("emoji", true)')
            self.assertEqual([], rules.rule_schema_switch_parity(root))

    def test_computed_argument_is_not_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._root(root, declared="- name: emoji",
                       pushed='        api.setRuntimeOption("emoji", true)\n        api.setRuntimeOption(switch.option, true)')
            self.assertEqual([], rules.rule_schema_switch_parity(root))


class NumberMemoryOrderTest(unittest.TestCase):
    SCHEMA = "app/src/main/assets/shared/wanxiang.schema.yaml"

    def _schema(self, processors: list[str]) -> str:
        rows = "\n".join(f"  - {name}" for name in processors)
        return f"engine:\n  processors:\n{rows}\n"

    def test_processor_before_speller_and_selector_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, self.SCHEMA, self._schema(
                ["liyu_number_memory_processor", "speller", "punctuator", "selector"]))
            self.assertEqual([], rules.rule_number_memory_order(root))

    def test_processor_after_speller_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, self.SCHEMA, self._schema(["speller", "liyu_number_memory_processor", "selector"]))
            problems = rules.rule_number_memory_order(root)
            self.assertTrue(any("speller" in item for item in problems))

    def test_missing_processor_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, self.SCHEMA, self._schema(["speller", "selector"]))
            self.assertTrue(rules.rule_number_memory_order(root))


class BuildVersionParityTest(unittest.TestCase):
    """docs/BUILD.md's 需要的环境 table is a transcription; it must not drift."""

    ROWS = (
        "| JDK | **17**（必须显式设置 `JAVA_HOME`） |\n"
        "| Android SDK Platform | {sdk} |\n"
        "| Android Build Tools | {tools} |\n"
        "| Gradle | {gradle}，由仓库包装器下载 |\n"
        "| Android Gradle Plugin / Kotlin | {agp} / {kotlin} |\n"
        "| CPU 架构 | 支持 arm64-v8a、x86_64 |\n"
    )

    def _build_files(self, root: pathlib.Path, *, with_wrapper: bool = True,
                     with_toml: bool = True) -> None:
        write(root, "app/build.gradle.kts",
              "android {\n"
              '    namespace = "com.liyu.ime"\n'
              "    compileSdk = 37\n"
              '    buildToolsVersion = "36.0.0"\n'
              "    defaultConfig {\n"
              "        versionCode = 10014\n"
              '        versionName = "V1.0.14"\n'
              "    }\n"
              "}\n")
        if with_wrapper:
            write(root, "gradle/wrapper/gradle-wrapper.properties",
                  "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.8.1-bin.zip\n")
        if with_toml:
            write(root, "gradle/libs.versions.toml",
                  '[versions]\nandroidGradlePlugin = "9.4.1"\nkotlin = "2.3.21"\n\n[libraries]\n')

    def _tree(self, root: pathlib.Path, *, sdk: str = "37", tools: str = "36.0.0",
              gradle: str = "9.8.1", agp: str = "9.4.1", kotlin: str = "2.3.21") -> None:
        self._build_files(root)
        rows = self.ROWS.format(sdk=sdk, tools=tools, gradle=gradle, agp=agp, kotlin=kotlin)
        write(root, "docs/BUILD.md",
              f"# 构建说明\n\n需要的环境：\n\n| 组件 | 项目配置 |\n| --- | --- |\n{rows}\n"
              "这些版本来自项目当前配置。\n")

    def test_matching_table_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._tree(root)
            self.assertEqual([], rules.rule_build_version_parity(root))

    def test_sdk_platform_mismatch_reports_both_values(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._tree(root, sdk="38")
            problems = rules.rule_build_version_parity(root)
            self.assertEqual(1, len(problems))
            self.assertIn("38", problems[0])
            self.assertIn("compileSdk = 37", problems[0])
            self.assertIn("docs/BUILD.md", problems[0])

    def test_build_tools_mismatch_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._tree(root, tools="35.0.0")
            problems = rules.rule_build_version_parity(root)
            self.assertTrue(any("35.0.0" in item and "36.0.0" in item for item in problems))

    def test_gradle_wrapper_mismatch_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._tree(root, gradle="9.7.0")
            problems = rules.rule_build_version_parity(root)
            self.assertTrue(
                any("9.7.0" in item and "9.8.1" in item and "gradle-wrapper.properties" in item
                    for item in problems)
            )

    def test_agp_mismatch_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._tree(root, agp="9.3.0")
            problems = rules.rule_build_version_parity(root)
            self.assertTrue(any("9.3.0" in item and "androidGradlePlugin" in item for item in problems))

    def test_kotlin_mismatch_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._tree(root, kotlin="2.2.20")
            problems = rules.rule_build_version_parity(root)
            self.assertTrue(any("2.2.20" in item and "kotlin" in item for item in problems))

    def test_rows_the_table_omits_are_not_required(self):
        """Intersection: only declared rows are compared, so a missing row is fine."""
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._build_files(root, with_wrapper=False, with_toml=False)
            write(root, "docs/BUILD.md",
                  "# 构建说明\n\n需要的环境：\n\n| 组件 | 项目配置 |\n| --- | --- |\n"
                  "| Android SDK Platform | 37 |\n| JDK | **17** |\n")
            self.assertEqual([], rules.rule_build_version_parity(root))

    def test_missing_table_is_reported_with_the_expected_shape(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._build_files(root)
            write(root, "docs/BUILD.md", "# 构建说明\n\n环境按需安装。\n")
            problems = rules.rule_build_version_parity(root)
            self.assertTrue(any("需要的环境" in item for item in problems))
            self.assertTrue(any("组件" in item and "项目配置" in item for item in problems))

    def test_table_without_rows_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._build_files(root)
            write(root, "docs/BUILD.md", "# 构建说明\n\n需要的环境：\n\n| 组件 | 项目配置 |\n| --- | --- |\n")
            self.assertTrue(rules.rule_build_version_parity(root))


class ValidationVersionParityTest(unittest.TestCase):
    """The version line at the top of docs/VALIDATION.md must be the built one."""

    def _tree(self, root: pathlib.Path, *, code: str = "10014", name: str = "V1.0.14",
              body: str | None = None) -> None:
        write(root, "app/build.gradle.kts",
              "android {\n"
              "    defaultConfig {\n"
              "        versionCode = 10014\n"
              '        versionName = "V1.0.14"\n'
              "    }\n"
              "}\n")
        if body is None:
            body = (
                f"# 验证记录\n\n**当前终态：V1.0.14，`versionCode = {code}`。**\n\n"
                f"版本与产物：`versionCode = {code}`、`versionName = \"{name}\"`"
                "（`app/build.gradle.kts`）。\n"
            )
        write(root, "docs/VALIDATION.md", body)

    def test_matching_version_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._tree(root)
            self.assertEqual([], rules.rule_validation_version_parity(root))

    def test_stale_version_code_reports_both_values(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._tree(root, code="10013")
            problems = rules.rule_validation_version_parity(root)
            self.assertEqual(1, len(problems))
            self.assertIn("10013", problems[0])
            self.assertIn("10014", problems[0])
            self.assertIn("app/build.gradle.kts", problems[0])

    def test_stale_version_name_reports_both_values(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._tree(root, name="V1.0.13")
            problems = rules.rule_validation_version_parity(root)
            self.assertTrue(any("V1.0.13" in item and "V1.0.14" in item for item in problems))

    def test_missing_version_name_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            self._tree(root, body="# 验证记录\n\n**当前终态：`versionCode = 10014`。**\n")
            problems = rules.rule_validation_version_parity(root)
            self.assertTrue(any("versionName" in item for item in problems))

    def test_missing_document_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            problems = rules.rule_validation_version_parity(pathlib.Path(folder))
            self.assertTrue(any("docs/VALIDATION.md" in item for item in problems))


class NoDocCopiesTest(unittest.TestCase):
    def test_single_document_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "docs/specs/feature.md", "# feature\n")
            self.assertEqual([], rules.rule_no_doc_copies(root))

    def test_copy_suffix_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "docs/specs/feature_v2.md", "# feature\n")
            problems = rules.rule_no_doc_copies(root)
            self.assertTrue(any("feature_v2.md" in item for item in problems))


class ValidationDpArithmeticTest(unittest.TestCase):
    def test_consistent_pairs_pass(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "docs/VALIDATION.md", "480 dpi ⇒ 1 dp = 3.0 px\n\n672 px = 224 dp、96 px = 32 dp\n")
            self.assertEqual([], rules.rule_validation_dp_arithmetic(root))

    def test_inconsistent_pair_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "docs/VALIDATION.md", "1 dp = 3.0 px\n\n672 px = 300 dp\n")
            problems = rules.rule_validation_dp_arithmetic(root)
            self.assertTrue(any("672 px = 300 dp" in item for item in problems))

    def test_missing_scale_line_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "docs/VALIDATION.md", "672 px = 224 dp\n")
            problems = rules.rule_validation_dp_arithmetic(root)
            self.assertTrue(any("scale line" in item for item in problems))


class DocsImagesRegisteredTest(unittest.TestCase):
    def test_registered_image_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "docs/images/shot.png", "png-placeholder\n")
            write(root, "scripts/verify-publication.py", 'IMAGES = {"docs/images/shot.png"}\n')
            self.assertEqual([], rules.rule_docs_images_registered(root))

    def test_unregistered_image_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "docs/images/shot.png", "png-placeholder\n")
            write(root, "scripts/verify-publication.py", 'IMAGES = set()\n')
            problems = rules.rule_docs_images_registered(root)
            self.assertTrue(any("shot.png" in item for item in problems))

    def test_no_images_or_no_script_passes(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            write(root, "docs/INDEX.md", "# index\n")
            self.assertEqual([], rules.rule_docs_images_registered(root))


class RulesModuleShapeTest(unittest.TestCase):
    """The checker is code too: a duplicate definition silently shadows a rule.

    This audit hit that exact failure: adding two rule blocks left two
    `rule_scratch_references` definitions, so the first one (and the behaviour it
    encoded) was dead while the file still read as if it existed. A duplicate
    top-level definition is now a test failure.
    """

    def _tree(self) -> ast.Module:
        source = (ROOT / "scripts" / "check-repo-rules.py").read_text(encoding="utf-8")
        return ast.parse(source)

    def test_no_duplicate_top_level_definitions(self):
        names = [node.name for node in self._tree().body if isinstance(node, ast.FunctionDef)]
        duplicates = sorted({name for name in names if names.count(name) > 1})
        self.assertEqual([], duplicates)

    def test_every_rule_function_is_registered(self):
        tree = self._tree()
        defined = {node.name for node in tree.body if isinstance(node, ast.FunctionDef) and node.name.startswith("rule_")}
        registered = set()
        for node in ast.walk(tree):
            if isinstance(node, ast.Call) and getattr(node.func, "id", "") == "Rule":
                for argument in node.args:
                    if isinstance(argument, ast.Name):
                        registered.add(argument.id)
        self.assertEqual(set(), defined - registered)
        self.assertEqual(set(), registered - defined)

    def test_rule_functions_are_not_shadowed_by_module_constants(self):
        tree = self._tree()
        functions = {node.name for node in tree.body if isinstance(node, ast.FunctionDef)}
        for node in tree.body:
            if isinstance(node, (ast.Assign, ast.AnnAssign)):
                targets = node.targets if isinstance(node, ast.Assign) else [node.target]
                for target in targets:
                    if isinstance(target, ast.Name):
                        self.assertNotIn(target.id, functions, f"{target.id} shadows a function")


if __name__ == "__main__":
    unittest.main()
