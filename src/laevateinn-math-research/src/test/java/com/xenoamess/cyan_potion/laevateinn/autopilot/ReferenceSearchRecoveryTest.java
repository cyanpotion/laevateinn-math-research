package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.AuditJourneyTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ReferenceSearchRecoveryTest {
    @Test void missingBlindSourceRetriesOnlyTheBlindAuditAndFinalOpinionNeedsNoSearch(@TempDir Path home)
            throws Exception {
        assumeTrue(TexCompiler.available());
        copyRules(home, 5);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Trees", "What happens on one vertex?").id(), "", 3).id();
        book.saveArticle(id, 0, "Trees", FIRST + "\n" + SECOND + "\n# References\n[1] " + CITATION + " " + ORIGIN);
        registerSource(book, id, 1, home, profile);
        String revision = Stage.revisionOf(book, id);
        var ready = book.saveRun(id, afterProofSkip(id, revision, 3));
        var script = new Script(book, id, 1, home, profile);
        var channel = new ResearchPilot.Channel() {
            UUID missing, repeated, opinion;

            @Override public boolean valid() { return true; }
            @Override public ResearchPilot.Response sendObserved(UUID request, Message message, boolean search,
                                                                  boolean independent, int step) throws IOException {
                return new ResearchPilot.Response(send(request, message, search, independent, step),
                        search ? List.of(ORIGIN) : List.of());
            }

            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step)
                    throws IOException {
                var pending = book.run(id).orElseThrow().pending();
                if (step != 6 || pending.number() == 1)
                    return script.send(request, message, search, independent, step);
                var calls = pending.calls();
                if (request.equals(calls.independent())) {
                    assertTrue(independent && search);
                    assertFalse(message.input().contains("初核独有的检索笔记"));
                    assertFalse(message.instructions().contains("独立复核缺少可核对的网页来源"));
                    if (missing == null) {
                        missing = request;
                        throw Unavailable.accepted(Unavailable.Issue.NO_SOURCE);
                    }
                    assertNull(repeated);
                    repeated = request;
                } else if (request.equals(calls.coordinator())) {
                    assertNotNull(repeated, "缺少来源后应保留封存初核表并先重做盲核");
                    assertTrue(search && !independent);
                    assertTrue(message.instructions().contains("独立复核缺少可核对的网页来源"));
                    assertTrue(message.instructions().contains("完整 HTTPS"));
                    assertTrue(message.input().contains("初核独有的检索笔记"));
                    assertTrue(message.input().contains("新盲核依据"));
                } else {
                    assertTrue(independent);
                    assertFalse(search);
                    assertNull(opinion);
                    opinion = request;
                    return ReferenceVerdictTest.pass(message.input());
                }
                return """
                        {"status":"COMPLETE","summary":"已完成全文引用核验。","quote":"已完成全文引用核验",
                         "gaps":[],"data":%s}
                        """.formatted(independent ? audit("新盲核依据", ORIGIN) : compare());
            }
        };
        var stages = Map.<Integer, Stage>of(5, new ReviewStage(), 6, new ReferenceStage(), 7, new LessonsStage());
        ResearchRun result;
        try (var pilot = new ResearchPilot(book, home, profile, 1, stages, ignored -> {})) {
            result = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(180, TimeUnit.SECONDS);
        }
        var attempts = result.history().stream().filter(e -> e.step() == 6 && e.report() != null).toList();
        assertEquals(List.of(Action.RETRY, Action.RETRY, Action.PASS),
                attempts.stream().map(ResearchRun.Event::action).toList(), result.gaps()::toString);
        assertTrue(attempts.get(1).gaps().stream().anyMatch(gap -> gap.contains("缺少可核对的网页来源")));
        assertTrue(attempts.get(1).report().receipts().isEmpty());
        assertNotEquals(channel.missing, channel.repeated);
        var passed = attempts.getLast();
        var archive = ReferenceStage.verifiedPublication(new Notebook(home, profile), id, passed);
        assertEquals(attempts.getFirst().attempt().id(), archive.comparison().path("initialAttempt").textValue());
        assertEquals(channel.repeated.toString(), archive.comparison().at("/blind/session").textValue());
        var receipt = passed.report().receipts().getLast();
        assertEquals(StepReport.Check.MODEL_OPINION, receipt.check());
        assertEquals(channel.opinion.toString(), receipt.source());
        assertEquals(ResearchRun.Status.SHELVED, result.status(), result.gaps()::toString);
    }
}
