package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.sources.ReadingPassages.Passage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** One notebook archives new editions on disk while another session reads through its desktop controls. */
final class StudioDeskReadingTest {
    @TempDir Path home;

    @Test void newEditionsLeaveTheOldPageAndItsUnsentQuestionIntact() throws IOException {
        var profile = home.resolve("profile");
        var writer = new Notebook(home, profile);
        var card = writer.topics().add("路径的边数", "Count the edges in a path.");
        String id = writer.start(card.id(), "stable").id();
        try (var s = new ResearchSession(home, profile, false)) {
            click(s, "library", "book_0", "desk_input");
            int scope = s.textScope();
            s.chatText("请解释");
            click(s, "reader");
            assertTrue(s.state().path("deskPdf").asBoolean());
            assertEquals(0, s.state().path("pages").asInt());
            assertFalse(has(s, "desk_cite"));

            String cases = IntStream.rangeClosed(1, 90).mapToObj(n -> "Path of order " + n + ".")
                    .collect(Collectors.joining("\n"));
            writer.saveDraft(id, 0, "Paths", cases);
            s.refreshAutomatic(id, false);
            assertTrue(s.state().path("pages").asInt() > 1);
            click(s, "reader_whole");
            assertFalse(has(s, "scroll_down"));
            click(s, "reader_mark");
            assertTrue(s.state().path("bookmarked").asBoolean());
            click(s, "reader_fit", "reader_zoom_out", "next", "scroll_down", "scroll_down");
            int[] pixels = secondPage(s);

            // The intermediate source-only save has no readable page to switch to.
            var store = writer.store();
            store.saveDraft(id, 1, store.readVersion(id, 1), null);
            s.refreshAutomatic(id, false);
            assertEquals(2, s.state().path("versions").asInt());
            assertFalse(has(s, "newer"));
            assertArrayEquals(pixels, secondPage(s));
            writer.saveDraft(id, 2, "Revised paths", "A path on n vertices has n - 1 edges.");
            s.refreshAutomatic(id, true);
            assertEquals(3, s.state().path("versions").asInt());
            assertTrue(has(s, "newer"));
            assertArrayEquals(pixels, secondPage(s));
            click(s, "room", "desk");
            assertArrayEquals(pixels, secondPage(s));

            String hash = StudioReadTools.hash(writer.readingPdf(id, 1).bytes());
            var selected = new Passage(2, 1, "Path of order 72.");
            s.readTools.locate(selected, "different version");
            assertNull(s.readTools.passage(s));
            s.readTools.locate(new Passage(1, 1, "Other page."), hash);
            assertNull(s.readTools.passage(s));
            s.readTools.locate(selected, hash);
            assertEquals(selected, s.readTools.passage(s));
            click(s, "desk_cite");
            assertTrue(s.state().path("deskConversation").asBoolean());
            assertFalse(s.chatOpen());
            assertTrue(s.textOpen());
            assertEquals(scope, s.textScope());
            s.chatText("第二页中的归纳步骤。");
            assertTrue(has(s, "desk_uncite"));
            click(s, "reader");
            assertArrayEquals(pixels, secondPage(s));
            click(s, "newer");
            assertEquals(3, s.state().path("edition").asInt());
            assertEquals(1, s.state().path("pages").asInt());
            assertEquals(0, s.state().path("bookmarkCount").asInt());
            assertFalse(has(s, "newer"));
            click(s, "reader_close");
            assertTrue(has(s, "desk_uncite"));
            assertTrue(s.run.instructions().isEmpty());
            click(s, "desk_send");
            var instructions = writer.run(id).orElseThrow().instructions();
            assertEquals(1, instructions.size());
            String text = instructions.getFirst().text();
            assertTrue(text.contains("引用 PDF 第 1 版 · 第 2 页"), text);
            assertTrue(text.contains("原文「Path of order 72.」"), text);
            assertFalse(text.contains("Other page."), text);
            assertTrue(text.endsWith("请解释第二页中的归纳步骤。"), text);
            assertFalse(has(s, "desk_uncite"));
            click(s, "reader", "older");
            assertEquals(1, s.state().path("edition").asInt());
            assertTrue(s.state().path("deskPdf").asBoolean());
        }
    }

    @Test void importedDocumentsKeepTheirOwnReaderAndDoNotBorrowAPapersControls() throws IOException {
        var profile = home.resolve("profile");
        var writer = new Notebook(home, profile);
        var card = writer.topics().add("树的边数", "Count the edges in a tree.");
        String id = writer.start(card.id(), "stable").id();
        writer.saveDraft(id, "Trees", "An acyclic connected graph.");
        var file = Files.write(home.resolve("cycles.pdf"), PaperPdf.draft("Cycles", "Cycle.\n".repeat(52)));
        String imported = writer.importPdf(file).id();
        try (var s = new ResearchSession(home, profile, false)) {
            reopen(s, id);
            click(s, "reader", "scroll_down");
            assertTrue(has(s, "desk_cite"));
            reopen(s, imported);
            click(s, "reader", "next");
            assertEquals("READER", s.state().path("screen").asText());
            assertFalse(s.state().path("deskPdf").asBoolean());
            assertFalse(has(s, "desk_cite"));
            assertFalse(has(s, "reader_whole"));
            assertTrue(has(s, "reader_find"));
            assertTrue(has(s, "chat"));
            assertEquals(2, s.state().path("page").asInt());
            click(s, "reader_close");
            assertFalse(s.state().path("deskConversation").asBoolean());
            assertFalse(has(s, "desk_input"));
            assertTrue(writer.run(imported).isEmpty());
            reopen(s, id);
            assertTrue(s.state().path("deskPdf").asBoolean());
            assertEquals(1, s.state().path("page").asInt());
            assertEquals(StudioReader.STRIDE, s.state().path("readOffset").asInt());
        }
    }

    private static int[] secondPage(ResearchSession s) {
        var state = s.state();
        assertTrue(state.path("deskPdf").asBoolean());
        assertEquals(1, state.path("edition").asInt());
        assertEquals(2, state.path("page").asInt());
        assertEquals(1, state.path("bookmarkCount").asInt());
        assertEquals(90, state.path("readZoom").asInt());
        assertEquals(2 * StudioReader.STRIDE, state.path("readOffset").asInt());
        return s.render().getRGB(180, 170, 1080, 620, null, 0, 1080);
    }

    private static void reopen(ResearchSession s, String id) {
        click(s, "library");
        int index = s.papers.stream().map(p -> p.id()).toList().indexOf(id);
        assertTrue(index >= 0);
        click(s, "book_" + index);
        assertEquals(id, s.paper.id());
    }

    private static boolean has(ResearchSession s, String id) {
        return s.state().path("controls").valueStream().anyMatch(c -> id.equals(c.path("id").asText()));
    }

    private static void click(ResearchSession s, String... actions) {
        for (String id : actions) {
            JsonNode at = s.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                    .findFirst().orElseThrow(() -> new AssertionError(id + " unavailable on " + s.screen));
            var point = JSON.createObjectNode().put("x", at.get("x").asInt()).put("y", at.get("y").asInt());
            assertTrue(s.input("ui_click", point).path("ok").asBoolean(), id);
        }
    }
}
