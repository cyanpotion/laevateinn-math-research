package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudioClockworkTest {
    private static final Rectangle PANEL = new Rectangle(58, 115, 807, 598);

    @Test
    void quietNoticeRespectsRestoredPreferencesAndTheCalendarRollover(@TempDir Path home) throws IOException {
        var legacy = StudioRoomOptions.save(home, "触碰=开\n动态光照=开\n按时问候=开\n");
        assertEquals("", StudioClockwork.greetingStatus(legacy, LocalTime.MIDNIGHT));
        String schedule = legacy.template().replace("安静时段=关", "安静时段=22:30-05:45");
        StudioRoomOptions.save(home, schedule);
        var restored = StudioRoomOptions.load(home);
        String regular = "每日 22:30–05:45 暂停问候";
        assertEquals(regular, StudioClockwork.greetingStatus(restored, LocalTime.of(22, 29, 59)));
        assertTrue(StudioClockwork.greetingStatus(restored, LocalTime.of(22, 30)).endsWith("明天 05:45"));
        assertTrue(StudioClockwork.greetingStatus(restored, LocalTime.MIDNIGHT).endsWith("今天 05:45"));
        assertEquals(regular, StudioClockwork.greetingStatus(restored, LocalTime.of(5, 45)));
        var off = StudioRoomOptions.save(home, schedule.replace("按时问候=开", "按时问候=关"));
        assertEquals("按时问候已关闭", StudioClockwork.greetingStatus(off, LocalTime.MIDNIGHT));
        assertEquals("按时问候已关闭", StudioClockwork.greetingStatus(off, LocalTime.NOON));
    }

    @Test
    void returningToTheWindowDuringABreakKeepsThePausedPaperPaused(@TempDir Path home) throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            s.execute("press", JSON.createObjectNode().put("id", "pool"));
            s.execute("add_topic", JSON.createObjectNode().put("title", "Tree paths").put("question", "Count paths"));
            s.execute("press", JSON.createObjectNode().put("id", "start"));
            s.execute("save_draft", JSON.createObjectNode().put("title", "Paths").put("body", "A path has two ends."));
            for (String id : List.of("pause", "room", "daily", "rest", "room", "daily")) {
                s.execute("press", JSON.createObjectNode().put("id", id));
            }
            assertEquals("PAUSED", s.state().path("status").asText());
            assertTrue(s.rest.resting());
            assertTrue(StudioClockwork.restStatus(s).contains("已暂停"));
            s.progress = "正在核对另一项任务";
            assertTrue(StudioClockwork.restStatus(s).contains("已暂停"));
            s.progress = "";
            s.execute("press", JSON.createObjectNode().put("id", "rest"));
            assertFalse(s.rest.resting());
            assertEquals("PAUSED", s.state().path("status").asText());
        }
    }

    @Test
    void touchTargetsFollowRoomOptionsAndQuietTimeWithoutBlockingNavigation(@TempDir Path home) throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var c = new StudioCanvas();
            s.screen = ResearchSession.Screen.ROOM;
            s.options = new StudioRoomOptions(true, false, false);
            var touches = Set.of("face", "clip", "greenbook", "bookmark");
            assertTrue(paint(c, s).containsAll(touches));
            assertEquals("face", c.hit(1002, 322));
            assertEquals("clip", c.hit(1090, 163));
            assertEquals("greenbook", c.hit(256, 654));
            assertEquals("bookmark", c.hit(1250, 745));

            s.paper = new Paper("p", "书页", home, List.of());
            s.rest.toggle();
            var quiet = paint(c, s);
            assertTrue(quiet.stream().noneMatch(touches::contains));
            assertTrue(quiet.containsAll(Set.of("daily", "last_page", "desk", "books", "notebook", "more")));
            s.rest.toggle();
            assertTrue(paint(c, s).containsAll(touches));
            s.options = new StudioRoomOptions(false, true, true);
            assertTrue(paint(c, s).stream().noneMatch(touches::contains));
        }
    }

    @Test
    void windowPagesKeepDistinctReturnAndPagingButtons(@TempDir Path home) throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var c = new StudioCanvas();
            s.paper = new Paper("p", "书页", home, List.of());
            s.reply = "回信";
            s.screen = ResearchSession.Screen.MORE;
            assertTrue(paint(c, s).contains("daily"));
            s.screen = ResearchSession.Screen.DAILY;
            assertTrue(paint(c, s).containsAll(Set.of("room", "rest", "lecture", "post")));
            s.screen = ResearchSession.Screen.POST;
            s.letters = List.of("第一封", "第二封", "第三封");
            s.postPage = 1;
            assertTrue(paint(c, s).containsAll(Set.of("daily", "post_prev", "post_next")));
            s.screen = ResearchSession.Screen.LECTURE;
            assertTrue(paint(c, s).containsAll(Set.of("daily", "lecture_0", "lecture_1", "lecture_2", "lecture_3")));
            s.screen = ResearchSession.Screen.REPORT;
            s.reportTitle = "博士讲堂 · " + StudioLecture.title(2);
            s.report = StudioLecture.page(2);
            var report = paint(c, s);
            assertTrue(report.contains("report_close"));
            assertFalse(report.contains("excerpt"));
        }
    }

    private static Set<String> paint(StudioCanvas c, ResearchSession s) {
        c.paint(s);
        var ids = new HashSet<String>();
        var occupied = new ArrayList<Rectangle>();
        for (var item : c.controls) {
            assertTrue(ids.add(item.id()), item.id());
            var box = new Rectangle(item.x(), item.y(), item.w(), item.h());
            assertFalse(occupied.stream().anyMatch(box::intersects), item.id());
            assertEquals(item.id(), c.hit((int) box.getCenterX(), (int) box.getCenterY()));
            occupied.add(box);
        }
        return ids;
    }

    @Test
    void sevenDestinationsStayReachableInsideThePaperWhenBusy(@TempDir Path home) throws IOException {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            for (String status : new String[]{"", "正在使用 ChatGPT 方案"}) {
                session.progress = status;
                var c = new StudioCanvas();
                c.g = c.frame.createGraphics();
                try {
                    StudioClockwork.paint(c, session);
                } finally {
                    c.g.dispose();
                }
                var destinations = new ArrayList<String>();
                var occupied = new ArrayList<Rectangle>();
                for (var control : c.controls) {
                    String id = control.id();
                    assertFalse(destinations.contains(id));
                    destinations.add(id);
                    assertEquals(id.equals("calendar_edit") || id.equals("room_options"), control.nativeOnly());
                    var rect = new Rectangle(control.x(), control.y(), control.w(), control.h());
                    assertTrue(PANEL.contains(rect));
                    assertFalse(occupied.stream().anyMatch(rect::intersects));
                    occupied.add(rect);
                    assertEquals(id, c.hit((int) rect.getCenterX(), (int) rect.getCenterY()));
                }
                assertEquals(Set.of("post", "calendar", "calendar_edit", "room_options", "moment", "rest", "lecture"),
                        Set.copyOf(destinations));
                for (int y = 0; y < c.frame.getHeight(); y++) {
                    for (int x = 0; x < c.frame.getWidth(); x++) {
                        if (c.frame.getRGB(x, y) >>> 24 != 0) assertTrue(PANEL.contains(x, y));
                    }
                }
            }
        }
    }
}
