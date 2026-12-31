package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.provider.InstructionFiles;
import com.xenoamess.cyan_potion.laevateinn.window.ChatFilePicker;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Instruction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

/** Local research desk journeys with an isolated clipboard, notebook and project archive. */
@Timeout(90)
final class StudioDeskAttachmentJourneyTest {
    @TempDir Path home;

    private record Paste(DataFlavor type, Object contents) implements Transferable {
        @Override public DataFlavor[] getTransferDataFlavors() { return new DataFlavor[]{type}; }
        @Override public boolean isDataFlavorSupported(DataFlavor flavor) { return type.equals(flavor); }
        @Override public Object getTransferData(DataFlavor flavor) throws UnsupportedFlavorException {
            if (!isDataFlavorSupported(flavor)) throw new UnsupportedFlavorException(flavor);
            return contents;
        }
    }

    @Test void aPastedImageAloneStaysPrivateAndFollowsOnlyTheSelectedPaperThroughRestartAndExport()
            throws Exception {
        String first, other;
        Instruction saved;
        UUID group;
        var pixels = new BufferedImage(13, 7, BufferedImage.TYPE_INT_ARGB);
        pixels.setRGB(2, 3, 0xff184d73);
        var snapshot = ChatDocument.screenshot(pixels);
        try (var room = open()) {
            first = start(room, "Trees");
            rejectAutomation(room, "desk_attach");
            paste(room, new Paste(DataFlavor.imageFlavor, pixels), 1);
            pixels.setRGB(2, 3, 0xff000000);
            assertEquals("", draft(room).input.text());
            assertTrue(draft(room).hasContent());
            room.nativeCapture(() -> fail("An attachment-only draft must bypass native capture"));
            var mask = room.screenshot();
            assertFalse(room.state().toString().contains(snapshot.title()));
            rejectAutomation(room, "desk_send");
            room.execute("ui_key", JSON.createObjectNode().put("key", "ENTER"));
            assertTrue(room.run.instructions().isEmpty());

            other = start(room, "Paths");
            assertEquals(0, draft(room).attachments.size());
            assertFalse(draft(room).hasContent());
            reopen(room, first);
            assertEquals(1, draft(room).attachments.size());
            click(room, "desk_send");
            assertFalse(draft(room).hasContent());
            assertEquals(0, draft(room).attachments.size());
            assertEquals(1, room.run.instructions().size());
            saved = room.run.instructions().getFirst();
            group = groupId(saved, "请查看所附资料。", 1);
            assertFalse(room.automating());
            assertTrue(room.deskTimes.containsKey(saved.id()));
            assertArrayEquals(mask, room.screenshot());
            assertTrue(room.notebook.run(other).orElseThrow().instructions().isEmpty());
            assertThrows(IOException.class,
                    () -> InstructionFiles.read(room.notebook.store().open(other).directory(), group));
        }

        Path archive = home.resolve("private-project.zip");
        try (var room = open()) {
            reopen(room, first);
            assertEquals(List.of(saved), room.run.instructions());
            assertFalse(draft(room).hasContent());
            assertImage(snapshot, room.paper.directory(), group);
            PaperProject.preview(room.notebook, home, room.profile, room.paper).export(archive);
        }
        var restored = extract(archive, first);
        assertEquals(List.of(saved), restored.run(first).orElseThrow().instructions());
        assertImage(snapshot, restored.store().open(first).directory(), group);
    }

