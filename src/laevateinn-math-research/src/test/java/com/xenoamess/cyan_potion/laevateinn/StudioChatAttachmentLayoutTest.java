package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.window.ChatFilePicker;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
final class StudioChatAttachmentLayoutTest {
    private ResearchSession room;
    private StudioCanvas canvas;

    @BeforeEach void open(@TempDir Path home) throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        advisor.login(advisor.addAccount("本机演示"));
        advisor.followPriority();
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
        room.chat.open(room);
        canvas = new StudioCanvas();
        paint();
    }

    @AfterEach void close() {
        if (room != null) room.close();
    }

    private void paint() {
        canvas.paint(room);
        for (var button : canvas.controls) {
            var bounds = bounds(button.id());
            assertTrue(new Rectangle(32, 28, 824, 844).contains(bounds), button.id());
            for (var other : canvas.controls) {
                if (button != other) assertFalse(bounds.intersects(other.x(), other.y(), other.w(), other.h()),
                        button.id() + " overlaps " + other.id());
            }
        }
    }

    private Rectangle bounds(String id) {
        var button = canvas.find(id);
        assertNotNull(button, id);
        assertTrue(button.nativeOnly(), id);
        var area = new Rectangle(button.x(), button.y(), button.w(), button.h());
        assertEquals(id, canvas.hit((int) area.getCenterX(), (int) area.getCenterY()));
        return area;
    }

    private void click(String id) {
        var button = bounds(id);
        var point = JSON.createObjectNode().put("x", (int) button.getCenterX()).put("y", (int) button.getCenterY());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
        paint();
    }

    private int[] pixels(Rectangle area) {
        return canvas.frame.getRGB(area.x, area.y, area.width, area.height, null, 0, area.width);
    }

    private static byte[] book() throws IOException {
        try (var document = new PDDocument()) {
            document.addPage(new PDPage());
            document.addPage(new PDPage());
            var out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        }
    }

    @Test void pdfOffersThreeQuestionsWithoutCoveringStorageSearchOrTheComposer() throws Exception {
        var entry = bounds("chat_attachments");
        var empty = pixels(entry);
        var storage = new Rectangle(80, 600, 720, 36);
        var explanation = pixels(storage);
        var search = pixels(bounds("chat_search"));
        var edge = new Rectangle(831, 642, 19, 48);
        var clear = pixels(edge);
        assertNull(canvas.find("chat_example_2"));

        room.chat.attachments().add(ChatDocument.pdf("路径与树的关系".repeat(20) + "（修订）.pdf", book(), 2));
        paint();
        assertFalse(Arrays.equals(empty, pixels(entry)));
        assertArrayEquals(explanation, pixels(storage));
        assertArrayEquals(search, pixels(bounds("chat_search")));
        assertArrayEquals(clear, pixels(edge));
        for (int i = 0; i < 3; i++) assertTrue(bounds("chat_example_" + i).getMaxY() < storage.y);
        click("chat_example_0");
        assertEquals(room.chat.examples().getFirst(), room.chat.input.text());
        assertTrue(room.chat.input.text().contains("第 2 页"));
        assertTrue(bounds("chat_attachments").getMaxY() < bounds("chat_send").y);
        assertNotNull(canvas.find("chat_model"));
        assertNotNull(canvas.find("chat_effort"));
    }

    @Test void archiveWarningAndPageExplanationsRemainVisibleTogether(@TempDir Path anotherHome) throws Exception {
        room.close();
        ProfileFiles.updateChats(anotherHome.resolve("profile"), old -> new byte[]{1});
        open(anotherHome);
        var dialogue = room.chat.dialogue;
        assertTrue(dialogue.completed(room, dialogue.begin(room, "上一问"), "上一答"));
        assertTrue(room.chat.storageNotice().contains("读取失败"));
        paint();
        var strip = new Rectangle(62, 127, 766, 18);
        var before = pixels(strip);
        room.chat.attachments().add(ChatDocument.pdf("paper.pdf", book(), 2));
        paint();
        click("chat_example_0");
        assertTrue(room.chat.input.text().contains("直观解释第 2 页"));
        assertFalse(Arrays.equals(before, pixels(strip)));
        click("chat_example_1");
        assertTrue(room.chat.input.text().contains("逐步推导"));
        assertTrue(room.chat.storageNotice().contains("读取失败"));
        assertFalse(Arrays.equals(before, pixels(strip)));
        assertEquals(1, dialogue.turns().size());
    }

    @Test void existingConversationCanAskAboutTheCurrentPageWithoutLosingAnEditedDraft() throws Exception {
        var dialogue = room.chat.dialogue;
        var ticket = dialogue.begin(room, "先聊另一个问题");
        assertTrue(dialogue.completed(room, ticket, "好的。"));
        room.chat.attachments().add(ChatDocument.pdf("paper.pdf", book(), 2));
        paint();
        click("chat_example_0");
        assertTrue(room.chat.input.text().contains("直观解释第 2 页"));
        click("chat_example_1");
        assertTrue(room.chat.input.text().contains("逐步推导"));
        room.chatText("请特别解释引理一。");
        String edited = room.chat.input.text();
        click("chat_example_0");
        assertEquals(edited, room.chat.input.text());
        assertEquals(1, dialogue.turns().size());
        assertFalse(room.chat.busy());
        click("chat_attachments");
        click("chat_attach_0");
        click("chat_attach_done");
        assertNull(canvas.find("chat_example_0"));
        assertEquals(edited, room.chat.input.text());
    }

    @Test void attachmentPagesOwnAllControlsAndDoneCannotDoubleClickSend() throws Exception {
        room.chatText("请对比结论");
        var files = room.chat.attachments();
        for (int i = 0; i < 7; i++) files.add(ChatDocument.text("笔记 " + i + ".md", "合成笔记 " + i));
        paint();
        var send = bounds("chat_send");
        var entry = bounds("chat_attachments");
        click("chat_attachments");
        if (files.page() > 0) click("chat_attach_prev");
        assertEquals(Set.of("chat_files", "chat_shelf", "chat_attach_done", "chat_attach_next",
                "chat_attach_0", "chat_attach_1", "chat_attach_2", "chat_attach_3", "chat_attach_4", "chat_attach_5"),
                canvas.controls.stream().map(StudioCanvas.Control::id).collect(Collectors.toSet()));
        click("chat_attach_next");
        assertNull(canvas.find("chat_attach_1"));
        assertNull(canvas.find("chat_attach_next"));
        assertNotNull(canvas.find("chat_attach_prev"));
        click("chat_attach_0");
        assertEquals(6, files.count());
        assertNull(canvas.find("chat_attach_prev"));
        var done = bounds("chat_attach_done");
        assertFalse(done.intersects(send) || done.intersects(entry));
        click("chat_attach_done");
        assertEquals("请对比结论", room.chat.input.text());
        assertEquals(send, bounds("chat_send"));
        assertEquals(entry, bounds("chat_attachments"));
    }

    @Test void pendingNativeChoiceBlocksSendUntilCancellation() throws Exception {
        var pending = new AtomicReference<ChatFilePicker.Reply>();
        var files = room.chat.attachments();
        files.chooser = pending::set;
        room.chatText("保留我的草稿");
        paint();
        var send = bounds("chat_send");
        var notice = new Rectangle(409, 642, 414, 47);
        var idle = pixels(notice);
        click("chat_attachments");
        click("chat_files");
        assertTrue(files.busy());
        assertNull(canvas.find("chat_files"));
        click("chat_attach_done");
        assertNull(canvas.find("chat_send"));
        assertNotNull(canvas.find("chat_input"));
        assertFalse(Arrays.equals(idle, pixels(notice)));
        pending.get().complete(List.of(), "");
        awaitAttachments();
        assertFalse(files.busy());
        assertArrayEquals(idle, pixels(notice));
        assertEquals(send, bounds("chat_send"));
        assertEquals("保留我的草稿", room.chat.input.text());
    }

    @Test void failedReadRemainsVisibleAfterClosingThePanelWithoutObscuringSearch() throws Exception {
        var files = room.chat.attachments();
        var notice = new Rectangle(409, 642, 414, 47);
        var idle = pixels(notice);
        var search = pixels(bounds("chat_search"));
        String warning = "未能读取所选文件，请核对格式和权限。";
        files.chooser = callback -> callback.complete(List.of(), warning);
        click("chat_attachments");
        click("chat_files");
        click("chat_attach_done");
        awaitAttachments();
        assertEquals(warning, files.notice());
        assertFalse(Arrays.equals(idle, pixels(notice)));
        assertArrayEquals(search, pixels(bounds("chat_search")));

        // A separate chat warning must not replace the attachment failure.
        var upper = new Rectangle(409, 644, 414, 20);
        var lower = new Rectangle(409, 670, 414, 20);
        room.chat.hint = "请重新选择模型";
        paint();
        var attachmentWarning = pixels(upper);
        var accountWarning = pixels(lower);
        room.chat.hint = "请核对当前账号";
        paint();
        assertArrayEquals(attachmentWarning, pixels(upper));
        assertFalse(Arrays.equals(accountWarning, pixels(lower)));
        assertArrayEquals(search, pixels(bounds("chat_search")));
    }

    @Test void shelfCheckmarkAndSelectedListTrackTheSamePaper(@TempDir Path home) throws Exception {
        room.notebook.importPdf(Files.write(home.resolve("示例论文.pdf"), book()));
        click("chat_attachments");
        click("chat_shelf");
        awaitAttachments();
        var files = room.chat.attachments();
        assertTrue(files.shelf());
        var row = bounds("chat_attach_0");
        assertFalse(files.checked(0));
        int[] unchecked = pixels(row);
        click("chat_attach_0");
        awaitAttachments();
        assertTrue(files.checked(0));
        assertFalse(Arrays.equals(unchecked, pixels(row)));
        click("chat_selected");
        assertFalse(files.shelf());
        assertEquals(1, files.count());
        assertTrue(row.contains(bounds("chat_attach_0")));
        click("chat_attach_0");
        assertEquals(0, files.count());
        assertNull(canvas.find("chat_attach_0"));
    }

    @Test void lateMultiSelectionBelongsOnlyToItsOriginalConversation(@TempDir Path home) throws Exception {
        var first = room.chat.attachments();
        var pending = new AtomicReference<ChatFilePicker.Reply>();
        first.chooser = pending::set;
        room.chatText("比较两份笔记");
        click("chat_attachments");
        click("chat_files");
        click("chat_attach_done");
        click("chat_new");
        var one = Files.writeString(home.resolve("笔记一.md"), "甲");
        var two = Files.writeString(home.resolve("笔记二.tex"), "乙");
        pending.get().complete(List.of(one, two, one), "");
        while (first.busy()) {
            room.tick();
            Thread.sleep(5);
        }
        assertEquals(2, first.count());
        assertEquals(0, room.chat.attachments().count());
        assertEquals(1, room.chat.dialogue.threadCount());
        assertFalse(room.state().toString().contains("笔记一"));
    }

    private void awaitAttachments() throws InterruptedException {
        while (room.chat.attachments().busy()) {
            room.tick();
            Thread.sleep(5);
        }
        paint();
    }
}
