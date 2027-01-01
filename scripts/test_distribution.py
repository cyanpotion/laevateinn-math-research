import copy
import io
import json
from pathlib import Path
import sys
import tarfile
import tempfile
import unittest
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
        common = ["LICENSE", "SHA256SUMS", "app/laevateinn.jar"]
        with zipfile.ZipFile(self.root / delivery.FILES["windows"], "w") as z:
            for path in common + ["app/launch.ps1", "resources/www/icon/laevateinn.ico"]:
                z.writestr("windows/" + path, b"content")
        with tarfile.open(self.root / delivery.FILES["linux"], "w:gz") as tar:
            for path in common + ["runtime/java/bin/java", "runtime/git/bin/git", "Laevateinn.sh"]:
                info = tarfile.TarInfo("linux/" + path)
                info.mode = 0o644 if path in common else 0o755
                info.size = 1
                tar.addfile(info, io.BytesIO(b"x"))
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
        self.assertEqual(delivery.verify_client(self.root, 42, 15, self.root, receipt["launcher"]), 9)
        with self.assertRaisesRegex(ValueError, "selected build"):
            delivery.verify_client(self.root, 42, 17, self.root, receipt["launcher"])
        (installation / "app/laevateinn.jar").write_bytes(b"changed")
        with self.assertRaisesRegex(ValueError, "mismatch"):
            delivery.verify_client(self.root, 42, 15, self.root, receipt["launcher"])

    def test_channel_gate(self):
        receipt = self.prepare()
        args = self.tag, self.commit, receipt["archives"]
        with self.assertRaises(ValueError):
            delivery.reconcile(receipt, *args, "42")
        receipt["itch_downloads"] = receipt["archives"].copy()
        receipt["steam"].update(app_id=42, build_id=15, installed_files=9, client_verified=True, public=True)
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
