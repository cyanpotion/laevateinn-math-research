package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Font;
import java.awt.Rectangle;
import java.awt.font.FontRenderContext;
import java.awt.font.LineBreakMeasurer;
import java.io.IOException;
import java.text.BreakIterator;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

final class StudioChatTranscriptTest {
    private static final Rectangle VIEW = new Rectangle(60, 145, 768, 493);
    private final StudioChatTranscript transcript = new StudioChatTranscript();
    private StudioCanvas canvas;

    @BeforeEach void open() throws IOException {
        canvas = new StudioCanvas();
    }

    private void draw(List<Turn> turns, String question, String partial, boolean busy) {
        var g = canvas.frame.createGraphics();
        canvas.g = g;
        canvas.controls.clear();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, canvas.frame.getWidth(), canvas.frame.getHeight());
            transcript.paint(canvas, turns, question, partial, busy, "");
            assertSame(g, canvas.g);
            assertNull(g.getClip());
            for (var item : canvas.controls) {
                assertTrue(VIEW.contains(item.x(), item.y(), item.w(), item.h()), item.id());
                assertEquals(item.id(), canvas.hit(item.x() + item.w() / 2, item.y() + item.h() / 2));
                assertEquals(!item.id().equals("chat_bottom"), item.nativeOnly());
            }
            for (int x = VIEW.x; x < VIEW.x + VIEW.width; x++) {
                assertEquals(Color.WHITE.getRGB(), canvas.frame.getRGB(x, VIEW.y - 1));
                assertEquals(Color.WHITE.getRGB(), canvas.frame.getRGB(x, VIEW.y + VIEW.height));
            }
        } finally {
            g.dispose();
        }
    }

    // The scrollbar and jump button may change while the player reads the same text.
    private int[] content() {
        return canvas.frame.getRGB(VIEW.x, VIEW.y, 718, VIEW.height, null, 0, 718);
    }

    private static LineBreakMeasurer measureQuestion(String question) {
        var text = StudioCard.styled(new Font(Font.DIALOG, Font.PLAIN, 21), question);
        return new LineBreakMeasurer(text.getIterator(), BreakIterator.getLineInstance(Locale.CHINESE),
                new FontRenderContext(null, true, false));
    }

    @Test void pdfQuestionKeepsItsClosingPhraseWithoutClippingOrReplayingText() {
        String head = "请用一个例子直观解释第 186 页，";
        String question = head + "先讲清概念和动机。";
        var measure = measureQuestion(question);
        // Reproduce the three-digit page number's line break even with a different CJK font.
        int width = (int) Math.ceil(measure.nextLayout(Float.MAX_VALUE, question.indexOf("机。"), false).getAdvance());
        measure.setPosition(0);
        var first = StudioChatTranscript.questionLine(question, measure, width);
        assertEquals(head.length(), first.getCharacterCount());
        assertEquals(head.length(), measure.getPosition());
        var second = StudioChatTranscript.questionLine(question, measure, width);
        assertEquals(question.length() - head.length(), second.getCharacterCount());
        assertEquals(question.length(), measure.getPosition());
        assertTrue(first.getAdvance() <= width && second.getAdvance() <= width);
        measure.setPosition(0);
        assertEquals(question.length(), StudioChatTranscript.questionLine(question, measure, 1000).getCharacterCount());
    }

    @Test void narrowQuestionLinesAdvanceByWholeCharactersEvenAroundPunctuation() {
        String question = "请讲解第 186 页，先说明动机。再解释这一段，为什么出现𠀀！？";
        for (int width : List.of(1, 42, 120, 504)) {
            var measure = measureQuestion(question);
            for (int start = 0; start < question.length();) {
                var row = StudioChatTranscript.questionLine(question, measure, width);
                int end = measure.getPosition();
                assertTrue(end > start);
                assertEquals(end - start, row.getCharacterCount());
                assertFalse(Character.isHighSurrogate(question.charAt(end - 1)));
                start = end;
            }
            assertEquals(question.length(), measure.getPosition());
        }
    }

    @Test void editAndCopyBelongToCompletedVisiblePairsOnly() {
        var turns = List.of(new Turn("三行四列？", "**12 格**。"), new Turn("再加一行？", "16 格。"));
        draw(turns, "", "", false);
        for (int n = 0; n < 2; n++) {
            var edit = canvas.find("chat_edit_" + n);
            var copy = canvas.find("chat_copy_" + n);
            assertNotNull(edit);
            assertNotNull(copy);
            assertTrue(edit.y() < copy.y());
        }
        assertNull(canvas.find("chat_bottom"));

        draw(List.of(), "还有呢？", "五行就是", true);
        assertTrue(canvas.controls.isEmpty());
        var streaming = content();
        draw(List.of(), "还有呢？", "五行就是", false);
        assertTrue(canvas.controls.isEmpty());
        assertFalse(Arrays.equals(streaming, content()));
        transcript.clear();
        draw(List.of(), "", "", false);
        assertTrue(Arrays.stream(content()).allMatch(rgb -> rgb == Color.WHITE.getRGB()));
    }

    @Test void readingEarlierTurnsKeepsTheSamePositionWhileNewTextArrives() {
        var turns = IntStream.range(0, 6).mapToObj(i -> new Turn("第 " + i + " 问", "第 " + i + " 答")).toList();
        draw(turns, "再问一句", "", true);
        assertNull(canvas.find("chat_bottom"));
        transcript.scroll(100);
        draw(turns, "再问一句", "正在写", true);
        assertNotNull(canvas.find("chat_bottom"));
        assertNotNull(canvas.find("chat_edit_0"));
        var head = content();
        String reply = "一行很长的推导。\n".repeat(48);
        draw(turns, "再问一句", reply, true);
        assertArrayEquals(head, content());

        // The first edit control now straddles the upper clip and must have no hit target.
        transcript.scroll(-0.36);
        draw(turns, "再问一句", reply, true);
        assertNull(canvas.find("chat_edit_0"));
        assertNotNull(canvas.find("chat_copy_0"));
        transcript.bottom();
        draw(turns, "再问一句", reply, true);
        assertNull(canvas.find("chat_bottom"));
        assertNull(canvas.find("chat_copy_0"));
        assertFalse(Arrays.equals(head, content()));
    }

    @Test void oldestTurnAgingOutPreservesTheAnchorAndReindexesVisibleActions() {
        var turns = IntStream.range(0, 7).mapToObj(i -> new Turn("Q" + i, "A" + i)).toList();
        draw(turns.subList(0, 6), "", "", false);
        transcript.scroll(2.5);
        draw(turns.subList(0, 6), "", "", false);
        var old = canvas.find("chat_copy_3");
        assertNotNull(old);
        var before = content();
        draw(turns.subList(1, 7), "", "", false);
        assertArrayEquals(before, content());
        assertEquals(old.y(), canvas.find("chat_copy_2").y());
    }

    @Test void veryLongMultilineQuestionsAndRepliesCanBeReadFromBothEnds() {
        var turns = List.of(new Turn("数学 𝑛 → ∞\n" + "棋盘".repeat(800), "长回答\n".repeat(50)));
        draw(turns, "", "", false);
        assertNotNull(canvas.find("chat_copy_0"));
        assertNull(canvas.find("chat_edit_0"));
        int[] tail = content();
        transcript.scroll(10_000);
        draw(turns, "", "", false);
        assertNotNull(canvas.find("chat_bottom"));
        assertFalse(Arrays.equals(tail, content()));
        transcript.scroll(-10_000);
        draw(turns, "", "", false);
        assertArrayEquals(tail, content());
    }
}
