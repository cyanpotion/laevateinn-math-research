package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioExecution.Feature;
import com.xenoamess.cyan_potion.laevateinn.StudioExecution.Mode;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.awt.Rectangle;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioExecutionPageTest {
    @TempDir Path home;

    private ResearchSession open() throws IOException {
        var profile = home.resolve("profile");
        return new ResearchSession(home, profile, false, SyntheticAdvisor.open(home, profile, 0));
    }

    private static void click(ResearchSession s, String... ids) {
        for (String id : ids) {
            var button = s.state().path("controls").valueStream().filter(b -> id.equals(b.path("id").asText()))
                    .findFirst().orElseThrow(() -> new AssertionError(id + " " + s.message));
            int x = button.path("x").asInt(), y = button.path("y").asInt();
            assertTrue(s.input("ui_click", JSON.createObjectNode().put("x", x).put("y", y)).path("ok").asBoolean(),
                    () -> id + " " + s.message);
            s.nativeRelease(x, y);
            s.tick();
        }
    }

    @Test void localChoicesPersistIndependentlyAndCodexNeverSilentlyFallsBack() throws IOException {
        try (var s = open()) {
            click(s, "settings");
            assertThrows(IllegalArgumentException.class,
                    () -> s.execute("press", JSON.createObjectNode().put("id", "execution_settings")));
            assertFalse(s.executionOpen);
            click(s, "execution_settings");
            assertTrue(s.executionOpen);
            assertFalse(Files.exists(home.resolve("profile/execution/debug-modes.tsv")));
            for (var feature : Feature.values()) assertEquals(Mode.CODEX, s.execution.mode(feature));
            assertThrows(IllegalArgumentException.class,
                    () -> s.execute("press", JSON.createObjectNode().put("id", "execution_all_direct")));
            click(s, "execution_research_direct");
            for (var feature : List.of(Feature.ADVICE, Feature.DISCUSSION, Feature.RESEARCH))
                assertEquals(Mode.DIRECT, s.execution.mode(feature));
            for (var feature : List.of(Feature.CHAT, Feature.DRAW, Feature.TEST))
                assertEquals(Mode.CODEX, s.execution.mode(feature));
            click(s, "execution_all_direct");
            for (var feature : Feature.values()) assertEquals(Mode.DIRECT, s.execution.mode(feature));
            click(s, "execution_draw_codex");
            assertTrue(s.message.contains("未安装 Codex"), () -> s.message);
            click(s, "execution_back");
            assertFalse(s.executionOpen);
            assertEquals(ResearchSession.Screen.SETTINGS, s.screen);
        }
        try (var s = open()) {
            for (var feature : Feature.values())
                assertEquals(feature == Feature.DRAW ? Mode.CODEX : Mode.DIRECT, s.execution.mode(feature));
            click(s, "settings", "execution_settings", "execution_all_codex");
            assertTrue(s.message.contains("未安装 Codex"), () -> s.message);
            assertTrue(s.message.contains("核对发行包是否完整"), () -> s.message);
            var saved = new StudioExecution(s.profile);
            for (var feature : Feature.values()) assertEquals(Mode.CODEX, saved.mode(feature));
            assertTrue(s.input("ui_key", JSON.createObjectNode().put("key", "ESCAPE")).path("ok").asBoolean());
            assertFalse(s.executionOpen);
            assertEquals(ResearchSession.Screen.SETTINGS, s.screen);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"zh-CN", "en"})
    void fourRowsAndBulkActionsHaveMatchingLocalTargetsAndMoveTheHighlight(String language) throws IOException {
        try (var s = open()) {
            assertTrue(s.language.texts().setLanguage(language));
            click(s, "settings", "execution_settings");
            var page = new StudioCanvas();
            page.paint(s);
            assertNull(page.find("execution_settings"));
            assertEquals(11, page.controls.stream().filter(b -> b.id().startsWith("execution_")).count());
            var panel = new Rectangle(58, 115, 807, 598);
            var areas = new ArrayList<Rectangle>();
            for (var button : page.controls) {
                if (!button.id().startsWith("execution_")) continue;
                assertTrue(button.nativeOnly(), button.id());
                var area = new Rectangle(button.x(), button.y(), button.w(), button.h());
                assertTrue(panel.contains(area), button.id());
                assertFalse(areas.stream().anyMatch(area::intersects), button.id());
                assertEquals(button.id(), page.hit((int) area.getCenterX(), (int) area.getCenterY()));
                areas.add(area);
            }
            for (String row : List.of("chat", "draw", "research", "test", "all")) {
                var left = page.find("execution_" + row + "_direct");
                var right = page.find("execution_" + row + "_codex");
                assertEquals(left.w(), right.w());
                assertEquals(left.h(), right.h());
                assertEquals(left.y(), right.y());
                assertTrue(left.x() + left.w() < right.x());
            }
            var direct = page.find("execution_chat_direct");
            var codex = page.find("execution_chat_codex");
            // Sample above the label. "Responses direct" spans most of the button width.
            int selected = page.frame.getRGB(codex.x() + 15, codex.y() + 7);
            int idle = page.frame.getRGB(direct.x() + 15, direct.y() + 7);
            assertNotEquals(selected, idle);
            click(s, direct.id());
            page.paint(s);
            assertEquals("en".equals(language) ? "Chat with Lævateinn · Responses direct selected."
                    : "和莱雯婷聊聊 · 已选择直连。", s.message);
            assertEquals(selected, page.frame.getRGB(direct.x() + 15, direct.y() + 7));
            assertEquals(idle, page.frame.getRGB(codex.x() + 15, codex.y() + 7));
            assertTrue(page.tr("ui.executionPage.directLimits").contains("en".equals(language)
                    ? "next turn" : "下一轮"));
            assertTrue(page.tr("ui.executionPage.failed").contains("en".equals(language)
                    ? "never switches" : "不会自动换通道"));
            assertEquals("en".equals(language) ? "Responses direct" : "Responses 直连",
                    page.tr("caption.chat.responsesDirectConnection"));
        }
    }

    @Test void changingTheProfileInAnotherWindowCannotBeOverwrittenByAnOpenPicker() throws IOException {
        try (var s = open()) {
            click(s, "settings", "execution_settings");
            new StudioExecution(s.profile).save(Feature.DRAW, Mode.DIRECT);
            click(s, "execution_all_direct");
            assertTrue(s.message.contains("已变化"));
            var latest = new StudioExecution(s.profile);
            assertEquals(Mode.DIRECT, latest.mode(Feature.DRAW));
            assertEquals(Mode.CODEX, latest.mode(Feature.CHAT));
            assertEquals(Mode.CODEX, s.execution.mode(Feature.CHAT));
        }
    }

    @Test void damagedSettingsCanBeInspectedButNeverOverwrittenByStaleInput() throws IOException {
        var file = home.resolve("profile/execution/debug-modes.tsv");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "truncated");
        try (var s = open()) {
            click(s, "settings", "execution_settings");
            assertTrue(s.execution.damaged());
            assertTrue(s.executionOpen);
            assertTrue(s.message.contains("损坏"));
            for (String id : List.of("execution_settings", "execution_all_direct", "execution_chat_direct"))
                assertThrows(IllegalArgumentException.class, () -> s.execute("press", JSON.createObjectNode().put("id", id)));
            var page = new StudioCanvas();
            page.paint(s);
            assertEquals(List.of("execution_back"), page.controls.stream().map(StudioCanvas.Control::id).toList());
            assertFalse(StudioExecutionPage.handle(s, "execution_all_direct"));
            for (var feature : Feature.values()) assertEquals(Mode.CODEX, s.execution.mode(feature));
            click(s, "execution_back");
            assertFalse(s.executionOpen);
        }
        assertEquals("truncated", Files.readString(file));
    }
}
