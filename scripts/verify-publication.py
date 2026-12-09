"""Check the actual Git index before publishing. Uses only the Python standard library.

This is a guardrail, not a proof that arbitrary user content is safe to publish.
Do not print matched secret values. Review screenshots and resource provenance separately.
"""
from __future__ import annotations

import hashlib
import io
import json
from pathlib import Path, PurePosixPath
import re
import shutil
import struct
import subprocess
import sys
import wave

ROOT = Path(__file__).resolve().parents[1]
ASSETS = "app/src/main/assets/"
GIT = shutil.which("git")
if not GIT:
    raise SystemExit("Git must be available on PATH.")


def git(*args: str, input: bytes | None = None) -> bytes:
    return subprocess.run([GIT, *args], cwd=ROOT, input=input, capture_output=True, check=True).stdout


def staged_files() -> dict[str, bytes]:
    records = []
    for row in git("ls-files", "--stage", "-z").split(b"\0"):
        if not row:
            continue
        meta, name = row.split(b"\t", 1)
        mode, oid, stage = meta.split()
        path = name.decode("utf-8")
        if stage != b"0" or mode not in (b"100644", b"100755"):
            raise ValueError("Unmerged entry, symlink or submodule: " + path)
        records.append((path, oid))
    if not records:
        raise ValueError("The index is empty. Stage the reviewed files first.")
    batch = git("cat-file", "--batch", input=b"\n".join(oid for _, oid in records) + b"\n")
    result = {}
    cursor = 0
    for path, oid in records:
        end = batch.index(b"\n", cursor)
        actual_oid, kind, size = batch[cursor:end].split()
        if actual_oid != oid or kind != b"blob":
            raise ValueError("Unexpected Git object: " + path)
        cursor = end + 1
        result[path] = batch[cursor:cursor + int(size)]
        cursor += int(size) + 1
    return result


