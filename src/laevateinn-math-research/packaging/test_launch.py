"""Offline Windows launcher tests.

Set TEMP, TMP and TMPDIR to a dedicated directory such as Z:/cyan_potion/tmp/laevateinn-package.
For the real-window test, use Temurin 25 JAVA_HOME and set LAEVATEINN_TRAY_SMOKE_ZIP to
a trusted Windows ZIP with its adjacent .sha256 or ARCHIVES.sha256, then run python.exe test_launch.py -v.
The default run only checks arguments with an offline recorder.
"""
import base64
import ctypes as ct
from ctypes import wintypes as wt
import hashlib
import os
from pathlib import Path
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import unittest
from unittest.mock import patch
import uuid
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import package


def temporary_base():
    base = Path(tempfile.gettempdir()).resolve()
    if not package.project_directory(base):
        raise ValueError("Set TEMP, TMP and TMPDIR to a project directory first.")
    return base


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
        tmp = tempfile.TemporaryDirectory(prefix="launch test ", dir=temporary_base())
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

    def test_cmd_reopens_headless_with_encoded_paths_in_a_chinese_installation(self):
        def encoded(path):
            return base64.b64encode(str(path).encode("utf-8")).decode("ascii")

        game = self.stage("中文 研究室 Læ")
        launcher = game / "Laevateinn.cmd"
        shutil.copyfile(Path(__file__).with_name(launcher.name), launcher)
        self.env["LAEVATEINN_START"] = str(launcher)
        profile = encoded(self.root / "合成 档案")
        for session in ("首开 会话.json", "重开 会话.json"):
            self.output.unlink(missing_ok=True)
            args = ["--headless", "--profile-base64", profile, "--session-base64", encoded(self.root / session)]
            self.invoke(f'"{os.environ["ComSpec"]}" /d /v:off /s /c ""%LAEVATEINN_START%" {" ".join(args)}"', 37)
            cwd, _, *actual = self.output.read_text("utf-8").splitlines()
            self.assertEqual([f"-Djava.io.tmpdir={self.root}", "@app/classpath.args",
                              "--home-base64", encoded(game), *args], actual)
            if Path(cwd) != game:
                self.assertEqual(self.root, Path(cwd).parent)
                self.assertFalse(Path(cwd).exists())


# This probe only presses the game's own registered AWT menu item. The private desktop
# has no Explorer notification area, so icon placement and shell clicks remain manual.
TRAY_PROBE = """
package com.xenoamess.cyan_potion.laevateinn.window;
import java.awt.EventQueue;
import java.awt.SystemTray;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import javax.imageio.ImageIO;
import javax.swing.ImageIcon;
public class TrayProbe {
    private static int[] pixels(java.awt.Image image, int w, int h) {
        var loaded = new ImageIcon(image);
        if (loaded.getIconWidth() != w || loaded.getIconHeight() != h)
            throw new AssertionError("Unexpected tray icon dimensions");
        var frame = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        var g = frame.createGraphics();
        try { loaded.paintIcon(null, g, 0, 0); }
        finally { g.dispose(); }
        return frame.getRGB(0, 0, w, h, null, 0, w);
    }

    public static void premain(String folder) {
        Thread.ofPlatform().daemon().start(() -> {
            try {
                Path root = Path.of(folder);
                var source = ImageIO.read(Path.of("resources/www/icon/laevateinn.png").toFile());
                for (String action : new String[]{"open", "quit"}) {
                    while (!Files.exists(root.resolve(action))) Thread.sleep(100);
                    EventQueue.invokeAndWait(() -> select(source, action.equals("open")));
                }
            } catch (Exception e) { throw new AssertionError(e); }
        });
    }

    private static void select(BufferedImage source, boolean open) {
        for (var icon : SystemTray.getSystemTray().getTrayIcons()) {
            for (var listener : icon.getMouseListeners()) {
                if (listener instanceof TrayPopup popup) {
                    var size = SystemTray.getSystemTray().getTrayIconSize();
                    int w = size.width, h = size.height;
                    var expected = source.getScaledInstance(w, h, java.awt.Image.SCALE_AREA_AVERAGING);
                    if (!java.util.Arrays.equals(pixels(expected, w, h), pixels(icon.getImage(), w, h)))
                        throw new AssertionError("Tray image differs from the window icon");
                    System.out.println("Verified hairpin tray " + w + "x" + h);
                    var button = popup.item(open ? 0 : 1);
                    String label = open ? "Open Research Room" : "Save and Exit";
                    if (!(open ? "打开研究室" : "保存并退出").equals(button.getText()) && !label.equals(button.getText()))
                        throw new AssertionError("Unexpected tray action");
                    button.doClick();
                    System.out.println("Pressed " + label);
                    return;
                }
            }
        }
        throw new AssertionError("Missing game tray menu");
    }
}
"""


