"""Offline checks for the independent Codex voice source ZIP. Never run upstream code."""
import io
import json
from pathlib import Path
import sys
import tarfile
import tempfile
import unittest
from unittest.mock import patch
from urllib.request import Request
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).absolute().parent))
import codex_sources as source


class SourceTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.cache = self.root / "cache"
        self.cache.mkdir()
        self.runtime = self.root / "runtime"
        self.voice = self.runtime / source.VOICE
        self.voice.mkdir(parents=True)
        self.output = self.root / "delivery.zip"
        self.library = self.cache / "example-1.tar.gz"
        self.library.write_bytes(b"original")
        self.recipe = self.cache / "third_party/voice/recipe.py"
        self.recipe.parent.mkdir(parents=True)
        self.recipe.write_bytes(b"raise AssertionError('must never run')")
        self.raw = json.dumps({
            "sources": [
                {"name": "example", "role": "native-library", "archive": "example-1.tar",
                 "url": "https://github.com/example/archives/example-1.tar.gz",
                 "sha256": source.sha(self.library.read_bytes())},
                {"name": "external-tool", "role": "build-tool"}],
            "bundled_sources": [{"name": "gvdb", "path": "subprojects/gvdb", "revision": "example"}],
        }).encode()
        (self.voice / "sources.json").write_bytes(self.raw)
        (self.voice / "test.dll").write_bytes(b"synthetic")
        manifest = json.dumps({
            "appVersion": "0.180.0", "appTarget": "test", "buildCommit": source.COMMIT,
            "sha256": {(source.VOICE / name).as_posix(): source.sha((self.voice / name).read_bytes())
                       for name in ["test.dll", "sources.json"]},
        }).encode()
        (self.voice / "manifest.json").write_bytes(manifest)
        self.enterContext(patch.multiple(
            source, MANIFESTS={"test": source.sha(manifest)}, SOURCE_HASH=source.sha(self.raw),
            RECIPES={"recipe.py": (self.recipe.stat().st_size, source.sha(self.recipe.read_bytes()))},
            SIZES={"example": 8}))
        self.network = self.enterContext(patch.object(source, "build_opener", side_effect=AssertionError("network")))
        archive = io.BytesIO()
        with ZipFile(archive, "w") as z:
            source.write(z, "archives/example-1.tar", self.library.read_bytes())
            source.write(z, "third_party/voice/recipe.py", self.recipe.read_bytes())
            for name, data in source.metadata(self.raw, source.inputs(self.raw)).items():
                source.write(z, name, data)
        self.expected = archive.getvalue()
        self.enterContext(patch.object(source, "BUNDLE_HASH", source.sha(self.expected)))

    def test_offline_cache_and_reproducible_delivery(self):
        (self.cache / "private.txt").write_bytes(b"outside allowlist")
        source.build(self.runtime, self.output, self.cache)
        self.assertEqual(self.expected, self.output.read_bytes())
        source.verify(self.output, self.runtime)
        with ZipFile(self.output) as bundle:
            lines = bundle.read("SHA256SUMS").decode().splitlines()
            self.assertEqual(set(lines), {source.sha(bundle.read(n)) + "  " + n
                                         for n in bundle.namelist() if n != "SHA256SUMS"})
            self.assertFalse(any("private" in n or "external-tool" in n for n in bundle.namelist()))
        self.assertEqual(b"original", self.library.read_bytes())
        self.network.assert_not_called()

    def test_offline_missing_input_never_fetches_or_publishes(self):
        self.recipe.unlink()
        with self.assertRaisesRegex(ValueError, "Missing offline source"):
            source.build(self.runtime, self.output, self.cache)
        self.assertEqual({"runtime", "cache"}, {path.name for path in self.root.iterdir()})

    def test_explicit_download_fetches_only_missing_input(self):
        recipe = self.recipe.read_bytes()
        self.recipe.unlink()
        with patch.object(source, "fetch", return_value=recipe) as fetched:
            source.build(self.runtime, self.output, self.cache, download=True)
        fetched.assert_called_once_with(source.inputs(self.raw)[1])
        self.assertFalse(self.recipe.exists())
        self.assertEqual(self.expected, self.output.read_bytes())

    def test_corrupt_cache_never_falls_back_to_network(self):
        for data in (b"changed!", b"original+"):
            self.library.write_bytes(data)
            with self.assertRaisesRegex(ValueError, "SHA-256"):
                source.build(self.runtime, self.output, self.cache, download=True)
            self.assertFalse(self.output.exists())
            self.assertEqual(data, self.library.read_bytes())

    def test_manifest_and_runtime_are_checked_before_any_download(self):
        for name in ("manifest.json", "sources.json", "test.dll"):
            file = self.voice / name
            original = file.read_bytes()
            file.write_bytes(original + b"!")
            with self.assertRaises(ValueError):
                source.build(self.runtime, self.output, download=True)
            file.write_bytes(original)
        with self.assertRaisesRegex(ValueError, "sources.json SHA-256"):
            source.inputs(self.raw.replace(b"github.com", b"example.invalid"))

    def test_redirects_only_to_pinned_https_release_hosts(self):
        redirects = source.Redirects()
        req = Request("https://github.com/example/release")
        allowed = "https://release-assets.githubusercontent.com/github-production-release-asset/123/example"
        self.assertEqual(allowed, redirects.redirect_request(req, None, 302, "", {}, allowed).full_url)
        for url in [allowed.replace("https:", "http:"), allowed.replace(".com/", ".com.example.org/"),
                    "https://github.com/unrelated", "https://downloads.xiph.org/other"]:
            with self.assertRaises(ValueError):
                redirects.redirect_request(req, None, 302, "", {}, url)

    def test_gvdb_implementation_required_inside_glib(self):
        for complete in (False, True):
            data = io.BytesIO()
            with tarfile.open(fileobj=data, mode="w:xz") as bundle:
                for name in (["reader", "builder"] if complete else ["reader"]):
                    item = tarfile.TarInfo(f"glib-2.88.3/subprojects/gvdb/gvdb/gvdb-{name}.c")
                    item.size = 1
                    bundle.addfile(item, io.BytesIO(b"C"))
            raw = data.getvalue()
            entry = source.Input("archives/glib-2.88.3.tar", "", len(raw), source.sha(raw))
            if complete:
                source.check(entry, raw)
            else:
                with self.assertRaisesRegex(ValueError, "GVDB"):
                    source.check(entry, raw)

    def test_verification_rejects_altered_zip_and_unrelated_extra_data(self):
        for data in (self.expected[:-1], self.expected + b"extra", self.expected.replace(b"original", b"modified")):
            self.output.write_bytes(data)
            with self.assertRaisesRegex(ValueError, "ZIP SHA-256"):
                source.verify(self.output)

    def test_final_checksum_failure_and_existing_output_are_non_destructive(self):
        with patch.object(source, "BUNDLE_HASH", "0" * 64), self.assertRaisesRegex(ValueError, "ZIP SHA-256"):
            source.build(self.runtime, self.output, self.cache)
        self.assertFalse(self.output.exists())
        self.output.write_bytes(b"keep")
        for dest in [self.output, self.runtime / "out.zip", self.voice / "out.zip"]:
            with self.assertRaisesRegex(ValueError, "outside the runtime"):
                source.build(self.runtime, dest, self.cache)
        self.assertEqual(b"keep", self.output.read_bytes())


if __name__ == "__main__":
    unittest.main()
