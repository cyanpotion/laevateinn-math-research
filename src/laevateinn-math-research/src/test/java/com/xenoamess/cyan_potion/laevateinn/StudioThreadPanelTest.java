package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Binding;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Entry;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Snapshot;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Rectangle;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

/** Synthetic registration and native queue. No subscription or model requests. */
@Timeout(30)
final class StudioThreadPanelTest {
    @TempDir Path home;
    private ResearchSession room;
    private StudioDialogue dialogue;
    private final Binding binding = new Binding(UUID.randomUUID(), UUID.randomUUID(), "1".repeat(64), "2".repeat(64));
    private final Backend backend = new Backend();
    private final StudioThreadPanel panel = new StudioThreadPanel((s, ref, check) -> {
        check.run();
        assertEquals(binding, ref);
        return backend;
    });

    @BeforeEach void open() throws Exception {
        var profile = home.resolve("profile");
        var advisor = SyntheticAdvisor.open(home, profile, 0);
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        var owner = advisor.profiles().isEmpty() ? advisor.addAccount("Sample") : advisor.profiles().getFirst().id();
        advisor.login(owner);
        advisor.followPriority();
        advisor.seedModels(advisor.profiles().getFirst(),
                List.of(new Model("gpt-6-astra", "Default", List.of("xhigh"))));
        room.chat.open(room);
        dialogue = room.chat.dialogue;
    }

    @AfterEach void close() {
        panel.close();
        if (room != null) room.close();
    }

    private void pair(String question, String answer) {
        var pending = dialogue.begin(room, question);
        assertTrue(dialogue.completed(room, pending, answer, List.of(), false, "", binding));
    }

