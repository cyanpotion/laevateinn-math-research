package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

final class StudioReaderCornerTest {
    @TempDir Path home;

    @Test void onlyTheFooterChangesWhenCrossingTheClientWidthThreshold() throws IOException {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.screen = ResearchSession.Screen.READER;
            room.pdf = new BufferedImage(1080, 1500, BufferedImage.TYPE_INT_RGB);
            room.page = 1;
            room.pages = 3;
            room.edition = 2;
            room.readOffset = StudioReader.STRIDE;
            var chat = point(room, "chat");
            var next = point(room, "next");
            var up = point(room, "scroll_up");
            var zoom = point(room, "reader_zoom_in");
            var fit = point(room, "reader_fit");
            var paper = room.render().getRGB(0, 0, 1440, 753, null, 0, 1440);
            long revision = room.revision();
            room.readerWindowWidth(1081);
            assertEquals(revision, room.revision());
            room.readerWindowWidth(1080);
            room.readerWindowWidth(960);
            room.readerWindowWidth(0);
            assertEquals(revision + 1, room.revision());
            var avatar = point(room, "chat");
            assertTrue(avatar.path("x").asInt() > 1290 && avatar.path("y").asInt() > 760);
            assertNotEquals(chat, avatar);
            assertEquals(next, point(room, "next"));
            assertEquals(up, point(room, "scroll_up"));
            assertEquals(zoom, point(room, "reader_zoom_in"));
            assertEquals(fit, point(room, "reader_fit"));
            assertArrayEquals(paper, room.render().getRGB(0, 0, 1440, 753, null, 0, 1440));
            room.hover(avatar.path("x").asInt(), avatar.path("y").asInt());
            assertEquals("chat", room.hovered);
            assertArrayEquals(paper, room.render().getRGB(0, 0, 1440, 753, null, 0, 1440));
            click(room, chat);
            assertEquals(ResearchSession.Screen.READER, room.screen);
            room.readerWindowWidth(1440);
            assertEquals(chat, point(room, "chat"));
            assertEquals(1, room.page);
            assertEquals(2, room.edition);
            assertEquals(StudioReader.STRIDE, room.readOffset);
        }
    }

    @Test void narrowingDuringAPageSearchPreservesCancelAndDoesNotEnableChat() throws IOException {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            room.screen = ResearchSession.Screen.READER;
            room.progress = "正在检索当前 PDF";
            var cancel = point(room, "cancel");
            room.readerWindowWidth(960);
            assertEquals(cancel, point(room, "cancel"));
            assertTrue(room.state().path("controls").valueStream()
                    .noneMatch(c -> "chat".equals(c.path("id").asText())));
            assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", cancel));
        }
    }

    @Test @Timeout(60)
    void aLocalChatDraftAndTheReadingPositionSurviveResizingAndReturning() throws IOException, InterruptedException {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            var file = home.resolve("test.pdf");
            try (var doc = new PDDocument()) {
                doc.addPage(new PDPage());
                doc.addPage(new PDPage());
                doc.save(file.toFile());
            }
            room.notebook.importPdf(file);
            room.nativeEditor();
            room.readerWindowWidth(960);
            for (var id : new String[]{"library", "book_0", "reader", "next", "scroll_down"})
                room.execute("press", JSON.createObjectNode().put("id", id));
            click(room, point(room, "reader_zoom_in"));
            assertEquals(90, room.readZoom);
            int offset = room.readOffset;
            assertTrue(offset > 0);
            var avatar = point(room, "chat");
            assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", avatar));
            assertThrows(IllegalArgumentException.class,
                    () -> room.execute("press", JSON.createObjectNode().put("id", "chat")));
            click(room, avatar);
            assertTrue(room.chatOpen());
            room.chatText("未发草稿");
            int scope = room.textScope();
            long revision = room.revision();
            byte[] mask = room.screenshot();
            room.readerWindowWidth(1440);
            assertEquals(revision, room.revision());
            assertEquals(scope, room.textScope());
            room.chatText("🙂");
            assertArrayEquals(mask, room.screenshot());
            assertFalse(room.state().toString().contains("未发草稿"));
            // The reader attaches the current PDF asynchronously. Apply that result before reopening the same paper.
            awaitReading(room, room.chat.attachments());
            assertEquals("未发草稿🙂", room.chat.input.text());
            click(room, point(room, "chat_close"));
            assertEquals(ResearchSession.Screen.READER, room.screen);
            assertNotEquals(avatar, point(room, "chat"));
            room.readerWindowWidth(960);
            click(room, avatar);
            assertTrue(room.chatOpen());
            assertEquals(scope, room.textScope());
            assertEquals("未发草稿🙂", room.chat.input.text());
            room.chatKey(GLFW_KEY_ESCAPE, 0);
            assertEquals(ResearchSession.Screen.READER, room.screen);

            click(room, point(room, "reader_find"));
            assertTrue(room.formOpen());
            assertFalse(room.state().path("controls").valueStream()
                    .anyMatch(c -> "chat".equals(c.path("id").asText())));
            room.chatText("本机查询");
            revision = room.revision();
            room.readerWindowWidth(1440);
            assertEquals(revision, room.revision());
            assertTrue(room.formOpen());
            room.chatKey(GLFW_KEY_ESCAPE, 0);
            assertTrue(room.formOpen()); // Edited forms require an explicit discard.
            click(room, point(room, "form_cancel"));
            assertFalse(room.formOpen());
            assertNotEquals(avatar, point(room, "chat"));
            assertEquals(1, room.page);
            assertEquals(offset, room.readOffset);
            assertEquals(90, room.readZoom);
        }
    }

    @Test @Timeout(60)
    void reopeningBeforeTheFirstFrameKeepsTheDraftAndItsPdfSeparateFromAnotherPaper() throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            Path a = Files.write(home.resolve("trees.pdf"), PaperPdf.draft("Trees", "A tree has n - 1 edges."));
            Path b = Files.write(home.resolve("cycles.pdf"), PaperPdf.draft("Cycles", "A cycle has n edges."));
            String trees = room.notebook.importPdf(a).id();
            String cycles = room.notebook.importPdf(b).id();
            String firstPdf = ChatDocument.file(a).digest();
            String secondPdf = ChatDocument.file(b).digest();
            assertNotEquals(firstPdf, secondPdf);
            room.nativeEditor();
            openReaderChat(room, trees);
            int first = room.chatInputScope();
            var pending = room.chat.attachments();
            room.chatText("树的草稿🙂");

            // No tick between clicks. The first PDF has not been bound to a paper yet.
            click(room, point(room, "chat_close"));
            click(room, point(room, "chat"));
            assertTrue(pending.busy());
            assertNull(pending.automatic());
            assertNotEquals(first, room.chatInputScope());
            assertTrue(room.chat.input.text().isEmpty());
            awaitReading(room, pending);
            awaitReading(room, room.chat.attachments());
            assertTrue(room.chat.input.text().isEmpty());
            assertEquals(firstPdf, room.chat.attachments().automatic().digest());
            restoreDraft(room, first, "树的草稿🙂", firstPdf);

            click(room, point(room, "chat_close"));
            click(room, point(room, "reader_close"));
            openReaderChat(room, cycles);
            int second = room.chatInputScope();
            assertNotEquals(first, second);
            assertTrue(room.chat.input.text().isEmpty());
            room.chatText("环的草稿");
            awaitReading(room, room.chat.attachments());
            assertEquals(secondPdf, room.chat.attachments().automatic().digest());
            restoreDraft(room, first, "树的草稿🙂", firstPdf);
            assertFalse(room.chat.attachments().readingSamePaper(room));
            restoreDraft(room, second, "环的草稿", secondPdf);
            assertTrue(room.chat.attachments().readingSamePaper(room));
        }
    }

    private static void openReaderChat(ResearchSession room, String paper) {
        click(room, point(room, "library"));
        int row = room.papers.stream().map(p -> p.id()).toList().indexOf(paper);
        assertTrue(row >= 0);
        click(room, point(room, "book_" + row));
        click(room, point(room, "reader"));
        click(room, point(room, "chat"));
        assertTrue(room.chatOpen());
        assertEquals(paper, room.paper.id());
    }

    private static void awaitReading(ResearchSession room, StudioChatAttachments files) throws InterruptedException {
        while (files.busy()) {
            room.tick();
            Thread.sleep(5);
        }
        assertTrue(files.readingSamePaper(room), files.notice());
        assertEquals(room.page + 1, files.automatic().page());
    }

    private static void restoreDraft(ResearchSession room, int thread, String text, String digest) {
        click(room, point(room, "chat_history"));
        click(room, point(room, "chat_pick_" + thread));
        assertEquals(thread, room.chatInputScope());
        assertEquals(text, room.chat.input.text());
        assertEquals(1, room.chat.attachments().count());
        assertEquals(digest, room.chat.attachments().automatic().digest());
        assertFalse(room.state().toString().contains(text));
    }

    private static ObjectNode point(ResearchSession room, String id) {
        var control = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElseThrow();
        return JSON.createObjectNode().put("x", control.path("x").asInt()).put("y", control.path("y").asInt());
    }

    private static void click(ResearchSession room, ObjectNode point) {
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), point::toString);
    }
}
