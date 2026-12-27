package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class StudioChatSelectionTest {
    private static final int LEFT = 112, RIGHT = 772, Y = 275;
    private final StudioChatTranscript transcript = new StudioChatTranscript();
    private final StudioCanvas canvas = new StudioCanvas();

    StudioChatSelectionTest() throws IOException { }

    private void draw(List<Turn> turns, String preview, boolean busy) {
        canvas.controls.clear();
        canvas.g = canvas.frame.createGraphics();
        try {
            canvas.g.setColor(Color.WHITE);
            canvas.g.fillRect(0, 0, canvas.frame.getWidth(), canvas.frame.getHeight());
            transcript.paint(canvas, turns, preview.isEmpty() ? "" : "问", preview, busy, "");
        } finally {
            canvas.g.dispose();
        }
    }

    private int[] pixels() {
        return canvas.frame.getRGB(60, 145, 768, 493, null, 0, 768);
    }

    @Test void selectingOneClusterBackwardsHighlightsAndClearsWithoutChangingTheText() {
        var turns = List.of(new Turn("问", "甲𝔽a\u0301👩‍🔬乙"));
        draw(turns, "", false);
        var before = pixels();
        assertTrue(transcript.beginSelection(LEFT, Y));
        assertFalse(transcript.hasSelection());
        var prefixes = Set.of("", "甲", "甲𝔽", "甲𝔽a\u0301", "甲𝔽a\u0301👩‍🔬", turns.getFirst().answer());
        int left = -1, right = -1;
        for (int x = LEFT; x < LEFT + 200; x++) {
            transcript.drag(x, Y);
            String text = transcript.selectedText();
            assertTrue(prefixes.contains(text), text);
            if (text.equals("甲")) left = x;
            if (text.equals("甲𝔽")) right = x;
        }
        assertTrue(right > left && left >= LEFT);
        assertTrue(transcript.beginSelection(right, Y));
        transcript.drag(left, Y);
        assertTrue(transcript.hasSelection());
        assertEquals("𝔽", transcript.selectedText());
        draw(turns, "", false);
        assertFalse(Arrays.equals(before, pixels()));
        transcript.deselect();
        transcript.drag(RIGHT, Y);
        assertEquals("", transcript.selectedText());
        draw(turns, "", false);
        assertArrayEquals(before, pixels());
    }

    @Test void copiesVisibleRunsAndHardBreaksWithoutAddingSoftWrapsOrMarkdown() {
        String text = "逐项核对".repeat(13);
        String source = "## **要点**\r\n- " + text + " $2 \\times 3$\n\n```lean\n  x\n\n  y\n```\n2. `a**`\n\n";
        String visible = "要点\n• " + text + " 2 × 3\n\n  x\n\n  y\n2. a**";
        var turns = List.of(new Turn("问", source));
        draw(turns, "", false);
        int footer = canvas.find("chat_copy_0").y();
        assertTrue(transcript.beginSelection(LEFT, Y));
        transcript.drag(820, footer);
        assertEquals(visible, transcript.selectedText());
        draw(turns, "", false);
        assertTrue(transcript.beginSelection(RIGHT, footer - 14));
        transcript.drag(10, 0);
        assertEquals(visible, transcript.selectedText());
        assertFalse(transcript.beginSelection(LEFT, footer + 8));
        assertFalse(transcript.hasSelection());
    }

    @Test void onlyStaticRepliesCanBeSelectedAndStaleOrClearedRepliesCannotBeCopied() {
        draw(List.of(), "中断前", true);
        assertFalse(transcript.beginSelection(LEFT, Y));
        draw(List.of(), "中断前", false);
        assertFalse(transcript.beginSelection(LEFT, 180));
        assertFalse(transcript.beginSelection(LEFT - 1, Y));
        assertFalse(transcript.beginSelection(RIGHT + 1, Y));
        assertTrue(transcript.beginSelection(LEFT, Y));
        transcript.drag(RIGHT, Y);
        assertEquals("中断前", transcript.selectedText());
        draw(List.of(), "中断前", true);
        assertFalse(transcript.hasSelection());

        draw(List.of(new Turn("问", "回答")), "仍在写", true);
        assertTrue(transcript.beginSelection(LEFT, Y));
        transcript.drag(RIGHT, 600);
        assertEquals("回答", transcript.selectedText());
        draw(List.of(new Turn("问", "另一条")), "", false);
        assertEquals("", transcript.selectedText());
        assertTrue(transcript.beginSelection(LEFT, Y));
        transcript.drag(RIGHT, Y);
        transcript.clear();
        assertEquals("", transcript.selectedText());
        assertFalse(transcript.beginSelection(LEFT, Y));
    }

    @Test void wheelScrollingDuringADragKeepsTheOriginalAnswerAndAnchor() {
        var answer = "起点\n" + "推导步骤\n".repeat(40) + "终点";
        var turns = List.of(new Turn("问", answer));
        draw(turns, "", false);
        transcript.scroll(100);
        draw(turns, "", false);
        assertTrue(transcript.beginSelection(LEFT, Y));
        transcript.drag(RIGHT, Y);
        assertEquals("起点", transcript.selectedText());
        transcript.bottom();
        draw(turns, "", false);
        transcript.drag(RIGHT, 700);
        assertEquals(answer, transcript.selectedText());
        draw(turns, "", false);
        assertNotNull(canvas.find("chat_copy_0"));
    }
}
