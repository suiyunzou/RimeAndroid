"""Publication regression checks. Stage reviewed changes before running this suite."""
import importlib.util
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch


spec = importlib.util.spec_from_file_location("publication", Path(__file__).with_name("verify-publication.py"))
publication = importlib.util.module_from_spec(spec)
spec.loader.exec_module(publication)


class PublicationTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.index = publication.staged_files()

    def setUp(self):
        self.files = self.index.copy()

    def edit_json(self, path, change):
        value = json.loads(self.files[path])
        change(value)
        self.files[path] = json.dumps(value).encode()

    def assert_error(self, path, reason):
        self.assertIn((path, reason), publication.check_files(self.files)["errors"])

    def test_native_paths_are_clean(self):
        # The full index carries pre-existing findings from unrelated areas (wetype and
        # candidate-diversity reports, a local path in a review note). Native delivery must
        # not add any, so only native paths are asserted here.
        errors = publication.check_files(self.files)["errors"]
        native = [item for item in errors if item[0].startswith(("app/prebuilt/", "app/src/main/jni/"))
                  or "native-source-lock" in item[0] or "fetch-native-sources" in item[0]]
        self.assertEqual([], native)

    def test_resource_scripts_are_exact_path_exceptions(self):
        for name in ("build_emoji_gate.py", "test_emoji_gate.py", "build_flypy_schema.py", "test_flypy_schema.py"):
            self.assertTrue(publication.allowed("scripts/" + name))
            self.assertFalse(publication.allowed("scripts/unreviewed/" + name))
        rejected = (
            "scripts/unreviewed.py", "outputs/build_emoji_gate.py",
            "outputs/phone-backup/clipboard.json", "docs/images/home-settings.png",
        )
        for path in rejected:
            self.files[path] = b"{}"
        errors = publication.check_files(self.files)["errors"]
        for path in rejected:
            self.assertIn((path, "outside publication scope"), errors)
        self.assertIn(("outputs/phone-backup/clipboard.json", "private or generated file"), errors)

    def test_missing_and_changed_current_audio_are_rejected(self):
        path = publication.ASSETS + "feedback-tones/mx_blue-key-down.wav"
        del self.files[path]
        self.assert_error(path, "missing or mismatched resource receipt")
        self.files[path] = self.index[path][:-1] + bytes([self.index[path][-1] ^ 1])
        self.assert_error(path, "missing or mismatched resource receipt")

    def test_audio_format_is_checked_even_with_a_matching_digest(self):
        path = publication.ASSETS + "feedback-tones/manifest.json"
        self.edit_json(path, lambda d: d["mx_blue-key-down.wav"].update(rate=24000))
        self.assert_error(publication.ASSETS + "feedback-tones/mx_blue-key-down.wav", "recording format differs from manifest")

    def test_unlisted_recording_is_rejected(self):
        path = publication.ASSETS + "feedback-tones/unreviewed.wav"
        self.files[path] = self.index[publication.ASSETS + "feedback-tones/mx_blue-key-down.wav"]
        self.assert_error(path, "recording missing provenance receipt")
        self.assert_error(path, "recording missing final manifest entry")

    def test_kbsim_source_cannot_be_dropped(self):
        self.edit_json(publication.ASSETS + "feedback-tones/upstream-import.json", lambda d: d.pop("alpaca"))
        self.assert_error(publication.ASSETS + "feedback-tones/alpaca-key-down.wav", "recording missing provenance receipt")

    def test_duplicate_source_is_rejected(self):
        path = publication.ASSETS + "feedback-tones/recordings-provenance.json"
        self.edit_json(path, lambda d: d["packs"].append(d["packs"][0]))
        self.assert_error(publication.ASSETS + "feedback-tones/mx_blue-key-down.wav", "invalid or duplicate recording source")

    def test_source_and_manifest_must_agree(self):
        self.edit_json(publication.ASSETS + "feedback-tones/manifest.json", lambda d: d.pop("mx_blue-key-down.wav"))
        self.assert_error(publication.ASSETS + "feedback-tones/mx_blue-key-down.wav", "recording source missing final manifest entry")

    def test_double_extension_and_retired_tone_are_rejected(self):
        manifest = publication.ASSETS + "feedback-tones/manifest.json"
        def change(d):
            d["crisp.wav"] = d["mx_blue-key-down.wav"]
            d["mx_blue-key-down.wav.wav"] = d.pop("mx_blue-key-down.wav")
        self.edit_json(manifest, change)
        self.assert_error(publication.ASSETS + "feedback-tones/mx_blue-key-down.wav.wav", "invalid final recording name")
        self.assert_error(publication.ASSETS + "feedback-tones/crisp.wav", "missing or mismatched resource receipt")

    def test_retired_schema_must_stay_absent(self):
        path = publication.ASSETS + "shared/luna_pinyin.schema.yaml"
        self.files[path] = b"schema: retired\n"
        self.assert_error(path, "retired resource is still staged")

    def test_changed_schema_and_replacement_are_verified(self):
        for name in ("default.yaml", "wanxiang.schema.yaml"):
            path = publication.ASSETS + "shared/" + name
            self.files[path] += b"\n# unreviewed change\n"
            self.assert_error(path, "missing or mismatched resource receipt")

    def test_override_cannot_invent_original_receipt(self):
        path = publication.ASSETS + "shared/default.yaml"
        self.edit_json("docs/resource-changes.json", lambda d: d["overrides"][path].update(original_sha256="0" * 64))
        self.assert_error(path, "invalid upstream resource override")

    def test_override_cannot_drop_replacement(self):
        path = publication.ASSETS + "shared/luna_pinyin.schema.yaml"
        self.edit_json("docs/resource-changes.json", lambda d: d["overrides"][path].update(replaced_by=[]))
        self.assert_error(path, "retired resource has no reviewed replacement")

    def test_unchanged_native_library_is_still_verified(self):
        path = "app/prebuilt/arm64-v8a/librime_jni.so"
        del self.files[path]
        self.assert_error(path, "missing or mismatched resource receipt")

    def test_both_abis_must_match_the_build_receipt(self):
        receipt = "app/prebuilt/build-receipt.json"
        self.assertEqual(
            {"arm64-v8a", "x86_64"},
            {item["abi"] for item in json.loads(self.files[receipt])["libraries"]},
        )
        for abi in ("arm64-v8a", "x86_64"):
            path = "app/prebuilt/%s/librime_jni.so" % abi
            with self.subTest(abi=abi):
                self.files = self.index.copy()
                self.files[path] = self.files[path][:-1] + bytes([self.files[path][-1] ^ 1])
                self.assert_error(path, "missing or mismatched resource receipt")

    def test_build_receipt_cannot_describe_an_unstaged_library(self):
        self.edit_json("app/prebuilt/build-receipt.json", lambda d: d["libraries"].append(
            {"abi": "armeabi-v7a", "path": "app/prebuilt/armeabi-v7a/librime_jni.so",
             "size": 1, "sha256": "0" * 64, "jniExports": 1},
        ))
        self.assert_error("app/prebuilt/armeabi-v7a/librime_jni.so", "native library missing from resource changes")
        self.assert_error("app/prebuilt/armeabi-v7a/librime_jni.so", "missing or mismatched resource receipt")

    def test_native_build_inputs_stay_out_of_the_publication(self):
        for path in (
            "app/src/main/jni/boost/boost.png", "app/src/main/jni/librime/CMakeLists.txt",
            "app/src/main/jni/librime-lua/CMakeLists.txt", "app/src/main/jni/librime-lua-deps/lua5.4/liolib.c",
            "app/src/main/jni/librime-octagram/CMakeLists.txt", "app/src/main/jni/librime-predict/CMakeLists.txt",
            "app/src/main/jni/snappy/snappy.h",
        ):
            with self.subTest(path=path):
                self.assertFalse(publication.allowed(path))
        for path in (
            "app/src/main/jni/CMakeLists.txt", "app/src/main/jni/cmake/Rime.cmake",
            "app/src/main/jni/librime_jni/rime_jni.cc", "scripts/fetch-native-sources.ps1",
            "app/prebuilt/build-receipt.json", "app/prebuilt/x86_64/librime_jni.so",
        ):
            with self.subTest(path=path):
                self.assertTrue(publication.allowed(path))

    def test_model_files_have_no_publication_exception(self):
        # 模型文件已退出仓库（`.gitignore` 拒绝 `*.gram`），曾经那份「审查过的模型可以豁免」
        # 的通道必须保持关闭：豁免名单为空，任何位置的模型都按私有/生成文件拒绝。
        # 这两条替换了旧的「模型必须存在 / 字节被精确审查」用例——那条规则的前提
        # （模型随仓库出货）已经不成立，见 scripts/verify-publication.py 的 PUBLIC_MODELS 注释。
        self.assertEqual({}, publication.PUBLIC_MODELS)
        for path in (
            publication.ASSETS + "local-models/reviewed.gram",
            publication.ASSETS + "wanxiang-lts-zh-hans.gram",
        ):
            with self.subTest(path=path):
                self.files[path] = b"model-bytes"
                self.assert_error(path, "private or generated file")

    def test_video_exception_is_not_a_general_mp4_allowance(self):
        # The splash clip used to be the only reviewed MP4. It is gone with the opening
        # animation, so no video path may be staged at all.
        path = "app/src/main/res/raw/liyu_splash_video.mp4"
        self.assertNotIn(path, publication.PUBLIC_MEDIA)
        self.files[path] = b"\0\0\0\x18ftypmp42"
        self.assert_error(path, "unexpected binary file")
        path = "app/src/main/res/raw/unreviewed.mp4"
        self.files[path] = self.index["docs/images/app-icon-512.png"]
        self.assert_error(path, "unexpected binary file")

    def test_icon_is_hash_checked_and_other_images_stay_out_of_scope(self):
        path = "docs/images/app-icon-512.png"
        self.files[path] = b"invalid"
        self.assert_error(path, "missing or mismatched resource receipt")
        self.assert_error(path, "invalid PNG header")
        path = "docs/images/unreviewed.png"
        self.files[path] = self.index["docs/images/app-icon-512.png"]
        self.assert_error(path, "outside publication scope")

    def test_private_data_and_secrets_are_still_rejected(self):
        paths = tuple(publication.ASSETS + name for name in (
            "clipboard.json", "user.yaml", "learning.userdb/data", "secret.gram",
            "checksums.json", "asr_model/config.json",
        )) + ("app/libs/sherpa-onnx.aar", "local.properties")
        for path in paths:
            self.files[path] = b"{}"
            self.assert_error(path, "private or generated file")
        self.files["docs/probe.txt"] = ("ghp_" + "x" * 36).encode()
        self.assert_error("docs/probe.txt:1", "GitHub token")

    def test_other_large_files_stay_blocked(self):
        path = publication.ASSETS + "large.wav"
        self.files[path] = b"\0" * (50 * 1024 * 1024 + 1)
        self.assert_error(path, "file exceeds 50 MiB review limit")


