package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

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

    @Test void formGripScrollsInsteadOfSelectingTheManuscript(@TempDir Path home) throws Exception {
        try (var s = new ResearchSession(home, home.resolve("player"), false)) {
            s.nativeEditor();
            var submitted = new ArrayList<String>();
            String draft = "开头\r\n" + "正文𝑥\r\n".repeat(80) + "末行";
            s.form.request("稿件", draft, submitted::add);
            press(s, 832, 293);
            s.hover(711, 516);
            s.nativeRelease(560, 880);
            s.hover(832, 291);
            // Click the first column of the bottom visible row. It should be the last line.
            press(s, 92, 631);
            s.nativeRelease(92, 631);
            s.chatText("★");
            s.chatKey(GLFW_KEY_ENTER, GLFW_MOD_CONTROL);
            assertEquals(List.of(draft.replace("末行", "★末行")), submitted);
        }
    }

    @Test void formTrackLeavesExistingSelectionIntact(@TempDir Path home) throws Exception {
        try (var s = new ResearchSession(home, home.resolve("player"), false)) {
            s.nativeEditor();
            var submitted = new ArrayList<String>();
            s.form.request("稿件", "首段\n".repeat(80), submitted::add);
            s.chatKey(GLFW_KEY_RIGHT, GLFW_MOD_SHIFT);
            press(s, 832, 641);
            s.nativeRelease(832, 641);
            s.chatText("中");
            s.chatKey(GLFW_KEY_ENTER, GLFW_MOD_CONTROL);
            assertEquals(List.of("中段\n" + "首段\n".repeat(79)), submitted);
        }
    }

    @Test void pdfTrackSeeksWithinOnePageAndDoesNotInterceptReaderButtons(@TempDir Path home) throws Exception {
        try (var s = new ResearchSession(home, home.resolve("player"), false)) {
            s.screen = ResearchSession.Screen.READER;
            s.pdf = new BufferedImage(1080, 1500, BufferedImage.TYPE_INT_RGB);
            s.pages = 1;
            press(s, 1267, 130);
            s.hover(940, 320);
            assertTrue(s.readOffset > 0 && s.readOffset < 580);
            s.nativeRelease(100, 850);
            assertEquals(580, s.readOffset);
            press(s, 1267, 110);
            s.nativeRelease(1267, 110);
            assertEquals(0, s.readOffset);
            press(s, 1276, 530);
            s.nativeRelease(1276, 530);
            assertEquals(100, s.readZoom);
            assertEquals(0, s.page);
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
