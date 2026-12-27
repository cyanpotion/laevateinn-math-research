package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class StudioDrawOutputTest {
    private static final int LIMIT = 65_536;
    private static final String OMITTED = "\n… 已省略较早的输出 …\n";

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

    @Test void exactLimitAndSurrogateSplitBetweenDeltasAreLossless() {
        var output = new StudioDraw.Output();
        String text = "题".repeat(LIMIT - 2) + "🔎";
        output.accept(text.substring(0, LIMIT - 1));
        output.accept(text.substring(LIMIT - 1));
        assertEquals(text, output.drain());
    }

    @Test void oversizedDeltaAfterATickDropsBothHalvesOfTheClippedCodePoint() {
        var output = new StudioDraw.Output();
        output.next("首抽");
        output.accept("摘要");
        output.drain();
        String suffix = "题".repeat(LIMIT - 1);
        output.accept("🔎" + suffix);
        assertClipped(output, suffix);
    }

    @Test void rollingLimitKeepsACompletePairAndDropsItWhenOneMoreUnitArrives() {
        var output = new StudioDraw.Output();
        String tail = "a".repeat(LIMIT - 2);
        output.accept("旧🔎");
        output.accept(tail);
        assertClipped(output, "🔎" + tail);
        output.accept("🔎");
        output.accept(tail);
        output.accept("新");
        assertClipped(output, tail + "新");
    }

    @Test void longBurstBeforeNextTickRetainsOneBoundedSuffixAndResetsOnDrain() {
        var output = new StudioDraw.Output();
        output.next("首抽");
        output.accept("旧".repeat(LIMIT * 4));
        String block = "新".repeat(1024);
        for (int i = 0; i < 120; i++) output.accept(block);
        output.accept("末");
        assertClipped(output, "新".repeat(LIMIT - 1) + "末");
        assertEquals("", output.drain());
        output.accept("后续");
        assertEquals("后续", output.drain());
    }

    @Test void lateDeltasFromAPreviousRequestCannotAffectANewDraw() {
        var previous = new StudioDraw.Output();
        var current = new StudioDraw.Output();
        previous.next("旧请求");
        current.next("新请求");
        previous.accept("旧".repeat(LIMIT + 1));
        current.accept("新");
        previous.accept("迟");
        assertEquals("\n── 新请求 ──\n新", current.drain());
        assertClipped(previous, "旧".repeat(LIMIT - 1) + "迟");
        assertEquals("", current.drain());
    }

    private static void assertClipped(StudioDraw.Output output, String suffix) {
        String text = output.drain();
        assertEquals(OMITTED.length() + suffix.length(), text.length());
        assertTrue(text.startsWith(OMITTED));
        assertTrue(text.endsWith(suffix));
    }
}
