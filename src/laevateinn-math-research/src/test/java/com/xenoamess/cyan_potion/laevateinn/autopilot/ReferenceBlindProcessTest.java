package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Response;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ReviewJourneyProgress.Round;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ReviewCheckpoint;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ReviewCheckpoint.Sheet;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class ReferenceBlindProcessTest {
    private static final int EXIT_DURING_COMPARISON = 73;
    private static final List<String> PAGES = List.of(ORIGIN, ORIGIN + "/updates");

    @Test void interruptedComparisonReusesTheOriginalBlindReaderAfterColdRestart(@TempDir Path home) throws Exception {
        assumeTrue(TexCompiler.available());
        copyRules(home, 5);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Trees", "Count the edges.").id(), "", 3).id();
        book.saveArticle(id, 0, "Trees", FIRST + "\n" + SECOND + "\n# References\n[1] " + CITATION + " " + ORIGIN);
        registerSource(book, id, 1, home, profile);
        var revision = Stage.revisionOf(book, id);
        book.saveRun(id, afterProofSkip(id, revision, 3));
        var owner = UUID.randomUUID().toString();
        interruptComparison(home, id, owner);

        var reopened = new Notebook(home, profile);
        var pending = reopened.run(id).orElseThrow();
        assertEquals(Status.PENDING, pending.status());
        assertEquals(6, pending.step());
        assertEquals(2, pending.pending().number());
        assertEquals(Action.DISPATCH, pending.history().getLast().action());
        var first = pending.pending().calls();
        var key = Files.readString(home.resolve("reader-key"));
        var sheet = ReviewCheckpoint.load(profile, id, owner, "DIRECT", 6, key, first.independent()).orElseThrow();
        assertEquals(PAGES, sheet.sources());
        var unknown = reopened.saveRun(id, pending.recover());
        assertEquals(Status.UNKNOWN, unknown.status());
        assertEquals(pending.pending(), unknown.pending());
        assertEquals(pending.used(), unknown.used());
        assertTrue(unknown.interruptedBlindReview().isEmpty());
        assertEquals(unknown, unknown.recover());
        var settled = unknown.interrupted(unknown.pending().id(), "核实主笔已受理，结果丢失");
        reopened.saveRun(id, settled.recover());

        var result = delegate(home, id, owner, null);
        assertEquals(Status.SHELVED, result.status(), result.gaps()::toString);
        var cold = new Notebook(home, profile);
        var saved = cold.run(id).orElseThrow();
        assertEquals(result, saved);
        var passed = saved.history().stream().filter(e -> e.step() == 6 && e.action() == Action.PASS)
                .findFirst().orElseThrow();
        assertEquals(revision, passed.attempt().revision());
        assertNotEquals(first.coordinator(), passed.attempt().calls().coordinator());
        assertNotEquals(first.independent(), passed.attempt().calls().independent());
        assertEquals(Optional.of(first.independent()), saved.resumedBlindReview(passed));
        var archive = ReferenceStage.verifiedPublication(cold, id, passed);
        assertEquals(first.independent().toString(), archive.comparison().at("/blind/session").textValue());
        assertEquals(PAGES.size(), archive.comparison().at("/blind/correctionSearch/sourceCount").intValue());
        assertEquals(List.of(first.independent().toString()), passed.report().receipts().stream()
                .filter(r -> r.check() == Check.BLIND).map(r -> r.source()).toList());
        assertTrue(ReviewCheckpoint.load(profile, id, owner, "DIRECT", 6, key, first.independent()).isEmpty());
    }

    private static ResearchRun delegate(Path home, String id, String owner, Runnable interrupt) throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var ready = book.run(id).orElseThrow();
        var script = new Script(book, id, 1, home, profile);
        var channel = new ResearchPilot.Channel() {
            private Sheet blind;

            @Override public boolean valid() { return true; }
            @Override public String reviewModel(int step) { return step == 6 ? "test-model" : ""; }
            @Override public void saveReview(int step, String key, Sheet sheet) throws IOException {
                assertEquals(6, step);
                assertNotNull(interrupt, "The recovered writer must use the original checkpoint");
                ReviewCheckpoint.save(profile, id, owner, "DIRECT", step, key, sheet);
                Files.writeString(home.resolve("reader-key"), key, StandardOpenOption.CREATE_NEW);
                blind = sheet;
            }
            @Override public Optional<Sheet> loadReview(int step, String key, UUID request) throws IOException {
                assertNull(interrupt);
                assertNull(blind);
                blind = ReviewCheckpoint.load(profile, id, owner, "DIRECT", step, key, request).orElseThrow();
                return Optional.of(blind);
            }
            @Override public void clearReview(int step, String key, UUID request) throws IOException {
                assertNull(interrupt);
                assertTrue(ReviewCheckpoint.clear(profile, id, owner, "DIRECT", step, key, request));
            }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                return fail("Expected observed requests");
            }
            @Override public Response sendObserved(UUID request, Message message, boolean search,
                                                   boolean independent, int step) throws IOException {
                var pending = book.run(id).orElseThrow().pending();
                if (step != 6 || pending.number() == 1) {
                    return new Response(script.send(request, message, search, independent, step),
                            search ? List.of(ORIGIN) : List.of());
                }
                if (independent && search) {
                    assertNotNull(interrupt, "Duplicate blind reader after restart");
                    assertNull(blind);
                    assertEquals(pending.calls().independent(), request);
                    return new Response(script.send(request, message, true, true, step), PAGES);
                }
                if (independent) {
                    assertNull(interrupt);
                    return new Response(ReferenceVerdictTest.pass(message.input()), List.of());
                }
                assertTrue(search);
                assertEquals(pending.calls().coordinator(), request);
                assertNotNull(blind);
                assertEquals(PAGES, blind.sources());
                assertTrue(message.input().contains("盲核独有的检索笔记"));
                assertTrue(message.instructions().contains("本次独立报告已有网页检索记录"));
                if (interrupt != null) interrupt.run();
                return new Response("""
                        {"status":"COMPLETE","summary":"本版全篇引用已核验完成。","quote":"引用已核验完成",
                         "gaps":[],"data":%s}
                        """.formatted(compare()), List.of(ORIGIN));
            }
        };
        var stages = Map.<Integer, Stage>of(5, new ReviewStage(), 6, new ReferenceStage(), 7, new LessonsStage());
        var progress = new ReviewJourneyProgress();
        try (var pilot = new ResearchPilot(book, home, profile, 1, stages, progress::accept)) {
            var future = pilot.start(ready, 70, Stage.revisionOf(book, id), channel);
            var expected = interrupt == null ? List.of(new Round(6, 1, 3), new Round(7, 1, 1))
                    : List.of(new Round(5, 1, 1), new Round(5, 1, 2), new Round(6, 1, 1), new Round(6, 1, 2));
            return progress.await(future, Duration.ofSeconds(180), expected);
        }
    }

    private static final class Writer {
        public static void main(String[] args) throws Exception {
            assertEquals(Long.parseLong(args[0]), ProcessHandle.current().parent().orElseThrow().pid());
            // Stop inside the coordinator call so no transport failure or settlement can be persisted.
            delegate(Path.of(URI.create(args[1])), args[2], args[3],
                    () -> Runtime.getRuntime().halt(EXIT_DURING_COMPARISON));
            fail("The comparison was never requested");
        }
    }

    private static void interruptComparison(Path home, String id, String owner) throws Exception {
        var tmp = Files.createDirectory(home.resolve("writer"));
        var log = tmp.resolve("writer.log");
        var cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + tmp, "-Duser.home=" + tmp, "-Dpdfbox.fontcache=" + tmp,
                "-Djava.awt.headless=true", "--enable-native-access=ALL-UNNAMED", "-cp", cp, Writer.class.getName(),
                Long.toString(ProcessHandle.current().pid()), home.toUri().toASCIIString(), id, owner);
        for (String key : List.of("TEMP", "TMP", "TMPDIR", "HOME", "USERPROFILE")) {
            command.environment().put(key, tmp.toString());
        }
        var child = command.redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(child.waitFor(4, TimeUnit.MINUTES), "Writer did not reach the comparison");
            assertEquals(EXIT_DURING_COMPARISON, child.exitValue(), Files.readString(log));
        } finally {
            if (child.isAlive()) {
                child.descendants().forEach(ProcessHandle::destroyForcibly);
                assertTrue(child.destroyForcibly().waitFor(10, TimeUnit.SECONDS));
            }
        }
    }
}
