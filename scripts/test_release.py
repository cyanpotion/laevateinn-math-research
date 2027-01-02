import sys
import tempfile
import hashlib
from pathlib import Path
import threading
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import release_notes as notes
import ship


class ReleaseTests(unittest.TestCase):
    def setUp(self):
        self.text = notes.read("CHANGELOG.md")
        self.version, self.entry = notes.load()

    def test_history_and_extraction(self):
        history = notes.parse(self.text)
        self.assertTrue({"0.1.0", "0.1.1", "0.1.2", "0.1.3"} <= history.keys())
        self.assertEqual(self.version, next(iter(history)))
        self.assertNotIn("## 0.1.0 ·", self.entry)
        with self.assertRaises(ValueError):
            notes.load("v99.99.99")
        with self.assertRaises(ValueError):
            notes.read("CHANGELOG.md", "master")

    def test_missing_incomplete_duplicate_or_placeholder(self):
        for bad in ("", self.entry + self.entry, self.entry.replace("### 修复", "### 错误"),
                    self.entry.split("### 已知")[0], self.entry + "\n- TBD",
                    self.entry.replace("### 改进", "<!--\n### 改进") + "-->",
                    "\n".join(line for line in self.entry.splitlines() if notes.HAN.search(line)),
                    "\n".join(line for line in self.entry.splitlines()
                              if line.startswith("#") or not notes.HAN.search(line))):
            with self.subTest(input=bad[:25]), self.assertRaises(ValueError):
                notes.parse(bad)

    def test_immutable_inputs_and_version_mismatch(self):
        read = notes.read
        commit = "f" * 40

        def source(name, sha):
            self.assertEqual(sha, commit)
            text = read(name)
            return text.replace("gameVersion=", "gameVersion=9") if name.endswith("x8l") else text

        with patch.object(notes, "read", side_effect=source), self.assertRaises(ValueError):
            notes.load("v" + self.version, commit)

    def test_contributors_must_label_both_translations(self):
        for bad in (self.entry.replace("**EN**", "**中文**", 1).replace("**EN**", "**中文**"),
                    self.entry.replace("**中文** ", "", 1), self.entry.replace(" / ", " ", 1)):
            with self.assertRaises(ValueError):
                notes.parse(bad)

    def test_formats(self):
        files = notes.render(self.version, self.entry)
        self.assertTrue(files["github.md"].startswith(files["en.md"].splitlines()[0]))
        self.assertIn(files["zh-CN.md"], files["github.md"])
        self.assertIn(f"/zh-CN/#v{self.version}", files["itch.md"])
        self.assertIn(f"download/v{self.version}/Laevateinn-windows-x64.zip", files["github.md"])
        self.assertIn("### Added", files["itch.md"])
        self.assertNotIn("### 新增", files["itch.md"])
        self.assertIn("[h2]Compatibility[/h2]", files["steam.bbcode"])
        self.assertIn("[h2]兼容性[/h2]", files["steam.zh-CN.bbcode"])
        self.assertNotIn("###", files["steam.bbcode"])

    def test_receipts_are_version_and_channel_bound(self):
        proof = dict(version=self.version, sha256=notes.digest(self.entry),
                     itch="https://xenoamess.itch.io/laevateinn-math-research/devlog/123/sample",
                     steam="https://store.steampowered.com/news/app/42/view/300")
        args = "42", self.version, self.entry
        notes.verify_announcements(dict(announcements=proof), *args)
        for key, bad in (("version", "other"), ("sha256", "a" * 64), ("itch", ""),
                         ("itch", proof["itch"].replace("xenoamess", "other")),
                         ("steam", proof["steam"].replace("42", "43"))):
            with self.subTest(key=key), self.assertRaises(ValueError):
                notes.verify_announcements(dict(announcements={**proof, key: bad}), *args)


