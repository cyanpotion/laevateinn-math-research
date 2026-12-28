package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class StudioDrawOutputTest {
    private static final int OLD_LIMIT = 65_536;

    @Test void groupsFirstDrawAndRefillOnceEvenWhenBothArriveInOneTick() {
        var output = new StudioDraw.Output();
        output.next("首抽");
        output.accept("候选");
        output.accept(" 1");
        output.next("补抽");
        output.accept("候选");
        output.accept(" 2");
        assertEquals("\n── 首抽 ──\n候选 1\n── 补抽 ──\n候选 2", output.drain());
        output.accept("仍在补抽");
        assertEquals("仍在补抽", output.drain());
        assertEquals("", output.drain());
    }

    @Test void emptyRoundsLeaveNoHeadingAndDrainingPreservesThePendingHeading() {
        var output = new StudioDraw.Output();
        output.next("空轮");
        output.accept("");
        assertEquals("", output.drain());
        output.next("首次补抽");
        output.accept("甲");
        output.next("二次补抽");
        output.accept("");
        assertEquals("\n── 首次补抽 ──\n甲", output.drain());
        output.accept("乙");
        assertEquals("\n── 二次补抽 ──\n乙", output.drain());
    }

    @Test void aSurrogateSplitBetweenDeltasIsLossless() {
        var output = new StudioDraw.Output();
        String text = "题".repeat(OLD_LIMIT - 2) + "🔎";
        output.accept(text.substring(0, OLD_LIMIT - 1));
        output.accept(text.substring(OLD_LIMIT - 1));
        assertEquals(text, output.drain());
    }

    @Test void fullReplayIncludesTheAlreadyReadHeadingAfterAnOversizedDelta() {
        var output = new StudioDraw.Output();
        output.next("首抽");
        output.accept("摘要");
        String prefix = output.drain();
        String suffix = "题".repeat(OLD_LIMIT - 1);
        output.accept("🔎" + suffix);
        assertEquals("🔎" + suffix, output.drain());
        assertEquals(prefix + "🔎" + suffix, output.finishTranscript());
    }

    @Test void liveTicksCanCrossArbitrarilyManyBlocksWithoutBreakingSurrogates() {
        var output = new StudioDraw.Output();
        var panel = new StudioDrawWait(1, 0);
        String text = "首" + "🔎".repeat(500_000) + "末";
        output.accept(text);
        var rendered = new StringBuilder();
        for (String tick; !(tick = output.drainTo(panel)).isEmpty();) {
            assertTrue(tick.length() < OLD_LIMIT);
            assertFalse(Character.isLowSurrogate(tick.charAt(0)));
            assertFalse(Character.isHighSurrogate(tick.charAt(tick.length() - 1)));
            rendered.append(tick);
        }
        assertEquals(text, rendered.toString());
        assertEquals(text, output.finishTranscript());
    }

    @Test void longBurstBeforeNextTickPreservesTheFirstBlockAndResetsOnDrain() {
        var output = new StudioDraw.Output();
        output.next("首抽");
        String first = "旧".repeat(OLD_LIMIT * 4);
        output.accept(first);
        String block = "新".repeat(1024);
        for (int i = 0; i < 120; i++) output.accept(block);
        output.accept("末");
        assertEquals("\n── 首抽 ──\n" + first + block.repeat(120) + "末", output.drain());
        assertEquals("", output.drain());
        output.accept("后续");
        assertEquals("后续", output.drain());
    }

    @Test void lateDeltasFromAPreviousRequestCannotAffectANewDraw() {
        var previous = new StudioDraw.Output();
        var current = new StudioDraw.Output();
        previous.next("旧请求");
        current.next("新请求");
        previous.accept("旧".repeat(OLD_LIMIT + 1));
        current.accept("新");
        previous.accept("迟");
        assertEquals("\n── 新请求 ──\n新", current.drain());
        assertEquals("\n── 旧请求 ──\n" + "旧".repeat(OLD_LIMIT + 1) + "迟", previous.drain());
        assertEquals("", current.drain());
    }
}
