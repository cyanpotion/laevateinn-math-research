package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioPendingCardTest {
    private static Card card(String grade, String title) {
        return new Card("candidate-" + grade, title, "如何计数？", "图论", "来源", grade,
                false, false, "", "候选证据", "前作尚未核清", "核对原文与定理范围", "batch");
    }

    @Test void entryDescribesOnlyTheKindsActuallyWaiting() {
        assertEquals("待核 7", StudioPool.discardLabel(7, 7));
        assertEquals("F 废牌 7", StudioPool.discardLabel(7, 0));
        assertEquals("待核 3 · F 4", StudioPool.discardLabel(7, 3));
        assertEquals("F 废牌", StudioPool.discardLabel(0, 0));
    }

    @Test void compactDiscardEntryDoesNotInventPendingCards(@TempDir Path home) throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.screen = ResearchSession.Screen.POOL;
            var canvas = new StudioCanvas();
            var empty = entryPixels(canvas, room);
            room.discardCount = Integer.MAX_VALUE;
            assertArrayEquals(empty, entryPixels(canvas, room));
            room.pendingReviewCount = 1;
            assertFalse(Arrays.equals(empty, entryPixels(canvas, room)));
        }
    }

    private static int[] entryPixels(StudioCanvas canvas, ResearchSession room) {
        canvas.paint(room);
        var button = canvas.find("discard_view");
        assertNotNull(button);
        return canvas.frame.getRGB(button.x(), button.y(), button.w(), button.h(), null, 0, button.w());
    }

    @Test void onlyPendingCardsAllowRecheckingAndOnlyFCanBeRescued(@TempDir Path home) throws Exception {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            session.discards = true;
            session.cards = List.of(card("待核", "树"), card("F", "路径"));
            session.poolTotal = session.discardCount = 2;
            session.pendingReviewCount = 1;
            for (var screen : List.of(ResearchSession.Screen.POOL, ResearchSession.Screen.CARD)) {
                session.screen = screen;
                for (int selected : List.of(0, 1)) {
                    session.selected = selected;
                    canvas.paint(session);
                    var action = canvas.find(selected == 0 ? "topic_recheck" : "discard_rescue");
                    assertNotNull(action);
                    assertEquals(selected == 0, action.nativeOnly());
                    assertEquals(action.id(), canvas.hit(action.x() + action.w() / 2, action.y() + action.h() / 2));
                    assertNull(canvas.find(selected == 0 ? "discard_rescue" : "topic_recheck"));
                    assertNull(canvas.find("start"));
                    assertNull(canvas.find("queue_add"));
                }
            }
        }
    }

    @Test void backgroundDrawAndUnreadResultBlockOnlyRecheckingInBothViews(@TempDir Path home) throws Exception {
        try (var session = new ResearchSession(home, home.resolve("profile"), false)) {
            var canvas = new StudioCanvas();
            session.discards = true;
            session.cards = List.of(card("待核", "树"), card("F", "路径"));
            session.poolTotal = session.discardCount = 2;
            session.pendingReviewCount = 1;
            for (var screen : List.of(ResearchSession.Screen.POOL, ResearchSession.Screen.CARD)) {
                session.screen = screen;
                session.selected = 0;
                canvas.paint(session);
                var active = canvas.find("topic_recheck");
                assertNotNull(active);
                session.drawWait = new StudioDrawWait(10, System.nanoTime());
                session.drawBackground = true;
                var waiting = blockedHint(canvas, session, active);
                session.drawWait = null;
                session.drawBackground = false;
                session.drawResult = new TopicDraw.Result(null, "本次未收录题卡。");
                var unread = blockedHint(canvas, session, active);
                assertFalse(Arrays.equals(waiting, unread), "The hint must explain what to do next");
                session.drawResult = null;
                canvas.paint(session);
                assertEquals(active, canvas.find("topic_recheck"));
            }
        }
    }

    private static int[] blockedHint(StudioCanvas canvas, ResearchSession session, StudioCanvas.Control active) {
        canvas.paint(session);
        assertNull(canvas.find("topic_recheck"));
        assertTrue(canvas.hit(active.x() + active.w() / 2, active.y() + active.h() / 2).isEmpty());
        boolean list = session.screen == ResearchSession.Screen.POOL;
        assertNotNull(canvas.find(list ? "card_detail" : "card_close"));
        if (list) assertNotNull(canvas.find("next"));
        var hint = list ? canvas.frame.getRGB(89, 697, 736, 27, null, 0, 736)
                : canvas.frame.getRGB(103, 597, 218, 27, null, 0, 218);
        session.selected = 1;
        canvas.paint(session);
        assertNotNull(canvas.find("discard_rescue"));
        session.selected = 0;
        return hint;
    }

    @Test void fullReaderLeadsWithTheMissingChecksBeforeTheQuestion() throws IOException {
        var card = card("待核", "树");
        assertEquals("待核", StudioPool.status(card));
        assertEquals("尚未评级，请继续核查", StudioCard.guidance(card));
        var g = new StudioCanvas().frame.createGraphics();
        try {
            var lines = StudioCard.layout(g, g.getFont(), card);
            assertEquals(List.of("题名", "主领域", "待核原因", "核查要求", "研究问题"),
                    lines.stream().filter(StudioCard.Line::first).map(StudioCard.Line::label).limit(5).toList());
            assertTrue(lines.stream().anyMatch(line -> line.text().equals(card.reason())));
            assertTrue(lines.stream().anyMatch(line -> line.text().equals(card.condition())));
        } finally {
            g.dispose();
        }
    }

    private static int[] face(StudioCanvas c, StudioCardSkin skin, Card card) {
        var image = new BufferedImage(224, 278, BufferedImage.TYPE_INT_ARGB);
        c.g = image.createGraphics();
        try {
            if (card == null) StudioCardArt.back(c, skin, 0, 0);
            else StudioCardArt.face(c, skin, card, 0, 0);
        } finally {
            c.g.dispose();
        }
        return image.getRGB(0, 0, 224, 278, null, 0, 224);
    }

    @Test void pendingNoticeKeepsTheSelectedSkinAndTitleWithoutAPrintedGrade() throws IOException {
        var canvas = new StudioCanvas();
        var pending = card("待核", "随机树");
        assertEquals(new StudioCardArt.Copy(pending.question(), "", "待核"), StudioCardArt.copy(pending));
        for (var skin : StudioCardSkin.values()) {
            int[] back = face(canvas, skin, null);
            int[] actual = face(canvas, skin, pending);
            assertTrue(Arrays.equals(back, 0, 224 * 70, actual, 0, 224 * 70), skin.name());
            assertFalse(Arrays.equals(actual, back), skin.name());
            assertFalse(Arrays.equals(actual, face(canvas, skin, card("F", pending.title()))), skin.name());
            assertFalse(Arrays.equals(actual, face(canvas, skin, card("冻结", pending.title()))), skin.name());
            assertFalse(Arrays.equals(actual, face(canvas, skin, card("待核", "平面图"))), skin.name());
        }
    }
}
