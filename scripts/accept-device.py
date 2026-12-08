#!/usr/bin/env python3
"""Judge the device-only acceptance criteria of the long-sentence correction line.

**REQUIRES A DEVICE OR EMULATOR.** This repository's CI never runs this script: every
input below is an artefact produced by a probe on a real device or emulator
(`LongSentenceProbeDeviceTest`, the candidate-stream session, or a `dumpsys`/file pull).
Nothing here can be faked from the repository alone, which is why `scripts/verify.py`
does not call it: a green run in CI would prove nothing.

The criteria are prose in:

* `docs/specs/sentence-correction-architecture.md` §4 (clean acceptance configuration),
  §5.2 (I1 / I2 / I5), §5.3 (latency budget);
* `docs/specs/candidate-pool-stream.md` §6 (V3 stream vs legacy equality);
* `docs/ROADMAP.md` §1 (which of those still constrain acceptance).

Usage
-----
    python scripts/accept-device.py --list
    python scripts/accept-device.py --check I1 --json probe.json
    python scripts/accept-device.py --check config --file wanxiang.custom.yaml
    python scripts/accept-device.py --check I1 --from-logcat outputs.jsonl
    python scripts/accept-device.py --check I2 --from-logcat outputs.jsonl --corpus corpus/
    python scripts/accept-device.py --check latency --from-logcat outputs.jsonl

Exit codes
----------
    0  every criterion of the selected check passed
    1  at least one criterion failed (the measured value and the threshold are printed)
    2  input missing, unreadable, or unsupported for this check (nothing was judged)
    3  the device-side acceptance configuration is dirty (`config` check, and any other
       check whose JSON carries a `config` block): the raw override is printed first and
       no probe result is judged — the spec requires "print it and exit 3, run not a
       single probe" so an accepted number can never describe a configuration the user
       cannot get.

Input formats
-------------
Two families are accepted, never mixed per check:

1. `--json FILE` — one normalised document per check, schema documented in `--list`.
   Every schema may additionally carry a `"config"` object with the `config` schema; a
   dirty block aborts with exit 3 before the check is judged.
2. `--from-logcat FILE` — the probe dump recorded on the device, i.e. the JSONL that
   `accept.ps1` reads from `$DeviceProbe/outputs.jsonl`: one object per line with
   `id`, `input` (or `raw_input`), `typed_ms`, `menu_ms`, `candidates` (list of strings)
   and `comments` (parallel list of strings). A JSON array holding the same objects is
   also accepted, and `arm` (`"on"`/`"off"`) overrides the id-suffix convention.

   `--from-logcat` is supported for `latency`, `I1` and `I2`. `I2` additionally needs
   `--corpus PATH` because the dump does not carry the target sentence or the group:
   either a directory of `typo4.<group>.jsonl` files (bucket from the file name,
   `id` + `target` per line, as `accept.ps1` reads them) or one JSON/JSONL file with
   `group`/`bucket`, `id`, `target` per case.

   `config` is `--file` / `--json` only (a probe dump says nothing about the device
   configuration). `V3` and `I5` are JSON-only: the dump has no stream/legacy candidate
   pairing and no translator line count, so `--from-logcat` refuses them with exit 2
   instead of guessing.
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

EXIT_PASS = 0
EXIT_FAIL = 1
EXIT_INPUT = 2
EXIT_DIRTY = 3

#: `docs/specs/sentence-correction-architecture.md` §5.3: absolute budget, not "+10% of
#: baseline". 100–150 ms is a typical Chinese key interval, so 90 ms p95 still keeps 30 %
#: headroom.
MEAN_MS_PER_KEY_LIMIT = 35.0
P95_MS_PER_KEY_LIMIT = 90.0

#: §5.2 I5: net reduction >= 50 % against the pre-change translator snapshot,
#: 2,078 lines -> 1,039 lines. The accepted artifact's measured series is kept as the
#: floor so a different build can pass `baseline_lines` / `baseline` overrides instead of
#: editing the script.
I5_BASELINE_LINES = 2078

#: §2 "I2 的分组（ON 臂，同总体计数）" — the accepted build's same-population counts.
#: §5.2 says the gate is the count of the same population, item by item, not a
#: percentage, so `n` is part of the comparison: a different `n` means a different
#: population and the numbers are not comparable (§5.4 trap 1).
I2_GROUPS = {
    "horizontal": {"n": 200, "top2": 89, "recall32": 117},
    "diagonal": {"n": 200, "top2": 12, "recall32": 13},
    "edit": {"n": 200, "top2": 13, "recall32": 15},
    "abbrev": {"n": 200, "top2": 52, "recall32": 67},
    "horizontal.gateopen": {"n": 100, "top2": 36, "recall32": 59},
    "diagonal.gateopen": {"n": 100, "top2": 32, "recall32": 40},
    "edit.gateopen": {"n": 100, "top2": 19, "recall32": 22},
}

#: §4 + `app/src/main/assets/shared/wanxiang.schema.yaml`: the factory operating point.
#: `grammar/delta_weight: 0.9` is load-bearing together with
#: `smart_corrector/max_homophones: 12` and `max_sentences: 4`; a device-side
#: `wanxiang.custom.yaml` that moves any of them measures a configuration no user gets.
FACTORY_OVERRIDES = {
    "grammar/delta_weight": "0.9",
    "smart_corrector/max_homophones": "12",
    "smart_corrector/max_sentences": "4",
}

#: §4 "部署后核对口径".
TIMESTAMPS_CUSTOM_KEY = "timestamps_wanxiang_custom"
LOG_DELTA_WEIGHT_KEY = "log_delta_weight"

#: Comment marker only the correction channel writes (§5.2 I3 analysis reads the same
#: marker). A reference-arm row carrying it means the arm was raised, so I1 is void.
CORRECTION_COMMENT_MARKER = "local:correction"

I2_GROUP_ORDER = list(I2_GROUPS)

#: `accept.ps1` maps corpus prefixes to groups when the corpus file name is missing.
CORPUS_PREFIX_GROUPS = {
    "HORIZ": "horizontal",
    "HORIZG": "horizontal.gateopen",
    "DIAG": "diagonal",
    "DIAGG": "diagonal.gateopen",
    "EDIT": "edit",
    "EDITG": "edit.gateopen",
    "ABBR": "abbrev",
}


class InputError(Exception):
    """Input is missing, unreadable or unsupported for the selected check (exit 2)."""


class DirtyConfig(Exception):
    """Device-side acceptance configuration is not factory (exit 3)."""

    def __init__(self, reasons: list[str], raw: str | None):
        super().__init__("; ".join(reasons))
        self.reasons = reasons
        self.raw = raw


# ---------------------------------------------------------------------------
# small validators
# ---------------------------------------------------------------------------


def _require_object(value, what: str) -> dict:
    if not isinstance(value, dict):
        raise InputError(f"{what} must be a JSON object")
    return value


def _require_list(value, what: str) -> list:
    if not isinstance(value, list):
        raise InputError(f"{what} must be a JSON array")
    return value


def _require_int(value, what: str, *, minimum: int = 0) -> int:
    if isinstance(value, bool) or not isinstance(value, int):
        raise InputError(f"{what} must be an integer")
    if value < minimum:
        raise InputError(f"{what} must be >= {minimum}")
    return value


def _require_number(value, what: str) -> float:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise InputError(f"{what} must be a number")
    return float(value)


def _require_string(value, what: str) -> str:
    if not isinstance(value, str):
        raise InputError(f"{what} must be a string")
    return value


def _candidate_texts(value, what: str) -> list[str]:
    """Candidate rows are plain strings, or objects carrying their `text`."""
    rows = _require_list(value, what)
    texts: list[str] = []
    for index, row in enumerate(rows):
        if isinstance(row, str):
            texts.append(row)
        elif isinstance(row, dict):
            texts.append(_require_string(row.get("text"), f"{what}[{index}].text"))
        else:
            raise InputError(f"{what}[{index}] must be a string or an object with `text`")
    return texts


def _comments(value, what: str) -> list[str]:
    rows = _require_list(value, what)
    out: list[str] = []
    for index, row in enumerate(rows):
        out.append(_require_string(row, f"{what}[{index}]"))
    return out


# ---------------------------------------------------------------------------
# config: device-side acceptance configuration must be factory
# ---------------------------------------------------------------------------


def _strip_comment(line: str) -> str:
    quote = None
    for index, char in enumerate(line):
        if quote is not None:
            if char == quote:
                quote = None
        elif char in "\"'":
            quote = char
        elif char == "#":
            return line[:index]
    return line


def _unquote(text: str) -> str:
    text = text.strip()
    if len(text) >= 2 and text[0] == text[-1] and text[0] in "\"'":
        return text[1:-1]
    return text


def _normalise_override_path(path: str) -> str:
    parts = [part for part in path.split("/") if part]
    if parts and parts[0] == "patch":
        parts = parts[1:]
    return "/".join(parts)


def parse_custom_overrides(text: str) -> list[tuple[str, str]]:
    """Flatten the `patch:` block of a device `wanxiang.custom.yaml` to `key: value`."""
    overrides: list[tuple[str, str]] = []
    stack: list[tuple[int, str]] = []
    for line_number, raw_line in enumerate(text.splitlines(), start=1):
        line = _strip_comment(raw_line).rstrip()
        if not line.strip():
            continue
        if line.lstrip().startswith("- "):
            raise InputError(
                f"wanxiang.custom.yaml line {line_number}: YAML lists are not supported; "
                "flatten the override to `patch:` keys"
            )
        body = line.strip()
        if ":" not in body:
            raise InputError(
                f"wanxiang.custom.yaml line {line_number}: expected `key: value`, got {body!r}"
            )
        indent = len(line) - len(line.lstrip())
        key, _, value = body.partition(":")
        key = _unquote(key)
        while stack and stack[-1][0] >= indent:
            stack.pop()
        path = "/".join([part for _, part in stack] + [key])
        value = value.strip()
        if not value:
            stack.append((indent, key))
            continue
        overrides.append((_normalise_override_path(path), _unquote(value)))
    return overrides


def _matches_factory_value(actual: str, factory: str) -> bool:
    try:
        return float(actual) == float(factory)
    except ValueError:
        return actual == factory


def _config_payload(doc: dict, source: str) -> tuple[str | None, dict]:
    """Pick the config fields out of a check document."""
    for alias in ("device_custom_yaml", "wanxiang_custom_yaml"):
        if alias in doc:
            value = doc[alias]
            if value is None:
                return None, doc
            if not isinstance(value, str):
                raise InputError(f"{source}: `{alias}` must be a string or null")
            return value, doc
    return None, doc


def judge_config(doc: dict, source: str = "config") -> tuple[bool, str, list[str], str | None]:
    """Return (clean, headline, details, raw_text). Raises InputError for unusable input."""
    doc = _require_object(doc, source)
    raw_key_present = "device_custom_yaml" in doc or "wanxiang_custom_yaml" in doc
    raw, doc = _config_payload(doc, source)
    reasons: list[str] = []
    details: list[str] = []

    exists = doc.get("custom_yaml_exists")
    if exists is not None and not isinstance(exists, bool):
        raise InputError(f"{source}: `custom_yaml_exists` must be a boolean")
    if exists is False and raw:
        raise InputError(
            f"{source}: `custom_yaml_exists` is false but `device_custom_yaml` has content"
        )
    if exists is True and not raw:
        raise InputError(
            f"{source}: `custom_yaml_exists` is true but `device_custom_yaml` is empty; "
            "pull the file and pass its text"
        )
    if exists is None and not raw_key_present and (
        TIMESTAMPS_CUSTOM_KEY not in doc and LOG_DELTA_WEIGHT_KEY not in doc
    ):
        raise InputError(
            f"{source}: give `device_custom_yaml` (text or null), `custom_yaml_exists`, "
            f"`{TIMESTAMPS_CUSTOM_KEY}` or `{LOG_DELTA_WEIGHT_KEY}`"
        )

    try:
        overrides = parse_custom_overrides(raw) if raw and raw.strip() else []
    except InputError as exc:
        # An override we cannot read cannot be proven factory-equivalent: fail closed.
        overrides = []
        reasons.append(f"unreadable override ({exc}); treat the file as dirty")
    for key, value in overrides:
        factory = FACTORY_OVERRIDES.get(key)
        if factory is None:
            reasons.append(
                f"{key}: {value!r} is not a documented factory key; cannot prove it leaves "
                "the factory behaviour untouched (fail closed)"
            )
        elif not _matches_factory_value(value, factory):
            reasons.append(f"{key}: {value} overrides factory {factory}")

    timestamps = doc.get(TIMESTAMPS_CUSTOM_KEY)
    if timestamps is not None:
        if isinstance(timestamps, bool) or not isinstance(timestamps, (int, float)):
            raise InputError(f"{source}: `{TIMESTAMPS_CUSTOM_KEY}` must be a number")
        if timestamps != 0:
            reasons.append(
                f"timestamps/wanxiang.custom is {timestamps}, must be 0 "
                "(a non-zero timestamp means an unresolved device patch)"
            )

    logged = doc.get(LOG_DELTA_WEIGHT_KEY)
    if logged is not None:
        logged_value = _require_number(logged, f"{source}: `{LOG_DELTA_WEIGHT_KEY}`")
        factory_weight = float(FACTORY_OVERRIDES["grammar/delta_weight"])
        if logged_value != factory_weight:
            reasons.append(
                f"logcat delta_weight={logged_value:g} differs from factory {factory_weight:g}"
            )

    if reasons:
        return False, "device-side acceptance configuration is not factory", reasons, raw

    if overrides:
        details.append(
            f"{len(overrides)} override(s) present but every one equals the factory value; "
            "semantics unchanged — remove the file anyway (timestamps/wanxiang.custom must stay 0)"
        )
    elif raw_key_present and raw is not None:
        details.append("device custom file present but empty (no override)")
    else:
        details.append("no device-side wanxiang.custom.yaml override")
    if timestamps is not None:
        details.append("timestamps/wanxiang.custom = 0")
    if logged is not None:
        details.append(f"logcat delta_weight = {float(logged):g} (factory)")
    return True, "acceptance configuration is factory-clean", details, raw


def _guard_config(doc: dict, source: str) -> None:
    """Abort with exit 3 when a check document carries a dirty `config` block."""
    if "config" not in doc:
        return
    clean, _headline, reasons, raw = judge_config(
        _require_object(doc["config"], f"{source}.config"), f"{source}.config"
    )
    if not clean:
        raise DirtyConfig(reasons, raw)


# ---------------------------------------------------------------------------
# latency: absolute per-key budget
# ---------------------------------------------------------------------------


def percentile(sorted_values: list[float], q: float) -> float:
    """Nearest-rank with banker's rounding, matching `accept.ps1`'s Percentile."""
    if not sorted_values:
        raise InputError("no latency samples")
    index = round(q * (len(sorted_values) - 1))
    if index < 0:
        index = 0
    if index >= len(sorted_values):
        index = len(sorted_values) - 1
    return sorted_values[index]


def judge_latency(doc: dict, source: str = "latency") -> tuple[bool, str, list[str]]:
    doc = _require_object(doc, source)
    _guard_config(doc, source)

    samples: list[float] = []
    if "per_key_ms" in doc:
        for index, value in enumerate(_require_list(doc["per_key_ms"], f"{source}.per_key_ms")):
            samples.append(_require_number(value, f"{source}.per_key_ms[{index}]"))
    elif "records" in doc:
        for index, row in enumerate(_require_list(doc["records"], f"{source}.records")):
            row = _require_object(row, f"{source}.records[{index}]")
            typed_ms = _require_number(row.get("typed_ms"), f"{source}.records[{index}].typed_ms")
            text = row.get("raw_input", row.get("input"))
            text = _require_string(text, f"{source}.records[{index}].input")
            if not text:
                raise InputError(f"{source}.records[{index}].input is empty; per-key needs a length")
            samples.append(typed_ms / len(text))
    else:
        raise InputError(f"{source}: give `per_key_ms` or `records` (with `typed_ms` + `input`)")

    if not samples:
        raise InputError(f"{source}: no latency samples")
    if any(value < 0 for value in samples):
        raise InputError(f"{source}: negative per-key latency")

    mean = sum(samples) / len(samples)
    ordered = sorted(samples)
    p95 = percentile(ordered, 0.95)
    summary = (
        f"mean {mean:.2f} ms/key (limit {MEAN_MS_PER_KEY_LIMIT:g}); "
        f"p95 {p95:.2f} ms/key (limit {P95_MS_PER_KEY_LIMIT:g}); n={len(samples)}"
    )
    details = [
        f"p50 {percentile(ordered, 0.50):.2f} ms/key, max {ordered[-1]:.2f} ms/key",
        "budget is absolute; the retired gate was 'baseline +10%' (§5.3)",
    ]
    ok = mean <= MEAN_MS_PER_KEY_LIMIT and p95 <= P95_MS_PER_KEY_LIMIT
    return ok, summary, details


# ---------------------------------------------------------------------------
# I1: the first candidate never moves between the literal reference arm and the ON arm
# ---------------------------------------------------------------------------


def _pair_arm(pair: dict, keys: tuple[str, ...], what: str) -> dict:
    for key in keys:
        if key in pair:
            return _require_object(pair[key], what)
    raise InputError(f"{what} is missing; expected one of {', '.join(keys)}")


def judge_i1(doc: dict, source: str = "I1") -> tuple[bool, str, list[str]]:
    doc = _require_object(doc, source)
    _guard_config(doc, source)
    pairs = _require_list(doc.get("pairs"), f"{source}.pairs")
    if not pairs:
        raise InputError(f"{source}.pairs is empty")

    comparable = 0
    same = 0
    reference_empty = 0
    raised: list[str] = []
    mismatches: list[tuple[str, str | None, str | None]] = []

    for index, pair in enumerate(pairs):
        pair = _require_object(pair, f"{source}.pairs[{index}]")
        pair_id = str(pair.get("id", f"#{index + 1}"))
        reference = _pair_arm(
            pair, ("reference", "off"), f"{source}.pairs[{index}].reference"
        )
        on_arm = _pair_arm(pair, ("on",), f"{source}.pairs[{index}].on")
        if "comments" not in reference:
            raise InputError(
                f"{source}.pairs[{index}].reference.comments is missing; the reference arm "
                "must be shown to carry no `local:correction` row before I1 means anything"
            )
        reference_texts = _candidate_texts(
            reference.get("candidates", []), f"{source}.pairs[{index}].reference.candidates"
        )
        reference_comments = _comments(
            reference["comments"], f"{source}.pairs[{index}].reference.comments"
        )
        on_texts = _candidate_texts(on_arm.get("candidates", []), f"{source}.pairs[{index}].on.candidates")

        if any(CORRECTION_COMMENT_MARKER in comment for comment in reference_comments):
            raised.append(pair_id)
        if not reference_texts:
            reference_empty += 1
            continue
        comparable += 1
        first_on = on_texts[0] if on_texts else None
        if first_on == reference_texts[0]:
            same += 1
        else:
            mismatches.append((pair_id, reference_texts[0], first_on))

    if comparable == 0 and not raised:
        raise InputError(
            f"{source}: every reference arm is empty ({reference_empty} pairs); "
            "no first candidate is comparable"
        )

    details = [
        f"first candidate identical: {same}/{comparable} "
        f"(reference-arm empty menus excluded: {reference_empty})"
    ]
    failures: list[str] = []
    if raised:
        failures.append(
            f"{len(raised)} reference-arm menu(s) carry a `{CORRECTION_COMMENT_MARKER}` row: "
            + ", ".join(raised[:10])
        )
    if mismatches:
        failures.append(
            f"first candidate moved in {len(mismatches)}/{comparable} pairs: "
            + "; ".join(
                f"{pid} reference={ref!r} -> on={on!r}" for pid, ref, on in mismatches[:10]
            )
        )
    if failures:
        return False, "; ".join(failures), details
    summary = (
        f"first candidate identical {same}/{comparable} "
        f"(reference-arm empty menus excluded: {reference_empty}); "
        f"no `{CORRECTION_COMMENT_MARKER}` row in any reference arm"
    )
    return True, summary, details


# ---------------------------------------------------------------------------
# I2: top2 / recall32 per group must not drop against the same population
# ---------------------------------------------------------------------------


def _i2_counts_from_cases(cases: list) -> dict:
    counts: dict[str, dict[str, int]] = {}
    for index, case in enumerate(cases):
        case = _require_object(case, f"I2.cases[{index}]")
        group = _require_string(case.get("group"), f"I2.cases[{index}].group")
        if group not in I2_GROUPS:
            raise InputError(
                f"I2.cases[{index}].group is {group!r}; expected one of "
                + ", ".join(I2_GROUP_ORDER)
            )
        target = _require_string(case.get("target"), f"I2.cases[{index}].target")
        if not target:
            raise InputError(f"I2.cases[{index}].target is empty")
        texts = _candidate_texts(case.get("candidates"), f"I2.cases[{index}].candidates")
        bucket = counts.setdefault(group, {"n": 0, "top2": 0, "recall32": 0})
        bucket["n"] += 1
        rank = texts.index(target) + 1 if target in texts else 0
        if rank and rank <= 2:
            bucket["top2"] += 1
        if rank and rank <= 32:
            bucket["recall32"] += 1
    return counts


def judge_i2(doc: dict, source: str = "I2") -> tuple[bool, str, list[str]]:
    doc = _require_object(doc, source)
    _guard_config(doc, source)

    baseline = {group: dict(values) for group, values in I2_GROUPS.items()}
    if "baseline" in doc:
        override = _require_object(doc["baseline"], f"{source}.baseline")
        for group, values in override.items():
            if group not in I2_GROUPS:
                raise InputError(
                    f"{source}.baseline has unknown group {group!r}; expected one of "
                    + ", ".join(I2_GROUP_ORDER)
                )
            values = _require_object(values, f"{source}.baseline.{group}")
            for metric in ("n", "top2", "recall32"):
                if metric not in values:
                    raise InputError(f"{source}.baseline.{group}.{metric} is missing")
            baseline[group] = {
                "n": _require_int(values["n"], f"{source}.baseline.{group}.n", minimum=1),
                "top2": _require_int(values["top2"], f"{source}.baseline.{group}.top2"),
                "recall32": _require_int(
                    values["recall32"], f"{source}.baseline.{group}.recall32"
                ),
            }

    if "cases" in doc:
        measured = _i2_counts_from_cases(_require_list(doc["cases"], f"{source}.cases"))
    elif "groups" in doc:
        raw_groups = _require_object(doc["groups"], f"{source}.groups")
        measured = {}
        for group, values in raw_groups.items():
            if group not in I2_GROUPS:
                raise InputError(
                    f"{source}.groups has unknown group {group!r}; expected one of "
                    + ", ".join(I2_GROUP_ORDER)
                )
            values = _require_object(values, f"{source}.groups.{group}")
            for metric in ("n", "top2", "recall32"):
                if metric not in values:
                    raise InputError(f"{source}.groups.{group}.{metric} is missing")
            measured[group] = {
                metric: _require_int(values[metric], f"{source}.groups.{group}.{metric}")
                for metric in ("n", "top2", "recall32")
            }
    else:
        raise InputError(f"{source}: give `groups` (counts) or `cases` (per-input rows)")

    missing = [group for group in I2_GROUP_ORDER if group not in measured]
    if missing:
        raise InputError(
            f"{source}: no measurement for {', '.join(missing)}; I2 needs all seven groups"
        )
    population_issues = [
        f"{group}: n={measured[group]['n']} but baseline n={baseline[group]['n']}"
        for group in I2_GROUP_ORDER
        if measured[group]["n"] != baseline[group]["n"]
    ]
    if population_issues:
        raise InputError(
            f"{source}: different population, counts are not comparable (§5.4 trap 1): "
            + "; ".join(population_issues)
        )

    failures: list[str] = []
    details: list[str] = []
    for group in I2_GROUP_ORDER:
        now = measured[group]
        gate = baseline[group]
        details.append(
            f"{group:<20} n={now['n']:<4} top2 {now['top2']:>3}/{gate['top2']:<3} "
            f"recall32 {now['recall32']:>3}/{gate['recall32']}"
        )
        for metric in ("top2", "recall32"):
            if now[metric] < gate[metric]:
                failures.append(
                    f"{group} {metric} {now[metric]} < {gate[metric]} (n={now['n']})"
                )
    if failures:
        return False, "; ".join(failures), details
    summary = (
        "seven groups: top2 and recall32 all >= the same-population baseline counts"
    )
    return True, summary, details


# ---------------------------------------------------------------------------
# I5: translator line count net reduction
# ---------------------------------------------------------------------------


def judge_i5(doc: dict, source: str = "I5") -> tuple[bool, str, list[str]]:
    doc = _require_object(doc, source)
    _guard_config(doc, source)
    if "translator_lines" not in doc:
        raise InputError(f"{source}.translator_lines is missing")
    lines = _require_int(doc["translator_lines"], f"{source}.translator_lines", minimum=1)
    baseline = _require_int(
        doc.get("baseline_lines", I5_BASELINE_LINES), f"{source}.baseline_lines", minimum=2
    )
    threshold = baseline / 2
    net_change = (lines - baseline) / baseline * 100
    summary = (
        f"translator {lines} lines vs threshold {threshold:g} "
        f"(baseline {baseline}, net {net_change:+.1f} %, need -50 % or more)"
    )
    details = [
        "§5.2 fixes the gate at the line count only; the retired switch (<=4) and "
        "component (<=13) counters are no longer acceptance criteria (2026-12-04 recheck: 11 / 15)"
    ]
    return lines <= threshold and lines < baseline, summary, details


# ---------------------------------------------------------------------------
# V3: stream pages identical to the legacy getRimeCandidates array, order-sensitive
# ---------------------------------------------------------------------------


def _candidate_triples(rows, what: str) -> list[tuple[str, str, str]]:
    rows = _require_list(rows, what)
    triples: list[tuple[str, str, str]] = []
    for index, row in enumerate(rows):
        row = _require_object(row, f"{what}[{index}]")
        triples.append(
            (
                _require_string(row.get("text"), f"{what}[{index}].text"),
                _require_string(row.get("comment"), f"{what}[{index}].comment"),
                _require_string(row.get("label"), f"{what}[{index}].label"),
            )
        )
    return triples


def judge_v3(doc: dict, source: str = "V3") -> tuple[bool, str, list[str]]:
    doc = _require_object(doc, source)
    _guard_config(doc, source)
    cases = _require_list(doc.get("cases"), f"{source}.cases")
    if not cases:
        raise InputError(f"{source}.cases is empty")

    compared_rows = 0
    failures: list[str] = []
    details: list[str] = []
    for index, case in enumerate(cases):
        case = _require_object(case, f"{source}.cases[{index}]")
        name = _require_string(case.get("input"), f"{source}.cases[{index}].input")
        pages_key = "stream_pages" if "stream_pages" in case else "pages"
        if pages_key not in case:
            raise InputError(
                f"{source}.cases[{index}].stream_pages is missing (pages in stream order)"
            )
        pages = _require_list(case[pages_key], f"{source}.cases[{index}].{pages_key}")
        stream: list[tuple[str, str, str]] = []
        for page_index, page in enumerate(pages):
            stream.extend(
                _candidate_triples(
                    page, f"{source}.cases[{index}].stream_pages[{page_index}]"
                )
            )
        legacy = _candidate_triples(
            case.get("legacy_candidates"), f"{source}.cases[{index}].legacy_candidates"
        )
        compared_rows += len(legacy)
        details.append(f"{name!r}: stream {len(stream)} rows, legacy {len(legacy)} rows")
        if len(stream) != len(legacy):
            failures.append(
                f"{name!r}: row count stream {len(stream)} != legacy {len(legacy)}"
            )
            continue
        for row_index, (stream_row, legacy_row) in enumerate(zip(stream, legacy)):
            if stream_row != legacy_row:
                failures.append(
                    f"{name!r} row {row_index + 1}: stream {stream_row!r} != legacy {legacy_row!r}"
                )
                break

    if failures:
        return False, "; ".join(failures[:10]), details
    summary = (
        f"{len(cases)} input(s) / {compared_rows} candidate rows: stream text/comment/label "
        "identical to legacy getRimeCandidates (order-sensitive)"
    )
    return True, summary, details


# ---------------------------------------------------------------------------
# input loading
# ---------------------------------------------------------------------------


def load_json_document(path: Path) -> dict:
    try:
        text = path.read_text(encoding="utf-8")
    except OSError as exc:
        raise InputError(f"cannot read {path}: {exc}") from exc
    try:
        document = json.loads(text)
    except json.JSONDecodeError as exc:
        raise InputError(f"{path} is not valid JSON: {exc}") from exc
    return _require_object(document, str(path))


def load_probe_dump(path: Path) -> list[dict]:
    """Read the device probe dump: JSONL (one object per line) or a JSON array."""
    try:
        text = path.read_text(encoding="utf-8")
    except OSError as exc:
        raise InputError(f"cannot read {path}: {exc}") from exc
    stripped = text.strip()
    if not stripped:
        raise InputError(f"{path} is empty")
    if stripped[0] == "[":
        try:
            rows = json.loads(stripped)
        except json.JSONDecodeError as exc:
            raise InputError(f"{path} is not valid JSON: {exc}") from exc
        return [_require_object(row, f"{path}[{index}]") for index, row in enumerate(
            _require_list(rows, str(path))
        )]
    rows = []
    for line_number, line in enumerate(text.splitlines(), start=1):
        if not line.strip():
            continue
        try:
            row = json.loads(line)
        except json.JSONDecodeError as exc:
            raise InputError(f"{path} line {line_number} is not JSON: {exc}") from exc
        rows.append(_require_object(row, f"{path} line {line_number}"))
    if not rows:
        raise InputError(f"{path} has no probe rows")
    return rows


_OFF_SUFFIXES = ("#off", "-off", "_off", "#reference", "-reference")
_ON_SUFFIXES = ("#on", "-on", "_on")


def probe_identity(row: dict) -> tuple[str, str]:
    """Return (base_id, arm) for a probe dump row: arm is "reference" or "on"."""
    explicit = row.get("arm")
    if isinstance(explicit, str):
        lowered = explicit.strip().lower()
        if lowered in ("off", "reference", "ref"):
            arm = "reference"
        elif lowered in ("on",):
            arm = "on"
        else:
            raise InputError(f"unknown probe `arm`: {explicit!r}")
    else:
        arm = None
    row_id = str(row.get("id") or "").strip()
    if not row_id:
        raise InputError("probe row has no `id`")
    lowered = row_id.lower()
    base = row_id
    suffix_arm = None
    for suffix in _OFF_SUFFIXES:
        if lowered.endswith(suffix):
            suffix_arm, base = "reference", row_id[: -len(suffix)]
            break
    if suffix_arm is None:
        for suffix in _ON_SUFFIXES:
            if lowered.endswith(suffix):
                suffix_arm, base = "on", row_id[: -len(suffix)]
                break
    if suffix_arm is None and "off" in lowered:
        # `accept.ps1` also accepts `-like '*OFF*'` ids from the smoke run.
        suffix_arm = "reference"
    if arm is None:
        arm = suffix_arm or "on"
    return base, arm


def probe_dump_to_i1(rows: list[dict], source: str) -> dict:
    by_base: dict[str, dict[str, dict]] = {}
    for row in rows:
        base, arm = probe_identity(row)
        by_base.setdefault(base, {}).setdefault(arm, row)
    pairs = []
    for base, arms in by_base.items():
        if "on" not in arms or "reference" not in arms:
            continue
        reference, on_arm = arms["reference"], arms["on"]
        pairs.append(
            {
                "id": base,
                "reference": {
                    "candidates": reference.get("candidates", []),
                    "comments": reference.get("comments", []),
                },
                "on": {"candidates": on_arm.get("candidates", [])},
            }
        )
    if not pairs:
        raise InputError(
            f"{source}: no ON/reference pair in the probe dump; run both arms of the same batch"
        )
    return {"pairs": pairs}


def probe_dump_to_latency(rows: list[dict], source: str) -> dict:
    records = []
    for row in rows:
        base, arm = probe_identity(row)
        if arm != "on":
            continue
        if "typed_ms" not in row:
            continue
        records.append(
            {
                "id": base,
                "raw_input": row.get("raw_input", row.get("input")),
                "typed_ms": row["typed_ms"],
            }
        )
    if not records:
        raise InputError(f"{source}: no ON-arm row carries `typed_ms`")
    return {"records": records}


def load_corpus_index(path: Path) -> dict[str, dict[str, str]]:
    """id -> {group, target}, from `typo4.<group>.jsonl` files or one JSON/JSONL file."""
    index: dict[str, dict[str, str]] = {}

    def add_row(row: dict, default_group: str | None, where: str) -> None:
        row = _require_object(row, where)
        row_id = _require_string(row.get("id"), f"{where}.id")
        target = _require_string(row.get("target"), f"{where}.target")
        group = row.get("group", row.get("bucket", default_group))
        group = _require_string(group, f"{where}.group")
        if group not in I2_GROUPS:
            for prefix, mapped in CORPUS_PREFIX_GROUPS.items():
                if row_id.startswith(prefix + "-"):
                    group = mapped
                    break
        if group not in I2_GROUPS:
            raise InputError(
                f"{where}: group {group!r} is not one of " + ", ".join(I2_GROUP_ORDER)
            )
        index[row_id] = {"group": group, "target": target}

    if path.is_dir():
        files = sorted(path.glob("typo4.*.jsonl"))
        if not files:
            raise InputError(f"{path}: no typo4.<group>.jsonl corpus file")
        for file_path in files:
            group = file_path.name[len("typo4.") : -len(".jsonl")]
            if group not in I2_GROUPS:
                raise InputError(
                    f"{file_path}: group {group!r} is not one of " + ", ".join(I2_GROUP_ORDER)
                )
            try:
                lines = file_path.read_text(encoding="utf-8").splitlines()
            except OSError as exc:
                raise InputError(f"cannot read {file_path}: {exc}") from exc
            for line_number, line in enumerate(lines, start=1):
                if not line.strip():
                    continue
                try:
                    row = json.loads(line)
                except json.JSONDecodeError as exc:
                    raise InputError(f"{file_path} line {line_number}: {exc}") from exc
                add_row(row, group, f"{file_path} line {line_number}")
        return index

    try:
        text = path.read_text(encoding="utf-8")
    except OSError as exc:
        raise InputError(f"cannot read {path}: {exc}") from exc
    stripped = text.strip()
    if not stripped:
        raise InputError(f"{path} is empty")
    if stripped.startswith("{") or stripped.startswith("["):
        try:
            document = json.loads(stripped)
        except json.JSONDecodeError:
            # A JSONL corpus also starts with `{`: fall through to the line parser.
            document = None
        if document is not None:
            rows = document.get("cases") if isinstance(document, dict) else document
            for case_index, row in enumerate(_require_list(rows, str(path))):
                add_row(row, None, f"{path}.cases[{case_index}]")
            return index
    for line_number, line in enumerate(text.splitlines(), start=1):
        if not line.strip():
            continue
        try:
            row = json.loads(line)
        except json.JSONDecodeError as exc:
            raise InputError(f"{path} line {line_number}: {exc}") from exc
        add_row(row, None, f"{path} line {line_number}")
    return index


def probe_dump_to_i2(rows: list[dict], corpus_path: Path, source: str) -> dict:
    corpus = load_corpus_index(corpus_path)
    cases = []
    for row in rows:
        base, arm = probe_identity(row)
        if arm != "on":
            continue
        meta = corpus.get(base) or corpus.get(str(row.get("id")))
        if meta is None:
            continue
        cases.append(
            {
                "id": base,
                "group": meta["group"],
                "target": meta["target"],
                "candidates": row.get("candidates", []),
            }
        )
    if not cases:
        raise InputError(
            f"{source}: no probe row matches the corpus ids; check that the corpus is the batch "
            "the dump was recorded from"
        )
    return {"cases": cases}


# ---------------------------------------------------------------------------
# check registry
# ---------------------------------------------------------------------------

CHECK_IDS = ("config", "latency", "I1", "I2", "I5", "V3")
CANONICAL = {check.lower(): check for check in CHECK_IDS}

#: which checks accept the probe-dump input family
LOG_DUMP_CHECKS = {"latency", "I1", "I2"}


def describe_checks() -> str:
    gate_names = ", ".join(I2_GROUP_ORDER)
    top2_gates = "/".join(str(I2_GROUPS[group]["top2"]) for group in I2_GROUP_ORDER)
    recall_gates = "/".join(str(I2_GROUPS[group]["recall32"]) for group in I2_GROUP_ORDER)
    return "\n".join(
        [
            "Device-only acceptance checks (scripts/accept-device.py).",
            "NOT run by CI: every input is produced on a device or emulator.",
            "",
            "  config   Acceptance configuration is factory-clean",
            "           gate   : no device-side wanxiang.custom.yaml override may differ from",
            "                    the factory value (grammar/delta_weight 0.9,",
            "                    smart_corrector/max_homophones 12, max_sentences 4);",
            "                    timestamps/wanxiang.custom == 0; logcat delta_weight == 0.9",
            "           input  : --file <pulled wanxiang.custom.yaml>, or --json with",
            "                    device_custom_yaml (text|null), custom_yaml_exists,",
            "                    timestamps_wanxiang_custom, log_delta_weight",
            "           source : docs/specs/sentence-correction-architecture.md §4",
            "           note   : exit 3 prints the raw override and judges nothing",
            "",
            "  latency  Per-key typing latency, absolute budget",
            "           gate   : mean <= 35 ms/key AND p95 <= 90 ms/key (nearest-rank p95)",
            "           input  : --json with per_key_ms[] or records[]",
            "                    ({input|raw_input, typed_ms}); typed_ms/len(input) per row",
            "           source : docs/specs/sentence-correction-architecture.md §5.3",
            "",
            "  I1       First candidate never moves between arms",
            "           gate   : 100 % identical first candidate over pairs whose reference",
            "                    menu is non-empty; zero local:correction rows in every",
            "                    reference arm (a raised reference arm voids I1)",
            "           input  : --json pairs[] with reference{candidates,comments} and",
            "                    on{candidates}; `off` is accepted as an alias of `reference`",
            "           source : docs/specs/sentence-correction-architecture.md §2, §5.1, §5.2",
            "",
            "  I2       Row-2 / recall@32 per group must not drop",
            "           gate   : counts, not percentages, same population (n fixed):",
            f"                    groups   : {gate_names}",
            f"                    top2     : {top2_gates}",
            f"                    recall32 : {recall_gates}",
            "           input  : --json groups{group:{n,top2,recall32}} or",
            "                    cases[{group,target,candidates}]; optional baseline{}",
            "                    overrides the accepted counts, same n required",
            "           source : docs/specs/sentence-correction-architecture.md §2, §5.2, §5.4",
            "",
            "  I5       Translator line count net reduction",
            "           gate   : translator_lines <= baseline/2 (2,078 -> 1,039, >= 50 % net)",
            "           input  : --json translator_lines (optional baseline_lines)",
            "           source : docs/specs/sentence-correction-architecture.md §5.2",
            "",
            "  V3       Stream pages equal the legacy candidate array",
            "           gate   : every stream row's text/comment/label equals",
            "                    getRimeCandidates row by row, order-sensitive",
            "           input  : --json cases[{input, stream_pages[[{text,comment,label}]]",
            "                    (or pages), legacy_candidates[{text,comment,label}]}]",
            "           source : docs/specs/candidate-pool-stream.md §6 (V3)",
            "",
            "--from-logcat FILE reads the probe dump (JSONL of",
            "{id,input,typed_ms,candidates,comments}) and supports: "
            + ", ".join(sorted(LOG_DUMP_CHECKS)),
            "I2 from the dump needs --corpus PATH (typo4.<group>.jsonl files or one",
            "JSON/JSONL index with group+id+target); V3 and I5 are JSON-only.",
            "",
            "Exit codes: 0 pass, 1 fail, 2 input missing/unsupported, 3 dirty config.",
        ]
    )


def dispatch(check: str, doc: dict, source: str):
    if check == "config":
        clean, headline, details, raw = judge_config(doc, source)
        return clean, headline, details, raw
    if check == "latency":
        return (*judge_latency(doc, source), None)
    if check == "I1":
        return (*judge_i1(doc, source), None)
    if check == "I2":
        return (*judge_i2(doc, source), None)
    if check == "I5":
        return (*judge_i5(doc, source), None)
    if check == "V3":
        return (*judge_v3(doc, source), None)
    raise InputError(f"unknown check {check!r}; known: {', '.join(CHECK_IDS)}")


def _report_dirty(reasons: list[str], raw: str | None) -> int:
    print("DIRTY: device-side acceptance configuration is not factory", file=sys.stderr)
    for reason in reasons:
        print(f"  - {reason}", file=sys.stderr)
    if raw:
        print("--- device wanxiang.custom.yaml (verbatim) ---", file=sys.stderr)
        print(raw.rstrip("\n"), file=sys.stderr)
        print("--- end ---", file=sys.stderr)
    print(
        "refusing to judge: an accepted number must not describe a patched device "
        "(§4 of sentence-correction-architecture.md)",
        file=sys.stderr,
    )
    return EXIT_DIRTY


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        prog="accept-device.py",
        description=(
            "Judge device-measured acceptance criteria. Requires a device or emulator; "
            "CI does not run this."
        ),
    )
    parser.add_argument("--list", action="store_true", help="list every check, gate and input")
    parser.add_argument("--check", metavar="ID", help="check id: " + ", ".join(CHECK_IDS))
    parser.add_argument("--json", metavar="FILE", help="normalised JSON input for the check")
    parser.add_argument(
        "--file",
        metavar="FILE",
        help="raw pulled device file; only meaningful for --check config (the custom yaml)",
    )
    parser.add_argument(
        "--from-logcat",
        metavar="FILE",
        help="device probe dump (JSONL) produced by the probe run",
    )
    parser.add_argument(
        "--corpus",
        metavar="PATH",
        help="target/group index for --check I2 --from-logcat",
    )
    parser.add_argument("--verbose", action="store_true", help="print detail lines on PASS too")

    args = parser.parse_args(argv)

    if args.list:
        print(describe_checks())
        return EXIT_PASS

    if not args.check:
        print("give --check ID or --list", file=sys.stderr)
        return EXIT_INPUT
    check = CANONICAL.get(args.check.strip().lower())
    if check is None:
        print(
            f"unknown check {args.check!r}; known: {', '.join(CHECK_IDS)}",
            file=sys.stderr,
        )
        return EXIT_INPUT

    given = [name for name, value in (
        ("--json", args.json),
        ("--file", args.file),
        ("--from-logcat", args.from_logcat),
    ) if value]
    if len(given) != 1:
        print(f"give exactly one input (got: {', '.join(given) or 'none'})", file=sys.stderr)
        return EXIT_INPUT

    source = "input"
    try:
        if args.json:
            source = args.json
            document = load_json_document(Path(args.json))
        elif args.file:
            source = args.file
            if check != "config":
                raise InputError(
                    f"--file is only supported for --check config; {check} needs a JSON document "
                    f"(or --from-logcat)"
                )
            path = Path(args.file)
            try:
                text = path.read_text(encoding="utf-8")
            except OSError as exc:
                raise InputError(f"cannot read {path}: {exc}") from exc
            document = {"device_custom_yaml": text}
        else:
            source = args.from_logcat
            if check not in LOG_DUMP_CHECKS:
                raise InputError(
                    f"--from-logcat does not carry the data {check} needs; pass --json"
                )
            rows = load_probe_dump(Path(args.from_logcat))
            if check == "I1":
                document = probe_dump_to_i1(rows, source)
            elif check == "latency":
                document = probe_dump_to_latency(rows, source)
            else:  # I2
                if not args.corpus:
                    raise InputError(
                        "I2 from a probe dump needs --corpus PATH for the target sentence and "
                        "group of every id"
                    )
                document = probe_dump_to_i2(rows, Path(args.corpus), source)

        passed, headline, details, raw = dispatch(check, document, source)
    except DirtyConfig as exc:
        return _report_dirty(exc.reasons, exc.raw)
    except InputError as exc:
        print(f"INPUT: {exc}", file=sys.stderr)
        return EXIT_INPUT

    if check == "config" and not passed:
        return _report_dirty(details, raw)

    verdict = "PASS" if passed else "FAIL"
    print(f"[{verdict}] {check}  {headline}")
    if args.verbose or not passed:
        for line in details:
            print(f"    {line}")
    return EXIT_PASS if passed else EXIT_FAIL


if __name__ == "__main__":
    sys.exit(main())
