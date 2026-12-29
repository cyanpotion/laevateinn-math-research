package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.laevateinn.ResearchSession.Screen.*;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(90)
class StudioPublicationTurnTest {
    @TempDir Path home;

    private ResearchSession room() throws IOException {
        var s = new ResearchSession(home, home.resolve("player"), false);
        s.nativeEditor();
        var book = s.notebook;
        if (book.store().list().isEmpty()) {
            String id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
            book.store().saveDraft(id, "\\section{Trees}\nTwo vertices.", PaperPdf.draft("Trees", "Two vertices."));
        }
        for (String key : List.of("library", "book_0", "research_record")) press(s, key);
        assertEquals(RESEARCH, s.screen);
        return s;
    }

    private static void press(ResearchSession s, String id) {
        s.execute("press", JSON.createObjectNode().put("id", id));
    }

    private static void click(ResearchSession s, String id) throws InterruptedException {
        var button = s.state().path("controls").valueStream()
                .filter(c -> id.equals(c.path("id").asText())).findFirst().orElseThrow(() -> new AssertionError(id));
        assertTrue(button.path("nativeOnly").asBoolean(), id);
        var at = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertThrows(IllegalArgumentException.class, () -> press(s, id));
        assertThrows(IllegalArgumentException.class, () -> s.execute("ui_click", at));
        assertTrue(s.input("ui_click", at).path("ok").asBoolean(), id);
    }

    private static void until(ResearchSession s, BooleanSupplier ready) throws InterruptedException {
        while (!ready.getAsBoolean()) {
            s.tick();
            Thread.sleep(5);
        }
        s.tick();
    }

    private static boolean visible(ResearchSession s, String id) {
        return s.state().path("controls").valueStream().anyMatch(c -> id.equals(c.path("id").asText()));
    }

    private static void start(ResearchSession s, String open, String ask) throws Exception {
        click(s, open);
        until(s, () -> s.progress.isEmpty());
        click(s, ask);
        s.chatText("我想把研究结果公开。");
        click(s, "form_confirm");
        until(s, () -> visible(s, "approval_confirm") || s.progress.isEmpty() && !s.approval.showing());
        click(s, "approval_confirm");
    }

    @Test void steeringFailureRetainsTextAndNeverProducesAnAction() throws Exception {
        try (var s = room()) {
            var stop = new CountDownLatch(1);
            s.publicationModel = ignored -> new StudioPublicationTurn.Channel("test", (i,p,d) -> {
                d.accept("{\"reply\":\"部分输出。");
                stop.await();
                return "{\"reply\":\"这条回复已经过时。\"}";
            }, () -> true, text -> {
                stop.countDown();
                throw new IOException();
            });
            start(s, "help_submit", "submit_ask");
            until(s, () -> !s.publicationPartial().isEmpty() && visible(s, "steer"));
            click(s, "steer");
            s.chatText("改为暂不公开。");
            click(s, "form_confirm");
            until(s, () -> s.progress.isEmpty());
            assertTrue(s.message.contains("未确认"), s.message);
            assertFalse(visible(s, "submit_review"));
            var rows = new StudioSubmissionThread(s).history().entries();
            assertEquals(List.of("PLAYER", "STEERING", "STEER_FAILED", "INTERRUPTED"),
                    rows.stream().map(SubmissionHistory.Entry::kind).toList());
            assertEquals("改为暂不公开。", rows.get(1).text());
            assertTrue(s.publicationPartial().isEmpty());
        }
    }

    @Test void finishingWhileTypingRequiresFreshPreviewAndReviewingDraftNeverPublishes() throws Exception {
        try (var s = room()) {
            var stop = new CountDownLatch(1);
            var calls = new AtomicInteger();
            s.publicationModel = ignored -> new StudioPublicationTurn.Channel("test", (i,p,d) -> {
                calls.incrementAndGet();
                stop.await();
                return "{\"reply\":\"建议这样写。\",\"draft\":\"摘要=Two vertices.\"}";
            }, () -> true, text -> fail("turn already ended"));
            start(s, "preprint_open", "preprint_ask");
            until(s, () -> visible(s, "steer"));
            click(s, "steer");
            s.chatText("补充边的数量。");
            stop.countDown();
            until(s, () -> s.progress.isEmpty());
            click(s, "form_confirm");
            until(s, () -> s.approval.showing() || s.progress.isEmpty());
            click(s, "approval_cancel");
            assertEquals(1, calls.get());
            click(s, "preprint_draft");
            until(s, () -> s.progress.isEmpty());
            assertTrue(s.form.showing());
            click(s, "form_cancel");
            assertFalse(PreprintDesk.template(s.notebook, s.paper.id(), 1, home, s.profile).contains("摘要=Two vertices."));
            assertFalse(Files.exists(s.profile.resolve("publications")));
            assertEquals(2, new StudioPreprintThread(s).history().size());
            click(s, "report_close");
            assertNull(s.preprint);
        }
    }
}
