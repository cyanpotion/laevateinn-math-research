package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioChatFollowTest {
    private static final String QUESTION = "然后呢？";
    private static final String STEPS = "推导步骤\n".repeat(24);
    private final StudioChatTranscript transcript = new StudioChatTranscript();
    private final StudioCanvas canvas = new StudioCanvas();

    StudioChatFollowTest() throws IOException { }

    private void paint(String text, boolean complete) {
        canvas.controls.clear();
        canvas.g = canvas.frame.createGraphics();
        try {
            if (complete) transcript.paint(canvas, List.of(new Turn(QUESTION, text)), "", "", false, "");
            else transcript.paint(canvas, List.of(), QUESTION, text, true, "");
        } finally {
            canvas.g.dispose();
        }
    }

    @Test void closingDisplayMathCanBringTheReaderBackToTheEnd() {
        String fragment = STEPS + "$$\nx\n$";
        paint(fragment, false);
        transcript.scroll(0.25);
        paint(fragment, false);
        assertNotNull(canvas.find("chat_bottom"));

        // The three literal lines now fit on one line, bringing the footer back into view.
        String closed = fragment + "$\n";
        paint(closed, false);
        assertNull(canvas.find("chat_bottom"));
        paint(closed + STEPS, false);
        assertNull(canvas.find("chat_bottom"));
        assertNull(canvas.find("chat_copy_0"));

        paint(closed + STEPS, true);
        var copy = canvas.find("chat_copy_0");
        assertNotNull(copy);
        assertTrue(copy.nativeOnly());
        assertEquals(copy.id(), canvas.hit(copy.x() + copy.w() / 2, copy.y() + copy.h() / 2));
    }

    @Test void fractionalWheelMovementBackToTheLastPixelResumesFollowing() {
        paint(STEPS, false);
        transcript.scroll(1);
        transcript.scroll(-0.999);
        paint(STEPS, false);
        assertNull(canvas.find("chat_bottom"));
        paint(STEPS + STEPS, true);
        assertNotNull(canvas.find("chat_copy_0"));
    }

    @Test void smallWheelMovementsAccumulateAcrossRepaints() {
        paint(STEPS, false);
        transcript.scroll(0.005);
        paint(STEPS, false);
        assertNull(canvas.find("chat_bottom"));
        transcript.scroll(0.005);
        paint(STEPS, false);
        assertNotNull(canvas.find("chat_bottom"));
        paint(STEPS + STEPS, true);
        assertNull(canvas.find("chat_copy_0"));
    }
}
