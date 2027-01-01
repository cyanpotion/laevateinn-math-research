package com.xenoamess.cyan_potion.laevateinn.dispatch;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Two real JVMs share the profile. The test process acts as the simulated remote recipient. */
@Timeout(60)
class DiscussionLedgerProcessTest {
    private static final String PAPER = "offline-paper";
    private final UUID owner = UUID.randomUUID();
    @TempDir Path profile;

    @Test
    void senderCrashAndCompetingWindowsNeverDuplicateAPendingDiscussion() throws Exception {
        var ledger = new DiscussionLedger(profile);
        try (var a = window(); var b = window()) {
            assertEquals("ready", a.receive());
            assertEquals("ready", b.receive());
            var sent = race(a, b, "begin");

            // Kill the sender after delivery, before either window receives a confirmed outcome.
            sent.sender.crash();
            var survivor = sent.sender == a ? b : a;
            assertEquals(sent.id, ledger.pending(owner, PAPER).orElseThrow());
            try (var restarted = window()) {
                assertEquals("ready", restarted.receive());
                for (var window : new Window[]{survivor, restarted}) {
                    window.send("begin");
                    assertEquals("blocked", window.receive());
                    window.assertPending(sent.id);
                }
                // Both players confirm the same old receipt and try to start another discussion.
                // A replay of that confirmation must never clear the winning successor.
                for (int round = 0; round < 8; round++) {
                    UUID old = sent.id;
                    sent = race(survivor, restarted, "replace " + old);
                    assertNotEquals(old, sent.id);
                    survivor.send("resolve " + old);
                    assertEquals("blocked", survivor.receive());
                    survivor.assertPending(sent.id);
                    assertEquals(sent.id, ledger.pending(owner, PAPER).orElseThrow());
                }
            }
        }
    }

    @Test
    void timedOutContenderSeesTheOldIdUntilTheOtherWindowReplacesIt() throws Exception {
        var ledger = new DiscussionLedger(profile);
        UUID old = ledger.begin(owner, PAPER);
        try (var contender = window()) {
            assertEquals("ready", contender.receive());
            try (var channel = FileChannel.open(profile.resolve("dispatch/discussions.lock"), StandardOpenOption.WRITE);
                 var _ = channel.lock(DiscussionLedger.slot(owner, PAPER), 1, false)) {
                contender.send("replace " + old);
                assertEquals("blocked", contender.receive());
                contender.assertPending(old);
            }
            ledger.resolve(owner, PAPER, old);
            UUID next = ledger.begin(owner, PAPER);
            assertNotEquals(old, next);
            contender.assertPending(next);
            contender.send("resolve " + old);
            assertEquals("blocked", contender.receive());
            assertEquals(next, ledger.pending(owner, PAPER).orElseThrow());
        }
    }

    @Test
    void stalledWindowCannotFreezeReconciliationOrClearTheReceipt() throws Exception {
        var ledger = new DiscussionLedger(profile);
        var request = ledger.begin(owner, PAPER);
        try (var stalled = window()) {
            assertEquals("ready", stalled.receive());
            stalled.send("hold");
            assertEquals("locked", stalled.receive());
            try {
                // Explicit reconciliation runs on the game thread. A suspended peer must not hang it.
                assertTimeout(Duration.ofSeconds(6), () -> {
                    var failure = assertThrows(IOException.class, () -> ledger.resolve(owner, PAPER, request));
                    assertFalse(failure.getMessage().contains(profile.toString()));
                });
                assertEquals(request, new DiscussionLedger(profile).pending(owner, PAPER).orElseThrow());
            } finally {
                stalled.send("release");
                assertEquals("released", stalled.receive());
            }
            assertThrows(IOException.class, () -> ledger.begin(owner, PAPER));
            ledger.resolve(owner, PAPER, request);
            assertTrue(ledger.pending(owner, PAPER).isEmpty());
        }
    }

    @Test
    void stalledPaperDoesNotBlockAnotherPaperOrRegistration() throws Exception {
        var ledger = new DiscussionLedger(profile);
        var pending = ledger.begin(owner, PAPER);
        UUID second = UUID.randomUUID();
        try (var stalled = window()) {
            assertEquals("ready", stalled.receive());
            stalled.send("hold-paper");
            assertEquals("locked", stalled.receive());
            try {
                var otherPaper = ledger.begin(owner, "other-paper");
                var otherRegistration = ledger.begin(second, PAPER);
                assertEquals(otherPaper, ledger.pending(owner, "other-paper").orElseThrow());
                assertEquals(otherRegistration, ledger.pending(second, PAPER).orElseThrow());
                ledger.resolve(second, PAPER, otherRegistration);
                ledger.resolve(owner, "other-paper", otherPaper);
                assertThrows(IOException.class, () -> ledger.resolve(owner, PAPER, pending));
                assertEquals(pending, ledger.pending(owner, PAPER).orElseThrow());
            } finally {
                stalled.send("release");
                assertEquals("released", stalled.receive());
            }
        }
        ledger.resolve(owner, PAPER, pending);
        assertTrue(ledger.pending(owner, PAPER).isEmpty());
    }

