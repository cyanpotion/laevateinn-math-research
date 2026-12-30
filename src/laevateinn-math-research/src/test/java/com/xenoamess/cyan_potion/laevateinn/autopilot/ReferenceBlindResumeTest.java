package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Response;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ReviewCheckpoint;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ReviewCheckpoint.Sheet;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Meaning;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ReferenceBlindResumeTest {
    @TempDir Path home;
    private final String owner = UUID.randomUUID().toString();
    private final List<UUID> readers = new ArrayList<>(), writers = new ArrayList<>();
    private final List<String> pages = List.of(ORIGIN, ORIGIN + "/updates");
    private Path profile;
    private String id, revision, basis;
    private Sheet saved;
    private int fixes, opinions;

    private static String complete(ObjectNode data) {
        return """
                {"status":"COMPLETE","summary":"本版全篇引用已核验完成。","quote":"引用已核验完成",
                 "gaps":[],"data":%s}
                """.formatted(data);
    }

    private ResearchRun delegate(Unavailable failure) throws Exception {
        var book = new Notebook(home, profile);
        var ready = book.run(id).orElseThrow();
        var other = new Script(book, id, 1, home, profile);
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String reviewModel(int step) { return step == 6 ? "test-model" : ""; }
            @Override public void saveReview(int step, String key, Sheet sheet) throws IOException {
                assertEquals(6, step);
                assertEquals(readers.getLast(), sheet.request());
                assertEquals(pages, sheet.sources());
                assertEquals(complete(audit("独立读者的依据", ORIGIN)), sheet.text());
                basis = key;
                saved = sheet;
                ReviewCheckpoint.save(profile, id, owner, "DIRECT", step, key, sheet);
            }
            @Override public Optional<Sheet> loadReview(int step, String key, UUID request) throws IOException {
                assertEquals(6, step);
                return ReviewCheckpoint.load(profile, id, owner, "DIRECT", step, key, request);
            }
            @Override public void clearReview(int step, String key, UUID request) throws IOException {
                assertNull(failure);
                assertTrue(ReviewCheckpoint.clear(profile, id, owner, "DIRECT", step, key, request));
            }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                return fail("Expected observed requests");
            }
            @Override public Response sendObserved(UUID request, Message message, boolean search,
                                                    boolean independent, int step) throws IOException {
                var run = book.run(id).orElseThrow();
                if (independent || step == 6 && run.group() == 1 && run.pending().number() == 1)
                    assertFalse(message.instructions().contains("本次独立报告已有网页检索记录"));
                if (step != 6 || run.group() == 1 && run.pending().number() == 1) {
                    return new Response(other.send(request, message, search, independent, step),
                            search ? List.of(ORIGIN) : List.of());
                }
                var calls = run.pending().calls();
                if (independent && search) {
                    assertEquals(calls.independent(), request);
                    assertFalse(message.input().contains("初核独有的检索笔记"));
                    readers.add(request);
                    var malformed = audit("独立读者的依据", ORIGIN);
                    ((ObjectNode) malformed.at("/rows/0")).remove("locator");
                    return new Response(complete(malformed), pages);
                }
                if (independent && message.instructions().contains("仅修复上一份最终交付的格式")) {
                    assertFalse(search);
                    assertNotEquals(readers.getLast(), request);
                    assertTrue(message.instructions().contains("你本人在本次独立审阅中尚未交付完毕的答复"));
                    assertTrue(message.input().contains("独立读者的依据"));
                    assertFalse((message.instructions() + message.input()).contains("初核独有的检索笔记"));
                    fixes++;
                    return new Response(complete(audit("独立读者的依据", ORIGIN)), List.of());
                }
                if (independent) {
                    assertFalse(search);
                    opinions++;
                    return new Response(ReferenceVerdictTest.pass(message.input()), List.of());
                }
                assertTrue(search && message.input().contains("独立读者的依据"));
                // The original comparison and both resumed comparisons use the same verified reader pages.
                assertTrue(message.instructions().contains("本次独立报告已有网页检索记录"));
                assertTrue(message.instructions().contains("仍须核对报告内容"));
                assertTrue(message.instructions().contains("历史中的检索失败不适用于这份报告"));
                assertTrue(message.input().contains("本版盲核摘录定位"));
                assertTrue(message.input().contains("R1 · PDF 第 1 页"));
                assertEquals(calls.coordinator(), request);
                assertEquals(saved, loadReview(6, basis, readers.getLast()).orElseThrow());
                writers.add(request);
                if (failure != null) throw failure;
                return new Response(complete(compare()), List.of(ORIGIN));
            }
        };
        var stages = Map.<Integer, Stage>of(5, new ReviewStage(), 6, new ReferenceStage(), 7, new LessonsStage());
        try (var pilot = new ResearchPilot(book, home, profile, 1, stages, ignored -> {})) {
            return pilot.start(ready, 70, revision, channel).toCompletableFuture().get(180, TimeUnit.SECONDS);
        }
    }

    @Test void failedCoordinatorThenUnknownRequiresSettlementAndKeepsOneBlindReaderAfterReopen() throws Exception {
        assumeTrue(TexCompiler.available());
        copyRules(home, 5);
        profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        id = book.start(book.topics().add("Trees", "Count the edges.").id(), "", 2).id();
        book.saveArticle(id, 0, "Trees", FIRST + "\n" + SECOND + "\n# References\n[1] " + CITATION + " " + ORIGIN);
        registerSource(book, id, 1, home, profile);
        revision = Stage.revisionOf(book, id);
        book.saveRun(id, afterProofSkip(id, revision, 2));
        var failed = delegate(Unavailable.accepted(Unavailable.Issue.STREAM_UNKNOWN_ERROR));
        assertEquals(Action.INTERRUPT, failed.history().getLast().action(), failed.gaps()::toString);
        assertEquals(Status.BLOCKED, failed.status());
        var first = readers.getFirst();
        assertEquals(first, failed.history().getLast().attempt().calls().independent());
        book.saveRun(id, failed.recover().extend(2));
        var unknown = delegate(new Unavailable(ResearchPilot.Delivery.UNKNOWN));
        assertEquals(Status.UNKNOWN, unknown.status(), unknown.gaps()::toString);
        assertEquals(unknown, new Notebook(home, profile).run(id).orElseThrow());
        assertEquals(first, unknown.history().getLast().instructionReceipt().resumedReview());
        assertTrue(unknown.interruptedBlindReview().isEmpty());
        assertEquals(saved, ReviewCheckpoint.load(profile, id, owner, "DIRECT", 6, basis, first).orElseThrow());
        var settled = unknown.interrupted(unknown.pending().id(), "核实结果丢失");
        book.saveRun(id, settled.recover());
        var result = delegate(null);
        assertEquals(Status.SHELVED, result.status(), result.gaps()::toString);
        assertEquals(List.of(first), readers);
        assertEquals(1, fixes);
        assertEquals(1, opinions);
        assertEquals(3, writers.stream().distinct().count());
        var passed = result.history().stream().filter(e -> e.step() == 6 && e.action() == Action.PASS)
                .findFirst().orElseThrow();
        assertEquals(Optional.of(first), result.resumedBlindReview(passed));
        assertNotEquals(first, passed.attempt().calls().independent());
        var archive = ReferenceStage.verifiedPublication(new Notebook(home, profile), id, passed);
        assertEquals(2, archive.comparison().at("/blind/correctionSearch/sourceCount").intValue());
        assertEquals(first.toString(), archive.comparison().at("/blind/session").textValue());
        assertEquals(List.of(first.toString()), passed.report().receipts().stream()
                .filter(r -> r.check() == Check.BLIND).map(r -> r.source()).toList());
        assertTrue(ReviewCheckpoint.load(profile, id, owner, "DIRECT", 6, basis, first).isEmpty());
    }

    @Test void textAndCitedLinksCannotReplaceTheIndependentTransportReceipt() throws Exception {
        var now = Instant.now();
        var data = audit("已查阅原文", ORIGIN);
        for (List<String> missing : List.of(List.<String>of(), List.of("non-url"),
                List.of(ORIGIN, "https://localhost/private"))) {
            assertFalse(ReferenceStage.completeBlind(new Stage.Answer(data, "reader", true, now, now, true,
                    Meaning.COMPLETE, missing)));
        }
    }
}
