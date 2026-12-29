package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class AuthorEnvironmentTest {
    private static final boolean WINDOWS = File.separatorChar == '\\';

    @Test void proxyAndScratchDirectoryBelongToThisCommandAndPaper(@TempDir Path home) throws IOException {
        Path first = Files.createDirectory(home.resolve("first paper"));
        Path second = Files.createDirectory(home.resolve("second"));
        var proxy = new NetworkProxy(home);
        proxy.save("[::1]:8317");
        var routed = AuthorEnvironment.build(first, proxy);
        proxy.save("直连");
        var direct = AuthorEnvironment.build(second, proxy);
        for (String name : List.of("http_proxy", "https_proxy")) {
            assertEquals("http://[::1]:8317", routed.get(name));
            assertFalse(direct.containsKey(name));
        }
        for (String name : List.of("TEMP", "TMP", "TMPDIR")) {
            assertEquals(first.resolve(".author-tmp"), Path.of(routed.get(name)));
            assertEquals(second.resolve(".author-tmp"), Path.of(direct.get(name)));
            assertTrue(Files.isDirectory(Path.of(direct.get(name))));
        }
        assertEquals(AuthorEnvironment.build(first, proxy).get("TEMP"), routed.get("TEMP"));
        Files.writeString(home.resolve("network/proxy.tsv"), "damaged");
        assertThrows(IOException.class, () -> AuthorEnvironment.build(first, new NetworkProxy(home)));
    }

    @Test void occupiedScratchPathIsNotReplaced(@TempDir Path root) throws IOException {
        Path file = Files.writeString(root.resolve(".author-tmp"), "keep");
        assertThrows(IOException.class, () -> AuthorEnvironment.build(root, null));
        assertEquals("keep", Files.readString(file));
    }

    @Test @EnabledOnOs(OS.LINUX)
    void scratchCannotPointIntoAnotherPaper(@TempDir Path home) throws IOException {
        var first = Files.createDirectory(home.resolve("first"));
        var other = Files.createDirectory(home.resolve("other"));
        Files.createSymbolicLink(first.resolve(".author-tmp"), other);
        assertThrows(IOException.class, () -> AuthorEnvironment.build(first, null));
    }

    // Probe a fresh JVM so the parent really has launcher variables, without relying on any user's settings.
    @Test void commandSearchKeepsUserToolsButDoesNotForwardTheLauncher(@TempDir Path root) throws Exception {
        probe(Files.createDirectory(root.resolve("upper")), "PATH");
        if (WINDOWS) probe(Files.createDirectory(root.resolve("mixed")), "Path");
        probe(Files.createDirectory(root.resolve("unset")), null);
    }

    private void probe(Path root, String pathKey) throws Exception {
        var executable = Path.of(System.getProperty("java.home"), "bin", WINDOWS ? "java.exe" : "java");
        // The standalone JUnit launcher can load both the test and game outside java.class.path.
        var cp = new LinkedHashSet<String>();
        for (var type : List.of(getClass(), AuthorEnvironment.class, NetworkProxy.class))
            cp.add(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        cp.add(System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")));
        var builder = new ProcessBuilder(executable.toString(), "-Djava.io.tmpdir=" + root, "-Duser.home=" + root,
                "--enable-native-access=ALL-UNNAMED", "-cp", String.join(File.pathSeparator, cp), getClass().getName(), root.toString(),
                pathKey == null ? "unset" : pathKey);
        var host = builder.environment();
        host.clear();
        if (WINDOWS) {
            // ProcessBuilder's map preserves the launcher's key spelling. Windows lookups ignore case.
            String system = System.getenv("SystemRoot");
            if (system == null || system.isBlank()) system = System.getenv("windir");
            assertTrue(system != null && !system.isBlank(), "Windows system directory is unavailable");
            host.put("SYSTEMROOT", system);
        }
        for (String name : List.of("HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "XDG_CONFIG_HOME",
                "TEMP", "TMP", "TMPDIR")) host.put(name, root.toString());
        if (pathKey != null) host.put(pathKey, tool(root.resolve("host tools"), "host").toString());
        for (String name : List.of("CODEX_HOME", "ACCESS_TOKEN", "OPENAI_API_KEY", "GIT_ASKPASS",
                "SSH_AUTH_SOCK", "PYTHONPATH", "HTTP_PROXY", "https_proxy", "NO_PROXY", "ALL_PROXY",
                "LEAN_SYSROOT", "UNRELATED_VALUE")) host.put(name, "synthetic-private");
        var process = builder.redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue(), () -> process.inputReader().lines().reduce("", (a, b) -> a + b));
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
        }
    }

    private static Path tool(Path bin, String label) throws IOException {
        Files.createDirectories(bin);
        Path command = Files.writeString(bin.resolve(WINDOWS ? "check_tool.cmd" : "check_tool"),
                WINDOWS ? "@echo " + label + "\r\n" : "#!/bin/sh\necho " + label + "\n");
        if (!WINDOWS) assertTrue(command.toFile().setExecutable(true, true));
        return bin;
    }

    private static void run(Path root, Map<String, String> env, String expected) throws Exception {
        var command = WINDOWS ? List.of(env.get("COMSPEC"), "/d", "/c", "check_tool")
                : List.of("/bin/sh", "-c", "check_tool");
        var builder = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true);
        builder.environment().clear();
        builder.environment().putAll(env);
        var child = builder.start();
        try {
            assertTrue(child.waitFor(10, TimeUnit.SECONDS));
            assertEquals(expected, child.inputReader().readLine());
            assertEquals(0, child.exitValue());
        } finally {
            if (child.isAlive()) child.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
        }
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        var proxy = new NetworkProxy(root);
        proxy.save("直连");
        tool(root.resolve("tools/bin"), "unselected");
        var env = AuthorEnvironment.build(root, proxy);
        assertEquals(root.toString(), env.get("HOME"));
        assertEquals(root.toString(), env.get(WINDOWS ? "APPDATA" : "XDG_CONFIG_HOME"));
        boolean hasPath = !args[1].equals("unset");
        if (hasPath) {
            assertEquals(root.resolve("host tools").toString(), env.get("PATH"));
        } else {
            assertNull(System.getenv("PATH"));
            String system = env.get("SystemRoot");
            assertEquals(WINDOWS ? system + "\\System32;" + system + ";" + system + "\\System32\\WindowsPowerShell\\v1.0"
                    : "/usr/local/bin:/usr/bin:/bin", env.get("PATH"));
        }
        assertFalse(env.containsValue("synthetic-private"));
        var keys = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (String key : env.keySet()) assertTrue(!key.contains("=") && keys.add(key));
        if (WINDOWS) {
            assertEquals(System.getenv("SystemRoot"), env.get("SystemRoot"));
            assertTrue(env.get("PATHEXT").contains(".CMD"));
        }
        if (hasPath) run(root, env, "host");
        var bin = tool(root.resolve("verified bin"), "selected");
        var preferred = AuthorEnvironment.build(root, proxy, bin);
        assertEquals(bin + File.pathSeparator + env.get("PATH"), preferred.get("PATH"));
        run(root, preferred, "selected");
    }
}
