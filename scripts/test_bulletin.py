import copy
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import bulletin as book


class BulletinTests(unittest.TestCase):
    def setUp(self):
        self.version, self.entry = book.notes.load()
        self.data = book.check(self.version, self.entry)

    def test_version_changelog_and_two_distinct_editions(self):
        for k, value in (("version", "0.0.0"), ("plates", 0), ("changelog", "x"),
                         ("pdf", {"en": "0" * 64}), ("pdf", dict.fromkeys(book.LANGS, "0" * 64)),
                         ("private_text", "never commit")):
            with self.subTest(field=k), self.assertRaises(ValueError):
                book.validate({**self.data, k: value}, self.version, self.entry)

    def test_private_root(self):
        with patch.dict(os.environ, LAEVATEINN_PUBLICATIONS=str(book.notes.ROOT / "docs")):
            with self.assertRaises(ValueError):
                book.directory(self.version)

    def test_local_checks_fail_on_edited_edition_or_missing_translation(self):
        with tempfile.TemporaryDirectory() as temp, patch.object(book, "directory", return_value=Path(temp)):
            root = Path(temp)
            book.initialize(root, self.version)
            with self.assertRaises(FileExistsError):
                book.initialize(root, self.version)
            with self.assertRaises(ValueError):
                book.sources(root, self.version, self.entry)
            draft = json.loads((root / "source.json").read_text("utf8"))
            for lang in book.LANGS:
                draft[lang] = draft["steps"][0][lang] = ["A & B", "<example>"]
                (root / lang / "opening.png").write_bytes(b"\x89PNG\r\n\x1a\n")
            (root / "source.json").write_text(json.dumps(draft), "utf8")
            self.assertIn("&lt;example&gt;", book.render(root, draft, "en", self.entry))
            data = copy.deepcopy(self.data)
            data["plates"] = 1
            _, data["source"] = book.sources(root, self.version, self.entry)
            out = root / data["source"]
            out.mkdir()
            for lang in book.LANGS:
                (out / (lang + ".pdf")).write_bytes(lang.encode())
                data["pdf"][lang] = book.digest(lang.encode())
            with patch.object(book.notes, "read", return_value=json.dumps(data)):
                book.check(self.version, self.entry, local=True)
                (out / "en.pdf").write_bytes(b"changed")
                with self.assertRaises(ValueError):
                    book.check(self.version, self.entry, local=True)


if __name__ == "__main__":
    unittest.main()
