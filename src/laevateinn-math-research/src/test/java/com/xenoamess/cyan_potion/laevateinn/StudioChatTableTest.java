package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Rectangle;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioChatTableTest {
    private static final String PAGES = "| 章节 | 核心问题 | 印刷页码 | PDF页码 |\n|---|---|---:|---:|\n";
    private static final String HEAD = "章节\t核心问题\t印刷页码\tPDF页码";
    private StudioCanvas canvas;

    @BeforeEach void open() throws IOException {
        canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
    }

    @AfterEach void close() { canvas.g.dispose(); }

    private StudioChatMarkdown measure(String source, int width) {
        return StudioChatMarkdown.layout(canvas, source, width);
    }

    private static String text(StudioChatMarkdown table) {
        return table.slice(0, table.offsetAt(0, table.height()));
    }

    @Test void onlyCompleteMatchingRulesStartTablesAndMalformedRowsNeverLoseColumns() {
        for (String plain : List.of("甲 | 乙", "甲 | 乙\n--- | --", "甲 | 乙\n--- | --- | ---",
                "甲 | 乙\n--- | ---x", "甲 \\| 乙\n--- | ---", "甲 | 乙\n---")) {
            assertEquals(plain, text(measure(plain, 400)));
        }
        String partial = PAGES + "| 引言 | **仍在撰写";
        assertEquals(HEAD + "\n引言\t仍在撰写", text(measure(partial, 661)));
        var streaming = measure("|甲|甲|甲|\n|---|---|---|\n|乙", 600);
        assertEquals("甲\t甲\t甲\n乙", text(streaming));
        streaming.paint(canvas, 0, 0);
        assertEquals(canvas.frame.getRGB(400, 6), canvas.frame.getRGB(400, streaming.height() - 6));
        String excess = "| 多 | 出 | 一 | 列 | 也要保留 |";
        assertEquals(HEAD + "\n" + excess, text(measure(PAGES + excess, 661)));
        String sample = PAGES + "| **原样** | `a|b` | 1 | 3 |";
        assertEquals(sample, text(measure("```md\n" + sample + "\n```", 661)));
        assertEquals(HEAD + "\n" + sample, text(measure(PAGES + "~~~\n" + sample + "\n~~~", 661)));
    }

    @Test void cellsSupportInlineFormattingEscapesEmptyFieldsAndSurroundingParagraphs() {
        String source = "前言\n\n名称 | 公式 | 备注\n:--- | :---: | ---:\n"
                + "**甲\\|乙** | $2 \\times 6$ | ``a`|b``\n"
                + "| `a|b` | | $|x|$ |\n| $20 | $30 | 结束 |\n\n后文";
        assertEquals("前言\n\n名称\t公式\t备注\n甲|乙\t2 × 6\ta`|b\na|b\t\t$|x|$\n$20\t$30\t结束\n\n后文",
                text(measure(source, 500)));
    }

    @Test void hitTestingAndGridFollowLeftCenterAndRightAlignedColumns() {
        var table = measure("|甲|甲|甲|\n|:---|:---:|---:|\n|乙|乙|乙|", 600);
        assertEquals("甲\t甲\t甲\n乙\t乙\t乙", text(table));
        table.paint(canvas, 0, 0);
        int y = table.height() - 12;
        int body = text(table).indexOf('乙');
        // Three equal width columns. Probe either side of the centered glyph, away from its ink.
        for (int top : List.of(0, y)) {
            int offset = top == 0 ? 0 : body;
            assertEquals(offset + 1, table.offsetAt(50, top));
            assertEquals(offset + 2, table.offsetAt(250, top));
            assertEquals(offset + 3, table.offsetAt(350, top));
            assertEquals(offset + 4, table.offsetAt(550, top));
            assertEquals(offset + 5, table.offsetAt(599, top));
        }
        var frame = canvas.frame;
        assertNotEquals(frame.getRGB(90, 5), frame.getRGB(90, y));
        assertNotEquals(frame.getRGB(200, y), frame.getRGB(190, y));
        var before = frame.getRGB(0, 0, 600, table.height(), null, 0, 600);
        table.paint(canvas, 0, 0, body + 2, body + 3);
        var after = frame.getRGB(0, 0, 600, table.height(), null, 0, 600);
        assertFalse(Arrays.equals(before, after));
        for (int i = 0; i < before.length; i++) {
            if (before[i] != after[i]) assertTrue(i % 600 >= 200 && i % 600 < 400);
        }
    }

    @Test void longUnbreakableValuesAndNarrowLayoutsRetainTheLastCellAndRespectClipping() {
        String longText = "多行中文，".repeat(60) + "a".repeat(2400) + "a\u0301👩‍🔬";
        String source = PAGES + "| 末章 | **" + longText + "** | 71 | 88 |";
        String expected = HEAD + "\n末章\t" + longText + "\t71\t88";
        int wideHeight = 0;
        for (int width : List.of(661, 260, 90, 1)) {
            var table = measure(source, width);
            assertEquals(expected, text(table));
            assertEquals(expected.length(), table.offsetAt(width, table.height() - 1));
            if (width == 661) wideHeight = table.height();
            else assertTrue(table.height() > wideHeight, "width " + width);
            var clip = new Rectangle(20, 10, width, 40);
            canvas.g.setClip(null);
            canvas.g.setBackground(new java.awt.Color(0, true));
            canvas.g.clearRect(0, 0, 700, 60);
            canvas.g.setClip(clip);
            table.paint(canvas, 20, 50 - table.height(), 0, expected.length());
            assertEquals(clip, canvas.g.getClipBounds());
            assertNotEquals(0, canvas.frame.getRGB(20, 49));
            assertEquals(0, canvas.frame.getRGB(19, 49));
            assertEquals(0, canvas.frame.getRGB(20 + width, 49));
        }
    }

    @Test void transcriptDragAcrossScrolledTableCopiesRowsAndColumnsWithoutSoftWraps() {
        var transcript = new StudioChatTranscript();
        String paragraph = "先分析每个条件成立的范围。".repeat(28);
        var turns = List.of(new Turn("问", PAGES + "| 第一章 | **" + paragraph + "** | 1–13 | 7–19 |"));
        transcript.paint(canvas, turns, "", "", false, "");
        transcript.scroll(100);
        transcript.paint(canvas, turns, "", "", false, "");
        assertTrue(transcript.beginSelection(112, 275));
        transcript.bottom();
        transcript.paint(canvas, turns, "", "", false, "");
        transcript.drag(810, 700);
        assertEquals(HEAD + "\n第一章\t" + paragraph + "\t1–13\t7–19", transcript.selectedText());
        transcript.paint(canvas, turns, "", "", false, "");
    }
}
