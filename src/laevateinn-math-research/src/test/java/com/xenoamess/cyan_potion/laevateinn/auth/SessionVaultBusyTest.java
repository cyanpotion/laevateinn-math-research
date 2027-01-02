package com.xenoamess.cyan_potion.laevateinn.auth;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class SessionVaultBusyTest {
    private static final String HOST = "urn:uuid:52dfeada-e6a1-4f4b-88b6-9bb4fad9d77c";
    private static final String REGISTRATION = """
            {"host":"%s","client":"fixture","subjectHash":"synthetic"}
            """.formatted(HOST);
    @TempDir Path directory;
    private ChatGptAuth window;

    @BeforeEach void register() throws IOException {
        Files.writeString(directory.resolve("chatgpt-registration.json"), REGISTRATION);
        window = new ChatGptAuth(directory, uri -> fail("Unexpected browser"), URI.create("urn:offline"),
                HttpClient.Builder.NO_PROXY, true);
    }

    @Test void overlapBlocksRestoreAndLoginWithoutClaimingAnIdentity() throws Exception {
        assertFalse(window.restoreBusy());
        try (var owner = new SessionVault(directory)) {
            assertThrows(SessionVault.Busy.class, () -> new SessionVault(directory));
            assertFalse(window.restore());
            assertTrue(window.restoreBusy());
            assertTrue(window.account().isEmpty());
            assertFalse(window.remembered());
            var failure = assertThrows(ChatGptAuth.LoginFailure.class, window::login);
            assertTrue(failure.getMessage().contains("另一个游戏窗口"));
            assertFalse(failure.getMessage().contains(directory.toString()));
            assertTrue(window.restoreBusy());
        }
        assertTrue(window.restoreBusy(), "Reading the hint must not reopen the vault");
        assertFalse(window.restore(), "There is no saved renewal");
        assertFalse(window.restoreBusy());
        try (var owner = new SessionVault(directory)) {
            assertFalse(window.restore());
            assertTrue(window.restoreBusy());
            window.disconnect();
            assertFalse(window.restoreBusy());
            assertFalse(window.restore());
        }
    }

    @Test void invalidGuardsAndRegistrationsAreNotReportedAsContention() throws IOException {
        var guard = directory.resolve(".renewal.lock");
        Files.writeString(guard, "invalid");
        var failure = assertThrows(IOException.class, () -> new SessionVault(directory));
        assertFalse(failure instanceof SessionVault.Busy);
        assertFalse(window.restore());
        assertFalse(window.restoreBusy());
        assertEquals("invalid", Files.readString(guard));
        Files.writeString(guard, "");
        try (var owner = new SessionVault(directory)) {
            assertFalse(window.restore());
            assertTrue(window.restoreBusy());
            Files.writeString(directory.resolve("chatgpt-registration.json"), "{}");
            assertFalse(window.restore());
            assertFalse(window.restoreBusy());
            assertTrue(window.account().isEmpty());
        }
    }

    @Test void interruptedKeyringRemovalIsRetriedAcrossWindowsBeforeForgettingTheRecord() throws IOException {
        Path renewal = Files.createDirectory(directory.resolve("session")).resolve("renewal.bin");
        Files.write(renewal, new byte[32]);
        var attempts = new java.util.ArrayList<String>();
        try (var owner = new SessionVault(directory)) {
            assertThrows(IOException.class, () -> owner.clear(HOST, "fixture", "synthetic", key -> {
                attempts.add(key);
                throw new IOException("Locked keyring");
            }));
        }
        assertEquals(1, Files.size(renewal));
        try (var retry = new SessionVault(directory)) {
            retry.clear(HOST, "fixture", "synthetic", attempts::add);
            assertEquals(2, attempts.size());
            assertEquals(attempts.getFirst(), attempts.getLast());
            assertEquals(0, Files.size(renewal));
            retry.clear(HOST, "fixture", "synthetic", key -> fail("Removal already completed"));
        }
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void retryRecoversTheProtectedFixtureAfterItsOwnerDisconnects() throws IOException {
        var renewal = """
                {"version":1,"binding":%s,"label":"fixture","scopes":["chatgpt.tokens.use.direct"],
                 "refresh":"synthetic-only"}
                """.formatted(REGISTRATION).getBytes(UTF_8);
        try (var owner = new SessionVault(directory)) {
            owner.save(HOST, "fixture", "synthetic", renewal);
            assertFalse(window.restore());
            assertTrue(window.restoreBusy());
        }
        try {
            assertTrue(window.restore());
            assertFalse(window.restoreBusy());
            assertTrue(window.remembered());
            assertEquals(new ChatGptAuth.Account("fixture", true), window.account().orElseThrow());
            assertThrows(SessionVault.Busy.class, () -> new SessionVault(directory));
        } finally {
            window.disconnect();
        }
    }

    @Test @Timeout(30)
    void aDifferentProcessReportsTheSameConflict() throws Exception {
        var home = Files.createDirectory(directory.resolve("other-window"));
        var classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Duser.home=" + home, "-Djava.io.tmpdir=" + home, "-Djava.awt.headless=true",
                "-cp", classpath, Probe.class.getName(), directory.toString());
        for (String name : List.of("TEMP", "TMP", "TMPDIR")) command.environment().put(name, home.toString());
        try (var owner = new SessionVault(directory)) {
            var child = command.directory(home.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
            try {
                assertTrue(child.waitFor(15, TimeUnit.SECONDS));
                assertEquals(0, child.exitValue());
                assertEquals("busy", child.inputReader(UTF_8).readLine());
            } finally {
                if (child.isAlive()) child.destroyForcibly().waitFor();
            }
        }
    }

    public static final class Probe {
        public static void main(String[] args) {
            var auth = new ChatGptAuth(Path.of(args[0]), HttpClient.Builder.NO_PROXY, true);
            try {
                if (!auth.restore() && auth.restoreBusy()) System.out.println("busy");
            } finally {
                auth.disconnect();
            }
        }
    }
}
