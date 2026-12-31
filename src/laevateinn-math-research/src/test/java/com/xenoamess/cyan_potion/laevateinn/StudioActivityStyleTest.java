package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioActivityStyle.Tone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

final class StudioActivityStyleTest {
    private final StudioCanvas canvas = new StudioCanvas();

    StudioActivityStyleTest() throws IOException {
        canvas.g = canvas.frame.createGraphics();
    }

    @AfterEach void close() { canvas.g.dispose(); }

    private int[] row(int y) {
        return canvas.frame.getRGB(0, y, 624, 28, null, 0, 624);
    }

    @Test void publicSpeechUsesTheSameBadgeAndBodyInAllThreeViews() {
        for (var tone : new Tone[]{Tone.NOTE, Tone.SUMMARY}) {
            String action = tone == Tone.SUMMARY ? "公开摘要" : "进度说明";
            String detail = "先计算顶点度数 · 然后核对每条边。";
            var desk = StudioActivityStyle.layout(canvas, action + " · " + detail, 624);
            var chat = StudioActivityStyle.layout(canvas, action, detail, 624);
            assertTrue(desk.model());
            assertTrue(chat.model());
            assertEquals(28, desk.height());
            assertEquals(desk.height(), chat.height());
            canvas.g.clearRect(0, 0, 624, 84);
            desk.paint(canvas, 0, 0);
            chat.paint(canvas, 0, 28);
            StudioActivityStyle.paintStream(canvas, 0, 56, tone, true, detail);
            assertArrayEquals(row(0), row(28));
            assertArrayEquals(row(0), row(56));
        }
    }

    @Test void compactToolLineKeepsItsArgumentsAndDoesNotPromoteQuotedSpeech() {
        var desk = StudioActivityStyle.layout(canvas, "工作区 · 打开文件 · 等待结果", 624);
        var chat = StudioActivityStyle.layout(canvas, "工作区", "打开文件 · 等待结果", 624);
        assertFalse(desk.model());
        assertEquals(28, desk.height());
        assertTrue(Tone.QUERY.size() < Tone.NOTE.size());
        assertNotEquals(Tone.QUERY.ink(), Tone.NOTE.ink());
        desk.paint(canvas, 0, 0);
        chat.paint(canvas, 0, 28);
        assertArrayEquals(row(0), row(28));
        var quote = StudioActivityStyle.layout(canvas, "工作区 · 公开摘要 · 正在查询", 624);
        assertFalse(quote.model());
        quote.paint(canvas, 0, 56);
        assertFalse(Arrays.equals(row(0), row(56)));
    }

    @Test void plainProgressAndBlankLinesAreNotLostOrTreatedAsLabels() {
        String plain = "第 4 步 · 本机核验中\n\n  检查 𝛽 的边界情况。";
        var desk = StudioActivityStyle.layout(canvas, plain, 624);
        assertFalse(desk.model());
        assertEquals(3, desk.rows());
        desk.paint(canvas, 0, 0);
        var chat = StudioActivityStyle.layout(canvas, "", plain, 624);
        chat.paint(canvas, 0, 84);
        for (int i : new int[]{0, 28, 56}) assertArrayEquals(row(i), row(i + 84));
        assertFalse(Arrays.equals(row(28), row(56)));
    }
}
