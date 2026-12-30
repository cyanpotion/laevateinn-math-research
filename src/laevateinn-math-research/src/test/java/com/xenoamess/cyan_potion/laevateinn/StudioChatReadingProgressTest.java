package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatMaterials;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioChatReadingProgressTest {
    private final ArrayDeque<Runnable> queue = new ArrayDeque<>();
    private ResearchSession room;
    private StudioChat chat;
    private Object ticket;
    private int refreshes;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, (id, browser) -> fail("No browser"));
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        advisor.login(advisor.addAccount("Synthetic"));
        assertTrue(advisor.followPriority());
        chat = room.chat;
        chat.open(room);
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    // Give the real UI callback a pending ticket without starting any model or transport.
    private ResponseActivity begin(ChatDocument... documents) throws Exception {
        chat.question = "解释";
        ticket = chat.dialogue.begin(room, chat.question);
        var field = StudioChat.class.getDeclaredField("ticket");
        field.setAccessible(true);
        field.set(chat, ticket);
        var sent = StudioChat.class.getDeclaredField("sentAt");
        sent.setAccessible(true);
        sent.setLong(chat, System.nanoTime() - TimeUnit.MINUTES.toNanos(2));
        chat.approved = new StudioChatTransport.Approval(StudioConsent.previewAccount(room.advisor.profiles()),
                StudioExecution.Mode.CODEX, true, chat.dialogue.current(), List.of(documents));
        return chat.preview(ticket, queue::add, () -> refreshes++);
    }

    private void flush() {
        while (!queue.isEmpty()) queue.remove().run();
    }

    @Test void longPdfShowsActualRequestsAndCountsDistinctPagesAcrossAttachments() throws Exception {
        ChatDocument book;
        try (var pdf = new PDDocument()) {
            for (int n = 0; n < 187; n++) pdf.addPage(new PDPage());
            var bytes = new ByteArrayOutputStream();
            pdf.save(bytes);
            book = ChatDocument.pdf("book.pdf", bytes.toByteArray(), 23);
        }
        var preview = begin(book, ChatDocument.text("note", "Text"));
        var materials = new ChatMaterials(chat.approved.documents(), () -> {}, preview);
        assertEquals(1, materials.images().size());
        flush();
        assertNull(chat.readingProgress());
        preview.attachmentPage(1, 188, 187, true);
        preview.attachmentPage(1, 1, 188, true);
        preview.attachmentPage(3, 1, 1, false);
        flush();
        assertEquals(0, refreshes);
        var result = materials.tools().invoke("last", "read_attachment", JSON.readTree("""
                {"document":1,"pages":[187],"format":"auto"}
                """));
        assertEquals(1, result.images().size());
        assertNull(chat.readingProgress());
        flush();
        assertEquals(2, refreshes); // Request and successful page read are separate events.
        assertTrue(chat.activitySummary(chat.dialogue.turns().size()).contains("第 187 页"));
        var progress = chat.readingProgress();
        assertEquals("本轮附件 1  ·  第 187 页 / 共 187 页  ·  已提供页图", progress.page());
        assertTrue(progress.detail().contains("按需提供 1 页"));
        assertTrue(progress.detail().contains("已等待 2 分"));
        materials.tools().invoke("overview", "read_attachment", JSON.readTree("""
                {"document":1,"pages":[1,187],"format":"overview"}
                """));
        materials.tools().invoke("note", "read_attachment", JSON.readTree("""
                {"document":2,"pages":[1],"format":"text"}
                """));
        flush();
        assertTrue(chat.readingProgress().page().contains("附件 2"));
        assertTrue(chat.readingProgress().page().endsWith("已提供文字"));
        assertTrue(chat.readingProgress().detail().contains("按需提供 3 页"));
        assertTrue(chat.partial.isEmpty());
        assertTrue(chat.complete(room, ticket, "答案", List.of()));
        assertNull(chat.readingProgress());
        assertEquals(List.of(new Turn("解释", "答案")), chat.dialogue.context());
        assertFalse(chat.dialogue.searched(0));
    }

    @Test void searchAndAnswerTakePriorityAndRetryDiscardsTheAttemptEvenWithoutADelta() throws Exception {
        var preview = begin(ChatDocument.text("a", "A"), ChatDocument.text("b", "B"));
        preview.attachmentPage(1, 1, 1, false);
        preview.activity(Phase.GENERATING);
        flush();
        assertTrue(chat.readingProgress().detail().contains("正在整理回复"));
        preview.activity(Phase.SEARCHING);
        preview.attachmentPage(2, 1, 1, false);
        flush();
        assertTrue(chat.searching);
        assertNull(chat.readingProgress());
        preview.activity(Phase.SEARCHED);
        flush();
        assertTrue(chat.readingProgress().detail().contains("按需提供 2 页"));
        int before = refreshes;
        preview.activity(Phase.RETRYING);
        flush();
        assertEquals(before + 1, refreshes);
        assertNull(chat.readingProgress());
        preview.attachmentPage(1, 1, 1, false);
        flush();
        assertTrue(chat.readingProgress().detail().contains("按需提供 1 页"));
        preview.accept("正文");
        flush();
        assertNull(chat.readingProgress());
        preview.attachmentPage(2, 1, 1, false);
        flush();
        assertTrue(chat.readingProgress().detail().contains("按需提供 2 页"));
        assertEquals("正文", chat.partial.toString());
        preview.activity(Phase.RETRYING);
        flush();
        assertTrue(chat.partial.isEmpty());
        assertNull(chat.readingProgress());
    }

    @Test void cancellationFailureAndConversationChangeRejectLatePages() throws Exception {
        var doc = ChatDocument.text("a", "A");
        var old = begin(doc);
        old.attachmentPage(1, 1, 1, false);
        flush();
        assertNotNull(chat.readingProgress());
        chat.stop(room, Thread.ofVirtual().unstarted(() -> {}));
        assertNull(chat.readingProgress());
        old.attachmentPage(1, 1, 1, false);
        flush();
        assertEquals(1, refreshes);
        chat.failed("停止");
        room.progress = "";
        chat.press(room, "chat_new");
        var next = begin(doc);
        old.attachmentPage(1, 1, 1, false);
        flush();
        assertNull(chat.readingProgress());
        next.attachmentPage(1, 1, 1, false);
        flush();
        assertNotNull(chat.readingProgress());
        chat.failed("中断");
        assertNull(chat.readingProgress());
        var current = begin(doc);
        current.attachmentPage(1, 1, 1, false);
        chat.press(room, "chat_new");
        var plain = begin();
        plain.attachmentPage(1, 1, 1, false);
        next.attachmentPage(1, 1, 1, false);
        flush();
        assertNull(chat.readingProgress());
        assertEquals(2, refreshes);
    }

    @Test void progressPaintsInTheExistingFooterAndDoesNotMoveTheComposer() throws Exception {
        var canvas = new StudioCanvas();
        var preview = begin(ChatDocument.text("a", "A"));
        canvas.paint(room);
        var stop = canvas.find("chat_stop");
        assertNotNull(stop);
        int[] before = footer(canvas);
        preview.attachmentPage(1, 1, 1, false);
        flush();
        canvas.paint(room);
        assertFalse(Arrays.equals(before, footer(canvas)));
        assertEquals(stop, canvas.find("chat_stop"));
        preview.activity(Phase.RETRYING);
        flush();
        canvas.paint(room);
        assertArrayEquals(before, footer(canvas));
    }

    private static int[] footer(StudioCanvas canvas) {
        return canvas.frame.getRGB(112, 261, 661, 50, null, 0, 661);
    }
}
