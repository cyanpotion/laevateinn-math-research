package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.preprints.PreprintDesk;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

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
import static org.lwjgl.glfw.GLFW.GLFW_KEY_END;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL;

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

    private static void preview(ResearchSession s, String open, String ask) throws Exception {
        click(s, open);
        until(s, () -> s.progress.isEmpty());
        click(s, ask);
        s.chatText("我想把研究结果公开。");
        click(s, "form_confirm");
        until(s, () -> visible(s, "approval_confirm") || s.progress.isEmpty() && !s.approval.showing());
    }

    private static void start(ResearchSession s, String open, String ask) throws Exception {
        preview(s, open, ask);
        click(s, "approval_confirm");
    }

    @ParameterizedTest
    @CsvSource({"help_submit, submit_ask", "preprint_open, preprint_ask"})
    void directQueueDoesNotSteerOrSwitchRoutesOnRetry(String open, String ask) throws Exception {
        try (var s = room()) {
            var finish = new CountDownLatch(1);
            var calls = new AtomicInteger();
            var channel = new StudioPublicationTurn.Channel("Responses 直连", (i, p, d) -> {
                calls.incrementAndGet();
                var output = (ResponseActivity) d;
                output.accept("未完成的回复");
                output.activity(ResponseActivity.Phase.RETRYING);
                finish.await();
                throw new IOException("private diagnostic");
            }, () -> true, text -> fail("Direct chat must not accept live steering"), true);
            s.publicationModel = ignored -> channel;
            boolean preprint = open.equals("preprint_open");
            String preview = channel.preview(s.language, preprint);
            assertTrue(preview.contains("Responses 直连") && preview.contains("下一轮"));
            assertTrue(preview.contains(preprint ? "不操作 Zenodo" : "不操作期刊网站"));
            assertFalse(preview.contains("Codex"));
            start(s, open, ask);
            try {
                until(s, () -> s.progress.contains("直连正在接续"));
                assertEquals("", s.publicationPartial());
                assertFalse(visible(s, "steer"));
                assertTrue(visible(s, "next_message"));
            } finally {
                finish.countDown();
            }
            until(s, () -> s.progress.isEmpty());
            assertEquals(1, calls.get());
            assertTrue(s.message.contains("未换通道") && s.message.contains("未操作网站"), s.message);
            assertFalse(s.message.contains("private"));
            assertFalse(Files.exists(s.profile.resolve("publications")));
        }
    }

    @ParameterizedTest
    @CsvSource({"help_submit, submit_ask", "preprint_open, preprint_ask"})
    void aNewEditionAfterPreviewRequiresReopeningWithoutSendingOrSavingTheQuestion(String open, String ask)
            throws Exception {
        try (var s = room()) {
            s.publicationModel = ignored -> new StudioPublicationTurn.Channel("test",
                    (i, p, d) -> fail("Expired approval must not reach the model"),
                    () -> false, text -> fail("Unexpected steering"));
            preview(s, open, ask);
            s.notebook.store().saveDraft(s.paper.id(), "New edition", PaperPdf.draft("Trees", "One edge."));
            click(s, "approval_confirm");
            until(s, () -> s.progress.isEmpty());
            assertTrue(s.message.contains("重新打开最新版"), s.message);
            assertTrue(s.message.contains("重新核对"), s.message);
            assertFalse(s.approval.showing());
            assertEquals(1, s.edition);
            assertTrue(SubmissionHistory.read(home, s.notebook.collection(), s.paper.id()).entries().isEmpty());
            assertTrue(SubmissionHistory.readPreprints(home, s.notebook.collection(), s.paper.id()).entries().isEmpty());
        }
    }

    @ParameterizedTest
    @CsvSource({"help_submit, submit_ask", "preprint_open, preprint_ask"})
    void aModelErrorCannotClaimANewEditionOrExposeItsDiagnostic(String open, String ask) throws Exception {
        try (var s = room()) {
            var calls = new AtomicInteger();
            s.publicationModel = ignored -> new StudioPublicationTurn.Channel("test", (i, p, d) -> {
                calls.incrementAndGet();
                throw new IOException("稿件已经更新，请重新打开。 " + home);
            }, () -> false, text -> fail("Unexpected steering"));
            start(s, open, ask);
            until(s, () -> s.progress.isEmpty());
            assertEquals(1, calls.get());
            assertEquals("未完成本轮对话。请核对记录、账号和网络，没有执行网站操作。", s.message);
        }
    }

    @ParameterizedTest
    @CsvSource({"help_submit, submit_ask", "preprint_open, preprint_ask"})
    void failedPreparationAndCancelledApprovalKeepAnEditableQuestionUntilSent(String open, String ask)
            throws Exception {
        try (var s = room()) {
            var calls = new AtomicInteger();
            s.publicationModel = ignored -> { throw new IOException(); };
            click(s, open);
            until(s, () -> s.progress.isEmpty());
            click(s, ask);
            String question = "请核对署名。\n保留作者顺序。";
            s.chatText(question);
            click(s, "form_confirm");
            until(s, () -> s.progress.isEmpty());
            assertFalse(s.approval.showing());

            s.publicationModel = ignored -> new StudioPublicationTurn.Channel("test", (i, p, d) -> {
                calls.incrementAndGet();
                return "已核对。";
            }, () -> false, text -> fail("Unexpected steering"));
            click(s, ask);
            assertTrue(visible(s, "form_confirm"));
            click(s, "form_confirm");
            until(s, () -> s.progress.isEmpty());
            assertFalse(visible(s, "approval_next"));
            assertFalse(visible(s, "approval_back"));
            click(s, "approval_cancel");
            assertEquals(0, calls.get());
            assertFalse(StudioUsageNotice.known(s.profile));

            click(s, ask);
            s.chatKey(GLFW_KEY_END, GLFW_MOD_CONTROL);
            String addition = "再看看题名。";
            s.chatText(addition);
            click(s, "form_confirm");
            until(s, () -> visible(s, "approval_confirm") || s.progress.isEmpty() && !s.approval.showing());
            assertEquals(0, calls.get());
            click(s, "approval_confirm");
            until(s, () -> s.progress.isEmpty());
            assertEquals(1, calls.get());
            assertTrue(StudioUsageNotice.known(s.profile));
            var log = s.submissionOpen() ? new StudioSubmissionThread(s).history() : new StudioPreprintThread(s).history();
            assertEquals(List.of("PLAYER", "CODEX"), log.entries().stream().map(SubmissionHistory.Entry::kind).toList());
            assertEquals(question + addition, log.entries().getFirst().text());
            click(s, ask);
            assertTrue(s.form.showing());
            assertFalse(visible(s, "form_confirm"));
        }
    }

    @ParameterizedTest
    @CsvSource({"help_submit, submit_ask", "preprint_open, preprint_ask"})
    void unsentQuestionsExcludeCredentialsAndDoNotSurviveLeavingTheDesk(String open, String ask) throws Exception {
        try (var s = room()) {
            s.publicationModel = ignored -> { throw new IOException(); };
            click(s, open);
            until(s, () -> s.progress.isEmpty());
            click(s, ask);
            s.chatText(s.submissionOpen() ? "password=example" : "abc123".repeat(10));
            click(s, "form_confirm");
            until(s, () -> s.progress.isEmpty());
            click(s, ask);
            assertFalse(visible(s, "form_confirm"));
            s.chatText("只留在本页。");
            click(s, "form_confirm");
            until(s, () -> s.progress.isEmpty());
            click(s, "report_close");
            click(s, open);
            until(s, () -> s.progress.isEmpty());
            click(s, ask);
            assertTrue(s.form.showing());
            assertFalse(visible(s, "form_confirm"));
        }
    }

    @ParameterizedTest
    @CsvSource({"help_submit, submit_ask", "preprint_open, preprint_ask"})
    void queuedQuestionWaitsForTheNextExchangeAndNeverPerformsASiteAction(String open, String ask)
            throws Exception {
        try (var s = room()) {
            var finish = new CountDownLatch(1);
            var calls = new AtomicInteger();
            s.publicationModel = ignored -> new StudioPublicationTurn.Channel("test", (i, p, d) -> {
                int n = calls.incrementAndGet();
                if (n == 1) finish.await();
                else assertTrue(p.contains("解释本次进展"));
                return "{\"reply\":\"已经完成核对。\"}";
            }, () -> true, text -> fail("Queued text must not steer"));
            start(s, open, ask);
            try {
                until(s, () -> visible(s, "steer") && calls.get() == 1);
                click(s, "steer");
                s.chatText("解释本次进展");
                s.chatKey(org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER, org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL);
                assertFalse(s.form.showing());
                assertTrue(s.hasQueuedConversation());
                assertTrue(visible(s, "next_message"));
                assertEquals(1, calls.get());
                click(s, "next_message");
                click(s, "form_confirm");
                assertEquals(1, calls.get());
            } finally { finish.countDown(); }
            until(s, () -> s.progress.isEmpty());
            assertEquals(2, calls.get(), s.message);
            assertFalse(Files.exists(s.profile.resolve("publications")));
        }
    }

    @ParameterizedTest
    @CsvSource({"help_submit, submit_ask", "preprint_open, preprint_ask"})
    void cancellingLeavesAQueuedQuestionForReviewAndDoesNotAutoSend(String open, String ask) throws Exception {
        try (var s = room()) {
            var calls = new AtomicInteger();
            var finish = new CountDownLatch(1);
            s.publicationModel = ignored -> new StudioPublicationTurn.Channel("test", (i, p, d) -> {
                calls.incrementAndGet();
                finish.await();
                return "本轮不会正常完成。";
            }, () -> true, text -> fail("A queued question cannot steer"));
            start(s, open, ask);
            try {
                until(s, () -> visible(s, "next_message") && calls.get() == 1);
                click(s, "next_message");
                s.chatText("下一轮请核对署名。");
                click(s, "form_confirm");
                assertTrue(s.hasQueuedConversation());
                click(s, "cancel");
                until(s, () -> s.progress.isEmpty());
                assertTrue(s.form.showing());
                assertTrue(visible(s, "form_confirm"));
                click(s, "form_cancel");
                assertEquals(1, calls.get());
                assertFalse(Files.exists(s.profile.resolve("publications")));
            } finally { finish.countDown(); }
        }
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

    @Test void finishingWhileTypingStartsOneFollowUpAndReviewingDraftNeverPublishes() throws Exception {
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
            until(s, () -> s.progress.isEmpty());
            assertFalse(s.approval.showing());
            assertEquals(2, calls.get());
            click(s, "preprint_draft");
            until(s, () -> s.progress.isEmpty());
            assertTrue(s.form.showing());
            click(s, "form_cancel");
            assertFalse(PreprintDesk.template(s.notebook, s.paper.id(), 1, home, s.profile).contains("摘要=Two vertices."));
            assertFalse(Files.exists(s.profile.resolve("publications")));
            var entries = new StudioPreprintThread(s).history().entries();
            assertEquals(List.of("PLAYER", "CODEX", "PLAYER", "CODEX"),
                    entries.stream().map(SubmissionHistory.Entry::kind).toList());
            assertEquals("补充边的数量。", entries.get(2).text());
            click(s, "report_close");
            assertNull(s.preprint);
        }
    }
}
