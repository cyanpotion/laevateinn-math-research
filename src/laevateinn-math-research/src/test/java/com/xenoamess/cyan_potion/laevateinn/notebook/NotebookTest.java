package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.workflow.LegacySkip;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class NotebookTest {
    @TempDir
    Path home;

    private Notebook open() throws IOException {
        return new Notebook(home, home.resolve("profile"));
    }

    @Test
    void longEditionTitlesRemainDistinctInLocalComparisonEvenWhenNotCached() throws IOException {
        var book = open();
        var id = book.start(book.topics().add("Paths", "How many edges?").id(), "").id();
        String prefix = "Paths with positive weights and ".repeat(300);
        String first = prefix + "one leaf";
        String second = prefix + "two leaves";
        book.store().saveDraft(id, DraftSource.write(new Notebook.Draft(first, "First edition.")), null);
        book.store().saveDraft(id, DraftSource.write(new Notebook.Draft(second, "Second edition.")), null);

        var shelf = open().topicShelf();
        var exclusions = shelf.localExclusions();
        assertTrue(exclusions.containsAll(List.of(first, second)));
        assertFalse(exclusions.contains(prefix));
        assertEquals(exclusions, shelf.localExclusions());
    }

    @Test
    void shelfProjectsTheSameCommittedRunAndOriginEvenWhenAWorkflowSaveFailed() throws Exception {
        var desk = open();
        var card = desk.topics().add("Paths", "How many paths?");
        var paper = desk.start(card.id(), "stable");
        var prior = desk.run(paper.id());
        Path lock = Files.createFile(paper.directory().resolve(".git/refs/heads/master.lock"));
        assertThrows(IOException.class, () -> desk.saveRun(paper.id(), prior.orElseThrow().stop()));
        Files.delete(lock);

        var shelf = open().readShelf((entry, kind, run, origin) -> {
            assertEquals(paper, entry.paper());
            assertEquals(Notebook.Kind.NOTES, kind);
            assertEquals(Optional.of(card), origin);
            return run;
        });
        assertEquals(List.of(prior), shelf.readable());
        assertTrue(shelf.unavailable().isEmpty());
        assertEquals(new Notebook.WorkflowView(Notebook.Kind.NOTES, prior, Optional.of(card)),
                desk.readWorkflow(paper.id()));
        Files.writeString(paper.directory().resolve(".local/evidence-prior"), "damaged");
        assertThrows(IOException.class, () -> desk.readWorkflow(paper.id()));
        assertEquals(List.of(paper.id()), desk.readShelf((entry, kind, run, origin) -> run).unavailable());
        assertTrue(Files.readString(paper.directory().resolve("research/workflow/state.json")).contains("STOPPED"));
    }

    @Test
    void workflowViewRefreshesAcrossWindowsAndRejectsANewDuplicate() throws Exception {
        var reader = open();
        var card = reader.topics().add("Paths", "How many paths?");
        var paper = reader.start(card.id(), "stable");
        var before = reader.readWorkflow(paper.id());
        var original = before.run().orElseThrow();
        var pending = open().saveRun(paper.id(), original.dispatch("revision", "rules"));
        assertEquals(original, before.run().orElseThrow());
        assertEquals(new Notebook.WorkflowView(Notebook.Kind.NOTES, Optional.of(pending), Optional.of(card)),
                reader.readWorkflow(paper.id()));

        var copy = Files.createDirectory(paper.directory().resolveSibling("renamed-copy"));
        Files.copy(paper.directory().resolve("paper.json"), copy.resolve("paper.json"));
        assertThrows(IOException.class, () -> reader.readWorkflow(paper.id()));
    }

    @Test
    void firstOpeningSetsTheLimitForThisPaperOnly() throws Exception {
        var desk = open();
        var card = desk.topics().add("Stars", "How many edges does a star have?");
        for (int invalid : new int[]{0, -2}) {
            assertThrows(IllegalArgumentException.class, () -> desk.start(card.id(), null, invalid));
        }
        assertFalse(desk.topics().cards().getFirst().started());
        assertTrue(desk.store().list().isEmpty());

        String id = desk.start(card.id(), null, 1).id();
        var run = ResearchRun.start(id, 1, 1);
        assertEquals(run, desk.run(id).orElseThrow());
        var draft = desk.saveDraft(id, "Star graphs", "Count edges at the central vertex.");
        var pending = run.dispatch("rev1", "rules1");
        desk.saveRun(id, pending);

        var restored = open();
        assertEquals(draft, restored.start(card.id(), "", 25));
        assertEquals(draft, restored.start(card.id(), ""));
        assertEquals(pending, restored.run(id).orElseThrow());
        var second = restored.topics().add("Cycles", "When is a cycle bipartite?");
        String other = restored.start(second.id(), "").id();
        assertEquals(ResearchRun.UNLIMITED, restored.run(other).orElseThrow().limit());
    }

    @Test
    void reopeningKeepsOriginalQuestionPinAndPendingRun() throws Exception {
        var desk = open();
        var card = desk.topics().add("树", "How many leaves?", "Notebook #1");
        var paper = desk.start(card.id(), "4.21.0");
        var id = paper.id();
        assertEquals(home.resolve("researches").toRealPath(), paper.directory().getParent());
        assertEquals(id, desk.topics().cards().getFirst().paperId());
        assertEquals(Optional.of(card), desk.origin(id));
        assertEquals(ResearchRun.start(id, 1), desk.run(id).orElseThrow());
        assertTrue(desk.draft(id).isEmpty());

        var start = desk.run(id).orElseThrow();
        var pending = start.instruct("a", "Look at leaves").dispatch("rev1", "rules1").pause();
        desk.saveRun(id, pending);
        var restored = open();
        assertEquals(paper, restored.start(card.id(), "4.22.0"));
        assertEquals(1, restored.store().list().size());
        assertEquals(Optional.of("leanprover/lean4:v4.21.0"), LeanToolchains.readLock(paper.directory()));
        assertEquals(pending, restored.run(id).orElseThrow());
        assertThrows(IOException.class, () -> restored.saveRun(id, start.stop()));
        assertThrows(IOException.class, () -> restored.saveRun(id, ResearchRun.start("other", 1).pause()));
        assertEquals(pending, restored.run(id).orElseThrow());
        assertTrue(Files.isRegularFile(paper.directory().resolve(".git/refs/heads/master")));
        assertFalse(Files.exists(home.resolve("researches/.git")));
        assertThrows(IOException.class, () ->
                new Notebook(home, home.resolve("profile"), home.resolve("empty")).start(card.id(), ""));
        assertFalse(Files.exists(home.resolve("empty")));
    }

    @Test
    void manualNotesRoundTripAndPreviewNeverAdvancesResearch() throws Exception {
        var desk = open();
        var card = desk.topics().add("A", "What is the bound?");
        var paper = desk.start(card.id(), "stable");
        var id = paper.id();
        assertTrue(LeanToolchains.readLock(paper.directory()).isEmpty());
        String title = "Bounds: 1 & 2_3 }\\end{document}";
        String text = "   40% #1 $x_y$ ~ ^ ^^5c {a} \r\n\\input{elsewhere}\n∀ x\t\\textbackslash{}  \n";
        assertThrows(IOException.class, () -> desk.saveDraft(id, title, " "));
        assertThrows(IOException.class, () -> desk.saveDraft(id, title, "Bad\0input"));
        assertThrows(IOException.class, () -> desk.saveDraft(id, title, "Bad\uD800"));
        var first = desk.saveDraft(id, title, text);
        assertEquals(1, first.versions().size());
        assertEquals(new Notebook.Draft(title, text), open().draft(id).orElseThrow());
        String source = desk.store().readVersion(id, 1);
        assertFalse(source.contains("\\input"));
        assertFalse(source.contains("^^"));
        assertTrue(source.contains("40\\% \\#1 \\$x\\_y\\$"));
        assertTrue(source.contains("\\textbackslash{}input\\{elsewhere\\}"));
        Path pdf = desk.store().pdf(id, 1).orElseThrow();
        try (var document = Loader.loadPDF(pdf.toFile())) {
            String preview = new PDFTextStripper().getText(document);
            assertTrue(preview.contains("Plain-text preview. LaTeX has not been compiled."));
            assertTrue(preview.contains("\\input{elsewhere}"));
        }

        assertEquals(2, desk.saveDraft(id, "Draft two", "Open question.").versions().size());
        assertEquals(source, desk.store().readVersion(id, 1));
        assertEquals(new Notebook.Draft("Draft two", "Open question."), open().draft(id).orElseThrow());
        assertEquals(ResearchRun.start(id, 1), desk.run(id).orElseThrow());
        assertEquals(Notebook.Kind.NOTES, desk.kind(id));

        desk.store().saveDraft(id, "\\section{Edited elsewhere}", null);
        assertTrue(desk.draft(id).isEmpty());
        assertThrows(IOException.class, () -> desk.saveDraft(id, "A", "B"));
        assertEquals("\\section{Edited elsewhere}", desk.store().readDraft(id));
    }

    @Test
    void importedPdfUsesExactValidatedBytesInSeparateReadOnlyRepository() throws Exception {
        var desk = open();
        var input = Files.writeString(home.resolve("Reading.PDF"), "invalid");
        assertThrows(IOException.class, () -> desk.importPdf(input));
        assertTrue(desk.store().list().isEmpty());
        byte[] original = PaperPdf.draft("Test", "Reading copy");
        Files.write(input, original);
        var copy = desk.importPdf(input);
        assertEquals("Reading", copy.title());
        assertArrayEquals(original, Files.readAllBytes(input));
        Files.delete(input);
        var id = copy.id();
        var restored = open();
        assertEquals(Notebook.Kind.IMPORTED, restored.kind(id));
        assertEquals(new Notebook.WorkflowView(Notebook.Kind.IMPORTED, Optional.empty(), Optional.empty()),
                restored.readWorkflow(id));
        assertArrayEquals(original, Files.readAllBytes(restored.store().pdf(id, 1).orElseThrow()));
        assertTrue(restored.run(id).isEmpty());
        assertTrue(restored.draft(id).isEmpty());
        assertTrue(restored.origin(id).isEmpty());
        assertThrows(IOException.class, () -> restored.saveRun(id, ResearchRun.start(id, 1)));
        assertThrows(IOException.class, () -> restored.saveDraft(id, "Title", "Body"));
    }

    @Test
    void corruptOrForeignStateIsNeverResetByReopening() throws Exception {
        var desk = open();
        var card = desk.topics().add("Bounds", "Is it sharp?");
        var id = desk.start(card.id(), "").id();
        var run = desk.run(id).orElseThrow();
        String state = "research/workflow/state.json";
        String snapshot = new String(desk.store().readEvidence(id, state).orElseThrow(), UTF_8);
        byte[] foreign = snapshot.replace(id, "other").getBytes(UTF_8);
        desk.store().saveEvidence(id, state, foreign);
        assertThrows(IOException.class, () -> desk.run(id));
        assertThrows(IOException.class, () -> desk.readWorkflow(id));
        assertEquals(List.of(id), desk.readShelf((entry, kind, progress, origin) -> kind).unavailable());
        assertThrows(IOException.class, () -> desk.saveRun(id, run.pause()));
        assertThrows(IOException.class, () -> desk.start(card.id(), ""));
        assertArrayEquals(foreign, desk.store().readEvidence(id, state).orElseThrow());
        assertEquals(1, desk.store().list().size());
    }

    @Test
    void shelvingAfterExplicitSkipsKeepsGapsAndProvidesNoReceipts() throws Exception {
        var desk = open();
        var card = desk.topics().add("Tree", "How many edges?");
        desk.topics().trash(card.id());
        assertThrows(IOException.class, () -> desk.start(card.id(), null));
        desk.topics().restore(card.id());
        assertThrows(IllegalArgumentException.class, () -> desk.start(card.id(), "4.x"));
        assertTrue(desk.store().list().isEmpty());
        String id = desk.start(card.id(), null, 10).id();
        var run = desk.run(id).orElseThrow();
        for (int step = 1; step <= 7; step++) {
            for (int i = 0; i < run.limit(); i++) {
                run = run.dispatch("v1", "test");
                run = run.finish(run.pending().id(), StepReport.unverified("v1", "Open"));
            }
            run = LegacySkip.skip(run);
        }
        desk.saveRun(id, run);
        assertEquals(Notebook.Kind.COMPLETED, open().kind(id));
        assertEquals(run, open().run(id).orElseThrow());
        assertEquals(7, run.skipped().size());
        assertFalse(run.gaps().isEmpty());
        assertThrows(IOException.class, () -> desk.saveDraft(id, "A", "B"));
    }
}
