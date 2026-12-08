"""Regression tests for `scripts/accept-device.py`.

The script itself needs a device or emulator; these tests do not. They build the JSON the
probe would produce and check that every criterion judges it the way
`docs/specs/sentence-correction-architecture.md` and `docs/specs/candidate-pool-stream.md`
describe: pass, fail with the measured value in the message, unusable input, and the
exit-3 dirty-configuration guard.
"""

import contextlib
import importlib.util
import io
import json
from pathlib import Path
import tempfile
import unittest


spec = importlib.util.spec_from_file_location(
    "accept_device", Path(__file__).with_name("accept-device.py")
)
accept_device = importlib.util.module_from_spec(spec)
spec.loader.exec_module(accept_device)


FACTORY_CUSTOM = (
    "patch:\n"
    "  grammar/delta_weight: 0.9\n"
    '  "smart_corrector/max_homophones": 12\n'
    "  smart_corrector/max_sentences: 4\n"
)
DIRTY_CUSTOM = "patch:\n  grammar/delta_weight: 0.0\n"
I2_GROUP_ORDER = accept_device.I2_GROUP_ORDER


def tiny_i2_baseline(n=2, top2=2, recall32=2):
    return {group: {"n": n, "top2": top2, "recall32": recall32} for group in I2_GROUP_ORDER}


def i2_groups_from_baseline(drop=None, amount=1):
    """The accepted counts, optionally one group one point under its gate."""
    groups = {group: dict(values) for group, values in accept_device.I2_GROUPS.items()}
    if drop:
        groups[drop]["top2"] -= amount
    return groups


class AcceptDeviceTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.tmp = Path(self._tmp.name)

    def tearDown(self):
        self._tmp.cleanup()

    # -- helpers ---------------------------------------------------------
    def write_json(self, payload, name="input.json"):
        path = self.tmp / name
        path.write_text(json.dumps(payload, ensure_ascii=False), encoding="utf-8")
        return path

    def write_text(self, text, name="input.txt"):
        path = self.tmp / name
        path.write_text(text, encoding="utf-8")
        return path

    def run_cli(self, *argv):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = accept_device.main(list(argv))
        return code, out.getvalue() + err.getvalue()

    def check(self, check_id, payload):
        return self.run_cli("--check", check_id, "--json", str(self.write_json(payload)))

    # -------------------------------------------------------------------
    # config: the device-side acceptance configuration must be factory
    # -------------------------------------------------------------------
    def test_config_clean_without_custom_file(self):
        code, out = self.check(
            "config",
            {"device_custom_yaml": None, "timestamps_wanxiang_custom": 0, "log_delta_weight": 0.9},
        )
        self.assertEqual(0, code, out)
        self.assertIn("[PASS] config", out)

    def test_config_null_only_is_clean(self):
        code, out = self.check("config", {"device_custom_yaml": None})
        self.assertEqual(0, code, out)

    def test_config_override_equal_to_factory_passes_with_note(self):
        code, out = self.run_cli(
            "--check", "config", "--json",
            str(self.write_json({"device_custom_yaml": FACTORY_CUSTOM})),
        )
        self.assertEqual(0, code, out)
        self.assertIn("factory", out)

    def test_config_verbose_lists_details(self):
        code, out = self.run_cli(
            "--check", "config", "--verbose",
            "--json", str(self.write_json({"device_custom_yaml": None})),
        )
        self.assertEqual(0, code, out)
        self.assertIn("no device-side wanxiang.custom.yaml override", out)

    def test_config_non_factory_delta_weight_exits_3_and_prints_raw(self):
        code, out = self.check("config", {"device_custom_yaml": DIRTY_CUSTOM})
        self.assertEqual(3, code, out)
        self.assertIn("grammar/delta_weight: 0.0 overrides factory 0.9", out)
        self.assertIn("--- device wanxiang.custom.yaml (verbatim) ---", out)
        self.assertIn("grammar/delta_weight: 0.0", out)

    def test_config_unknown_override_fails_closed(self):
        code, out = self.check(
            "config", {"device_custom_yaml": "patch:\n  custom/some_knob: 3\n"}
        )
        self.assertEqual(3, code, out)
        self.assertIn("not a documented factory key", out)

    def test_config_nonzero_timestamp_is_dirty(self):
        code, out = self.check(
            "config", {"device_custom_yaml": None, "timestamps_wanxiang_custom": 7}
        )
        self.assertEqual(3, code, out)
        self.assertIn("timestamps/wanxiang.custom is 7, must be 0", out)

    def test_config_log_weight_mismatch_is_dirty(self):
        code, out = self.check(
            "config", {"device_custom_yaml": None, "log_delta_weight": 0.0}
        )
        self.assertEqual(3, code, out)
        self.assertIn("logcat delta_weight=0 differs from factory 0.9", out)

    def test_config_empty_document_is_input_error(self):
        code, out = self.check("config", {})
        self.assertEqual(2, code, out)
        self.assertIn("device_custom_yaml", out)

    def test_config_contradictory_exists_flag_is_input_error(self):
        code, out = self.check(
            "config", {"custom_yaml_exists": False, "device_custom_yaml": DIRTY_CUSTOM}
        )
        self.assertEqual(2, code, out)

    def test_config_exists_true_without_text_is_input_error(self):
        code, out = self.check("config", {"custom_yaml_exists": True})
        self.assertEqual(2, code, out)

    def test_config_file_mode_passes_when_clean(self):
        code, out = self.run_cli(
            "--check", "config", "--file", str(self.write_text("", "wanxiang.custom.yaml"))
        )
        self.assertEqual(0, code, out)

    def test_config_file_mode_dirty_prints_raw_text(self):
        path = self.write_text(DIRTY_CUSTOM, "wanxiang.custom.yaml")
        code, out = self.run_cli("--check", "config", "--file", str(path))
        self.assertEqual(3, code, out)
        self.assertIn("grammar/delta_weight: 0.0", out)

    def test_config_yaml_list_override_fails_closed(self):
        code, out = self.check(
            "config", {"device_custom_yaml": "patch:\n  some/list:\n    - a\n"}
        )
        self.assertEqual(3, code, out)
        self.assertIn("unreadable override", out)

    def test_parse_custom_overrides_flattens_nested_keys(self):
        overrides = accept_device.parse_custom_overrides(
            "patch:\n"
            "  grammar:\n"
            "    delta_weight: 0.9\n"
            "  # comment\n"
            "  smart_corrector/max_sentences: '4'\n"
        )
        self.assertEqual(
            [("grammar/delta_weight", "0.9"), ("smart_corrector/max_sentences", "4")],
            overrides,
        )

    # -------------------------------------------------------------------
    # latency: absolute budget
    # -------------------------------------------------------------------
    def test_latency_pass(self):
        code, out = self.check("latency", {"per_key_ms": [30.0] * 20})
        self.assertEqual(0, code, out)
        self.assertIn("mean 30.00 ms/key (limit 35)", out)

    def test_latency_mean_fail(self):
        code, out = self.check("latency", {"per_key_ms": [40.0] * 20})
        self.assertEqual(1, code, out)
        self.assertIn("mean 40.00 ms/key (limit 35)", out)

    def test_latency_p95_fail(self):
        # accept.ps1's percentile is nearest-rank with banker's rounding, so the extreme
        # top sample needs company before it lands on the p95 index.
        samples = [20.0] * 18 + [200.0] * 2
        code, out = self.check("latency", {"per_key_ms": samples})
        self.assertEqual(1, code, out)
        self.assertIn("p95 200.00 ms/key (limit 90)", out)

    def test_latency_records_mode_divides_by_input_length(self):
        records = [
            {"raw_input": "a" * 10, "typed_ms": 300.0},
            {"input": "b" * 20, "typed_ms": 600.0},
        ]
        code, out = self.check("latency", {"records": records})
        self.assertEqual(0, code, out)
        self.assertIn("mean 30.00 ms/key", out)
        self.assertIn("n=2", out)

    def test_latency_verbose_reports_p50_and_max(self):
        code, out = self.run_cli(
            "--check", "latency", "--verbose",
            "--json", str(self.write_json({"per_key_ms": [10.0, 20.0, 30.0]})),
        )
        self.assertEqual(0, code, out)
        self.assertIn("p50", out)
        self.assertIn("max 30.00", out)

    def test_latency_empty_samples_is_input_error(self):
        code, out = self.check("latency", {"per_key_ms": []})
        self.assertEqual(2, code, out)

    def test_latency_empty_input_is_input_error(self):
        code, out = self.check("latency", {"records": [{"input": "", "typed_ms": 10.0}]})
        self.assertEqual(2, code, out)

    def test_latency_without_samples_key_is_input_error(self):
        code, out = self.check("latency", {"samples": [1.0]})
        self.assertEqual(2, code, out)

    def test_percentile_matches_accept_ps1_rounding(self):
        values = [float(index) for index in range(1, 21)]
        self.assertEqual(19.0, accept_device.percentile(values, 0.95))

    # -------------------------------------------------------------------
    # I1: first candidate must not move
    # -------------------------------------------------------------------
    def _i1_pair(self, pair_id, reference, on, ref_comments=("",), on_comments=("",)):
        return {
            "id": pair_id,
            "reference": {"candidates": reference, "comments": list(ref_comments)},
            "on": {"candidates": on, "comments": list(on_comments)},
        }

    def test_i1_pass(self):
        payload = {
            "pairs": [
                self._i1_pair("a", ["我", "你"], ["我", "他"]),
                self._i1_pair("b", ["你好"], ["你好", "拟好"]),
            ]
        }
        code, out = self.check("I1", payload)
        self.assertEqual(0, code, out)
        self.assertIn("2/2", out)

    def test_i1_first_candidate_moved_fails(self):
        payload = {
            "pairs": [
                self._i1_pair("a", ["我", "你"], ["我", "他"]),
                self._i1_pair("b", ["你好"], ["拟好", "你好"]),
            ]
        }
        code, out = self.check("I1", payload)
        self.assertEqual(1, code, out)
        self.assertIn("moved in 1/2", out)
        self.assertIn("b reference='你好' -> on='拟好'", out)

    def test_i1_on_arm_empty_menu_is_a_mismatch(self):
        payload = {"pairs": [self._i1_pair("a", ["我"], [])]}
        code, out = self.check("I1", payload)
        self.assertEqual(1, code, out)
        self.assertIn("on=None", out)

    def test_i1_reference_arm_with_correction_row_fails(self):
        payload = {
            "pairs": [
                self._i1_pair(
                    "a",
                    ["我"],
                    ["我"],
                    ref_comments=("", "local:correction|wo>wo"),
                )
            ]
        }
        code, out = self.check("I1", payload)
        self.assertEqual(1, code, out)
        self.assertIn("reference-arm menu(s) carry a `local:correction` row: a", out)

    def test_i1_reference_empty_menus_are_excluded(self):
        payload = {
            "pairs": [
                self._i1_pair("a", [], []),
                self._i1_pair("b", [], []),
                self._i1_pair("c", ["我"], ["我"]),
            ]
        }
        code, out = self.check("I1", payload)
        self.assertEqual(0, code, out)
        self.assertIn("1/1", out)
        self.assertIn("excluded: 2", out)

    def test_i1_all_reference_menus_empty_is_input_error(self):
        payload = {"pairs": [self._i1_pair("a", [], [])]}
        code, out = self.check("I1", payload)
        self.assertEqual(2, code, out)

    def test_i1_missing_reference_comments_is_input_error(self):
        payload = {"pairs": [{"id": "a", "reference": {"candidates": ["我"]}, "on": {"candidates": ["我"]}}]}
        code, out = self.check("I1", payload)
        self.assertEqual(2, code, out)
        self.assertIn("comments is missing", out)

    def test_i1_off_alias_is_accepted(self):
        payload = {
            "pairs": [
                {"id": "a", "off": {"candidates": ["我"], "comments": [""]}, "on": {"candidates": ["我"]}}
            ]
        }
        code, out = self.check("I1", payload)
        self.assertEqual(0, code, out)

    # -------------------------------------------------------------------
    # I2: same-population counts per group
    # -------------------------------------------------------------------
    def test_i2_pass_on_acceptance_counts(self):
        code, out = self.check("I2", {"groups": i2_groups_from_baseline()})
        self.assertEqual(0, code, out)
        self.assertIn("[PASS] I2", out)

    def test_i2_top2_drop_fails_with_counts(self):
        code, out = self.check("I2", {"groups": i2_groups_from_baseline("horizontal", 5)})
        self.assertEqual(1, code, out)
        self.assertIn("horizontal top2 84 < 89 (n=200)", out)

    def test_i2_recall32_drop_fails(self):
        groups = i2_groups_from_baseline()
        groups["edit.gateopen"]["recall32"] = 21
        code, out = self.check("I2", {"groups": groups})
        self.assertEqual(1, code, out)
        self.assertIn("edit.gateopen recall32 21 < 22", out)

    def test_i2_population_mismatch_is_input_error(self):
        groups = i2_groups_from_baseline()
        groups["horizontal"]["n"] = 190
        code, out = self.check("I2", {"groups": groups})
        self.assertEqual(2, code, out)
        self.assertIn("different population", out)

    def test_i2_missing_group_is_input_error(self):
        groups = i2_groups_from_baseline()
        del groups["abbrev"]
        code, out = self.check("I2", {"groups": groups})
        self.assertEqual(2, code, out)
        self.assertIn("abbrev", out)

    def test_i2_unknown_group_is_input_error(self):
        groups = i2_groups_from_baseline()
        groups["vertical"] = {"n": 200, "top2": 1, "recall32": 1}
        code, out = self.check("I2", {"groups": groups})
        self.assertEqual(2, code, out)
        self.assertIn("unknown group 'vertical'", out)

    def test_i2_baseline_override_changes_the_gate(self):
        baseline = tiny_i2_baseline(n=2, top2=1, recall32=2)
        payload = {"baseline": baseline, "groups": tiny_i2_baseline(n=2, top2=1, recall32=2)}
        code, out = self.check("I2", payload)
        self.assertEqual(0, code, out)

    def test_i2_verbose_prints_every_group_row(self):
        code, out = self.run_cli(
            "--check", "I2", "--verbose",
            "--json", str(self.write_json({"groups": i2_groups_from_baseline()})),
        )
        self.assertEqual(0, code, out)
        for group in I2_GROUP_ORDER:
            self.assertIn(group, out)

    def test_i2_cases_mode_computes_counts(self):
        baseline = tiny_i2_baseline(n=2, top2=2, recall32=2)
        cases = []
        for group in I2_GROUP_ORDER:
            cases.append({"group": group, "target": "目标", "candidates": ["目标", "x"]})
            cases.append({"group": group, "target": "目标", "candidates": ["x", "目标"]})
        code, out = self.check("I2", {"baseline": baseline, "cases": cases})
        self.assertEqual(0, code, out)
        self.assertIn("[PASS] I2", out)

    def test_i2_cases_mode_counts_a_missed_target(self):
        baseline = tiny_i2_baseline(n=2, top2=1, recall32=1)
        cases = []
        for group in I2_GROUP_ORDER:
            cases.append({"group": group, "target": "目标", "candidates": ["目标", "x"]})
            cases.append({"group": group, "target": "目标", "candidates": ["x", "y"]})
        code, out = self.check("I2", {"baseline": baseline, "cases": cases})
        self.assertEqual(0, code, out)
        baseline["horizontal"]["top2"] = 2
        code, out = self.check("I2", {"baseline": baseline, "cases": cases}, )
        self.assertEqual(1, code, out)
        self.assertIn("horizontal top2 1 < 2", out)

    # -------------------------------------------------------------------
    # I5: translator line count net reduction
    # -------------------------------------------------------------------
    def test_i5_pass_at_threshold(self):
        code, out = self.check("I5", {"translator_lines": 1039})
        self.assertEqual(0, code, out)
        self.assertIn("net -50.0 %", out)

    def test_i5_fail_one_line_over(self):
        code, out = self.check("I5", {"translator_lines": 1040})
        self.assertEqual(1, code, out)
        self.assertIn("1040 lines vs threshold 1039", out)
        self.assertIn("net -50.0 %", out)

    def test_i5_custom_baseline_halves_the_gate(self):
        code, out = self.check("I5", {"translator_lines": 600, "baseline_lines": 1000})
        self.assertEqual(1, code, out)
        self.assertIn("threshold 500", out)

    def test_i5_missing_count_is_input_error(self):
        code, out = self.check("I5", {})
        self.assertEqual(2, code, out)

    def test_i5_zero_count_is_input_error(self):
        code, out = self.check("I5", {"translator_lines": 0})
        self.assertEqual(2, code, out)

    # -------------------------------------------------------------------
    # V3: stream pages vs legacy candidates
    # -------------------------------------------------------------------
    def _v3_case(self, pages, legacy, name="wozhende"):
        return {"input": name, "stream_pages": pages, "legacy_candidates": legacy}

    def _row(self, text, comment="", label="1"):
        return {"text": text, "comment": comment, "label": label}

    def test_v3_pass_flattens_pages_in_order(self):
        payload = {
            "cases": [
                self._v3_case(
                    [[self._row("我", "wo", "1"), self._row("握", "wo", "2")],
                     [self._row("真的", "zhen de", "3")]],
                    [self._row("我", "wo", "1"), self._row("握", "wo", "2"),
                     self._row("真的", "zhen de", "3")],
                )
            ]
        }
        code, out = self.check("V3", payload)
        self.assertEqual(0, code, out)
        self.assertIn("3 candidate rows", out)

    def test_v3_pages_alias_is_accepted(self):
        payload = {
            "cases": [
                {"input": "wo", "pages": [[self._row("我")]], "legacy_candidates": [self._row("我")]}
            ]
        }
        code, out = self.check("V3", payload)
        self.assertEqual(0, code, out)

    def test_v3_order_swap_fails(self):
        payload = {
            "cases": [
                self._v3_case(
                    [[self._row("我", label="1"), self._row("握", label="2")]],
                    [self._row("握", label="1"), self._row("我", label="2")],
                )
            ]
        }
        code, out = self.check("V3", payload)
        self.assertEqual(1, code, out)
        self.assertIn("row 1", out)

    def test_v3_comment_difference_fails(self):
        payload = {
            "cases": [
                self._v3_case([[self._row("我", "wo")]], [self._row("我", "woo")])
            ]
        }
        code, out = self.check("V3", payload)
        self.assertEqual(1, code, out)
        self.assertIn("!=", out)

    def test_v3_label_difference_fails(self):
        payload = {
            "cases": [
                self._v3_case([[self._row("我", label="1")]], [self._row("我", label="2")])
            ]
        }
        code, out = self.check("V3", payload)
        self.assertEqual(1, code, out)

    def test_v3_row_count_mismatch_fails(self):
        payload = {
            "cases": [
                self._v3_case([[self._row("我")]], [self._row("我"), self._row("你", label="2")])
            ]
        }
        code, out = self.check("V3", payload)
        self.assertEqual(1, code, out)
        self.assertIn("row count stream 1 != legacy 2", out)

    def test_v3_missing_label_is_input_error(self):
        payload = {
            "cases": [
                self._v3_case(
                    [[{"text": "我", "comment": ""}]],
                    [self._row("我")],
                )
            ]
        }
        code, out = self.check("V3", payload)
        self.assertEqual(2, code, out)
        self.assertIn("label", out)

    def test_v3_empty_cases_is_input_error(self):
        code, out = self.check("V3", {"cases": []})
        self.assertEqual(2, code, out)

    # -------------------------------------------------------------------
    # probe dump input (--from-logcat)
    # -------------------------------------------------------------------
    def write_dump(self, rows, name="outputs.jsonl"):
        path = self.tmp / name
        path.write_text(
            "\n".join(json.dumps(row, ensure_ascii=False) for row in rows) + "\n",
            encoding="utf-8",
        )
        return path

    def test_from_logcat_i1_pairs_hash_off_ids(self):
        dump = self.write_dump(
            [
                {"id": "SMK-01#on", "input": "bihaoma", "candidates": ["拨号码", "你好吗"],
                 "comments": ["", "local:correction|bi>bo"]},
                {"id": "SMK-01#off", "input": "bihaoma", "candidates": ["拨号码", "比号码"],
                 "comments": ["", ""]},
            ]
        )
        code, out = self.run_cli("--check", "I1", "--from-logcat", str(dump))
        self.assertEqual(0, code, out)
        self.assertIn("1/1", out)

    def test_from_logcat_i1_pairs_dash_off_ids(self):
        dump = self.write_dump(
            [
                {"id": "SMK-02-ON", "input": "woani", "candidates": ["我爱你"],
                 "comments": [""]},
                {"id": "SMK-02-OFF", "input": "woani", "candidates": ["窝那你"],
                 "comments": [""]},
            ]
        )
        code, out = self.run_cli("--check", "I1", "--from-logcat", str(dump))
        self.assertEqual(1, code, out)
        self.assertIn("moved in 1/1", out)

    def test_from_logcat_i1_explicit_arm_field(self):
        dump = self.write_dump(
            [
                {"id": "A", "arm": "on", "candidates": ["我"], "comments": [""]},
                {"id": "B", "arm": "off", "candidates": ["我"], "comments": [""]},
            ]
        )
        # Different base ids: no pair, so the dump cannot judge I1.
        code, out = self.run_cli("--check", "I1", "--from-logcat", str(dump))
        self.assertEqual(2, code, out)
        self.assertIn("no ON/reference pair", out)

    def test_from_logcat_latency_uses_on_rows(self):
        dump = self.write_dump(
            [
                {"id": "P1", "input": "a" * 10, "typed_ms": 200.0},
                {"id": "P2", "input": "b" * 10, "typed_ms": 400.0},
                {"id": "P0#off", "input": "c" * 10, "typed_ms": 9999.0},
            ]
        )
        code, out = self.run_cli("--check", "latency", "--from-logcat", str(dump))
        self.assertEqual(0, code, out)
        self.assertIn("mean 30.00 ms/key", out)
        self.assertIn("n=2", out)

    def test_from_logcat_json_array_is_accepted(self):
        path = self.tmp / "outputs.json"
        path.write_text(
            json.dumps([{"id": "P1", "input": "abcde", "typed_ms": 100.0}]),
            encoding="utf-8",
        )
        code, out = self.run_cli("--check", "latency", "--from-logcat", str(path))
        self.assertEqual(0, code, out)
        self.assertIn("n=1", out)

    def test_from_logcat_malformed_line_is_input_error(self):
        path = self.write_text('{"id": "a"}\nnot json\n', "outputs.jsonl")
        code, out = self.run_cli("--check", "latency", "--from-logcat", str(path))
        self.assertEqual(2, code, out)
        self.assertIn("line 2", out)

    def _acceptance_dump_and_corpus(self):
        rows = []
        corpus_dir = self.tmp / "corpus"
        corpus_dir.mkdir()
        for group, values in accept_device.I2_GROUPS.items():
            prefix = {
                "horizontal": "HORIZ",
                "diagonal": "DIAG",
                "edit": "EDIT",
                "abbrev": "ABBR",
                "horizontal.gateopen": "HORIZG",
                "diagonal.gateopen": "DIAGG",
                "edit.gateopen": "EDITG",
            }[group]
            corpus_lines = []
            for index in range(values["n"]):
                case_id = f"{prefix}-{index:04d}"
                target = f"目标{case_id}"
                corpus_lines.append(json.dumps({"id": case_id, "target": target}))
                rows.append(
                    {
                        "id": case_id,
                        "input": "wozhendexianggaosuni",
                        "typed_ms": 600.0,
                        "candidates": [target, "其他"],
                        "comments": ["", ""],
                    }
                )
            (corpus_dir / f"typo4.{group}.jsonl").write_text(
                "\n".join(corpus_lines) + "\n", encoding="utf-8"
            )
        return self.write_dump(rows, "acceptance.jsonl"), corpus_dir

    def test_from_logcat_i2_with_corpus_directory(self):
        dump, corpus_dir = self._acceptance_dump_and_corpus()
        code, out = self.run_cli(
            "--check", "I2", "--from-logcat", str(dump), "--corpus", str(corpus_dir)
        )
        self.assertEqual(0, code, out)
        self.assertIn("[PASS] I2", out)

    def test_from_logcat_i2_corpus_single_jsonl_file(self):
        dump, _ = self._acceptance_dump_and_corpus()
        prefix = {
            "horizontal": "HORIZ",
            "diagonal": "DIAG",
            "edit": "EDIT",
            "abbrev": "ABBR",
            "horizontal.gateopen": "HORIZG",
            "diagonal.gateopen": "DIAGG",
            "edit.gateopen": "EDITG",
        }
        lines = []
        for group, values in accept_device.I2_GROUPS.items():
            for index in range(values["n"]):
                case_id = f"{prefix[group]}-{index:04d}"
                lines.append(
                    json.dumps(
                        {"id": case_id, "group": group, "target": f"目标{case_id}"},
                        ensure_ascii=False,
                    )
                )
        corpus_path = self.write_text("\n".join(lines) + "\n", "corpus.jsonl")
        code, out = self.run_cli(
            "--check", "I2", "--from-logcat", str(dump), "--corpus", str(corpus_path)
        )
        self.assertEqual(0, code, out)
        self.assertIn("[PASS] I2", out)

    def test_from_logcat_i2_without_corpus_is_input_error(self):
        dump, _ = self._acceptance_dump_and_corpus()
        code, out = self.run_cli("--check", "I2", "--from-logcat", str(dump))
        self.assertEqual(2, code, out)
        self.assertIn("--corpus", out)

    def test_from_logcat_i2_corpus_json_index(self):
        dump, _ = self._acceptance_dump_and_corpus()
        index_path = self.tmp / "corpus.json"
        index_path.write_text(
            json.dumps(
                {
                    "cases": [
                        {
                            "id": f"HORIZ-{index:04d}",
                            "group": "horizontal",
                            "target": f"目标HORIZ-{index:04d}",
                        }
                        for index in range(200)
                    ]
                }
            ),
            encoding="utf-8",
        )
        # Only the horizontal group is indexed, so the other six are missing.
        code, out = self.run_cli(
            "--check", "I2", "--from-logcat", str(dump), "--corpus", str(index_path)
        )
        self.assertEqual(2, code, out)
        self.assertIn("no measurement for", out)

    def test_from_logcat_refuses_v3(self):
        dump = self.write_dump([{"id": "P1", "input": "a", "typed_ms": 1.0}])
        code, out = self.run_cli("--check", "V3", "--from-logcat", str(dump))
        self.assertEqual(2, code, out)
        self.assertIn("does not carry the data V3 needs", out)

    def test_from_logcat_refuses_i5(self):
        dump = self.write_dump([{"id": "P1", "input": "a", "typed_ms": 1.0}])
        code, out = self.run_cli("--check", "I5", "--from-logcat", str(dump))
        self.assertEqual(2, code, out)

    def test_from_logcat_refuses_config(self):
        dump = self.write_dump([{"id": "P1", "input": "a", "typed_ms": 1.0}])
        code, out = self.run_cli("--check", "config", "--from-logcat", str(dump))
        self.assertEqual(2, code, out)

    # -------------------------------------------------------------------
    # dispatch, guards and exit codes
    # -------------------------------------------------------------------
    def test_dirty_config_guard_blocks_other_checks_with_exit_3(self):
        payload = {
            "config": {"device_custom_yaml": DIRTY_CUSTOM},
            "per_key_ms": [10.0],
        }
        code, out = self.check("latency", payload)
        self.assertEqual(3, code, out)
        self.assertIn("refusing to judge", out)
        self.assertIn("grammar/delta_weight: 0.0 overrides factory 0.9", out)

    def test_dirty_config_guard_also_blocks_i1(self):
        payload = {
            "config": {"device_custom_yaml": DIRTY_CUSTOM},
            "pairs": [self._i1_pair("a", ["我"], ["我"])],
        }
        code, out = self.check("I1", payload)
        self.assertEqual(3, code, out)

    def test_clean_config_guard_lets_the_check_run(self):
        payload = {
            "config": {"device_custom_yaml": None, "timestamps_wanxiang_custom": 0},
            "translator_lines": 900,
        }
        code, out = self.check("I5", payload)
        self.assertEqual(0, code, out)

    def test_unknown_check_is_input_error(self):
        code, out = self.run_cli("--check", "I9", "--json", "whatever.json")
        self.assertEqual(2, code, out)
        self.assertIn("unknown check", out)

    def test_no_check_is_input_error(self):
        code, out = self.run_cli()
        self.assertEqual(2, code, out)

    def test_two_inputs_are_rejected(self):
        path = self.write_json({"translator_lines": 900})
        code, out = self.run_cli(
            "--check", "I5", "--json", str(path), "--file", str(path)
        )
        self.assertEqual(2, code, out)
        self.assertIn("exactly one input", out)

    def test_file_mode_outside_config_is_rejected(self):
        path = self.write_text("patch: {}\n")
        code, out = self.run_cli("--check", "I5", "--file", str(path))
        self.assertEqual(2, code, out)

    def test_missing_json_file_is_input_error(self):
        code, out = self.run_cli(
            "--check", "I5", "--json", str(self.tmp / "nope.json")
        )
        self.assertEqual(2, code, out)
        self.assertIn("cannot read", out)

    def test_non_object_json_is_input_error(self):
        path = self.write_json([1, 2, 3])
        code, out = self.run_cli("--check", "I5", "--json", str(path))
        self.assertEqual(2, code, out)

    def test_list_names_every_check_and_exit_zero(self):
        code, out = self.run_cli("--list")
        self.assertEqual(0, code, out)
        for check_id in accept_device.CHECK_IDS:
            self.assertIn(check_id, out)
        self.assertIn("NOT run by CI", out)
        self.assertIn("Exit codes: 0 pass, 1 fail, 2 input missing/unsupported, 3 dirty config", out)

    def test_every_check_has_a_listing(self):
        listing = accept_device.describe_checks()
        for check_id in accept_device.CHECK_IDS:
            self.assertIn(f"  {check_id}", listing)


if __name__ == "__main__":
    unittest.main()
