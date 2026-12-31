package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueAutomation;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueDesk;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class JournalChoiceConflictTest {
    private static ResearchRun surveyReady(Notebook book, String id, String revision) throws Exception {
        var opening = book.run(id).orElseThrow().dispatch(revision, "opening");
        var receipts = StepReport.required(1).stream()
                .map(check -> new StepReport.Receipt(check, revision, "fixture", "synthetic")).toList();
        return book.saveRun(id, opening.finish(opening.pending().id(), new StepReport(revision, "初稿完成",
                StepReport.Meaning.COMPLETE, "初稿完成", List.of(), receipts)));
    }

    @Test void oneResearchedWritingReferenceReachesOptimizationWithoutAReservation(@TempDir Path profile) throws Exception {
        Path home = Path.of(".");
        var book = new Notebook(home, profile, profile.resolve("collection"));
        String id = book.start(book.topics().add("Finite trees", "Is a path unique?").id(), "stable").id();
        book.saveDraft(id, "Trees", "A tree has a unique path between any two vertices.");
        String revision = Stage.revisionOf(book, id);
        var ready = surveyReady(book, id, revision);
        var data = JournalStageTest.sample();
        data.withArray("routes").remove(2);
        data.withArray("routes").remove(1);
        var row = (ObjectNode) data.at("/routes/0");
        row.remove(List.of("名额", "名额来源", "AI披露", "AI披露来源"));
        row.put("可预留", "否");
        data.putObject("selfCheck").put("policy", true).put("cost", true).put("fit", true);
        var channel = new ResearchPilot.Channel() {
            int surveys;
            int optimizations;
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                assertFalse(independent);
                assertTrue(search);
                if (step == 2) {
                    assertEquals(1, ++surveys);
                    return """
                            {"status":"COMPLETE","summary":"选刊完成。Example 1 可作写作参考，投稿前仍需核对名额与披露要求。",
                             "quote":"选刊完成。","gaps":[],"data":%s}
                            """.formatted(data);
                }
                assertEquals(3, step);
                assertEquals(1, ++optimizations);
                assertTrue(message.input().contains("Example 1"));
                return """
                        {"status":"BLOCKED","summary":"测试在优化阶段停止。","quote":"测试在优化阶段停止。","gaps":["是否变更研究方向？"],"data":{"playerDecision":"TARGET"}}
                        """;
            }
        };
        try (var pilot = new ResearchPilot(book, home, profile, 1,
                Map.of(2, new JournalStage(), 3, new OptimizeStage()), ignored -> {})) {
            var result = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertEquals(1, channel.surveys);
            assertEquals(1, channel.optimizations);
            assertEquals(3, result.step());
            assertTrue(result.history().stream().anyMatch(e -> e.step() == 2 && e.action() == ResearchRun.Action.PASS));
            assertTrue(new VenueAutomation(book, id, 1, home, profile).registered().isEmpty());
        }
    }

    @Test void retryMissingEvidenceButWaitForThePlayerWhenTheirRouteIsFull(@TempDir Path profile) throws Exception {
        Path home = Path.of(".");
        var book = new Notebook(home, profile, profile.resolve("collection"));
        var card = book.topics().add("Finite trees", "Is a path unique?");
        String id = book.start(card.id(), "stable", 3).id();
        book.saveDraft(id, "Trees", "A tree has a unique path between any two vertices.");
        String revision = Stage.revisionOf(book, id);
        var ready = surveyReady(book, id, revision);

        var form = new StringBuilder(VenueDesk.template(book, id, 1, home, profile).lines().findFirst().orElseThrow())
                .append("\n首投=Example 2 | regular\n实际AI辅助=研究和写作\n费用偏好=优先免费\n要求开放获取=否\n已付=0\n[期刊]\n");
        var rows = JournalStage.routes(JournalStageTest.sample(), null);
        JournalStage.deskRows(rows).get(1).forEach((key, value) ->
                form.append(key).append('=').append(value).append('\n'));
        assertTrue(VenueDesk.save(book, id, 1, home, profile, form.toString()).contains("玩家指定"));
        var slot = new VenueAutomation(book, id, 1, home, profile).registered().orElseThrow();
        var channel = new ResearchPilot.Channel() {
            int calls;
            @Override public boolean valid() { return true; }
            @Override public String send(UUID request, Message message, boolean search, boolean independent, int step) {
                assertTrue(search);
                assertFalse(independent);
                assertEquals(2, step);
                var data = JournalStageTest.sample();
                var chosen = (ObjectNode) data.at("/routes/1");
                if (++calls == 1) {
                    chosen.remove("名额来源");
                    return """
                            {"status":"INCOMPLETE","summary":"名额来源待查","quote":"名额来源待查",
                             "gaps":["名额来源待查"],"data":%s}
                            """.formatted(data);
                }
                chosen.put("名额", "0");
                data.putObject("selfCheck").put("policy", true).put("cost", true).put("fit", true);
                return """
                        {"status":"COMPLETE","summary":"选刊完成","quote":"选刊完成","gaps":[],"data":%s}
                        """.formatted(data);
            }
        };
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(2, new JournalStage()), ignored -> {})) {
            var result = pilot.start(ready, 70, revision, channel).toCompletableFuture().get(60, TimeUnit.SECONDS);
            assertEquals(2, channel.calls, () -> result.status() + " " + result.gaps());
            assertEquals(2, result.used());
            assertEquals(List.of(ResearchRun.Action.RETRY, ResearchRun.Action.BLOCK), result.history().stream()
                    .filter(event -> event.step() == 2 && event.report() != null).map(ResearchRun.Event::action).toList());
            assertEquals(ResearchRun.Status.BLOCKED, result.status());
            assertEquals(ResearchRun.Action.BLOCK, result.history().getLast().action());
            assertTrue(result.gaps().stream().anyMatch(gap -> gap.contains("指定")));
            assertEquals(result, book.run(id).orElseThrow());
        }
        assertEquals(slot, new VenueAutomation(book, id, 1, home, profile).registered().orElseThrow());
        assertTrue(book.store().readEvidence(id, JournalStage.FILE).isEmpty());
        assertTrue(book.store().readEvidence(id, JournalSearchReport.FILE).isEmpty());
    }
}