class StationTests(unittest.TestCase):
    def test_public_verification_needs_both_downloads_and_the_same_uploads(self):
        version, entry = notes.load()
        tag, commit = "v" + version, "a" * 40
        latest = dict(tag_name=tag, name=notes.localized(entry, "en").splitlines()[0][3:],
                      body=notes.render(version, entry)["github.md"], assets=[], html_url="release", published_at="now")
        builds = {p: dict(channel=c, build=i, upload=i + 10, version=version)
                  for i, (p, c) in enumerate(ship.channels.CHANNELS.items(), 1)}
        stage = {"archives": {}, "butler": builds}
        together = threading.Barrier(2, timeout=10)

        def download(name, get_url, *, expected_size):
            together.wait()
            self.assertEqual(get_url(), f"https://github.com/{ship.REPO}/releases/download/{tag}/{name}")
            self.assertEqual(expected_size, len(name))
            return hashlib.sha256(name.encode()).hexdigest()

        with tempfile.TemporaryDirectory() as work, patch.object(notes, "load", return_value=(version, entry)), \
                patch.object(ship, "api", side_effect=lambda path: latest if path == "releases/latest" else {"sha": commit}), \
                patch.object(ship.channels, "current_builds", return_value=builds) as heads, \
                patch.object(ship.channels, "anonymous_download", side_effect=download):
            root = Path(work)
            (root / "downloads").mkdir()
            for platform, name in ship.channels.FILES.items():
                (root / "downloads" / name).write_bytes(name.encode())
                digest = hashlib.sha256(name.encode()).hexdigest()
                stage["archives"][platform] = digest
                latest["assets"].append(dict(name=name, digest="sha256:" + digest, size=len(name), state="uploaded"))
            args = root, tag, commit, stage, "butler"
            heads.return_value = {**builds, "linux": {**builds["linux"], "upload": 99}}
            with self.assertRaisesRegex(ValueError, "itch.io"):
                ship.verify_public(*args)
            heads.return_value = builds
            expected = stage["archives"]["linux"]
            stage["archives"]["linux"] = "0" * 64
            with self.assertRaisesRegex(ValueError, "digest mismatch"):
                ship.verify_public(*args)
            self.assertFalse((root / "public.json").exists())
            stage["archives"]["linux"] = expected
            ship.verify_public(*args)
            self.assertTrue((root / "public.json").is_file())

    def test_resume_missing_assets_and_refuse_overwrite(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            (root / "a").write_bytes(b"a")
            (root / "b").write_bytes(b"b")
            row = dict(name="a", digest="sha256:" + hashlib.sha256(b"a").hexdigest(), size=1, state="uploaded")
            self.assertEqual(ship.missing_assets(root, [row]), [root / "b"])
            for wrong in [dict(state="starter"), dict(size=0), dict(name="other"), dict(digest="bad")]:
                with self.assertRaises(ValueError):
                    ship.missing_assets(root, [{**row, **wrong}])

    def test_push_only_missing_versions(self):
        def head(version, state="completed"):
            return dict(state=state, userVersion=version)
        self.assertTrue(ship.push_needed(head("0.1.9"), "0.1.10"))
        self.assertFalse(ship.push_needed(head("0.1.10"), "0.1.10"))
        self.assertFalse(ship.push_needed(head("0.1.10", "processing"), "0.1.10"))
        for previous in (head("0.2.0"), head("0.1.9", "processing"), head("0.1.9", "failed")):
            with self.assertRaises(ValueError):
                ship.push_needed(previous, "0.1.10")

    def test_no_qa_app(self):
        with patch.object(ship, "gh_json", return_value=[dict(total_count=1, variables=[dict(name="STEAM_RELEASE_APP_ID", value="4502590")])]):
            with self.assertRaises(ValueError):
                ship.steam_app()

    def test_production_app_switch_is_automatic_and_closed_on_bad_configuration(self):
        for value, expected in ((None, None), ("42", "42")):
            settings = [] if value is None else [dict(name="STEAM_RELEASE_APP_ID", value=value)]
            with patch.object(ship, "gh_json", return_value=[dict(total_count=len(settings), variables=settings)]):
                self.assertEqual(ship.steam_app(), expected)
        for invalid in ("0", " ", "test", "4502590", "3.14"):
            with self.assertRaises(ValueError):
                ship.channels.release_app(invalid)
        with patch.object(ship, "gh_json", side_effect=RuntimeError("offline")), self.assertRaises(RuntimeError):
            ship.steam_app()

    def test_staged_announcements_need_a_real_devlog_and_no_steam_claim(self):
        receipt = {"steam_delivery": "staged", "announcements": {
            "version": "0.2.0", "sha256": notes.digest("entry"),
            "itch": "https://xenoamess.itch.io/laevateinn-math-research/devlog/42/voice", "steam": ""}}
        notes.verify_announcements(receipt, None, "0.2.0", "entry")
        with self.assertRaises(ValueError):
            notes.verify_announcements(receipt, "42", "0.2.0", "entry")
        for key, value in (("itch", ""), ("steam", "https://store.steampowered.com/news/app/42/view/1")):
            with self.assertRaises(ValueError):
                notes.verify_announcements({**receipt, "announcements": {**receipt["announcements"], key: value}},
                                           None, "0.2.0", "entry")

    def test_frozen_release_must_be_an_ancestor_of_master(self):
        self.assertEqual(ship.release_commit("prepare", "v0.2.0", "head"), "head")
        with patch.object(ship, "output", return_value="game"), patch.object(ship.subprocess, "run") as git:
            self.assertEqual(ship.release_commit("publish", "v0.2.0", "master"), "game")
            git.assert_called_once_with(["git", "merge-base", "--is-ancestor", "game", "master"],
                                        cwd=ship.ROOT, check=True)

    def test_workflow_failure_blocks_release(self):
        for bad in [dict(head_branch="experiment"), dict(head_sha="other"), dict(conclusion="failure")]:
            data = dict(status="completed", conclusion="success", head_branch="master", head_sha="a", html_url="url")
            with patch.object(ship, "api", return_value={**data, **bad}):
                with self.assertRaises((RuntimeError, ValueError)):
                    ship.wait_for_run(99, "a")


if __name__ == "__main__":
    unittest.main()
