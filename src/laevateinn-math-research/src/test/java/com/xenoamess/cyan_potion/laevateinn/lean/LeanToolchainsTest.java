package com.xenoamess.cyan_potion.laevateinn.lean;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import static com.xenoamess.cyan_potion.laevateinn.lean.LeanEnvironment.Sandbox;
import static com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains.*;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;

class LeanToolchainsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ELAN = """
            {"stable":[{"name":"v4.9.0"},{"name":"v4.10.2"},{"name":"v4.10.11"},
                       {"name":"v4.11.0-rc1"},{"name":"nightly-2030-01-01"}]}
            """;
    private static final String GITHUB = """
            [{"tag_name":"v4.13.0","draft":true,"prerelease":false},
             {"tag_name":"v4.12.0","draft":false,"prerelease":true},
             {"tag_name":"v4.11.0-rc1","draft":false,"prerelease":false},
             {"tag_name":"nightly-2030-01-01","draft":false,"prerelease":false},
             {"tag_name":"v4.9.0","draft":false,"prerelease":false},
             {"tag_name":"v4.10.2","draft":false,"prerelease":false},
             {"tag_name":"v4.10.11","draft":false,"prerelease":false}]
            """;
    private static final Instant CHECKED = Instant.parse("2030-01-01T00:00:00Z");

    @TempDir Path root;

    private Catalog refreshed() throws IOException {
        return verify(JSON.readTree(ELAN), JSON.readTree(GITHUB), CHECKED);
    }

    private static final class Route extends ProxySelector {
        final List<URI> calls = new ArrayList<>();
        List<Proxy> selected;

        @Override public List<Proxy> select(URI uri) {
            calls.add(uri);
            if (selected == null) throw new IllegalStateException("private-proxy");
            return selected;
        }

        @Override public void connectFailed(URI uri, SocketAddress address, IOException error) {}
    }

    @Test
    void bothFixedReleaseEndpointsUseTheirOwnRouteAndKeepTheStableFilter() throws Exception {
        var original = ProxySelector.getDefault();
        var proxy = new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", 9801));
        var route = new Route();
        route.selected = List.of(proxy, Proxy.NO_PROXY);
        var catalog = fetchOfficial(route, (client, request) -> {
            assertEquals(HttpClient.Redirect.NEVER, client.followRedirects());
            assertEquals("GET", request.method());
            assertTrue(request.headers().firstValue("Authorization").isEmpty());
            assertEquals(route.calls.getLast(), request.uri());
            var chosen = client.proxy().orElseThrow().select(request.uri());
            if (route.calls.size() == 1) {
                assertEquals(List.of(proxy), chosen);
                route.selected = List.of(Proxy.NO_PROXY);
                return ELAN.getBytes(US_ASCII);
            }
            assertEquals(List.of(Proxy.NO_PROXY), chosen);
            return GITHUB.getBytes(US_ASCII);
        });
        assertEquals(List.of(URI.create("https://release.lean-lang.org/"),
                URI.create("https://api.github.com/repos/leanprover/lean4/releases?per_page=30")), route.calls);
        assertEquals(Optional.of("leanprover/lean4:v4.10.11"), resolve(latest(), catalog));
        assertSame(original, ProxySelector.getDefault());
    }

    @Test
    void unavailableProxyCannotLeakItsDetailsOrFallBackToDirectAccess() {
        var route = new Route();
        Sender forbidden = (client, request) -> fail("unapproved connection");
        var failure = assertThrows(IOException.class, () -> fetchOfficial(route, forbidden));
        assertNull(failure.getCause());
        assertFalse(failure.getMessage().contains("private-proxy"));
        route.selected = List.of();
        assertThrows(IOException.class, () -> fetchOfficial(route, forbidden));
        route.selected = List.of(new Proxy(Proxy.Type.SOCKS, new InetSocketAddress("127.0.0.1", 1080)), Proxy.NO_PROXY);
        assertThrows(IOException.class, () -> fetchOfficial(route, forbidden));
        route.selected = List.of(Proxy.NO_PROXY);
        assertThrows(IOException.class, () -> fetchOfficial(route, (client, request) -> {
            assertEquals("release.lean-lang.org", request.uri().getHost());
            route.selected = null;
            return ELAN.getBytes(US_ASCII);
        }));
        assertEquals("api.github.com", route.calls.getLast().getHost());
    }

    @Test @Timeout(15)
    void failedLoopbackConnectStopsTheRealMetadataClient() throws Exception {
        try (var server = new ServerSocket(0, 1, InetAddress.ofLiteral("127.0.0.1"));
             var worker = Executors.newVirtualThreadPerTaskExecutor()) {
            server.setSoTimeout(5000);
            var connect = worker.submit(() -> {
                try (var socket = server.accept()) {
                    socket.setSoTimeout(5000);
                    var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), US_ASCII));
                    String first = reader.readLine();
                    while (!reader.readLine().isEmpty()) { }
                    socket.getOutputStream().write(("HTTP/1.1 502 private-detail\r\n"
                            + "Content-Length: 0\r\nConnection: close\r\n\r\n").getBytes(US_ASCII));
                    return first;
                }
            });
            var route = new Route();
            route.selected = List.of(new Proxy(Proxy.Type.HTTP, server.getLocalSocketAddress()), Proxy.NO_PROXY);
            var failure = assertThrows(IOException.class, () -> fetchOfficial(route));
            assertEquals("CONNECT release.lean-lang.org:443 HTTP/1.1", connect.get(6, TimeUnit.SECONDS));
            assertEquals(1, route.calls.size());
            assertNull(failure.getCause());
            assertFalse(failure.getMessage().contains("private-detail"));
        }
    }

    @Test
    void officialStableIsNumericAndExcludesDraftsPrereleasesAndNightlies() throws IOException {
        Catalog catalog = refreshed();
        assertEquals(List.of("v4.10.11", "v4.10.2", "v4.9.0"), catalog.versions());
        assertEquals(Optional.of("leanprover/lean4:v4.10.11"), resolve(latest(), catalog));
        assertFalse(choose("4.9.0").prerelease());
        assertEquals(choose("v4.9.0"), choose("leanprover/lean4:4.9.0"));
    }

    @Test
    void conflictingOrIncompleteSourcesNeverSilentlyDowngrade() {
        for (String github : List.of("[]", "{}", GITHUB.replace("4.10.11", "4.10.12"),
                GITHUB.replace("\"draft\":false,", ""))) {
            assertThrows(IOException.class, () -> verify(JSON.readTree(ELAN), JSON.readTree(github), CHECKED));
        }
    }

    @Test
    void inconsistentFlagsOnTheNewestTagCannotBeIgnoredOrTriggerAnOlderPin() throws IOException {
        var elan = JSON.readTree(ELAN);
        var github = JSON.readTree(GITHUB);
        for (String invalid : List.of("\"prerelease\":true", "\"draft\":true", "\"prerelease\":\"false\"")) {
            var flagged = JSON.readTree(ELAN.replace("\"v4.10.11\"", "\"v4.10.11\"," + invalid));
            assertThrows(IOException.class, () -> verify(flagged, github, CHECKED));
        }
        var contradictory = JSON.readTree("""
                {"tag_name":"v4.10.11","draft":false,"prerelease":true}
                """);
        var entries = JSON.createArrayNode().add(contradictory);
        github.forEach(entries::add);
        assertThrows(IOException.class, () -> verify(elan, entries, CHECKED));
        entries.remove(0);
        entries.add(contradictory);
        assertThrows(IOException.class, () -> verify(elan, entries, CHECKED));
        // A conflict on an older release excludes that option, not the confirmed newest one.
        entries.remove(entries.size() - 1);
        entries.addObject().put("tag_name", "v4.9.0").put("draft", true).put("prerelease", false);
        var checked = verify(elan, entries, CHECKED);
        assertEquals(List.of("v4.10.11", "v4.10.2"), checked.versions());
        assertEquals(Optional.of("leanprover/lean4:v4.10.11"), resolve(latest(), checked));
    }

    @Test
    void offlineKeepsLastCheckForDisplayAndAcceptsExplicitChoicesOnly() throws IOException {
        Catalog cached = offline(refreshed());
        assertEquals(CHECKED, cached.checkedAt());
        assertEquals(refreshed().versions(), cached.versions());
        assertTrue(resolve(latest(), cached).isEmpty());
        assertTrue(resolve(latest(), offline()).isEmpty());
        assertEquals(Optional.of("leanprover/lean4:v4.9.0"), resolve(choose("4.9.0"), cached));
        for (String tag : List.of("v4.11.0-rc1", "nightly-2030-01-01")) {
            assertTrue(choose(tag).prerelease());
            assertEquals(Optional.of("leanprover/lean4:" + tag), resolve(choose(tag), offline()));
        }
    }

    @Test
    void loadedSettingsCannotCertifyCachedVersions() throws IOException {
        Catalog restored = JSON.readValue("""
                {"versions":["v4.9.0"],"checkedAt":null,"verified":true}
                """, Catalog.class);
        assertEquals(List.of("v4.9.0"), restored.versions());
        assertTrue(restored.latestStable().isEmpty());
    }

    @Test
    void settingsRoundTripAndUnsafeOrFloatingPinsAreRejected() throws IOException {
        Selection setting = local("v4.9.0", root);
        assertEquals(setting, JSON.readValue(JSON.writeValueAsBytes(setting), Selection.class));
        assertThrows(IllegalArgumentException.class, () -> local("stable", root));
        for (String tag : List.of("stable", "nightly", "beta", "nightly-2030-02-30", "v4.1.0\ncommand",
                "thirdparty/lean4:v4.1.0", "../bin/lean", "4.1.0; echo unsafe")) {
            assertThrows(IllegalArgumentException.class, () -> lock(root, tag));
        }
        assertFalse(Files.exists(root.resolve("lean")));
    }

    @Test
    void perPaperChoiceAndExactPinsSurviveChangedDefaultsAndStagedUpgrade() throws IOException {
        Path a = root.resolve("paper-a"), b = root.resolve("paper-b"), copy = root.resolve("upgrade-a");
        Selection global = latest();
        String old = resolveForPaper(a, global, choose("4.9.0"), refreshed()).orElseThrow();
        String other = resolveForPaper(b, global, null, refreshed()).orElseThrow();
        assertNotEquals(other, old);
        lock(a, old);
        lock(b, other);
        lock(a, "v4.9.0");
        assertEquals(old + "\n", Files.readString(a.resolve("lean/lean-toolchain")));
        assertThrows(IOException.class, () -> lock(a, other));
        lock(copy, other);
        assertEquals(Optional.of(old), resolveForPaper(a, choose("4.7.0"), global, offline()));
        assertEquals(Optional.of(other), resolveForPaper(b, choose("4.7.0"), null, offline()));
        assertEquals(Optional.of(other), readLock(copy));
    }

    @Test
    void caseOnlyLockRenamesNeverHideAnExistingPinOrCreateASecondOne() throws IOException {
        int index = 0;
        for (String spelling : List.of("Lean/lean-toolchain", "lean/LEAN-TOOLCHAIN", "Lean/Lean-Toolchain")) {
            Path paper = root.resolve("paper-" + ++index);
            Path original = paper.resolve(spelling);
            Files.createDirectories(original.getParent());
            String version = "leanprover/lean4:v4.9.0\n";
            Files.writeString(original, version);
            var failure = assertThrows(IOException.class, () -> readLock(paper));
            assertTrue(failure.getMessage().contains("大小写"));
            assertThrows(IOException.class, () -> resolveForPaper(paper, choose("4.10.0"), null, offline()));
            assertThrows(IOException.class, () -> lock(paper, "4.9.0"));
            assertEquals(version, Files.readString(original));
            try (var tree = Files.walk(paper)) {
                assertEquals(3, tree.count());
            }
        }
    }

    @Test
    void importedFloatingLockRequiresReviewAndIsNeverReplaced() throws IOException {
        Path pin = Files.createDirectories(root.resolve("lean")).resolve("lean-toolchain");
        Files.writeString(pin, "leanprover/lean4:stable\n");
        assertThrows(IOException.class, () -> resolveForPaper(root, latest(), null, refreshed()));
        assertThrows(IOException.class, () -> lock(root, "4.9.0"));
        assertEquals("leanprover/lean4:stable\n", Files.readString(pin));
    }

    private static void addBinary(Path bin, String name) throws IOException {
        Path executable = Files.createFile(bin.resolve(File.separatorChar == '\\' ? name + ".exe" : name));
        if (File.separatorChar != '\\') {
            assertTrue(executable.toFile().setExecutable(true));
        }
    }

    @Test
    void passiveInventorySeparatesLeanFromLakeMathlibAndComparator() throws IOException {
        Path tools = root.resolve("toolchains");
        Path installation = tools.resolve("leanprover--lean4---v4.9.0");
        Path bin = Files.createDirectories(installation.resolve("bin"));
        addBinary(bin, "lean");
        addBinary(Files.createDirectories(tools.resolve("leanprover--lean4---stable/bin")), "lean");
        Files.createDirectories(tools.resolve("leanprover--lean4---v4.10.0/bin"));
        Selection selected = local("v4.9.0", installation);
        assertEquals(List.of(selected), installed(root));
        lock(root, "4.9.0");
        LeanEnvironment partial = LeanEnvironment.inspect(root, selected);
        assertTrue(partial.lean().isPresent());
        assertTrue(partial.lake().isEmpty());
        assertFalse(partial.manifestPresent());
        assertTrue(partial.description().contains("Comparator 未执行"));
        addBinary(bin, "lake");
        Files.writeString(root.resolve("lean/lake-manifest.json"), "{}");
        Path mathlib = Files.createDirectories(root.resolve("lean/.lake/packages/mathlib"));
        Files.writeString(mathlib.resolve("lean-toolchain"), "leanprover/lean4:v4.8.0");
        LeanEnvironment conflicting = LeanEnvironment.inspect(root, selected);
        assertTrue(conflicting.lake().isPresent());
        assertTrue(conflicting.dependencyConflict());
        assertTrue(conflicting.description().contains("v4.8.0"));
        Files.writeString(mathlib.resolve("lean-toolchain"), "stable");
        LeanEnvironment unknownDependency = LeanEnvironment.inspect(root, selected);
        assertTrue(unknownDependency.lean().isPresent());
        assertTrue(unknownDependency.mathlibToolchain().isEmpty());
        assertThrows(IOException.class, () -> LeanEnvironment.inspect(root, choose("v4.8.0")));
        assertEquals(Optional.of("leanprover/lean4:v4.9.0"), readLock(root));
    }

    @Test
    void sandboxFilePresenceCannotProveThatComparatorRan() throws IOException {
        assertEquals(Sandbox.NATIVE_UNSUPPORTED, LeanEnvironment.sandbox("Windows 11", root.toString(), null));
        assertEquals(Sandbox.BUBBLEWRAP_MISSING, LeanEnvironment.sandbox("Linux", root.toString(), null));
        Path helper = Files.createFile(root.resolve("bwrap"));
        if (File.separatorChar != '\\') {
            assertTrue(helper.toFile().setExecutable(true));
        }
        assertEquals(Sandbox.SELF_TEST_REQUIRED, LeanEnvironment.sandbox("Linux", root.toString(), null));
        assertEquals(Sandbox.BUBBLEWRAP_MISSING, LeanEnvironment.sandbox("Linux", root.toString(), "missing"));
    }
}