PROJECT_FILES = {
    ".gitignore", ".gitattributes", ".editorconfig", ".clang-format", "AUTHORS", "LICENSE",
    "AGENTS.md", "README.md", "THIRD_PARTY.md", "build.gradle.kts", "settings.gradle.kts", "gradle.properties", "gradlew",
    "pytest.ini",
    "gradlew.bat", "prepare-build.ps1", "prebuilt-provenance.json", "app/build.gradle.kts",
    "app/proguard-rules.pro", "app/prebuilt/arm64-v8a/librime_jni.so", "app/prebuilt/x86_64/librime_jni.so",
    "app/prebuilt/build-receipt.json", "codegen/build.gradle.kts", "codegen/.gitignore",
    "build-logic/settings.gradle.kts", "build-logic/convention/build.gradle.kts",
}
# The native build inputs (boost, librime and its plugin sources) stay local; only the
# CMake glue and the JNI bindings are published. scripts/fetch-native-sources.ps1 restores them.
NATIVE_BUILD_INPUTS = (
    "app/src/main/jni/boost/", "app/src/main/jni/librime/", "app/src/main/jni/librime-lua/",
    "app/src/main/jni/librime-lua-deps/", "app/src/main/jni/librime-octagram/",
    "app/src/main/jni/librime-predict/", "app/src/main/jni/snappy/",
)
ANDROID_TREES = (
    "app/src/main/", "app/src/test/", "app/src/androidTest/", "app/schemas/", "app/licenses/", "gradle/",
    "codegen/src/", "build-logic/convention/src/", "build-logic/gradle/",
)
FONT_FILES = {"build_outline_font.py", "letter_hint_glyphs.py", "emoji_nav_icons.py", "settings_height_placement.py"}
IMAGES = {
    "docs/images/keyboard.png", "docs/images/key-settings.png", "docs/images/number-pad.png",
    "docs/images/app-icon-512.png", "docs/images/home.png",
    "docs/images/input-settings.png", "docs/images/local-rules.png", "docs/images/word-library.png",
    "docs/images/clipboard-history.png", "docs/images/clipboard-settings.png", "docs/images/play-store-icon.png",
}
# Research and audit reports no longer ship (2026-12-08 release prune deleted
# `docs/reports/` and `docs/wetype-eval/` together with the spec-backed figures they
# carried). Hand-taken screenshots stay in the reviewed IMAGES set; nothing else may
# enter as an image, so there is no longer any spec-backed exception to grant.
SCRIPTS = {
    "scripts/verify.py", "scripts/verify-publication.py", "scripts/verify-apk-assets.py",
    "scripts/check-docs-links.py", "scripts/check-repo-rules.py", "scripts/check-assets-consistency.py",
    "scripts/check-static-invariants.py", "scripts/accept-device.py", "scripts/prepare-clipboard-restore.py",
    "scripts/build_emoji_gate.py", "scripts/build_flypy_schema.py", "scripts/compile_emoji_gate.py",
    "scripts/build_english_word_index.py", "scripts/test_build_english_word_index.py",
    "scripts/compile_ranker_model.py", "scripts/fetch-native-sources.ps1",
    "scripts/gen-candidate-policy-assets.py", "scripts/gen-pinyin-readings.py",
    "scripts/android/GlideStandaloneCheck.kt", "scripts/android/generate_glide_lexicon.py",
    "scripts/android/native-test-fixtures/tail_completion.c", "scripts/android/package_tail_completion_test.py",
    "scripts/android/prepare_mechanical_tones.py",
    "scripts/reporting/render_figure.py", "scripts/reporting/render_flow.py",
    "scripts/test_accept_device.py", "scripts/test_check_assets_consistency.py",
    "scripts/test_check_static_invariants.py", "scripts/test_emoji_gate.py",
    "scripts/test_eval_contracts.py", "scripts/test_flypy_schema.py", "scripts/test_repo_rules.py",
    "scripts/test_verify_apk_assets.py", "scripts/test_verify_publication.py",
    # Association data pipeline: the curated table is rebuilt byte-for-byte from the seed,
    # and the corpus fetch is opt-in (no corpus bytes are published).
    "scripts/association/README.md", "scripts/association/analyze-next-quality.py",
    "scripts/association/extract-gram-pairs.py", "scripts/association/build_bigram_stats.py",
    "scripts/association/build_pairs.py", "scripts/association/fetch_corpus.py",
    "scripts/association/seed-pairs.tsv",
    # 预编译联想索引的生成脚本（产物见 PUBLIC_BINARY_ASSETS）。
    "scripts/association/build-association-index.py",
    # 公开词包的清单生成与 TSV 转换脚本（产物见 packs/）。
    "scripts/packs-manifest.py", "scripts/packs-to-tsv.py",
}
FORBIDDEN_PARTS = {"scratch", "outputs", ".git", ".idea", ".gradle", ".kotlin", ".cxx", ".externalNativeBuild", ".signing", "captures", "build", "__pycache__", "backups", "shared_prefs", "microsoft-pinyin-personalization"}
FORBIDDEN_NAMES = {"local.properties", "keystore.properties", "google-services.json", "output.json", "installation.yaml", "user.yaml", "custom_phrase.txt", "clean_local_rules.tsv", "clean_email_domains.txt", "clean_height_profile.yaml", "clean_personal_dictionary.tsv", "clean_personal_dictionary.lua"}
FORBIDDEN_SUFFIXES = {".apk", ".aab", ".aar", ".zip", ".log", ".jks", ".keystore", ".p12", ".pfx", ".pem", ".key", ".db", ".sqlite", ".sqlite3", ".ldb", ".sst", ".gram", ".iml", ".hprof"}
GENERATED_CHECKSUMS = ASSETS + "checksums.json"
# Model files are no longer tracked: `.gitignore` rejects `*.gram`, so the grammar
# and dictionary assets live outside the repository and are supplied locally or
# downloaded (see docs/BUILD.md "模型与词典资产").  Publication therefore has to
# prove that no model slipped into the index, not that one reviewed blob is
# allowed through.
PUBLIC_MODELS = {}
# Only these reviewed bytes may bypass their file-type/size restriction.
# Review context lives in docs/RESOURCE_RECEIPTS.md; other images and every video stay blocked.
PUBLIC_MEDIA = {
    "docs/images/app-icon-512.png":
        "e7ad1b24d66f807c718875a3847fa49819b713af0121ff5e1d4b74a093adf26e",
}
# 预编译二进制资产白名单：内容是 gram-pairs.tsv 的索引化重排，由
# scripts/association/build-association-index.py 生成，体积上限 3.5 MB（脚本自检）。
PUBLIC_BINARY_ASSETS = {
    ASSETS + "association/gram-pairs.bin",
}
BINARY_ASSET_MAX_BYTES = 3500 * 1000
PATTERNS = {
    "private key": re.compile(r"-----BEGIN (?:RSA |EC |OPENSSH |DSA )?PRIVATE KEY-----"),
    "GitHub token": re.compile(r"\b(?:gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[A-Za-z0-9_]{50,})\b"),
    "AWS access key": re.compile(r"\b(?:AKIA|ASIA)[A-Z0-9]{16}\b"),
    "credential URL": re.compile(r"https?://[^\s/:]+:[^\s/@]+@"),
    "local Windows path": re.compile(r"(?i)\b[A-Z]:[\\/]+(?:Users|trae-project|Codex|ProgramFile)[\\/]"),
    "local home path": re.compile(r"/(?:Users|home)/[A-Za-z0-9_.-]+/"),
}


