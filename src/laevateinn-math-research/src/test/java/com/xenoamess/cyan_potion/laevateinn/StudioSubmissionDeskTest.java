package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.ResearchSession.Screen.*;
import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

@Timeout(60)
class StudioSubmissionDeskTest {
    @TempDir Path home;

    private ResearchSession room() throws IOException {
        var s = new ResearchSession(home, home.resolve("player"), false);
        s.nativeEditor();
        var book = s.notebook;
        String id = book.start(book.topics().add("Trees", "How many edges?").id(), "stable").id();
        book.store().saveDraft(id, "\\section{Trees}\nTwo vertices.", PaperPdf.draft("Trees", "Two vertices."));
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
        settle(s);
    }

    private static void settle(ResearchSession s) throws InterruptedException {
        while (!s.progress.isEmpty()) {
            s.tick();
            Thread.sleep(5);
        }
        s.tick();
    }

    private static boolean visible(ResearchSession s, String id) {
        return s.state().path("controls").valueStream().anyMatch(c -> id.equals(c.path("id").asText()));
    }

    @Test void theDesktopCanChooseASeparateJournalPdfAndReturnToTheSameArchive() throws Exception {
        var chosen = home.resolve("给期刊的最终稿 官网要求.pdf");
        byte[] pdf = PaperPdf.draft("Anonymized", "Reformatted without abstract.");
        java.nio.file.Files.write(chosen, pdf);
        try (var s = room()) {
            var id = s.paper.id();
            var version = s.edition;
            byte[] archived = s.notebook.store().readPdf(id, version);
            s.pdfChooser = reply -> reply.accept(chosen);
            click(s, "help_submit");
            assertFalse(visible(s, "submit_original"));
            byte[] mask = s.screenshot();
            click(s, "submit_copy");
            click(s, "form_choose_pdf");
            assertTrue(visible(s, "form_confirm"));
            assertFalse(s.state().toString().contains(chosen.getFileName().toString()));
            assertTrue(new StudioSubmissionThread(s).history().entries().isEmpty());
            click(s, "form_confirm");
            assertTrue(visible(s, "submit_original"), s.message);
            var saved = new StudioSubmissionThread(s);
            assertEquals("COPY_SELECTED", saved.history().entries().getLast().kind());
            var upload = saved.preview("Which PDF would you use?", null);
            assertEquals(List.of("submission.pdf"), upload.files());
            assertFalse(upload.body().contains(chosen.getFileName().toString()));
            assertFalse(upload.body().contains(home.toString()));
            assertArrayEquals(mask, s.screenshot());
            click(s, "report_close");
            click(s, "help_submit");
            assertTrue(visible(s, "submit_original"));
            click(s, "submit_original");
            assertFalse(visible(s, "submit_original"));
            var reset = new StudioSubmissionThread(s);
            assertEquals(List.of("main.pdf", "main.tex"), reset.preview("What is selected now?", null).files());
            assertEquals("COPY_CLEARED", reset.history().entries().getLast().kind());
            assertArrayEquals(archived, s.notebook.store().readPdf(id, version));
            assertArrayEquals(pdf, java.nio.file.Files.readAllBytes(chosen));
        }
    }

    @Test void cancelledSelectionDoesNotChangeHistoryAndUnresolvedWebActionsBlockReplacement() throws Exception {
        try (var s = room()) {
            var callbacks = new java.util.ArrayDeque<java.util.function.Consumer<Path>>();
            s.pdfChooser = callbacks::add;
            click(s, "help_submit");
            click(s, "submit_copy");
            click(s, "form_choose_pdf");
            callbacks.remove().accept(null);
            settle(s);
            click(s, "form_cancel");
            click(s, "submit_copy");
            s.form.type("relative.pdf");
            click(s, "form_confirm");
            assertTrue(s.message.contains("完整路径"), s.message);
            var thread = new StudioSubmissionThread(s);
            assertTrue(thread.history().entries().isEmpty());
            thread.note("CLICKED", "核对上次递交");
            click(s, "submit_reload");
            assertFalse(visible(s, "submit_copy"));
            assertFalse(visible(s, "submit_original"));
            assertTrue(visible(s, "submit_check"));
        }
    }

