package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory.Entry;
import com.xenoamess.cyan_potion.laevateinn.submission.PortalForm.Field;
import com.xenoamess.cyan_potion.laevateinn.submission.PortalForm.Page;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StudioSubmissionConversationRecoveryTest {
    private static final Page REVIEW = new Page("https://journal.test", "Final review", "stamp",
            List.of(new Field("f1", "upload", "Manuscript", List.of()),
                    new Field("f2", "click", "Submit manuscript", List.of())));
    private static final String SUBMIT = """
            {"reply":"请核对递交按钮。","action":{"field":"f2","value":""}}""";

    enum Change { MANUSCRIPT, JOURNAL }

    private static void plan(Path profile, String paper, String journal) throws IOException {
        String form = StudioSubmissions.template(profile, paper).replace("\n事件=", "\n事件=计划")
                .replace("\n期刊=", "\n期刊=" + journal).replace("\n版本=", "\n版本=1");
        assertTrue(StudioSubmissions.record(profile, paper, form).startsWith("已在本机登记计划"));
    }

    @ParameterizedTest @EnumSource(Change.class)
    void aStopBeforeFinalConsentKeepsTheConversationButRetiresTheProposal(Change change, @TempDir Path home)
            throws Exception {
        var profile = home.resolve("profile");
        var book = new Notebook(home, profile);
        var paper = book.start(book.topics().add("Trees", "How many leaves?").id(), "stable").id();
        book.saveDraft(paper, "Trees", "First draft.");
        plan(profile, paper, "Journal A");
        var desk = new StudioSubmissionThread(home, profile, book, paper, 1);
        var first = desk.preview("请核对主稿附件。", REVIEW);
        desk.answer(first, first.body(), (rules, body, progress) -> """
                {"reply":"请核对主稿。","action":{"field":"f1","value":"main.pdf"}}""", ignored -> {});
        var upload = desk.plan();
        assertNotNull(upload);
        assertFalse(upload.sha().isBlank());
        assertTrue(desk.confirm(upload).contains(upload.sha()));

        var correction = desk.preview("我已手动替换附件，不要再上传。请核对最终递交按钮。", REVIEW);
        desk.answer(correction, correction.body(), (rules, body, progress) -> SUBMIT, ignored -> {});
        var oldClick = desk.plan();
        assertNotNull(oldClick);
        assertEquals("click", oldClick.field().kind());
        String oldPreview = desk.confirm(oldClick);
        var saved = desk.history();
        assertEquals(List.of("PLAYER", "PAGE", "CODEX", "PROPOSED", "PLAYER", "PAGE", "CODEX", "PROPOSED"),
                saved.entries().stream().map(Entry::kind).toList());

        // The confirmation was displayed but never accepted. Only the archive or ledger changes on disk.
        var reopened = new Notebook(home, profile);
        if (change == Change.MANUSCRIPT) {
            reopened.saveDraft(paper, "Trees", "Revised draft.");
        } else {
            String cancel = StudioSubmissions.template(profile, paper).replace("\n事件=", "\n事件=取消计划");
            assertTrue(StudioSubmissions.record(profile, paper, cancel).startsWith("已在本机登记取消计划"));
            plan(profile, paper, "Journal B");
        }
        int edition = change == Change.MANUSCRIPT ? 2 : 1;
        new StudioLanguage().switchLanguage(profile);
        var cold = new StudioSubmissionThread(home, profile, reopened, paper, edition);
        assertEquals(saved, cold.history());
        assertNull(cold.plan());
        assertFalse(cold.uncertain());

        // Even a late callback in the original window must fail before attempting browser access.
        assertThrows(IOException.class, () -> desk.perform(oldClick, oldPreview, null));
        assertNull(desk.plan());
        var next = cold.preview("按当前稿件和期刊重新核对。", REVIEW);
        assertEquals(saved, cold.history());
        assertTrue(next.body().contains(correction.question()));
        assertTrue(next.body().contains(upload.sha()));
        assertTrue(next.body().contains("归档版次  " + edition));
        assertTrue(next.body().contains("登记期刊  " + (change == Change.JOURNAL ? "Journal B" : "Journal A")));

        // A new suggestion for the same button still cannot consume the old confirmation.
        cold.answer(next, next.body(), (rules, body, progress) -> {
            assertTrue(rules.contains("Prefer English"));
            return SUBMIT;
        }, ignored -> {});
        var fresh = cold.plan();
        assertNotNull(fresh);
        assertEquals(oldClick.field(), fresh.field());
        assertTrue(oldPreview.contains("登记期刊  Journal A"));
        assertNotEquals(oldPreview, cold.confirm(fresh));
        assertTrue(cold.confirm(fresh).contains("登记期刊  "
                + (change == Change.JOURNAL ? "Journal B" : "Journal A")));
        assertEquals(fresh.summary(), cold.history().entries().getLast().text());
        assertThrows(IOException.class, () -> cold.perform(oldClick, oldPreview, null));
        assertSame(fresh, cold.plan());
        cold.reload();
        assertEquals(List.of("PLAYER", "PAGE", "CODEX", "PROPOSED"),
                cold.history().entries().stream().skip(saved.size()).map(Entry::kind).toList());
        assertEquals(edition, cold.history().entries().getLast().edition());
        assertEquals(0, new SubmissionLedger(profile).statistics().submissions());
    }
}
