package com.xenoamess.cyan_potion.laevateinn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

class StudioTransferTest {
    @TempDir Path root;
    private record Input(String title, String text, Consumer<String> callback) {
        void confirm() { callback.accept(text); }
    }
    private final ArrayDeque<Input> dialogs = new ArrayDeque<>();

    private void press(ResearchSession s, String id) {
        s.execute("press", JSON.createObjectNode().put("id", id));
    }

    private Input dialog(ResearchSession s) throws Exception {
        await(s);
        assertEquals(1, dialogs.size(), () -> s.message);
        return dialogs.remove();
    }

    private void await(ResearchSession s) throws Exception {
        long start = System.nanoTime();
        do {
            s.tick();
            if (!s.researchInProgress()) return;
            Thread.sleep(20);
        } while (System.nanoTime() - start < Duration.ofSeconds(40).toNanos());
        fail("Waiting for local copy");
    }

    private void choose(ResearchSession s, Path destination) throws Exception {
        choose(s, "copy_collection", destination);
    }

    private void choose(ResearchSession s, String action, Path destination) throws Exception {
        var button = s.state().path("controls").valueStream().filter(c ->
                action.equals(c.path("id").asText())).findFirst().orElseThrow();
        assertTrue(button.path("nativeOnly").asBoolean());
        var args = JSON.createObjectNode().put("x", button.get("x").asInt()).put("y", button.get("y").asInt());
        assertThrows(IllegalArgumentException.class, () -> s.execute("ui_click", args));
        assertTrue(dialogs.isEmpty());
        assertTrue(s.input("ui_click", args).path("ok").asBoolean());
        var form = dialog(s);
        if (action.equals("collection")) assertWorkspaceNotice(form);
        form.callback().accept(destination.toString());
    }

    private static void assertWorkspaceNotice(Input form) {
        assertTrue(form.title.contains("主笔工作目录") && form.title.contains("路径")
                && form.title.contains("切回原库"), form.title);
    }

    private ResearchSession setup() throws IOException {
        var room = new ResearchSession(root.resolve("installation"), root.resolve("player"), true);
        room.editor = (title, prompt, accept) -> dialogs.add(new Input(title, prompt, accept));
        press(room, "pool");
        room.execute("add_topic", JSON.createObjectNode().put("title", "Example").put("question", "Single vertex"));
        press(room, "start");
        room.execute("save_draft", JSON.createObjectNode().put("title", "Example").put("body", "A tree with one vertex."));
        press(room, "settings");
        return room;
    }

    @Test void separateConsentBeforeCopyAndSwitchKeepsGitBookmarkAndTopicLink() throws Exception {
        Path destination = root.resolve("备份论文 Læ");
        String id;
        try (var room = setup()) {
            Path original = room.collection;
            id = room.paper.id();
            var directory = room.paper.directory().getFileName();
            Files.writeString(room.paper.directory().resolve("library-note.md"), "untracked library note");
            Path work = Files.createDirectories(root.resolve("installation/research-workspaces/paper-" + id));
            Path notes = Files.writeString(work.resolve("notes.txt"), "local scratch");
            choose(room, destination);
            var first = dialog(room);
            assertTrue(first.title.contains("research-workspaces") && first.title.contains("另行备份"), first.title);
            assertTrue(first.text.contains("工作稿只复制已存入论文库的部分")
                    && first.text.contains("未入库的正文修改、实验文件和笔记")
                    && first.text.contains("仍在原游戏目录"), first.text);
            assertFalse(Files.exists(destination));
            first.callback.accept(first.text + "changed");
            assertFalse(Files.exists(destination));
            choose(room, destination);
            dialog(room).confirm();
            var second = dialog(room);
            assertWorkspaceNotice(second);
            assertEquals(original, room.collection);
            assertTrue(Files.isDirectory(destination.resolve(directory).resolve(".git")));
            assertEquals("untracked library note",
                    Files.readString(destination.resolve(directory).resolve("library-note.md")));
            assertFalse(Files.exists(destination.resolve("research-workspaces")));
            assertFalse(Files.exists(destination.resolve(directory).resolve("notes.txt")));
            second.confirm();
            await(room);
            assertEquals(destination, room.collection, () -> room.message);
            assertNull(room.paper);
            assertTrue(Files.isDirectory(original.resolve(directory).resolve(".git")));
            assertEquals("local scratch", Files.readString(notes));
        }
        try (var room = new ResearchSession(root.resolve("installation"), root.resolve("player"), false)) {
            room.editor = (title, prompt, accept) -> dialogs.add(new Input(title, prompt, accept));
            assertEquals(destination, room.collection);
            press(room, "last_page");
            assertEquals(id, room.paper.id());
            assertEquals(1, room.edition);
            press(room, "pool");
            press(room, "deck_row_0");
            press(room, "start");
            assertEquals(id, room.paper.id());
            press(room, "settings");
            Path original = root.resolve("installation/researches");
            choose(room, "collection", original);
            await(room);
            assertEquals(original, room.collection, () -> room.message);
            assertEquals("local scratch", Files.readString(original.resolveSibling("research-workspaces")
                    .resolve("paper-" + id).resolve("notes.txt")));
        }
    }

