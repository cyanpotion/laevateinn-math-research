package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.OpeningStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.texbuild.TexCompiler;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@Timeout(120)
final class StudioPriorHistoryTest {
    @TempDir Path home;

    @Test void openingComparisonRemainsReadableFromResearchHistoryAfterJournalSelection() throws Exception {
        assumeTrue(TexCompiler.available(), "A supported local TeX installation is required.");
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["start.md"],"2":["journal.md"]}}
                """);
        Files.writeString(rules.resolve("start.md"), "Check prior work.");
        Files.writeString(rules.resolve("journal.md"), "项目内同刊在投与已明确的投稿计划合计最多1篇，优先空刊。");
        var book = new Notebook(home, home.resolve("player"), home.resolve("researches"));
        var card = book.topics().add("Paths", "What is the degree sum on a finite path?");
        var id = book.startReviewed(card, "stable", 10, Notebook.Harness.DIRECT).id();
        complete(book, id, new OpeningStage(), opening(),
                List.of("https://example.org/paper/2?tracking=ignored", "https://example.org/other"));
        var first = timeline(book, id, 2);
        int start = first.indexOf("第 1 步 · 开题与前作对照");
        int end = first.indexOf("第 2 步 · 选刊来源对照");
        assertTrue(start >= 0 && end > start, first);
        String comparison = first.substring(start, end);
        for (int n = 1; n <= 3; n++) {
            String status = n == 2 ? "匹配（检索页 1）" : "无匹配";
            assertTrue(comparison.contains("[" + n + "] A. Example, Path counts " + n + " (2024)."
                    + "\nhttps://example.org/paper/" + n + "\n检索页对照 " + status), comparison);
        }
        assertTrue(comparison.contains("未匹配编号 [1]、[3]"), comparison);
        assertTrue(comparison.contains("原文及引用仍需核实"));
        assertFalse(comparison.contains("tracking"));

        complete(book, id, new JournalStage(), StudioSearchHistoryTest.sample(),
                List.of("https://synthetic.invalid/cost"));
        String second = timeline(book, id, 3);
        assertTrue(second.contains(comparison), second);
        assertTrue(second.contains("费用来源 · 列出此页"), second);
        assertTrue(second.contains("不等于核实全文"));
    }

    private static ObjectNode opening() {
        var data = JSON.createObjectNode().put("channels", "合成资料目录").put("terms", "path counts")
                .put("limits", "仅本机合成样本").put("title", "Incidences on Paths").put("body", """
                        # Abstract
                        We count incidences on finite paths.

                        # Introduction
                        The edge counts for paths motivate this question [1][2][3].

                        # Counting incidences
                        Theorem 1. The degree sum of a path on $n$ vertices is $2(n-1)$.

                        Proof. Each of the $n-1$ consecutive pairs contributes two incidences.
                        Every incidence arises from one such pair, giving the formula.
                        """);
        var prior = data.putArray("prior");
        for (int n = 1; n <= 3; n++) {
            prior.addObject().put("reference", "A. Example, Path counts " + n + " (2024).")
                    .put("url", "https://example.org/paper/" + n).put("locator", "p. 3, Theorem " + n)
                    .put("assumptions", "有限路径").put("result", "边数等于顶点数减一")
                    .put("comparison", "另行核算度数之和").put("relation", "partial");
        }
        return data;
    }

    private void complete(Notebook book, String id, Stage stage, ObjectNode data, List<String> pages) throws Exception {
        var revision = Stage.revisionOf(book, id);
        var current = book.run(id).orElseThrow();
        var rules = book.rules().snapshot(current.step(), RuleLoader.Role.COORDINATOR);
        var run = book.saveRun(id, current.dispatch(revision, rules.digest()));
        var context = new Stage.Context(book, home, home.resolve("player"), run,
                book.store().open(id).versions().size(), 70, revision);
        var now = Instant.now();
        var answer = new Stage.Answer(data, "synthetic-" + run.step(), true, now, now, false,
                StepReport.Meaning.COMPLETE, pages, null, null, true);
        var evidence = stage.apply(context, answer, null);
        assertTrue(evidence.gaps().isEmpty(), evidence.gaps().toString());
        var report = new StepReport(evidence.revision(), "已完成。", answer.meaning(), "已完成。",
                evidence.gaps(), evidence.receipts());
        book.saveRun(id, run.finish(run.pending().id(), context.currentRevision(), report));
    }

    private String timeline(Notebook book, String id, int nextStep) throws Exception {
        var before = book.run(id).orElseThrow();
        assertEquals(nextStep, before.step());
        var profile = home.resolve("player");
        var advisor = SyntheticAdvisor.open(home, profile, (owner, browser) -> fail("Unexpected login"));
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            var origin = nextStep == 2 ? ResearchSession.Screen.RESEARCH : ResearchSession.Screen.PAPER_TOOLS;
            for (var action : List.of("library", "book_0", nextStep == 2 ? "research_record" : "paper_tools")) {
                press(room, action);
            }
            assertEquals(origin, room.screen);
            press(room, "timeline");
            while (!room.progress.isEmpty()) {
                room.tick();
                Thread.sleep(5);
            }
            assertEquals(ResearchSession.Screen.REPORT, room.screen, room.message);
            assertEquals("研究历程", room.reportTitle);
            String report = room.report;
            while (room.state().path("controls").valueStream().anyMatch(c -> c.path("id").asText().equals("report_next"))) {
                int previous = room.reportPage;
                press(room, "report_next");
                assertEquals(previous + 1, room.reportPage);
            }
            assertTrue((room.reportPage + 1) * StudioOpeningPages.ROWS >= report.lines().count());
            press(room, "report_close");
            assertEquals(origin, room.screen);
            assertEquals(before, book.run(id).orElseThrow());
            return report;
        }
    }

    private static void press(ResearchSession room, String id) {
        assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }
}
