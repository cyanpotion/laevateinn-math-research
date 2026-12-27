package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioGoalStartTest {
    private static final class Capture implements ResearchPilot.Channel {
        private Message request;

        @Override public boolean valid() { return true; }

        @Override public String send(UUID id, Message message, boolean search, boolean independent, int step) {
            request = message;
            return """
                    {"status":"INCOMPLETE","summary":"待核对。","quote":"待核对。","gaps":["核对原文"],"data":{}}
                    """;
        }
    }

    @Test void optimizationStartsWithThisPapersDefaultOrExactEndpoint(@TempDir Path home) throws Exception {
        var profile = home.resolve("player");
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"3":["guide.md"]}}
                """);
        Files.writeString(rules.resolve("guide.md"), "Synthetic optimization rule.");
        var book = new Notebook(home, profile);
        var card = book.topics().add("Trees", "Count leaves");
        String id = book.start(card.id(), "stable", 1).id();
        var other = book.topics().add("Graphs", "Count edges");
        var revision = Stage.revisionOf(book, id);
        var run = book.run(id).orElseThrow();
        for (int step = 1; step <= 2; step++) {
            var pending = run.dispatch(revision, "rules");
            run = pending.finish(pending.pending().id(), StepReport.unverified(revision, "待核对。")).skip();
        }
        run = book.saveRun(id, run);

        var stage = new Stage() {
            @Override public String format(boolean independent) { return "data 中提供本轮材料。"; }
            @Override public Evidence apply(Context context, Answer main, Answer blind) {
                return Evidence.missing(context, "待核对。");
            }
        };
        try (var pilot = new ResearchPilot(book, home, profile, 1, Map.of(3, stage), ignored -> {})) {
            for (int expected : List.of(70, 0, 100)) {
                if (expected != 70) {
                    StudioGoal.save(profile, id, expected + "%");
                    run = book.saveRun(id, run.extend());
                }
                var capture = new Capture();
                run = pilot.start(run, StudioGoal.target(profile, id), revision, capture)
                        .toCompletableFuture().get(30, TimeUnit.SECONDS);
                assertEquals(ResearchRun.Status.LIMIT, run.status());
                assertEquals(3, run.step());
                assertNotNull(capture.request);
                var value = JSON.readTree(capture.request.input()).path("目标录用概率百分比");
                assertTrue(value.isIntegralNumber());
                assertEquals(expected, value.intValue());
                assertTrue(capture.request.instructions().contains("本篇设定的 " + expected + "% 录用目标"));
                assertEquals(70, StudioGoal.target(profile, Notebook.paperId(other)));
            }
        }
    }
}
