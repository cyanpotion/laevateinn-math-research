package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioPaperHeaderTest {
    @TempDir Path home;

    @Test void emptyPdfAndToolsKeepThePausedManuscriptAndItsUnsentDraft() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var paper = s.notebook.start(s.notebook.topics().add("Trees", "Count the edges.").id(), "stable");
            s.notebook.saveRun(paper.id(), s.notebook.run(paper.id()).orElseThrow().pause());
            s.nativeEditor();
            press(s, "library", "book_0");
            var input = s.state().required("controls").valueStream()
                    .filter(c -> "desk_input".equals(c.path("id").asText())).findFirst().orElseThrow();
            int x = input.required("x").asInt(), y = input.required("y").asInt();
            assertTrue(s.input("ui_click", JSON.createObjectNode().put("x", x).put("y", y)).path("ok").asBoolean());
            s.nativeRelease(x, y);
            s.chatText("尚未发送的插话");
            var desk = header(s, "desk_resume", "reader", "paper_tools");
            press(s, "reader");
            assertTrue(StudioDeskPdf.active(s));
            assertNull(s.pdf);
            assertEquals(desk, header(s, "desk_resume", "reader_close", "paper_tools"));
            press(s, "paper_tools");
            assertEquals(desk, header(s, "desk_resume", "reader_close", "reader"));
            press(s, "manuscript_back");
            assertTrue(StudioDeskPdf.active(s));
            press(s, "paper_tools", "reader_close");
            assertTrue(StudioConversationDesk.active(s));
            press(s, "paper_tools", "manuscript_back");
            assertTrue(StudioConversationDesk.active(s));
            assertEquals(paper.id(), s.paper.id());
            assertEquals("尚未发送的插话", s.conversation.current(s).composer.input.text());
            assertTrue(s.run.instructions().isEmpty());
        }
    }

    @Test void returningToThePdfOrSelectingItFromToolsRestoresTheExactPage() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var paper = s.notebook.start(s.notebook.topics().add("Paths", "Count the paths.").id(), "stable");
            s.notebook.saveDraft(paper.id(), "Paths", "A finite path.\n".repeat(96));
            press(s, "library", "book_0");
            var desk = header(s, "auto_start", "reader", "paper_tools");
            press(s, "reader", "reader_fit", "next", "reader_zoom_out", "scroll_down");
            assertEquals(desk, header(s, "auto_start", "reader_close", "paper_tools"));
            var page = s.render().getRGB(180, 170, 1080, 620, null, 0, 1080);
            for (var action : List.of("manuscript_back", "ESCAPE", "reader")) {
                if ("reader".equals(action)) press(s, "reader_close");
                press(s, "paper_tools");
                assertEquals(desk, header(s, "auto_start", "reader_close", "reader"));
                if (action.equals("ESCAPE"))
                    assertTrue(s.input("ui_key", JSON.createObjectNode().put("key", action)).path("ok").asBoolean());
                else press(s, action);
                assertTrue(StudioDeskPdf.active(s));
                assertEquals(paper.id(), s.paper.id());
                assertEquals(1, s.edition);
                assertEquals(1, s.page);
                assertEquals(90, s.readZoom);
                assertEquals(StudioReader.STRIDE, s.readOffset);
                assertArrayEquals(page, s.render().getRGB(180, 170, 1080, 620, null, 0, 1080));
            }
        }
    }

    private static List<StudioCanvas.Control> header(ResearchSession s, String action, String first, String second)
            throws IOException {
        var c = new StudioCanvas();
        c.paint(s);
        var expected = new HashSet<>(Set.of("paper_rename", "project_zip", action, first, second));
        var fixed = List.of(c.find("paper_rename"), c.find("project_zip"), c.find(action));
        for (var control : c.controls) {
            if ("project_zip".equals(control.id())) assertEquals(110, control.y());
            if (control.y() != 110) continue;
            assertTrue(expected.remove(control.id()), control.id());
            assertEquals(fixed.contains(control), control.nativeOnly(), control.id());
            assertEquals(control.id(), c.hit(control.x() + control.w() / 2, control.y() + control.h() / 2));
        }
        assertTrue(expected.isEmpty(), expected::toString);
        return fixed;
    }

    private static void press(ResearchSession s, String... actions) {
        for (String id : actions)
            assertTrue(s.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }
}
