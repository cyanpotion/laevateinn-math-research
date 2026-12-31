package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewStageArchive;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Response;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ReviewCheckpoint;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ReviewCheckpoint.Sheet;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Receipt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.automaticReviewer;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Identical manuscript, rules and numeric scores on both sides of the step-five boundary. */
final class ReferenceReviewIsolationTest {
    private static final String ORIGINAL = "预算中断前独审核对了树的定义。";
    private static final String BODY = AuditJourneyTest.FIRST + "\n" + AuditJourneyTest.SECOND
            + "\n# References\n[1] " + AuditJourneyTest.CITATION + " " + AuditJourneyTest.ORIGIN;
    private final String owner = UUID.randomUUID().toString();
    private final List<UUID> readers = new ArrayList<>();
    @TempDir Path home;
    private Path profile;
    private String id, revision, savedKey, supplementKey;
    private Sheet savedSheet, supplement;

    @Test void supplementNeitherBorrowsTheCheckpointNorPairsWithStepFiveOrAcrossAnInterruption() throws Exception {
        assumeTrue(TexCompiler.available());
        AuditJourneyTest.copyRules(home, 5);
        profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        id = book.start(book.topics().add("Trees", "Count the edges.").id(), "", 3).id();
        book.saveArticle(id, 0, "Trees", BODY);
        revision = Stage.revisionOf(book, id);
        var stopped = delegate(AuditJourneyTest.afterProofSkip(id, revision, 3), "first-reader");
        assertEquals(5, stopped.step());
        assertEquals(Action.INTERRUPT, stopped.history().getLast().action(), stopped.gaps()::toString);
        assertEquals(readers.getFirst(), savedSheet.request());

        // Changing model leaves the unadopted sheet on disk. Two fresh reviews reach the citation audit.
        var audited = delegate(stopped.recover(), "replacement-reader");
        assertEquals(6, audited.step());
        assertEquals(Action.REJECT, audited.history().getLast().action(), audited.gaps()::toString);
        assertTrue(ReviewStage.current(context(audited)));
        var pair = audited.history().stream().filter(e -> e.step() == 5 && e.report() != null).toList();
        assertEquals(2, pair.size());
        // Invalidate only the older Git copy. The most recent step-five sheet remains comparable.
        book.store().saveEvidence(id, review(pair.getFirst()).location(), new byte[]{0});
        assertTrue(ReferenceStage.reviewDue(context(audited)));

        var interrupted = delegate(audited.recover(), "first-reader");
        assertEquals(Action.INTERRUPT, interrupted.history().getLast().action(), interrupted.gaps()::toString);
        assertEquals(2, interrupted.used());
        var first = interrupted.history().stream().filter(e -> e.step() == 6 && e.report() != null)
                .findFirst().orElseThrow();
        var basis = ReviewBasis.read(context(interrupted)).orElseThrow();
        assertTrue(ReviewStageArchive.current(book, id, 1, home, profile, review(first).source(),
                review(pair.getLast()).source(), basis.externalId(), basis.receiptId()));
        assertUnpaired(first);
        assertEquals(savedSheet, ReviewCheckpoint.load(profile, id, owner, "DIRECT", savedKey, savedSheet.request())
                .orElseThrow());
        assertEquals(readers.getLast(), supplement.request());
        assertEquals(supplement, ReviewCheckpoint.load(profile, id, owner, "DIRECT", 6, supplementKey,
                supplement.request()).orElseThrow());

        var next = delegate(interrupted.recover(), "first-reader");
        assertEquals(Status.LIMIT, next.status(), next.gaps()::toString);
        assertEquals(supplement.request(), next.history().getLast().instructionReceipt().resumedReview());
        assertTrue(ReviewCheckpoint.load(profile, id, owner, "DIRECT", 6, supplementKey, supplement.request()).isEmpty());
        assertEquals(savedSheet, ReviewCheckpoint.load(profile, id, owner, "DIRECT", savedKey, savedSheet.request())
                .orElseThrow());
        assertUnpaired(next.history().getLast());
        assertTrue(ReferenceStage.reviewDue(context(next)));
        var finished = delegate(next.extend(1), "first-reader");
        assertEquals(6, finished.step());
        assertEquals(Status.LIMIT, finished.status());
        assertEquals(6, readers.size());
        assertEquals(readers.size(), readers.stream().distinct().count());
        var last = finished.history().getLast();
        assertEquals(automaticReviewer(readers.getLast().toString()), review(last).source());
        assertTrue(last.report().gaps(5).isEmpty(), last.gaps()::toString);
        assertFalse(last.report().gaps(6).isEmpty());
        assertTrue(ReviewStage.current(context(finished)));
        assertFalse(ReferenceStage.reviewDue(context(finished)));
    }

    private static Receipt review(ResearchRun.Event event) {
        return event.report().receipts().stream().filter(r -> r.check() == Check.REVIEW).findFirst().orElseThrow();
    }

