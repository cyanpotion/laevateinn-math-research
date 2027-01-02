package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioWatchPageTest {
    private static final Map<String, String> ACTIONS = Map.of(
            "watch_settings", "设置范围", "watch_check", "现在检查", "watch_history", "查看记录");
    @TempDir Path home;

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void bothEntryPointsReturnToTheOriginWithoutEnablingScheduledRequests(boolean hasPreferences) throws IOException {
        if (hasPreferences) new StudioExecution(home.resolve("profile")).saveAll(StudioExecution.Mode.DIRECT);
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            press(room, "settings");
            checkReturn(room, "返回研究设置");
            room.notebook.store().create("example", "A paper");
            room.notebook.store().saveDraft("example", "A saved draft", null);
            press(room, "library", "book_0", "paper_tools");
            assertEquals(ResearchSession.Screen.PAPER_TOOLS, room.screen);
            checkReturn(room, "返回论文工具");
            assertFalse(room.watch.due(java.time.Instant.now()));
        }
    }

    private static void checkReturn(ResearchSession room, String caption) throws IOException {
        var origin = room.screen;
        press(room, "literature_watch");
        var view = paint(room);
        var back = view.find("watch_back");
        assertFalse(back.nativeOnly());
        var expected = new StudioCanvas();
        expected.g = expected.frame.createGraphics();
        try {
            expected.button(back.id(), caption, back.x(), back.y(), back.w(), back.h(), false, false);
        } finally {
            expected.g.dispose();
        }
        assertArrayEquals(pixels(expected, back), pixels(view, back), caption);
        press(room, "watch_back");
        assertEquals(origin, room.screen);
    }

    @Test void foregroundTasksExplainTheLockAndKeepTheThreeLabelsInPlace() throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            press(room, "settings", "literature_watch");
            var idle = paint(room);
            assertTrue(StudioWatchPage.intro(room).contains("默认关闭"));
            room.progress = "正在处理";
            assertTrue(StudioWatchPage.intro(room).contains("任务结束后"));
            assertFalse(StudioWatchPage.intro(room).contains("对话"));
            checkDisabled(room, idle);
            room.progress = "";
            assertEquals(idle.controls, paint(room).controls);
        }
    }

    @Test void switchingLanguagesRefreshesTheWatchIntroAndSavedStatus() throws IOException {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            press(room, "settings", "language", "literature_watch");
            var texts = room.language.texts();
            assertEquals("en", texts.language());
            assertEquals(texts.get("ui.watchPage.fromSettings"), StudioWatchPage.intro(room));
            assertEquals(texts.get("ui.watchPage.verifySources"), room.watchNote());
            paint(room);
            room.progress = "busy";
            assertEquals(texts.get("ui.watchPage.busyTask"), StudioWatchPage.intro(room));
            paint(room);
            room.progress = "";
            room.watchChanged();
            assertEquals(texts.get("ui.watchPage.settingsChanged"), room.watchNote());
            assertTrue(texts.format("ui.watchPage.pending", "count", 1).contains("1 unread update "));
            assertTrue(texts.format("ui.watchPage.pending", "count", 2).contains("2 unread updates "));
            press(room, "watch_back", "language", "literature_watch");
            assertEquals("zh-CN", texts.language());
            assertTrue(room.watchNote().contains("下次检查"));
            assertTrue(texts.format("ui.watchPage.pending", "count", 2).contains("2 项"));
        }
    }

    private static void checkDisabled(ResearchSession room, StudioCanvas idle) throws IOException {
        var busy = paint(room);
        assertEquals(idle.find("watch_back"), busy.find("watch_back"));
        var expected = new StudioCanvas();
        expected.g = expected.frame.createGraphics();
        try {
            for (var action : ACTIONS.entrySet()) {
                var box = idle.find(action.getKey());
                assertTrue(box.nativeOnly());
                assertNull(busy.find(box.id()));
                int x = box.x() + box.w() / 2, y = box.y() + box.h() / 2;
                assertEquals("", busy.hit(x, y), box.id());
                assertThrows(IllegalArgumentException.class, () -> press(room, box.id()));
                room.input("ui_click", JSON.createObjectNode().put("x", x).put("y", y));
                assertEquals(ResearchSession.Screen.LITERATURE_WATCH, room.screen);
                expected.disabledButton(action.getValue(), box.x(), box.y(), box.w(), box.h());
                assertArrayEquals(pixels(expected, box), pixels(busy, box), box.id());
            }
        } finally {
            expected.g.dispose();
        }
    }

    private static int[] pixels(StudioCanvas view, StudioCanvas.Control b) {
        return view.frame.getRGB(b.x(), b.y(), b.w(), b.h(), null, 0, b.w());
    }

    private static void press(ResearchSession room, String... ids) {
        for (String id : ids) room.execute("press", JSON.createObjectNode().put("id", id));
    }

    private static StudioCanvas paint(ResearchSession room) throws IOException {
        var c = new StudioCanvas();
        c.language = room.language;
        c.g = c.frame.createGraphics();
        try {
            StudioWatchPage.paint(c, room);
            assertTrue(c.width(StudioWatchPage.intro(room), 19) <= 736);
        } finally {
            c.g.dispose();
        }
        return c;
    }
}
