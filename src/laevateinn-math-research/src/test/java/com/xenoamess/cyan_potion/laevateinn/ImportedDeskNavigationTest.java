package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class ImportedDeskNavigationTest {
    @Test void importedPdfHasReadingToolsButNoRouteToResearchRecords(@TempDir Path home) throws Exception {
        var pdf = home.resolve("reader.pdf");
        try (var document = new PDDocument()) {
            document.addPage(new PDPage());
            document.addPage(new PDPage());
            document.save(pdf.toFile());
        }
        var profile = home.resolve("profile");
        var id = new Notebook(home, profile).importPdf(pdf).id();
        try (var room = new ResearchSession(home, profile, false)) {
            press(room, "library");
            press(room, "book_0");
            noRecord(room, ResearchSession.Screen.DESK);
            assertTrue(control(room, "reader").isObject());
            var desk = new StudioCanvas();
            desk.paint(room);
            var explain = desk.find("chat");
            var topic = desk.find("legacy_topic");
            assertEquals("讲解这份 PDF", StudioCanvas.chatLabel(room));
            assertEquals(1, desk.controls.stream().filter(b -> b.id().equals("chat")).count());
            assertTrue(explain.nativeOnly());
            assertEquals(topic.y(), explain.y());
            assertTrue(explain.x() > 730 && explain.x() + explain.w() < topic.x());
            assertTrue(explain.y() + explain.h() < 743);
            assertTrue((desk.frame.getRGB(explain.x() + 9, explain.y() + 24) >> 16 & 255) > 200);
            assertEquals("", desk.hit(1273, 818), "The old footer position must not open a second chat");
            assertThrows(IllegalArgumentException.class, () -> press(room, "chat"));
            room.progress = "正在检查";
            desk.paint(room);
            assertNull(desk.find("chat"));
            assertNotNull(desk.find("cancel"));
            room.progress = "";
            key(room, "RIGHT");
            assertEquals(1, room.page);
            local(room, "chat");
            var attachments = room.chat.attachments();
            await(room, attachments);
            assertEquals(1, attachments.count());
            assertEquals(2, attachments.documents().getFirst().page());
            assertTrue(room.chat.examples().getFirst().contains("第 2 页"));
            local(room, "chat_example_0");
            assertTrue(room.chat.input.text().contains("第 2 页"));
            assertTrue(room.chat.input.text().contains("直观解释"));
            assertFalse(room.chat.busy() || room.approval.showing());
            local(room, "chat_close");
            assertEquals(1, room.page);
            key(room, "LEFT");
            assertEquals(0, room.page);
            press(room, "paper_tools");
            noRecord(room, ResearchSession.Screen.PAPER_TOOLS);
            press(room, "assistants");
            noRecord(room, ResearchSession.Screen.ASSISTANTS);
            assertTrue(room.message.contains("论文工具"));
            key(room, "ESCAPE");
            noRecord(room, ResearchSession.Screen.PAPER_TOOLS);
            key(room, "ESCAPE");
            noRecord(room, ResearchSession.Screen.DESK);

            press(room, "more");
            press(room, "resources");
            noRecord(room, ResearchSession.Screen.RESOURCES);
            press(room, "desk");
            assertTrue(control(room, "chat").path("nativeOnly").asBoolean());
            room.readerWindowWidth(960);
            press(room, "reader");
            noRecord(room, ResearchSession.Screen.READER);
            assertEquals("讲解这一页", StudioCanvas.chatLabel(room));
            local(room, "chat");
            assertTrue(room.chatOpen());
            await(room, attachments);
            assertEquals(1, attachments.count());
            assertEquals(1, attachments.documents().getFirst().page());
            assertEquals(3, room.chat.examples().size());
            assertFalse(room.state().toString().contains("reader.pdf"));
            key(room, "ESCAPE");
            noRecord(room, ResearchSession.Screen.READER);
            key(room, "ESCAPE");
            noRecord(room, ResearchSession.Screen.DESK);
            var dialogs = new ArrayList<String>();
            room.editor = (title, text, accept) -> dialogs.add(title);
            local(room, "legacy_topic");
            assertTrue(dialogs.getFirst().contains("后续问题"));
            assertTrue(room.notebook.run(id).isEmpty());
        }
    }

    private static void await(ResearchSession room, StudioChatAttachments files) throws Exception {
        long start = System.nanoTime();
        while (files.busy()) {
            assertTrue(System.nanoTime() - start < 30_000_000_000L);
            room.tick();
            Thread.sleep(5);
        }
        assertEquals("", files.notice());
    }

    private static void noRecord(ResearchSession room, ResearchSession.Screen expected) {
        assertEquals(expected, room.screen);
        var state = room.state();
        assertFalse(state.path("controls").valueStream().anyMatch(c -> "research_record".equals(c.path("id").asText())));
        assertFalse(state.path("shortcuts").toString().contains("research_record"));
        assertThrows(IllegalArgumentException.class, () -> press(room, "research_record"));
        assertEquals(expected, room.screen);
    }

    private static JsonNode control(ResearchSession room, String id) {
        return room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id));
    }

    private static void local(ResearchSession room, String id) {
        var button = control(room, id);
        assertTrue(button.path("nativeOnly").asBoolean());
        var point = JSON.createObjectNode().put("x", button.get("x").asInt()).put("y", button.get("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), () -> room.message);
    }

    private static void key(ResearchSession room, String key) {
        assertTrue(room.input("ui_key", JSON.createObjectNode().put("key", key)).path("ok").asBoolean());
    }

    private static void press(ResearchSession room, String id) {
        room.execute("press", JSON.createObjectNode().put("id", id));
    }
}
