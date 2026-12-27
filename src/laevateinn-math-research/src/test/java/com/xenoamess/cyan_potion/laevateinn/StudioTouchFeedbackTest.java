package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioTouchFeedbackTest {
    @Test void invalidAffectionKeepsBothTheFirstMeetingLineAndExpression() {
        for (String id : List.of("face", "clip")) {
            for (double score : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
                var touches = new StudioTouches();
                for (int i = 0; i < 5; i++) {
                    var reply = touches.press(id, score, i * 2_000_000_000L).orElseThrow();
                    assertEquals(StudioTouch.line(id, 0, i), reply.line());
                    assertEquals(StudioTouch.Expression.PUZZLED, reply.expression(), id + " " + score);
                }
            }
        }
    }

    @Test void occasionalFaceReactionFollowsItsLineAcrossCounterOverflow() {
        for (int stage : new int[]{3, 30}) {
            for (int offset = 0; offset < 5; offset++) {
                int count = Integer.MAX_VALUE + offset;
                int index = (2 + offset) % 5;
                assertEquals(StudioTouch.line("face", stage, index), StudioTouch.line("face", stage, count));
                assertEquals(index == 1 ? StudioTouch.Expression.PUZZLED : StudioTouch.Expression.LISTENING,
                        StudioTouch.reaction("face", stage, count));
            }
        }
    }
}
