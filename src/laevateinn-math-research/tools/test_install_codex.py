"""Offline installer tests using tiny, synthetic packages and isolated game roots."""

from concurrent.futures import ThreadPoolExecutor
from dataclasses import replace
import hashlib
from io import BytesIO
import multiprocessing
import os
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest.mock import patch

import install_codex as installer


BINARY = b"synthetic Codex bytes"


def windows_error(code):
    error = PermissionError("simulated Windows rename failure")
    error.winerror = code
    return error


def staged_install(root, package, archive, ready, release):
    """A separate installer, deliberately paused before publication."""
    extract = installer.extract

    def hold(*args):
        extract(*args)
        ready.set()
        if not release.wait(20):
            raise TimeoutError("test installer was not released")

    with patch.object(installer, "extract", side_effect=hold):
        installer.install(root, package, archive)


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

    def test_second_process_cannot_download_clean_or_publish_over_first(self):
        spec = self.package()
        ctx = multiprocessing.get_context("spawn")
        ready, release = ctx.Event(), ctx.Event()
        first = ctx.Process(target=staged_install, args=(self.root, spec, self.archive, ready, release))
        first.start()
        try:
            self.assertTrue(ready.wait(15), "first installer failed to stage")
            self.assertFalse(self.destination.exists())
            def contend():
                with self.assertRaisesRegex(ValueError, "in progress"):
                    installer.install(self.root, spec, self.archive)

            with patch.object(installer, "fetch", side_effect=AssertionError("duplicate download")):
                with ThreadPoolExecutor(max_workers=8) as pool:
                    contenders = [pool.submit(contend) for _ in range(8)]
                    for future in contenders:
                        future.result(timeout=10)
            self.assertFalse(self.destination.exists())
        finally:
            release.set()
            first.join(15)
            if first.is_alive():
                first.terminate()
                first.join(5)
        self.assertEqual(first.exitcode, 0)
        self.assertEqual(list(self.parent.iterdir()), [self.destination])
        self.assertEqual((self.destination / spec.executable).read_bytes(), BINARY)

    def test_killed_installer_releases_lock_without_adopting_its_scratch(self):
        spec = self.package()
        ctx = multiprocessing.get_context("spawn")
        ready, release = ctx.Event(), ctx.Event()
        first = ctx.Process(target=staged_install, args=(self.root, spec, self.archive, ready, release))
        first.start()
        try:
            self.assertTrue(ready.wait(15))
        finally:
            if first.is_alive():
                first.terminate()
            first.join(10)
        self.assertFalse(first.is_alive())
        self.assertFalse(self.destination.exists())
        # An abrupt process death can leave a private staging folder. A later installer
        # must neither publish its contents nor remove an unrelated process's files.
        scratch, = self.parent.glob(".install-*")
        abandoned = scratch / "package" / spec.executable
        abandoned.write_bytes(b"abandoned")
        binary = installer.install(self.root, spec, self.archive)
        self.assertEqual(binary.read_bytes(), BINARY)
        self.assertEqual(abandoned.read_bytes(), b"abandoned")

    def test_interrupted_extraction_leaves_no_target_and_allows_retry(self):
        spec = self.package()

        def interrupt(archive, stage, package):
            (stage / "bin").mkdir()
            (stage / package.executable).write_bytes(b"incomplete")
            raise KeyboardInterrupt()

        with patch.object(installer, "extract", side_effect=interrupt):
            with self.assertRaises(KeyboardInterrupt):
                installer.install(self.root, spec, self.archive)
        self.assertEqual(list(self.parent.iterdir()), [])
        binary = installer.install(self.root, spec, self.archive)
        self.assertEqual(binary.read_bytes(), BINARY)

    def test_late_empty_destination_is_never_replaced(self):
        spec = self.package()
        real_publish = installer.publish

        def race(stage, destination):
            destination.mkdir()
            real_publish(stage, destination)

        with patch.object(installer, "publish", side_effect=race):
            with self.assertRaises((ValueError, OSError)):
                installer.install(self.root, spec, self.archive)
        self.assertEqual(list(self.parent.iterdir()), [self.destination])
        self.assertEqual(list(self.destination.iterdir()), [])

    def test_windows_publication_retries_only_the_atomic_rename(self):
        self.parent.mkdir(parents=True)
        for code in (5, 32, 33):
            with self.subTest(winerror=code):
                stage = self.parent / "stage"
                stage.mkdir()
                (stage / "binary").write_bytes(BINARY)
                destination = self.parent / str(code)
                original = Path.rename
                attempts = []

                def busy_once(source, target):
                    attempts.append((source, target))
                    if len(attempts) == 1:
                        raise windows_error(code)
                    return original(source, target)

                with patch.object(Path, "rename", busy_once), patch.object(installer.time, "sleep") as wait:
                    installer._publish_windows(stage, destination)
                wait.assert_called_once()
                self.assertEqual(attempts, [(stage, destination)] * 2)
                self.assertEqual((destination / "binary").read_bytes(), BINARY)

    @unittest.skipUnless(os.name == "nt", "Windows directory sharing semantics")
    def test_windows_scanner_can_hold_executable_beyond_first_retry_window(self):
        spec = self.package()
        publish = installer.publish
        waits = []

        def scan(stage, destination):
            # Keep a real non-delete-sharing handle open while the installer tries to
            # rename the containing directory. Only the passage of time is simulated.
            with (stage / spec.executable).open("rb") as held:
                def wait(delay):
                    self.assertFalse(destination.exists())
                    self.assertTrue(stage.is_dir())
                    waits.append(delay)
                    if sum(waits) >= 2.5:
                        held.close()

                with patch.object(installer.time, "sleep", side_effect=wait):
                    publish(stage, destination)

        with patch.object(installer, "publish", side_effect=scan) as publication, \
                patch.object(installer, "extract", wraps=installer.extract) as extract, \
                patch.object(installer, "fetch", wraps=installer.fetch) as fetch:
            binary = installer.install(self.root, spec, self.archive)
        publication.assert_called_once()
        fetch.assert_called_once()
        extract.assert_called_once()
        self.assertGreaterEqual(sum(waits), 2.5)
        self.assertEqual(binary.read_bytes(), BINARY)
        self.assertEqual(list(self.parent.iterdir()), [self.destination])

    def test_windows_persistent_access_denial_is_bounded_and_propagated(self):
        error = windows_error(5)
        with patch.object(Path, "rename", side_effect=error) as rename, patch.object(installer.time, "sleep") as wait:
            with self.assertRaises(PermissionError) as failed:
                installer._publish_windows(self.root, self.destination)
        self.assertIs(failed.exception, error)
        self.assertEqual(rename.call_count, 9)
        self.assertEqual(wait.call_count, 8)
        self.assertLessEqual(sum(call.args[0] for call in wait.call_args_list), 5)
        self.assertFalse(self.destination.exists())

    def test_windows_destination_created_during_wait_stops_publication(self):
        self.parent.mkdir(parents=True)
        stage = self.parent / "stage"
        stage.mkdir()
        for busy_count in (1, 6):
            with self.subTest(busy_count=busy_count):
                destination = self.parent / str(busy_count)
                def race(_):
                    if rename.call_count == busy_count:
                        destination.mkdir()

                with patch.object(Path, "rename", side_effect=windows_error(32)) as rename, \
                        patch.object(installer.time, "sleep", side_effect=race):
                    with self.assertRaises(FileExistsError):
                        installer._publish_windows(stage, destination)
                self.assertEqual(rename.call_count, busy_count)
                self.assertTrue(stage.is_dir())
                self.assertEqual(list(destination.iterdir()), [])

    def test_windows_unrelated_errors_never_wait_or_retry(self):
        for error in (windows_error(3), windows_error(87), windows_error(183), PermissionError("no winerror")):
            with self.subTest(error=error), patch.object(Path, "rename", side_effect=error) as rename, \
                    patch.object(installer.time, "sleep") as wait:
                with self.assertRaises(OSError) as failed:
                    installer._publish_windows(self.root, self.destination)
                self.assertIs(failed.exception, error)
                rename.assert_called_once()
                wait.assert_not_called()

    def test_mismatched_version_is_rejected_before_staging(self):
        spec = replace(self.package(), version="0.180.0-rc.1")
        with patch.object(installer, "fetch", side_effect=AssertionError("wrong release")):
            with self.assertRaisesRegex(ValueError, "version"):
                installer.install(self.root, spec, self.archive)
        self.assertFalse(self.destination.exists())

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

    @unittest.skipUnless(os.name == "nt", "Windows path normalization")
    def test_windows_ambiguous_paths_never_stage_in_another_directory(self):
        spec = self.package()
        game = self.root / "Research"
        game.mkdir()
        for suffix in (".", " "):
            with self.subTest(root_suffix=suffix):
                alias = game.with_name(game.name + suffix)
                with self.assertRaises(ValueError):
                    installer.install(alias, spec, self.archive)
                self.assertFalse((game / "runtime").exists())
            with self.subTest(archive_suffix=suffix):
                alias = self.archive.with_name(self.archive.name + suffix)
                with self.assertRaises(ValueError):
                    installer.checked_path(alias, directory=False)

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
