"""Offline negative tests with tiny synthetic attachments, never a real game or a network request."""
import hashlib
from io import BytesIO
import json
import os
from pathlib import Path
import sys
import tarfile
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import temurin_sources as ts


def pin(data):
    return len(data), hashlib.sha256(data).hexdigest()


def build_archive(commit):
    out = BytesIO()
    with tarfile.open(fileobj=out, mode="w:gz", pax_headers={"comment": commit}) as archive:
        archive.addfile(tarfile.TarInfo("temurin-build/makejdk-any-platform.sh"))
    return out.getvalue()


class SourceCompanionTest(unittest.TestCase):
    def setUp(self):
        self.base = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.cache = self.base / "inputs"
        self.cache.mkdir()
        self.release = self.base / "staged"
        self.output = self.base / "companion.zip"
        self.network = self.enterContext(patch.object(ts, "build_opener", side_effect=AssertionError("network")))
        assets = {ts.SOURCES: b"source bytes", ts.SCRIPTS: build_archive(ts.BUILD)}
        for name, system, kind, checksum in (
            (ts.SOURCES, "linux", "sources", pin(assets[ts.SOURCES])[1]),
            (ts.WINDOWS, "windows", "jdk", "849d380ab0a64d9098e7d3a2de28beb73841c3b255c8284f019ccd8748c5eb5b"),
            (ts.LINUX, "linux", "jre", "2edef9e4f81ec5ee426d023336d4cfbd7b4644e99884e7a73a6a867b70b17acf"),
        ):
            assets[name + ".json"] = json.dumps({
                "vendor": "Eclipse Adoptium", "os": system, "arch": "x64", "binary_type": kind,
                "scmRef": f"jdk-{ts.VERSION}_adopt", "sha256": checksum,
                "openjdk_source": f"https://github.com/adoptium/jdk25u/commit/{ts.SOURCE}",
                "buildRef": f"https://github.com/adoptium/temurin-build/commit/{ts.BUILD}",
            }).encode()
            assets[name + ".sha256.txt"] = f"{checksum}  {name}\n".encode()
        self.assertEqual(set(ts.ASSETS), set(assets))
        self.enterContext(patch.dict(ts.ASSETS, {key: pin(data) for key, data in assets.items()}))
        for name, data in assets.items():
            (self.cache / name).write_bytes(data)
        markers = {"windows": b"Windows JDK", "linux": b"Linux JRE"}
        self.enterContext(patch.dict(ts.RUNTIMES, {key: pin(data) for key, data in markers.items()}))
        for system, data in markers.items():
            path = self.release / system / "runtime/java/release"
            path.parent.mkdir(parents=True)
            path.write_bytes(data)

    def test_reproducible_offline_pair_and_allowlist(self):
        (self.cache / "local.log").write_text("unrelated")
        (self.release / "windows/runtime/java/local.conf").write_text("unrelated")
        ts.fetch(self.cache)
        ts.bundle(self.cache, self.release, self.output)
        for system in ("linux", "windows"):
            (self.release / system).rename(self.release / (system + "-x64"))
        other = self.base / "another.zip"
        ts.bundle(self.cache, self.release, other)
        self.assertEqual(self.output.read_bytes(), other.read_bytes())
        with ZipFile(self.output) as archive:
            self.assertEqual(set(ts.files()) | {"SHA256SUMS", "ORIGINS.txt"}, set(archive.namelist()))
            self.assertEqual(archive.read(ts.SOURCES), b"source bytes")
            self.assertEqual(archive.read("linux-x64/runtime/java/release"), b"Linux JRE")
            self.assertNotIn(str(self.base), archive.read("ORIGINS.txt").decode())
            sums = archive.read("SHA256SUMS").decode().splitlines()
            self.assertEqual(sums, [f"{pin(archive.read(key))[1]}  {key}"
                                    for key in sorted(archive.namelist()) if key != "SHA256SUMS"])
        (self.cache / ts.SOURCES).unlink()
        ts.verify(other)
        self.network.assert_not_called()

    def test_missing_or_corrupt_cache_never_falls_back_to_network_or_publishes(self):
        source = self.cache / ts.SOURCES
        for data in (b"source byte", b"source bytes!", b"source byte?"):
            source.write_bytes(data)
            with self.assertRaises(ValueError):
                ts.bundle(self.cache, self.release, self.output)
            with self.assertRaises(ValueError):
                ts.fetch(self.cache)
            self.assertEqual(data, source.read_bytes())
            self.assertFalse(self.output.exists())
        source.unlink()
        with self.assertRaises(FileNotFoundError):
            ts.bundle(self.cache, self.release, self.output)
        self.assertFalse(list(self.base.glob(".temurin-*")))
        self.network.assert_not_called()

    def test_explicit_fetch_only_fills_missing_verified_files(self):
        source = self.cache / ts.SOURCES
        data = source.read_bytes()
        source.unlink()
        self.network.side_effect = None
        get = self.network.return_value.open
        get.return_value = BytesIO(b"bad response")
        with self.assertRaises(ValueError):
            ts.fetch(self.cache)
        self.assertFalse(source.exists())
        self.assertFalse(list(self.cache.glob(".temurin-*")))
        get.reset_mock()
        get.return_value = BytesIO(data)
        ts.fetch(self.cache)
        ts.fetch(self.cache)
        get.assert_called_once_with(ts.BASE + ts.SOURCES, timeout=90)
        self.assertEqual(source.read_bytes(), data)

    def test_missing_or_swapped_release_and_unexpected_marker_content(self):
        windows = self.release / "windows/runtime/java/release"
        original = windows.read_bytes()
        for invalid in (b"Linux JRE", original + b'\nPRIVATE="local"'):
            windows.write_bytes(invalid)
            with self.assertRaises(ValueError):
                ts.bundle(self.cache, self.release, self.output)
        windows.unlink()
        with self.assertRaises(FileNotFoundError):
            ts.bundle(self.cache, self.release, self.output)
        self.assertFalse(self.output.exists())

    def test_linked_cache_file_and_existing_destination_are_rejected(self):
        os.link(self.cache / ts.SOURCES, self.base / "alias")
        with self.assertRaises(ValueError):
            ts.bundle(self.cache, self.release, self.output)
        (self.base / "alias").unlink()
        self.output.write_bytes(b"existing")
        with self.assertRaises(FileExistsError):
            ts.bundle(self.cache, self.release, self.output)
        self.assertEqual(self.output.read_bytes(), b"existing")

    def test_inconsistent_metadata_even_if_an_individual_pin_was_updated(self):
        for name, invalid in (
            (ts.LINUX + ".json", (self.cache / (ts.WINDOWS + ".json")).read_bytes()),
            (ts.SOURCES + ".json", (self.cache / (ts.SOURCES + ".json")).read_bytes().replace(
                ts.BUILD.encode(), b"0" * 40)),
            (ts.SOURCES + ".sha256.txt", (self.cache / (ts.LINUX + ".sha256.txt")).read_bytes()),
            (ts.SCRIPTS, build_archive("0" * 40)),
        ):
            with self.subTest(name=name), self.assertRaises(ValueError):
                ts.checked_copy(name, pin(invalid), BytesIO(invalid))

    def test_extra_or_changed_payload_with_a_valid_zip_crc_fails(self):
        ts.bundle(self.cache, self.release, self.output)
        bad = self.base / "tampered.zip"
        with ZipFile(self.output) as original, ZipFile(bad, "x") as replacement:
            for item in original.infolist():
                data = original.read(item)
                replacement.writestr(item, b"source byte?" if item.filename == ts.SOURCES else data)
        with self.assertRaisesRegex(ValueError, "SHA-256"):
            ts.verify(bad)
        with ZipFile(self.output, "a") as archive:
            archive.writestr("private-log.txt", b"local")
        with self.assertRaises(ValueError):
            ts.verify(self.output)


if __name__ == "__main__":
    unittest.main()
