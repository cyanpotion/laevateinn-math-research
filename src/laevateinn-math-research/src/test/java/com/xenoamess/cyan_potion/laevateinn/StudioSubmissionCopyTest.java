package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory;
import com.xenoamess.cyan_potion.laevateinn.submission.PortalForm.Field;
import com.xenoamess.cyan_potion.laevateinn.submission.PortalForm.Page;
import com.xenoamess.cyan_potion.laevateinn.submission.SubmissionLedger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StudioSubmissionCopyTest {
    private static final String ALIAS = "submission.pdf";
    private static final Page PAGE = new Page("https://journal.test", "Files", "stamp",
            List.of(new Field("f1", "upload", "Manuscript without abstract", List.of())));
    @TempDir Path home;
    private Path profile, original;
    private Notebook book;
    private StudioSubmissionThread desk;
    private String id;
    private byte[] copy;

    @BeforeEach void setup() throws IOException {
        profile = home.resolve("profile");
        book = new Notebook(home, profile);
        id = paper("Trees");
        desk = open(id, 1);
        copy = PaperPdf.draft("Trees", "Only the proof.\n".repeat(90));
        original = Files.write(home.resolve("Private-author-draft.PDF"), copy);
    }

    private String paper(String title) throws IOException {
        String paper = book.start(book.topics().add(title, "How many leaves? " + title).id(), "stable").id();
        book.saveDraft(paper, title, "# Abstract\nWe count leaves.\n\n# Proof\nOnly the proof.");
        return paper;
    }

    private StudioSubmissionThread open(String paper, int edition) throws IOException {
        return new StudioSubmissionThread(home, profile, book, paper, edition);
    }

    private Path selected() {
        var log = desk.history();
        return SubmissionHistory.selectedFile(log, log.entries().getLast());
    }

    private static StudioSubmissionThread.Plan suggest(StudioSubmissionThread target, String name) throws Exception {
        var prompt = target.preview("请核对这份文件。", PAGE);
        target.answer(prompt, prompt.body(), (instructions, text, preview) -> {
            assertTrue(StudioSubmissionModel.safe(instructions));
            assertTrue(instructions.contains("是否保留摘要"));
            return """
                    {"reply":"请核对。","action":{"field":"f1","value":"%s"}}""".formatted(name);
        }, ignored -> {});
        return target.plan();
    }

    @Test void onlyTheExactSelectedPdfSurvivesRestartWithoutSharingItsSourceOrChangingTheResearch() throws Exception {
        var archived = book.store().readPdf(id, 1);
        var tex = book.store().readVersion(id, 1);
        assertEquals("", desk.copyLabel());
        desk.selectCopy(original);
        var stored = selected();
        assertEquals(ALIAS, stored.getFileName().toString());
        assertArrayEquals(copy, Files.readAllBytes(original));
        assertArrayEquals(copy, Files.readAllBytes(stored));
        Files.write(original, archived);
        int pages = PaperPdf.readBook(copy, doc -> doc.getNumberOfPages());
        assertTrue(pages > 1);
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(copy));
        var cold = new StudioSubmissionThread(home, profile, new Notebook(home, profile), id, 1);
        assertEquals(desk.copyLabel(), cold.copyLabel());
        assertTrue(cold.copyLabel().contains(pages + " 页") && cold.copyLabel().contains(sha));
        var preview = cold.preview("继续。", PAGE);
        assertEquals(List.of(ALIAS), preview.files());
        assertFalse(preview.body().contains("本版投稿目标校验"));
        assertFalse(preview.body().contains("main.pdf") || preview.body().contains("main.tex"));
        assertNull(suggest(cold, "main.pdf"));
        assertNull(suggest(cold, "main.tex"));
        var plan = suggest(cold, ALIAS);
        assertNotNull(plan);
        assertEquals(sha, plan.sha());
        for (var message : List.of(preview.body(), cold.confirm(plan))) {
            assertTrue(message.contains(cold.copyLabel()) && message.contains("未核验"));
            assertFalse(message.contains(original.getFileName().toString()) || message.contains(home.toString()));
        }
        assertTrue(cold.history().entries().stream().noneMatch(e -> e.text().contains("Private-author")
                || e.text().contains(home.toString())));
        assertThrows(IOException.class, () -> cold.perform(plan, "", null));
        assertEquals(0, new SubmissionLedger(profile).statistics().submissions());
        assertTrue(SubmissionHistory.readPreprints(home, book.collection(), id).entries().isEmpty());
        assertArrayEquals(archived, book.store().readPdf(id, 1));
        assertEquals(tex, book.store().readVersion(id, 1));
        assertEquals(1, book.store().open(id).versions().size());
        assertArrayEquals(copy, Files.readAllBytes(stored));
    }

    @Test void removingOrChangingTheCopyRevokesPendingPromptsAndUploadPlans() throws Exception {
        var archive = suggest(desk, "main.pdf");
        assertNotNull(archive);
        desk.selectCopy(original);
        Path saved = selected();
        assertNull(desk.plan());
        assertThrows(IOException.class, () -> desk.perform(archive, desk.confirm(archive), null));
        var old = desk.preview("请继续。", PAGE);
        desk.clearCopy();
        assertThrows(IOException.class, () -> desk.answer(old, old.body(),
                (instructions, text, partial) -> fail("Stale copy sent"), ignored -> {}));
        assertEquals("COPY_CLEARED", desk.history().entries().getLast().kind());
        var cold = open(id, 1);
        assertEquals("", cold.copyLabel());
        assertArrayEquals(copy, Files.readAllBytes(saved));
        assertNull(suggest(cold, ALIAS));
        assertEquals(List.of("main.pdf", "main.tex"), cold.preview("继续。", PAGE).files());
        cold.selectCopy(original);
        var oldPlan = suggest(cold, ALIAS);
        assertNotNull(oldPlan);
        cold.selectCopy(original);
        assertThrows(IOException.class, () -> cold.perform(oldPlan, cold.confirm(oldPlan), null));
    }

    @Test void differentPapersAndEditionsCannotInheritTheSelection() throws Exception {
        desk.selectCopy(original);
        var preview = desk.preview("请核对。", PAGE);
        var other = open(paper("Stars"), 1);
        assertEquals("", other.copyLabel());
        assertFalse(other.preview("继续。", PAGE).body().contains(ALIAS));
        book.saveDraft(id, "Revised trees", "Different result.");
        assertThrows(IOException.class, () -> desk.answer(preview, preview.body(),
                (instructions, text, partial) -> fail("Old edition sent"), ignored -> {}));
        assertThrows(IOException.class, () -> desk.selectCopy(original));
        var next = open(id, 2);
        assertEquals("", next.copyLabel());
        assertEquals(List.of("main.pdf", "main.tex"), next.preview("继续。", PAGE).files());
        assertNull(suggest(next, ALIAS));
    }

    @Test void aReplacementOrMissingFileNeverSilentlyFallsBackToTheArchive() throws Exception {
        desk.selectCopy(original);
        Path stored = selected();
        var plan = suggest(desk, ALIAS);
        assertNotNull(plan);
        Files.write(stored, book.store().readPdf(id, 1));
        assertThrows(IOException.class, () -> desk.perform(plan, desk.confirm(plan), null));
        assertFalse(desk.uncertain());
        var cold = open(id, 1);
        assertTrue(cold.copyLabel().contains("重新选择"));
        assertThrows(IOException.class, () -> cold.preview("继续。", PAGE));
        Files.delete(stored);
        var reopened = open(id, 1);
        assertThrows(IOException.class, () -> reopened.preview("继续。", PAGE));
        reopened.selectCopy(original);
        assertNotNull(suggest(reopened, ALIAS));
    }

    @Test void anotherWindowOrChangedJournalCannotRepurposeAnApproval() throws Exception {
        desk.selectCopy(original);
        var plan = suggest(desk, ALIAS);
        var other = open(id, 1);
        other.clearCopy();
        assertThrows(IOException.class, () -> desk.perform(plan, desk.confirm(plan), null));
        assertThrows(IOException.class, () -> desk.selectCopy(original));
        try (var paths = Files.list(desk.history().directory())) {
            assertEquals(1, paths.filter(Files::isDirectory).count());
        }
        desk.reload();
        assertEquals("", desk.copyLabel());
        desk.selectCopy(original);
        var proposal = suggest(desk, ALIAS);
        var form = StudioSubmissions.template(profile, id).replace("\n事件=", "\n事件=计划")
                .replace("\n期刊=", "\n期刊=Different Journal").replace("\n版本=", "\n版本=1");
        assertTrue(StudioSubmissions.record(profile, id, form).startsWith("已在本机登记"));
        assertThrows(IOException.class, () -> desk.perform(proposal, desk.confirm(proposal), null));
        var cold = open(id, 1);
        assertTrue(cold.copyLabel().contains("重新选择"));
        assertThrows(IOException.class, () -> cold.preview("继续。", PAGE));
        cold.clearCopy();
        assertNotNull(suggest(cold, "main.pdf"));
    }

    @Test void changingFilesWhileAnsweringOrDuringAnUnknownActionIsNotAllowed() throws Exception {
        desk.selectCopy(original);
        var prompt = desk.preview("继续。", PAGE);
        desk.answer(prompt, prompt.body(), (instructions, body, preview) -> {
            assertThrows(IOException.class, desk::clearCopy);
            assertThrows(IOException.class, () -> desk.selectCopy(original));
            return "请作者核对。";
        }, ignored -> {});
        desk.note("ACTION_UNKNOWN", "请先核对。");
        var cold = open(id, 1);
        assertThrows(IOException.class, cold::clearCopy);
        assertThrows(IOException.class, () -> cold.selectCopy(original));
        assertNull(suggest(cold, ALIAS));
        assertTrue(cold.uncertain());
    }

    @Test void invalidPathsAndCorruptDocumentsCreateNoSelectionOrHistory() throws Exception {
        Path invalid = Files.writeString(home.resolve("private-broken.pdf"), "%PDF-1.4\nbroken");
        Path wrong = Files.write(home.resolve("private.txt"), copy);
        for (Path path : List.of(original.getFileName(), invalid, wrong, home.resolve("missing.pdf"))) {
            var failure = assertThrows(IOException.class, () -> desk.selectCopy(path));
            assertFalse(failure.getMessage().contains(path.getFileName().toString()));
        }
        assertTrue(desk.history().entries().isEmpty());
        assertEquals("", desk.copyLabel());
    }
}
