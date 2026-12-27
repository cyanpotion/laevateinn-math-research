"""Offline Windows staging checks. Use synthetic files and the repository's public assets only."""
import json
from pathlib import Path
import shutil
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import package


@unittest.skipUnless(sys.platform == "win32", "Windows packaging checks only")
class PackageTest(unittest.TestCase):
    def setUp(self):
        self.assertEqual("F:", Path(tempfile.gettempdir()).drive.upper(), "Set TEMP and TMP to F: first.")
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)

    def test_public_list_excludes_extra_files_and_does_not_expand_on_manifest_change(self):
        public = self.root / "public"
        for name in package.PUBLIC:
            target = public / name
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(package.rules.PUBLIC / name, target)
        (public / "papers/private-draft.md").write_text("Synthetic draft.", encoding="utf-8")
        with patch.object(package.rules, "PUBLIC", public):
            stage = self.root / "clean"
            package.public_assets(stage)
            copied = stage / "math_research_public"
            self.assertEqual(package.PUBLIC, {p.relative_to(copied).as_posix() for p in copied.rglob("*") if p.is_file()})
            config = public / "rules.json"
            policy = json.loads(config.read_text("utf-8"))
            policy["common"].append("papers/private-draft.md")
            config.write_text(json.dumps(policy), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "public rule paths"):
                package.public_assets(self.root / "changed")

    def test_rejects_old_jar_and_removes_incomplete_staging_area(self):
        output = self.root / "Windows 研究室 Læ"
        old = self.root / "old.jar"
        with ZipFile(old, "w") as jar:
            jar.writestr(package.MAIN.replace(".", "/") + ".class", b"")
        with patch.object(sys, "argv", ["package.py", "--output", str(output), "--platform", "windows",
                                        "--game-jar", str(old)]):
            with self.assertRaisesRegex(ValueError, "six WAV files"):
                package.main()
        self.assertEqual([old], list(self.root.iterdir()))

    def test_missing_evening_bells_rejected_even_with_the_complete_score(self):
        legacy = self.root / "legacy.jar"
        with ZipFile(legacy, "w") as jar:
            for name in ("theme", "question", "study", "draw", "gold"):
                jar.writestr(f"laevateinn/music/{name}.wav", b"")
        with self.assertRaisesRegex(ValueError, "six WAV files"):
            package.game_jar(legacy, self.root / "stage", "windows")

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
