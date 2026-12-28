package com.xenoamess.cyan_potion.laevateinn.auth;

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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.WINDOWS)
final class RenewalRaceTest {
    private static final String HOST = "urn:uuid:26bc6d58-ac90-4b02-bded-077ef92c9ed0";
    private static final String BINDING = """
            {"host":"%s","client":"fixture","subjectHash":"synthetic"}
            """.formatted(HOST);

    private static byte[] renewal(int generation) {
        return """
                {"version":1,"binding":%s,"label":"fixture-%d","scopes":["chatgpt.tokens.use.direct"],
                 "refresh":"synthetic-only-%d"}
                """.formatted(BINDING, generation, generation).getBytes(UTF_8);
    }

    @Test @Timeout(60)
    void racingProcessesHandOffOnlyTheReplacementAfterUnlock(@TempDir Path root) throws Exception {
        Path registration = Files.createDirectory(root.resolve("registration"));
        Files.writeString(registration.resolve("chatgpt-registration.json"), BINDING);
        try (var seed = new SessionVault(registration)) {
            seed.save(HOST, "fixture", "synthetic", renewal(1));
        }

        var peers = new ArrayList<Process>();
        try {
            peers.add(start(root, "left"));
            peers.add(start(root, "right"));
            await(root, "left-ready");
            await(root, "right-ready");
            Files.createFile(root.resolve("start"));
            var results = new ArrayList<String>();
            for (var peer : peers) {
                assertTrue(peer.waitFor(20, TimeUnit.SECONDS));
                assertEquals(0, peer.exitValue());
                results.add(peer.inputReader(UTF_8).readLine());
            }
            assertEquals(List.of("owner", "waiting"), results.stream().sorted().toList());
            try (var reopened = new SessionVault(registration)) {
                assertTrue(matches(reopened, 2));
            }
        } finally {
            for (var peer : peers) if (peer.isAlive()) peer.destroyForcibly().waitFor();
        }
    }

    private static Process start(Path root, String name) throws IOException {
        var home = Files.createDirectory(root.resolve(name));
        var classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Duser.home=" + home, "-Djava.io.tmpdir=" + home, "-Djava.awt.headless=true",
                "--enable-native-access=ALL-UNNAMED", "-cp", classpath, Peer.class.getName(), root.toString(), name);
        for (String key : List.of("TEMP", "TMP", "TMPDIR")) command.environment().put(key, home.toString());
        return command.directory(home.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
    }

    public static final class Peer {
        public static void main(String[] args) throws Exception {
            Path root = Path.of(args[0]);
            Files.createFile(root.resolve(args[1] + "-ready"));
            await(root, "start");
            System.out.println(compete(root) ? "owner" : "waiting");
        }
    }

    // Both JVMs run the same race. Neither can release its winning lock before the other
    // has checked the busy state on both sides of the actual protected-file replacement.
    private static boolean compete(Path root) throws Exception {
        Path registration = root.resolve("registration");
        SessionVault owner;
        try {
            owner = new SessionVault(registration);
        } catch (SessionVault.Busy occupied) {
            var waiting = new ChatGptAuth(registration, uri -> fail("Unexpected browser"), URI.create("urn:offline"),
                    HttpClient.Builder.NO_PROXY, true);
            try {
                assertBusy(waiting);
                Files.createFile(root.resolve("blocked"));
                await(root, "rotated");
                assertBusy(waiting);
                Files.createFile(root.resolve("still-blocked"));
                await(root, "released");
                assertTrue(waiting.restore());
                assertFalse(waiting.restoreBusy());
                assertTrue(waiting.remembered());
                assertEquals(new ChatGptAuth.Account("fixture-2", true), waiting.account().orElseThrow());
            } finally {
                waiting.disconnect();
            }
            return false;
        }
        try (owner) {
            assertTrue(matches(owner, 1));
            await(root, "blocked");
            owner.save(HOST, "fixture", "synthetic", renewal(2));
            Files.createFile(root.resolve("rotated"));
            await(root, "still-blocked");
        }
        Files.createFile(root.resolve("released"));
        return true;
    }

    private static boolean matches(SessionVault vault, int generation) throws IOException {
        return Arrays.equals(renewal(generation), vault.load(HOST, "fixture", "synthetic").orElseThrow());
    }

    private static void assertBusy(ChatGptAuth waiting) {
        assertFalse(waiting.restore());
        assertTrue(waiting.restoreBusy());
        assertFalse(waiting.remembered());
        assertTrue(waiting.account().isEmpty());
    }

    private static void await(Path root, String event) throws InterruptedException {
        long start = System.nanoTime();
        while (!Files.exists(root.resolve(event))) {
            if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(15)) fail("Missing handoff event " + event);
            Thread.sleep(10);
        }
    }
}
