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

    @Test void rejectsMalformedPrivateOrOversizedFieldsWithoutPersistingThem() throws Exception {
        String valid = changed();
        for (String invalid : new String[] {valid.replace("[R1.1]", "[R1]"),
                valid + valid.substring(valid.lastIndexOf("[R1.1]")),
                valid.replace("对照版=1", "对照版=3"), valid.replace("处理=修改", "处理=unknown"),
                valid.replace("定位=", "位置="), valid.replace("定位=", "定位=" + "x".repeat(4100)),
                valid.replace("回复=", "回复=中文"), valid.replace("意见=", "意见=actor@example.test ")}) {
            assertTrue(save(invalid).contains("未保存"));
        }
        assertFalse(Files.exists(profile.resolve("revisiondesk")));
    }

    @Test void detectsUnchangedAndInvalidPointersAndMissingLocations() throws Exception {
        assertTrue(save(changed().replace("原行=2", "原行=3").replace("新行=2", "新行=3"))
                .contains("未能从所指行确认修改"));
        assertTrue(save(form().replace("原行=3", "原行=900")).contains("核对原行与新行"));
        assertTrue(save(form().replace("原行=900", "原行=2").replace("新行=3", "新行=2")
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

    @Test void acceptsOnlyPlausibleNewOrDeletedLines() throws Exception {
        assertTrue(save(changed().replace("原行=2", "原行=-")).contains("拟修改 1 条"));
        assertTrue(save(form().replace("新行=2", "新行=1")).contains("未能从所指行确认修改"));
        assertTrue(save(form().replace("原行=-", "原行=2").replace("新行=1", "新行=-")).contains("拟修改 1 条"));
        assertTrue(save(form().replace("原行=2", "原行=-")).contains("请核对原行与新行"));
    }
}
