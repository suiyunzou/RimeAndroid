#!/usr/bin/env python3
"""Run every machine check this repository defines, in one command.

The project rules used to be prose ("跑 check-docs-links", "发布前跑 verify-publication",
"报告要有图"). `AGENTS.md` now names this script instead, so the rule has one entry
point and the individual tools keep their own contracts.

Usage:
    python scripts/verify.py            # fast checks (~1 min)
    python scripts/verify.py --tests    # also run the pytest suites under scripts/

Exit codes: 0 every check passed, 1 at least one check failed.
"""

from __future__ import annotations

import argparse
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PYTHON = sys.executable

FAST_CHECKS = (
    ("docs links", [PYTHON, "scripts/check-docs-links.py"]),
    ("repo rules", [PYTHON, "scripts/check-repo-rules.py"]),
    ("assets consistency", [PYTHON, "scripts/check-assets-consistency.py"]),
    ("static invariants", [PYTHON, "scripts/check-static-invariants.py"]),
    ("publication scope", [PYTHON, "scripts/verify-publication.py"]),
)
TEST_COMMAND = [PYTHON, "-m", "pytest", "scripts", "-q", "--no-header", "-p", "no:cacheprovider"]


def run(label: str, command: list[str]) -> bool:
    started = time.monotonic()
    result = subprocess.run(command, cwd=ROOT, capture_output=True, text=True)
    elapsed = time.monotonic() - started
    status = "ok" if result.returncode == 0 else "FAILED"
    print(f"[{status:6}] {label} ({elapsed:.1f}s)")
    if result.returncode != 0:
        for stream in (result.stdout, result.stderr):
            tail = stream.strip().splitlines()[-40:]
            if tail:
                print("    " + "\n    ".join(tail))
    return result.returncode == 0


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description="Run every repository check.")
    parser.add_argument("--tests", action="store_true", help="also run the pytest suites under scripts/")
    args = parser.parse_args(argv)

    checks = list(FAST_CHECKS)
    if args.tests:
        checks.append(("pytest suites", TEST_COMMAND))
    failures = [label for label, command in checks if not run(label, command)]
    if failures:
        print(f"FAILED: {', '.join(failures)}", file=sys.stderr)
        return 1
    print(f"OK: {len(checks)} check group(s) passed")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
