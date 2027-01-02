"""Offline Windows staging checks. Use synthetic files and the repository's public assets only."""
from binascii import crc32
from collections import Counter
import csv
import hashlib
import io
import json
from pathlib import Path
import re
import shutil
import struct
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import DEFAULT, patch
import wave
from zipfile import ZipFile
import zlib

sys.path.insert(0, str(Path(__file__).resolve().parent))
import package
import game_sources
import prepare_openal


@unittest.skipUnless(sys.platform == "win32", "Windows packaging checks only")
class PackageTest(unittest.TestCase):
    def setUp(self):
        base = Path(tempfile.gettempdir()).resolve()
        self.assertTrue(package.project_directory(base), "Set TEMP, TMP and TMPDIR to a project directory first.")
        tmp = tempfile.TemporaryDirectory(dir=base)
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)

    def test_binary_and_source_kits_include_all_translation_files(self):
        actual = {path.relative_to(package.ROOT).as_posix() for path in
                  (package.ROOT / "resources/i18n").rglob("*.json")}
        self.assertIn("resources/i18n/en/forms.json", actual)
        self.assertIn("resources/i18n/zh-CN/forms.json", actual)
        self.assertEqual(actual, set(game_sources.language_files(actual)))
        package.stage_languages(self.root)
        self.assertEqual(actual, {path.relative_to(self.root).as_posix() for path in self.root.rglob("*.json")})
        for name in actual:
            self.assertEqual((package.ROOT / name).read_bytes(), (self.root / name).read_bytes())

    def test_new_language_files_require_pairs_and_unique_matching_translation_keys(self):
        packs = self.root / "resources/i18n"
        packs.mkdir(parents=True)
        (packs / "languages.json").write_text('{"languages":{}}', "utf8")
        for tag in ("en", "zh-CN"):
            (packs / tag).mkdir()
            for name in ("game", "forms", "new-feature"):
                (packs / tag / f"{name}.json").write_text('{"' + name + '.label":"ok"}', "utf8")
        with patch.object(package, "ROOT", self.root):
            stage = self.root / "success"
            package.stage_languages(stage)
            for tag in ("en", "zh-CN"):
                self.assertTrue((stage / "resources/i18n" / tag / "new-feature.json").is_file())
            extra = packs / "zh-CN/new-feature.json"
            extra.unlink()
            with self.assertRaisesRegex(ValueError, "new-feature.json"):
                package.stage_languages(self.root / "missing")
            extra.write_text('{\n "x":"a" "y":"b"}', "utf8")
            with self.assertRaisesRegex(ValueError, "new-feature.json.*line 2"):
                package.stage_languages(self.root / "malformed")
            for case, text in enumerate(['{"unknown":"x"}', '{"game.label":"x"}', '{"value":true}',
                                          '{"new-feature.label":"a","new-feature.label":"b"}']):
                with self.subTest(case=case), self.assertRaises(ValueError):
                    extra.write_text(text, "utf8")
                    package.stage_languages(self.root / str(case))

    def test_full_jdk_rejects_substituted_archive_before_extraction(self):
        source = self.root / "jdk.zip"
        source.write_bytes(b"unexpected")
        for platform in ("windows", "linux"):
            target = self.root / platform
            with self.assertRaisesRegex(ValueError, "official Eclipse Temurin"):
                package.runtime(source, target, platform)
            self.assertFalse(target.exists())

    def test_project_directories_allow_explicit_drives_and_workspace_children_only(self):
        with patch.object(package, "ROOT", Path("D:/workspace/game")):
            for name in ("Z:/cyan_potion/releases/game", "E:/CYAN_POTION/tmp/package",
                         "D:/workspace/game/src/module/target/releases/game"):
                self.assertTrue(package.project_directory(Path(name)), name)
            for name in ("Z:/", "Z:/cyan_potion", "Z:/cyan_potion-other/tmp", "Z:/cyan_potion/../tmp",
                         "D:/workspace/game-old/release", "Z:cyan_potion/tmp", "//server/share/cyan_potion/tmp"):
                self.assertFalse(package.project_directory(Path(name)), name)

    def test_game_license_requires_unmodified_agpl_text_without_a_second_copy(self):
        original = self.root / "input"
        package.game_license(original)
        text = original / "LICENSE"
        self.assertEqual([text], list(original.iterdir()))
        self.assertEqual((package.ROOT / "LICENSE").read_bytes(), text.read_bytes())
        with patch.object(package, "ROOT", original):
            text.write_bytes(text.read_bytes()[:-1])
            with self.assertRaisesRegex(ValueError, "Unexpected AGPL-3.0-only game license"):
                package.game_license(self.root / "changed")
            text.unlink()
            with self.assertRaises(FileNotFoundError):
                package.game_license(self.root / "missing")

    def test_distribute_original_codex_notices_and_fail_on_missing_files(self):
        original = package.HERE / "licenses/codex"
        stage = self.root / "release"
        package.codex_notices(stage)
        supplied = stage / "licenses/codex"
        self.assertEqual({p.name for p in original.iterdir() if not p.name.startswith(".")},
                         {p.name for p in supplied.iterdir()})
        self.assertIn("Ratatui", (supplied / "NOTICE").read_text("utf-8"))
        for name in package.CODEX_NOTICES:
            self.assertEqual((original / name).read_bytes(), (supplied / name).read_bytes())
        (supplied / "NOTICE").unlink()
        with patch.object(package, "HERE", stage), self.assertRaises((ValueError, OSError)):
            package.codex_notices(self.root / "missing")

    def test_codex_rust_sources_match_original_bytes_and_platform_binaries(self):
        package.codex_notices(self.root)
        supplied = self.root / "licenses/codex"
        notices = (supplied / "RUST-NOTICES.txt").read_bytes()
        index = (supplied / "NATIVE-SOURCES.md").read_text("utf-8")
        for name in ("RUST-NOTICES.txt", "RUST-SOURCES.tsv", "GIT-SOURCES.tsv"):
            self.assertIn(f"]({name})", index)
        spans = {}
        mappings = {}
        for table, source, count in (("RUST-SOURCES.tsv", "archive", 106), ("GIT-SOURCES.tsv", "manifest", 6)):
            with (supplied / table).open(encoding="utf-8", newline="") as stream:
                rows = list(csv.DictReader(stream, delimiter="\t"))
            self.assertEqual(count, len(rows))
            for row in rows:
                key = row["name"], row["version"]
                self.assertEqual("MIT", row["license"], key)
                self.assertRegex(row[source + "_sha256"], "^[0-9a-f]{64}$")
                start, length = int(row["notice_start_byte"]), int(row["notice_bytes"])
                self.assertTrue(0 <= start < start + length <= len(notices), key)
                data = notices[start:start + length]
                digest = hashlib.sha256(data).hexdigest()
                self.assertEqual(row["license_sha256"], digest, key)
                self.assertEqual(spans.setdefault(digest, (start, length)), (start, length), key)
                # A separate COPYRIGHT row must keep the same package-to-binary mapping.
                paths = row["windows_binaries"], row["linux_binaries"]
                self.assertTrue(any(paths), key)
                self.assertEqual(mappings.setdefault(key, paths), paths, key)
        self.assertEqual(85, len(spans))
        self.assertEqual(109, len(mappings))
        self.assertEqual(84, sum(all(paths) for paths in mappings.values()))
        prefix = f"runtime/codex/{package.codex.VERSION}/"
        for column, suffix, versions, counts in (
            (0, ".exe", 94, {"bin/codex": 90, "bin/codex-code-mode-host": 28, "bin/codex-exec-server": 57,
                             "codex-path/rg": 2, "codex-resources/voice/bin/codex-voice-host": 8,
                             "codex-resources/codex-command-runner": 3,
                             "codex-resources/codex-windows-sandbox-setup": 20}),
            (1, "", 99, {"bin/codex": 92, "bin/codex-code-mode-host": 27, "bin/codex-exec-server": 55,
                         "codex-path/rg": 2, "codex-resources/voice/bin/codex-voice-host": 12}),
        ):
            self.assertEqual(versions, sum(bool(paths[column]) for paths in mappings.values()))
            observed = Counter()
            for paths in mappings.values():
                if paths[column]:
                    files = paths[column].split(",")
                    self.assertEqual(sorted(set(files)), files)
                    observed.update(files)
            self.assertEqual({prefix + name + suffix: n for name, n in counts.items()}, observed)

    def test_codex_rust_notices_reject_rewritten_bytes_or_changed_index(self):
        for name in ("RUST-NOTICES.txt", "RUST-SOURCES.tsv", "GIT-SOURCES.tsv"):
            with self.subTest(name=name):
                stage = self.root / name
                package.codex_notices(stage)
                path = stage / "licenses/codex" / name
                data = path.read_bytes()
                path.write_bytes(data.replace(b"\r\n", b"\n") if name.endswith(".txt") else data + b"\n")
                with patch.object(package, "HERE", stage), self.assertRaisesRegex(ValueError, "SHA-256 mismatch"):
                    package.codex_notices(stage / "changed")

    def test_windows_crt_notice_checks_both_distributions_of_vcruntime(self):
        name = "licenses/runtime/WINDOWS-CRT.md"
        lines = (package.HERE / name).read_text("utf-8").splitlines()
        origins = dict(line.strip("| ").split(" | ")[::2] for line in lines if line.startswith("| runtime/"))
        java = "runtime/java/bin/"
        voice = "runtime/codex/0.180.0/codex-resources/voice/bin/"
        self.assertEqual({java + "msvcp140.dll", java + "vcruntime140.dll", java + "vcruntime140_1.dll",
                          voice + "vcruntime140.dll"}, set(origins))
        self.assertNotEqual(origins[java + "vcruntime140.dll"], origins[voice + "vcruntime140.dll"])
        with patch.object(package, "digest", wraps=package.digest) as digest:
            stage = self.root / "verified"
            digest.side_effect = lambda path: origins.get(path.relative_to(stage).as_posix(), DEFAULT)
            package.windows_crt_notice(stage)
            self.assertEqual((package.HERE / name).read_bytes(), (stage / name).read_bytes())
            stage = self.root / "mismatch"
            origins[java + "vcruntime140.dll"] = origins[voice + "vcruntime140.dll"]
            with self.assertRaisesRegex(ValueError, "runtime/java/bin/vcruntime140"):
                package.windows_crt_notice(stage)

    def test_codex_native_licenses_match_upstream_bytes_and_source_index(self):
        package.codex_notices(self.root)
        supplied = self.root / "licenses/codex"
        self.assertIn("](NATIVE-SOURCES.md)", (supplied / "SOURCES.md").read_text("utf-8"))
        index = (supplied / "NATIVE-SOURCES.md").read_text("utf-8").splitlines()
        expected = {
            "V8-LICENSE.txt": "6ab33af8774a0f396ee3aeeb761e3229057682d6f9fa7f572e390c2cb3a6e509",
            "rusty_v8-LICENSE.txt": "1c6356fb751d45f0c53093ebf8a7f5e580e802f51999178e19d60f3ec39e147d",
            "OpenSSL-LICENSE.txt": "7d5450cb2d142651b8afa315b5f238efc805dad827d91ba367d8516bc9d49e7a",
        }
        for name, sha256 in expected.items():
            with self.subTest(name=name):
                self.assertEqual(sha256, package.digest(supplied / name))
                self.assertTrue(any(f"]({name})" in row and sha256 in row for row in index))

    def test_proggyclean_license_and_source_match_both_native_nuklear_entries(self):
        package.proggy_notices(self.root)
        license_file = "licenses/font/ProggyClean-LICENSE.txt"
        source_file = "licenses/font/ProggyClean-SOURCES.md"
        sha256 = "fe61d069df303c697e04200f5f8232c2cb09dd3572f4357b323469f7d592d142"
        self.assertEqual(sha256, package.digest(self.root / license_file))
        self.assertIn("Copyright (c) 2004, 2005 Tristan Grimmer", (self.root / license_file).read_text("utf-8"))
        index = (self.root / source_file).read_text("utf-8")
        self.assertIn(sha256, index)
        self.assertIn("](ProggyClean-LICENSE.txt)", index)
        lwjgl = "licenses/script/LWJGL3/LICENSE.md"
        for platform in ("windows", "linux"):
            native = f"lwjgl-nuklear-3.4.3-natives-{platform}.jar"
            self.assertIn(f"lib/{native}!/{platform}/x64/", index)
            indexed = package.license_locations(Path(native), []).split(", ")
            self.assertTrue({lwjgl, license_file, source_file, "licenses/lwjgl/nuklear/nuklear-4.13.3-LICENSE.txt"}
                            .issubset(indexed))
        for name in ("lwjgl-nuklear-3.4.3.jar", "lwjgl-stb-3.4.3-natives-linux.jar"):
            indexed = package.license_locations(Path(name), []).split(", ")
            self.assertIn(lwjgl, indexed)
            self.assertNotIn(license_file, indexed)
            self.assertNotIn(source_file, indexed)

    def test_assimp_indexes_platform_notices_and_preserves_upstream_bytes(self):
        assimp = package.LWJGL["notices"]["lwjgl-assimp"]
        prefix = "licenses/lwjgl/assimp/"
        for name, year in (("pugixml-02087824-LICENSE.txt", "2025"), ("pugixml-LICENSE.txt", "2026")):
            original = package.HERE / prefix / name
            self.assertIn(b"\r\n", original.read_bytes())
            self.assertIn("2006-" + year, original.read_text("utf-8"))
        for name in ("NOTICE.md", "binaries.tsv", "pugixml-LICENSE.txt", "pugixml-02087824-LICENSE.txt",
                     "zlib-1.3.1-NOTICE.txt", "earcut-LICENSE.txt", "minizip-unzip-LICENSE.txt",
                     "picomodel-LICENSE.txt", "stb_image-LICENSE.txt"):
            self.assertIn(prefix + name, assimp)
        for suffix in ("", "-natives-windows", "-natives-linux"):
            jar = Path(f"lwjgl-assimp-3.4.3{suffix}.jar")
            self.assertTrue(assimp.keys() <= set(package.license_locations(jar, []).split(", ")))

    def test_lwjgl_sources_and_notices_are_pinned_and_staged_offline(self):
        archive = self.root / "test.tar.gz"
        with self.assertRaisesRegex(ValueError, "--openal-sources"):
            package.lwjgl_notices(self.root / "missing", archive)
        archive.write_bytes(b"synthetic archive")
        with self.assertRaisesRegex(ValueError, "SHA-256 mismatch"):
            package.lwjgl_notices(self.root / "changed", archive)
        record = package.LWJGL["notices"]["lwjgl-openal"]["licenses/lwjgl/openal/" + package.OPENAL_SOURCE]
        self.assertIn("b874cc37a1ea0c094e7d369d892d37d2cda29239", record["url"])
        stage = self.root / "release"
        with patch.dict(record, sha256=package.digest(archive)):
            package.lwjgl_notices(stage, archive)
        self.assertEqual(package.LWJGL_SHA256, package.digest(stage / package.LWJGL_INDEX))
        self.assertEqual(83, len(package.LWJGL["jars"]))
        shaderc = package.LWJGL["notices"]["lwjgl-shaderc"]
        self.assertEqual({file.name for file in (package.HERE / "licenses/lwjgl/shaderc").iterdir()},
                         {Path(name).name for name in shaderc})
        for jar in package.LWJGL["jars"]:
            if jar.startswith("lwjgl-shaderc-"):
                self.assertTrue(set(shaderc).issubset(package.license_locations(Path(jar), []).split(", ")))
        indexed = set()
        for jar in package.LWJGL["jars"]:
            indexed.update(package.license_locations(Path(jar), []).split(", "))
        self.assertEqual(indexed - package.PROGGY_NOTICES.keys(),
                         {file.relative_to(stage).as_posix() for file in stage.rglob("*") if file.is_file()})
        with self.assertRaisesRegex(ValueError, "Unreviewed LWJGL"):
            package.license_locations(Path("lwjgl-openal-3.4.4-natives-linux.jar"), [])
        # Substituting both an original and its packaged catalog cannot change the pinned inputs.
        with patch.object(package, "HERE", stage):
            (stage / "licenses/lwjgl/lz4/lz4-1.10.0-LICENSE.txt").write_bytes(b"changed")
            with self.assertRaisesRegex(ValueError, "SHA-256 mismatch: .*lz4-1.10.0"):
                package.lwjgl_notices(self.root / "replaced", archive)
            (stage / package.LWJGL_INDEX).write_bytes(b"{}")
            with self.assertRaisesRegex(ValueError, "Unexpected LWJGL source catalog"):
                package.lwjgl_catalog()

    def test_openal_preparation_verifies_both_inputs_and_reuses_cache_offline(self):
        source = self.root / "local.tar.gz"
        source.write_bytes(b"synthetic source")
        cache = self.root / "inputs/openal" / package.OPENAL_SOURCE
        with (patch.object(package, "OPENAL_CACHE", cache),
              patch.object(prepare_openal, "SIZE", source.stat().st_size),
              patch.dict(prepare_openal.SOURCE, sha256=package.digest(source)),
              patch.object(prepare_openal, "build_opener") as opener):
            opener.return_value.open.return_value = io.BytesIO(source.read_bytes() + b"!")
            with self.assertRaisesRegex(ValueError, "SHA-256"):
                prepare_openal.prepare()
            self.assertFalse(cache.parent.exists())
            self.assertEqual(cache, prepare_openal.prepare(source))
            self.assertEqual(cache, prepare_openal.prepare())
            self.assertEqual(source.read_bytes(), cache.read_bytes())
            cache.write_bytes(b"invalid")
            with self.assertRaisesRegex(ValueError, "SHA-256"):
                prepare_openal.prepare()
            self.assertEqual(b"invalid", cache.read_bytes())
            opener.return_value.open.assert_called_once_with(prepare_openal.SOURCE["url"], timeout=90)
            with self.assertRaisesRegex(ValueError, "redirect"):
                opener.call_args.args[0].redirect_request(None, None, 302, "", {}, "https://example.invalid")

    def test_missing_or_replaced_proggyclean_notices_block_staging(self):
        original = self.root / "input"
        package.proggy_notices(original)
        for relative in ("licenses/font/ProggyClean-LICENSE.txt", "licenses/font/ProggyClean-SOURCES.md"):
            with self.subTest(relative=relative), patch.object(package, "HERE", original):
                path = original / relative
                data = path.read_bytes()
                path.unlink()
                with self.assertRaises((OSError, ValueError)):
                    package.proggy_notices(self.root / ("missing-" + path.name))
                path.write_bytes(b"!" + data[1:])
                with self.assertRaisesRegex(ValueError, "Unexpected ProggyClean notice"):
                    package.proggy_notices(self.root / ("changed-" + path.name))
                path.write_bytes(data)

    def font_fixture(self):
        data = b"OTTO synthetic Adobe test input"
        font = self.root / "font.otf"
        font.write_bytes(data)
        self.enterContext(patch.multiple(package.prepare_font, SIZE=len(data), SHA256=package.digest(font)))
        return font

    def test_source_han_pins_and_offline_cached_or_explicit_staging_on_both_platforms(self):
        adobe = package.prepare_font
        index = (package.HERE / "licenses/font/source-han-sans/SOURCES.md").read_text("utf-8")
        self.assertIn(adobe.URL, index)
        self.assertIn(adobe.SHA256, index)
        self.assertIn(f"{adobe.SIZE:,} bytes", index)
        font = self.font_fixture()
        cached = self.root / "inputs/2.000R" / adobe.NAME
        settings = package.ROOT / package.SETTINGS
        original = settings.read_bytes()

        def game_jar(source, stage, platform):
            (stage / "app").mkdir()
            return "app/fixture.jar", "1"

        with (patch.object(adobe, "CACHE", cached), patch.object(adobe, "build_opener", side_effect=AssertionError),
              patch.object(package.prepare_tools, "stage"),
              patch.object(package, "game_jar", side_effect=game_jar),
              patch.object(package, "dependencies", return_value=[]),
              patch.object(package, "runtime", return_value="25"), patch.object(package.codex, "install"),
              patch.object(package, "windows_crt_notice")):
            for platform in ("windows", "linux"):
                output = self.root / platform
                argv = ["package.py", "--output", str(output), "--platform", platform,
                        "--game-jar", "fixture.jar", "--codex-archive", str(font)]
                if platform == "windows":
                    argv.extend(["--source-han-font", str(font)])
                else:
                    with patch.object(sys, "argv", argv), self.assertRaisesRegex(ValueError, "prepare_font.py"):
                        package.main()
                    self.assertFalse(output.exists())
                    self.assertEqual(cached, adobe.prepare(font))
                with patch.object(sys, "argv", argv):
                    package.main()
                self.assertEqual(original, settings.read_bytes())
                self.assertEqual(original.replace(b"SourceHanSans-Normal.ttc", adobe.NAME.encode("ascii")),
                                 (output / package.SETTINGS).read_bytes())
                self.assertFalse((output / package.WORKSPACE_FONT).exists())
                self.assertEqual(font.read_bytes(), (output / package.FONT).read_bytes())
                sums = (output / "SHA256SUMS").read_text("utf-8")
                self.assertNotIn(".ttc", sums)
                self.assertNotIn("licenses/GPL-3.0.txt", sums)
                self.assertIn("AGPL-3.0-only", (output / "README.txt").read_text("utf-8"))
                for relative in ("LICENSE", package.FONT, "licenses/font/source-han-sans/LICENSE",
                                 "licenses/font/source-han-sans/SOURCES.md"):
                    self.assertIn(f"{package.digest(output / relative)}  {relative}\n", sums)
                self.assertIn(package.digest(output / "licenses/font/source-han-sans/LICENSE"), index)

    def test_font_preparation_uses_fixed_url_once_and_preserves_invalid_cache(self):
        adobe = package.prepare_font
        font = self.font_fixture()
        cache = self.root / "runtimes/2.000R" / adobe.NAME
        with patch.object(adobe, "CACHE", cache), patch.object(adobe, "build_opener") as factory:
            opener = factory.return_value
            opener.open.return_value = io.BytesIO(b"OTTO short")
            with self.assertRaisesRegex(ValueError, "SHA-256"):
                adobe.prepare()
            self.assertFalse(cache.parent.exists())
            opener.open.reset_mock()
            opener.open.return_value = io.BytesIO(font.read_bytes())
            self.assertEqual(cache, adobe.prepare())
            self.assertEqual(cache, adobe.prepare())
            self.assertEqual(font.read_bytes(), cache.read_bytes())
            cache.write_bytes(b"bad")
            with self.assertRaisesRegex(ValueError, "SHA-256"):
                adobe.prepare()
            self.assertEqual(b"bad", cache.read_bytes())
            opener.open.assert_called_once_with(adobe.URL, timeout=90)
            with self.assertRaisesRegex(ValueError, "redirect"):
                factory.call_args.args[0].redirect_request(None, None, 302, "", {}, "https://example.invalid")

    def test_changed_linked_or_truncated_font_and_ambiguous_settings_block_staging(self):
        adobe = package.prepare_font
        font = self.font_fixture()
        data = font.read_bytes()
        with patch.object(adobe, "build_opener", side_effect=AssertionError):
            for invalid in (data[:-1], data + b"x", b"ttcf" + data[4:], data[:-1] + b"!", b"version https://git-lfs"):
                font.write_bytes(invalid)
                with self.assertRaisesRegex(ValueError, "SHA-256"):
                    adobe.read_local(font)
            font.write_bytes(data)
            (self.root / "duplicate.otf").hardlink_to(font)
            with self.assertRaisesRegex(ValueError, "links"):
                adobe.read_local(font)
        original = (package.ROOT / package.SETTINGS).read_bytes()
        settings = self.root / package.SETTINGS
        settings.parent.mkdir()
        for i, invalid in enumerate((original * 2, original.replace(b"ttfFile", b"other"),
                                     original.replace(b"runWithSteam=0", b"runWithSteam=1"))):
            settings.write_bytes(invalid)
            with patch.object(package, "ROOT", self.root), self.assertRaisesRegex(ValueError, "settings"):
                package.stage_source_han(self.root / str(i), font)
            self.assertEqual(invalid, settings.read_bytes())

    def test_public_list_excludes_extra_files_and_does_not_expand_on_manifest_change(self):
        public = self.root / "public"
        for name in package.PUBLIC:
            target = public / name
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(package.rules.PUBLIC / name, target)
        (public / "papers/private-draft.md").write_text("Synthetic draft.", encoding="utf-8")
        with patch.object(package.rules, "PUBLIC", public):
            stage = self.root / "clean"
            font = self.font_fixture()
            package.public_assets(stage, font)
            self.assertFalse((stage / "licenses/script/slf4j/LICENSE").exists())
            for name in ("ProggyClean-LICENSE.txt", "ProggyClean-SOURCES.md"):
                self.assertTrue((stage / "licenses/font" / name).is_file())
            copied = stage / "math_research_public"
            self.assertEqual(package.PUBLIC, {p.relative_to(copied).as_posix() for p in copied.rglob("*") if p.is_file()})
            config = public / "rules.json"
            policy = json.loads(config.read_text("utf-8"))
            policy["common"].append("papers/private-draft.md")
            config.write_text(json.dumps(policy), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "public rule paths"):
                package.public_assets(self.root / "changed", font)

    def test_public_bytes_match_across_checkouts_without_editing_either_source(self):
        expected = {name: (package.rules.PUBLIC / name).read_bytes().replace(b"\r\n", b"\n")
                    for name in package.PUBLIC}
        for label, newline in (("lf", b"\n"), ("crlf", b"\r\n")):
            source, staged = self.root / label, self.root / (label + "-staged")
            for name, data in expected.items():
                path = source / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(data.replace(b"\n", newline))
            with patch.object(package.rules, "PUBLIC", source):
                package.stage_public_rules(staged)
            for name, data in expected.items():
                self.assertEqual(data, (staged / name).read_bytes(), name)
                self.assertEqual(data.replace(b"\n", newline), (source / name).read_bytes(), name)

    def test_only_public_crlf_changes_preserving_bom_whitespace_and_unterminated_lines(self):
        original = package.rules.read_file
        data = b"\xef\xbb\xbfFirst line  \r\nSecond line\nThird line\t"

        def mixed(path):
            return data if path == package.rules.PUBLIC / "MEMORY.md" else original(path)

        staged = self.root / "staged"
        with patch.object(package.rules, "read_file", side_effect=mixed):
            package.stage_public_rules(staged)
        self.assertEqual(data.replace(b"\r\n", b"\n"), (staged / "MEMORY.md").read_bytes())
        other = self.root / "other.md"
        other.write_bytes(data)
        self.assertEqual(data, package.copy(other, self.root / "copy.md").read_bytes())

    def test_public_staging_rejects_binary_ambiguous_or_unknown_inputs(self):
        for index, (name, data) in enumerate((("MEMORY.md", b"a\x00b"), ("MEMORY.md", b"a\xffb"),
                                              ("MEMORY.md", b"a\rb"), ("future.bin", b"valid text"))):
            with self.subTest(name=name, index=index):
                (self.root / name).write_bytes(data)
                staged = self.root / str(index)
                with (patch.object(package.rules, "PUBLIC", self.root), patch.object(package, "PUBLIC", {name}),
                      self.assertRaisesRegex(ValueError, "public rule paths")):
                    package.stage_public_rules(staged)
                self.assertFalse((staged / name).exists())

    def test_staged_digest_detects_a_valid_text_change_after_validation(self):
        original = package.rules.check_package

        def change(public):
            original(public)
            path = public / package.rules.OPTIONAL_TESTS[0]
            path.write_bytes(path.read_bytes().replace(b"\n", b"\r\n"))

        with (patch.object(package.rules, "check_package", side_effect=change),
              self.assertRaisesRegex(ValueError, "public rule paths")):
            package.stage_public_rules(self.root / "staged")

    def test_checks_the_staged_public_bytes_before_copying_other_assets(self):
        original = package.rules.check_package
        marker = "synthetic-contact@example.invalid"
        for index, name in enumerate((package.rules.AUTHOR_TEMPLATE, "MEMORY.md",
                                      package.rules.TOPICS, *package.rules.OPTIONAL_TESTS)):
            with self.subTest(name=name):
                stage = self.root / str(index)
                public = stage / "math_research_public"

                def tamper(directory):
                    self.assertEqual(public, directory)
                    path = public / name
                    if name == package.rules.AUTHOR_TEMPLATE:
                        card = json.loads(path.read_bytes())
                        card["byline"]["title"] = "Synthetic"
                        path.write_text(json.dumps(card), encoding="utf-8")
                    else:
                        with path.open("a", encoding="utf-8") as writer:
                            writer.write("\n# " + marker + "\n")
                    return original(directory)

                with (patch.object(package.rules, "check_package", side_effect=tamper),
                      patch.object(package, "copy", side_effect=AssertionError("Unchecked rules reached the next asset")),
                      self.assertRaises(ValueError) as error):
                    package.public_assets(stage, None)
                self.assertNotIn(marker, str(error.exception))
                self.assertNotIn(str(stage), str(error.exception))

    def test_codex_archive_is_required_before_staging_or_attempting_a_download(self):
        output = self.root / "release"
        with patch.object(package.codex, "build_opener", side_effect=AssertionError):
            with (
                patch.object(sys, "argv", ["package.py", "--output", str(output), "--platform", "windows"]),
                patch.object(sys, "stderr", new_callable=io.StringIO) as errors,
                self.assertRaises(SystemExit) as stopped,
            ):
                package.main()
            self.assertEqual(2, stopped.exception.code)
            self.assertIn("--codex-archive", errors.getvalue())
            with self.assertRaisesRegex(ValueError, "--codex-archive"):
                package.build(output, SimpleNamespace(codex_archive=None))
        self.assertEqual([], list(self.root.iterdir()))

    def test_unverified_codex_stops_both_targets_before_publication(self):
        archive = self.root / "unverified.tar.gz"
        archive.write_bytes(b"synthetic local package")
        for platform in ("windows", "linux"):
            output = self.root / platform
            with (
                self.subTest(platform=platform),
                patch.object(sys, "argv", ["package.py", "--output", str(output), "--platform", platform,
                                           "--game-jar", "fixture.jar", "--codex-archive", str(archive)]),
                patch.object(package, "game_jar", return_value=("app/fixture.jar", "1")),
                patch.object(package, "public_assets"),
                patch.object(package, "dependencies", return_value=[]),
                patch.object(package, "runtime", return_value="25"),
                patch.object(package.codex, "build_opener", side_effect=AssertionError),
                patch.object(package.codex, "install", wraps=package.codex.install) as install,
            ):
                with self.assertRaisesRegex(ValueError, "Archive SHA-256 or size mismatch"):
                    package.main()
                self.assertEqual((package.codex.PACKAGES[platform + "-x64"], archive), install.call_args.args[1:])
                self.assertEqual([archive], list(self.root.iterdir()))

    def test_upgrade_never_publishes_over_the_install_or_inside_a_paper_workspace(self):
        install = self.root / "installed"
        workspace = install / "research-workspaces"
        paper = workspace / "paper-42"
        paper.mkdir(parents=True)
        draft = paper / "Draft.lean"
        draft.write_bytes(b"synthetic work")
        archive = self.root / "fixture.tar.gz"
        archive.write_bytes(b"unused")
        for output in (install, workspace, paper / "release", install / "RESEARCH-WORKSPACES/other"):
            with (
                patch.object(package, "build", side_effect=AssertionError("must stop before staging")),
                patch.object(sys, "argv", ["package.py", "--platform", "windows", "--output", str(output),
                                           "--game-jar", "fixture.jar", "--codex-archive", str(archive)]),
                patch.object(sys, "stderr", new_callable=io.StringIO),
                self.assertRaises(SystemExit, msg=output) as stopped,
            ):
                package.main()
            self.assertEqual(2, stopped.exception.code)
        # A local work product is not an input even if named like a release dependency.
        manifest = self.root / "cp.txt"
        manifest.write_text(str(paper / "sample/1/sample-1.jar"), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "paper workspace"):
            package.dependencies(manifest, self.root / "new", "windows", "1")
        with self.assertRaisesRegex(ValueError, "research workspace"):
            list(package.release_files(install))
        self.assertEqual(b"synthetic work", draft.read_bytes())
        self.assertEqual([draft], list(paper.iterdir()))
        self.assertEqual([paper], list(workspace.iterdir()))

    def test_both_launch_paths_use_bundled_java_without_python(self):
        # Exercise the emitted scripts and the real JRE copy filter. The public
        # scoring references are data and are deliberately outside these paths.
        for platform in ("windows", "linux"):
            stage = self.root / platform
            (stage / "app").mkdir(parents=True)
            args = SimpleNamespace(platform=platform, game_jar=None, classpath=None, codex_archive="fixture",
                                   source_han_font=None, openal_sources=None, tools_dir=None, jre=self.runtime_fixture(platform))
            with (
                self.subTest(platform=platform),
                patch.object(package.prepare_tools, "stage") as tools,
                patch.object(package, "game_jar", return_value=("app/fixture.jar", "1")),
                patch.object(package, "public_assets"),
                patch.object(package, "dependencies", return_value=["lib/base.jar"]),
                patch.object(package.codex, "install"),
                patch.object(package, "codex_notices"),
                patch.object(package, "windows_crt_notice"),
            ):
                package.build(stage, args)
                tools.assert_called_once_with(None, platform, stage / "runtime")
                self.assertTrue((stage / "EULA.md").is_file())
                public = package.ET.parse(package.ROOT / "pom.xml").findtext("{*}version")
                guide = (stage / "README.en.txt").read_text("utf-8")
                self.assertIn(f"Version {public}  ·  {platform} x64", guide)
                self.assertIn("/releases/tag/v" + public, guide)
                self.assertIn("AGPL-3.0-only", (stage / "EULA.en.md").read_text("utf-8"))
                for doc in ("EULA.en.md", "README.en.txt"):
                    self.assertIn("  " + doc + "\n", (stage / "SHA256SUMS").read_text("utf-8"))
                self.assertIn("Laevateinn.cmd" if platform == "windows" else "Laevateinn.sh",
                              (stage / "README.en.txt").read_text("utf-8"))
                self.assertTrue((stage / "licenses/runtime/tool-sources.md").is_file())
                self.assertIn("research-workspaces/paper-<id>/", (stage / "README.txt").read_text("utf-8"))
                self.assertNotIn("research-workspaces", (stage / "SHA256SUMS").read_text("utf-8"))
                self.assertFalse((stage / "research-workspaces").exists())
                windows = platform == "windows"
                for item in ("resources/www/icon/laevateinn.ico", "Create-Shortcut.cmd"):
                    self.assertEqual(windows, (stage / item).is_file(), item)
                if windows:
                    shortcut = (stage / "Create-Shortcut.cmd").read_bytes()
                    self.assertIn(b"\r\n", shortcut)
                    self.assertNotIn(b"\n", shortcut.replace(b"\r\n", b""))
                launcher = stage / ("Laevateinn.cmd" if windows else "Laevateinn.sh")
                entry = launcher.read_text("utf-8")
                if windows:
                    self.assertIn(r"%~dp0app\launch.ps1", entry)
                    entry = (stage / "app/launch.ps1").read_text("utf-8")
                java = "runtime/java/bin/java.exe" if windows else "runtime/java/bin/java"
                self.assertTrue((stage / java).is_file())
                self.assertIn("./" + java, entry.replace("\\", "/"))
                self.assertIn("@app/classpath.args", entry)
                classpath = (stage / "app/classpath.args").read_text("ascii").splitlines()
                self.assertEqual(package.MAIN, classpath[-1])
                self.assertEqual("app/fixture.jar" + (";" if windows else ":") + "lib/base.jar", classpath[-2])
                python = r"(?i)\b(?:py[cdowz]?|(?:lib)?(?:pythonw?|pypy)\d*)\b"
                for path in (launcher, *(stage / "app").rglob("*"), *(stage / "runtime").rglob("*")):
                    relative = path.relative_to(stage).as_posix()
                    self.assertNotRegex(relative, python)
                    if path.suffix.lower() in {".cmd", ".bat", ".ps1", ".sh", ".args"}:
                        for line in path.read_text("utf-8").splitlines():
                            if not line.lstrip().lower().startswith(("# ", "rem ", "::")):
                                self.assertNotRegex(line, python, relative)

    def runtime_fixture(self, platform):
        root = self.root / (platform + "-jre")
        root.mkdir()
        fields = dict.fromkeys(("SOURCE", "SOURCE_REPO", "BUILD_SOURCE", "BUILD_SOURCE_REPO"), "fixture")
        fields.update(IMPLEMENTOR="Eclipse Adoptium", JAVA_VERSION="25", OS_NAME=platform,
                      OS_ARCH="x86_64", MODULES=" ".join(sorted(package.JAVA_MODULES)))
        (root / "release").write_text("".join(f'{k}="{v}"\n' for k, v in fields.items()), encoding="ascii")
        files = ["NOTICE", "conf/security/java.security", "lib/security/cacerts", "lib/jvm.cfg",
                 "bin/python.exe", "bin/py.exe", "bin/python3", "lib/python3.13/site.py", "bin/bootstrap.py",
                 "bin/Python313.dll", "lib/libpython3.13.so.1.0", "lib/libpypy3.11-c.so", "lib/fontconfig.py"]
        for module in package.JAVA_MODULES:
            files.extend(f"legal/{module}/{n}" for n in ("LICENSE", "ASSEMBLY_EXCEPTION", "ADDITIONAL_LICENSE_INFO"))
        if platform == "windows":
            files.extend(("bin/java.exe", "bin/server/jvm.dll", "bin/awt.dll", "bin/java.dll", "bin/jli.dll"))
            header = b"MZ" + bytes(58) + struct.pack("<I", 64) + b"PE\0\0\x64\x86"
        else:
            files.extend(("bin/java", "lib/server/libjvm.so", "lib/libawt.so", "lib/jspawnhelper",
                          "lib/libjli.so", "lib/libjava.so"))
            header = b"\x7fELF\x02\x01" + bytes(12) + b"\x3e\0"
        for name in files:
            path = root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(header)
        (root / "lib/modules").write_bytes(b"\xda\xda\xfe\xca")
        return root

    def test_runtime_rejects_missing_or_empty_java_launcher_libraries(self):
        for platform, libraries in (("windows", ("bin/jli.dll",)), ("linux", ("lib/libjli.so", "lib/libjava.so"))):
            source = self.runtime_fixture(platform)
            for library in libraries:
                path = source / library
                original = path.read_bytes()
                for state in ("missing", "empty"):
                    with self.subTest(platform=platform, library=library, state=state):
                        if state == "missing":
                            path.unlink()
                        else:
                            path.write_bytes(b"")
                        dest = self.root / platform / state / path.name
                        with self.assertRaisesRegex(ValueError, "Incomplete Temurin runtime"):
                            package.runtime(source, dest, platform)
                path.write_bytes(original)

    def test_rejects_old_jar_and_removes_incomplete_staging_area(self):
        output = self.root / "Windows 研究室 Læ"
        old = self.root / "old.jar"
        archive = self.root / "fixture.tar.gz"
        archive.write_bytes(b"unused")
        with ZipFile(old, "w") as jar:
            jar.writestr(package.MAIN.replace(".", "/") + ".class", b"")
        with patch.object(sys, "argv", ["package.py", "--output", str(output), "--platform", "windows",
                                        "--game-jar", str(old), "--codex-archive", str(archive)]):
            with self.assertRaisesRegex(ValueError, "Missing music in game jar"):
                package.main()
        self.assertCountEqual([old, archive], list(self.root.iterdir()))

    def test_missing_evening_bells_rejected_even_with_the_complete_score(self):
        legacy = self.game_jar(omit="laevateinn/music/bells.wav")
        with self.assertRaisesRegex(ValueError, "Missing music in game jar: laevateinn/music/bells.wav"):
            package.game_jar(legacy, self.root / "stage", "windows")

    def test_missing_or_truncated_long_score_is_rejected(self):
        track = "laevateinn/music/reading.ogg"
        missing = self.game_jar(omit=track)
        with self.assertRaisesRegex(ValueError, "Missing music in game jar: " + track):
            package.game_jar(missing, self.root / "stage", "windows")
        score = (package.GAME / "src/main/resources" / track).read_bytes()
        with self.assertRaisesRegex(ValueError, "Changed Vorbis score: " + track):
            package.check_music(io.BytesIO(score[:-1]), track)

    @staticmethod
    def silent_wav(frames):
        audio = io.BytesIO()
        with wave.open(audio, "wb") as stream:
            stream.setparams((2, 2, 8000, 0, "NONE", "not compressed"))
            stream.writeframes(bytes(4 * frames))
        return audio.getvalue()

    @staticmethod
    def draw_png(width=1672, height=941):
        """A small test double avoids copying the full portrait and scene set into every fixture."""
        def chunk(kind, data):
            return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", crc32(kind + data))

        header = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
        rows = zlib.compress(bytes((1 + width * 3) * height))
        return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + chunk(b"IDAT", rows) + chunk(b"IEND", b"")

    def game_jar(self, *, omit=None, override=None):
        """A minimal local release fixture with built-in card sheets and one frame of silence."""
        source = self.root / "desktop.jar"
        resources = package.GAME / "src/main/resources"
        metadata = f"META-INF/maven/com.xenoamess.cyan_potion/{package.MODULE}"
        files = {package.MAIN.replace(".", "/") + ".class": b"", "META-INF/MANIFEST.MF": b"",
                 "META-INF/LICENSE": (package.ROOT / "LICENSE").read_bytes(),
                 "META-INF/NOTICE": (resources / "META-INF/NOTICE").read_bytes(),
                 metadata + "/pom.properties": b"version=1",
                 metadata + "/pom.xml": b"", "story/prologue.json": b"{}", "log4j.properties": b"",
                 package.PINS: (resources / package.PINS).read_bytes()}
        client = resources / game_sources.ITCH_CLIENT
        if client.exists():
            files[client.name] = client.read_bytes()
        files.update(dict.fromkeys(package.CUES, self.silent_wav(1)))
        files.update({name: (resources / name).read_bytes() for name in package.SCORES})
        files.update(dict.fromkeys(package.DRAW_PORTRAITS | package.DRAW_SCENES, self.draw_png()))
        for image in {"art/studio.png", *package.EXPRESSIONS, *package.TOPIC_CARDS, *package.DISCARD_CARDS}:
            files[image] = (resources / image).read_bytes()
        files.update(override or {})
        with ZipFile(source, "w") as jar:
            for name, data in files.items():
                if name != omit:
                    jar.writestr(name, data)
        return source

    def test_game_jar_requires_the_exact_license_and_copyright_notice(self):
        source = self.game_jar()
        for platform in ("windows", "linux"):
            self.assertEqual(("app/laevateinn.jar", "1"),
                             package.game_jar(source, self.root / platform, platform))
        with ZipFile(source) as jar:
            notices = {entry: jar.read(entry) for entry in ("META-INF/LICENSE", "META-INF/NOTICE")}
        for entry, original in notices.items():
            changed = bytes([original[0] ^ 1]) + original[1:]
            for case, options in (("missing", {"omit": entry}), ("changed", {"override": {entry: changed}})):
                with self.subTest(entry=entry, case=case), tempfile.TemporaryDirectory(dir=self.root) as stage:
                    source = self.game_jar(**options)
                    with self.assertRaisesRegex(ValueError, entry):
                        package.game_jar(source, Path(stage), "windows")

    def test_checks_all_builtin_scores_and_cues(self):
        for track in package.MUSIC:
            with self.subTest(track=track), (package.GAME / "src/main/resources" / track).open("rb") as stream:
                package.check_music(stream, track)

    def test_jar_rejects_an_unexpected_itch_client(self):
        source = self.game_jar(override={game_sources.ITCH_CLIENT: b"unexpected-test-id"})
        with self.assertRaisesRegex(ValueError, game_sources.ITCH_CLIENT):
            package.game_jar(source, self.root / "stale", "windows")

    def test_same_game_jar_needs_unique_codex_pins_for_both_targets(self):
        pins = (package.GAME / "src/main/resources" / package.PINS).read_bytes().splitlines()
        for platform in ("windows", "linux"):
            key = (platform + "-x64").encode("ascii")
            own = next(line for line in pins if line.startswith(key + b"="))
            for case, lines in (("override", [*pins, key + b":wrong"]), ("missing-other", [own])):
                with self.subTest(platform=platform, case=case):
                    jar = self.game_jar(override={package.PINS: b"\r\n".join(lines)})
                    with self.assertRaisesRegex(ValueError, "Codex executable pins"):
                        package.game_jar(jar, self.root / f"{platform}-{case}", platform)

    def test_rejects_truncated_wav_even_with_valid_jar_crc(self):
        track = "laevateinn/music/bells.wav"
        audio = self.silent_wav(16385)
        for missing in (4, 2):
            with self.subTest(missing=missing), tempfile.TemporaryDirectory(dir=self.root) as stage:
                source = self.game_jar(override={track: audio[:-missing]})
                with ZipFile(source) as jar:
                    self.assertIsNone(jar.testzip())
                with self.assertRaisesRegex(ValueError, "PCM frame") as error:
                    package.game_jar(source, Path(stage), "windows")
                self.assertIn(track, str(error.exception))

    def test_rejects_partial_frame_even_if_wav_chunk_sizes_match(self):
        # The header's reported frame count rounds a six-byte data chunk down to one frame.
        short = bytearray(self.silent_wav(2)[:-2])
        struct.pack_into("<I", short, 4, len(short) - 8)
        struct.pack_into("<I", short, 40, 6)
        with self.assertRaisesRegex(ValueError, r"PCM frames.*partial\.wav"):
            package.check_music(io.BytesIO(short), "partial.wav")

    def test_names_the_track_with_a_broken_header(self):
        with self.assertRaisesRegex(ValueError, r"Invalid WAV file: short\.wav"):
            package.check_music(io.BytesIO(b"RIFF"), "short.wav")

    def test_draw_pool_allowlist_matches_the_game_enums(self):
        java = package.GAME / "src/main/java/com/xenoamess/cyan_potion/laevateinn"
        for enum, count, folder, images in (
                ("StudioDrawSubject", 32, "art/draw-pools", package.DRAW_PORTRAITS),
                ("StudioDrawPool", 9, "art/draw-pools/scenes", package.DRAW_SCENES)):
            with self.subTest(enum=enum):
                source = (java / (enum + ".java")).read_text(encoding="utf-8")
                names = re.findall(r"^\s+([A-Z]+)\(", source, re.MULTILINE)
                self.assertEqual(count, len(names))
                self.assertEqual({f"{folder}/{name}.png" for name in names}, images)

    def test_draw_pool_requires_each_portrait_and_scene_at_its_exact_path(self):
        for name in ("art/draw-pools/AG.png", "art/draw-pools/scenes/MIXED.png"):
            with self.subTest(name=name), tempfile.TemporaryDirectory(dir=self.root) as stage:
                jar = self.game_jar(omit=name)
                with self.assertRaisesRegex(ValueError, "Missing draw-pool images") as error:
                    package.game_jar(jar, Path(stage), "linux")
                self.assertIn(name, str(error.exception))

    def test_draw_pool_rejects_extra_files_wrong_case_and_swapped_folders(self):
        for extra in ("ZZ.png", "ac.png", "MIXED.png", "scenes/AC.png", "scenes/mixed.png", "scenes/notes.txt"):
            with self.subTest(extra=extra), tempfile.TemporaryDirectory(dir=self.root) as stage:
                jar = self.game_jar(override={"art/draw-pools/" + extra: b"extra"})
                with self.assertRaisesRegex(ValueError, "Unexpected game jar contents"):
                    package.game_jar(jar, Path(stage), "windows")

    def test_draw_pool_checks_png_signature_dimensions_and_ihdr_crc(self):
        good = self.draw_png()
        bad_crc = good[:32] + bytes([good[32] ^ 1]) + good[33:]
        for name in ("art/draw-pools/CO.png", "art/draw-pools/scenes/PROBABILITY.png"):
            for label, data, reason in (("signature", b"not PNG", "Missing PNG data"),
                                        ("short", good[:32], "1672x941"), ("crc", bad_crc, "1672x941"),
                                        ("width", self.draw_png(width=1671), "1672x941"),
                                        ("height", self.draw_png(height=940), "1672x941")):
                with self.subTest(name=name, case=label), tempfile.TemporaryDirectory(dir=self.root) as stage:
                    jar = self.game_jar(override={name: data})
                    with self.assertRaisesRegex(ValueError, reason) as error:
                        package.game_jar(jar, Path(stage), "windows")
                    self.assertIn(name, str(error.exception))

    def test_accepts_all_ten_builtin_topic_card_sheets(self):
        cards = package.GAME / "src/main/resources/art/topic-cards"
        self.assertEqual(10, len(package.TOPIC_CARDS))
        self.assertEqual({f"art/topic-cards/{p.name}" for p in cards.glob("*.png")}, package.TOPIC_CARDS)
        self.assertEqual({f"art/topic-cards/discard/{p.name}" for p in cards.glob("*.png")}, package.DISCARD_CARDS)
        self.assertEqual({f"art/topic-cards/discard/{p.name}" for p in (cards / "discard").glob("*.png")},
                         package.DISCARD_CARDS)
        self.assertEqual(("app/laevateinn.jar", "1"), package.game_jar(self.game_jar(), self.root / "out", "windows"))

    def test_missing_card_sheet_fails_with_the_exact_filename(self):
        jar = self.game_jar(omit="art/topic-cards/chalk.png")
        with self.assertRaisesRegex(ValueError, r"Missing topic-card sheets.*art/topic-cards/chalk\.png"):
            package.game_jar(jar, self.root / "stage", "windows")

    def test_original_sheet_cannot_replace_a_missing_discard_card(self):
        jar = self.game_jar(omit="art/topic-cards/discard/chalk.png")
        with self.assertRaisesRegex(ValueError, r"Missing discard cards.*art/topic-cards/discard/chalk\.png"):
            package.game_jar(jar, self.root / "stage", "windows")

    def test_card_folder_does_not_allow_extra_sheets_or_other_files(self):
        sheet = (package.GAME / "src/main/resources/art/topic-cards/campus.png").read_bytes()
        for extra in ("preview.png", "notes.txt", "CAMPUS.png", "discard/other.png",
                      "discard/notes.txt", "discard/CAMPUS.png"):
            with self.subTest(extra=extra):
                jar = self.game_jar(override={"art/topic-cards/" + extra: sheet})
                with tempfile.TemporaryDirectory(dir=self.root) as stage:
                    with self.assertRaisesRegex(ValueError, "Unexpected game jar contents"):
                        package.game_jar(jar, Path(stage), "windows")

    def test_card_sheets_need_png_data_and_six_horizontal_tiles(self):
        studio = (package.GAME / "src/main/resources/art/studio.png").read_bytes()
        truncated = b"\x89PNG\r\n\x1a\n" + package.CARD_HEADER
        for label, data, reason in (("invalid", b"placeholder", "Missing PNG data"),
                                    ("truncated", truncated, "1344x278"), ("wrong-size", studio, "1344x278")):
            with self.subTest(label=label):
                jar = self.game_jar(override={"art/topic-cards/orbit.png": data})
                with self.assertRaisesRegex(ValueError, reason):
                    package.game_jar(jar, self.root / label, "windows")

    def test_discard_cards_require_one_rgba_tile_with_a_valid_png_header(self):
        name = "art/topic-cards/discard/orbit.png"
        card = (package.GAME / "src/main/resources" / name).read_bytes()

        def changed(width=224, height=278, depth=8, color=6, interlace=0):
            ihdr = struct.pack(">4sIIBBBBB", b"IHDR", width, height, depth, color, 0, 0, interlace)
            return card[:12] + ihdr + struct.pack(">I", crc32(ihdr)) + card[33:]

        bad_crc = card[:32] + bytes([card[32] ^ 1]) + card[33:]
        for label, data, reason in (("signature", b"not PNG", "Missing PNG data"),
                                    ("short", card[:32], "224x278"), ("crc", bad_crc, "224x278"),
                                    ("sheet", changed(width=1344), "224x278"),
                                    ("height", changed(height=277), "224x278"),
                                    ("rgb", changed(color=2), "RGBA"), ("invalid-depth", changed(depth=1), "RGBA"),
                                    ("interlaced", changed(interlace=1), "RGBA")):
            with self.subTest(label=label), tempfile.TemporaryDirectory(dir=self.root) as stage:
                jar = self.game_jar(override={name: data})
                with self.assertRaisesRegex(ValueError, reason) as error:
                    package.game_jar(jar, Path(stage), "windows")
                self.assertIn(name, str(error.exception))

    def test_indexes_embedded_third_party_notices_alongside_external_and_jar_licenses(self):
        notices = ("META-INF/LICENSE", "META-INF/licenses/SDL_GameControllerDB.txt",
                   "META-INF/FastDoubleParser-ThirdParty-LICENSE", "META-INF/licenses/asm-license.txt")
        row = package.license_locations(Path("base-1.jar"), [*notices, "META-INF/MANIFEST.MF"])
        self.assertCountEqual(["licenses/cyan_potion/LICENSE", *("jar!/" + n for n in notices)], row.split(", "))

    def test_slf4j_sidecar_matches_the_api_jar_and_preserves_other_notices(self):
        lib = self.root / "lib"
        lib.mkdir()
        locations = {}
        for artifact in ("slf4j-api", "slf4j-reload4j", "jcl-over-slf4j"):
            source = lib / f"{artifact}-2.0.20.jar"
            with ZipFile(source, "w") as jar:
                jar.writestr("META-INF/LICENSE.txt", artifact.encode() + b"\r\n")
                jar.writestr("META-INF/NOTICE", b"notice")
                locations[source.name] = package.license_locations(source, jar.namelist())
        package.slf4j_notice(self.root, locations)
        notice = "licenses/script/slf4j/LICENSE"
        self.assertEqual(b"slf4j-api\r\n", (self.root / notice).read_bytes())
        for name, row in locations.items():
            expected = ["jar!/META-INF/LICENSE.txt", "jar!/META-INF/NOTICE"]
            if name.startswith("slf4j-api-"):
                expected.append(notice)
            self.assertEqual(expected, row.split(", "))

    def test_slf4j_notice_rejects_missing_or_ambiguous_sources(self):
        source = self.root / "lib/slf4j-api-2.0.20.jar"
        source.parent.mkdir()
        for names in ([], [source.name, "slf4j-api-2.0.19.jar"]):
            with self.assertRaisesRegex(ValueError, "exactly one SLF4J API"):
                package.slf4j_notice(self.root, dict.fromkeys(names, ""))
        for content in (None, b" \r\n"):
            with ZipFile(source, "w") as jar:
                if content is not None:
                    jar.writestr("META-INF/LICENSE.txt", content)
            with self.assertRaisesRegex(ValueError, "nonempty"):
                package.slf4j_notice(self.root, {source.name: ""})
        self.assertFalse((self.root / "licenses/script/slf4j/LICENSE").exists())

    def test_supplemental_notices_are_pinned_and_in_both_release_inventories(self):
        source = package.HERE / "supplemental-licenses"
        catalog = json.loads((source / "SOURCES.json").read_bytes())
        self.assertEqual({"commonmark", "groovy", "jbig2", "joml", "jxinput", "stax2-api", "unicode", "woodstox-core"},
                         set(catalog))
        prefix = "licenses/supplemental/"
        expected = {prefix + "SOURCES.json": package.SUPPLEMENTAL_SHA256}
        siblings = ("pdfbox-io-3.0.8.jar", "groovy-jsr223-6.0.2.jar")
        embedded = ["META-INF/LICENSE", "META-INF/NOTICE"]
        locations = {jar: package.license_locations(Path(jar), embedded) for jar in siblings}
        for artifact, record in catalog.items():
            entries = {
                "commonmark": ["META-INF/LICENSE.txt"],
                "groovy": [*embedded, "META-INF/licenses/antlr4-license.txt", "META-INF/licenses/asm-license.txt"],
                "jbig2": embedded, "joml": [], "jxinput": [], "unicode": embedded,
            }.get(artifact, ["META-INF/LICENSE"])
            self.assertEqual({p.name for p in (source / artifact).iterdir()}, set(record["files"]))
            provenance = "".join((source / artifact / name).read_text("utf-8") for name in record["files"])
            for jar, sha in record["jars"].items():
                locations[jar] = package.license_locations(Path(jar), entries)
                self.assertEqual(record["existing"], locations[jar].split(", "))
                self.assertIn(jar, provenance)
                if artifact != "unicode":  # Unicode identifies each embedded data file by digest.
                    self.assertIn(sha, provenance)
            expected.update({f"{prefix}{artifact}/{name}": sha for name, sha in record["files"].items()})

        # Simulate just the Maven binary digests. Read and hash all notices and manifests normally.
        def stage_notices(stage, originals=locations):
            indexed = originals.copy()
            with patch.object(package, "digest", wraps=package.digest) as digest:
                binary = {stage / "lib" / jar: sha for item in catalog.values() for jar, sha in item["jars"].items()}
                digest.side_effect = lambda path: binary.get(path, DEFAULT)
                package.supplemental_notices(stage, indexed)
            for sibling in siblings:
                self.assertEqual(locations[sibling], indexed[sibling])
            for artifact, record in catalog.items():
                for jar in record["jars"]:
                    self.assertEqual([*record["existing"], prefix + "SOURCES.json",
                                      *(f"{prefix}{artifact}/{name}" for name in record["files"])],
                                     indexed[jar].split(", "))
            return []

        for platform in ("windows", "linux"):
            stage = self.root / platform
            (stage / "app").mkdir(parents=True)
            args = SimpleNamespace(platform=platform, codex_archive="fixture", game_jar=None, classpath=None,
                                   jre=None, openal_sources=None, source_han_font=None, tools_dir=None)
            with (self.subTest(platform=platform),
                  patch.object(package, "dependencies", side_effect=lambda manifest, output, *args: stage_notices(output)),
                  patch.object(package.prepare_tools, "stage"),
                  patch.object(package, "game_jar", return_value=("app/sample.jar", "1")),
                  patch.object(package, "runtime", return_value="25"), patch.object(package, "public_assets"),
                  patch.object(package.codex, "install"), patch.object(package, "codex_notices"),
                  patch.object(package, "windows_crt_notice")):
                package.build(stage, args)
                sums = (stage / "SHA256SUMS").read_text("utf-8").splitlines()
                self.assertCountEqual([f"{sha}  {path}" for path, sha in expected.items()],
                                      [row for row in sums if row[66:].startswith(prefix)])

        with self.assertRaisesRegex(ValueError, "Missing or changed supplemental dependency"):
            package.supplemental_notices(self.root / "missing", {})
        altered = self.root / "changed"
        (altered / "lib").mkdir(parents=True)
        first_jar = next(iter(next(iter(catalog.values()))["jars"]))
        (altered / "lib" / first_jar).write_bytes(b"altered")
        with self.assertRaisesRegex(ValueError, "Missing or changed supplemental dependency"):
            package.supplemental_notices(altered, locations)

        for extra in ("commonmark-0.23.0.jar", "commonmark-ext-task-list-items-0.23.0.jar",
                      "groovy-4.0.34.jar", "jxinput-1.0.2.jar", "jbig2-imageio-3.0.4.jar"):
            with self.assertRaisesRegex(ValueError, "Missing or changed supplemental dependency"):
                stage_notices(self.root / extra, {**locations, extra: "jar!/META-INF/LICENSE"})

        for jar in catalog["unicode"]["jars"]:
            for entry in embedded:
                with self.assertRaisesRegex(ValueError, "Missing original dependency notice"):
                    stage_notices(self.root / jar / Path(entry).name, {**locations, jar: "jar!/" + entry})
            with self.assertRaisesRegex(ValueError, "Missing or changed supplemental dependency"):
                stage_notices(self.root / jar / "extra", {**locations, jar.replace("3.0.8", "3.0.9"): locations[jar]})

        local = self.root / "supplemental-licenses"
        package.copy(source / "SOURCES.json", local / "SOURCES.json")
        with patch.object(package, "HERE", self.root):
            first, record = next(iter(catalog.items()))
            original = local / first / next(iter(record["files"]))
            original.parent.mkdir()
            original.write_bytes(b"unreviewed")
            with self.assertRaisesRegex(ValueError, "Supplemental notice SHA-256 mismatch"):
                stage_notices(self.root / "replaced")
            (local / "SOURCES.json").write_bytes(b"{}")
            with self.assertRaisesRegex(ValueError, "Unexpected supplemental license catalog"):
                package.supplemental_notices(self.root / "catalog", {})

    def test_dependency_sources_are_pinned_to_the_staged_jar_and_kept_out_of_lib(self):
        source = self.root / "repo"
        source.mkdir()
        jar, sources = source / "example-1.jar", source / "example-1-sources.jar"
        jar.write_bytes(b"binary")
        sources.write_bytes(b"source")
        (source / "extra-sources.jar").write_bytes(b"unrelated")
        directory = self.root / "licenses/dependencies"
        directory.mkdir(parents=True)
        (directory / "SOURCES.md").write_bytes(b"Source information")
        (directory / "example.txt").write_bytes(b"Notice")
        header = "jar\tsha256\tsource_sha256\tsource_url\tlicense\n"
        record = f"{jar.name}\t{package.digest(jar)}\t{package.digest(sources)}\thttps://example.invalid\texample.txt\n"
        with patch.object(package, "HERE", self.root):
            for case, entries, error in (
                ("ok", record, None),
                ("missing", "", "Missing dependency"),
                ("duplicate", record * 2, "duplicate dependency"),
                ("invalid", record.replace("example.txt", "../example.txt"), "Unexpected"),
                ("binary", record, "Dependency SHA-256"),
                ("sources", record, "Source SHA-256"),
            ):
                with self.subTest(case=case):
                    stage = self.root / case
                    staged = package.copy(jar, stage / "lib" / jar.name)
                    (directory / "SOURCES.tsv").write_text(header + entries, encoding="utf-8")
                    if case == "binary":
                        staged.write_bytes(b"changed")
                    if case == "sources":
                        sources.write_bytes(b"changed")
                    if error:
                        with self.assertRaisesRegex(ValueError, error):
                            package.dependency_notices(stage, {jar.name: jar})
                    else:
                        locations = package.dependency_notices(stage, {jar.name: jar})
                        for item in locations[jar.name].split(", "):
                            self.assertTrue((stage / item).is_file(), item)
                        self.assertEqual([staged], list((stage / "lib").iterdir()))
                        self.assertEqual([stage / "licenses/dependencies" / sources.name],
                                         list((stage / "licenses").rglob("*.jar")))

    def test_checks_runtime_build_source_and_per_module_notices(self):
        metadata = dict.fromkeys(["SOURCE", "SOURCE_REPO", "BUILD_SOURCE", "BUILD_SOURCE_REPO"], "present")
        (self.root / "NOTICE").write_bytes(b"Notice")
        for module in package.JAVA_MODULES | {"java.xml"}:
            folder = self.root / "legal" / module
            folder.mkdir(parents=True)
            for name in ("LICENSE", "ASSEMBLY_EXCEPTION", "ADDITIONAL_LICENSE_INFO"):
                (folder / name).write_bytes(b"Text")
        package.check_runtime_notices(self.root, metadata)
        with self.assertRaisesRegex(ValueError, "BUILD_SOURCE_REPO"):
            package.check_runtime_notices(self.root, {**metadata, "BUILD_SOURCE_REPO": ""})
        (self.root / "legal/java.xml/ASSEMBLY_EXCEPTION").unlink()
        with self.assertRaisesRegex(ValueError, "java.xml/ASSEMBLY_EXCEPTION"):
            package.check_runtime_notices(self.root, metadata)
        (self.root / "NOTICE").write_bytes(b"")
        with self.assertRaisesRegex(ValueError, "NOTICE"):
            package.check_runtime_notices(self.root, metadata)

    def test_steam_only_stages_pinned_client_bytecode(self):
        client = self.root / "steamworks4j/1.10.0" / package.STEAM_CLIENT
        client.parent.mkdir(parents=True)
        callback = "com/codedisaster/steamworks/SteamUserCallback.class"
        with ZipFile(client, "w") as jar:
            jar.writestr(callback, b"callback")
            for name in ("steam_api64.dll", "libsteamworks4j.so", "libsteam_api.dylib", "other/Extra.class"):
                jar.writestr(name, b"omit")
        server = self.root / "steamworks4j-server/1.10.0/steamworks4j-server-1.10.0.jar"
        server.parent.mkdir(parents=True)
        server.write_bytes(b"never opened")
        manifest = self.root / "cp.txt"
        manifest.write_text(f"{server};{client}", encoding="utf-8")
        stage = self.root / "out"
        with self.assertRaisesRegex(ValueError, "client SHA-256"):
            package.dependencies(manifest, stage, "windows", "1")
        original = package.digest(client)
        with patch.object(package, "STEAM_CLIENT_SHA256", original):
            with self.assertRaisesRegex(ValueError, "Incomplete engine"):
                package.dependencies(manifest, stage, "windows", "1")
            staged = stage / "lib" / package.STEAM_JAVA
            self.assertEqual([staged], list(staged.parent.iterdir()))
            with ZipFile(staged) as jar:
                self.assertEqual([callback], jar.namelist())
                self.assertEqual(b"callback", jar.read(callback))
            self.assertEqual(package.digest(staged), package.digest(package.steam_java(client, self.root / "again.jar")))
        self.assertEqual(original, package.digest(client))

    def test_zxing_core_requires_the_reviewed_version_and_qr_writer(self):
        manifest = self.root / "cp.txt"
        for version, writer in (("3.5.0", True), ("3.5.1", False)):
            source = self.root / "core" / version / f"core-{version}.jar"
            source.parent.mkdir(parents=True)
            with ZipFile(source, "w") as jar:
                if writer:
                    jar.writestr("com/google/zxing/qrcode/QRCodeWriter.class", b"synthetic")
            manifest.write_text(str(source), encoding="utf-8")
            for platform in ("windows", "linux"):
                with self.subTest(version=version, platform=platform), self.assertRaisesRegex(ValueError, "ZXing QRCodeWriter"):
                    package.dependencies(manifest, self.root / f"{platform}-{version}", platform, "1")

    def test_jbig2_reader_registration_implementation_and_notices_stay_together(self):
        service = "META-INF/services/javax.imageio.spi.ImageReaderSpi"
        contents = {
            service: b"# registration\norg.apache.pdfbox.jbig2.JBIG2ImageReaderSpi  # provider\n",
            "org/apache/pdfbox/jbig2/JBIG2ImageReaderSpi.class": b"provider",
            "org/apache/pdfbox/jbig2/JBIG2ImageReader.class": b"reader",
            "META-INF/LICENSE": b"license",
            "META-INF/NOTICE": b"notice",
        }
        source = self.root / package.JBIG2
        for missing in (None, *contents):
            with self.subTest(missing=missing):
                with ZipFile(source, "w") as jar:
                    for name, content in contents.items():
                        if name != missing:
                            jar.writestr(name, content)
                with ZipFile(source) as jar:
                    if missing:
                        with self.assertRaisesRegex(ValueError, "JBIG2 entry"):
                            package.check_jbig2(jar)
                    else:
                        package.check_jbig2(jar)
                        self.assertEqual("jar!/META-INF/LICENSE, jar!/META-INF/NOTICE",
                                         package.license_locations(source, jar.namelist()))

    def test_jbig2_rejects_commented_out_provider_and_repacked_jar_on_both_platforms(self):
        source = self.root / "jbig2-imageio/3.0.3" / package.JBIG2
        source.parent.mkdir(parents=True)
        manifest = self.root / "cp.txt"
        manifest.write_text(str(source), encoding="utf-8")
        for prefix, reason in (("# ", "ImageReaderSpi registration"), ("", "JBIG2 SHA-256 mismatch")):
            with ZipFile(source, "w") as jar:
                jar.writestr("META-INF/services/javax.imageio.spi.ImageReaderSpi",
                             prefix + "org.apache.pdfbox.jbig2.JBIG2ImageReaderSpi\n")
                jar.writestr("org/apache/pdfbox/jbig2/JBIG2ImageReaderSpi.class", b"provider")
                jar.writestr("org/apache/pdfbox/jbig2/JBIG2ImageReader.class", b"reader")
                jar.writestr("META-INF/LICENSE", b"license")
                jar.writestr("META-INF/NOTICE", b"notice")
            for platform in ("windows", "linux"):
                with self.subTest(platform=platform, reason=reason), self.assertRaisesRegex(ValueError, reason):
                    package.dependencies(manifest, self.root / f"{platform}-{len(prefix)}", platform, "1")

    def test_native_label_requires_an_actual_windows_x64_library(self):
        path = self.root / "lwjgl" / "1" / "lwjgl-1-natives-windows.jar"
        path.parent.mkdir(parents=True)
        with ZipFile(path, "w") as jar:
            jar.writestr("windows/arm64/org/lwjgl/lwjgl.dll", b"wrong architecture")
        manifest = self.root / "cp.txt"
        manifest.write_text(str(path), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "x64 native"):
            package.dependencies(manifest, self.root / "out", "windows", "1")
        with ZipFile(path, "w") as jar:
            jar.writestr("windows/x64/org/lwjgl/lwjgl.dll", b"MZ" + bytes(100))
        with self.assertRaisesRegex(ValueError, "windows x64 binary"):
            package.dependencies(manifest, self.root / "renamed", "windows", "1")

    def test_rejects_local_data_in_dependency_and_unreviewed_classpath_inputs(self):
        source = self.root / "sample/1/sample-1.jar"
        source.parent.mkdir(parents=True)
        with ZipFile(source, "w") as jar:
            jar.writestr("researches/paper-sample/private.txt", "Synthetic only.")
        manifest = self.root / "cp.txt"
        for item, reason in ((source, "Unexpected local data"), (self.root / "session.json", "individual Maven"),
                             (self.root / "notes.jar", "local Maven")):
            with self.subTest(item=item.name):
                manifest.write_text(str(item), encoding="utf-8")
                with self.assertRaisesRegex(ValueError, reason):
                    package.dependencies(manifest, self.root / "out", "windows", "1")

    def test_rejects_private_workspace_entries_in_game_and_dependency_jars(self):
        classes = package.MAIN.split(".window.")[0].replace(".", "/")
        jar = self.game_jar(override={classes + "/research-workspaces/paper-42/Main.class": b"synthetic"})
        with self.assertRaisesRegex(ValueError, "Unexpected game jar contents"):
            package.game_jar(jar, self.root / "stage", "windows")
        source = self.root / "sample/1/sample-1.jar"
        source.parent.mkdir(parents=True)
        manifest = self.root / "cp.txt"
        manifest.write_text(str(source), encoding="utf-8")
        for i, path in enumerate(("Research-Workspaces/paper-42/Main.lean",
                                  r"sample\research-workspaces\paper-42\Draft.tex", "data/research-workspaces/")):
            with ZipFile(source, "w") as jar:
                jar.writestr(path, b"")
            with self.subTest(path=path), self.assertRaisesRegex(ValueError, "Unexpected local data"):
                package.dependencies(manifest, self.root / f"out{i}", "linux", "1")

    def test_wrong_runtime_never_executes_a_binary_or_publishes_files(self):
        wrong = self.root / "wrong"
        wrong.mkdir()
        (wrong / "release").write_text('IMPLEMENTOR="Eclipse Adoptium"\nJAVA_VERSION="21"\n', encoding="ascii")
        destination = self.root / "runtime"
        with self.assertRaisesRegex(ValueError, "Temurin 25"):
            package.runtime(wrong, destination, "windows")
        self.assertFalse(destination.exists())


if __name__ == "__main__":
    unittest.main()
