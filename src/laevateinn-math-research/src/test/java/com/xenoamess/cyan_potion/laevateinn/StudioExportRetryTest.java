package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioExportRetryTest {
    @TempDir static Path home;
    @TempDir Path output;
    private ResearchSession room;
    private record Prompt(String text, Consumer<String> accept) {}
    private final ArrayDeque<Prompt> prompts = new ArrayDeque<>();

    @BeforeAll static void archive() throws IOException {
        StudioReproductionTest.installReproductionRules(home);
        var book = new Notebook(home, home.resolve("profile"));
        String id = book.start(book.topics().add("Paths", "How long is the path?").id(), "stable").id();
        book.saveDraft(id, "Old paths", "The first path has three edges.");
        book.saveDraft(id, "New paths", "The second path has four edges.");
    }

    @BeforeEach void openHistoricalEdition() throws IOException {
        room = new ResearchSession(home, output.resolve("profile"), true);
        room.editor = (title, text, accept) -> prompts.add(new Prompt(text, accept));
        for (String id : List.of("library", "book_0", "reader", "older", "paper_tools")) {
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean());
        }
    }

    @AfterEach void close() {
        room.close();
    }

    private Consumer<String> open(String id) {
        var button = room.state().path("controls").valueStream()
                .filter(control -> id.equals(control.path("id").asText())).findFirst().orElseThrow();
        assertTrue(button.path("nativeOnly").asBoolean());
        var click = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(room.input("ui_click", click).path("ok").asBoolean(), room.message);
        assertEquals(1, prompts.size());
        var prompt = prompts.remove();
        assertEquals("", prompt.text);
        return prompt.accept;
    }

    private void exportSnapshot() throws IOException {
        Path target = output.resolve("retry.zip");
        open("export_zip").accept(target.toString());
        var preview = prompts.remove();
        assertTrue(preview.text.contains("第 1 稿 · LaTeX 源码和 PDF"));
        preview.accept.accept(preview.text);
        assertEquals(1, ReproductionBundle.verify(target).manifest().version());
        assertTrue(room.message.contains("已在本机保存"), room.message);
    }

    @Test void snapshotRetryAfterDirectoryConflictAsksAgainForMaterialsAndKeepsTheFolder() throws IOException {
        Path folder = Files.createDirectory(output.resolve("private-name.zip"));
        Path existing = Files.writeString(folder.resolve("data"), "keep");
        open("export_zip").accept(folder + "\n仅 PDF");
        assertFolderConflict();
        exportSnapshot();
        assertEquals("keep", Files.readString(existing));
    }

    @Test void rebuiltPackageReportsAnOccupiedDirectoryBeforeCheckingManuscript() throws IOException {
        Path folder = Files.createDirectory(output.resolve("private-name.zip"));
        open("rebuild_zip").accept(folder.toString());
        assertFolderConflict();
        assertTrue(Files.isDirectory(folder));
    }

    private void assertFolderConflict() {
        assertTrue(prompts.isEmpty());
        assertFalse(room.researchInProgress());
        assertTrue(room.message.contains("文件夹") && room.message.contains("重名"), room.message);
        assertFalse(room.message.contains("private-name"));
    }

    @Test void cancellingTheRebuildPromptCannotLeaveThePreviousSnapshotSuccessOnScreen() throws IOException {
        exportSnapshot();
        // The native editor never invokes the callback on cancellation.
        open("rebuild_zip");
        assertTrue(room.message.contains("脱敏包") && room.message.contains("尚未"), room.message);
        assertFalse(room.message.contains("已在本机保存"));
    }

    @Test @Timeout(90)
    void changingEditionBeforeTheFinalRebuildApprovalInvalidatesThePrompt() throws InterruptedException {
        Path target = output.resolve("stale.zip");
        open("rebuild_zip").accept(target.toString());
        while (room.researchInProgress()) {
            room.tick();
            Thread.sleep(10);
        }
        assertEquals(1, prompts.size(), room.report);
        var preview = prompts.remove();
        assertTrue(preview.text.contains("The first path has three edges."));
        room.execute("press", JSON.createObjectNode().put("id", "newer"));
        assertEquals(2, room.edition);
        preview.accept.accept(preview.text);
        assertFalse(room.researchInProgress());
        assertFalse(Files.exists(target));
    }
}
