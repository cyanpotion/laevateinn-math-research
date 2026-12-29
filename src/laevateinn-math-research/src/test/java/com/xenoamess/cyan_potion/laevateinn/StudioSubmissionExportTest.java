package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.letters.LetterDesk;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionPackage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.ZipFile;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class StudioSubmissionExportTest {
    @TempDir Path home;
    private static final String LETTER = "Dear Editors, please consider our paper.\nSigned, A. Author";
    private static final class Dialog implements StudioDecisions.Dialog {
        String title;
        String text;
        ResearchSession.Edit action;

        public void edit(String title, String initial, ResearchSession.Edit action) {
            this.title = title;
            this.text = initial;
            this.action = action;
        }

        void submit(ResearchSession s, String value) throws Exception {
            action.accept(value);
            awaitForm(s);
        }
    }

    private static String digest(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static String initial(String form, String action) {
        return form.replace("\n事件=", "\n事件=" + action).replace("\n期刊=", "\n期刊=Test Review")
                .replace("\n版本=", "\n版本=1");
    }

    @Test void nativeDialogsSplitAnEarlierEditionAndOnlyRegisterActualAttachmentsAfterApproval() throws Exception {
        Path profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var card = book.topics().add("Tree paths", "Which leaves share a neighbour?");
        var id = book.start(card.id(), "stable").id();
        book.saveDraft(id, card.title(), "Two leaves of a star share the centre.");
        book.saveDraft(id, card.title(), "This is a different version.");
        var target = home.resolve("drafts");
        var ledger = new SubmissionLedger(profile);
        try (var s = new ResearchSession(home, profile, false)) {
            for (String action : new String[]{"library", "book_0", "research_record"})
                assertTrue(s.execute("press", JSON.createObjectNode().put("id", action)).path("ok").asBoolean());
            var dialog = new Dialog();
            StudioDecisions.handle(s, profile, "record_submission", dialog);
            String start = initial(dialog.text, "准备投稿包");
            dialog.submit(s, start);
            assertTrue(dialog.text.contains("新目录="), s.message);
            var form = dialog.text.replace("新目录=", "新目录=" + target)
                    .replace("主稿去向=编辑专用", "主稿去向=匿名审稿")
                    .replace("匿名已核对=否", "匿名已核对=是")
                    .replace("[投稿附信]", "[投稿附信]\n" + LETTER)
                    .replace("[英文亮点]", "[英文亮点]\nA path bound.")
                    .replace("[作者声明]", "[作者声明]\nNo conflicts.");
            var submit = dialog.action;
            dialog.submit(s, form.replace("A path bound.", ""));
            assertTrue(s.message.contains("请补齐必交的英文亮点"), s.message);
            assertTrue(dialog.text.contains(LETTER) && dialog.title.contains("补齐"));
            assertFalse(Files.exists(target));
            dialog.submit(s, form.replace("匿名已核对=是", "匿名已核对=否"));
            assertTrue(s.message.contains("请逐件核对匿名性"), s.message);
            dialog.submit(s, form);
            assertTrue(dialog.text.contains("review.zip") && dialog.text.contains(LETTER), s.message);
            assertFalse(Files.exists(target));
            dialog.submit(s, dialog.text + " ");
            assertFalse(Files.exists(target));
            dialog.action = submit;
            dialog.submit(s, form);
            String confirmation = dialog.text;
            dialog.submit(s, dialog.text);
            assertTrue(Files.isDirectory(target), s.message);
            assertTrue(ledger.timelines().isEmpty());
            Path editor = target.resolve("editor.zip"), review = target.resolve("review.zip");
            String guide = Files.readString(target.resolve("author-checklist.txt"));
            assertTrue(guide.contains("未核定交付") && guide.contains("第 1 版") && !guide.contains(LETTER));
            try (var zip = new ZipFile(editor.toFile())) {
                assertEquals(List.of("cover-letter.txt", "highlights.txt", "declarations.txt"),
                        zip.stream().map(e -> e.getName()).toList());
                assertEquals(LETTER, new String(zip.getInputStream(zip.getEntry("cover-letter.txt")).readAllBytes(), UTF_8));
            }
            try (var zip = new ZipFile(review.toFile())) {
                assertEquals(List.of("main.tex", "main.pdf"), zip.stream().map(e -> e.getName()).toList());
                assertEquals(book.store().readVersion(id, 1),
                        new String(zip.getInputStream(zip.getEntry("main.tex")).readAllBytes(), UTF_8));
                assertArrayEquals(book.store().readPdf(id, 1, 1024 * 1024),
                        zip.getInputStream(zip.getEntry("main.pdf")).readAllBytes());
            }

            StudioDecisions.handle(s, profile, "record_submission", dialog);
            var event = initial(dialog.text, "投稿").replace("附件文件=", "附件文件=" + editor + "|" + review);
            dialog.submit(s, event);
            var zipDigest = digest(Files.readAllBytes(editor));
            assertTrue(confirmation.contains(zipDigest) && confirmation.contains(digest(Files.readAllBytes(review))));
            assertTrue(guide.contains(zipDigest));
            assertTrue(dialog.text.contains(zipDigest), s.message);
            assertTrue(ledger.timelines().isEmpty());
            Files.writeString(editor, "Changed after preview");
            dialog.submit(s, dialog.text);
            assertTrue(ledger.timelines().isEmpty());
            assertTrue(s.message.contains("附件已变化"), s.message);
            assertNull(SubmissionHistory.read(home, book.collection(), id).head());
            StudioDecisions.handle(s, profile, "record_submission", dialog);
            dialog.submit(s, initial(dialog.text, "投稿").replace("附件文件=", "附件文件=" + review));
            dialog.submit(s, dialog.text);
            assertEquals(ResearchSession.Screen.REPORT, s.screen, s.message);
            assertTrue(s.report.contains("已存附件摘要"));
            assertFalse(s.report.contains("review.zip"));
            assertEquals(digest(Files.readAllBytes(review)), ledger.timelines().getFirst().delivery().attachmentSha256());
            assertFalse(Files.readString(profile.resolve("submissions/ledger.json")).contains("review.zip"));
            var history = SubmissionHistory.read(home, book.collection(), id);
            assertEquals(1, history.size());
            var receipt = history.entries().getFirst();
            assertEquals("RECORDED", receipt.kind());
            assertEquals(1, receipt.edition());
            assertTrue(receipt.text().contains("附件摘要=" + digest(Files.readAllBytes(review))));
            assertFalse(receipt.text().contains("review.zip"));
            assertFalse(receipt.text().contains(home.toString()));
        }
    }

    @Test void standalonePreparationUsesLatestDraftAndNeverRegistersAnEvent() throws Exception {
        Path profile = home.resolve("profile"), target = home.resolve("package");
        var book = new Notebook(home, profile);
        String id = book.start(book.topics().add("Two paths", "Which is shorter?").id(), "stable").id();
        book.saveDraft(id, "First path", "Three edges.");
        book.saveDraft(id, "Second path", "Two edges.");
        String letter = LetterDesk.template(book, id, 2, home, profile).lines().findFirst().orElseThrow();
        LetterDesk.save(book, id, 2, home, profile, letter + "\n" + LETTER);
        var ledger = new SubmissionLedger(profile);
        try (var s = new ResearchSession(home, profile, true)) {
            var dialog = new Dialog();
            s.editor = (title, text, callback) -> dialog.edit(title, text, callback::accept);
            for (String action : List.of("library", "book_0", "research_record"))
                assertTrue(s.execute("press", JSON.createObjectNode().put("id", action)).path("ok").asBoolean());
            var control = s.state().path("controls").valueStream()
                    .filter(c -> "prepare_submission".equals(c.path("id").asText())).findFirst().orElseThrow();
            assertTrue(control.path("nativeOnly").asBoolean());
            var point = JSON.createObjectNode().put("x", control.path("x").asInt()).put("y", control.path("y").asInt());
            assertThrows(IllegalArgumentException.class, () -> s.execute("ui_click", point));
            assertNull(dialog.text);
            assertTrue(s.input("ui_click", point).path("ok").asBoolean());
            awaitForm(s);
            assertNotNull(dialog.text, s.message);
            assertTrue(dialog.text.contains("第 2 版") && dialog.text.contains(LETTER), dialog.text);
            assertFalse(dialog.text.contains("事件="));
            assertFalse(s.state().toString().contains("A. Author"));
            String filled = dialog.text.replace("新目录=", "新目录=" + target)
                    .replace("必交=投稿附信、英文亮点、作者声明", "必交=投稿附信");
            dialog.submit(s, filled);
            assertTrue(dialog.title.contains("请填写目标期刊") && dialog.text.equals(filled), s.message);
            filled = filled.replace("\n期刊=\n", "\n期刊=Path Studies\n");
            dialog.submit(s, "事件=投稿\n" + filled);
            assertFalse(Files.exists(target));
            assertTrue(ledger.timelines().isEmpty());
            dialog.submit(s, filled);
            assertTrue(dialog.text.contains("editor.zip") && dialog.text.contains("Path Studies"), s.message);
            assertFalse(Files.exists(target));
            dialog.submit(s, null);
            assertFalse(Files.exists(target));
            assertTrue(s.input("ui_click", point).path("ok").asBoolean());
            awaitForm(s);
            dialog.submit(s, filled);
            dialog.submit(s, dialog.text);
            assertTrue(Files.isDirectory(target), s.message);
            try (var zip = new ZipFile(target.resolve("editor.zip").toFile())) {
                assertEquals(LETTER, new String(zip.getInputStream(zip.getEntry("cover-letter.txt")).readAllBytes(), UTF_8));
                assertEquals(book.store().readVersion(id, 2),
                        new String(zip.getInputStream(zip.getEntry("main.tex")).readAllBytes(), UTF_8));
            }
            assertTrue(ledger.timelines().isEmpty());
        }
    }

    @Test void savedLetterCannotPopulateOtherSectionsOrSmuggleAnInternalHeader() {
        for (String marker : List.of("[投稿附信]", "  [英文亮点] ", "[作者声明]", "# Internal")) {
            String form = SubmissionPackage.template(false, true, LETTER + "\n" + marker + "\nno conflicts");
            assertFalse(form.contains(LETTER) || form.contains("no conflicts"));
            assertEquals(List.of("[投稿附信]", "[英文亮点]", "[作者声明]"),
                    form.lines().filter(l -> l.startsWith("[")).toList());
        }
    }

    @Test void preparationPrefillsOnlyTheSelectedEditionAndRejectsAChangedLedger() throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var id = book.start(book.topics().add("Trees", "A question").id(), "stable").id();
        book.saveDraft(id, "First", "First draft.");
        String header = LetterDesk.template(book, id, 1, home, profile).lines().findFirst().orElseThrow();
        LetterDesk.save(book, id, 1, home, profile, header + "\n" + LETTER);
        book.saveDraft(id, "Second", "Second draft.");
        try (var s = new ResearchSession(home, profile, false)) {
            for (String action : List.of("library", "book_0", "research_record"))
                assertTrue(s.execute("press", JSON.createObjectNode().put("id", action)).path("ok").asBoolean());
            var dialog = new Dialog();
            StudioDecisions.handle(s, profile, "prepare_submission", dialog);
            awaitForm(s);
            assertFalse(dialog.text.contains(LETTER));
            assertTrue(StudioSubmissions.record(profile, id, initial(StudioSubmissions.template(profile, id), "计划"))
                    .startsWith("已在本机登记"));
            dialog.submit(s, dialog.text);
            assertTrue(s.message.contains("投稿历史"), s.message);
            StudioDecisions.handle(s, profile, "prepare_submission", dialog);
            awaitForm(s);
            assertTrue(dialog.text.contains("期刊=Test Review\n稿型=Article"));
        }
    }

    private static void awaitForm(ResearchSession session) {
        assertTimeoutPreemptively(Duration.ofSeconds(30), () -> {
            while (!session.progress.isEmpty()) {
                Thread.sleep(10);
                session.tick();
            }
        });
    }

    @Test void attachmentReceiptsAreOrderIndependentAndBoundToExactBytes() throws Exception {
        Path a = Files.writeString(home.resolve("a.pdf"), "Example A");
        Path b = Files.writeString(home.resolve("b.zip"), "Example B");
        Path profile = Files.createDirectory(home.resolve("profile")), library = home.resolve("books");
        var receipt = SubmissionPackage.attachments(a + "|" + b, profile, library);
        assertEquals(receipt.digest(), SubmissionPackage.attachments(b + "|" + a, profile, library).digest());
        assertEquals(digest(Files.readAllBytes(a)), SubmissionPackage.attachments(a.toString(), profile, library).digest());
        Files.writeString(b, "Example C");
        assertNotEquals(receipt.digest(), SubmissionPackage.attachments(a + "|" + b, profile, library).digest());
        for (String invalid : List.of(a + "|" + a, "a.pdf", profile.resolve("file.zip").toString(),
                library.resolve("file.pdf").toString(), home.resolve("token.json").toString(), "//example/file.pdf"))
            assertThrows(IOException.class, () -> SubmissionPackage.attachments(invalid, profile, library));
    }

    @Test void correctionsRetainEarlierDigestsAndDoNotReplaceTheNextRound() throws Exception {
        String a = "A".repeat(64), b = "b".repeat(64), c = "c".repeat(64);
        String form = initial(StudioSubmissions.template(home, "book"), "投稿");
        for (String invalid : List.of("x".repeat(64), "private-id", "1234", "a".repeat(63))) {
            var message = StudioSubmissions.record(home, "book", form.replace("附件摘要=", "附件摘要=" + invalid));
            assertTrue(message.contains("未登记") && !message.contains(invalid));
        }
        String opening = form.replace("附件摘要=", "附件摘要=" + a);
        assertTrue(StudioSubmissions.record(home, "book", opening.replace("事件=投稿", "事件=计划")).startsWith("未登记"));
        assertTrue(StudioSubmissions.record(home, "book", opening).startsWith("已在本机登记"));
        assertTrue(StudioSubmissions.record(home, "book", StudioSubmissions.template(home, "book")
                .replace("事件=", "事件=大修")).startsWith("已在本机登记"));
        assertTrue(StudioSubmissions.record(home, "book", StudioSubmissions.template(home, "book")
                .replace("事件=", "事件=修回").replace("版本=", "版本=2")
                .replace("附件摘要=", "附件摘要=" + b)).startsWith("已在本机登记"));
        assertTrue(StudioSubmissions.record(home, "book", StudioSubmissions.template(home, "book")
                .replace("事件=", "事件=投稿").replace("版本=", "版本=1").replace("原因=", "原因=补证")
                .replace("更正序号=", "更正序号=1.1").replace("附件摘要=", "附件摘要=" + c)).startsWith("已在本机登记"));
        var restored = new SubmissionLedger(home).timelines().getFirst();
        assertEquals(a.toLowerCase(), restored.history().getFirst().event().delivery().attachmentSha256());
        assertEquals(c, restored.events().getFirst().delivery().attachmentSha256());
        assertEquals(b, restored.delivery().attachmentSha256());
        assertFalse(StudioSubmissions.report(home, "book").contains(b));
    }
}
