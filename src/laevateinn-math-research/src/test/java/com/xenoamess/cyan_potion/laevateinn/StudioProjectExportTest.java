package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.window.LocalFilePicker;
import org.junit.jupiter.api.AfterEach;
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
import java.util.zip.ZipFile;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_A;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL;

@Timeout(90)
final class StudioProjectExportTest {
    @TempDir Path home;
    @TempDir Path output;
    private ResearchSession room;
    private String paperId;

    @BeforeEach void open() throws IOException {
        room = new ResearchSession(home, home.resolve("profile"), false);
        room.nativeEditor();
        var card = room.notebook.topics().add("Paths", "How long is the path?");
        paperId = room.notebook.start(card.id(), "stable").id();
    }

    @AfterEach void close() {
        room.close();
    }

    @Test void legacyWorkspaceIsCopiedOffTheUiThreadAndOnlyOnce() throws Exception {
        var legacy = Files.createDirectories(home.resolve("research-workspaces/paper-" + paperId));
        Path draft = Files.writeString(legacy.resolve("notes.txt"), "edited before the upgrade");
        click("library", "book_0");
        assertTrue(room.importingWorkspace());
        assertTrue(room.progress.contains("旧工作稿"));
        assertTrue(controlExists("cancel"));
        assertFalse(controlExists("project_zip"));
        finish();
        assertFalse(room.importingWorkspace());
        assertTrue(controlExists("project_zip"));
        var migrated = room.paper.directory().resolve("private/workspace/notes.txt");
        assertEquals("edited before the upgrade", Files.readString(migrated));
        assertEquals(Files.readString(draft), Files.readString(migrated));
        Files.writeString(migrated, "current work");
        click("library", "book_0");
        assertTrue(room.progress.isEmpty());
        assertEquals("current work", Files.readString(migrated));
        assertEquals("edited before the upgrade", Files.readString(draft));
    }

    @Test void cancellingImportLeavesAnIntactOriginalAndNoPartialPublishedWorkspace() throws Exception {
        var legacy = Files.createDirectories(home.resolve("research-workspaces/paper-" + paperId));
        for (int i = 0; i < 50; i++) Files.writeString(legacy.resolve(i + ".txt"), "note" + i);
        click("library", "book_0", "cancel");
        finish();
        assertFalse(room.importingWorkspace());
        var migrated = room.paper.directory().resolve("private/workspace");
        boolean published = Files.exists(migrated);
        for (int i = 0; i < 50; i++) {
            assertEquals("note" + i, Files.readString(legacy.resolve(i + ".txt")));
            // If publication finished before cancellation, the entire copy must be available.
            if (published) assertEquals("note" + i, Files.readString(migrated.resolve(i + ".txt")));
        }
        assertTrue(controlExists("project_zip"));
    }

    @Test void historicalVersionExportsBothEditionsToTheChosenZipOnlyAfterConfirmation() throws Exception {
        room.notebook.saveDraft(paperId, "Short path", "The first path has three edges.");
        var paper = room.notebook.saveDraft(paperId, "Long path", "The second path has four edges.");
        assertEquals(2, paper.versions().size());
        click("library", "book_0", "reader", "older", "paper_tools");
        assertEquals(1, room.edition);
        assertTrue(controlExists("export_zip"));
        Path replaced = output.resolve("unused.zip");
        Path target = output.resolve("我的研究 工程.zip");
        room.fileChooser = (kind, reply) -> {
            assertEquals(LocalFilePicker.Kind.SAVE_ZIP, kind);
            reply.complete(List.of(target), "");
        };
        click("project_zip");
        room.chatText(replaced.toString());
        click("form_choose_file");
        room.tick();
        assertFalse(room.state().toString().contains(target.getFileName().toString()));
        review(target);
        assertFalse(Files.exists(replaced));
        click("form_confirm");
        finish();
        assertTrue(room.message.contains("论文工程已导出"), room.message);
        assertEquals(target, room.projectExport.destination());
        assertTrue(room.projectExport.status().contains("论文工程已导出"));
        assertFalse(room.state().toString().contains(target.getFileName().toString()));
        click("project_status");
        assertTrue(room.formOpen());
        assertFalse(room.state().toString().contains(target.getFileName().toString()));
        click("form_cancel", "project_dismiss");
        assertTrue(room.projectExport.status().isEmpty());
        assertNull(room.projectExport.destination());
        assertEquals(1, room.edition);
        assertFalse(Files.exists(replaced));
        String root = "paper-" + paperId + "/";
        try (var zip = new ZipFile(target.toFile())) {
            assertTrue(zip.stream().allMatch(entry -> entry.getName().startsWith(root)));
            assertNotNull(zip.getEntry(root + ".git/HEAD"));
            assertTrue(new String(bytes(zip, root + "private/handoff/README.md"), UTF_8).contains("timeline.md"));
            for (var edition : paper.versions()) {
                String folder = root + "editions/v00" + edition.number() + "/";
                assertArrayEquals(Files.readAllBytes(edition.source()), bytes(zip, folder + "main.tex"));
                assertArrayEquals(Files.readAllBytes(edition.pdf().orElseThrow()), bytes(zip, folder + "main.pdf"));
            }
        }
    }