    @Test void copyingOrSwitchingIntoAnAuthorDirectoryLeavesBothLocationsUntouched() throws Exception {
        try (var room = setup()) {
            Path source = room.collection;
            Path work = Files.createDirectories(root.resolve("installation/research-workspaces/paper-" + room.paper.id()));
            Path notes = Files.writeString(work.resolve("notes.txt"), "private");
            Path target = work.resolve("copy");
            choose(room, target);
            await(room);
            assertTrue(dialogs.isEmpty(), "No copy approval should be offered");
            assertTrue(room.message.contains("主笔工作目录"), room.message);
            assertFalse(room.message.contains(root.toString()));
            choose(room, "collection", work);
            await(room);
            assertEquals(source, room.collection);
            assertFalse(Files.exists(root.resolve("player/collection.txt")));
            assertFalse(Files.exists(target));
            assertEquals("private", Files.readString(notes));
        }
    }

    @Test void aNewNoteBetweenCopyAndSwitchPreservesTheSelectedSource() throws Exception {
        try (var room = setup()) {
            Path original = room.collection;
            choose(room, root.resolve("other"));
            dialog(room).confirm();
            var switchDialog = dialog(room);
            Files.writeString(room.paper.directory().resolve("new.md"), "My latest notes");
            switchDialog.confirm();
            await(room);
            assertEquals(original, room.collection);
            assertFalse(Files.exists(root.resolve("player/collection.txt")));
        }
    }

    @Test void disconnectedCopyNeedsExplicitReselectionAtItsNewLocationAfterReconnect() throws Exception {
        Path drive = Files.createDirectory(root.resolve("移动盘"));
        Path reconnected = root.resolve("新盘符");
        Path target = drive.resolve("论文");
        Path relocated = reconnected.resolve(target.getFileName());
        String id;
        try (var room = setup()) {
            Path original = room.collection;
            id = room.paper.id();
            choose(room, target);
            dialog(room).confirm();
            var switchDialog = dialog(room);
            Path offline = Files.move(drive, root.resolve("离线"));
            switchDialog.confirm();
            await(room);
            assertEquals(original, room.collection);
            assertTrue(room.message.contains("盘符"), room.message);
            assertFalse(room.message.contains(root.toString()));
            assertTrue(Files.notExists(root.resolve("player/collection.txt")));
            assertTrue(Files.notExists(drive));
            assertEquals(id, room.paper.id());

            Files.move(offline, reconnected);
            choose(room, "collection", relocated);
            await(room);
            assertEquals(relocated, room.collection, () -> room.message);
            assertTrue(Files.isDirectory(original));
        }
        try (var room = new ResearchSession(root.resolve("installation"), root.resolve("player"), false)) {
            assertEquals(relocated, room.collection);
            press(room, "library");
            press(room, "book_0");
            assertEquals(id, room.paper.id());
            assertEquals(relocated, room.paper.directory().getParent());
            assertEquals("A tree with one vertex.", room.notebook.draft(id, 1).orElseThrow().body());
            assertTrue(Files.notExists(drive));
        }
    }
}
