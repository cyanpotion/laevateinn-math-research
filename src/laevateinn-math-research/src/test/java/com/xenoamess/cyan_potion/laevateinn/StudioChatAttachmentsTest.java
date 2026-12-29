package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatMaterials;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.StudioChatAttachments.Origin.*;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Local desktop inputs and synthetic papers only. No chat approval is granted. */
@Timeout(60)
final class StudioChatAttachmentsTest {
    @TempDir Path home;
    private ResearchSession room;
    private StudioChatAttachments attachments;

    @BeforeEach void open() throws IOException {
        room = new ResearchSession(home, home.resolve("profile"), false);
        room.nativeEditor();
        attachments = room.chat.attachments();
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private void click(String... ids) throws InterruptedException {
        for (String id : ids) {
            var matches = room.state().path("controls").valueStream()
                    .filter(c -> id.equals(c.path("id").asText())).toList();
            assertEquals(1, matches.size(), id);
            var button = matches.getFirst();
            int x = button.path("x").asInt(), y = button.path("y").asInt();
            assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", x).put("y", y)).path("ok").asBoolean(), id);
            room.nativeRelease(x, y);
            while (!room.progress.isEmpty() || attachments.busy()) {
                room.tick();
                Thread.sleep(5);
            }
        }
    }

    @Test void theDisplayedEditionWinsOverANewerWorkingCopyAndManualAttachmentsSurvive() throws Exception {
        var book = room.notebook;
        String id = book.start(book.topics().add("Paths", "Which paths are shortest?").id(), "stable").id();
        var manual = ChatDocument.text("manual.txt", "Keep this note");
        attachments.add(manual);
        click("library", "book_0");
        assertEquals("讲解这道题", StudioCanvas.chatLabel(room));
        click("chat");
        assertEquals(TOPIC, attachments.origin());
        assertTrue(room.chat.examples().getFirst().contains("题面"));
        assertTrue(room.chat.examples().get(1).contains("简单情形"));
        assertEquals("Which paths are shortest?", attachments.automatic().text(1));
        assertTrue(attachments.summary().contains("题面"));
        click("chat_close");
        String proof = "Proof. The path has $n-1$ edges.";
        book.store().saveDraft(id, 0, ArticleSource.write("A path", proof), null);
        book.store().saveDraft(id, 1, "Newer working copy", null);
        click("library", "book_0", "older");
        assertEquals("讲解这版稿件", StudioCanvas.chatLabel(room));
        click("chat");
        assertEquals(MANUSCRIPT, attachments.origin());
        assertTrue(room.chat.examples().getFirst().contains("这版论文"));
        assertTrue(room.chat.examples().get(1).contains("证明缺口"));
        var first = attachments.automatic();
        assertEquals(List.of(first, manual), attachments.documents());
        assertEquals(ChatDocument.Kind.TEXT, first.kind());
        assertEquals("A path\n\n" + proof, first.text(1));
        assertTrue(attachments.summary().contains("第 1 版"));
        assertNull(attachments.passage());
        String prompt = new ChatMaterials(attachments.documents(), () -> {}).prompt("How?");
        assertTrue(prompt.contains(proof));
        assertFalse(prompt.contains("Newer working copy"));
        assertFalse(room.state().toString().contains(proof));
        click("chat_close", "newer", "chat");
        assertEquals("Newer working copy", attachments.automatic().text(1));
        assertEquals("A path\n\n" + proof, first.text(1));
        click("chat_attachments", "chat_attach_0");
        assertEquals(List.of(manual), attachments.documents());
        assertEquals(NONE, attachments.origin());
        assertNull(attachments.automatic());
        assertFalse(room.approval.showing());
    }

    @Test void readerTargetsTheSelectedOriginalAndClearsItWhenThePageChanges() throws Exception {
        var file = home.resolve("paper.pdf");
        try (var pdf = new PDDocument()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (String text : List.of("Opening paragraph.", "Proof. Every edge has two ends.")) {
                var page = new PDPage();
                pdf.addPage(page);
                try (var out = new PDPageContentStream(pdf, page)) {
                    out.beginText();
                    out.setFont(font, 12);
                    out.newLineAtOffset(40, 700);
                    out.showText(text);
                    out.endText();
                }
            }
            pdf.save(file.toFile());
        }
        room.notebook.importPdf(file);
        click("library", "book_0", "reader", "reading_open", "reading_next");
        assertEquals("讲解这一段", StudioCanvas.chatLabel(room));
        click("chat");
        assertEquals(IMPORTED, attachments.origin());
        var doc = attachments.automatic();
        assertEquals(ChatDocument.Kind.PDF, doc.kind());
        assertEquals(2, doc.page());
        assertTrue(doc.text(2).contains("Every edge"));
        assertEquals(2, attachments.passage().page());
        assertEquals(1, attachments.passage().part());
        assertTrue(room.chat.examples().get(1).contains("第 2 页第 1 段"));
        assertFalse(room.chat.examples().toString().contains("Every edge"));
        assertTrue(attachments.passage().text().contains("Every edge"));
        assertFalse(room.state().toString().contains("Every edge"));
        click("chat_close", "previous", "chat");
        assertEquals(1, attachments.automatic().page());
        assertNull(attachments.passage());
        assertEquals(1, attachments.count());
        click("chat_close", "reading_open", "reading_pdf", "chat");
        assertEquals(1, attachments.passage().page());
        click("chat_attachments", "chat_attach_0");
        assertNull(attachments.passage());
        assertEquals(0, attachments.count());
        assertTrue(room.chat.dialogue.context().isEmpty());
    }

    @Test void rejectedArchiveCannotLeaveThePreviousPaperSelected() throws Exception {
        var store = room.notebook.store();
        store.create("t", "Trees");
        store.saveDraft("t", "Archived proof", null);
        store.saveDraft("t", "password = synthetic-marker", null);
        click("library", "book_0", "older", "chat");
        assertEquals("Archived proof", attachments.automatic().text(1));
        click("chat_close", "newer", "chat");
        assertTrue(attachments.open());
        assertFalse(attachments.notice().contains("synthetic-marker"));
        assertFalse(attachments.notice().contains(home.toString()));
        assertEquals(NONE, attachments.origin());
        assertTrue(attachments.documents().isEmpty());
    }
}
