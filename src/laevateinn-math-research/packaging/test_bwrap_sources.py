"""Offline regression tests for the separate Linux bwrap source kit."""
from pathlib import Path
import os
import sys
import tempfile
import tomllib
import unittest
from unittest.mock import patch
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).absolute().parent))
import bwrap_sources as kit


def pin(data):
    return len(data), kit.sha(data)


class BwrapSourcesTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.cache = self.root / "cache"
        self.runtime = self.root / "runtime"
        self.output = self.root / "kit.zip"
        runtime = {}
        for name in kit.RUNTIME:
            data = name.encode()
            file = self.runtime / name
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_bytes(data)
            runtime[name] = pin(data)
        self.sources = self.cache / "original/codex-rs"
        self.sources.mkdir(parents=True)
        archives = self.cache / "archives"
        archives.mkdir()
        self.crate = archives / "libc-0.2.186.crate"
        self.crate.write_bytes(b"crate")
        self.libcap = archives / "libcap-2.75.tar.xz"
        self.libcap.write_bytes(b"libcap")
        lock = f'''[[package]]
name = "libc"
version = "0.2.186"
source = "registry+https://github.com/rust-lang/crates.io-index"
checksum = "{kit.sha(b'crate')}"
'''.encode()
        self.lock = self.sources / "Cargo.lock"
        self.lock.write_bytes(lock)
        self.enterContext(patch.multiple(
            kit, RUNTIME=runtime, CODEX={"codex-rs/Cargo.lock": pin(lock)},
            CRATES={"libc": ("0.2.186", 5)},
            LIBCAP=kit.Input(kit.LIBCAP.path, kit.LIBCAP.url, *pin(b"libcap"))))
        self.fetch = self.enterContext(patch.object(kit, "fetch", side_effect=AssertionError("network")))
        self.expected = kit.archive(kit.contents(self.cache, False))
        self.enterContext(patch.object(kit, "BUNDLE_HASH", kit.sha(self.expected)))

    def build(self, **kwargs):
        kit.build(self.runtime, self.output, self.cache, **kwargs)

    def test_offline_inventory_and_unchanged_cache(self):
        (self.cache / "private").write_bytes(b"unrelated")
        self.build()
        kit.verify(self.output)
        self.assertEqual(self.expected, self.output.read_bytes())
        with ZipFile(self.output) as z:
            self.assertIsNone(z.testzip())
            self.assertNotIn("private", z.namelist())
            self.assertEqual(z.read("archives/libcap-2.75.tar.xz"), self.libcap.read_bytes())
            self.assertEqual(z.read("archives/libc-0.2.186.crate"), self.crate.read_bytes())
            self.assertEqual(z.read("original/codex-rs/Cargo.lock"), self.lock.read_bytes())
            self.assertIn(b"CODEX_BWRAP_SOURCE_DIR", z.read("relink.sh"))
            self.assertIn(b"--offline --locked", z.read("relink.sh"))
            self.assertEqual(z.read("SHA256SUMS").decode().splitlines(),
                             [kit.sha(z.read(f)) + "  " + f for f in z.namelist() if f != "SHA256SUMS"])
            for row in z.read("SOURCES.tsv").decode().splitlines()[1:]:
                name, size, digest, url = row.split("\t")
                self.assertEqual(pin(z.read(name)), (int(size), digest))
                self.assertTrue(url.startswith("https://"))
        self.fetch.assert_not_called()

    def test_each_runtime_marker_is_checked_before_downloading(self):
        for name in kit.RUNTIME:
            with self.subTest(file=name):
                file = self.runtime / name
                original = file.read_bytes()
                file.write_bytes(b"x" * len(original))
                with self.assertRaisesRegex(ValueError, "Wrong Linux"):
                    kit.build(self.runtime, self.output, download=True)
                self.assertFalse(self.output.exists())
                file.write_bytes(original)
        self.fetch.assert_not_called()

    def test_download_is_opt_in_and_only_fills_missing_entries_in_memory(self):
        self.crate.unlink()
        with self.assertRaisesRegex(ValueError, "Missing offline"):
            self.build()
        self.fetch.assert_not_called()
        with patch.object(kit, "fetch", return_value=b"crate") as fetch:
            self.build(download=True)
            fetch.assert_called_once()
            self.assertEqual(fetch.call_args.args[0].url, "https://static.crates.io/crates/libc/libc-0.2.186.crate")
        self.assertFalse(self.crate.exists())
        self.assertEqual(self.expected, self.output.read_bytes())

    def test_altered_inputs_do_not_fall_back_to_download(self):
        for file in (self.crate, self.libcap, self.lock):
            original = file.read_bytes()
            file.write_bytes(b"x" * len(original))
            with self.assertRaisesRegex(ValueError, "SHA-256"):
                self.build(download=True)
            self.assertFalse(self.output.exists())
            file.write_bytes(original)
        self.fetch.assert_not_called()

    def test_incorrect_lock_source_version_or_duplicate_is_rejected(self):
        lock = self.lock.read_bytes()
        for data in (lock.replace(b"crates.io-index", b"unexpected"),
                     lock.replace(b"0.2.186", b"0.2.185"), lock + lock):
            with self.assertRaisesRegex(ValueError, "lock record"):
                list(kit.rust_inputs(data))

    def test_reject_existing_output_link_and_private_destinations(self):
        self.output.write_bytes(b"keep")
        with self.assertRaises(ValueError):
            self.build()
        self.assertEqual(self.output.read_bytes(), b"keep")
        self.output.unlink()
        for unsafe in (self.runtime / "bundle.zip", self.cache / "bundle.zip"):
            with self.assertRaises(ValueError):
                kit.build(self.runtime, unsafe, self.cache)
        os.link(self.libcap, self.root / "second-name")
        with self.assertRaises(ValueError):
            self.build(download=True)
        self.fetch.assert_not_called()

    def test_final_hash_prevents_publication_and_rejects_trailing_bytes(self):
        with patch.object(kit, "BUNDLE_HASH", "0" * 64):
            with self.assertRaisesRegex(ValueError, "ZIP SHA-256"):
                self.build()
        self.assertEqual({self.cache, self.runtime}, set(self.root.iterdir()))
        self.output.write_bytes(self.expected + b"unexpected")
        with self.assertRaisesRegex(ValueError, "ZIP SHA-256"):
            kit.verify(self.output)


class RecipeTest(unittest.TestCase):
    def test_workspace_and_rebuild_script_use_the_same_pins(self):
        workspace = tomllib.loads(kit.workspace().decode())
        self.assertEqual(workspace["workspace"]["members"], ["bwrap"])
        patches = workspace["patch"]["crates-io"]
        self.assertEqual(patches.keys(), kit.CRATES.keys())
        recipe = (kit.HERE / "bwrap-relink.sh").read_text(encoding="utf-8")
        for name, (version, _) in kit.CRATES.items():
            self.assertEqual(patches[name]["path"], f"../crates/{name}-{version}")
            self.assertIn(f"{name}-{version}", recipe)
        self.assertIn(kit.LIBCAP.path, recipe)
        self.assertIn("codex-rs/bwrap/src/main.rs", kit.CODEX)
        self.assertIn("codex-rs/bwrap/build.rs", kit.CODEX)
        self.assertEqual(sum(f.startswith("codex-rs/vendor/bubblewrap/") for f in kit.CODEX), 8)


if __name__ == "__main__":
    unittest.main()
