package com.xenoamess.cyan_potion.laevateinn.revisiondesk;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Delivery;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Event;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Registration;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger.Type;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RevisionDeskTest {
    @TempDir Path home;
    private Path profile;
    private Notebook notebook;
    private String id;

    @BeforeEach void setUp() throws IOException {
        profile = home.resolve("profile");
        notebook = new Notebook(home, profile);
        id = notebook.start(notebook.topics().add("Test paper", "How many leaves?").id(), "stable").id();
        notebook.saveDraft(id, "Old heading", "Introduction.\nOld claim.\nFinal lemma.");
        notebook.saveDraft(id, "New heading", "Introduction.\nNew claim.\nFinal lemma.");
    }

    private String form() throws IOException {
        return RevisionDesk.template(notebook, id, 2, home, profile);
    }

    private String save(String form) throws IOException {
        return RevisionDesk.save(notebook, id, 2, home, profile, form);
    }

    private String report() throws IOException {
        return RevisionDesk.report(notebook, id, 2, home, profile);
    }

    private Path letter(int generation) {
        return profile.resolve("revisiondesk/paper-" + id + "-v2/" + generation + "/Response-to-Reviewers.txt");
    }

    private String changed() throws IOException {
        return form().replace("意见=\n", "意见=Please clarify the claim.\n").replace("处理=待定", "处理=修改")
                .replace("回复=\n", "回复=Thank you for raising this point.\n")
                .replace("说明=\n", "说明=We clarified the hypothesis.\n").replace("原行=\n", "原行=2\n")
                .replace("新行=\n", "新行=2\n").replace("定位=\n", "定位=Lemma 2.\n");
    }

    @Test void savesAnEnglishLetterPrivatelyAndReportsOnlyNumbersAndMissingActions() throws Exception {
        assertTrue(report().contains("第 2–2 行"));
        assertTrue(report().contains("尚未录入意见"));
        assertFalse(Files.exists(profile.resolve("revisiondesk")));
        var result = save(changed() + """
                [E1]
                意见=Shorten the title.
                处理=待定
                回复=
                说明=
                原行=
                新行=
                定位=
                [R2.1]
                意见=Please remove the final lemma.
                处理=保留
                回复=We need this result.
                说明=It is used in the corollary.
                原行=3
                新行=3
                定位=Lemma 3.
                """);
        assertTrue(result.contains("拟修改 1 条，拟保留 1 条，待处理 1 条"), result);
        assertTrue(result.contains("[E1]  待裁定"));
        assertTrue(result.endsWith(report()));
        assertFalse(result.contains("Shorten"));
        assertFalse(result.contains(home.toString()));
        String output = Files.readString(letter(1));
        assertTrue(output.contains("Response to Reviewers"));
        assertTrue(output.contains("We clarified the hypothesis."));
        assertTrue(output.contains("[Pending]"));
        assertTrue(output.contains("Reason for retaining the text"));
        assertTrue(output.contains("Lemma 3."));
        assertFalse(output.contains("绑定"));
        assertTrue(form().contains("意见=Shorten the title."));
        assertTrue(RevisionDesk.report(notebook, id, 1, home, profile).contains("尚未录入意见"));
        assertEquals(2, notebook.store().open(id).versions().size());
        assertTrue(new SubmissionLedger(profile).timelines().isEmpty());
    }

    @Test void honorsTheRecordedSubmissionAndFreezesTheChosenComparison() throws Exception {
        var ledger = new SubmissionLedger(profile);
        var ticket = new Registration(UUID.randomUUID(), id, "Test journal", "Article");
        ledger.open(ticket, new Event(UUID.randomUUID(), Type.SUBMITTED, null, new Delivery(1, "", ""), null, null, null));
        var before = ledger.timelines();
        notebook.saveDraft(id, "New heading", "Introduction.\nNew claim.\nFinal lemma.\nConclusion.");
        var suggestion = RevisionDesk.template(notebook, id, 3, home, profile);
        assertTrue(suggestion.contains("对照版=1"));
        var override = suggestion.replace("对照版=1", "对照版=2");
        assertTrue(RevisionDesk.save(notebook, id, 3, home, profile, override).contains("对照第 2 版与第 3 版"));
        assertTrue(RevisionDesk.report(notebook, id, 3, home, profile).contains("原稿 无对应行  →  本稿 第 4–4 行"));
        assertEquals(before, ledger.timelines());
    }

    @Test void protectsPreviousSavesAndRejectsCrossEditionOrStaleEdits() throws Exception {
        String edit = changed();
        assertTrue(RevisionDesk.save(notebook, id, 1, home, profile, edit).contains("未保存"));
        assertTrue(save(edit).contains("待处理 0 条"));
        assertTrue(save(edit).contains("未保存"));
        assertTrue(save(form()).contains("待处理 0 条"));
        assertFalse(Files.exists(letter(2)));
        assertTrue(save(form().replace("Lemma 2.", "Theorem 2.")).contains("待处理 0 条"));
        assertTrue(Files.readString(letter(1)).contains("Lemma 2."));
        assertTrue(Files.readString(letter(2)).contains("Theorem 2."));
        Files.writeString(letter(2), "replaced");
        IOException error = assertThrows(IOException.class, this::report);
        assertFalse(error.getMessage().contains(profile.toString()));
        assertThrows(IOException.class, () -> save(edit));
        assertEquals("replaced", Files.readString(letter(2)));
    }

    @Test void rejectsMalformedOrPrivateFieldsEvenAtTheEndOfALongReply() throws Exception {
        String valid = changed();
        String prefix = "We checked the path. ".repeat(3_500);
        for (String invalid : new String[] {valid.replace("[R1.1]", "[R1]"),
                valid + valid.substring(valid.lastIndexOf("[R1.1]")),
                valid.replace("对照版=1", "对照版=3"), valid.replace("处理=修改", "处理=unknown"),
                valid.replace("定位=", "位置="), valid.replace("定位=", "定位=" + prefix + "C:\\private\\"),
                valid.replace("回复=", "回复=" + prefix + "Bearer example "),
                valid.replace("回复=", "回复=" + prefix + "sk-abcdefghijkl "),
                valid.replace("回复=", "回复=" + prefix + "\ud800"),
                valid.replace("原行=2", "原行=123456789012345"),
                valid.replace("回复=", "回复=中文"), valid.replace("意见=", "意见=actor@example.test ")}) {
            assertTrue(save(invalid).contains("未保存"));
        }
        assertFalse(Files.exists(profile.resolve("revisiondesk")));
    }

    @Test void reopensAllLongRepliesAndShowsEveryPendingNumberWithoutDisclosingTheirText() throws IOException {
        String reply = "We verified the path. ".repeat(15_000) + "Last private observation.";
        var edit = new StringBuilder(changed().replace("Thank you for raising this point.", reply));
        for (int i = 1; i <= 101; i++) {
            edit.append("""
                    [R1000.%d]
                    意见=Private question %d.
                    处理=待定
                    回复=
                    说明=
                    原行=
                    新行=
                    定位=
                    """.formatted(i, i));
        }
        String submitted = edit.toString();
        String result = save(submitted);
        assertTrue(result.contains("拟修改 1 条，拟保留 0 条，待处理 101 条"));
        assertTrue(result.contains("[R1000.101]  待裁定"));
        assertFalse(result.contains("Private question") || result.contains("private observation"));
        assertTrue(Files.size(letter(1)) > 300_000);
        assertTrue(Files.size(letter(1).resolveSibling("form.txt")) > 300_000);
        String letter = Files.readString(letter(1));
        assertTrue(letter.contains(reply) && letter.contains("Private question 101."));
        notebook = new Notebook(home, profile);
        assertTrue(result.endsWith(report()));
        String current = form();
        assertTrue(current.contains(reply) && current.contains("[R1000.101]\n意见=Private question 101."));
        String excerpt = RevisionDesk.excerpt(notebook, id, 2, home, profile);
        assertTrue(excerpt.contains("待处理 101 条"));
        assertFalse(excerpt.contains("[R1000") || excerpt.contains("Private question") || excerpt.contains("private observation"));
        assertTrue(save(submitted).startsWith("未保存"));
        assertTrue(save(current.replace("[R1000.101]", "[R1000.1]")).contains("重复"));
        assertTrue(save(current.replace("Private question 101.", "address@example.test")).startsWith("未保存"));
        assertTrue(save(current.replace("新行=2", "新行=10000000")).startsWith("未保存"));
        assertEquals(current, form());
        assertFalse(Files.exists(letter(2)));
        Files.writeString(letter(1), letter.replace("Private question 101.", "External change."));
        assertThrows(IOException.class, this::report);
        assertThrows(IOException.class, () -> save(current));
        assertFalse(Files.exists(letter(2)));
    }

    @Test void checksEachLineAgainstItsOwnEditionEvenWhileTheReplyIsPending() throws Exception {
        notebook.saveDraft(id, "New heading", "Preface.\nIntroduction.\nNew claim.\nFinal lemma.");
        String edit = RevisionDesk.template(notebook, id, 3, home, profile)
                .replace("对照版=2", "对照版=1").replace("原行=\n", "原行=4\n").replace("新行=\n", "新行=4\n");
        String error = RevisionDesk.save(notebook, id, 3, home, profile, edit);
        assertTrue(error.startsWith("未保存。"), error);
        assertTrue(error.contains("原行按第 1 版正文（3 行）"), error);
        assertTrue(error.contains("新行按第 3 版正文（4 行）"), error);
        String valid = edit.replace("原行=4", "原行=3");
        assertTrue(RevisionDesk.save(notebook, id, 3, home, profile, valid.replace("新行=4", "新行=5"))
                .startsWith("未保存。"));
        assertTrue(RevisionDesk.save(notebook, id, 3, home, profile, valid).contains("待处理 1 条"));
        assertTrue(save(changed()).contains("历史版本仅供查阅"));
    }

    @Test void identifiesMixedFormsAndDuplicateLabelsWithoutExposingOrOverwritingTheLetter() throws Exception {
        assertTrue(save(changed()).contains("拟修改 1 条"));
        String original = form();
        String old = RevisionDesk.template(notebook, id, 1, home, profile);
        assertTrue(save(original + old).contains("请勿混用不同版本"));
        assertTrue(save(original + old.substring(old.indexOf("对照版="))).contains("请勿混用不同版本"));
        String duplicate = original.substring(original.lastIndexOf("[R1.1]"));
        String error = save(original + duplicate);
        assertTrue(error.contains("意见编号 [R1.1] 重复"), error);
        assertFalse(error.contains("Please clarify"));
        assertEquals(original, form());
        assertFalse(Files.exists(letter(2)));
        assertTrue(save(original + duplicate.replace("[R1.1]", "[R1.2]")).contains("拟修改 2 条"));
    }

    @Test void detectsUnchangedAndInvalidPointersAndMissingLocations() throws Exception {
        assertTrue(save(changed().replace("原行=2", "原行=3").replace("新行=2", "新行=3"))
                .contains("未能从所指行确认修改"));
        assertTrue(save(form().replace("原行=3", "原行=900")).contains("核对原行与新行"));
        assertTrue(save(form().replace("原行=3", "原行=2").replace("新行=3", "新行=2")
                .replace("处理=修改", "处理=保留")).contains("复核保留理由"));
        assertTrue(save(form().replace("处理=保留", "处理=修改").replace("定位=Lemma 2.", "定位="))
                .contains("缺终稿定位"));
        assertTrue(save(form().replace("对照版=1", "对照版=2").replace("原行=2", "原行=1"))
                .contains("未能从所指行确认修改"));
    }

    @Test void refusesUnrecognizedOrAlteredSourcesAndNeverFallsBackToAnotherEdition() throws Exception {
        String imported = notebook.importPdf(Files.write(home.resolve("test.pdf"), PaperPdf.draft("Test", "PDF"))).id();
        assertTrue(RevisionDesk.report(notebook, imported, 1, home, profile).contains("只读"));
        assertTrue(RevisionDesk.report(notebook, id, 3, home, profile).contains("请先选择"));
        assertTrue(RevisionDesk.report(notebook, "../", 1, home, profile).contains("请先选择"));
        assertTrue(save(changed()).contains("标题有改动"));
        Files.writeString(notebook.store().open(id).versions().getFirst().source(), "replacement");
        assertThrows(IOException.class, this::report);
    }

    @Test void unrelatedUnchangedLinesAndCopiedPlaceholdersStayPendingAcrossRestarts() throws Exception {
        // Only line two changed. Pairing different lines does not mean either one was edited.
        String valid = changed();
        String first = valid.replace("原行=2", "原行=1").replace("新行=2", "新行=3");
        String another = valid.substring(valid.lastIndexOf("[R1.1]"))
                .replace("[R1.1]", "[R1.2]").replace("Thank you for raising this point.", "[Pending]");
        String result = save(first + another);
        assertTrue(result.contains("拟修改 0 条，拟保留 0 条，待处理 2 条"), result);
        assertTrue(result.contains("[R1.1]  未能从所指行确认修改"), result);
        assertTrue(result.contains("[R1.2]  缺回复"), result);
        String originalDraft = Files.readString(letter(1));
        assertTrue(originalDraft.contains("[Pending]"));
        notebook = new Notebook(home, profile);
        assertTrue(result.endsWith(report()));
        String corrected = form().replace("原行=1", "原行=2").replace("新行=3", "新行=2")
                .replace("[Pending]", "We added the missing condition.");
        assertTrue(save(corrected).contains("拟修改 2 条，拟保留 0 条，待处理 0 条"));
        assertEquals(originalDraft, Files.readString(letter(1)));
    }

    @Test void discussionExcerptContainsEditionCountsAndGapsWithoutPrivateReviewerText() throws IOException {
        assertEquals("", RevisionDesk.excerpt(notebook, id, 2, home, profile));
        assertFalse(Files.exists(profile.resolve("revisiondesk")));
        assertTrue(save(form()).contains("缺意见"));
        assertEquals("", RevisionDesk.excerpt(notebook, id, 2, home, profile));
        String entry = changed().replace("Please clarify the claim.", "Do not repeat this private reviewer text.");
        String incomplete = entry.substring(entry.lastIndexOf("[R1.1]"))
                .replace("Thank you for raising this point.", "").replace("Lemma 2.", "Private mark.");
        String result = save(entry + incomplete.replace("[R1.1]", "[R1.2]") + incomplete.replace("[R1.1]", "[E7]"));
        assertTrue(result.contains("待处理 2 条"), result);
        byte[] prior = Files.readAllBytes(letter(2));
        String excerpt = RevisionDesk.excerpt(new Notebook(home, profile), id, 2, home, profile);
        assertTrue(excerpt.contains("对照第 1 版与第 2 版"));
        assertTrue(excerpt.contains("拟修改 1 条，拟保留 0 条，待处理 2 条"));
        assertTrue(excerpt.contains("缺回复  ·  2 条"));
        assertTrue(excerpt.length() < 2000);
        for (String literal : new String[]{id, home.toString(), "Old heading", "New claim.", "[R1", "[E7]",
                "private reviewer", "Thank you", "hypothesis", "Private mark", "Lemma 2."})
            assertFalse(excerpt.contains(literal));
        assertArrayEquals(prior, Files.readAllBytes(letter(2)));
        assertEquals("", RevisionDesk.excerpt(notebook, id, 1, home, profile));
        assertEquals("", RevisionDesk.excerpt(notebook, "missing", 2, home, profile));
        Files.writeString(letter(2), "External replacement");
        assertThrows(IOException.class, () -> RevisionDesk.excerpt(notebook, id, 2, home, profile));
    }

    @Test void comparesDifferentDecisionsOnTheSameLineWithoutApprovingOrSharingReviewerIds() throws IOException {
        String entry = changed();
        String other = entry.substring(entry.lastIndexOf("[R1.1]")).replace("[R1.1]", "[R2.7]");
        String result = save(entry + other.replace("处理=修改", "处理=保留")
                + other.replace("[R2.7]", "[E2]").replace("处理=修改", "处理=待定"));
        assertTrue(result.contains("原稿第 2 行有不同处理"));
        assertTrue(result.contains("[R1.1]修改  [R2.7]保留"));
        assertTrue(result.contains("待裁定 1 条，待核验或补充 1 条"));
        assertTrue(result.endsWith(report()));
        String excerpt = RevisionDesk.excerpt(notebook, id, 2, home, profile);
        assertFalse(excerpt.contains("[R2.7]"));
        assertFalse(excerpt.contains("[E2]"));
        assertTrue(save(form().replace("处理=保留", "处理=修改")).contains("拟修改 2 条"));
        assertFalse(report().contains("有不同处理"));
    }

    @Test void followsCurrentRevisionDeadlineAndExtensionsWithoutLeakingJournalOrRewritingSavedReply()
            throws IOException {
        var ledger = new SubmissionLedger(profile);
        var ticket = new Registration(UUID.randomUUID(), id, "Private venue", "Article");
        ledger.open(ticket, new Event(UUID.randomUUID(), Type.SUBMITTED, null,
                new Delivery(1, "private-delivery-id", ""), null, null, null));
        ledger.record(ticket.id(), Event.decision(UUID.randomUUID(), Type.MAJOR_REVISION, null, null));
        String reply = save(changed().replace("对照版=1", "对照版=2"));
        assertTrue(reply.contains("第 1 轮大修"));
        assertTrue(reply.contains("对照版与本轮投出版不同"));
        assertEquals("", RevisionDesk.excerpt(notebook, id, 2, home, profile));
        assertTrue(reply.contains("尚未登记返修截止时间"));
        byte[] saved = Files.readAllBytes(letter(1));
        var deadline = ZonedDateTime.parse("2030-06-25T07:00+09:00[Asia/Tokyo]");
        for (var due : new ZonedDateTime[]{deadline, deadline.plusDays(10)}) {
            ledger.record(ticket.id(), new Event(UUID.randomUUID(), Type.EXTENSION, null, null, due, null, null));
            String local = report();
            assertTrue(local.contains("登记截止  " + due));
            assertTrue(local.contains("本地截止  " + due.withZoneSameInstant(ZoneId.systemDefault())));
            assertFalse(local.contains("Private venue"));
            assertFalse(local.contains("private-delivery-id"));
        }
        assertFalse(report().contains(deadline.toString()));
        assertFalse(RevisionDesk.report(notebook, id, 1, home, profile).contains("登记截止"));
        assertFalse(RevisionDesk.excerpt(notebook, id, 2, home, profile).contains("2030"));
        ledger.record(ticket.id(), new Event(UUID.randomUUID(), Type.RESUBMITTED, null,
                new Delivery(2, "", ""), null, null, null));
        assertFalse(report().contains("登记截止"));
        ledger.record(ticket.id(), Event.decision(UUID.randomUUID(), Type.MINOR_REVISION, null, null));
        assertTrue(report().contains("第 2 轮小修"));
        assertFalse(report().contains("对照版与本轮投出版不同"));
        assertArrayEquals(saved, Files.readAllBytes(letter(1)));
    }

    @Test void sameEditionAndReviewerNumberDoNotCarryRepliesIntoAnotherRevisionRound() throws IOException {
        var ledger = new SubmissionLedger(profile);
        var ticket = new Registration(UUID.randomUUID(), id, "Private venue", "Article");
        var delivery = new Delivery(1, "", "");
        ledger.open(ticket, new Event(UUID.randomUUID(), Type.SUBMITTED, null, delivery, null, null, null));
        ledger.record(ticket.id(), Event.decision(UUID.randomUUID(), Type.MAJOR_REVISION, null, null));
        assertTrue(save(changed()).contains("待处理 0 条"));
        byte[] first = Files.readAllBytes(letter(1));
        String prior = form();
        // A deadline extension is not a new set of reviewer comments.
        ledger.record(ticket.id(), new Event(UUID.randomUUID(), Type.EXTENSION, null, null,
                ZonedDateTime.parse("2030-06-25T07:00Z"), null, null));
        assertEquals(prior, form());
        assertTrue(RevisionDesk.excerpt(notebook, id, 2, home, profile).contains("拟修改 1 条"));

        ledger.record(ticket.id(), new Event(UUID.randomUUID(), Type.RESUBMITTED, null, delivery, null, null, null));
        ledger.record(ticket.id(), Event.decision(UUID.randomUUID(), Type.MINOR_REVISION, null, null));
        notebook = new Notebook(home, profile);
        assertTrue(report().contains("第 2 轮小修"));
        assertFalse(report().contains("待处理 0 条"));
        assertEquals("", RevisionDesk.excerpt(notebook, id, 2, home, profile));
        assertTrue(save(prior).contains("未保存"));
        assertFalse(form().contains("Please clarify the claim."));
        assertTrue(form().contains("[R1.1]"));
        assertTrue(save(form().replace("意见=\n", "意见=New question.\n")).contains("[R1.1]  待裁定"));
        assertArrayEquals(first, Files.readAllBytes(letter(1)));
        assertTrue(Files.readString(letter(2)).contains("New question."));
        assertFalse(Files.readString(letter(2)).contains("Please clarify the claim."));
        assertTrue(RevisionDesk.excerpt(notebook, id, 2, home, profile).contains("待处理 1 条"));
    }

    @Test void awaitingAnotherJournalDoesNotRebindARejectedJournalsReview() throws IOException {
        var ledger = new SubmissionLedger(profile);
        var first = new Registration(UUID.randomUUID(), id, "First journal", "Article");
        ledger.open(first, new Event(UUID.randomUUID(), Type.SUBMITTED, null,
                new Delivery(2, "", ""), null, null, null));
        ledger.record(first.id(), Event.decision(UUID.randomUUID(), Type.MINOR_REVISION, null, null));
        notebook.saveDraft(id, "New heading", "Introduction.\nRevised claim.\nFinal lemma.");
        String initial = RevisionDesk.template(notebook, id, 3, home, profile)
                .replace("意见=\n", "意见=First confidential question.\n");
        assertTrue(RevisionDesk.save(notebook, id, 3, home, profile, initial).contains("待处理 1 条"));
        Path directory = profile.resolve("revisiondesk/paper-" + id + "-v3");
        Path archive = directory.resolve("1/form.txt");
        byte[] original = Files.readAllBytes(archive);
        String previous = RevisionDesk.template(notebook, id, 3, home, profile);

        ledger.record(first.id(), Event.decision(UUID.randomUUID(), Type.REJECTED, null, null));
        String closed = RevisionDesk.template(notebook, id, 3, home, profile);
        var next = new Registration(UUID.randomUUID(), id, "Second journal", "Article");
        ledger.open(next, new Event(UUID.randomUUID(), Type.SUBMITTED, null,
                new Delivery(3, "", ""), null, null, null));
        notebook = new Notebook(home, profile);
        assertFalse(RevisionDesk.report(notebook, id, 3, home, profile).contains("待处理 1 条"));
        assertEquals("", RevisionDesk.excerpt(notebook, id, 3, home, profile));
        assertTrue(RevisionDesk.save(notebook, id, 3, home, profile, previous).startsWith("未保存"));
        assertTrue(RevisionDesk.save(notebook, id, 3, home, profile, closed).startsWith("未保存"));
        String fresh = RevisionDesk.template(notebook, id, 3, home, profile);
        assertTrue(fresh.contains("对照版=3"));
        assertFalse(fresh.contains("First confidential question."));
        assertTrue(RevisionDesk.save(notebook, id, 3, home, profile, fresh).contains("已存入"));
        assertEquals("", RevisionDesk.excerpt(notebook, id, 3, home, profile));
        assertFalse(Files.readString(directory.resolve("2/Response-to-Reviewers.txt")).contains("First confidential"));
        assertArrayEquals(original, Files.readAllBytes(archive));
    }

    @Test void awaitingReviewAndOfflineEditsAreBoundToSeparateSubmissions() throws IOException {
        assertTrue(save(changed()).contains("拟修改 1 条"));
        String offline = form();
        var ledger = new SubmissionLedger(profile);
        var delivery = new Delivery(1, "", "");
        var first = new Registration(UUID.randomUUID(), id, "Same journal", "Article");
        ledger.open(first, new Event(UUID.randomUUID(), Type.SUBMITTED, null, delivery, null, null, null));
        assertTrue(save(offline).startsWith("未保存"));
        assertEquals("", RevisionDesk.excerpt(notebook, id, 2, home, profile));
        assertTrue(save(form().replace("意见=\n", "意见=First submission.\n")).contains("待处理 1 条"));
        String pending = form();
        ledger.record(first.id(), Event.decision(UUID.randomUUID(), Type.PEER_REVIEW, null, null));
        assertEquals(pending, form());
        ledger.record(first.id(), Event.decision(UUID.randomUUID(), Type.REJECTED, null, null));
        var second = new Registration(UUID.randomUUID(), id, "Same journal", "Article");
        ledger.open(second, new Event(UUID.randomUUID(), Type.SUBMITTED, null, delivery, null, null, null));
        assertTrue(save(pending).startsWith("未保存"));
        assertFalse(form().contains("First submission."));
        assertEquals("", RevisionDesk.excerpt(notebook, id, 2, home, profile));
        assertFalse(Files.exists(letter(3)));
    }

    @Test void lineDiffDoesNotConfirmAttachmentsApprovalsOrAiDeclarations() throws IOException {
        String reply = "We have attached supporting data. All authors approved. No AI was used.";
        String note = changed().replace("Thank you for raising this point.", reply);
        String result = save(note);
        assertTrue(result.contains("拟修改 0 条，拟保留 0 条，待处理 1 条"), result);
        assertTrue(result.contains("[R1.1]  需作者确认附件、作者批准、AI 使用声明"));
        assertFalse(result.contains(reply));
        byte[] original = Files.readAllBytes(letter(1));
        assertTrue(Files.readString(letter(1)).contains(reply));
        notebook = new Notebook(home, profile);
        assertTrue(result.endsWith(report()));
        String excerpt = RevisionDesk.excerpt(notebook, id, 2, home, profile);
        assertTrue(excerpt.contains("声明需作者确认  ·  1 条"));
        assertFalse(excerpt.contains("[R1.1]"));
        assertFalse(excerpt.contains("supporting data"));
        assertFalse(excerpt.contains("AI"));
        assertArrayEquals(original, Files.readAllBytes(letter(1)));
        assertFalse(Files.exists(letter(2)));
    }

    @Test void flagsAuthorStatementsWithoutTreatingTheReviewersQuestionOrGraphEdgesAsDeclarations()
            throws IOException {
        String clean = changed().replace("Please clarify the claim.", "Have all authors approved the AI disclosure?")
                .replace("Thank you for raising this point.", "A leaf is attached to each vertex.");
        assertTrue(save(clean).contains("待处理 0 条"));
        String updated = form().replace("We clarified the hypothesis.",
                "The files are enclosed. The revision was approved by all co-authors. We used ChatGPT.");
        assertTrue(save(updated).contains("需作者确认附件、作者批准、AI 使用声明"));
        assertTrue(save(form().replace("定位=Lemma 2.", "定位=")).contains("缺终稿定位，需作者确认"));
        assertTrue(report().contains("待处理 1 条"));
    }

    @Test void acceptsOnlyPlausibleNewOrDeletedLines() throws Exception {
        assertTrue(save(changed().replace("原行=2", "原行=-")).contains("拟修改 1 条"));
        assertTrue(save(form().replace("新行=2", "新行=1")).contains("未能从所指行确认修改"));
        assertTrue(save(form().replace("原行=-", "原行=2").replace("新行=1", "新行=-")).contains("拟修改 1 条"));
        assertTrue(save(form().replace("原行=2", "原行=-")).contains("请核对原行与新行"));
    }
}
