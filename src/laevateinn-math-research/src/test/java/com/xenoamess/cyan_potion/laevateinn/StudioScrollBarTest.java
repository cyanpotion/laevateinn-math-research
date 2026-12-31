package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class StudioScrollBarTest {
    private static void press(ResearchSession s, int x, int y) {
        assertTrue(s.input("ui_click", JsonNodeFactory.instance.objectNode().put("x", x).put("y", y))
                .path("ok").asBoolean());
    }

    @Test void conversationUsesDesktopCoordinatesAndEndsCaptureOnReleaseOrFocusLoss(@TempDir Path home)
            throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, (id, browser) -> fail("No browser"));
        try (var s = new ResearchSession(home, profile, false, advisor)) {
            s.accounts.refresh.close();
            advisor.login(advisor.addAccount("Synthetic"));
            assertTrue(advisor.followPriority());
            s.chat.open(s);
            var dialogue = s.chat.dialogue;
            assertTrue(dialogue.completed(s, dialogue.begin(s, "Explain"), "A line of text.\n".repeat(90)));
            s.render();
            var transcript = s.chat.transcript;
            assertEquals(-1, transcript.reading());
            press(s, 823, 623);
            s.hover(600, 350);
            assertTrue(transcript.reading() > 0);
            s.nativeRelease(640, 130);
            assertEquals(0, transcript.reading());
            s.hover(823, 625);
            assertEquals(0, transcript.reading());
            press(s, 823, 154);
            s.hover(823, 300);
            double held = transcript.reading();
            assertTrue(held > 0);
            s.cancelChatDrag();
            s.nativeRelease(823, 699);
            assertEquals(held, transcript.reading());
            press(s, 824, 630);
            s.nativeRelease(824, 689);
            assertEquals(-1, transcript.reading());
            assertFalse(transcript.hasSelection());
        }
    }

    @Test void newViewportCannotInheritAnotherPanelsDrag() throws Exception {
        var c = new StudioCanvas();
        c.g = c.frame.createGraphics();
        try {
            var bar = c.scrollBar;
            double[] pixel = { 400 };
            StudioScrollBar.paint(c, this, 100, 25, 100, 20, pixel[0], 800, value -> pixel[0] = value);
            assertFalse(bar.press(93, 79));
            assertTrue(bar.press(95, 79));
            assertEquals(400, pixel[0]);
            bar.drag(89);
            assertEquals(500, pixel[0]);
            bar.beginFrame();
            StudioScrollBar.paint(c, new Object(), 100, 25, 100, 20, 0, 800, value -> fail());
            bar.endFrame(false);
            assertFalse(bar.dragging());
            bar.drag(123);
            bar.endFrame(true);
            assertFalse(bar.press(100, 75));
        } finally {
            c.g.dispose();
        }
    }
}
