package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class StudioPublicationLateEditTest {
    private static void settle(ResearchSession s) throws InterruptedException {
        while (!s.progress.isEmpty()) {
            s.tick();
            Thread.sleep(5);
        }
        s.tick();
    }

    private static void click(ResearchSession s, String id) throws InterruptedException {
        while (true) {
            s.tick();
            var button = s.state().path("controls").valueStream()
                    .filter(c -> id.equals(c.path("id").asText())).findFirst().orElse(null);
            if (button != null) {
                var at = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
                assertTrue(s.input("ui_click", at).path("ok").asBoolean(), id);
                return;
            }
            assertTrue(!s.progress.isEmpty() || s.approval.showing(), () -> id + " · " + s.message);
            Thread.sleep(5);
        }
    }

    @Test void cancellingAfterSteeringClosesPreservesTheUnsentEditForFreshApproval(@TempDir Path home)
            throws Exception {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            s.nativeEditor();
            var book = s.notebook;
            String id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
            book.store().saveDraft(id, "Two vertices.", PaperPdf.draft("Trees", "Two vertices."));
            var calls = new CopyOnWriteArrayList<String>();
            var running = new AtomicBoolean();
            var waitForCancellation = new CountDownLatch(1);
            s.publicationModel = ignored -> new StudioPublicationTurn.Channel("test", (rules, prompt, delta) -> {
                calls.add(prompt);
                if (calls.size() == 1) {
                    running.set(true);
                    waitForCancellation.await();
                }
                return "请先检查许可。";
            }, running::get, calls::add);

            for (String key : List.of("library", "book_0", "research_record", "help_submit", "submit_ask"))
                click(s, key);
            s.chatText("请核对投稿材料。");
            click(s, "form_confirm");
            click(s, "approval_confirm");
            click(s, "steer");
            String edit = "先别提交，请检查许可。";
            s.chatText(edit);
            // Codex has stopped accepting corrections, but the worker has not returned yet.
            running.set(false);
            click(s, "form_confirm");
            assertFalse(s.approval.showing());
            click(s, "cancel");
            settle(s);
            assertEquals(1, calls.size());
            var entries = new StudioSubmissionThread(s).history().entries();
            assertEquals(List.of("PLAYER", "INTERRUPTED"), entries.stream().map(SubmissionHistory.Entry::kind).toList());
            assertTrue(s.approval.showing(), s.message);
            click(s, "approval_confirm");
            settle(s);
            assertEquals(2, calls.size());
            assertTrue(calls.getLast().contains("INTERRUPTED"));
            assertTrue(calls.getLast().endsWith("\n作者本轮说\n" + edit));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void lateEditWaitsForHistoryAndOpensOnlyAnUnsentPreviewOnTheSameDesk(boolean stay, @TempDir Path home)
            throws Exception {
        try (var s = new ResearchSession(home, home.resolve("profile"), false)) {
            var draft = new AtomicReference<Consumer<String>>();
            s.editor = (title, initial, done) -> draft.set(done);
            var reply = new CountDownLatch(1);
            var saving = new CountDownLatch(1);
            var saved = new CountDownLatch(1);
            var channel = new StudioPublicationTurn.Channel("test", (rules, question, delta) -> {
                reply.await();
                return "请核对署名。";
            }, () -> true, value -> fail("Must not steer a closed turn"));
            var previews = new ArrayList<String>();
            var active = new boolean[]{true};
            var turn = new StudioPublicationTurn(s, channel, () -> active[0],
                    (kind, text) -> fail("Must not persist an unsent draft"), text -> {
                        assertNull(s.publicationTurn);
                        assertTrue(s.progress.isEmpty());
                        previews.add(text);
                    });
            turn.start("核对中", (model, delta) -> {
                String answer = model.ask("", "请看一下。", delta);
                saving.countDown();
                saved.await();
                return answer;
            });
            turn.edit();
            assertNotNull(draft.get());
            reply.countDown();
            saving.await();
            assertFalse(turn.canSteer());
            draft.get().accept("先别提交，请检查许可。");
            assertTrue(previews.isEmpty());
            active[0] = stay;
            saved.countDown();
            settle(s);
            assertEquals(stay ? List.of("先别提交，请检查许可。") : List.of(), previews);
        }
    }
}