    private record Dispatch(Window sender, UUID id) {}

    private static Dispatch race(Window a, Window b, String command) throws Exception {
        a.send(command);
        b.send(command);
        String first = a.receive();
        String second = b.receive();
        boolean aWon = first.startsWith("sent ");
        assertNotEquals(aWon, second.startsWith("sent "), first + " / " + second);
        UUID id = UUID.fromString((aWon ? first : second).substring("sent ".length()));
        assertEquals("blocked", aWon ? second : first);
        // A lock timeout can precede the winner's replacement. Compare the two windows'
        // receipts only after both commands have returned and neither writer is active.
        a.assertPending(id);
        b.assertPending(id);
        return new Dispatch(aWon ? a : b, id);
    }

    private Window window() throws Exception {
        // A standalone JUnit launcher and Maven Surefire expose different java.class.path values.
        var sources = Stream.of(Worker.class, DiscussionLedger.class, ObjectMapper.class,
                JsonParser.class, JsonProperty.class).map(t -> t.getProtectionDomain().getCodeSource().getLocation())
                .distinct().toList();
        var paths = new java.util.ArrayList<Path>();
        for (var source : sources) paths.add(Path.of(source.toURI()));
        String cp = paths.stream().map(Path::toString).collect(Collectors.joining(File.pathSeparator));
        Path tmp = Files.createTempDirectory(profile, "window-");
        var command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + tmp, "-Duser.home=" + tmp, "-Djava.awt.headless=true",
                "--enable-native-access=ALL-UNNAMED", "-cp", cp, Worker.class.getName(), profile.toString(),
                owner.toString());
        for (String name : new String[]{"TEMP", "TMP", "TMPDIR"}) command.environment().put(name, tmp.toString());
        // Windows can retain a process current-directory handle briefly after exit.
        // The worker receives absolute ledger paths and still owns a private home and temp.
        command.directory(Path.of(System.getProperty("java.io.tmpdir")).toFile());
        return new Window(command.redirectError(ProcessBuilder.Redirect.INHERIT).start());
    }

    private static final class Window implements AutoCloseable {
        final Process process;
        final BufferedReader output;

        Window(Process process) {
            this.process = process;
            output = process.inputReader(UTF_8);
        }

        void send(String command) throws IOException {
            process.getOutputStream().write((command + "\n").getBytes(UTF_8));
            process.getOutputStream().flush();
        }

        void assertPending(UUID id) throws Exception {
            send("pending");
            assertEquals("pending " + id, receive());
        }

        String receive() throws Exception {
            long start = System.nanoTime();
            while (!output.ready()) {
                assertTrue(process.isAlive(), "Ledger JVM exited without replying");
                assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(15), "Ledger JVM timed out");
                Thread.sleep(5);
            }
            return output.readLine();
        }

        void crash() {
            process.destroyForcibly().onExit().orTimeout(10, TimeUnit.SECONDS).join();
        }

        @Override public void close() throws IOException {
            try {
                // Only the simulated lost sender should crash. Let the other windows exit on EOF.
                if (process.isAlive()) {
                    process.getOutputStream().close();
                    process.onExit().orTimeout(10, TimeUnit.SECONDS).join();
                }
            } finally {
                if (process.isAlive()) crash();
                output.close();
            }
        }
    }

    /** Child entry point. Commands carry only synthetic request IDs. */
    public static final class Worker {
        public static void main(String[] args) throws IOException, InterruptedException {
            var ledger = new DiscussionLedger(Path.of(args[0]));
            UUID owner = UUID.fromString(args[1]);
            var input = new BufferedReader(new java.io.InputStreamReader(System.in, UTF_8));
            System.out.println("ready");
            for (String command; (command = input.readLine()) != null; ) {
                if (command.equals("pending")) {
                    System.out.println("pending " + ledger.pending(owner, PAPER).orElseThrow());
                    continue;
                }
                if (command.equals("hold") || command.equals("hold-paper")) {
                    Path lock = Path.of(args[0]).resolve("dispatch/discussions.lock");
                    try (var channel = FileChannel.open(lock, StandardOpenOption.WRITE);
                         var _ = command.equals("hold") ? channel.lock() : channel.lock(DiscussionLedger.slot(owner, PAPER), 1, false)) {
                        System.out.println("locked");
                        // Always release even if the implementation under test blocks the sender.
                        long start = System.nanoTime();
                        while (!input.ready() && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10)) {
                            Thread.sleep(20);
                        }
                        if (input.ready() && !"release".equals(input.readLine())) return;
                    }
                    System.out.println("released");
                    continue;
                }
                try {
                    if (!command.equals("begin")) {
                        ledger.resolve(owner, PAPER, UUID.fromString(command.split(" ")[1]));
                    }
                    if (command.startsWith("resolve ")) {
                        System.out.println("resolved");
                    } else {
                        System.out.println("sent " + ledger.begin(owner, PAPER));
                    }
                } catch (IOException rejected) {
                    System.out.println("blocked");
                }
            }
        }
    }
}
