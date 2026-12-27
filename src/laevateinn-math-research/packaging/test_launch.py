"""Offline Windows launcher checks using an argument recorder in place of the JVM."""
import base64
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


PROBE = """using System;
using System.Diagnostics;
using System.IO;
using System.Linq;

class Probe {
    static int Main(string[] args) {
        if (!File.Exists("app/classpath.args")) return 1;
        var header = new[] { Environment.CurrentDirectory, Process.GetCurrentProcess().SessionId.ToString() };
        File.WriteAllLines(Environment.GetEnvironmentVariable("PROBE_OUTPUT"), header.Concat(args));
        return 37;
    }
}
"""


@unittest.skipUnless(sys.platform == "win32", "Windows packaging checks only")
class LaunchTest(unittest.TestCase):
    def setUp(self):
        self.assertEqual("F:", Path(tempfile.gettempdir()).drive.upper(), "Set TEMP and TMP to F: first.")
        tmp = tempfile.TemporaryDirectory(prefix="launch test ")
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.output = self.root / "arguments.txt"
        self.env = dict(os.environ, TEMP=tmp.name, TMP=tmp.name, TMPDIR=tmp.name, PROBE_OUTPUT=str(self.output))
        windows = Path(os.environ["SystemRoot"])
        self.powershell = windows / "System32/WindowsPowerShell/v1.0/powershell.exe"
        compiler = windows / "Microsoft.NET/Framework64/v4.0.30319/csc.exe"
        (self.root / "Probe.cs").write_text(PROBE, encoding="ascii")
        self.invoke([compiler, "/nologo", "/out:java.exe", "Probe.cs"], 0)

    def invoke(self, command, expected):
        result = subprocess.run(command, cwd=self.root, env=self.env, stdin=subprocess.DEVNULL,
                                capture_output=True, creationflags=subprocess.CREATE_NO_WINDOW, timeout=30)
        self.assertEqual(expected, result.returncode, result.stdout + result.stderr)

    def stage(self, name):
        game = self.root / name
        (game / "app").mkdir(parents=True)
        (game / "runtime/java/bin").mkdir(parents=True)
        shutil.copyfile(Path(__file__).with_name("launch.ps1"), game / "app/launch.ps1")
        shutil.copyfile(self.root / "java.exe", game / "runtime/java/bin/java.exe")
        (game / "app/classpath.args").write_text("Probe\n", encoding="ascii")
        files = ("app/launch.ps1", "app/classpath.args", "runtime/java/bin/java.exe")
        sums = "".join(f"{hashlib.sha256((game / path).read_bytes()).hexdigest()}  {path}\n" for path in files)
        (game / "SHA256SUMS").write_text(sums, encoding="ascii")
        return game

    def check_launch(self, game, *args):
        self.output.unlink(missing_ok=True)
        self.invoke([self.powershell, "-NoLogo", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
                     "-ExecutionPolicy", "RemoteSigned", "-File", game / "app/launch.ps1", *args], 37)
        cwd, session, *actual = self.output.read_text("utf-8").splitlines()
        expected = [f"-Djava.io.tmpdir={self.root}"]
        if not args:
            expected.append(f"-Dlaevateinn.desktop.session={session}")
        home = base64.b64encode(str(game).encode("utf-8")).decode("ascii")
        self.assertEqual([*expected, "@app/classpath.args", "--home-base64", home, *args], actual)
        if str(game).encode("mbcs", errors="replace").decode("mbcs") == str(game):
            self.assertEqual(game, Path(cwd))
        else:
            self.assertEqual(self.root, Path(cwd).parent)
            self.assertTrue(Path(cwd).name.startswith("laevateinn-"))
            self.assertFalse(Path(cwd).exists())

    def test_default_launch_passes_its_windows_session_before_classpath(self):
        for name in ("Windows release", "Windows 研究室 Læ"):
            with self.subTest(name=name):
                self.check_launch(self.stage(name))

    def test_explicit_arguments_preserve_order_and_disable_desktop_session(self):
        game = self.stage("Windows 研究室 Læ")
        for args in (("--profile", "Test 档案 Læ"), ("--session", "session-42"), ("--headless",),
                     ("--custom", "two words", "--another=value")):
            with self.subTest(args=args):
                self.check_launch(game, *args)


if __name__ == "__main__":
    unittest.main()
