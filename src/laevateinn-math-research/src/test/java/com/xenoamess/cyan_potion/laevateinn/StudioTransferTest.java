package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProjectWorkspace;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.US_ASCII;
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
            Path work = Files.createDirectories(room.paper.directory().resolve("private/workspace"));
            Path notes = Files.writeString(work.resolve("notes.txt"), "local scratch");
            Path legacy = Files.createDirectories(root.resolve("installation/research-workspaces/paper-" + id));
            Files.writeString(legacy.resolve("notes.txt"), "superseded scratch");
            choose(room, destination);
            var first = dialog(room);
            assertTrue(first.title.contains("主笔工作目录一同复制"), first.title);
            assertTrue(first.text.contains("主笔工作稿、实验文件、对话和桌面进度") && first.text.contains("私人内容"),
                    first.text);
            assertTrue(first.text.contains("旧版尚未归档的答复留在原档案"), first.text);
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
            assertEquals("local scratch", Files.readString(destination.resolve(directory).resolve("private/workspace/notes.txt")));
            assertEquals("superseded scratch", Files.readString(legacy.resolve("notes.txt")));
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
            assertEquals("local scratch", Files.readString(room.notebook.store().open(id).directory()
                    .resolve("private/workspace/notes.txt")));
        }
    }

    @Test void aLegacyWorkspaceCannotBeSilentlyLeftBehindEvenIfItAppearsAfterPreview() throws Exception {
        try (var room = setup()) {
            Path source = room.collection;
            Path destination = root.resolve("copy");
            choose(room, destination);
            var confirmation = dialog(room);
            Path old = Files.createDirectories(root.resolve("installation/research-workspaces/paper-" + room.paper.id()));
            Path draft = Files.writeString(old.resolve("notes.txt"), "legacy draft");
            confirmation.confirm();
            await(room);
            assertTrue(room.message.contains("打开旧稿"), room.message);
            assertTrue(dialogs.isEmpty());
            assertFalse(Files.exists(destination));
            choose(room, destination);
            await(room);
            assertTrue(room.message.contains("research-workspaces") && room.message.contains("归档"), room.message);
            assertFalse(room.message.contains(root.toString()));
            assertTrue(dialogs.isEmpty());
            assertEquals(source, room.collection);
            assertFalse(Files.exists(destination));
            assertFalse(Files.exists(room.paper.directory().resolve("private/workspace")));
            assertEquals("legacy draft", Files.readString(draft));
            ProjectWorkspace.prepare(root.resolve("installation"), source, room.paper.id());
            choose(room, destination);
            dialog(room).confirm();
            assertWorkspaceNotice(dialog(room));
            Path copy = destination.resolve(room.paper.directory().getFileName()).resolve("private/workspace");
            assertEquals("legacy draft", Files.readString(copy.resolve("notes.txt")));
            assertFalse(Files.exists(copy.resolve(".workspace-state/.paper.lock")));
            assertEquals("legacy draft", Files.readString(draft));
        }
    }

    @Test void archivedDeskRecordsFollowTheCopyWithoutAccessToTheOriginalProfile() throws Exception {
        try (var room = setup()) {
            Path source = room.collection;
            String id = room.paper.id();
            Path destination = root.resolve("copy");
            Files.createDirectories(room.paper.directory().resolve("private/workspace"));
            try (var log = new StudioDeskActivity(room.profile, source, id)) {
                log.add(0, 1, "核对定义");
            }
            choose(room, destination);
            var approval = dialog(room);
            Instant at = Instant.parse("2026-11-04T12:34:56.123456789Z");
            String scope = StudioDeskTimes.scope(room.profile, source, id, "desk-times");
            String body = "one\t" + at + "\n";
            String header = new ProjectDeskRecords.Target(room.profile, scope, false).header(body);
            byte[] original = (header + body).getBytes(US_ASCII);
            ProfileFiles.updateDeskTimes(room.profile, scope, ignored -> original);
            approval.confirm();
            await(room);
            assertTrue(room.message.contains("桌面进度") && room.message.contains("打开旧稿"), room.message);
            assertFalse(Files.exists(destination));
            assertTrue(dialogs.isEmpty());
            choose(room, destination);
            await(room);
            assertTrue(room.message.contains("桌面进度"), room.message);
            assertFalse(Files.exists(destination));
            assertTrue(dialogs.isEmpty());

            ProjectDeskRecords.adopt(room.profile, source, id);
            choose(room, destination);
            dialog(room).confirm();
            assertWorkspaceNotice(dialog(room));
            Path viewer = Files.createDirectory(root.resolve("viewer"));
            assertEquals(at, StudioDeskTimes.read(viewer, destination, id).get("one"));
            try (var log = new StudioDeskActivity(viewer, destination, id)) {
                assertFalse(log.failed());
                assertEquals("核对定义", log.merge(List.of()).getFirst().text());
            }
            assertArrayEquals(original, ProfileFiles.readDeskTimes(room.profile, scope).orElseThrow());
            assertEquals(source, room.collection);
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
