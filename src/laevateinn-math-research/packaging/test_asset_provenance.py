"""Check the local asset index without a build, Git history or network."""
import hashlib
from pathlib import Path
import re
import unittest


GAME = Path(__file__).resolve().parents[1]
ROOT = GAME.parents[1]
DOC = GAME / "docs/asset-provenance.md"
RESOURCES = GAME / "src/main/resources"
ICON = "resources/www/icon/icon.png"
ROW = re.compile(
    r"\| `([^`]+)` \| \[[^\]]+\]\(([^)]+)\) \| `[0-9a-f]{9,40}` \| `([0-9a-f]{64})` \|"
)


class AssetProvenanceTest(unittest.TestCase):
    def test_assets_match_documented_digests(self):
        assets = {path.relative_to(RESOURCES).as_posix(): path
                  for path in RESOURCES.rglob("*") if path.suffix.lower() in {".png", ".wav"}}
        assets[ICON] = ROOT / ICON
        listed = []
        for line in DOC.read_text(encoding="utf-8").splitlines():
            if not line.startswith("| `"):
                continue
            match = ROW.fullmatch(line)
            self.assertIsNotNone(match, line)
            name, source, digest = match.groups()
            listed.append(name)
            with self.subTest(asset=name):
                self.assertIn(name, assets)
                self.assertEqual(digest, hashlib.sha256(assets[name].read_bytes()).hexdigest())
                file, _, heading = source.partition("#")
                self.assertRegex(file, r"^[\w.-]+(?:/[\w.-]+)*$")
                record = (DOC.parent / file).resolve()
                self.assertIn(ROOT, record.parents)
                self.assertTrue(record.is_file(), source)
                if heading:
                    self.assertIn(f"## {heading}", record.read_text(encoding="utf-8").splitlines())
        self.assertCountEqual(listed, assets.keys())


if __name__ == "__main__":
    unittest.main()
