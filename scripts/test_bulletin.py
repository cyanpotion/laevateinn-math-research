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

    def test_baseline_and_current_receipts_both_match_the_changelog(self):
        for tag in ("v0.2.1", "v0.3.0"):
            version, entry = book.issue(tag, backfill=True)
            self.assertEqual(tag[1:], book.check(version, entry)["version"])
        with self.assertRaises(ValueError):
            book.issue("v0.2.1/../other", backfill=True)

    def test_reuse_each_capture_once_and_include_all_release_sections(self):
        cover = {"layout": "cover", "zh-CN": ["系列", "本期"], "en": ["Series", "Issue"],
                 "body": [["capture", "desk"]]}
        page = {"plate": "reply", "aside": "desk"}
        changes = {"changes": [2, 3]}
        sample = {"steps": [{"id": "desk"}, {"id": "reply"}], "number": "00",
                  "pages": [cover, page, changes]}
        book.layout.validate(sample)
        for pages in ([cover, page], [cover, page, {"changes": [1, 3]}],
                      [cover, page, {"plate": "desk"}, changes],
                      [cover, {"plate": "reply"}, changes], [cover, page, changes, changes]):
            with self.assertRaises(ValueError):
                book.layout.validate({**sample, "pages": pages})
        for item in ({"number": "../01"}, {"sample": [1, 1]}, {"sample": [0]},
                     {"sample": [True]}, {"sample": ["1"]}):
            with self.assertRaises(ValueError):
                book.layout.validate({**sample, **item})
        with self.assertRaises(ValueError):
            book.layout.artwork(Path.cwd(), "../note.png")

    def test_do_not_print_credentials_or_plans(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            book.initialize(root, self.version, "02")
            source = root / "source.json"
            data = json.loads(source.read_text("utf8"))
            for lang in book.LANGS:
                data[lang] = data["steps"][0][lang] = ["Title", "A caption"]
                (root / lang / "opening.png").write_bytes(b"\x89PNG\r\n\x1a\n")
            for text in ("reader@example.invalid", "sk-" + "0" * 24, "下一版计划", "file:///local"):
                data["zh-CN"] = ["标题", text]
                source.write_text(json.dumps(data), "utf8")
                with self.assertRaisesRegex(ValueError, "private data"):
                    book.sources(root, self.version, self.entry)

    def test_bundle_contains_only_receipted_pdfs_and_no_private_files(self):
        import zipfile
        issues = [book.issue(tag, backfill=True) for tag in ("v0.3.0", "v0.2.1")]
        # CI puts TEMP inside the checkout. Model a separate checkout and publication
        # directory in the fixture so the real path guard still runs during packing.
        with (
            tempfile.TemporaryDirectory() as temp,
            patch.dict(sys.modules, pymupdf=object()),
            patch.object(book.notes, "ROOT", Path(temp).resolve() / "checkout"),
            patch.dict(os.environ, LAEVATEINN_PUBLICATIONS=str(Path(temp) / "publications")),
        ):
            receipts, expected = {}, {}
            for version, entry in issues:
                number = "01" if version == "0.3.0" else "00"
                root = book.directory(version)
                book.initialize(root, version, number)
                path = root / "source.json"
                draft = json.loads(path.read_text("utf8"))
                for lang in book.LANGS:
                    draft[lang] = draft["steps"][0][lang] = ["Title", "Caption"]
                    (root / lang / "opening.png").write_bytes(b"\x89PNG\r\n\x1a\n")
                path.write_text(json.dumps(draft), "utf8")
                _, stamp = book.sources(root, version, entry)
                out = root / stamp
                out.mkdir()
                (out / "source.txt").write_text("private", "utf8")
                hashes = {}
                for lang in book.LANGS:
                    content = (lang + version).encode()
                    (out / (lang + ".pdf")).write_bytes(content)
                    expected[f"Notes-from-the-Study-{number}-{lang}.pdf"] = content
                    hashes[lang] = book.digest(content)
                receipts[book.receipt_path(version)] = json.dumps(dict(
                    version=version, source=stamp, plates=1, pdf=hashes, changelog=book.notes.digest(entry)))
            with patch.object(book.notes, "read", side_effect=lambda path, _: receipts[path]):
                book.pack(issues)
                archives = list((book.directory(issues[0][0]) / "delivery").iterdir())
                self.assertEqual(len(archives), 1)
                with zipfile.ZipFile(archives[0]) as bundle:
                    self.assertEqual({name: bundle.read(name) for name in bundle.namelist()}, expected)
                with self.assertRaisesRegex(ValueError, "Duplicate"):
                    book.pack(issues + issues)
                (out / "en.pdf").write_bytes(b"a different copy")
                with self.assertRaisesRegex(ValueError, "changed"):
                    book.pack(issues)


if __name__ == "__main__":
    unittest.main()
