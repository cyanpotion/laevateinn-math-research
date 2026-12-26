"""Offline installer tests using tiny, synthetic packages and isolated game roots."""

from dataclasses import replace
import hashlib
from io import BytesIO
import os
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest.mock import patch

import install_codex as installer


BINARY = b"synthetic Codex bytes"


class InstallCodexTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.archive = self.root / "release.tar.gz"
        self.parent = self.root / "runtime/codex"
        self.destination = self.parent / installer.VERSION

    def package(self, platform="windows-x64", extras=()):
        spec = installer.PACKAGES[platform]
        with tarfile.open(self.archive, "w:gz") as bundle:
            directory = tarfile.TarInfo("bin")
            directory.type = tarfile.DIRTYPE
            bundle.addfile(directory)
            exe = tarfile.TarInfo(spec.executable)
            exe.size = len(BINARY)
            exe.mode = 0o7755
            bundle.addfile(exe, BytesIO(BINARY))
            for extra in extras:
                bundle.addfile(extra)
        return replace(spec, archive_size=self.archive.stat().st_size,
                       archive_sha256=hashlib.sha256(self.archive.read_bytes()).hexdigest(),
                       executable_sha256=hashlib.sha256(BINARY).hexdigest())

    def test_java_and_installer_trust_the_same_binaries(self):
        pins = installer.GAME / "src/main/resources" / f"codex-{installer.VERSION}.properties"
        actual = dict(line.split("=") for line in pins.read_text(encoding="ascii").splitlines())
        self.assertEqual(actual, {key: value.executable_sha256 for key, value in installer.PACKAGES.items()})

    def test_offline_install_does_not_download_or_overwrite(self):
        spec = self.package()
        with patch.object(installer, "build_opener", side_effect=AssertionError):
            binary = installer.install(self.root, spec, self.archive)
            self.assertEqual(binary, self.destination / "bin/codex.exe")
            self.assertEqual(binary.read_bytes(), BINARY)
            binary.write_bytes(b"existing")
            with self.assertRaises(ValueError):
                installer.install(self.root, spec, self.archive)
            self.assertEqual(binary.read_bytes(), b"existing")
        self.assertEqual(list(self.parent.iterdir()), [self.destination])

    def test_linux_download_uses_only_the_pinned_release(self):
        spec = self.package("linux-x64")
        with patch.object(installer, "build_opener") as opener:
            opener.return_value.open.return_value = BytesIO(self.archive.read_bytes())
            binary = installer.install(self.root, spec)
            call = opener.return_value.open.call_args
            self.assertEqual(call.args[0], installer.RELEASE + "/codex-package-x86_64-unknown-linux-musl.tar.gz")
        self.assertEqual(binary, self.destination / "bin/codex")
        if os.name == "posix":
            self.assertEqual(binary.stat().st_mode & 0o7777, 0o700)
        for url in ("http://github.com/archive", "https://example.org/archive"):
            with self.assertRaises(ValueError):
                installer.ReleaseRedirect().redirect_request(None, None, 302, "", {}, url)

    def test_wrong_size_archive_or_binary_digest_leaves_no_package(self):
        spec = self.package()
        for invalid in (replace(spec, archive_size=spec.archive_size - 1),
                        replace(spec, archive_size=spec.archive_size + 1),
                        replace(spec, archive_sha256="0" * 64),
                        replace(spec, executable_sha256="0" * 64)):
            with self.assertRaises(ValueError):
                installer.install(self.root, invalid, self.archive)
            self.assertEqual(list(self.parent.iterdir()), [])

    def test_unsafe_members_and_duplicates_never_publish(self):
        for name in ("../escape", "/absolute", "bin/../escape", "bin//double", r"bin\escape",
                     "bin/NUL.txt", "bin/stream:ads", "bin/codex.exe"):
            with self.subTest(name=name):
                spec = self.package(extras=[tarfile.TarInfo(name)])
                with self.assertRaises((ValueError, OSError)):
                    installer.install(self.root, spec, self.archive)
                self.assertEqual(list(self.parent.iterdir()), [])
        for kind in (tarfile.SYMTYPE, tarfile.LNKTYPE, tarfile.FIFOTYPE):
            entry = tarfile.TarInfo("bin/other")
            entry.type = kind
            entry.linkname = "bin/codex.exe"
            with self.assertRaises(ValueError):
                installer.install(self.root, self.package(extras=[entry]), self.archive)
            self.assertEqual(list(self.parent.iterdir()), [])

    def test_rejects_traversal_and_linked_archives(self):
        spec = self.package()
        with self.assertRaises(ValueError):
            installer.install(self.root / ".." / self.root.name, spec, self.archive)
        linked = self.root / "linked.tar.gz"
        os.link(self.archive, linked)
        with self.assertRaises(ValueError):
            installer.install(self.root, spec, linked)
        self.assertEqual(list(self.parent.iterdir()), [])

    def test_rejects_linked_destination_without_touching_target(self):
        external = self.root / "other"
        external.mkdir()
        runtime = self.root / "runtime"
        if os.name == "nt":
            # Directory junctions do not require the Windows symlink privilege.
            import _winapi
            _winapi.CreateJunction(str(external), str(runtime))
        else:
            runtime.symlink_to(external, target_is_directory=True)
        with self.assertRaises(ValueError):
            installer.install(self.root, self.package(), self.archive)
        self.assertEqual(list(external.iterdir()), [])

    def test_unsupported_cpu_or_system(self):
        with patch("platform.machine", return_value="arm64"):
            with self.assertRaises(ValueError):
                installer.host_package()
        with patch("platform.system", return_value="Darwin"):
            with self.assertRaises(ValueError):
                installer.host_package()


if __name__ == "__main__":
    unittest.main()