def checked(value):
    if not value:
        raise ct.WinError(ct.get_last_error())
    return value


class PrivateDesktop:
    """Launch only our test children on an unswitched desktop. No global input or PID-based cleanup."""
    class Startup(ct.Structure):
        _fields_ = [("size", wt.DWORD), ("reserved", wt.LPWSTR), ("desktop", wt.LPWSTR),
                    ("title", wt.LPWSTR), ("position_size_and_flags", wt.DWORD * 8),
                    ("show", wt.WORD), ("padding", wt.WORD), ("extra", wt.LPVOID),
                    ("streams", wt.HANDLE * 3)]

    class Process(ct.Structure):
        _fields_ = [("process", wt.HANDLE), ("thread", wt.HANDLE), ("pid", wt.DWORD), ("tid", wt.DWORD)]

    class JobLimits(ct.Structure):
        # JOBOBJECT_EXTENDED_LIMIT_INFORMATION. Only LimitFlags is nonzero.
        _fields_ = [("times", ct.c_int64 * 2), ("flags", wt.DWORD),
                    ("working_set", ct.c_size_t * 2), ("count", wt.DWORD), ("affinity", ct.c_size_t),
                    ("priority", wt.DWORD), ("scheduling", wt.DWORD), ("io", ct.c_uint64 * 6),
                    ("memory", ct.c_size_t * 4)]

    class JobAccounting(ct.Structure):
        _fields_ = [("times", ct.c_int64 * 4), ("faults", wt.DWORD), ("total", wt.DWORD),
                    ("active", wt.DWORD), ("terminated", wt.DWORD)]

    def __init__(self, test, root, folder="windows-x64"):
        self.root = root
        self.game = root / folder
        self.name = "Laevateinn-" + uuid.uuid4().hex
        self.user = ct.WinDLL("user32", use_last_error=True)
        self.system = ct.WinDLL("kernel32", use_last_error=True)
        for fn in (self.user.CreateDesktopW, self.system.CreateJobObjectW, self.system.OpenProcess):
            fn.restype = wt.HANDLE
        # Do not call SwitchDesktop or SetThreadDesktop, even for a screenshot.
        self.desktop = wt.HANDLE(checked(self.user.CreateDesktopW(self.name, None, None, 0, 0x10000000, None)))
        test.addCleanup(self.user.CloseDesktop, self.desktop)
        self.job = wt.HANDLE(checked(self.system.CreateJobObjectW(None, None)))
        test.addCleanup(self.system.CloseHandle, self.job)
        limits = self.JobLimits(flags=0x2000)  # JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE if the test runner disappears.
        checked(self.system.SetInformationJobObject(self.job, 9, ct.byref(limits), ct.sizeof(limits)))
        self.launchers = []
        test.addCleanup(self.stop)

    def active(self):
        info = self.JobAccounting()
        checked(self.system.QueryInformationJobObject(self.job, 1, ct.byref(info), ct.sizeof(info), None))
        return info.active

    def stop(self):
        # The outer cmd.exe can exit before its children.
        if self.active():
            checked(self.system.TerminateJobObject(self.job, 1))
        try:
            end = time.monotonic() + 10
            while self.active():
                if time.monotonic() > end:
                    raise TimeoutError("Test launcher descendants have not stopped")
                time.sleep(0.05)
        finally:
            for proc in self.launchers:
                self.system.CloseHandle(proc)

    def launch(self, tag, option=""):
        # The launcher sees no arguments. Its real session ID and the isolated user.home select the owner.
        env = self.root / "user"
        options = [f"-Djava.io.tmpdir={self.root}", f"-Duser.home={env}", f"-Dpdfbox.fontcache={self.root}", option]
        tools = " ".join(f'"{arg}"' for arg in options if arg)
        shell = Path(os.environ["SystemRoot"]) / "System32" / "cmd.exe"
        args = ct.create_unicode_buffer(fr"cmd.exe /d /c .\Laevateinn.cmd >..\{tag}.log 2>&1")
        si = self.Startup(size=ct.sizeof(self.Startup), desktop=self.name)
        pi = self.Process()
        with patch.dict(os.environ, TEMP=str(self.root), TMP=str(self.root), TMPDIR=str(self.root),
                        USERPROFILE=str(env), HOME=str(env), CODEX_HOME=str(env / ".codex"),
                        APPDATA=str(env), LOCALAPPDATA=str(env), JAVA_TOOL_OPTIONS=tools,
                        JDK_JAVA_OPTIONS="", _JAVA_OPTIONS=""):
            # CREATE_NO_WINDOW | CREATE_SUSPENDED. Assign the launcher to our private job before it can spawn.
            checked(self.system.CreateProcessW(str(shell), args, None, None, False, 0x08000004, None,
                                                str(self.game), ct.byref(si), ct.byref(pi)))
        proc, thread = wt.HANDLE(pi.process), wt.HANDLE(pi.thread)
        try:
            checked(self.system.AssignProcessToJobObject(self.job, proc))
            if self.system.ResumeThread(thread) != 1:
                raise ct.WinError(ct.get_last_error())
        except BaseException:
            self.system.TerminateProcess(proc, 1)
            self.system.CloseHandle(proc)
            raise
        finally:
            self.system.CloseHandle(thread)
        self.launchers.append(proc)
        return proc

    def windows(self, name):
        result = []

        @ct.WINFUNCTYPE(wt.BOOL, wt.HWND, wt.LPARAM)
        def inspect(hwnd, _):
            buf = ct.create_unicode_buffer(100)
            window = wt.HWND(hwnd)
            self.user.GetClassNameW(window, buf, len(buf))
            if buf.value == name:
                pid = wt.DWORD()
                self.user.GetWindowThreadProcessId(window, ct.byref(pid))
                result.append((hwnd, pid.value))
            return True

        ct.set_last_error(0)
        if not self.user.EnumDesktopWindows(self.desktop, inspect, 0) and ct.get_last_error():
            raise ct.WinError(ct.get_last_error())
        return result

    def post(self, room, message, command=0):
        if self.windows("GLFW30") != [room]:
            raise AssertionError("Expected a single original room window")
        hwnd, pid = room
        proc = wt.HANDLE(checked(self.system.OpenProcess(0x1000, False, pid)))  # QUERY_LIMITED_INFORMATION
        try:
            ours = wt.BOOL()
            checked(self.system.IsProcessInJob(proc, self.job, ct.byref(ours)))
            if not ours.value:
                raise AssertionError("Refusing to send a message outside the test job")
            checked(self.user.PostMessageW(wt.HWND(hwnd), message, command, 0))
        finally:
            self.system.CloseHandle(proc)


