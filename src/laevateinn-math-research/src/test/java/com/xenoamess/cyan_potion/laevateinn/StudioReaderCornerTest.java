package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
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

    @Test void aLocalChatDraftAndTheReadingPositionSurviveResizingAndReturning() throws IOException {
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
            click(room, point(room, "chat_close"));
            assertEquals(ResearchSession.Screen.READER, room.screen);
            assertNotEquals(avatar, point(room, "chat"));
            room.readerWindowWidth(960);
            click(room, avatar);
            assertTrue(room.chatOpen());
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

    private static ObjectNode point(ResearchSession room, String id) {
        var control = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElseThrow();
        return JSON.createObjectNode().put("x", control.path("x").asInt()).put("y", control.path("y").asInt());
    }

    private static void click(ResearchSession room, ObjectNode point) {
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), point::toString);
    }
}