    @Test void directEntryIsPrivateAndReturningDoesNotExecuteAnAction() throws Exception {
        try (var s = room()) {
            assertTrue(visible(s, "preprint_open"));
            click(s, "help_submit");
            assertTrue(s.submissionOpen(), s.message);
            assertTrue(s.state().path("shortcuts").isEmpty());
            assertFalse(visible(s, "submit_review"));
            assertFalse(visible(s, "submit_check"));
            byte[] mask = s.screenshot();
            click(s, "submit_ask");
            assertTrue(s.form.showing());
            s.form.key(GLFW_KEY_ESCAPE, 0);
            assertFalse(s.form.showing());
            click(s, "submit_browser");
            s.form.type("http://127.0.0.1/auth?token=not-a-site");
            s.form.key(GLFW_KEY_ENTER, GLFW_MOD_CONTROL);
            assertTrue(s.message.contains("HTTPS"), s.message);
            assertTrue(new StudioSubmissionThread(s).history().entries().isEmpty());
            var thread = new StudioSubmissionThread(s);
            thread.note("PLAYER", "A private question about Test Journal\n".repeat(32));
            click(s, "submit_reload");
            assertTrue(visible(s, "report_prev"));
            assertFalse(s.state().toString().contains("A private question"));
            assertArrayEquals(mask, s.screenshot());
            click(s, "report_prev");
            assertTrue(visible(s, "report_next"));
            click(s, "report_close");
            assertNull(s.submission);
            assertEquals(RESEARCH, s.screen);
            click(s, "help_submit");
            assertTrue(visible(s, "report_prev"));
            assertEquals(thread.history(), new StudioSubmissionThread(s).history());
            click(s, "library");
            assertNull(s.submission);
        }
    }

    @Test void websiteConsentUsesReadOnlyPreviewWithNoAutomaticApprovalOrDoubleClick() throws Exception {
        try (var s = room()) {
            StudioUsageNotice.remember(s.profile);
            click(s, "help_submit");
            String action = "第 1 版 · journal.example\n上传本版归档原件 main.pdf";
            var approvals = new java.util.ArrayList<String>();
            for (String choice : List.of("approval_cancel", "approval_confirm")) {
                s.review(StudioApprovalPanel.PORTAL_ACTION, false).show("请核对网站", action, approvals::add);
                assertFalse(s.form.showing());
                assertTrue(s.approval.showing());
                while (!visible(s, "approval_confirm")) {
                    s.tick();
                    Thread.sleep(5);
                }
                var button = s.state().path("controls").valueStream()
                        .filter(c -> "approval_confirm".equals(c.path("id").asText())).findFirst().orElseThrow();
                assertTrue(button.path("x").asInt() < 510 && button.path("y").asInt() > 633);
                assertTrue(approvals.isEmpty());
                click(s, choice);
                assertFalse(s.approval.showing());
                assertTrue(s.submissionOpen());
            }
            assertEquals(List.of(action), approvals);
        }
    }

    @Test void offlineManualProgressAppearsInTheNextPreviewWithoutBecomingAReceipt() throws Exception {
        try (var s = room()) {
            click(s, "help_submit");
            byte[] mask = s.screenshot();
            click(s, "submit_note");
            s.form.key(GLFW_KEY_ESCAPE, 0);
            click(s, "submit_note");
            s.form.type("password=do-not-save");
            s.form.key(GLFW_KEY_ENTER, GLFW_MOD_CONTROL);
            settle(s);
            assertTrue(new StudioSubmissionThread(s).history().entries().isEmpty());

            String progress = "Saved the revised cover letter on the journal site";
            click(s, "submit_note");
            s.form.type(progress);
            s.form.key(GLFW_KEY_ENTER, GLFW_MOD_CONTROL);
            settle(s);
            assertTrue(s.message.contains("未联网"), s.message);
            assertFalse(s.state().toString().contains(progress));
            assertArrayEquals(mask, s.screenshot());
            click(s, "report_close");
            click(s, "help_submit");
            var thread = new StudioSubmissionThread(s);
            var entries = thread.history().entries();
            assertEquals(1, entries.size());
            assertEquals("MANUAL", entries.getFirst().kind());
            assertEquals(1, entries.getFirst().edition());
            assertTrue(thread.preview("What is left?", null).body().contains(progress));

            var other = new StudioSubmissionThread(s);
            other.note("CLICKED", "核对上次递交");
            assertThrows(IOException.class, () -> thread.recordProgress("must not append with stale history"));
            assertThrows(IOException.class, () -> other.recordProgress("must not resolve an unconfirmed click"));
            click(s, "submit_reload");
            assertFalse(visible(s, "submit_note"));
            assertTrue(visible(s, "submit_check"));
            assertEquals(2, new StudioSubmissionThread(s).history().size());
        }
    }

