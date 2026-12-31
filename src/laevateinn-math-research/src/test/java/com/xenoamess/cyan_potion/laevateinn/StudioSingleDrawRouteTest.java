package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioSingleDrawRouteTest {
    private record Prompt(String title, String text, Consumer<String> accept) {}

    @Test void longModelKeepsDirectRouteAndRequiredSearchInThePinnedPreview(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        // The paper workflow's retry limit must never multiply a draw's search budget.
        StudioSchedule.INITIAL.save(profile, new StudioSchedule(1, 9).template());
        new StudioExecution(profile).save(StudioExecution.Feature.DRAW, StudioExecution.Mode.DIRECT);
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        try (var room = new ResearchSession(home, profile, false, advisor)) {
            room.accounts.refresh.close();
            advisor.login(advisor.addAccount("单抽预览"));
            assertTrue(advisor.followPriority());
            String slug = "research-" + "long".repeat(300) + "-end";
            advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model(slug, "Test", List.of("xhigh"))));
            advisor.select(slug, "xhigh");
            var prompts = new ArrayList<Prompt>();
            room.editor = (title, initial, accept) -> prompts.add(new Prompt(title, initial, accept));
            room.execute("press", JSON.createObjectNode().put("id", "pool"));
            room.execute("press", JSON.createObjectNode().put("id", "deck_draw"));
            var single = room.state().path("controls").valueStream()
                    .filter(c -> "draw_1".equals(c.path("id").asText())).findFirst().orElseThrow();
            assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", single.path("x").asInt())
                    .put("y", single.path("y").asInt())).path("ok").asBoolean());
            prompts.removeFirst().accept().accept("图论");

            var preview = prompts.getFirst();
            assertTrue(preview.title().contains(slug + " · xhigh · 内置公共规范"));
            assertFalse(preview.title().contains("Codex"));
            assertTrue(preview.text().contains("目标 1 张，先检索整批，仅补查失败的原题，每题一次，不重复抽卡。"));
            assertTrue(preview.text().contains("单抽也可收录 0 张或多张"));
            assertFalse(preview.text().contains("单抽最多收录 1 张"));
            assertFalse(preview.text().contains("最多再检索"));
            assertFalse(preview.text().contains("Responses 直连"));
            assertFalse(room.drawing());

            var canvas = new StudioCanvas();
            canvas.g = canvas.frame.createGraphics();
            try {
                var rows = StudioTransferPanel.wrap(canvas.metrics(18), preview.title());
                assertEquals(preview.title(), String.join("", rows));
                String pinnedTitle = String.join("", rows.subList(0, 2));
                assertTrue(pinnedTitle.contains("整批检索一次，每题仅补查一次，不补抽"));
                assertTrue(pinnedTitle.contains("补查另计用量"));
                assertTrue(pinnedTitle.contains("Responses 直连 · 必须进行网页检索"));
                var panel = new StudioApprovalPanel("抽取选题", preview.title(), preview.text(), false);
                panel.paint(canvas);
                assertNotNull(canvas.find("approval_next"));
                int[] pinned = canvas.frame.getRGB(78, 181, 766, 66, null, 0, 766);
                panel.turn(1);
                panel.paint(canvas);
                assertNotNull(canvas.find("approval_back"));
                assertArrayEquals(pinned, canvas.frame.getRGB(78, 181, 766, 66, null, 0, 766));
            } finally {
                canvas.g.dispose();
            }
        }
    }
}
