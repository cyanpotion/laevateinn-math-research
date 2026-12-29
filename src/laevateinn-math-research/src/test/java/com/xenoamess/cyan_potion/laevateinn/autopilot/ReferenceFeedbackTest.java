package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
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

class ReferenceFeedbackTest {
    @Test void partialInitialAuditCarriesTheCompletedRowAndBothDiagnosesIntoTheNextSearch(@TempDir Path home)
            throws Exception {
        assumeTrue(TexCompiler.available());
        copyRules(home, 6);
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Trees", "What happens on one vertex?").id(), "", 2).id();
        book.saveArticle(id, 0, "Trees", FIRST + "\n" + SECOND + "\n# References\n[1] " + CITATION + " " + ORIGIN);
        registerSource(book, id, 1, home, profile);
        String revision = Stage.revisionOf(book, id);
        var run = afterProofSkip(id, revision, 2);
        while (run.status() == ResearchRun.Status.READY) {
            run = run.dispatch(revision, "fixture");
            run = run.finish(run.pending().id(), StepReport.unverified(revision, "未审阅"));
        }
        var ready = book.saveRun(id, run.skip());

        String gap = "C1 尚缺单顶点情形与定义的逐项对照。";
        String page = "https://example.invalid/trees/corrections-2025";
        var partial = audit("首轮已查明 R1 的勘误记录", ORIGIN);
        ((ArrayNode) partial.required("rows")).remove(1);
        partial.withArray("pending").add("C1");
        String first = """
                {"status":"INCOMPLETE","summary":"已核书目，正文待查。","quote":"正文待查",
                 "gaps":["%s"],"data":%s}
                """.formatted(gap, partial).strip();
        var channel = new ResearchPilot.Channel() {
            @Override public boolean valid() { return true; }
            @Override public boolean workspaces() { return true; }
            @Override public void remember(int step, UUID request, String current, String text, String evidence)
                    throws IOException {
                StageHistory.append(profile, id, step, "fixture", "offline", request.toString(), current, text, evidence);
            }
            @Override public StageHistory.Transcript priorContext(int step) throws IOException {
                return StageHistory.indexed(profile, id, step, "fixture", "offline");
            }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                throw new AssertionError("补齐初核表前不应派盲核或只修格式");
            }
            @Override public ResearchPilot.Response coordinate(UUID request, Message message, boolean search, int step,
                                                               String current, boolean proofFiles) throws IOException {
                assertEquals(6, step);
                assertTrue(search);
                assertEquals(revision, current);
                var pending = book.run(id).orElseThrow().pending();
                assertEquals(pending.calls().coordinator(), request);
                if (pending.number() == 1) return new ResearchPilot.Response(first, List.of(page));

                assertEquals(2, pending.number());
                String input = message.input();
                assertTrue(input.contains(FIRST));
                assertTrue(input.contains("冻结稿引文索引"));
                assertTrue(input.contains("I1-C1-PENDING"));
                assertFalse(input.contains(ReferenceStage.SEALED_TABLE));
                assertTrue(input.contains(first));
                // The workspace preview must surface the actionable gap as well as the local coverage failure.
                String feedback = priorContext(step).feedback(input, current);
                assertTrue(feedback.contains(gap), feedback);
                assertTrue(feedback.contains("核验表须逐行覆盖所有书目和引文"), feedback);
                assertTrue(feedback.contains(page), feedback);
                return new ResearchPilot.Response("""
                        {"status":"INCOMPLETE","summary":"初核表已补齐，等待盲核。","quote":"等待盲核",
                         "gaps":[],"data":%s}
                        """.formatted(audit("第二轮重新核对书目和正文", ORIGIN)), List.of(ORIGIN));
            }
        };
        ResearchRun result;
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(6, new ReferenceStage()), ignored -> {})) {
            result = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
        }
        var rounds = result.history().stream().filter(e -> e.step() == 6 && e.report() != null).toList();
        assertEquals(2, rounds.size(), result.gaps()::toString);
        assertEquals(ResearchRun.Action.RETRY, rounds.getFirst().action());
        assertFalse(rounds.getFirst().report().receipts().stream().anyMatch(r -> r.check() == StepReport.Check.INITIAL));
        assertTrue(rounds.getLast().report().receipts().stream().anyMatch(r -> r.check() == StepReport.Check.INITIAL),
                result.gaps()::toString);
        assertEquals(6, result.step());
    }
}