    @Test void syncBackfillsOnlyMissingEntriesWithoutSettlingANewerClick() throws Exception {
        try (var s = room()) {
            String id = s.paper.id();
            String form = StudioSubmissions.template(s.profile, id).replace("\n事件=\n", "\n事件=投稿\n")
                    .replace("\n版本=\n", "\n版本=1\n").replace("\n期刊=\n", "\n期刊=Test Journal\n")
                    .replace("\n稿号=", "\n稿号=J-747")
                    .replace("\n依据=", "\n依据=private-receipt-alias").replace("\n已核对=否", "\n已核对=是");
            assertTrue(StudioSubmissions.record(s.profile, id, form).startsWith("已在本机登记"));
            var thread = new StudioSubmissionThread(s);
            assertTrue(thread.history().entries().isEmpty());
            thread.note("CLICKED", "等待另一次网页核对");
            click(s, "help_submit");
            assertTrue(visible(s, "submit_check"));
            click(s, "submit_reload");
            assertTrue(s.message.contains("补录 1 条"), s.message);
            assertTrue(visible(s, "submit_check"));
            assertFalse(s.state().toString().contains("J-747"));
            var loaded = new StudioSubmissionThread(s);
            assertEquals(2, loaded.history().size());
            assertEquals("RECORDED", loaded.history().entries().getLast().kind());
            var preview = loaded.preview("核对登记", null).body();
            assertTrue(preview.contains("J-747"));
            assertFalse(preview.contains("private-receipt-alias"));
            assertTrue(loaded.uncertain());
            click(s, "submit_reload");
            assertEquals(loaded.history(), new StudioSubmissionThread(s).history());
            click(s, "report_close");
            click(s, "help_submit");
            assertTrue(visible(s, "submit_check"));
        }
    }

    @Test void verifiedReceiptImmediatelyResolvesTheUncertainClickAndRemainsAfterReopening() throws Exception {
        try (var s = room()) {
            var thread = new StudioSubmissionThread(s);
            thread.note("CLICKED", "尚无回执");
            click(s, "help_submit");
            assertTrue(visible(s, "submit_check"));
            s.editor = (title, initial, accept) -> {
                assertTrue(title.contains("登记回执"));
                accept.accept(initial.replace("\n期刊=\n", "\n期刊=Test Journal\n")
                        .replace("\n稿号=", "\n稿号=J-018")
                        .replace("\n依据=", "\n依据=ref").replace("\n已核对=否", "\n已核对=是"));
            };
            click(s, "submit_receipt");
            assertTrue(s.message.contains("已同步本版投稿回执"), s.message);
            assertFalse(visible(s, "submit_check"));
            assertTrue(s.submissionOpen());
            click(s, "report_close");
            click(s, "help_submit");
            assertFalse(visible(s, "submit_check"));
            var saved = SubmissionHistory.read(s.installation(), s.notebook.collection(), s.paper.id());
            assertEquals(List.of("CLICKED", "RECEIPT"), saved.entries().stream()
                    .map(SubmissionHistory.Entry::kind).toList());
            assertTrue(saved.entries().getLast().text().contains("J-018"));
        }
    }
}
