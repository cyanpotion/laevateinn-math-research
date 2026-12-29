"""Check the release layout and platform matching independently of the large archives."""
import hashlib
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import call, patch
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import verify_source_kits as kits


def sha(data):
    return hashlib.sha256(data).hexdigest()


def put(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(data)


class SourceKitsTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        put(self.root / "SOURCE-MATERIALS.md", b"index")
        put(self.root / kits.VOICE, b"voice")
        put(self.root / kits.BWRAP, b"bwrap")
        self.runtimes = {}
        manifests = {}
        with ZipFile(self.root / kits.JAVA, "x") as archive:
            for system in ("windows", "linux"):
                platform = self.root / system
                put(platform / "app/laevateinn.jar", b"game")
                put(platform / "SHA256SUMS", system.encode())
                put(platform / kits.OPENAL, b"openal")
                put(platform / "runtime/java/release", system.encode())
                archive.writestr(f"{system}-x64/runtime/java/release", system.encode())
                runtime = platform / "runtime/codex" / kits.package.codex.VERSION
                self.runtimes[system] = runtime
                target = kits.package.codex.PACKAGES[system + "-x64"].target
                put(runtime / kits.codex_sources.VOICE / "manifest.json", target.encode())
                manifests[target] = sha(target.encode())
        pin = kits.package.LWJGL["notices"]["lwjgl-openal"][kits.OPENAL]
        self.enterContext(patch.dict(pin, sha256=sha(b"openal")))
        self.enterContext(patch.dict(kits.codex_sources.MANIFESTS, manifests))
        self.java = self.enterContext(patch.object(kits.temurin_sources, "verify"))
        self.voice = self.enterContext(patch.object(kits.codex_sources, "verify"))
        self.bwrap = self.enterContext(patch.object(kits.bwrap_sources, "verify"))
        self.linux = self.enterContext(patch.object(kits.bwrap_sources, "check_runtime"))

    def test_cross_check_and_root_inventory(self):
        expected = ("SOURCE-MATERIALS.md", kits.JAVA, kits.VOICE, kits.BWRAP,
                    "windows/SHA256SUMS", "linux/SHA256SUMS")
        self.assertEqual(kits.release_sums(self.root),
                         {name: sha((self.root / name).read_bytes()) for name in expected})
        self.java.assert_called_once_with(self.root / kits.JAVA)
        self.assertEqual(self.voice.call_args_list, [
            call(self.root / kits.VOICE, runtime) for runtime in self.runtimes.values()
        ])
        self.bwrap.assert_called_once_with(self.root / kits.BWRAP)
        self.linux.assert_called_once_with(self.runtimes["linux"])
        self.assertFalse((self.root / "SHA256SUMS").exists())

    def test_split_locations_need_no_root_listing(self):
        (self.root / "SOURCE-MATERIALS.md").unlink()
        with self.assertRaises(FileNotFoundError):
            kits.release_sums(self.root)
        sums = kits.verify(self.root / "windows", self.root / "linux", self.root)
        self.assertEqual(set(sums), {kits.JAVA, kits.VOICE, kits.BWRAP})

    def test_mismatch(self):
        voice = kits.codex_sources.VOICE / "manifest.json"
        for path, data, reason in (
            (self.root / "windows/app/laevateinn.jar", b"another game", "game build"),
            (self.root / "linux/runtime/java/release", b"windows", "linux Temurin"),
            (self.runtimes["windows"] / voice, (self.runtimes["linux"] / voice).read_bytes(), "windows Codex"),
            (self.root / "windows" / kits.OPENAL, b"wrong snapshot", "windows OpenAL"),
            (self.root / "linux/SHA256SUMS", b"", "Empty"),
        ):
            with self.subTest(path=path):
                original = path.read_bytes()
                path.write_bytes(data)
                with self.assertRaisesRegex(ValueError, reason):
                    kits.release_sums(self.root)
                path.write_bytes(original)

    def test_documents_list_current_archives(self):
        for name in ("SOURCE-MATERIALS.md", "README-runtime.txt"):
            contents = Path(__file__).with_name(name).read_text("utf-8")
            for archive in (kits.JAVA, kits.VOICE, kits.BWRAP):
                self.assertIn(archive, contents.replace("{codex}", kits.package.codex.VERSION))


if __name__ == "__main__":
    unittest.main()
