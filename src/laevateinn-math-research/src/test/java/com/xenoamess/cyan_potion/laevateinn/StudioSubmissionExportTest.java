package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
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
            assertTimeoutPreemptively(Duration.ofSeconds(30), () -> {
                while (!s.progress.isEmpty()) {
                    Thread.sleep(10);
                    s.tick();
                }
            });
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
            StudioDecisions.handle(s, profile, "record_submission", dialog);
            dialog.submit(s, initial(dialog.text, "投稿").replace("附件文件=", "附件文件=" + review));
            dialog.submit(s, dialog.text);
            assertEquals(ResearchSession.Screen.REPORT, s.screen, s.message);
            assertTrue(s.report.contains("已存附件摘要"));
            assertFalse(s.report.contains("review.zip"));
            assertEquals(digest(Files.readAllBytes(review)), ledger.timelines().getFirst().delivery().attachmentSha256());
            assertFalse(Files.readString(profile.resolve("submissions/ledger.json")).contains("review.zip"));
        }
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
