package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

class StudioPaperRenameJourneyTest {
    @TempDir Path home;

    @Test void deskAndReaderRenameOneLocalEntryWithoutChangingItsPdf() throws Exception {
        Path profile = home.resolve("profile");
        byte[] original = PaperPdf.draft("Finite trees", "Two paths meet at a vertex.");
        Path file = Files.write(home.resolve("trees.pdf"), original);
        var book = new Notebook(home, profile).importPdf(file);
        try (var room = new ResearchSession(home, profile, false)) {
            room.nativeEditor();
            open(room);
            edit(room, "有限树上的路");
            assertEquals("有限树上的路", room.displayTitle(room.paper), room.message);
            click(room, "reader");
            edit(room, "有限树 · 修订");
            assertEquals("有限树 · 修订", room.displayTitle(room.paper), room.message);
        }
        try (var room = new ResearchSession(home, profile, false)) {
            room.nativeEditor();
            open(room);
            assertEquals(book.id(), room.paper.id());
            assertEquals(book.title(), room.paper.title());
            assertEquals("有限树 · 修订", room.displayTitle(room.paper));
            assertArrayEquals(original, Files.readAllBytes(room.paper.versions().getFirst().pdf().orElseThrow()));
            click(room, "paper_rename");
            StudioPaperNames.rename(room.notebook.store(), room.paper, "有限树 · 修订", "另一窗口的名称");
            click(room, "form_confirm");
            assertEquals("另一窗口的名称", room.displayTitle(room.paper));
            assertTrue(room.message.contains("已变化"), room.message);
            edit(room, book.title());
            assertEquals(book.title(), room.displayTitle(room.paper));
        }
        assertArrayEquals(original, Files.readAllBytes(file));
    }

    private void open(ResearchSession room) {
        click(room, "library");
        click(room, "book_0");
    }

    private void edit(ResearchSession room, String name) {
        assertThrows(IllegalArgumentException.class,
                () -> room.execute("press", JSON.createObjectNode().put("id", "paper_rename")));
        click(room, "paper_rename");
        assertTrue(room.formOpen());
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText(name);
        click(room, "form_confirm");
        assertFalse(room.formOpen());
    }

    private void click(ResearchSession room, String id) {
        var control = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElseThrow(() -> new AssertionError(id));
        int x = control.path("x").asInt(), y = control.path("y").asInt();
        var point = JSON.createObjectNode().put("x", x).put("y", y);
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), () -> id + " " + room.message);
        room.nativeRelease(x, y);
    }
}
