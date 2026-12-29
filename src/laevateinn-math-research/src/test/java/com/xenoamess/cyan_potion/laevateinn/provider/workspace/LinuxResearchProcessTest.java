package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class LinuxResearchProcessTest {
    @Test void commandIsAnArgumentInsideMandatoryNamespacesWithExactlyOneWritableBind(@TempDir Path parent)
            throws IOException {
        String command = "printf '%s' '--bind / /work'; echo \"$HOME\"\nexit 7";
        String work;
        List<String> args;
        try (var copy = LinuxResearchProcess.create(Files.createDirectory(parent.resolve("private copy")))) {
            work = copy.workspace().toString();
            args = copy.arguments(command);
        }
        assertEquals("/usr/bin/bwrap", args.getFirst());
        assertTrue(args.containsAll(List.of("--unshare-user", "--disable-userns", "--unshare-net",
                "--unshare-pid", "--unshare-ipc", "--unshare-uts", "--clearenv", "--die-with-parent",
                "--new-session", "--remount-ro")));
        assertFalse(args.contains("--share-net"));
        assertFalse(args.contains("--unshare-user-try"));
        assertEquals(1, Collections.frequency(args, command));
        assertEquals(command, args.getLast());
        int supervisor = args.indexOf("--");
        assertEquals("/usr/bin/prlimit", args.get(supervisor + 1));
        assertTrue(args.subList(supervisor, args.size()).containsAll(List.of("--core=0", "--nproc=256",
                "--nofile=1024", "--fsize=268435456")));
        int shell = args.indexOf("/bin/sh");
        assertTrue(shell > supervisor);
        assertTrue(args.get(shell + 2).contains("LD_LIBRARY_PATH=/work/tools/lib"));
        assertTrue(args.get(shell + 2).contains("\"$1\""));
        var mounts = new ArrayList<List<String>>();
        var environment = new ArrayList<List<String>>();
        for (int i = 1; i < supervisor; i++) {
            String arg = args.get(i);
            if (arg.startsWith("--") && arg.contains("bind")) mounts.add(args.subList(i, i + 3));
            if (arg.equals("--setenv")) environment.add(args.subList(i + 1, i + 3));
        }
        assertEquals(List.of(List.of("--ro-bind", "/usr/bin", "/usr/bin"),
                List.of("--ro-bind", "/usr/lib", "/usr/lib"), List.of("--ro-bind-try", "/usr/lib64", "/usr/lib64"),
                List.of("--ro-bind", "/lib", "/lib"), List.of("--ro-bind-try", "/lib64", "/lib64"),
                List.of("--bind", work, "/work")), mounts);
        assertEquals(List.of(List.of("HOME", "/tmp/home"), List.of("TMPDIR", "/tmp"),
                List.of("PATH", "/work/tools/bin:/usr/bin:/bin"), List.of("LANG", "C.UTF-8"),
                List.of("LEAN_NUM_THREADS", "2")), environment);
        assertEquals("/tmp", args.get(args.indexOf("--tmpfs") + 1));
        assertEquals("/work", args.get(args.indexOf("--chdir") + 1));
    }

    @Test void networkAccessChangesOnlyNetworkNamespaceResolverTrustAndProxy(@TempDir Path parent)
            throws IOException {
        var proxy = new NetworkProxy(parent);
        proxy.save("直连");
        String command = "printf '%s' '--unshare-net'";
        try (var offline = LinuxResearchProcess.create(parent);
             var direct = LinuxResearchProcess.create(parent, proxy)) {
            proxy.save("[::1]:8888");
            try (var routed = LinuxResearchProcess.create(parent, proxy)) {
                proxy.save("直连");
                var expected = new ArrayList<>(offline.arguments(command));
                assertTrue(expected.remove("--unshare-net"));
                int offset = expected.indexOf("--clearenv") + 1;
                for (String file : List.of("/etc/resolv.conf", "/etc/hosts", "/etc/ssl/certs/ca-certificates.crt",
                        "/etc/ssl/cert.pem", "/etc/pki/tls/certs/ca-bundle.crt", "/etc/pki/tls/cert.pem")) {
                    expected.addAll(offset, List.of("--ro-bind-try", file, file));
                    offset += 3;
                }
                expected.set(expected.indexOf("--bind") + 1, direct.workspace().toString());
                assertEquals(expected, direct.arguments(command));
                expected.set(expected.indexOf("--bind") + 1, routed.workspace().toString());
                expected.addAll(offset, List.of("--setenv", "http_proxy", "http://[::1]:8888",
                        "--setenv", "https_proxy", "http://[::1]:8888"));
                assertEquals(expected, routed.arguments(command));
            }
        }
    }

    @Test void brokenProxyPreventsCreationOfNetworkedCopy(@TempDir Path parent) throws IOException {
        Files.writeString(Files.createDirectory(parent.resolve("network")).resolve("proxy.tsv"), "broken");
        var proxy = new NetworkProxy(parent);
        assertTrue(proxy.damaged());
        assertThrows(IOException.class, () -> LinuxResearchProcess.create(parent, proxy));
        try (var children = Files.list(parent)) {
            assertEquals(List.of(parent.resolve("network")), children.toList());
        }
    }

    @Test void captureDrainsRemainderAndNeverReturnsHostSetupDiagnostics() throws IOException {
        String secret = "setup failed in /host/private";
        var rejected = capture(secret, 4096);
        assertFalse(rejected.ready);
        assertTrue(rejected.output().isEmpty());
        var exact = capture("\001研究", 6);
        assertTrue(exact.ready);
        assertFalse(exact.truncated);
        assertEquals("研究", exact.output());
        var longOutput = capture("\001研究" + "x".repeat(100000), 4);
        assertTrue(longOutput.truncated);
        assertTrue(longOutput.output().startsWith("研"));
        assertTrue(longOutput.output().getBytes(UTF_8).length <= 4);
        var none = capture("\001x", 0);
        assertTrue(none.truncated);
        assertEquals("", none.output());
        assertFalse(new LinuxResearchProcess.Result(1, secret, false, false).toString().contains(secret));
    }

    private static LinuxResearchProcess.Capture capture(String text, int limit) throws IOException {
        var input = new ByteArrayInputStream(text.getBytes(UTF_8));
        var capture = new LinuxResearchProcess.Capture();
        capture.read(input, limit);
        assertEquals(0, input.available());
        return capture;
    }

    @Test void onlyOwnedCopiesAreRemovedAndRepeatCloseIsSafe(@TempDir Path parent) throws IOException {
        Path sibling = Files.writeString(parent.resolve("keep"), "keep");
        try (var one = LinuxResearchProcess.create(parent); var two = LinuxResearchProcess.create(parent)) {
            assertNotEquals(one.workspace(), two.workspace());
            assertEquals(parent, one.workspace().getParent());
            assertFalse(Files.isSymbolicLink(one.workspace()));
            Path nested = Files.createDirectories(one.workspace().resolve("tools/bin"));
            Files.writeString(nested.resolve("probe"), "copy");
            one.close();
            assertFalse(Files.exists(one.workspace()));
            assertThrows(IOException.class, () -> one.run("true", 500, 16));
            Files.createDirectory(one.workspace());
            one.close();
            assertTrue(Files.isDirectory(one.workspace()));
            assertTrue(Files.isDirectory(two.workspace()));
            assertEquals("keep", Files.readString(sibling));
        }
    }

    @Test void replacementAtSamePathIsNeverRemoved(@TempDir Path parent) throws IOException {
        var copy = LinuxResearchProcess.create(parent);
        Path saved = Files.move(copy.workspace(), parent.resolve("saved"));
        Files.createDirectory(copy.workspace());
        Path other = Files.writeString(copy.workspace().resolve("keep"), "other");
        assertThrows(IOException.class, () -> copy.run("true", 500, 16));
        assertThrows(IOException.class, copy::close);
        assertEquals("other", Files.readString(other));
        Files.delete(other);
        Files.delete(copy.workspace());
        Files.move(saved, copy.workspace());
        copy.close();
    }

    @Test void rejectsInvalidInputsAndAlreadyCancelledCommands(@TempDir Path parent) throws IOException {
        assertThrows(IOException.class, () -> LinuxResearchProcess.create(parent.resolve("sub/..")));
        try (var copy = LinuxResearchProcess.create(parent)) {
            for (String invalid : List.of("", " ", "echo\0invalid")) {
                assertThrows(IOException.class, () -> copy.run(invalid, 100, 1));
            }
            assertThrows(IOException.class, () -> copy.run("true", 0, 1));
            assertThrows(IOException.class, () -> copy.run("true", 100, -1));
            Thread.currentThread().interrupt();
            try { assertThrows(InterruptedException.class, () -> copy.run("true", 100, 1)); }
            finally { Thread.interrupted(); }
        }
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void windowsDoesNotStartAnyFallback(@TempDir Path parent) throws IOException {
        try (var copy = LinuxResearchProcess.create(parent)) {
            IOException failure = assertThrows(IOException.class, () -> copy.run("echo private-command", 1000, 256));
            assertTrue(failure.getMessage().contains("Linux bubblewrap"));
            assertFalse(failure.getMessage().contains("private-command"));
        }
    }

    @Test @EnabledOnOs(OS.LINUX)
    void noLinksAreFollowedEvenWhenTheCopyHasLockedDirectories(@TempDir Path parent) throws IOException {
        Path outside = Files.createDirectory(parent.resolve("outside"));
        Path keep = Files.writeString(outside.resolve("keep"), "safe");
        Path alias = Files.createSymbolicLink(parent.resolve("alias"), outside);
        assertThrows(IOException.class, () -> LinuxResearchProcess.create(alias));
        try (var copy = LinuxResearchProcess.create(parent)) {
            Path nested = Files.createDirectory(copy.workspace().resolve("locked"));
            Files.createSymbolicLink(nested.resolve("link"), outside);
            Files.setPosixFilePermissions(nested, java.util.Set.of());
        }
        assertEquals("safe", Files.readString(keep));
    }

    @Test @EnabledOnOs(OS.LINUX)
    @EnabledIfSystemProperty(named = "laevateinn.test.linuxResearch", matches = "true")
    void bubblewrapPersistsOnlyTheWorkingCopyAndBoundsExecution(@TempDir Path parent) throws Exception {
        Path secret = Files.writeString(parent.resolve("outside"), "private");
        try (var copy = LinuxResearchProcess.create(parent)) {
            Files.createSymbolicLink(copy.workspace().resolve("outside"), secret);
            var result = copy.run("""
                    set -eu
                    test "$PWD" = /work
                    test "$HOME" = /tmp/home
                    test "$LD_LIBRARY_PATH" = /work/tools/lib
                    test ! -e outside
                    test ! -e /etc/passwd
                    test ! -e /run/user
                    test ! -e /sys
                    test ! -e /work/.git
                    test -z "$(env | grep -iE '(proxy|token|credential|secret|api_key)=' || :)"
                    mkdir -p tools/bin
                    printf '#!/bin/sh\\nprintf isolated' > tools/bin/my-tool
                    chmod +x tools/bin/my-tool
                    touch /tmp/session
                    printf first > note
                    printf hello >&2
                    exit 7
                    """, 5000, 300);
            assertEquals(new LinuxResearchProcess.Result(7, "hello", false, false), result);
            var namespaces = copy.run("readlink /proc/self/ns/user /proc/self/ns/net /proc/self/ns/pid", 5000, 512);
            assertEquals(0, namespaces.exitCode());
            var inside = namespaces.output().lines().toList();
            var names = List.of("user", "net", "pid");
            assertEquals(names.size(), inside.size());
            for (int i = 0; i < names.size(); i++) {
                Path host = Files.readSymbolicLink(Path.of("/proc/self/ns", names.get(i)));
                assertNotEquals(host.toString(), inside.get(i));
            }
            assertEquals(new LinuxResearchProcess.Result(0, "firstisolated", false, false),
                    copy.run("test ! -e /tmp/session && cat note && my-tool", 5000, 300));
            assertEquals(new LinuxResearchProcess.Result(0, "aaaa", false, true),
                    copy.run("yes a | tr -d '\\n' | head -c 200000", 5000, 4));
            assertEquals(new LinuxResearchProcess.Result(124, "", false, false), copy.run("exit 124", 5000, 0));
            var timeout = copy.run("sleep 10", 200, 20);
            assertTrue(timeout.timedOut());
            assertEquals(-1, timeout.exitCode());
        }
        assertEquals("private", Files.readString(secret));
    }

    @Test @EnabledOnOs(OS.LINUX)
    @EnabledIfSystemProperty(named = "laevateinn.test.linuxResearch", matches = "true")
    void closeAndInterruptionCancelActiveCommands(@TempDir Path parent) throws Exception {
        for (boolean close : List.of(true, false)) {
            try (var copy = LinuxResearchProcess.create(parent)) {
                var task = new FutureTask<>(() -> copy.run("touch ready; sleep 30", 35000, 64));
                Thread runner = Thread.startVirtualThread(task);
                long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (!Files.exists(copy.workspace().resolve("ready")) && !task.isDone() && System.nanoTime() < end)
                    Thread.sleep(10);
                assertTrue(Files.exists(copy.workspace().resolve("ready")));
                if (close) copy.close();
                else runner.interrupt();
                var failure = assertThrows(ExecutionException.class, () -> task.get(4, TimeUnit.SECONDS));
                assertTrue(close ? failure.getCause() instanceof IOException
                        : failure.getCause() instanceof InterruptedException);
                if (close) assertFalse(Files.exists(copy.workspace()));
                else assertEquals(0, copy.run("true", 5000, 64).exitCode());
            }
        }
    }
}