    @Test void aRejectedInstructionKeepsBothFileSnapshotsAndTheDraftUntilThePlayerCorrectsIt() throws Exception {
        Path one = Files.writeString(home.resolve("local-first.txt"), "第一份私有材料");
        Path two = Files.writeString(home.resolve("local-second.txt"), "第二份私有材料");
        try (var room = open()) {
            start(room, "Cycles");
            paste(room, new Paste(DataFlavor.javaFileListFlavor, List.of(one.toFile(), two.toFile())), 2);
            Files.writeString(one, "修改后的版本");
            Files.writeString(two, "不应在发送时重读");
            String unsafe = "检查 C:\\Users\\Example\\draft.txt";
            room.chatText(unsafe);
            room.chatKey(GLFW_KEY_ENTER, 0);
            assertTrue(room.run.instructions().isEmpty());
            assertTrue(room.notebook.run(room.paper.id()).orElseThrow().instructions().isEmpty());
            assertEquals(unsafe, draft(room).input.text());
            assertEquals(2, draft(room).attachments.size());
            var state = room.state().toString();
            for (String hidden : List.of("local-first.txt", "local-second.txt", "私有材料", "Example"))
                assertFalse(state.contains(hidden));

            room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
            String corrected = "请比对这两份材料。";
            room.chatText(corrected);
            room.chatKey(GLFW_KEY_ENTER, 0);
            room.chatKey(GLFW_KEY_ENTER, 0);
            assertEquals(1, room.run.instructions().size());
            assertFalse(draft(room).hasContent());
            UUID group = groupId(room.run.instructions().getFirst(), corrected, 2);
            var files = InstructionFiles.read(room.paper.directory(), group);
            assertEquals(2, files.size());
            assertEquals("第一份私有材料", files.getFirst().text(1));
            assertEquals("第二份私有材料", files.getLast().text(1));
            assertEquals(room.run, room.notebook.run(room.paper.id()).orElseThrow());
        }
    }

    @Test void aLateFileSelectionCannotSendEarlyOrFollowThePlayerToAnotherPaper() throws Exception {
        var file = Files.writeString(home.resolve("notes.txt"), "A note for the first paper.");
        var pending = new CompletableFuture<ChatFilePicker.Reply>();
        try (var room = open()) {
            var first = start(room, "Lines");
            var attachments = draft(room).attachments;
            attachments.chooser = pending::complete;
            click(room, "desk_attach");
            click(room, "desk_files");
            click(room, "desk_attach_done");
            click(room, "desk_input");
            String message = "请核对附注。";
            room.chatText(message);
            assertTrue(attachments.busy());
            assertTrue(room.state().path("controls").valueStream()
                    .noneMatch(c -> c.path("id").asText().equals("desk_send")));
            room.chatKey(GLFW_KEY_ENTER, 0);
            assertTrue(room.run.instructions().isEmpty());

            var other = start(room, "Circles");
            pending.get().complete(List.of(file), "");
            settle(attachments, room, 1);
            assertFalse(draft(room).hasContent());
            reopen(room, first);
            assertEquals(message, draft(room).input.text());
            assertEquals(1, draft(room).attachments.size());
            assertTrue(room.run.instructions().isEmpty());
            click(room, "desk_send");
            UUID group = groupId(room.run.instructions().getFirst(), message, 1);
            var files = InstructionFiles.read(room.paper.directory(), group);
            assertEquals("A note for the first paper.", files.getFirst().text(1));
            assertTrue(room.notebook.run(other).orElseThrow().instructions().isEmpty());
        }
    }

    @Test void aFailedAttachmentWriteNeverSendsTheMessageWithoutItsFiles() throws Exception {
        var file = Files.writeString(home.resolve("proof.txt"), "A private proof draft.");
        try (var room = open()) {
            start(room, "Disks");
            var attachments = draft(room).attachments;
            attachments.chooser = reply -> reply.complete(List.of(file), "");
            click(room, "desk_attach");
            rejectAutomation(room, "desk_files");
            click(room, "desk_files");
            settle(attachments, room, 1);
            click(room, "desk_attach_done");
            click(room, "desk_input");
            String message = "请先核对附上的证明。";
            room.chatText(message);
            var blocked = Files.createDirectories(room.paper.directory().resolve("private")).resolve("attachments");
            Files.createFile(blocked);
            var before = room.run;
            click(room, "desk_send");
            assertEquals(before, room.run);
            assertEquals(before, room.notebook.run(before.id()).orElseThrow());
            assertEquals(message, draft(room).input.text());
            assertEquals(1, attachments.size());
            assertTrue(Files.isRegularFile(blocked));
            assertFalse(room.conversation.current(room).notice.isBlank());
        }
    }

