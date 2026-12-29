package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.window.ChatFilePicker.Reply;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Drive the real attachment controls with a synthetic chooser, without signing in or sending. */
@Timeout(30)
final class StudioChatAttachmentFailureTest {
    private static final String PRIVATE = "private-fixture-only";
    private static final String DRAFT = "保留这段提问";
    @TempDir Path home;
    private ResearchSession room;
    private StudioChatAttachments files;

    @BeforeEach void open() throws Exception {
        room = new ResearchSession(home, home.resolve("profile"), false);
        room.nativeEditor();
        room.chat.open(room);
        room.chatText(DRAFT);
        files = room.chat.attachments();
        click("chat_attachments");
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private void click(String id) {
        var button = room.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElseThrow(() -> new AssertionError(id));
        assertTrue(button.path("nativeOnly").asBoolean());
        int x = button.path("x").asInt(), y = button.path("y").asInt();
        assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", x).put("y", y)).path("ok").asBoolean());
        room.nativeRelease(x, y);
    }

    private void awaitSelection() throws InterruptedException {
        while (files.busy()) {
            room.tick();
            Thread.sleep(5);
        }
        assertEquals(DRAFT, room.chat.input.text());
        assertFalse(room.approval.showing());
        for (var value : List.of(files.notice(), room.state().toString())) {
            assertFalse(value.contains(PRIVATE));
            assertFalse(value.contains(home.toString()));
        }
    }

    @Test void mixedSelectionKeepsReadableFilesAndFailureCountsAcrossPagesAndCancellation() throws Exception {
        var paths = new ArrayList<Path>();
        for (int i = 0; i < 7; i++) paths.add(Files.writeString(home.resolve(i + ".tex"), "Proof " + i));
        paths.add(Files.writeString(home.resolve(PRIVATE + ".md"), "access_token=" + PRIVATE));
        paths.add(home.resolve(PRIVATE + "-missing"));
        paths.add(Files.writeString(home.resolve("signing.key"), PRIVATE));
        files.chooser = reply -> reply.complete(paths, "");
        click("chat_files");
        awaitSelection();
        assertEquals(7, files.count());
        String warning = files.notice();
        assertTrue(warning.contains("2 份疑含密码或密钥"));
        assertTrue(warning.contains("1 份读取失败"));
        assertTrue(warning.contains("重选"));
        click("chat_attach_prev");
        assertEquals(warning, files.notice());
        click("chat_attach_next");
        click("chat_attach_done");
        assertEquals(warning, files.notice());
        click("chat_attachments");
        files.chooser = reply -> reply.complete(List.of(), "");
        click("chat_files");
        awaitSelection();
        assertEquals(warning, files.notice());
        assertEquals(7, files.count());
    }

    @Test void lateReadFailureCanBeRetriedAfterClosingThePanel() throws Exception {
        var pending = new AtomicReference<Reply>();
        files.chooser = pending::set;
        click("chat_files");
        click("chat_attach_done");
        Path missing = home.resolve(PRIVATE + ".tex");
        pending.get().complete(List.of(missing), "");
        awaitSelection();
        assertFalse(files.open());
        assertEquals(0, files.count());
        assertTrue(files.notice().contains("读取失败"));
        assertFalse(files.notice().contains("密码"));
        Files.writeString(missing, "A local proof");
        files.chooser = reply -> reply.complete(List.of(missing), "");
        click("chat_attachments");
        click("chat_files");
        awaitSelection();
        assertTrue(files.notice().isEmpty());
        assertEquals("A local proof", files.documents().getFirst().text(1));
    }

    @Test void aPickerFailureCannotExposeItsDiagnosticOrDisableTheNextChoice() throws Exception {
        String diagnostic = home.resolve(PRIVATE) + " token=" + PRIVATE;
        files.chooser = reply -> { throw new IllegalStateException(diagnostic); };
        click("chat_files");
        awaitSelection();
        assertTrue(files.notice().contains("选择失败"));
        files.chooser = reply -> reply.complete(List.of(), diagnostic);
        click("chat_files");
        awaitSelection();
        assertTrue(files.notice().contains("选择失败"));
        assertEquals(0, files.count());
        Path valid = Files.writeString(home.resolve("paths.md"), "Notes");
        files.chooser = reply -> reply.complete(List.of(valid), "");
        click("chat_files");
        awaitSelection();
        assertTrue(files.notice().isEmpty());
        assertEquals(1, files.count());
    }

    @Test void interruptedReadLeavesTheChooserAvailableWithoutAFalseCredentialWarning() throws Exception {
        // Interrupt the reader just as it takes its first path. The game thread stays responsive.
        var selection = new AbstractList<Path>() {
            @Override public int size() { return 1; }
            @Override public Path get(int index) {
                Thread.currentThread().interrupt();
                return home.resolve(PRIVATE + "-missing");
            }
        };
        files.chooser = reply -> reply.complete(selection, "");
        click("chat_files");
        awaitSelection();
        assertTrue(files.notice().contains("读取中断"));
        assertFalse(files.notice().contains("密码"));
        assertEquals(0, files.count());
        files.chooser = reply -> reply.complete(List.of(), "");
        click("chat_files");
        awaitSelection();
        assertTrue(files.notice().contains("读取中断"));
    }
}
