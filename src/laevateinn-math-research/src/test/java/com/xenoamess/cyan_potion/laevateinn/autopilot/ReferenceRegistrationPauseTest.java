package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Response;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprint;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprintTest;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ReferenceRegistrationPauseTest {
    enum PauseAt { FETCHING, REGISTERED }

    @ParameterizedTest @EnumSource(PauseAt.class)
    void pauseKeepsTheDeliveredAuditWithoutRepairOrSeal(PauseAt at, @TempDir Path home) throws Exception {
        assumeTrue(TexCompiler.available());
        copyRules(home, 6);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String claim = "Two different pairs give the same label";
        String id = book.start(book.topics().add("Trees", "Which pairs give the same label?").id(), "", 1).id();
        book.saveArticle(id, 0, "Trees", claim + " [1].\n# References\n[1] " + CITATION + " " + PREPRINT);
        String revision = Stage.revisionOf(book, id);
        var review = afterProofSkip(id, revision, 1).dispatch(revision, "legacy");
        var ready = book.saveRun(id, LegacySkip.skip(review.finish(review.pending().id(),
                StepReport.unverified(revision, "未核实"))));
        assertEquals(SourceDesk.Availability.MISSING, SourceDesk.probe(book, id, 1, profile, PREPRINT));

        // This spacing discrepancy normally triggers a correction as soon as registration succeeds.
        String exact = "f(7, 18,t) = f(3, 18,t) = z.";
        String typed = "f(7, 18, t) = f(3, 18, t) = z.";
        var bytes = PublicPreprintTest.stamped("2401.12345v2", QUOTE + ".\n" + exact);
        var data = audit("本轮初核", PREPRINT);
        ((ObjectNode) data.at("/rows/1")).put("claim", claim).put("locator", "PDF p.1").put("quote", typed);
        String initial = """
                {"status":"INCOMPLETE","summary":"初核已完成，仍需独立盲核及对照。","quote":"初核已完成",
                 "gaps":["仍需独立盲核及对照。"],"data":%s}
                """.formatted(data);
        var reached = new CompletableFuture<Void>();
        var paused = new CompletableFuture<Void>();
        Runnable waitForPause = () -> {
            reached.complete(null);
            paused.orTimeout(120, TimeUnit.SECONDS).join();
        };
        var order = new ArrayList<String>();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                return fail("Expected an observed initial audit");
            }
            @Override public Response sendObserved(UUID request, Message message, boolean search,
                                                   boolean independent, int step) throws IOException {
                order.add(search ? "initial" : "repair");
                assertEquals(6, step);
                assertTrue(search);
                assertFalse(independent);
                assertEquals(book.run(id).orElseThrow().pending().calls().coordinator(), request);
                return new Response(initial, List.of(PREPRINT, PREPRINT + "/history"));
            }
            @Override public Optional<ResearchPilot.Preprints> preprints() {
                return Optional.of((origin, active) -> {
                    assertEquals(PREPRINT, origin);
                    assertTrue(active.getAsBoolean());
                    order.add("download");
                    if (at == PauseAt.FETCHING) {
                        waitForPause.run();
                        assertFalse(active.getAsBoolean());
                    }
                    return Optional.of(PublicPreprint.verify(origin, bytes));
                });
            }
        };
        ResearchRun held, settled;
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(6, new ReferenceStage()), progress -> {
            if (at == PauseAt.REGISTERED && progress.activity().startsWith("已登记 R1 的公开原文")) waitForPause.run();
        })) {
            var done = pilot.start(ready, 70, revision, channel).toCompletableFuture();
            try {
                CompletableFuture.anyOf(reached, done).get(120, TimeUnit.SECONDS);
                assertFalse(done.isDone(), "Audit ended before " + at);
                held = pilot.change(id, ResearchRun::pause);
                assertEquals(ResearchRun.Status.PAUSED, held.status());
                assertNotNull(held.pending());
                assertEquals(ready.total(), held.total());
            } finally {
                paused.complete(null);
            }
            settled = done.get(120, TimeUnit.SECONDS);
        }
        assertEquals(List.of("initial", "download"), order);
        var reopened = new Notebook(home, profile);
        var saved = reopened.run(id).orElseThrow();
        assertEquals(settled, saved);
        assertEquals(ResearchRun.Status.PAUSED, saved.status());
        assertEquals(6, saved.step());
        assertNull(saved.pending());
        assertEquals(ready.total() + 1, saved.total());
        var event = saved.history().getLast();
        assertEquals(ResearchRun.Action.BLOCK, event.action());
        assertEquals(held.pending(), event.attempt());
        var report = event.report();
        assertEquals(held.finish(held.pending().id(), report), saved);
        assertEquals("初核已完成，仍需独立盲核及对照。", report.reply());
        assertEquals("初核已完成", report.quote());
        assertEquals("仍需独立盲核及对照。", report.unresolved().getFirst());
        assertTrue(report.localGaps().stream().anyMatch(gap -> gap.contains("回复仅供核对")));
        assertTrue(report.receipts().isEmpty());
        assertTrue(reopened.store().readEvidence(id, ReferenceStageArchive.path(event.attempt().id())).isEmpty());
        assertEquals(revision, Stage.revisionOf(reopened, id));
        if (at == PauseAt.FETCHING) {
            assertEquals(SourceDesk.Availability.MISSING, SourceDesk.probe(reopened, id, 1, profile, PREPRINT));
        } else {
            assertEquals("sha256:" + ReferenceStageInventory.sha(bytes) + "#page=1",
                    SourceDesk.matchQuote(reopened, id, 1, profile, PREPRINT, exact, 1).orElseThrow());
            assertTrue(SourceDesk.matchQuote(reopened, id, 1, profile, PREPRINT, typed, 1).isEmpty());
        }
    }
}
