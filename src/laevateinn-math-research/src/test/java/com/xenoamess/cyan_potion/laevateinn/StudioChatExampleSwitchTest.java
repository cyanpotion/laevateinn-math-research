package com.xenoamess.cyan_potion.laevateinn;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_A;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL;

/** Follow the desktop reader into chat without signing in or sending a message. */
@Timeout(60)
final class StudioChatExampleSwitchTest {
    @TempDir Path home;
    private ResearchSession room;

    @BeforeEach void open() throws IOException {
        room = new ResearchSession(home, home.resolve("profile"), false);
        room.nativeEditor();
        var store = room.notebook.store();
        store.create("draft", "树的边数");
        store.saveDraft("draft", "First proof", null);
        store.saveDraft("draft", "Revised proof", null);
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private void click(String... ids) throws InterruptedException {
        for (String id : ids) {
            var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                    .findFirst().orElseThrow(() -> new AssertionError(id + " on " + room.screen));
            int x = button.required("x").asInt(), y = button.required("y").asInt();
            assertTrue(room.input("ui_click", JSON.createObjectNode().put("x", x).put("y", y)).path("ok").asBoolean(), id);
            room.nativeRelease(x, y);
            while (!room.progress.isEmpty() || room.chat.attachments().busy()) {
                room.tick();
                Thread.sleep(5);
            }
        }
    }

    private void openBook(String id) throws InterruptedException {
        click("library");
        int index = room.papers.stream().map(paper -> paper.id()).toList().indexOf(id);
        assertTrue(index >= 0, id);
        click("book_" + index);
    }

    private String chooseScanExample() throws Exception {
        Path file = home.resolve("扫描讲义.pdf");
        try (var pdf = new PDDocument()) {
            var diagram = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
            for (int i = 0; i < 32; i++) diagram.setRGB(i, i, 0xffffff);
            var scan = LosslessFactory.createFromImage(pdf, diagram);
            for (int i = 0; i < 17; i++) {
                var page = new PDPage();
                pdf.addPage(page);
                try (var stream = new PDPageContentStream(pdf, page)) {
                    stream.drawImage(scan, 40, 400, 300, 300);
                }
            }
            pdf.save(file.toFile());
        }
        openBook(room.notebook.importPdf(file).id());
        click("reader", "reader_jump");
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText("17");
        click("form_confirm", "chat", "chat_example_0");
        var scan = room.chat.attachments().automatic();
        assertEquals(17, scan.page());
        assertTrue(scan.text(17).isBlank());
        String example = room.chat.examples().getFirst();
        assertTrue(example.contains("第 17 页"));
        assertDraft(example);
        return example;
    }

    private void switchToManuscript() throws Exception {
        int thread = room.chat.dialogue.current();
        click("chat_close", "reader_close");
        openBook("draft");
        click("chat");
        assertNotEquals(thread, room.chat.dialogue.current());
        assertEquals(1, room.chat.attachments().count());
        assertEquals("Revised proof", room.chat.attachments().automatic().text(1));
    }

    private void assertDraft(String expected) {
        assertEquals(expected, room.chat.input.text());
        assertEquals(expected, room.chat.dialogue.draft());
        assertFalse(room.chat.busy() || room.approval.showing());
    }

    private void assertDraftNotice() {
        String notice = room.chat.hint + room.chat.attachments().notice();
        assertTrue(notice.contains("草稿"), "Expected a draft notice after switching materials: " + notice);
    }

    @Test void unchangedExampleCanBeReplacedAfterSwitchingFromPageSeventeen() throws Exception {
        String old = chooseScanExample();
        switchToManuscript();
        var choices = room.chat.examples();
        String current = room.chat.input.text();
        assertNotEquals(old, current);
        assertTrue(room.chat.blankDraft() || choices.contains(current));
        assertEquals(current, room.chat.dialogue.draft());
        click("chat_example_1");
        assertDraft(choices.get(1));
        assertTrue(room.chat.input.text().contains("这版论文"));
    }

    @Test void editedDraftStaysWithTheOriginalScanWhenExplainingAnotherPaper() throws Exception {
        String old = chooseScanExample();
        int scan = room.chat.dialogue.current();
        room.chatText("请重点解释对角线。");
        String edited = old + "请重点解释对角线。";
        assertDraft(edited);
        switchToManuscript();
        assertDraft("");
        click("chat_example_1");
        assertDraft(room.chat.examples().get(1));
        click("chat_history", "chat_pick_" + scan);
        assertDraft(edited);
        assertEquals(17, room.chat.attachments().automatic().page());
    }

    @Test void returningToTheSamePaperAndPageKeepsTheExample() throws Exception {
        String example = chooseScanExample();
        var original = room.chat.attachments().automatic();
        click("chat_close", "chat");
        assertEquals(original.digest(), room.chat.attachments().automatic().digest());
        assertEquals(17, room.chat.attachments().automatic().page());
        assertDraft(example);
        assertTrue(room.chat.hint.isBlank(), room.chat.hint);
        click("chat_example_1");
        assertDraft(room.chat.examples().get(1));
    }

    @Test void samePageEditionChangeWarnsEvenWhenExamplesAreIdentical() throws Exception {
        openBook("draft");
        click("chat", "chat_example_0");
        var original = room.chat.attachments().automatic();
        assertEquals("Revised proof", original.text(1));
        String example = room.chat.input.text();
        room.chatText("请检查第二版。");
        click("chat_close", "older", "chat");
        var older = room.chat.attachments().automatic();
        assertEquals(original.page(), older.page());
        assertEquals("First proof", older.text(1));
        assertEquals(example, room.chat.examples().getFirst());
        assertDraft(example + "请检查第二版。");
        assertDraftNotice();
    }

    @Test void manuallyEnteredExampleTextIsStillAPlayerDraft() throws Exception {
        openBook("draft");
        click("chat");
        String typed = room.chat.examples().getFirst();
        room.chatText(typed);
        click("chat_close", "older", "chat");
        assertEquals("First proof", room.chat.attachments().automatic().text(1));
        assertDraft(typed);
        assertDraftNotice();
        click("chat_example_1");
        assertDraft(typed);
    }
}