def allowed(path: str) -> bool:
    if path.startswith(NATIVE_BUILD_INPUTS):
        return False
    if path in PROJECT_FILES or path in IMAGES or path in SCRIPTS:
        return True
    if path.startswith("docs/") and PurePosixPath(path).suffix in {".md", ".json", ".txt", ".py", ".tsv"}:
        # docs/ is the reviewed documentation tree; .py entries are the figure builders
        # that sit next to the spec they render, and .tsv holds tabular audit evidence.
        return True
    if path.startswith("work/trime-theme/"):
        return path.removeprefix("work/trime-theme/") in FONT_FILES
    if path.startswith("packs/"):
        # The public word-pack index is published on purpose: the manifest and its
        # release note are reviewed text, and every pack file must be a lowercase TSV.
        return path in {"packs/manifest.json", "packs/README.md"} or re.fullmatch(
            r"packs/files/[a-z0-9][a-z0-9-]*\.tsv", path) is not None
    return path.startswith(ANDROID_TREES)


def check_files(files: dict[str, bytes]) -> dict:
    """Validate index blobs, independent of the working tree or resource mtimes."""
    errors = []
    text_count = 0
    for path, data in files.items():
        p = PurePosixPath(path)
        if not allowed(path):
            errors.append((path, "outside publication scope"))
        public_model = path in PUBLIC_MODELS and hashlib.sha256(data).hexdigest() == PUBLIC_MODELS[path]
        public_media = path in PUBLIC_MEDIA and hashlib.sha256(data).hexdigest() == PUBLIC_MEDIA[path]
        private_state = p.suffix.lower() == ".json" and any(
            label in p.stem.lower() for label in ("clipboard", "history", "recent")
        )
        if (
            set(p.parts) & FORBIDDEN_PARTS
            or p.name in FORBIDDEN_NAMES
            or (p.suffix.lower() in FORBIDDEN_SUFFIXES and not public_model)
            or p.name.startswith(".env")
            or any(".userdb" in part for part in p.parts)
            or private_state
            or path == GENERATED_CHECKSUMS
            or path.startswith(ASSETS + "asr_model/")
        ):
            errors.append((path, "private or generated file"))
        if len(data) > 50 * 1024 * 1024 and not public_model:
            errors.append((path, "file exceeds 50 MiB review limit"))
        if b"\0" not in data:
            try:
                content = data.decode("utf-8-sig")
            except UnicodeDecodeError:
                errors.append((path, "unexpected non-UTF-8 content"))
                continue
            text_count += 1
            for label, pattern in PATTERNS.items():
                for match in pattern.finditer(content):
                    line = content.count("\n", 0, match.start()) + 1
                    errors.append((path + ":" + str(line), label))
        elif p.suffix.lower() not in {".png", ".ttf", ".so", ".jar", ".wav"} and path not in PUBLIC_BINARY_ASSETS and not (public_model or public_media):
            errors.append((path, "unexpected binary file"))
        elif path in PUBLIC_BINARY_ASSETS and len(data) > BINARY_ASSET_MAX_BYTES:
            errors.append((path, "binary asset exceeds its reviewed size"))

    verified_resources = 0

    def verify_hash(path: str, expected: str) -> None:
        nonlocal verified_resources
        if path not in files or hashlib.sha256(files[path]).hexdigest() != expected:
            errors.append((path, "missing or mismatched resource receipt"))
        else:
            verified_resources += 1

    original = json.loads(files["prebuilt-provenance.json"])
    changes_path = "docs/resource-changes.json"
    changes = json.loads(files[changes_path])
    original_hashes = {item["path"]: item["sha256"] for item in original["files"]}
    replacements = changes["replacements"]
    for path, item in changes["overrides"].items():
        # A removed/modified asset must still point to its original import receipt.
        if item["original_sha256"] != original_hashes.get(path) or not item["reason"]:
            errors.append((path, "invalid upstream resource override"))
        if item["status"] == "removed":
            if path in files:
                errors.append((path, "retired resource is still staged"))
            if not item["replaced_by"] or any(p not in replacements for p in item["replaced_by"]):
                errors.append((path, "retired resource has no reviewed replacement"))
        elif item["status"] == "modified":
            verify_hash(path, item["sha256"])
        else:
            errors.append((path, "invalid resource override status"))
    for item in original["files"]:
        # The upstream receipt stays immutable. Local changes are explicit above.
        path = item["path"]
        if path != GENERATED_CHECKSUMS and path not in changes["overrides"]:
            verify_hash(path, item["sha256"])
    for path, digest in replacements.items():
        verify_hash(path, digest)
    receipt = json.loads(files["app/prebuilt/build-receipt.json"])
    for library in receipt["libraries"]:
        # The committed libraries and their build receipt must describe the same bytes.
        if library["path"] not in changes["replacements"]:
            errors.append((library["path"], "native library missing from resource changes"))
        verify_hash(library["path"], library["sha256"])
    glide = json.loads(files[ASSETS + "glide/source-receipt.json"])
    for name, digest in glide["asset_sha256"].items():
        verify_hash(ASSETS + "glide/" + name, digest)
    books = json.loads(files[ASSETS + "book-quotes/SOURCE.json"])
    for name, digest in books["files"].items():
        verify_hash(ASSETS + "book-quotes/" + name, digest)
    tone_dir = ASSETS + "feedback-tones/"
    tones = json.loads(files[tone_dir + "manifest.json"])
    recordings = json.loads(files[tone_dir + "recordings-provenance.json"])
    imports = json.loads(files[tone_dir + "upstream-import.json"])
    reviewed_waves = set()

    def record_source(name: str, digest: str) -> None:
        # Import hashes refer to pre-normalization clips, not shipped PCM bytes.
        path = tone_dir + name
        if not re.fullmatch(r"[a-z0-9_-]+\.wav", name) or path in reviewed_waves or not re.fullmatch(r"[a-f0-9]{64}", digest):
            errors.append((path, "invalid or duplicate recording source"))
        else:
            reviewed_waves.add(path)
        if name not in tones:
            errors.append((path, "recording source missing final manifest entry"))

    for pack in recordings["packs"]:
        for item in pack["files"]:
            record_source(item["file"], item["sha256"])
    for pack in imports.values():
        for name, item in pack["files"].items():
            record_source(name, item["sha256"])
    for name, info in tones.items():
        path = tone_dir + name  # Manifest keys are complete filenames, including .wav.
        if not re.fullmatch(r"[a-z0-9_-]+\.wav", name):
            errors.append((path, "invalid final recording name"))
            continue
        verify_hash(path, info["sha256"])
        if path in files:
            try:
                with wave.open(io.BytesIO(files[path]), "rb") as recording:
                    if (recording.getframerate(), recording.getnframes()) != (info["rate"], info["samples"]) or (recording.getnchannels(), recording.getsampwidth()) != (1, 2):
                        errors.append((path, "recording format differs from manifest"))
            except (wave.Error, EOFError):
                errors.append((path, "invalid recording format"))
    actual_waves = {p for p in files if p.startswith(tone_dir) and p.lower().endswith(".wav")}
    for path in actual_waves | {tone_dir + name for name in tones}:
        if path not in reviewed_waves:
            errors.append((path, "recording missing provenance receipt"))
        if path.removeprefix(tone_dir) not in tones:
            errors.append((path, "recording missing final manifest entry"))
    for path, digest in (PUBLIC_MODELS | PUBLIC_MEDIA).items():
        verify_hash(path, digest)

    for path in IMAGES:
        data = files.get(path, b"")
        if not data.startswith(b"\x89PNG\r\n\x1a\n"):
            errors.append((path, "invalid PNG header"))
            continue
        pos = 8
        while pos < len(data):
            if len(data) - pos < 12:
                errors.append((path, "truncated PNG chunk"))
                break
            size = struct.unpack(">I", data[pos:pos + 4])[0]
            kind = data[pos + 4:pos + 8]
            if pos + 12 + size > len(data):
                errors.append((path, "truncated PNG chunk"))
                break
            if kind not in {b"IHDR", b"IDAT", b"IEND", b"sRGB", b"sBIT", b"gAMA", b"cHRM", b"pHYs"}:
                errors.append((path, "image metadata needs review: " + kind.decode("ascii", "replace")))
            pos += 12 + size

    return {"files": len(files), "text_files": text_count, "bytes": sum(map(len, files.values())),
            "resource_hashes_verified": verified_resources, "errors": sorted(errors)}


def main() -> int:
    result = check_files(staged_files())
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return bool(result["errors"])


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (ValueError, KeyError, subprocess.CalledProcessError) as error:
        raise SystemExit("Publication check could not complete: " + str(error))
