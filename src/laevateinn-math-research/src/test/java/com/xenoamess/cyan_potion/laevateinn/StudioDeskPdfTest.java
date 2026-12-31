package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.StudioReaderTest.paint;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioDeskPdfTest {
    @TempDir Path home;

    @Test void theFirstViewHasNoPhantomPageOrWritingControls() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            s.screen = ResearchSession.Screen.READER;
            s.paper = s.notebook.store().create("paths", "路径与边");
            s.run = ResearchRun.start(s.paper.id(), 1);
            s.kind = Notebook.Kind.NOTES;
            assertTrue(StudioDeskPdf.active(s));
            assertEquals(Set.of("reader_close", "paper_tools", "paper_rename", "project_zip", "auto_start"),
                    paint(new StudioCanvas(), s));
            assertEquals(0, StudioDeskPdf.latest(s));
            s.kind = Notebook.Kind.IMPORTED;
            assertFalse(StudioDeskPdf.active(s));
            s.kind = Notebook.Kind.COMPLETED;
            assertTrue(StudioDeskPdf.active(s));
            s.screen = ResearchSession.Screen.DESK;
            assertFalse(StudioDeskPdf.active(s));
        }
    }

    @Test void aLaterPdfAndASourceOnlySaveLeaveTheReadersPageAndScaleAlone() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var topic = s.notebook.topics().add("路径上的边数与顶点数".repeat(4), "How many edges does a path have?");
            String id = s.notebook.start(topic.id(), "stable").id();
            s.notebook.saveDraft(id, "Paths", "Count the vertices.\n".repeat(90));
            for (String button : List.of("library", "book_0", "reader", "reader_fit", "next", "scroll_down"))
                press(s, button);
            assertTrue(StudioDeskPdf.active(s));
            var canvas = new StudioCanvas();
            var controls = paint(canvas, s);
            assertTrue(controls.containsAll(Set.of("reader_close", "paper_tools", "reader_whole", "reader_fit",
                    "reader_find", "reader_mark", "reader_jump", "reading_open", "previous", "next",
                    "scroll_up", "scroll_down", "desk_cite", "chat", "project_zip", "auto_start")));
            for (String button : List.of("desk_cite", "chat", "paper_rename", "project_zip", "auto_start")) {
                assertTrue(canvas.find(button).nativeOnly());
                assertThrows(IllegalArgumentException.class, () -> press(s, button));
            }
            assertFalse(controls.contains("older"));
            assertFalse(controls.contains("newer"));
            var page = s.pdf;
            var store = s.notebook.store();
            store.saveDraft(id, "second source", null);
            store.saveDraft(id, "third source", PaperPdf.draft("Paths", "Count the edges."));
            s.paper = store.saveDraft(id, "fourth source", null);
            assertEquals(3, StudioDeskPdf.latest(s));
            assertEquals(3, StudioDeskPdf.adjacent(s, 1));
            assertTrue(paint(canvas, s).contains("newer"));
            assertEquals(1, s.edition);
            assertEquals(1, s.page);
            assertEquals(100, s.readZoom);
            assertEquals(StudioReader.STRIDE, s.readOffset);
            assertSame(page, s.pdf);
            assertArrayEquals(page.getRGB(0, s.readOffset, 1080, 620, null, 0, 1080),
                    canvas.frame.getRGB(180, 170, 1080, 620, null, 0, 1080));

            s.progress = "正在本机查找本版 PDF 的文字…";
            var searching = paint(canvas, s);
            assertFalse(searching.contains("chat"));
            assertFalse(searching.contains("desk_cite"));
            assertTrue(canvas.find("cancel").nativeOnly());
            s.edition = 3;
            assertEquals(1, StudioDeskPdf.adjacent(s, -1));
            assertEquals(0, StudioDeskPdf.adjacent(s, 1));
        }
    }

    @Test void wholePageUsesTheLargestFittingPercentageEvenForAnUnusuallyTallPage() throws IOException {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            s.screen = ResearchSession.Screen.READER;
            s.paper = s.notebook.store().create("tall", "Long paper");
            s.run = ResearchRun.start(s.paper.id(), 1);
            s.kind = Notebook.Kind.NOTES;
            for (var size : List.of(new int[]{1080, 1500}, new int[]{1080, 1513}, new int[]{2160, 3000},
                    new int[]{1080, 8192}, new int[]{1080, 540})) {
                s.pdf = new BufferedImage(size[0], size[1], BufferedImage.TYPE_BYTE_GRAY);
                s.readOffset = 140;
                StudioReader.whole(s);
                assertEquals(0, s.readOffset);
                assertEquals(0, StudioReader.maxOffset(s.pdf, s.readZoom));
                assertTrue(s.readZoom == 100 || StudioReader.maxOffset(s.pdf, s.readZoom + 1) > 0);
                if (s.readZoom < 90) {
                    int whole = s.readZoom;
                    StudioReader.zoom(s, 1);
                    assertEquals(whole + 10, s.readZoom);
                    StudioReader.zoom(s, -1);
                    assertEquals(whole, s.readZoom);
                }
                StudioReader.zoom(s, 0);
                assertEquals(100, s.readZoom);
            }
        }
    }

    private static void press(ResearchSession s, String id) {
        assertTrue(s.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
    }
}