    private static UUID groupId(Instruction instruction, String message, int count) {
        var marker = Pattern.compile("【研究附件组 ([0-9a-f-]+) · 共 " + count + " 件】\\z").matcher(instruction.text());
        assertTrue(marker.find());
        assertEquals(message, instruction.text().substring(0, marker.start()).stripTrailing());
        return UUID.fromString(marker.group(1));
    }

    private static void assertImage(ChatDocument snapshot, Path directory, UUID group) throws IOException {
        var files = InstructionFiles.read(directory, group);
        assertEquals(1, files.size());
        var image = files.getFirst();
        assertEquals(ChatDocument.Kind.IMAGE, image.kind());
        assertEquals(snapshot.image(1), image.image(1));
    }

    private Notebook extract(Path archive, String paperId) throws IOException {
        Path outside = Files.createDirectory(home.resolve("restored"));
        try (var zip = new ZipFile(archive.toFile())) {
            for (var entry : zip.stream().toList()) {
                var out = outside.resolve(entry.getName()).normalize();
                assertTrue(out.startsWith(outside.resolve("paper-" + paperId)));
                if (entry.isDirectory()) Files.createDirectories(out);
                else {
                    Files.createDirectories(out.getParent());
                    try (var in = zip.getInputStream(entry)) {
                        Files.copy(in, out);
                    }
                }
            }
        }
        return new Notebook(home, home.resolve("restored-profile"), outside);
    }

    private ResearchSession open() throws IOException {
        return new ResearchSession(home, home.resolve("profile"), false);
    }

    private static StudioDeskComposer draft(ResearchSession room) {
        return room.conversation.current(room).composer;
    }

    private static void paste(ResearchSession room, Paste data, int count) throws InterruptedException {
        var attachments = draft(room).attachments;
        var clipboard = new Clipboard("research-desk-test");
        clipboard.setContents(data, null);
        attachments.clipboard = clipboard;
        click(room, "desk_input");
        room.chatKey(GLFW_KEY_V, GLFW_MOD_CONTROL);
        settle(attachments, room, count);
    }

    private static void settle(StudioDeskAttachments attachments, ResearchSession room, int count)
            throws InterruptedException {
        while (attachments.busy()) {
            room.tick();
            Thread.sleep(10);
        }
        assertEquals(count, attachments.size(), attachments::notice);
    }

    private static String start(ResearchSession room, String title) {
        click(room, "pool");
        room.execute("add_topic", JSON.createObjectNode()
                .put("title", title).put("question", "What are the basic properties of " + title + "?"));
        click(room, "start");
        assertEquals(ResearchSession.Screen.DESK, room.screen);
        return room.paper.id();
    }

    private static void reopen(ResearchSession room, String paperId) {
        click(room, "library");
        int index = room.papers.stream().map(paper -> paper.id()).toList().indexOf(paperId);
        click(room, "book_" + index);
        assertEquals(paperId, room.paper.id());
    }

    private static ObjectNode point(ResearchSession room, String id) {
        var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen));
        if (id.startsWith("desk_")) assertTrue(button.path("nativeOnly").asBoolean());
        return JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
    }

    private static void click(ResearchSession room, String id) {
        var at = point(room, id);
        assertTrue(room.input("ui_click", at).path("ok").asBoolean(), id);
        room.nativeRelease(at.path("x").asInt(), at.path("y").asInt());
        room.tick();
    }

    private static void rejectAutomation(ResearchSession room, String id) {
        var at = point(room, id);
        assertThrows(IllegalArgumentException.class,
                () -> room.execute("press", JSON.createObjectNode().put("id", id)));
        assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", at));
    }
}
