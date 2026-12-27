package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioTouchesTest {
    private static final long SECOND = 1_000_000_000L;

    @Test void slidingWindowPausesOnlyTheRequestedSpotAndKeepsItsPlaceInTheConversation() {
        for (String id : List.of("face", "clip")) {
            var touches = new StudioTouches();
            String other = id.equals("face") ? "clip" : "face";
            for (int i = 0; i < 3; i++) {
                var answer = touches.press(id, 0, i * SECOND).orElseThrow();
                assertEquals(StudioTouch.line(id, 0, i), answer.line());
            }
            var pause = touches.press(id, 0, 3 * SECOND).orElseThrow();
            assertTrue(pause.line().contains(id.equals("face") ? "脸颊" : "发夹"));
            assertTrue(pause.line().contains("星星"));
            assertTrue(pause.line().length() <= 36);
            assertEquals(StudioTouch.Expression.PUZZLED, pause.expression());
            assertFalse(touches.available(id));
            assertTrue(touches.available(other));
            assertTrue(new StudioTouches().available(id));
            assertTrue(touches.press(id, 50, 10 * SECOND).isEmpty());
            assertEquals(StudioTouch.line(other, 0, 0), touches.press(other, 0, 10 * SECOND).orElseThrow().line());
            assertFalse(touches.expire(11 * SECOND - 1));
            assertTrue(touches.expire(11 * SECOND));
            assertFalse(touches.expire(11 * SECOND));
            assertTrue(touches.available(id));
            assertEquals(StudioTouch.line(id, 50, 3), touches.press(id, 50, 11 * SECOND).orElseThrow().line());
        }
    }

    @Test void slowTouchesAndPageTurningDoNotTriggerARequest() {
        var touches = new StudioTouches();
        for (int i = 0; i < 12; i++) {
            for (String id : List.of("greenbook", "bookmark", "face", "clip")) {
                long now = id.equals("face") || id.equals("clip") ? i * (SECOND + 1) : i;
                assertEquals(StudioTouch.line(id, 3, i), touches.press(id, 3, now).orElseThrow().line());
                assertTrue(touches.available(id));
            }
        }
        assertFalse(touches.available(null));
        assertTrue(touches.press("desk", 0, 0).isEmpty());
        assertTrue(StudioTouch.line("greenbook", 0, 0).contains("誊本可以看"));
    }

    @Test void oneFrameCanRestoreBothSpotsEvenWhenTheMonotonicClockWraps() {
        var touches = new StudioTouches();
        long start = Long.MAX_VALUE - 2 * SECOND;
        for (int i = 0; i < 4; i++) {
            touches.press("face", 50, start + i * SECOND);
            touches.press("clip", 50, start + i * SECOND);
        }
        assertFalse(touches.available("face"));
        assertFalse(touches.available("clip"));
        assertTrue(touches.expire(start + 11 * SECOND));
        assertTrue(touches.available("face"));
        assertTrue(touches.available("clip"));
    }
}
