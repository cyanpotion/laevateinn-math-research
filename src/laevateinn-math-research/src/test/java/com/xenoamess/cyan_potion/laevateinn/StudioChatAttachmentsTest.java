package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatMaterials;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
        click("library", "book_0");
        assertEquals("讲解这道题", StudioCanvas.chatLabel(room));
        click("chat");
        assertEquals(TOPIC, attachments.origin());
        var owner = java.util.UUID.randomUUID();
        var archive = attachments.manuscript(room, owner);
        assertEquals(book.store().open(id).directory().resolve(".local/threads"), archive.directory());
        attachments.add(manual);
        assertTrue(room.chat.examples().getFirst().contains("题面"));
        assertTrue(room.chat.examples().get(1).contains("简单情形"));
        assertEquals("Which paths are shortest?", attachments.automatic().text(1));
        assertTrue(attachments.summary().contains("题面"));
        click("chat_close");
        String proof = "Proof. The path has $n-1$ edges.";
        book.store().saveDraft(id, 0, ArticleSource.write("A path", proof), null);
        book.store().saveDraft(id, 1, "Newer working copy", null);
        click("library", "book_0", "paper_tools", "manuscript", "older");
        assertEquals("讲解这版稿件", StudioCanvas.chatLabel(room));
        click("chat");
        assertEquals(MANUSCRIPT, attachments.origin());
        assertEquals(archive, attachments.manuscript(room, owner));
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
        click("chat_close", "paper_tools", "newer", "chat");
        assertEquals("Newer working copy", attachments.automatic().text(1));
        assertEquals("A path\n\n" + proof, first.text(1));
        click("chat_attachments", "chat_attach_0");
        assertEquals(List.of(manual), attachments.documents());
        assertNull(attachments.manuscript(room, owner));
        assertEquals(NONE, attachments.origin());
        assertNull(attachments.automatic());
        assertFalse(room.approval.showing());
    }

    private static Path paper(Path file, String... pages) throws IOException {
        try (var pdf = new PDDocument()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (String text : pages) {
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
        return file;
    }

    @Test void readerTargetsTheSelectedOriginalAndClearsItWhenThePageChanges() throws Exception {
        room.notebook.importPdf(paper(home.resolve("paper.pdf"), "Opening paragraph.", "Proof. Every edge has two ends."));
        click("library", "book_0", "reader", "reading_open", "reading_next");
        assertEquals("讲解这一段", StudioCanvas.chatLabel(room));
        click("chat");
        assertEquals(IMPORTED, attachments.origin());
        assertEquals(room.paper.directory().resolve(".local/threads"),
                attachments.manuscript(room, java.util.UUID.randomUUID()).directory());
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

    @Test void sameNamedLocalPdfsKeepTheirCodesWhileNumbersFollowTheSelectedList() throws Exception {
        String name = "图论讲义".repeat(14) + ".pdf";
        var star = paper(Files.createDirectory(home.resolve("hidden-a")).resolve(name), "Intro", "Star");
        var grid = paper(Files.createDirectory(home.resolve("hidden-b")).resolve(name), "Intro", "Grid");
        room.notebook.importPdf(paper(home.resolve("图论讲义.pdf"), "Intro", "Cycle"));
        click("chat", "chat_attachments", "chat_shelf", "chat_attach_0", "chat_selected");
        var shelf = attachments.rows().getFirst();
        attachments.chooser = reply -> reply.complete(List.of(star, grid, star), "");
        click("chat_files");
        assertEquals(3, attachments.count());
        String starCode = attachments.documents().get(1).digest().substring(0, 8);
        String gridCode = attachments.documents().get(2).digest().substring(0, 8);
        String suffix = " · 第 1 / 2 页 · " + name;
        assertEquals(List.of(shelf, "第 2 份 · 本机 #" + starCode + suffix, "第 3 份 · 本机 #" + gridCode + suffix),
                attachments.rows());
        assertEquals(attachments.rows(), attachments.labels());

        click("chat_attach_1");
        assertEquals("第 2 份 · 本机 #" + gridCode + suffix, attachments.rows().getLast());
        var more = new ArrayList<Path>();
        for (int i = 0; i < 4; i++) more.add(Files.writeString(home.resolve(i + ".txt"), "note " + i));
        more.add(star);
        attachments.chooser = reply -> reply.complete(more, "");
        click("chat_files");
        assertEquals(List.of("第 7 份 · 本机 #" + starCode + suffix), attachments.rows());
        assertEquals(attachments.labels().getLast(), attachments.rows().getFirst());
        click("chat_attach_prev", "chat_attach_0");
        assertEquals("第 1 份 · 本机 #" + gridCode + suffix, attachments.rows().getFirst());
        assertEquals("第 6 份 · 本机 #" + starCode + suffix, attachments.rows().getLast());
        assertTrue(attachments.summary().contains(gridCode));
        assertEquals(attachments.rows(), attachments.labels());

        var materials = new ChatMaterials(attachments.documents(), () -> {});
        String prompt = materials.prompt("核对两份讲义");
        for (String local : List.of("hidden-", "本机 #", starCode, gridCode)) {
            assertFalse(prompt.contains(local));
            assertFalse(room.state().toString().contains(local));
        }
        for (int number : List.of(1, 6)) {
            var read = materials.tools().invoke("read" + number, "read_attachment",
                    JSON.readTree("""
                            {"document":%d,"pages":[2],"format":"text"}""".formatted(number)));
            assertEquals(number == 1 ? "Grid" : "Star", JSON.readTree(read.text()).at("/0/text").asText().strip());
        }
    }

    @Test void duplicateTitlesUseTheCoverNumbersEvenWhenTheShelfOmitsAnUnwrittenPaper() throws Exception {
        var store = room.notebook.store();
        String longTitle = "图论笔记".repeat(16);
        store.create("abcdef-0", "尚未写稿");
        store.create("abcdef-1", longTitle);
        store.saveDraft("abcdef-1", "First proof", null);
        store.create("abcdef-2", longTitle);
        store.saveDraft("abcdef-2", "Second proof", null);
        store.create("unique", "拓扑笔记");
        store.saveDraft("unique", "Third proof", null);
        click("chat", "chat_attachments", "chat_shelf");
        var shelf = attachments.rows();
        assertEquals(3, shelf.size());
        assertNotEquals(shelf.get(0), shelf.get(1));
        assertTrue(shelf.get(0).startsWith("#abcdef·2 "));
        assertTrue(shelf.get(1).startsWith("#abcdef·3 "));
        assertEquals("拓扑笔记 · 第 1 版", shelf.get(2));
        click("chat_attach_1", "chat_attach_0", "chat_selected");
        var selected = attachments.rows();
        assertTrue(selected.getFirst().startsWith("#abcdef·3 "));
        assertTrue(selected.getLast().startsWith("#abcdef·2 "));
        assertEquals("Second proof", attachments.documents().getFirst().text(1));
        assertEquals("First proof", attachments.documents().getLast().text(1));
        click("chat_attach_done");
        assertTrue(attachments.summary().contains("#abcdef·3"));
        var prompt = new ChatMaterials(attachments.documents(), () -> {}).prompt("请对比两份证明。");
        assertFalse(prompt.contains("abcdef"));
        assertFalse(prompt.contains(home.toString()));
    }

    @Test void changingCollectionsDoesNotCheckAnUnselectedEditionWithTheSameId() throws Exception {
        var original = room.notebook.collection();
        var other = Files.createDirectory(home.resolve("private-shelf"));
        var first = room.notebook.store();
        var second = new PaperStore(other);
        for (var store : List.of(first, second)) store.create("same-id", "图论");
        first.saveDraft("same-id", "Proof A", null);
        second.saveDraft("same-id", "Proof B", null);
        click("chat", "chat_attachments", "chat_shelf", "chat_attach_0", "chat_attach_done", "chat_close", "settings");
        room.beginCollectionSwitch(other, null);
        while (room.researchInProgress()) {
            room.tick();
            Thread.sleep(5);
        }
        assertEquals(other, room.notebook.collection(), room.message);
        click("room", "chat", "chat_attachments", "chat_shelf");
        assertFalse(attachments.checked(0));
        click("chat_attach_0", "chat_selected");
        assertEquals(2, attachments.count());
        assertTrue(attachments.labels().getFirst().startsWith("其他论文库"));
        assertFalse(attachments.labels().getLast().contains("其他论文库"));
        assertFalse(attachments.labels().toString().contains("private-shelf"));
        click("chat_attach_0", "chat_shelf");
        assertTrue(attachments.checked(0));
        var materials = new ChatMaterials(attachments.documents(), () -> {});
        var prompt = materials.prompt("请核对。");
        assertFalse(prompt.contains("private-shelf") || prompt.contains("其他论文库") || prompt.contains("Proof A"));
        var read = materials.tools().invoke("read", "read_attachment",
                JSON.readTree("""
                        {"document":1,"pages":[1],"format":"text"}"""));
        assertEquals("Proof B", JSON.readTree(read.text()).at("/0/text").asText());
        click("chat_attach_done", "chat_close", "settings");
        room.switchCollection(original, false);
        click("room", "chat", "chat_attachments", "chat_shelf");
        assertFalse(attachments.checked(0));
        assertTrue(attachments.labels().getFirst().startsWith("其他论文库"));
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
