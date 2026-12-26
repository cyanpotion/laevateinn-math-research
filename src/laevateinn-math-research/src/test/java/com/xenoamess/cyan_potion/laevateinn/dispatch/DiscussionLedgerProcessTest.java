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
import java.nio.file.Files;
import java.nio.file.Path;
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
                    assertEquals("blocked " + sent.id, window.receive());
                }
                // Both players confirm the same old receipt and try to start another discussion.
                // A replay of that confirmation must never clear the winning successor.
                for (int round = 0; round < 8; round++) {
                    UUID old = sent.id;
                    sent = race(survivor, restarted, "replace " + old);
                    assertNotEquals(old, sent.id);
                    survivor.send("resolve " + old);
                    assertEquals("blocked " + sent.id, survivor.receive());
                    assertEquals(sent.id, ledger.pending(owner, PAPER).orElseThrow());
                }
            }
        }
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
        assertEquals("blocked " + id, aWon ? second : first);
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
                "-cp", cp, Worker.class.getName(), profile.toString(), owner.toString());
        for (String name : new String[]{"TEMP", "TMP", "TMPDIR"}) command.environment().put(name, tmp.toString());
        return new Window(command.directory(tmp.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT).start());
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

        @Override public void close() {
            if (process.isAlive()) crash();
        }
    }

    /** Child entry point. Commands carry only synthetic request IDs. */
    public static final class Worker {
        public static void main(String[] args) throws IOException {
            var ledger = new DiscussionLedger(Path.of(args[0]));
            UUID owner = UUID.fromString(args[1]);
            var input = new BufferedReader(new java.io.InputStreamReader(System.in, UTF_8));
            System.out.println("ready");
            for (String command; (command = input.readLine()) != null; ) {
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
                    UUID pending = ledger.pending(owner, PAPER).orElseThrow(() -> rejected);
                    System.out.println("blocked " + pending);
                }
            }
        }
    }
}