    private void click(String id) {
        var control = room.state().path("controls").valueStream().filter(row -> id.equals(row.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id));
        var point = JSON.createObjectNode().put("x", control.get("x").asInt()).put("y", control.get("y").asInt());
        if (!id.equals("library") && !id.equals("book_0")) {
            assertTrue(control.path("nativeOnly").asBoolean(), id);
            assertThrows(IllegalArgumentException.class, () -> room.execute("ui_click", point));
        }
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), id);
    }

    private void complete() throws InterruptedException {
        while (panel.working()) {
            room.tick();
            Thread.sleep(1);
        }
    }

    private void press(String id) throws InterruptedException {
        panel.press(room, id);
        complete();
    }

    @Test void desktopOnlyLocalRollbackPagesAndPreservesTheOriginalDraftAndTurnMetadata() throws Exception {
        for (int i = 1; i <= 8; i++) pair("Question " + i, "Answer " + i);
        int original = dialogue.current();
        var asked = dialogue.times(0);
        room.chatText("Existing draft");
        click("chat_threads");
        click("threads_local");
        click("threads_next");
        click("threads_turn_5");
        assertEquals(8, dialogue.turns().size());
        click("threads_cancel");
        click("threads_turn_5");
        click("threads_confirm");
        assertNotEquals(original, dialogue.current());
        assertEquals(2, dialogue.turns().size());
        assertEquals(asked, dialogue.times(0));
        assertEquals("Question 3", room.chat.input.text());
        assertNull(dialogue.binding());
        assertTrue(dialogue.select(original));
        assertEquals(8, dialogue.turns().size());
        assertEquals("Existing draft", dialogue.draft());
        assertEquals(binding, dialogue.binding());
        assertFalse(dialogue.anyRunning());
    }

    @Test void nativeBindingRoundTripsAndNeverTravelsAcrossAHistoryGapOrTemporaryChat() throws Exception {
        pair("Count", "Three");
        assertTrue(dialogue.canRestore(room));
        dialogue.toggleHistory();
        assertFalse(dialogue.canRestore(room));
        dialogue.toggleHistory();
        room.close();
        byte[] bytes = ProfileFiles.readChats(home.resolve("profile")).orElseThrow();
        assertTrue(new String(bytes, US_ASCII).startsWith("chat-history-v8\t"));
        assertArrayEquals(bytes, StudioChatArchive.encode(StudioChatArchive.decode(bytes)));
        open();
        assertTrue(dialogue.select(dialogue.threads().getFirst().id()));
        room.chat.sync(room);
        assertEquals(binding, dialogue.binding());
        assertTrue(dialogue.canRestore(room));
        pair("A gap", "token: private");
        pair("After", "Public again");
        assertNull(dialogue.binding());
        pair("Last", "Public again");
        dialogue.branch(3, Instant.now(), null);
        assertEquals(1, dialogue.context().size());
        assertEquals("After", dialogue.context().getFirst().question());
        assertFalse(dialogue.canRestore(room));
        dialogue.create();
        dialogue.toggleTemporary();
        pair("Temporary", "One");
        assertNull(dialogue.binding());
        assertFalse(dialogue.canRestore(room));
    }

    @Test void nativeRollbackUsesTheSelectedIdAndLeavesInjectedTextOnlyPairsOutsideTheNativeRange() throws Exception {
        pair("Injected", "One");
        pair("Same", "Two");
        pair("Same", "Three");
        press("chat_threads");
        press("threads_native");
        var canvas = new StudioCanvas();
        paint(canvas, "zh-CN");
        assertNotNull(canvas.find("threads_turn_1"));
        assertNull(canvas.find("threads_turn_2"));
        press("threads_turn_1");
        paint(canvas, "en");
        assertNull(backend.before);
        press("threads_confirm");
        assertEquals("native-a", backend.before);
        assertEquals(1, dialogue.turns().size());
        assertEquals("Injected", dialogue.turns().getFirst().question());
        assertEquals("Same", room.chat.input.text());
        assertEquals("3".repeat(64), dialogue.binding().digest());
        assertFalse(panel.showing());
        assertFalse(dialogue.anyRunning());
    }

    @Test void allQueueOperationsUseTheSelectedEntryAndTakingDoesNotSend() throws Exception {
        pair("One", "First");
        pair("Two", "Second");
        backend.rows.add(new Entry("q1", "Repeat"));
        backend.rows.add(new Entry("q2", "Repeat"));
        press("chat_threads");
        press("threads_native");
        var canvas = new StudioCanvas();
        for (String language : List.of("zh-CN", "en")) {
            paint(canvas, language);
            assertNotNull(canvas.find("threads_take_1"));
            assertNull(canvas.find("threads_turn_0"));
        }
        press("threads_up_1");
        assertEquals("q2", backend.rows.getFirst().id());
        press("threads_down_0");
        assertEquals("q1", backend.rows.getFirst().id());
        press("threads_edit_1");
        edit("Edited");
        assertEquals(new Entry("q2", "Edited"), backend.rows.getLast());
        press("threads_add");
        edit("token: not allowed");
        assertTrue(room.form.showing());
        assertEquals(2, backend.rows.size());
        edit("Another");
        assertEquals(3, backend.rows.size());
        press("threads_remove_0");
        press("threads_cancel");
        assertEquals(3, backend.rows.size());
        press("threads_remove_0");
        press("threads_confirm");
        assertEquals(2, backend.rows.size());
        room.chatText("Existing draft");
        press("threads_take_0");
        assertEquals(2, backend.rows.size());
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatKey(GLFW_KEY_BACKSPACE, 0);
        press("threads_take_0");
        assertEquals(List.of(new Entry("added", "Another")), backend.rows);
        assertEquals("Edited", room.chat.input.text());
        assertTrue(dialogue.hasSavedDraft(dialogue.current()));
        assertFalse(panel.showing());
        assertFalse(room.chat.anyBusy());
        assertEquals(2, dialogue.turns().size());
    }

    @Test void lateInspectionCannotSupplyAnotherConversationsQueue() throws Exception {
        pair("One", "First");
        pair("Two", "Second");
        backend.rows.add(new Entry("q1", "Only for the original conversation"));
        backend.release = new CountDownLatch(1);
        press("chat_threads");
        panel.press(room, "threads_queue");
        assertTrue(backend.started.await(5, TimeUnit.SECONDS));
        room.chat.press(room, "chat_new");
        backend.release.countDown();
        complete();
        var canvas = new StudioCanvas();
        paint(canvas, "en");
        assertNull(canvas.find("threads_take_0"));
        assertTrue(room.chat.input.text().isEmpty());
        assertEquals(1, backend.rows.size());
    }

    @Test void aLostDequeueReceiptLeavesTheDraftRecoverableWithoutAutomaticDispatch() throws Exception {
        pair("One", "First");
        pair("Two", "Second");
        var entry = new Entry("pending", "Review before sending");
        backend.rows.add(entry);
        backend.loseReceipt = true;
        press("chat_threads");
        press("threads_queue");
        press("threads_take_0");
        assertTrue(backend.rows.isEmpty());
        assertTrue(backend.draftSavedBeforeRemoval);
        assertFalse(room.chat.anyBusy());
        assertEquals(entry.text(), room.chat.input.text());
        panel.close();
        room.close();
        open();
        room.chat.press(room, "chat_pick_" + dialogue.threads().getFirst().id());
        assertEquals(entry.text(), room.chat.input.text());
        assertFalse(room.chat.anyBusy());
    }

    @Test void aConcurrentEditOfTheSameQueueIdCannotBeOverwrittenOrDeletedByAnOldPreview() throws Exception {
        pair("One", "First");
        pair("Two", "Second");
        backend.rows.add(new Entry("q1", "Original message"));
        press("chat_threads");
        press("threads_queue");
        press("threads_edit_0");
        var changed = new Entry("q1", "Edited in a second window");
        backend.rows.set(0, changed);
        edit("First window");
        assertEquals(List.of(changed), backend.rows);
        press("threads_queue");
        press("threads_remove_0");
        var latest = new Entry("q1", "Newer edit");
        backend.rows.set(0, latest);
        press("threads_confirm");
        assertEquals(List.of(latest), backend.rows);
        assertFalse(room.chat.anyBusy());
    }

    @Test void resumingDoesNotSendAndAChangedAccountCannotReadThePreviousNativeQueue() throws Exception {
        pair("One", "First");
        pair("Two", "Second");
        room.chatText("Keep this");
        press("chat_threads");
        press("threads_resume");
        assertFalse(panel.showing());
        assertFalse(room.chat.anyBusy());
        assertEquals("Keep this", room.chat.input.text());
        var next = room.advisor.addAccount("Other");
        room.advisor.login(next);
        room.advisor.moveAccount(next, 0);
        assertTrue(room.advisor.followPriority());
        room.chat.sync(room);
        assertFalse(dialogue.canRestore(room));
        press("chat_threads");
        var canvas = new StudioCanvas();
        paint(canvas, "en");
        assertNull(canvas.find("threads_resume"));
        assertNull(canvas.find("threads_queue"));
        assertNotNull(canvas.find("threads_local"));
    }

    @Test void pausedPaperCanExplicitlyForgetTheWriterWithoutChangingTheResearchLog() throws Exception {
        var book = room.notebook;
        var topic = book.topics().add("Counting", "How many subsets does a pair have?");
        var id = book.startReviewed(topic, "", 1, Notebook.Harness.CODEX).id();
        var run = book.saveRun(id, ResearchRun.start(id, 1, 1));
        room.chat.escape(room);
        click("library");
        click("book_0");
        var paper = CoordinatorCheckpoint.select(room);
        CoordinatorCheckpoint.save(paper, new CoordinatorCheckpoint.Detail(binding,
                new Advisor.Choice("gpt-6-astra", "xhigh"), false));
        click("desk_threads");
        click("threads_reset");
        click("threads_cancel");
        assertEquals(binding, CoordinatorCheckpoint.read(paper));
        click("threads_reset");
        click("threads_confirm");
        while (room.threads.working()) {
            room.tick();
            Thread.sleep(1);
        }
        assertFalse(room.threads.showing());
        assertNull(CoordinatorCheckpoint.read(paper));
        assertEquals(run, book.run(id).orElseThrow());
    }

    private void edit(String text) throws InterruptedException {
        assertTrue(room.form.showing());
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText(text);
        room.chatKey(GLFW_KEY_ENTER, GLFW_MOD_CONTROL);
        complete();
    }

    private void paint(StudioCanvas canvas, String language) {
        canvas.language.texts().setLanguage(language);
        canvas.g = canvas.frame.createGraphics();
        try {
            panel.paint(canvas, room);
            var bounds = new ArrayList<Rectangle>();
            for (var c : canvas.controls) {
                assertTrue(c.nativeOnly());
                assertFalse(c.id().contains(binding.thread().toString()));
                var box = new Rectangle(c.x(), c.y(), c.w(), c.h());
                assertTrue(bounds.stream().noneMatch(box::intersects), c.id());
                bounds.add(box);
            }
        } finally {
            canvas.g.dispose();
        }
    }

    private final class Backend implements StudioThreadOperations {
        final List<Entry> rows = new ArrayList<>();
        final CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release;
        String before;
        boolean loseReceipt, draftSavedBeforeRemoval;

        private Snapshot current() { return new Snapshot(binding, List.of("native-a", "native-b"), rows); }
        @Override public Snapshot inspect() throws InterruptedException {
            started.countDown();
            if (release != null) release.await();
            return current();
        }
        @Override public Snapshot revert(String id) {
            before = id;
            var next = new Binding(binding.request(), binding.thread(), "3".repeat(64), binding.settings());
            return new Snapshot(next, List.of(), List.of());
        }
        @Override public Snapshot add(String text) { rows.add(new Entry("added", text)); return current(); }
        @Override public Snapshot update(Entry expected, String text) throws IOException {
            int index = rows.indexOf(expected);
            if (index == -1) throw new IOException();
            rows.set(index, new Entry(expected.id(), text));
            return current();
        }
        @Override public Snapshot delete(Entry expected) throws IOException {
            if (!rows.remove(expected)) throw new IOException();
            return current();
        }
        @Override public Snapshot reorder(List<String> ids) {
            var copy = List.copyOf(rows);
            rows.clear();
            for (String id : ids) rows.add(copy.stream().filter(row -> id.equals(row.id())).findFirst().orElseThrow());
            return current();
        }
        @Override public Snapshot take(Entry entry) throws IOException {
            var bytes = ProfileFiles.readChats(home.resolve("profile")).orElseThrow();
            draftSavedBeforeRemoval = StudioChatArchive.decode(bytes).getFirst().draft().equals(entry.text());
            assertTrue(rows.remove(entry));
            if (loseReceipt) throw new IOException();
            return current();
        }
    }
}