    private static void assertUnpaired(ResearchRun.Event event) {
        assertEquals(Action.RETRY, event.action());
        var resumed = event.instructionReceipt() == null ? null : event.instructionReceipt().resumedReview();
        var original = resumed == null ? event.attempt().calls().independent() : resumed;
        assertEquals(automaticReviewer(original.toString()), review(event).source());
        assertTrue(event.report().receipts().stream().noneMatch(r -> r.check() == Check.EQUAL_REVIEWS
                || r.check() == Check.RECHECKED));
    }

    private Stage.Context context(ResearchRun run) throws IOException {
        var reopened = new Notebook(home, profile);
        assertEquals(run, reopened.run(id).orElseThrow());
        return new Stage.Context(reopened, home, profile, run, 1, 70, revision);
    }

    private ResearchRun delegate(ResearchRun ready, String model) throws Exception {
        var book = new Notebook(home, profile);
        book.saveRun(id, ready);
        var basis = ReviewBasis.read(context(ready)).orElseThrow();
        var rules = RuleLoader.selected(home, profile);
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public boolean workspaces() { return true; }
            @Override public String reviewModel(int step) { return model; }
            @Override public Optional<Sheet> loadReview(int step, String key, UUID request) throws IOException {
                assertEquals(step, book.run(id).orElseThrow().step());
                assertNotEquals(savedKey, key);
                if (step == 6) assertEquals(supplementKey, key);
                return ReviewCheckpoint.load(profile, id, owner, "DIRECT", step, key, request);
            }
            @Override public void saveReview(int step, String key, Sheet sheet) throws IOException {
                assertEquals(step, book.run(id).orElseThrow().step());
                if (step == 5) {
                    assertNull(savedSheet);
                    savedKey = key;
                    savedSheet = sheet;
                } else {
                    assertNull(supplement);
                    assertNotEquals(savedKey, key);
                    supplementKey = key;
                    supplement = sheet;
                }
                ReviewCheckpoint.save(profile, id, owner, "DIRECT", step, key, sheet);
            }
            @Override public void clearReview(int step, String key, UUID request) throws IOException {
                assertEquals(6, step);
                assertEquals(supplement.request(), request);
                assertTrue(ReviewCheckpoint.clear(profile, id, owner, "DIRECT", step, key, request));
            }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                // Stop at the initial citation audit, before any supplementary reviews are required.
                assertEquals(6, step);
                assertTrue(search && !independent);
                assertFalse(message.instructions().contains("仅补审"));
                throw new Unavailable(ResearchPilot.Delivery.REJECTED);
            }

            @Override public Response reviewObserved(UUID request, Message message, int step, ReviewMaterials review)
                    throws IOException {
                var run = book.run(id).orElseThrow();
                assertEquals(run.pending().calls().independent(), request);
                assertEquals(revision, review.revision());
                assertEquals(step == 6, message.instructions().contains("仅补审"));
                assertFalse(message.input().contains(ORIGINAL));
                if (step == 6) assertTrue(run.interruptedReview().isEmpty());
                readers.add(request);
                var data = AuditJourneyTest.review(book, id, 1, home, profile, AuditJourneyTest.FIRST, false)
                        .put("basis", basis.receiptId()).put("review", note());
                if (step == 6) data.put("reviewRules", rules.scoringSnapshot(5, RuleLoader.Role.INDEPENDENT).digest());
                return new Response(reply(data), List.of(AuditJourneyTest.ORIGIN));
            }

            @Override public Response coordinateReview(UUID request, Message message, boolean search, int step,
                                                        String current, ReviewMaterials review) throws IOException {
                var pending = book.run(id).orElseThrow().pending();
                assertEquals(pending.calls().coordinator(), request);
                if (step == 6 && pending.number() == 3) {
                    assertEquals(supplement.request(), readers.getLast());
                    assertNotEquals(readers.getLast(), pending.calls().independent());
                } else assertEquals(readers.getLast(), pending.calls().independent());
                assertEquals(revision, current);
                assertTrue(message.input().contains(note()));
                assertEquals(readers.size() == 1, message.input().contains(ORIGINAL));
                if (readers.size() == 1 || step == 6 && pending.number() == 2) throw Unavailable.budget();
                var data = AuditJourneyTest.respond(AuditJourneyTest.SECOND, false);
                if (step == 6) data.put("reviewRules", rules.scoringSnapshot(5, RuleLoader.Role.COORDINATOR).digest());
                return new Response(reply(data), List.of());
            }

            private String note() {
                return readers.size() == 1 ? ORIGINAL : "第 " + readers.size() + " 次独立核对首行与单顶点情形。";
            }
        };
        try (var pilot = new ResearchPilot(book, home, profile, 1,
                Map.of(5, new ReviewStage(), 6, new ReferenceStage()), ignored -> {})) {
            return pilot.start(ready, 70, revision, channel).toCompletableFuture().get(120, TimeUnit.SECONDS);
        }
    }

    private static String reply(ObjectNode data) {
        var response = JsonNodeFactory.instance.objectNode().put("status", "COMPLETE")
                .put("summary", "本轮审阅已完成。").put("quote", "审阅已完成");
        response.putArray("gaps");
        response.set("data", data);
        return response.toString();
    }
}
