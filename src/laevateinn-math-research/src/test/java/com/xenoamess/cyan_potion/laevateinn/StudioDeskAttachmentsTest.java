package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.window.ChatFilePicker;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static java.awt.datatransfer.DataFlavor.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(45)
final class StudioDeskAttachmentsTest {
    @TempDir Path home;
    private ResearchSession room;
    private final StudioDeskAttachments draft = new StudioDeskAttachments();

    @BeforeEach void open() throws IOException {
        room = new ResearchSession(home, home.resolve("profile"), false);
        room.nativeEditor();
        draft.clipboard = new Clipboard("isolated desk");
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private void awaitRead() throws InterruptedException {
        while (draft.busy()) {
            room.tick();
            Thread.sleep(5);
        }
    }

    private void copy(DataFlavor preferred, Object contents) {
        draft.clipboard.setContents(new Transferable() {
            @Override public DataFlavor[] getTransferDataFlavors() {
                return new DataFlavor[]{preferred, stringFlavor};
            }
            @Override public boolean isDataFlavorSupported(DataFlavor flavor) {
                return flavor.equals(preferred) || flavor.equals(stringFlavor);
            }
            @Override public Object getTransferData(DataFlavor flavor) throws UnsupportedFlavorException {
                if (flavor.equals(preferred)) return contents;
                if (flavor.equals(stringFlavor)) return "unwanted text fallback";
                throw new UnsupportedFlavorException(flavor);
            }
        }, null);
    }

    @Test void leavesPlainTextToTheEditorAndConsumesOnlyFilesOrImages() throws Exception {
        draft.clipboard.setContents(new StringSelection("ordinary text"), null);
        assertFalse(draft.paste(room));
        assertFalse(draft.privateContent());

        var first = Files.writeString(home.resolve("a.txt"), "first");
        var second = Files.writeString(home.resolve("b.md"), "second");
        var blocked = Files.writeString(home.resolve("local.txt"), "password = fixture");
        copy(javaFileListFlavor, List.of(first.toFile(), blocked.toFile(), second.toFile(), first.toFile()));
        assertTrue(draft.paste(room));
        assertTrue(draft.busy());
        assertTrue(draft.privateContent());
        awaitRead();
        assertEquals(List.of("a.txt", "b.md"), draft.documents().stream().map(ChatDocument::title).toList());
        assertTrue(draft.notice().contains("密码"));
        assertFalse(draft.notice().contains("local.txt"));
        Files.writeString(first, "changed");
        assertEquals("first", draft.documents().getFirst().text(1));

        var pixels = new BufferedImage(24, 15, BufferedImage.TYPE_INT_ARGB);
        pixels.setRGB(1, 2, 0xff556677);
        copy(imageFlavor, pixels);
        for (int i = 0; i < 2; i++) {
            assertTrue(draft.paste(room));
            awaitRead();
        }
        assertEquals(3, draft.size());
        assertEquals(ChatDocument.screenshot(pixels).digest(), draft.documents().getLast().digest());
        assertEquals("", draft.notice());
        assertFalse(draft.open());
        assertEquals(0, room.chat.attachments().count());
    }

    @Test void pickerStaysWithItsDraftAndClearIgnoresLateResults() throws Exception {
        var other = new StudioDeskAttachments();
        var original = Files.writeString(home.resolve("original.txt"), "original");
        var pending = new AtomicReference<ChatFilePicker.Reply>();
        draft.chooser = pending::set;
        draft.press(room, "desk_attach");
        draft.press(room, "desk_files");
        draft.press(room, "desk_attach_done");
        assertFalse(draft.open());
        assertTrue(draft.busy());
        other.add(ChatDocument.text("local", "another paper"));
        pending.get().complete(List.of(original), "");
        awaitRead();
        assertEquals("original", draft.documents().getFirst().text(1));
        assertEquals("another paper", other.documents().getFirst().text(1));

        draft.press(room, "desk_attach");
        draft.press(room, "desk_files");
        assertTrue(draft.busy());
        draft.clear();
        assertFalse(draft.privateContent());
        pending.get().complete(List.of(original), "");
        var fresh = Files.writeString(home.resolve("fresh.txt"), "fresh");
        copy(javaFileListFlavor, List.of(fresh.toFile()));
        assertTrue(draft.paste(room));
        awaitRead();
        assertEquals(1, draft.size());
        assertEquals("fresh", draft.documents().getFirst().text(1));
        assertTrue(Files.exists(original));
    }

    @Test void checksTheSelectedPageAndRemovesOnlyThatRowWhenNamesMatch() throws Exception {
        for (int i = 0; i < 7; i++) draft.add(ChatDocument.text("notes.txt", "item " + i));
        var image = new BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 20; y++) for (int x = 0; x < 20; x++) image.setRGB(x, y, 0xff345678);
        draft.add(ChatDocument.screenshot(image));
        assertTrue(draft.summary().contains(draft.documents().getFirst().digest().substring(0, 8)));
        draft.press(room, "desk_attach");
        var c = new StudioCanvas();
        c.g = c.frame.createGraphics();
        try {
            draft.paint(c, room);
            assertTrue(c.find("desk_files").nativeOnly());
            assertTrue(c.find("desk_attach_view_0").nativeOnly());
            assertNotNull(c.find("desk_attach_next"));
            draft.press(room, "desk_attach_next");
            draft.paint(c, room);
            assertNotNull(c.find("desk_attach_prev"));
            assertNull(c.find("desk_attach_2"));
            draft.press(room, "desk_attach_view_1");
            do {
                Thread.sleep(5);
                room.tick();
                draft.paint(c, room);
            } while (c.frame.getRGB(459, 441) != 0xff345678);
            assertEquals(1, c.controls.size());
            assertTrue(c.find("desk_attach_back").nativeOnly());
            draft.press(room, "desk_attach_0");
            assertEquals(8, draft.size());
            draft.press(room, "desk_attach_back");
            draft.press(room, "desk_attach_0");
            assertEquals(7, draft.size());
            assertEquals("item 5", draft.documents().get(5).text(1));
            assertEquals(ChatDocument.Kind.IMAGE, draft.documents().getLast().kind());
            draft.press(room, "desk_attach_0");
            draft.paint(c, room);
            assertNull(c.find("desk_attach_prev"));
            assertNotNull(c.find("desk_attach_view_5"));
            draft.press(room, "desk_attach_clear");
            assertTrue(draft.open());
            assertTrue(draft.documents().isEmpty());
            draft.press(room, "desk_attach_done");
            assertFalse(draft.privateContent());
        } finally {
            c.g.dispose();
        }
    }