class ProjectLayoutTest(unittest.TestCase):
    def test_android_roots_and_moved_tools_are_precisely_allowed(self):
        reviewed = (
            "settings.gradle.kts", "gradlew", "prebuilt-provenance.json",
            "app/src/main/AndroidManifest.xml", "app/src/test/java/UnitTest.kt",
            "app/src/androidTest/java/DeviceTest.kt",
            "app/prebuilt/arm64-v8a/librime_jni.so", "app/prebuilt/x86_64/librime_jni.so",
            "app/prebuilt/build-receipt.json", "codegen/src/main/kotlin/Generator.kt",
            "build-logic/convention/src/main/kotlin/Plugin.kt",
            "gradle/wrapper/gradle-wrapper.jar",
            "scripts/android/generate_glide_lexicon.py",
            "scripts/android/native-test-fixtures/tail_completion.c",
            "scripts/fetch-native-sources.ps1",
            "docs/images/play-store-icon.png", "work/trime-theme/emoji_nav_icons.py",
        )
        private_or_unreviewed = (
            "work/trime-native-panels/app/src/main/AndroidManifest.xml",
            "work/ime-research/typeless/summary.md", "outputs/benchmarks/results.json",
            "specs/typeless-research.md", "scripts/typeless-research/activate_typeless_pinyin.py",
            "scripts/android/unreviewed.py", "scripts/android/native-test-fixtures/unreviewed.c",
            "app/src/temporary/Draft.kt", "app/libs/sherpa-onnx.aar",
            "app/prebuilt/armeabi-v7a/librime_jni.so",
            "app/src/main/jni/librime/src/levers.cc", "app/src/main/jni/boost/LICENSE_1_0.txt",
            "patches/lua.patch",
            "scripts/native/unreviewed.py", "docs/reports/native-wrapup-20261124/unreviewed.png",
            # Deleted in the 2026-12-08 release prune: the figure builder and the report
            # figure it produced lost their review entries together with the report tree.
            "scripts/native/make_native_library_figure.py",
            "docs/reports/native-wrapup-20261124/native-library-replacement-20261124.png",
        )
        for path in reviewed:
            with self.subTest(path=path):
                self.assertTrue(publication.allowed(path))
        for path in private_or_unreviewed:
            with self.subTest(path=path):
                self.assertFalse(publication.allowed(path))


