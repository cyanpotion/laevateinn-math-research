"""Check the local asset index without a build, Git history or network."""
import hashlib
from pathlib import Path
import re
import struct
import unittest


GAME = Path(__file__).resolve().parents[1]
ROOT = GAME.parents[1]
DOC = GAME / "docs/asset-provenance.md"
RESOURCES = GAME / "src/main/resources"
ICON = "resources/www/icon/laevateinn.png"
SHORTCUT = "resources/www/icon/laevateinn.ico"
ROW = re.compile(
    r"\| `([^`]+)` \| \[[^\]]+\]\(([^)]+)\) \| `[0-9a-f]{9,40}` \| `([0-9a-f]{64})` \|"
)


class AssetProvenanceTest(unittest.TestCase):
    def test_desktop_icons_share_the_window_image(self):
        settings = (ROOT / "settings/LaevateinnSettings.x8l").read_text("utf-8")
        self.assertIn("iconFilePath=" + ICON, settings)
        ico = (ROOT / SHORTCUT).read_bytes()
        sizes = (16, 20, 24, 32, 40, 48, 64, 128, 256)
        self.assertEqual((0, 1, len(sizes)), struct.unpack_from("<HHH", ico))
        offset = 6 + 16 * len(sizes)
        for i, size in enumerate(sizes):
            w, h, colors, reserved, planes, depth, length, start = struct.unpack_from("<BBBBHHII", ico, 6 + i*16)
            self.assertEqual((size, size, 0, 0, 1, 32, offset),
                             (w or 256, h or 256, colors, reserved, planes, depth, start))
            offset += length
            frame = ico[start:offset]
            self.assertEqual(b"\x89PNG\r\n\x1a\n", frame[:8])
            self.assertEqual((size, size), struct.unpack_from(">II", frame, 16))
        self.assertEqual(len(ico), offset)
        self.assertEqual((ROOT / ICON).read_bytes(), frame)

    def test_assets_match_documented_digests(self):
        assets = {path.relative_to(RESOURCES).as_posix(): path
                  for path in RESOURCES.rglob("*") if path.suffix.lower() in {".png", ".wav", ".ogg"}}
        assets[ICON] = ROOT / ICON
        assets[SHORTCUT] = ROOT / SHORTCUT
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
