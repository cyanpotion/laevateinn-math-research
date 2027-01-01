"""The public version is independent of the Cyan Potion module version."""
from pathlib import Path
import re
import unittest
from xml.etree import ElementTree


class ReleaseVersionTest(unittest.TestCase):
    def test_desktop_and_bundled_guide_match_the_release(self):
        packaging = Path(__file__).resolve().parent
        root = packaging.parents[2]
        version = ElementTree.parse(root / "pom.xml").findtext("{*}version")
        self.assertRegex(version, r"^\d+\.\d+\.\d+$")
        settings = (root / "settings/LaevateinnSettings.x8l").read_text("utf-8")
        guide = (packaging / "README-runtime.txt").read_text("utf-8")
        self.assertEqual([version], re.findall(r"(?m)^\s*gameVersion=(\S+)", settings))
        self.assertEqual([version], re.findall(r"(?m)^版本 (\S+)", guide))