class ScriptReviewListTest(unittest.TestCase):
    def test_every_tracked_script_is_reviewed(self):
        """The review list is data, not prose: a new script must be added deliberately."""
        tracked = [line for line in publication.git("ls-files", "scripts").decode().splitlines() if line]
        missing = sorted(path for path in tracked if path not in publication.SCRIPTS)
        self.assertEqual([], missing)


class IndexTest(unittest.TestCase):
    def test_reads_staged_bytes_and_rejects_symlinks(self):
        scratch = publication.ROOT / "scratch"
        scratch.mkdir(exist_ok=True)
        with tempfile.TemporaryDirectory(prefix="publication-index-", dir=scratch) as folder:
            root = Path(folder)
            def git(*args):
                return subprocess.check_output([publication.GIT, *args], cwd=root, stderr=subprocess.PIPE)
            with patch.dict("os.environ", {"GIT_INDEX_FILE": str(root / ".git/index")}):
                git("init", "--quiet")
                path = root / "probe.txt"
                path.write_bytes(b"staged\n")
                git("add", "--", "probe.txt")
                path.write_bytes(b"unstaged\n")
                with patch.object(publication, "ROOT", root):
                    self.assertEqual({"probe.txt": b"staged\n"}, publication.staged_files())
                    oid = git("rev-parse", ":probe.txt").decode().strip()
                    git("update-index", "--add", "--cacheinfo", "120000," + oid + ",link")
                    with self.assertRaisesRegex(ValueError, "symlink"):
                        publication.staged_files()


if __name__ == "__main__":
    unittest.main()
