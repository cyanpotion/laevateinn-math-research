package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import static org.junit.jupiter.api.Assertions.*;

/** Real per-paper repositories and fresh JVMs. Only synthetic, unverified replies are settled. */
final class WorkflowReloadPathTest {
    @Test
    @Timeout(180)
    void independentPapersRetainUncertainDeliveryAndExplicitGroupExtension(@TempDir Path root) throws Exception {
        Path home = Files.createDirectory(root.resolve("本机书架 æ"));
        var notebook = new Notebook(home, home.resolve("profile"));
        var trees = notebook.start(notebook.topics().add("Trees", "How many leaves?").id(), "stable");
        var cycles = notebook.start(notebook.topics().add("Cycles", "What is the girth?").id(), "stable", 10);
        var waiting = notebook.run(trees.id()).orElseThrow().instruct("focus", "只讨论叶子")
                .dispatch("tree-v1", "rules-A");
        notebook.saveRun(trees.id(), waiting);

        var limited = notebook.run(cycles.id()).orElseThrow();
        for (int i = 1; i <= 10; i++) {
            var attempt = limited.dispatch("cycle-v1", "rules-B");
            assertEquals(i, attempt.pending().number());
            limited = attempt.finish(attempt.pending().id(), StepReport.unverified("cycle-v1", "Pending proof " + i));
        }
        notebook.saveRun(cycles.id(), limited);
        String before = head(cycles.directory());

        // Closing the first process before it has an acknowledgement must not free the reservation.
        var unknown = waiting.uncertain(waiting.pending().id());
        restart(home, unknown, limited);
        assertEquals(before, head(cycles.directory()));
        var restored = new Notebook(home, home.resolve("profile"));
        var a = restored.run(trees.id()).orElseThrow();
        var b = restored.run(cycles.id()).orElseThrow();
        assertEquals(unknown, a);
        assertTrue(a.unlimited());
        assertEquals(Status.UNKNOWN, a.status());
        assertEquals(0, a.total());
        assertThrows(IllegalStateException.class, () -> a.dispatch("tree-v1", "rules-A"));
        assertThrows(IOException.class, () -> notebook.saveRun(trees.id(), waiting.stop()));
        assertEquals(Status.LIMIT, b.status());
        assertEquals(10, b.used());
        assertEquals(10, b.total());
        assertFalse(b.gaps().isEmpty());
        assertThrows(IllegalStateException.class, () -> b.dispatch("cycle-v1", "rules-B"));

        var extension = b.extend();
        restored.saveRun(cycles.id(), extension);
        String treeHead = head(trees.directory());
        String cycleHead = head(cycles.directory());
        restart(home, unknown, extension);
        assertEquals(treeHead, head(trees.directory()));
        assertEquals(cycleHead, head(cycles.directory()));

        var reopened = new Notebook(home, home.resolve("profile"));
        var next = reopened.run(cycles.id()).orElseThrow();
        assertEquals(Status.READY, next.status());
        assertEquals(10, next.limit());
        assertEquals(1, next.step());
        assertEquals(2, next.group());
        assertEquals(0, next.used());
        assertEquals(10, next.total());
        assertEquals(b.gaps(), next.gaps());
        assertTrue(next.skipped().isEmpty());
        assertNull(next.pending());
        assertThrows(IllegalStateException.class, next::extend);

        // Only this explicit action creates attempt eleven. Late and duplicate receipts cannot settle it.
        var reserved = next.dispatch("cycle-v2", "rules-C");
        reopened.saveRun(cycles.id(), reserved);
        restart(home, unknown, reserved.uncertain(reserved.pending().id()));
        var outstanding = reopened.run(cycles.id()).orElseThrow();
        assertEquals(1, outstanding.pending().number());
        assertEquals(2, outstanding.pending().group());
        assertEquals(10, outstanding.total());
        assertThrows(IllegalStateException.class, () -> outstanding.dispatch("cycle-v2", "rules-C"));
        var reply = StepReport.unverified("cycle-v2", "Still missing a proof.");
        assertEquals(outstanding, outstanding.finish(waiting.pending().id(), reply));
        assertEquals(outstanding, outstanding.finish(b.history().getLast().attempt().id(), reply));
        var settled = outstanding.finish(reserved.pending().id(), reply);
        reopened.saveRun(cycles.id(), settled);
        var finalRun = notebook.run(cycles.id()).orElseThrow();
        assertEquals(1, finalRun.step());
        assertEquals(1, finalRun.used());
        assertEquals(11, finalRun.total());
        assertEquals(finalRun, finalRun.finish(reserved.pending().id(), reply));
        assertEquals(unknown, notebook.run(trees.id()).orElseThrow());
        assertEquals(2, notebook.store().list().size());
    }

    private static String head(Path paper) throws IOException {
        return Files.readString(paper.resolve(".git/refs/heads/master"));
    }

    private static void restart(Path home, ResearchRun first, ResearchRun second) throws Exception {
        var paths = new LinkedHashSet<String>();
        for (Class<?> type : List.of(Restart.class, Notebook.class, JsonProperty.class, JsonParser.class, ObjectMapper.class)) {
            paths.add(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        }
        Path tmp = Files.createTempDirectory(home.getParent(), "restart-");
        Path result = tmp.resolve("reloaded.json");
        Path log = tmp.resolve("process.log");
        var command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + tmp, "-Duser.home=" + tmp, "-Djava.awt.headless=true",
                "-cp", String.join(File.pathSeparator, paths), Restart.class.getName(), home.toUri().toASCIIString(),
                result.toString(), first.id(), second.id());
        for (String key : List.of("TEMP", "TMP", "TMPDIR")) command.environment().put(key, tmp.toString());
        command.environment().put("JAVA_TOOL_OPTIONS", "\"-Djava.io.tmpdir=" + tmp + "\"");
        var process = command.directory(tmp.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), "Notebook reload timed out");
            assertEquals(0, process.exitValue(), () -> readLog(log));
            assertArrayEquals(new ResearchRun[]{first, second}, new ObjectMapper().readValue(result.toFile(), ResearchRun[].class));
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
        }
    }

    private static String readLog(Path log) {
        try {
            return new String(Files.readAllBytes(log), java.nio.charset.Charset.forName(System.getProperty("native.encoding", "UTF-8")));
        } catch (IOException error) {
            return error.getMessage();
        }
    }

    /** The child has only a profile and two paper IDs. It cannot inherit the parent's in-memory runs. */
    public static final class Restart {
        public static void main(String[] args) throws IOException {
            Path home = Path.of(java.net.URI.create(args[0]));
            var notebook = new Notebook(home, home.resolve("profile"));
            var observed = new ResearchRun[2];
            for (int i = 0; i < observed.length; i++) {
                String id = args[i + 2];
                notebook.saveRun(id, notebook.run(id).orElseThrow().recover());
                observed[i] = notebook.run(id).orElseThrow();
            }
            new ObjectMapper().writeValue(Path.of(args[1]).toFile(), observed);
        }
    }
}