    @Test void previewPagesDoNotChangeTheDraftSelectionOrThePdfPageForSending() throws Exception {
        draft.add(ChatDocument.text("notes.txt", "a row\n".repeat(24)));
        try (var doc = new PDDocument()) {
            doc.addPage(new PDPage());
            doc.addPage(new PDPage());
            var data = new ByteArrayOutputStream();
            doc.save(data);
            draft.add(ChatDocument.pdf("two pages", data.toByteArray(), 2));
        }
        var before = draft.documents();
        var c = new StudioCanvas();
        c.g = c.frame.createGraphics();
        try {
            draft.press(room, "desk_attach");
            draft.press(room, "desk_attach_view_0");
            draft.paint(c, room);
            assertNotNull(c.find("desk_attach_next"));
            draft.scroll(-1);
            draft.paint(c, room);
            assertNotNull(c.find("desk_attach_prev"));
            assertNull(c.find("desk_attach_next"));
            draft.press(room, "desk_attach_back");
            draft.press(room, "desk_attach_view_1");
            draft.paint(c, room);
            assertNotNull(c.find("desk_attach_prev"));
            draft.press(room, "desk_attach_prev");
            draft.paint(c, room);
            assertNull(c.find("desk_attach_prev"));
            assertNotNull(c.find("desk_attach_next"));
            draft.press(room, "desk_attach_back");
            draft.paint(c, room);
            assertNull(c.find("desk_attach_next"));
            assertEquals(before, draft.documents());
            assertEquals(2, draft.documents().getLast().page());
        } finally {
            draft.close();
            c.g.dispose();
        }
    }

    @Test void clipboardAndPickerFailuresPreservePreviousAttachmentsWithoutDiagnostics() throws Exception {
        var doc = ChatDocument.text("notes.txt", "notes");
        draft.add(doc);
        copy(javaFileListFlavor, List.of("unusable path"));
        assertTrue(draft.paste(room));
        assertTrue(draft.notice().contains("剪贴板"));
        assertFalse(draft.notice().contains("unusable path"));
        draft.chooser = reply -> reply.complete(List.of(), "platform details");
        draft.press(room, "desk_attach");
        draft.press(room, "desk_files");
        awaitRead();
        assertFalse(draft.notice().contains("platform details"));
        assertTrue(draft.notice().contains("选择失败"));
        assertEquals(List.of(doc), draft.documents());
    }
}
