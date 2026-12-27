package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** One synthetic draw per case, with no account, provider or game window. */
final class StudioSingleDrawTranscriptTest {
    private static final int LIMIT = 65_536;
    private static final String OMITTED = "\n… 已省略较早的输出 …\n";
    private static final String HEADER = "\n── 单抽 ──\n";
    private final StudioDraw.Output output = new StudioDraw.Output();

    @Test void theOnlyTextMayArriveAfterTheLastGameTick() {
        output.next("单抽");
        output.activity(Phase.SEARCHING);
        assertEquals("", output.drain());
        output.activity(Phase.GENERATING);
        output.accept("最后才到的正文");
        output.activity(Phase.COMPLETED);
        assertEquals(HEADER + "最后才到的正文", output.finishTranscript());
        assertEquals("", output.drain());
        assertEquals("", output.finishTranscript());
        output.accept("迟到的事件");
        assertEquals("", output.finishTranscript());
    }

    @Test void replayJoinsDisplayedAndPendingTextExactlyOnce() {
        output.next("单抽");
        output.accept("甲");
        assertEquals(HEADER + "甲", output.drain());
        assertEquals("", output.drain());
        output.activity(Phase.HEARTBEAT);
        output.accept("乙");
        assertEquals("乙", output.drain());
        output.accept("丙");
        assertEquals(HEADER + "甲乙丙", output.finishTranscript());
    }

    @Test void aFullyDrainedTranscriptPreservesASplitSupplementaryCharacter() {
        output.accept("题目\uD835");
        assertEquals("题目", output.drain());
        output.accept("\uDC9C");
        assertEquals("𝒜", output.drain());
        assertEquals("", output.drain());
        assertEquals("题目𝒜", output.finishTranscript());
    }

    @Test void activityAndProgressAloneCannotCreateATranscript() {
        output.next("单抽");
        output.activity(Phase.CONNECTED);
        output.activity(Phase.SEARCHING);
        output.accept("");
        output.activity(Phase.STALLED);
        assertEquals("", output.finishTranscript());
    }

    @Test void smallDeltasAcrossManyTicksKeepOnlyOneCompleteSuffix() {
        String chunk = "正文".repeat(128);
        for (int tick = 0; tick < 300; tick++) {
            for (int i = 0; i < chunk.length(); i += 2) output.accept("正文");
            assertEquals(chunk, output.drain());
        }
        output.accept("🔎");
        assertEquals("🔎", output.drain());
        String tail = "新".repeat(LIMIT - OMITTED.length() - 1);
        output.accept(tail);
        // The replay boundary lands on the second half of the magnifying glass.
        assertEquals(OMITTED + tail, output.finishTranscript());
    }

    @Test void oversizedFinalDeltaDoesNotDuplicateTheLiveClippingNotice() {
        String tail = "候".repeat(LIMIT - 2) + "🔎";
        output.accept("早期内容" + tail);
        assertEquals(OMITTED + tail, output.drain());
        String transcript = output.finishTranscript();
        assertEquals(LIMIT, transcript.length());
        assertEquals(OMITTED + tail.substring(OMITTED.length()), transcript);
    }
}
