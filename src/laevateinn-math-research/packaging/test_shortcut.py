"""Offline Windows checks for the portable shortcut. Never start the game or use the desktop."""
import json
import os
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import package


SCRIPT = Path(__file__).with_name("Create-Shortcut.cmd")
ICON = Path("resources/www/icon/laevateinn.ico")


def icon():
    # A single 1x1, 32-bit BGRA pixel followed by the padded transparency mask.
    bitmap = struct.pack("<IiiHHIIiiII", 40, 1, 2, 1, 32, 0, 4, 0, 0, 0, 0) + bytes.fromhex("3388ccff00000000")
    return struct.pack("<HHHBBBBHHII", 0, 1, 1, 1, 1, 0, 0, 1, 32, len(bitmap), 22) + bitmap


@unittest.skipUnless(sys.platform == "win32", "Uses Windows PowerShell and WScript.Shell")
class ShortcutTest(unittest.TestCase):
    def setUp(self):
        base = Path(tempfile.gettempdir()).resolve()
        if not package.project_directory(base):
            raise ValueError("Set TEMP, TMP and TMPDIR to a project directory first.")
        folder = tempfile.TemporaryDirectory(prefix="portable-", dir=base)
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.game = self.root / "Portable [A&B] 100% !'s"
        (self.game / ICON).parent.mkdir(parents=True)
        (self.game / ICON).write_bytes(icon())
        (self.game / "Laevateinn.cmd").write_bytes(b"@echo Should not run > started.txt\r\n")
        (self.game / SCRIPT.name).write_text(SCRIPT.read_text("ascii"), encoding="ascii", newline="\r\n")
        self.env = dict(os.environ, TEMP=folder.name, TMP=folder.name, TMPDIR=folder.name)

    @property
    def link(self):
        return self.game / "Laevateinn.lnk"

    def invoke(self, command, success=True):
        env = dict(self.env, GAME_SHORTCUT=str(self.link), MAKE_LINK=str(self.game / SCRIPT.name))
        result = subprocess.run(command, cwd=self.root, env=env, stdin=subprocess.DEVNULL, capture_output=True,
                                creationflags=subprocess.CREATE_NO_WINDOW, timeout=30)
        self.assertEqual(success, result.returncode == 0, (result.stdout + result.stderr).decode("mbcs", "replace"))
        return result.stdout

    def create(self, success=True):
        expected = {item.name for item in self.game.iterdir()}
        if success:
            expected.add("Laevateinn.lnk")
        self.invoke(f'"{os.environ["ComSpec"]}" /d /v:off /s /c ""%MAKE_LINK%""', success)
        self.assertEqual({self.game}, set(self.root.iterdir()))
        self.assertEqual(expected, {item.name for item in self.game.iterdir()})

    def shell(self, command):
        exe = Path(os.environ["SystemRoot"]) / "System32/WindowsPowerShell/v1.0/powershell.exe"
        setup = ("$ErrorActionPreference='Stop'; [Console]::OutputEncoding=[Text.Encoding]::UTF8; "
                 "$folder=(New-Object -ComObject Shell.Application).NameSpace("
                 "[IO.Path]::GetDirectoryName($env:GAME_SHORTCUT)); "
                 "$link=$folder.ParseName('Laevateinn.lnk').GetLink(); ")
        return self.invoke([exe, "-NoLogo", "-NoProfile", "-NonInteractive", "-Command", setup + command])

    def check_link(self):
        data = self.shell("$icon=''; $index=$link.GetIconLocation([ref]$icon); "
                          "@{ TargetPath=$link.Path; WorkingDirectory=$link.WorkingDirectory; "
                          "Arguments=$link.Arguments; IconLocation=$icon; Index=$index } | ConvertTo-Json -Compress")
        fields = json.loads(data)
        self.assertEqual(self.game / "Laevateinn.cmd", Path(fields["TargetPath"]))
        self.assertEqual(self.game, Path(fields["WorkingDirectory"]))
        self.assertEqual("", fields["Arguments"])
        self.assertEqual(self.game / ICON, Path(fields["IconLocation"]))
        self.assertEqual(0, fields["Index"])

    def test_create_repeat_and_refresh_in_a_moved_game(self):
        self.create()
        self.check_link()
        original = self.link.read_bytes()
        self.create()
        self.assertEqual(original, self.link.read_bytes())
        destination = self.root / "中文 研究室 [移入], Læ & !"
        self.assertEqual(self.root, self.game.resolve().parent)
        self.assertEqual(self.root, destination.resolve().parent)
        self.game = self.game.rename(destination)
        self.create()
        self.check_link()

    def test_modified_shortcut_with_our_description_is_not_overwritten(self):
        self.create()
        self.shell("$link.Arguments='--custom'; $link.Save()")
        original = self.link.read_bytes()
        self.create(False)
        self.assertEqual(original, self.link.read_bytes())

    def test_unrelated_shortcut_even_with_the_same_target_is_preserved(self):
        self.link.touch()
        self.shell("$link.WorkingDirectory=[IO.Path]::GetDirectoryName($env:GAME_SHORTCUT); "
                   "$link.Path=[IO.Path]::Combine($link.WorkingDirectory,'Laevateinn.cmd'); "
                   "$link.Description='My personal shortcut'; $link.Save()")
        original = self.link.read_bytes()
        self.create(False)
        self.assertEqual(original, self.link.read_bytes())

    def test_foreign_file_or_directory_at_destination_is_preserved(self):
        self.link.write_bytes(b"not a shortcut")
        self.create(False)
        self.assertEqual(b"not a shortcut", self.link.read_bytes())
        self.link.unlink()
        self.link.mkdir()
        self.create(False)
        self.assertTrue(self.link.is_dir())

    def test_missing_inputs_do_not_create_a_broken_shortcut(self):
        for path in (self.game / ICON, self.game / "Laevateinn.cmd"):
            with self.subTest(path=path):
                saved = path.read_bytes()
                path.unlink()
                self.create(False)
                self.assertFalse(self.link.exists())
                self.assertFalse(list(self.game.glob("*.lnk")))
                path.write_bytes(saved)


if __name__ == "__main__":
    unittest.main()
