import sys
from pathlib import Path
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import release_notes as notes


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

    def test_formats(self):
        files = notes.render(self.version, self.entry)
        self.assertTrue(files["github.md"].startswith(self.entry))
        self.assertIn(f"download/v{self.version}/Laevateinn-windows-x64.zip", files["github.md"])
        self.assertEqual(files["itch.md"], self.entry)
        self.assertIn("[h2]兼容性 · Compatibility[/h2]", files["steam.bbcode"])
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


if __name__ == "__main__":
    unittest.main()
