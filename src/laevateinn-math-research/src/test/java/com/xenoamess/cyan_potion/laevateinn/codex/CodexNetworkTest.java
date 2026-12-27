package com.xenoamess.cyan_potion.laevateinn.codex;

import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CodexNetworkTest {
    @TempDir Path home;

    @Test void perPlayerSettingsAreCapturedOnceAndKeptOutOfArgumentsAndDiagnostics() throws Exception {
        var executable = Files.createFile(home.resolve("codex.exe"));
        assertTrue(executable.toFile().setExecutable(true));
        var left = new NetworkProxy(Files.createDirectory(home.resolve("one")));
        var right = new NetworkProxy(Files.createDirectory(home.resolve("two")));
        var system = CodexNetwork.snapshot(right);
        left.save("http://proxy.example.invalid:8080");
        var manual = CodexNetwork.snapshot(left);
        left.save("直连");
        var direct = CodexNetwork.snapshot(left);
        right.save("[::1]:10080");
        var ipv6 = CodexNetwork.snapshot(right);
        for (var route : List.of(system, manual, direct, ipv6)) {
            var builder = CodexProcess.prepare(executable, Files.createTempDirectory(home, "run-"), "placeholder", route);
            assertTrue(builder.command().contains("features.respect_system_proxy=" + (route == system)));
            assertTrue(builder.command().contains("features.system_proxy_fallback=false"));
            var env = builder.environment();
            assertFalse(env.containsKey("HTTP_PROXY"));
            assertFalse(env.containsKey("ALL_PROXY"));
            if (route == manual) assertEquals("http://proxy.example.invalid:8080", env.get("HTTPS_PROXY"));
            else if (route == ipv6) assertEquals("http://[::1]:10080", env.get("HTTPS_PROXY"));
            else assertFalse(env.containsKey("HTTPS_PROXY"));
            if (route == direct) assertTrue(env.get("NO_PROXY").contains("*"));
            else assertEquals("localhost,localhost.,127.0.0.1,127.0.0.0/8,::1", env.get("NO_PROXY"));
            assertFalse(builder.command().toString().contains("proxy.example"));
            assertFalse(route.toString().contains("proxy.example"));
            var probe = CodexProcess.diagnosticCommand(builder, "--version");
            assertFalse(probe.environment().containsKey("HTTPS_PROXY"));
            assertFalse(probe.environment().containsKey("ACCESS_TOKEN"));
        }
    }

    @Test void unsafeAddressesAndDamagedSettingsCannotFallBackToAnotherRoute() throws Exception {
        for (String invalid : List.of("user:private@host:8080", "host:80/path", "http://host:80",
                "host:80?x", "host:80#x", "host:0", "host:65536", "host:80\n", "[fe80::1%1]:3128", "")) {
            var failure = assertThrows(IOException.class, () -> CodexNetwork.parse(invalid));
            assertNull(failure.getCause());
            assertFalse(failure.getMessage().contains("private"));
        }
        Files.writeString(Files.createDirectory(home.resolve("network")).resolve("proxy.tsv"), "damaged");
        var damaged = new NetworkProxy(home);
        assertTrue(damaged.damaged());
        var root = home.resolve("unused");
        assertThrows(IOException.class, () -> CodexAppServer.probe(home.resolve("codex.exe"), root, damaged));
        assertFalse(Files.exists(root));
    }

    @Test
    @EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
    void nativeServerAcknowledgesAllThreePoliciesWithoutSendingATurn() throws Exception {
        var executable = Path.of(System.getProperty("laevateinn.codex.executable"));
        var network = new NetworkProxy(home);
        for (String setting : List.of("系统", "直连", "127.0.0.1:10808")) {
            network.save(setting);
            var root = Files.createTempDirectory(home, "handshake-");
            assertTrue(CodexAppServer.probe(executable, root, network).contains(CodexAppServer.REQUIRED_VERSION));
        }
    }
}
