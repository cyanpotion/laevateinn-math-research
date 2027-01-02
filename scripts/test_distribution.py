import copy
import hashlib
import io
import json
from pathlib import Path
import sys
import tarfile
import tempfile
import unittest
from unittest import mock
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import distribution as delivery


class DeliveryTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.stage = self.root / "stage"
        self.launcher = self.root / "Laevateinn.exe"
        self.launcher.write_bytes(b"test launcher")
        common = ["LICENSE", "app/laevateinn.jar"]

        def payload(platform, extra):
            files = {name: b"content" for name in common + extra}
            files["README.txt"] = f"版本 1.2.3  ·  {platform} x64\n".encode()
            files["SHA256SUMS"] = "".join(
                hashlib.sha256(data).hexdigest() + "  " + name + "\n" for name, data in files.items()).encode()
            return files

        with zipfile.ZipFile(self.root / delivery.FILES["windows"], "w") as z:
            for path, data in payload("windows", ["app/launch.ps1", "resources/www/icon/laevateinn.ico"]).items():
                z.writestr("windows/" + path, data)
        with tarfile.open(self.root / delivery.FILES["linux"], "w:gz") as tar:
            for path, data in payload("linux", ["runtime/java/bin/java", "runtime/git/bin/git", "Laevateinn.sh"]).items():
                info = tarfile.TarInfo("linux/" + path)
                info.mode = 0o644 if path in common + ["SHA256SUMS", "README.txt"] else 0o755
                info.size = len(data)
                tar.addfile(info, io.BytesIO(data))
        (self.root / "ARCHIVES.sha256").write_text(
            "".join(f"{delivery.sha(self.root / name)}  {name}\n" for name in delivery.FILES.values()), "ascii")
        self.tag = "v1.2.3"
        self.commit = "a" * 40

    def prepare(self):
        delivery.stage(self.root, self.stage, self.launcher, self.tag, self.commit)
        return json.loads((self.stage / "stage.json").read_text("ascii"))

    def test_layout_modes_and_sources(self):
        receipt = self.prepare()
        for platform, digest in receipt["steam_zips"].items():
            path = self.stage / (platform + ".zip")
            self.assertEqual(delivery.sha(path), digest)
            with zipfile.ZipFile(path) as z:
                self.assertIn("app/laevateinn.jar", z.namelist())
                if platform == "windows":
                    self.assertEqual(z.read("Laevateinn.exe"), self.launcher.read_bytes())
                    self.assertIn("steam-source/launcher.c", z.namelist())
                else:
                    self.assertTrue(z.getinfo("Laevateinn.sh").external_attr >> 16 & 0o111)
                    self.assertFalse(z.getinfo("LICENSE").external_attr >> 16 & 0o111)

    def test_invalid_member(self):
        with zipfile.ZipFile(io.BytesIO(), "w") as z:
            for path in ["../outside", "/absolute", "C:/file", "bad//name", "steam_appid.txt", "a/STEAM_APPID.TXT"]:
                with self.subTest(path=path), self.assertRaises(ValueError):
                    delivery.add(z, path, io.BytesIO())

    def test_changed_release(self):
        (self.root / delivery.FILES["linux"]).write_bytes(b"changed")
        with self.assertRaises(ValueError):
            self.prepare()
        self.assertFalse(self.stage.exists())

    def test_client_check_uses_steam_build_and_original_files(self):
        receipt = self.prepare()
        apps = self.root / "steamapps"
        installation = apps / "common" / "Test Game"
        with zipfile.ZipFile(self.stage / "windows.zip") as package:
            package.extractall(installation)
        (apps / "appmanifest_42.acf").write_text(
            '"AppState"\n{\n"appid" "42"\n"buildid" "15"\n"installdir" "Test Game"\n"StateFlags" "4"\n}\n',
            "ascii")
        self.assertEqual(delivery.verify_client(self.root, 42, 15, self.root, receipt["launcher"]), 10)
        with self.assertRaisesRegex(ValueError, "selected build"):
            delivery.verify_client(self.root, 42, 17, self.root, receipt["launcher"])
        (installation / "app/laevateinn.jar").write_bytes(b"changed")
        with self.assertRaisesRegex(ValueError, "mismatch"):
            delivery.verify_client(self.root, 42, 15, self.root, receipt["launcher"])

    def status(self, args, **kwargs):
        project, channel = args[2].split(":")
        i = list(delivery.CHANNELS.values()).index(channel) + 1
        head = {"id": i, "state": "completed", "userVersion": "1.2.3"}
        value = {"target": project, "channels": [{"name": channel, "uploadId": 10 + i, "head": head}]}
        return mock.Mock(stdout=json.dumps({"type": "result", "value": value}))

    def test_push_butler_dry_run(self):
        calls = []

        def fake_push(args, check):
            self.assertTrue(check)
            platform = Path(args[2]).stem.split("-")[0]
            calls.append(args[3])
            self.assertEqual(args[:2], ["butler", "push"])
            self.assertEqual(args[4:], ["--userversion", "1.2.3", "--context-timeout=180", "--dry-run"])
            with zipfile.ZipFile(args[2]) as archive:
                self.assertNotIn("Laevateinn.exe", archive.namelist())
                self.assertFalse(any(n.startswith("steam-source/") for n in archive.namelist()))
                self.assertIn("app/laevateinn.jar", archive.namelist())
                if platform == "linux":
                    self.assertTrue(archive.getinfo("Laevateinn.sh").external_attr >> 16 & 0o111)

        with mock.patch("distribution.subprocess.run", side_effect=fake_push):
            delivery.push_itch(self.root, self.tag, "butler", delivery.FILES, dry_run=True)
        self.assertEqual(calls, [delivery.ITCH_PROJECT + ":" + n for n in ("windows-x64", "linux-x64")])

    def test_reject_wrong_userversion(self):
        with mock.patch("distribution.subprocess.run") as push:
            with self.assertRaisesRegex(ValueError, "Package version"):
                delivery.push_itch(self.root, "v9.9.9", "butler", ["windows"])
            push.assert_not_called()

    def test_anonymous_download(self):
        page = b'<meta name="csrf_token" value="demo"><a data-upload_id="11">'
        row = {"channel": "windows-x64", "upload": 11}
        with mock.patch("distribution.request.build_opener") as client, \
                mock.patch("distribution.request.urlopen") as transfer:
            client.return_value.open.side_effect = [io.BytesIO(page), io.BytesIO(b'{"url":"https://cdn.test/game"}')]
            stream = io.BytesIO(b"content")
            stream.headers = {"Content-Length": "7"}
            transfer.return_value = stream
            delivery.fetch_public(self.root, row)
            self.assertEqual((self.root / "windows-x64.zip").read_bytes(), b"content")
            with self.assertRaises(FileExistsError):
                delivery.fetch_public(self.root, row)
            client.return_value.open.side_effect = [io.BytesIO(page)]
            with self.assertRaisesRegex(ValueError, "unavailable"):
                delivery.fetch_public(self.root, {"channel": "linux-x64", "upload": 12})
            transfer.assert_called_once()

    def test_butler_receipt(self):
        report = self.prepare()
        for platform, channel in delivery.CHANNELS.items():
            delivery.itch_zip(self.root, platform, self.stage / (channel + ".zip"))
        with mock.patch("distribution.subprocess.run", side_effect=self.status):
            delivery.record_butler(self.root, self.stage, "butler", report)
            with self.assertRaisesRegex(ValueError, "requested version"):
                delivery.current_builds("butler", "1.2.4")
        args = self.tag, self.commit, report["archives"], "42", self.root
        with self.assertRaises(ValueError):
            delivery.reconcile(report, *args)
        report["steam"].update(app_id=42, build_id=15, installed_files=10, client_verified=True, public=True)
        delivery.reconcile(report, *args)
        for key, value in [("version", "1.2.4"), ("build", 0), ("upload", False), ("channel", "windows-x64"),
                           ("manifest", "0" * 64)]:
            wrong = copy.deepcopy(report)
            wrong["butler"]["linux"][key] = value
            with self.subTest(key=key), self.assertRaises(ValueError):
                delivery.reconcile(wrong, *args)

    def test_staged_depots_only_before_production_app(self):
        report = self.prepare()
        for platform, channel in delivery.CHANNELS.items():
            delivery.itch_zip(self.root, platform, self.stage / (channel + ".zip"))
        with mock.patch("distribution.subprocess.run", side_effect=self.status):
            delivery.record_butler(self.root, self.stage, "butler", report)
        report["steam_delivery"] = "staged"

        def check(receipt, app=""):
            delivery.reconcile(receipt, self.tag, self.commit, report["archives"], app, self.root)
        check(report)
        for app in ("42", "4502590", "bad"):
            with self.assertRaises(ValueError):
                check(report, app)
        for key in ("butler", "steam_delivery", "launcher", "itch_downloads", "steam_zips"):
            with self.assertRaises(ValueError):
                check({k: v for k, v in report.items() if k != key})
        for key, wrong in (("app_id", 42), ("build_id", 79), ("public", True), ("client_verified", 0)):
            with self.assertRaises(ValueError):
                check({**report, "steam": {**report["steam"], key: wrong}})

    def test_butler_rejects_damaged_downloads(self):
        inventory = delivery.platform_inventory(self.root, "linux")
        good = self.root / "good.zip"
        delivery.itch_zip(self.root, "linux", good)
        for issue in ("extra", "missing", "changed", "mode"):
            bad = self.root / (issue + ".zip")
            with zipfile.ZipFile(good) as source, zipfile.ZipFile(bad, "w") as dest:
                for entry in source.infolist():
                    data = source.read(entry)
                    if entry.filename == "Laevateinn.sh":
                        if issue == "missing":
                            continue
                        if issue == "changed":
                            data += b"!"
                        if issue == "mode":
                            entry.external_attr = 0o100644 << 16
                    dest.writestr(entry, data)
                if issue == "extra":
                    dest.writestr("other.txt", b"unexpected")
            with self.subTest(issue=issue), self.assertRaises(ValueError):
                delivery.verify_itch_zip(bad, *inventory)

    def test_channel_gate(self):
        receipt = self.prepare()
        args = self.tag, self.commit, receipt["archives"]
        with self.assertRaises(ValueError):
            delivery.reconcile(receipt, *args, "42")
        receipt["itch_downloads"] = receipt["archives"].copy()
        receipt["steam"].update(app_id=42, build_id=15, installed_files=10, client_verified=True, public=True)
        delivery.reconcile(receipt, *args, "42")
        for wrong in ("43", None, ""):
            with self.assertRaises(ValueError):
                delivery.reconcile(receipt, *args, wrong)
        for key, value in [("tag", "v1.2.4"), ("commit", "b" * 40), ("steam_zips", {}),
                           ("itch_downloads", {}), ("launcher", "missing")]:
            with self.assertRaises(ValueError):
                delivery.reconcile({**receipt, key: value}, *args, "42")
        for key, value in [("installed_files", 0), ("client_verified", False), ("public", "true"),
                           ("build_id", True), ("app_id", 15)]:
            wrong = copy.deepcopy(receipt)
            wrong["steam"][key] = value
            with self.assertRaises(ValueError):
                delivery.reconcile(wrong, *args, "42")


if __name__ == "__main__":
    unittest.main()