    @Test void cancellingOrChangingTheReviewedDestinationDoesNotWriteEitherFile() throws Exception {
        click("library", "book_0");
        Path target = output.resolve("original.zip");
        Path other = output.resolve("replacement.zip");
        choose(target);
        click("form_cancel");
        assertFalse(room.formOpen());
        assertFalse(Files.exists(target));
        choose(target);
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText(other.toString());
        click("form_confirm");
        finish();
        assertTrue(room.message.contains("确认内容已更改"), room.message);
        assertFalse(Files.exists(target));
        assertFalse(Files.exists(other));
    }

    @Test void neverOverwritesAFileThatExistsBeforeOrAfterReview() throws Exception {
        click("library", "book_0");
        Path target = output.resolve("occupied.zip");
        choose(target);
        Files.writeString(target, "keep this file");
        click("form_confirm");
        finish();
        assertTrue(room.message.contains("未导出"), room.message);
        assertEquals("keep this file", Files.readString(target));
        click("project_zip");
        room.chatText(target.toString());
        click("form_confirm");
        finish();
        assertFalse(room.formOpen());
        assertTrue(room.message.contains("不会覆盖"), room.message);
        assertEquals("keep this file", Files.readString(target));
    }

    @Test void replacingTheChosenFolderInvalidatesItsConfirmation() throws Exception {
        click("library", "book_0");
        Path folder = Files.createDirectory(output.resolve("chosen"));
        Path target = folder.resolve("project.zip");
        choose(target);
        Path original = Files.move(folder, output.resolve("original"));
        Files.createDirectory(folder);
        click("form_confirm");
        finish();
        assertTrue(room.message.contains("未导出"), room.message);
        assertFalse(Files.exists(target));
        assertFalse(Files.exists(original.resolve(target.getFileName())));
    }

    @Test void delayedApprovalCannotFollowThePlayerToAnotherPaperOnTheSameDesk() throws Exception {
        var other = room.notebook.start(room.notebook.topics().add("Trees", "How many leaves?").id(), "stable");
        record Prompt(String text, Consumer<String> accept) {}
        var prompts = new ArrayDeque<Prompt>();
        room.editor = (title, text, accept) -> prompts.add(new Prompt(text, accept));
        openPaper(paperId);
        Path target = output.resolve("first-paper.zip");
        click("project_zip");
        prompts.remove().accept().accept(target.toString());
        finish();
        assertEquals(1, prompts.size(), room.message);
        var review = prompts.remove();
        assertTrue(review.text().contains(room.paper.title()));
        assertTrue(review.text().contains(target.toString()));
        assertFalse(Files.exists(target));
        openPaper(other.id());
        review.accept().accept(review.text());
        finish();
        assertEquals(other.id(), room.paper.id());
        assertTrue(prompts.isEmpty());
        assertFalse(Files.exists(target));
    }

    private void openPaper(String id) {
        click("library");
        click("book_" + room.papers.stream().map(p -> p.id()).toList().indexOf(id));
        assertEquals(ResearchSession.Screen.DESK, room.screen);
        assertEquals(id, room.paper.id());
    }

    private static byte[] bytes(ZipFile zip, String path) throws IOException {
        var entry = zip.getEntry(path);
        assertNotNull(entry, path);
        try (var in = zip.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }

    private void choose(Path target) throws InterruptedException {
        click("project_zip");
        room.chatText(target.toString());
        review(target);
    }

    private void review(Path target) throws InterruptedException {
        click("form_confirm");
        finish();
        assertTrue(room.formOpen(), room.message);
        assertFalse(controlExists("form_choose_file"));
        assertFalse(Files.exists(target));
    }

    private boolean controlExists(String id) {
        return room.state().required("controls").valueStream().anyMatch(c -> id.equals(c.path("id").asText()));
    }

    private void click(String... ids) {
        for (String id : ids) {
            var button = room.state().required("controls").valueStream()
                    .filter(c -> id.equals(c.path("id").asText())).findFirst()
                    .orElseThrow(() -> new AssertionError(id + " " + room.message));
            int x = button.required("x").asInt(), y = button.required("y").asInt();
            assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", x).put("y", y))
                    .path("ok").asBoolean(), id + " " + room.message);
            room.nativeRelease(x, y);
        }
    }

    private void finish() throws InterruptedException {
        while (!room.progress.isEmpty()) {
            room.tick();
            Thread.sleep(5);
        }
    }
}