@unittest.skipUnless(sys.platform == "win32" and os.environ.get("LAEVATEINN_TRAY_SMOKE_ZIP"),
                     "Opt in with LAEVATEINN_TRAY_SMOKE_ZIP pointing to a trusted Windows release")
class TraySmokeTest(unittest.TestCase):
    """Test a preverified Windows release. No accounts or MCP required."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory(prefix="tray-", dir=temporary_base())
        self.addCleanup(self.cleanup, tmp)
        self.root = Path(tmp.name)
        archive = Path(os.environ["LAEVATEINN_TRAY_SMOKE_ZIP"])
        sidecar = archive.with_suffix(".zip.sha256")
        if sidecar.is_file():
            hashes = [sidecar.read_text("ascii").split()[0]]
        else:
            rows = (archive.parent / "ARCHIVES.sha256").read_text("ascii").splitlines()
            hashes = [line.partition("  ")[0] for line in rows if line.partition("  ")[2] == archive.name]
        with archive.open("rb") as stream:
            self.assertEqual([hashlib.file_digest(stream, "sha256").hexdigest()], hashes)
        with ZipFile(archive) as package:
            folders = [name for name in ("windows", "windows-x64") if f"{name}/Laevateinn.cmd" in package.namelist()]
            self.assertEqual(1, len(folders), "Expected exactly one Windows game directory")
            self.folder = folders[0]
            for item in package.infolist():
                if item.filename.startswith(self.folder + "/") and not item.filename.startswith(self.folder + "/runtime/codex/"):
                    package.extract(item, self.root)
        self.profile = self.root / "user/.laevateinn"
        studio = self.profile / "studio"
        studio.mkdir(parents=True)
        (studio / "room.txt").write_text("触碰=关\n动态光照=关\n按时问候=关\n安静时段=关\n音乐音量=0\n静音=开\n", "utf-8")
        # The interactive startup checks the Lean catalog. Reserve a loopback port without
        # listening so the check fails locally even on machines with a working system proxy.
        offline = self.enterContext(socket.socket())
        offline.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        offline.bind(("127.0.0.1", 0))
        network = self.profile / "network"
        network.mkdir()
        route = f"v1\t{uuid.uuid4()}\t127.0.0.1:{offline.getsockname()[1]}".encode("ascii")
        (network / "proxy.tsv").write_bytes(route + b"\t" + hashlib.sha256(route).hexdigest().encode("ascii") + b"\n")
        self.desktop = PrivateDesktop(self, self.root, self.folder)

    @staticmethod
    def cleanup(tmp):
        # Windows can retain image mappings briefly after the job reports zero active processes.
        end = time.monotonic() + 10
        while True:
            try:
                return tmp.cleanup()
            except PermissionError:
                if time.monotonic() >= end:
                    raise
                time.sleep(0.1)

    def wait_until(self, check, label):
        deadline = time.monotonic() + 40
        while time.monotonic() < deadline:
            result = check()
            if result:
                return result
            time.sleep(0.1)
        logs = [p.read_bytes()[-900:] for p in self.root.glob("*.log")]
        self.fail(f"Timed out waiting for {label}: {logs}")

    def exited(self, proc):
        self.wait_until(lambda: self.desktop.system.WaitForSingleObject(proc, 0) == 0, "launcher exit")
        code = wt.DWORD()
        checked(self.desktop.system.GetExitCodeProcess(proc, ct.byref(code)))
        self.assertEqual(code.value, 0)

    def expect_room(self, shown, minimized):
        def matches():
            rooms = self.desktop.windows("GLFW30")
            if len(rooms) != 1:
                return False
            hwnd = wt.HWND(rooms[0][0])
            state = bool(self.desktop.user.IsWindowVisible(hwnd)), bool(self.desktop.user.IsIconic(hwnd))
            return rooms[0] if state == (shown, minimized) else False
        room = self.wait_until(matches, f"GLFW visible={shown} minimized={minimized}")
        self.assertEqual(room, self.room)
        print(f"GLFW pid={room[1]} hwnd={room[0]} visible={shown} minimized={minimized}", flush=True)

    def reopen(self, *tags):
        # Launch both contenders before waiting. A later request may arrive after the
        # window is already visible, so wait for the owner to consume that signal too.
        launchers = [self.desktop.launch(tag) for tag in tags]
        for launcher in launchers:
            self.exited(launcher)
        self.expect_room(True, False)
        self.wait_until(lambda: not list(self.profile.glob(".desktop-*.wake")), "last wake signal consumed")
        self.assertEqual(self.desktop.system.WaitForSingleObject(self.primary, 0), 258)  # WAIT_TIMEOUT
        self.assertEqual(self.desktop.windows("GLFW30"), [self.room])

    def open_and_exit_from_tray(self, tag):
        self.desktop.post(self.room, 0x10)
        self.expect_room(False, False)
        (self.root / "open").touch()
        self.expect_room(True, False)
        self.desktop.post(self.room, 0x10)
        self.expect_room(False, False)
        (self.root / "quit").touch()
        self.exited(self.primary)
        log = (self.root / f"{tag}.log").read_bytes()
        self.assertEqual(log.count(b"Pressed Open Research Room"), 1)
        self.assertEqual(log.count(b"Pressed Save and Exit"), 1)
        self.assertIn(b"Verified hairpin tray ", log)
        print(next(line.decode("ascii") for line in log.splitlines() if line.startswith(b"Verified hairpin tray ")))
        self.assertFalse(self.desktop.windows("GLFW30"))
        self.assertFalse(self.desktop.windows("SunAwtTrayIcon"))
        self.wait_until(lambda: not self.desktop.active(), "all game and launcher processes to exit")
        (self.root / "open").unlink()
        (self.root / "quit").unlink()

    def test_default_launch_reopens_then_tray_exits(self):
        java = Path(os.environ["JAVA_HOME"]) / "bin"
        (self.root / "TrayProbe.java").write_text(TRAY_PROBE, "utf-8")
        (self.root / "manifest.txt").write_text(
            "Premain-Class: com.xenoamess.cyan_potion.laevateinn.window.TrayProbe\n", "ascii")
        for name, args in [
            ("javac", ["-proc:none", "-encoding", "UTF-8", "-cp", f"{self.folder}/app/laevateinn.jar",
                       "-d", "probe", "TrayProbe.java"]),
            ("jar", ["--create", "--file", "probe.jar", "--manifest", "manifest.txt", "-C", "probe", "."]),
        ]:
            subprocess.run([java / (name + ".exe"), *args], cwd=self.root, check=True, timeout=45,
                           creationflags=subprocess.CREATE_NO_WINDOW)
        probe = f"-javaagent:{self.root}/probe.jar={self.root}"
        self.primary = self.desktop.launch("first", probe)
        self.room, = self.wait_until(lambda: self.desktop.windows("GLFW30"), "room window")
        self.expect_room(True, False)
        lock, = self.profile.glob(".desktop-*.lock")
        self.reopen("already-visible")
        self.desktop.post(self.room, 0x112, 0xF020)  # WM_SYSCOMMAND / SC_MINIMIZE
        self.expect_room(True, True)
        self.assertFalse(self.desktop.windows("SunAwtTrayIcon"))
        self.reopen("after-minimize")
        self.desktop.post(self.room, 0x10)  # WM_CLOSE
        self.expect_room(False, False)
        self.assertEqual([pid for _, pid in self.desktop.windows("SunAwtTrayIcon")], [self.room[1]])
        self.reopen("after-close", "after-close-again")
        self.open_and_exit_from_tray("first")

        self.primary = self.desktop.launch("second", probe)
        self.room, = self.wait_until(lambda: self.desktop.windows("GLFW30"), "restarted interactive room")
        self.expect_room(True, False)
        self.assertEqual(list(self.profile.glob(".desktop-*.lock")), [lock])
        self.open_and_exit_from_tray("second")

        # Restart the released launcher on the same profile. Disabling AWT leaves GLFW and the engine running.
        # This part checks fallback and recovery only. Its launcher is stopped by the test job's cleanup.
        self.primary = self.desktop.launch("fallback", "-Djava.awt.headless=true")
        self.room, = self.wait_until(lambda: self.desktop.windows("GLFW30"), "restarted room")
        self.expect_room(True, False)
        self.desktop.post(self.room, 0x10)
        self.expect_room(True, True)
        self.assertFalse(self.desktop.windows("SunAwtTrayIcon"))
        self.reopen("after-trayless-close")


if __name__ == "__main__":
    unittest.main()
