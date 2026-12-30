package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioChatMarkdownWrapTest {
    private StudioCanvas canvas;

    @BeforeEach void open() throws IOException {
        canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        canvas.g.setBackground(new Color(0, true));
    }

    @AfterEach void close() { canvas.g.dispose(); }

    private StudioChatMarkdown layout(String text, int width) {
        return StudioChatMarkdown.layout(canvas, text, width);
    }

    // Match the observed break across platform fonts without relying on a particular pixel advance.
    private int fit(String text) {
        int low = 1, high = 1200;
        int height = layout(text, high).height();
        while (low < high) {
            int mid = (low + high) / 2;
            if (layout(text, mid).height() == height) high = mid;
            else low = mid + 1;
        }
        return low;
    }

    private int[] render(String source, int width) {
        canvas.g.clearRect(0, 0, width, 180);
        layout(source, width).paint(canvas, 0, 0);
        return canvas.frame.getRGB(0, 0, width, 180, null, 0, width);
    }

    @Test void pdfFollowUpKeepsTheLastClauseTogetherWithoutInsertingANewline() {
        String head = "上轮第一份第4页比本页多2点。重新看图，第3页有4点，";
        String tail = "第1页有2点。";
        int width = fit(head + "第1页有2");
        var reply = layout(head + tail, width);
        int split = reply.offsetAt(0, reply.height() - 1);
        assertEquals(head.length(), split);
        assertEquals(tail, reply.slice(split, reply.offsetAt(width, reply.height() - 1)));
        assertEquals(head + tail, reply.slice(0, reply.offsetAt(0, reply.height())));
        assertArrayEquals(render(head + "\n" + tail, width), render(head + tail, width));
    }

    @Test void styleRunsAndExplicitParagraphsSurviveBalancing() {
        String head = "上轮**第一份**第4页比本页多`2`点。重新看图，第3页有4点，";
        String tail = "**第1页**有`2`点。";
        String next = "\n\n继续核对。";
        int width = fit(head + "**第1页**有`2`");
        assertArrayEquals(render(head + "\n" + tail + next, width), render(head + tail + next, width));
        var reply = layout(head + tail + next, width);
        assertEquals("上轮第一份第4页比本页多2点。重新看图，第3页有4点，第1页有2点。" + next,
                reply.slice(0, reply.offsetAt(0, reply.height())));
        String explicit = "先看第3页，第1页有2\n点。";
        var kept = layout(explicit, width);
        assertEquals(explicit, kept.slice(0, kept.offsetAt(0, kept.height())));
    }

    @Test void aClosingPhraseTooWideForTheNextLineNeverAddsAnotherRow() {
        String head = "\u200B".repeat(8) + "，甲乙丙丁戊";
        int width = fit(head);
        assertArrayEquals(render(head + "\n点。", width), render(head + "点。", width));
    }

    @Test void longLinksAndLiteralFormulasRemainSelectableThroughTheFinalCharacter() {
        String link = "https://example.invalid/" + "a".repeat(250);
        String formula = "$\\frac{" + "x+".repeat(90) + "1}{y}$";
        String text = link + "\n" + formula + "\n\n说明，最后得到两点。";
        for (int width : List.of(1, 90, 661)) {
            var reply = layout(text, width);
            assertEquals(text, reply.slice(0, reply.offsetAt(0, reply.height())));
        }
    }
}
