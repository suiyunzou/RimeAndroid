"""Unit tests for the APK asset verifier."""

from __future__ import annotations

import contextlib
import hashlib
import importlib.util
import io
from pathlib import Path
import tempfile
import unittest
import zipfile


MODULE_PATH = Path(__file__).with_name("verify-apk-assets.py")
SPEC = importlib.util.spec_from_file_location("verify_apk_assets", MODULE_PATH)
if SPEC is None or SPEC.loader is None:
    raise RuntimeError(f"cannot load {MODULE_PATH}")
verifier = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(verifier)


class VerifyApkAssetsTest(unittest.TestCase):
    def setUp(self) -> None:
        self.temporary = tempfile.TemporaryDirectory()
        self.root = Path(self.temporary.name)
        self.source = self.root / "assets"
        self.source.mkdir()
        self.apk = self.root / "test.apk"

    def tearDown(self) -> None:
        self.temporary.cleanup()

    def add_source(self, asset: str, data: bytes) -> None:
        path = self.source / asset
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)

    def make_apk(self, entries: dict[str, bytes]) -> None:
        with zipfile.ZipFile(self.apk, "w") as archive:
            for asset, data in entries.items():
                archive.writestr(f"assets/{asset}", data)

    def run_verifier(self, *extra: str) -> tuple[int, str, str]:
        stdout = io.StringIO()
        stderr = io.StringIO()
        with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
            result = verifier.main(
                [
                    "--apk",
                    str(self.apk),
                    "--source",
                    str(self.source),
                    *extra,
                ]
            )
        return result, stdout.getvalue(), stderr.getvalue()

    def test_all_assets_match(self) -> None:
        asset = "shared/lua/example.lua"
        data = b"return true\n"
        self.add_source(asset, data)
        self.make_apk({asset: data})

        result, stdout, stderr = self.run_verifier("--asset", asset)

        self.assertEqual(0, result, stderr)
        self.assertIn(f"PASS {asset}", stdout)
        self.assertIn("SUMMARY: checked=1 passed=1 failed=0", stdout)
        self.assertEqual("", stderr)

    def test_content_mismatch_reports_both_hashes(self) -> None:
        asset = "shared/lua/example.lua"
        source_data = b"source version\n"
        apk_data = b"apk version\n"
        self.add_source(asset, source_data)
        self.make_apk({asset: apk_data})

        result, stdout, stderr = self.run_verifier("--asset", asset)

        self.assertEqual(1, result, stderr)
        self.assertIn(f"FAIL {asset}", stdout)
        self.assertIn(
            f"source_sha256={hashlib.sha256(source_data).hexdigest()}", stdout
        )
        self.assertIn(f"apk_sha256={hashlib.sha256(apk_data).hexdigest()}", stdout)
        self.assertIn("SUMMARY: checked=1 passed=0 failed=1", stdout)

    def test_missing_apk_entry_is_reported(self) -> None:
        asset = "shared/lua/missing.lua"
        self.add_source(asset, b"source\n")
        self.make_apk({})

        result, stdout, stderr = self.run_verifier("--asset", asset)

        self.assertEqual(1, result, stderr)
        self.assertIn(f"FAIL {asset} APK entry missing: assets/{asset}", stdout)
        self.assertIn("SUMMARY: checked=1 passed=0 failed=1", stdout)

    def test_parent_traversal_is_rejected(self) -> None:
        self.add_source("shared/lua/example.lua", b"data\n")
        self.make_apk({"shared/lua/example.lua": b"data\n"})

        result, stdout, stderr = self.run_verifier("--asset", "../escape.lua")

        self.assertEqual(1, result)
        self.assertEqual("", stdout)
        self.assertIn("asset path escapes assets root", stderr)

    def test_absolute_asset_path_is_rejected(self) -> None:
        self.make_apk({})

        result, stdout, stderr = self.run_verifier("--asset", "C:\\escape.lua")

        self.assertEqual(1, result)
        self.assertEqual("", stdout)
        self.assertIn("asset path must be relative", stderr)

    def test_default_asset_list_is_used_without_asset_option(self) -> None:
        self.assertIn(
            "shared/wanxiang.schema.yaml",
            verifier.DEFAULT_ASSETS,
        )
        for asset in verifier.DEFAULT_ASSETS:
            self.add_source(asset, asset.encode())
        self.make_apk({asset: asset.encode() for asset in verifier.DEFAULT_ASSETS})

        result, stdout, stderr = self.run_verifier()

        self.assertEqual(0, result, stderr)
        self.assertIn(
            f"SUMMARY: checked={len(verifier.DEFAULT_ASSETS)} "
            f"passed={len(verifier.DEFAULT_ASSETS)} failed=0",
            stdout,
        )


if __name__ == "__main__":
    unittest.main()
