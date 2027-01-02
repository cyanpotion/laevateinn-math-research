import copy
import hashlib
import http.client
import io
import json
from pathlib import Path
import sys
import tarfile
import tempfile
import threading
import tomllib
import unittest
from unittest import mock
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import distribution as delivery


def response(data, size, etag='"v1"', span=None):
    status = "206 Partial Content" if span else "200 OK"
    headers = f"HTTP/1.1 {status}\r\nETag: {etag}\r\nContent-Length: {size}\r\n"
    if span:
        headers += f"Content-Range: {span}\r\n"
    sock = mock.Mock()
    sock.makefile.return_value = io.BytesIO((headers + "\r\n").encode() + data)
    stream = http.client.HTTPResponse(sock)
    stream.begin()
    return stream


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
            windows = ["app/launch.ps1", "resources/www/icon/laevateinn.ico", "Laevateinn.cmd", "Create-Shortcut.cmd"]
            for path, data in payload("windows", windows).items():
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
                self.assertNotIn(".itch.toml", z.namelist())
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
        self.assertEqual(delivery.verify_client(self.root, 42, 15, self.root, receipt["launcher"]), 12)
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
                launcher = "Laevateinn.cmd" if platform == "windows" else "Laevateinn.sh"
                self.assertEqual(tomllib.loads(archive.read(".itch.toml").decode()),
                                 {"actions": [{"name": "play", "path": launcher}]})
                self.assertIn(launcher, archive.namelist())
                if platform == "windows":
                    self.assertIn("Create-Shortcut.cmd", archive.namelist())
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
        cdn, form = mock.Mock(), mock.Mock()
        form.open.side_effect = [io.BytesIO(page), io.BytesIO(b'{"url":"https://cdn.test/game"}'), io.BytesIO(page)]
        cdn.open.return_value = response(b"content", 7)
        with mock.patch("distribution.request.build_opener", side_effect=[cdn, form, cdn, form]) as client:
            delivery.fetch_public(self.root, row)
            self.assertEqual((self.root / "windows-x64.zip").read_bytes(), b"content")
            with self.assertRaises(FileExistsError):
                delivery.fetch_public(self.root, row)
            with self.assertRaisesRegex(ValueError, "unavailable"):
                delivery.fetch_public(self.root, {"channel": "linux-x64", "upload": 12})
            cdn.open.assert_called_once()
            self.assertEqual(len(client.call_args_list[0].args), 1)
            self.assertIsInstance(client.call_args_list[1].args[1], delivery.request.HTTPCookieProcessor)
            self.assertEqual(cdn.open.call_args.args[0].header_items(), [("Accept-encoding", "identity")])

    def donation_flow(self, *, skip=True, landing=None, paid=False, preview=True):
        project = "https://" + delivery.ITCH_PROJECT.replace("/", ".itch.io/")
        if landing is None:
            landing = project + "/download/example.test%2Btest%3D"
        storefront = f'<a href="{project}/purchase">Download Now</a>'
        checkout = '<meta name="csrf_token" value="guest">'
        if skip:
            checkout += '<a class="direct_download_btn">Skip</a>'
        downloads = '<meta name="csrf_token" value="files"><a data-upload_id="11">'
        if paid:
            downloads += f'<a data-upload_id="{delivery.NOTES_FULL}">'
        if preview:
            downloads += f'<a data-upload_id="{delivery.NOTES_PREVIEW}">'
        pages = [storefront, checkout, json.dumps({"url": landing}), downloads,
                 '{"url":"https://cdn.test/game"}']
        session = mock.Mock()
        session.open.side_effect = [io.BytesIO(html.encode()) for html in pages]
        return project, session

    def test_optional_book_uses_only_free_itch_flow(self):
        project, session = self.donation_flow()
        with mock.patch("distribution.request.build_opener", return_value=session):
            self.assertEqual(delivery.itch_url(11), "https://cdn.test/game")
        home, checkout, skip, guest, file = [c.args[0] for c in session.open.call_args_list]
        self.assertEqual(home, project)
        self.assertEqual(checkout, project + "/purchase")
        self.assertEqual(skip.full_url, project + "/download_url")
        self.assertEqual(skip.data, b"csrf_token=guest")
        self.assertEqual(skip.get_header("Referer"), checkout)
        self.assertEqual(file.get_header("Referer"), guest)
        self.assertEqual(file.full_url, project + "/file/11")
        self.assertEqual(file.data, b"csrf_token=files")

    def test_reject_payment_only_cross_project_or_exposed_book(self):
        for opts, requests in [({"skip": False}, 2), ({"landing": "https://elsewhere.test/download/x"}, 3),
                               ({"landing": "https://xenoamess.itch.io/other/download/x"}, 3),
                               ({"paid": True}, 4), ({"preview": False}, 4)]:
            _, session = self.donation_flow(**opts)
            with self.subTest(opts=opts), mock.patch("distribution.request.build_opener", return_value=session):
                with self.assertRaises(ValueError):
                    delivery.itch_url(11)
                self.assertEqual(session.open.call_count, requests)
        with mock.patch("distribution.request.build_opener") as client:
            with self.assertRaises(ValueError):
                delivery.itch_url(delivery.NOTES_FULL)
            client.assert_not_called()

    @mock.patch("distribution.time.sleep")
    @mock.patch("distribution.request.build_opener")
    def test_interrupted_transfer_resumes_only_the_same_object(self, client, sleep):
        cdn = client.return_value.open
        url = mock.Mock(side_effect=["https://cdn.test/old", "https://cdn.test/new"])
        cdn.side_effect = [response(b"con", 7), response(b"tent", 4, span="bytes 3-6/7")]
        digest = delivery.anonymous_download("game", url, expected_size=7)
        self.assertEqual(digest, hashlib.sha256(b"content").hexdigest())
        resumed = cdn.call_args.args[0]
        self.assertEqual(resumed.full_url, "https://cdn.test/new")
        self.assertEqual(resumed.get_header("Range"), "bytes=3-")
        self.assertEqual(resumed.get_header("If-range"), '"v1"')
        for etag, span in [('"other"', "bytes 3-6/7"), ('"v1"', "bytes 2-5/7"), ('"v1"', "bytes 3-6/8")]:
            cdn.side_effect = [response(b"con", 7), response(b"tent", 4, etag, span)]
            with self.subTest(etag=etag, span=span), self.assertRaises(ValueError):
                delivery.anonymous_download("game", lambda: "https://cdn.test/game", expected_size=7)

    @mock.patch("distribution.time.sleep")
    @mock.patch("distribution.request.build_opener")
    def test_full_retry_discards_prefix_and_weak_etags_never_resume(self, client, sleep):
        cdn = client.return_value.open
        for etag, expected in [('W/"weak"', None), ('"strong"', "bytes=6-")]:
            cdn.side_effect = [response(b"broken", 7, etag), response(b"new", 3)]
            out = io.BytesIO()
            delivery.anonymous_download("game", lambda: "https://cdn.test/game", output=out)
            self.assertEqual(cdn.call_args.args[0].get_header("Range"), expected)
            self.assertEqual(out.getvalue(), b"new")

    @mock.patch("distribution.time.sleep")
    @mock.patch("distribution.request.build_opener")
    def test_unsafe_redirects_and_failed_signed_urls_are_private(self, client, sleep):
        for url in ["http://cdn.test/plain", "https://publisher:secret@cdn.test/"]:
            with self.assertRaises(ValueError):
                delivery.PublicRedirect().redirect_request(None, None, 302, "", {}, url)
        secret = "https://cdn.test/game?token=hidden"
        client.return_value.open.side_effect = OSError(secret)
        with mock.patch("distribution.itch_url", return_value=secret), self.assertRaises(RuntimeError) as err:
            delivery.fetch_public(self.root, {"channel": "windows-x64", "upload": 11})
        self.assertNotIn("hidden", str(err.exception))
        self.assertFalse((self.root / "windows-x64.zip").exists())

    def test_downloads_overlap_and_changed_builds_block_receipt(self):
        together = threading.Barrier(2, timeout=10)

        def fetch(folder, row):
            together.wait()
            platform = row["channel"].split("-")[0]
            delivery.itch_zip(self.root, platform, folder / (row["channel"] + ".zip"))

        with mock.patch("distribution.subprocess.run", side_effect=self.status):
            builds = delivery.current_builds("butler", "1.2.3")
        changed = copy.deepcopy(builds)
        changed["linux"]["upload"] += 1
        report = {"tag": self.tag}
        with mock.patch("distribution.current_builds", side_effect=[builds, changed]), \
                mock.patch("distribution.fetch_public", side_effect=fetch), self.assertRaisesRegex(ValueError, "changed"):
            delivery.record_butler(self.root, self.stage, "butler", report, fetch=True)
        self.assertEqual(report, {"tag": self.tag})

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

    def test_butler_rejects_missing_or_redirected_launch_action(self):
        inventory = delivery.platform_inventory(self.root, "windows")
        good = self.root / "windows.zip"
        delivery.itch_zip(self.root, "windows", good)
        for replacement in (None, b'[[actions]]\nname = "play"\npath = "Create-Shortcut.cmd"\n'):
            bad = self.root / "bad-action.zip"
            with zipfile.ZipFile(good) as source, zipfile.ZipFile(bad, "w") as dest:
                for entry in source.infolist():
                    if entry.filename != ".itch.toml":
                        dest.writestr(entry, source.read(entry))
                    elif replacement is not None:
                        dest.writestr(entry, replacement)
            with self.subTest(replacement=replacement), self.assertRaisesRegex(ValueError, r"\.itch\.toml"):
                delivery.verify_itch_zip(bad, "windows", *inventory)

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
                delivery.verify_itch_zip(bad, "linux", *inventory)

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
