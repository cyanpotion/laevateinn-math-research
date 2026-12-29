package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioProposalTest {
    private static final String TEXT = "Paths in trees\nLet T be a tree.\n\nFor every n ≥ 2, consider a path.";
    private static final String BLOCK = "<<<DRAFT>>>\n" + TEXT + "\n<<<END_DRAFT>>>";
    private static final String REPLY = "待复核报告\n\n" + BLOCK + "\n\n尚未核实全部引用。";
    @TempDir Path home;

    private Notebook open() throws IOException {
        return new Notebook(home, home.resolve("profile"));
    }

    private static Paper start(Notebook desk) throws IOException {
        return desk.start(desk.topics().add("树上的路", "Which paths meet?").id(), "stable");
    }

    @Test void onlyOneCompleteStandaloneBlockCanFillTheEditor() throws Exception {
        var desk = open();
        var paper = new Paper("p", "Trees", home.resolve("p"), List.of());
        var run = ResearchRun.start("p", 1);
        assertEquals(TEXT, StudioProposal.bind(desk, paper, run, REPLY.replace("\n", "\r\n")).template());
        for (String invalid : List.of(
                "", TEXT, "Inline " + BLOCK, BLOCK + " trailing text", BLOCK + "\n" + BLOCK,
                "  <<<DRAFT>>>\n" + BLOCK, BLOCK + "\nExtra <<<END_DRAFT>>>",
                BLOCK.replace(TEXT, "Paths\nComplete English manuscript. Add details here."),
                BLOCK.replace(TEXT, "English title: Paths\nA proof."),
                BLOCK.replace(TEXT, TEXT + "\f"), BLOCK.replace(TEXT, "Ti\u202etle\nBody"),
                "<<<DRAFT>>>\n" + BLOCK, "<<<END_DRAFT>>>\n" + BLOCK, "<<<DRAFT>>>\n" + TEXT,
                "<<<DRAFT>>>\nOnly a title\n<<<END_DRAFT>>>",
                "<<<DRAFT>>>\n\n" + TEXT + "\n<<<END_DRAFT>>>",
                "<<<DRAFT>>>\n研究报告\n尚无结论。\n<<<END_DRAFT>>>",
                "<<<DRAFT>>>\nEnglish title\nComplete English manuscript\n<<<END_DRAFT>>>")) {
            var blank = StudioProposal.bind(desk, paper, run, invalid).template();
            assertTrue(blank.contains("粘贴"));
            assertTrue(blank.endsWith("\n"));
            assertEquals(1, blank.lines().count());
        }
    }

    @Test void playerMayRewriteTheWholeDraftWithoutChangingResearchOrEarlierEditions() throws Exception {
        var desk = open();
        var paper = start(desk);
        String id = paper.id();
        ResearchRun before = desk.run(id).orElseThrow();
        var proposal = StudioProposal.bind(desk, paper, before, REPLY);
        assertEquals(TEXT, proposal.template());
        assertTrue(desk.draft(id).isEmpty());
        String edited = "Cycles and paths\r\nA new idea.\r\n\r\nSee 《图论》 for terminology.";
        Paper saved = proposal.save(desk, edited);
        assertEquals(1, saved.versions().size());
        var first = desk.store().readVersion(id, 1);
        assertFalse(first.contains("待复核"));
        assertFalse(first.contains("<<<"));
        assertEquals(new Notebook.Draft("Cycles and paths", "A new idea.\n\nSee 《图论》 for terminology."),
                desk.draft(id).orElseThrow());
        assertThrows(IOException.class, () -> proposal.save(desk, TEXT));
        var current = StudioProposal.bind(desk, saved, before, REPLY);
        var second = current.save(desk, current.template());
        assertEquals(2, second.versions().size());
        assertEquals(first, desk.store().readVersion(id, 1));
        assertEquals(before, desk.run(id).orElseThrow());
        assertEquals(Notebook.Kind.NOTES, desk.kind(id));
    }

    @Test void reportAndUnchangedPlaceholdersNeverBecomeBodyTextButManualPasteWorks() throws Exception {
        var desk = open();
        var paper = start(desk);
        var run = desk.run(paper.id()).orElseThrow();
        String report = "Status report\n\nThe literature review is still pending.";
        var proposal = StudioProposal.bind(desk, paper, run, report);
        String placeholder = proposal.template();
        for (String form : List.of(placeholder, placeholder + "Some body.", "Title\n", "\nSome body.",
                "标题\n中文报告", BLOCK, REPLY, "English title\nA proof.", "Title\nComplete English manuscript",
                "Title\nAbstract. Complete\tEnglish manuscript. An argument.", "\n" + TEXT,
                TEXT + "\f", TEXT + "\u0000", TEXT + "\ud800", TEXT + "\u2028", TEXT + "\u200b",
                report, "Another title\n" + report)) {
            assertThrows(IOException.class, () -> proposal.save(desk, form));
        }
        var padded = StudioProposal.bind(desk, paper, run, "\r\n\n" + report + "\n");
        assertThrows(IOException.class, () -> padded.save(desk, report));
        assertTrue(desk.store().open(paper.id()).versions().isEmpty());
        assertEquals(1, proposal.save(desk, TEXT).versions().size());
        assertEquals(run, desk.run(paper.id()).orElseThrow());
    }

    @Test void quotedExamplesAndReportSectionsAreNotManuscripts() throws IOException {
        var desk = open();
        var paper = new Paper("p", "Trees", home.resolve("p"), List.of());
        var run = ResearchRun.start("p", 3);
        String ticks = "```";
        for (String fence : List.of(ticks, "~~~")) {
            String example = "  " + fence + "text\n" + BLOCK + "\n" + fence;
            String body = BLOCK.replace(TEXT, TEXT + "\n" + fence + "text\nExample\n" + fence + "\nThe end.");
            String shorter = fence + fence + "\n" + fence + "\n" + BLOCK;
            for (String response : List.of(example, body, shorter)) {
                assertTrue(StudioProposal.bind(desk, paper, run, response).template().contains("粘贴"));
            }
            String preface = fence + "text\nx = 1\n" + fence + "\n";
            assertEquals(TEXT, StudioProposal.bind(desk, paper, run, preface + REPLY).template());
        }
        for (String section : List.of("研究报告：处理完毕", "### 修订说明", "待核事项: ref. 2")) {
            String mixed = BLOCK.replace(TEXT, TEXT + "\n" + section);
            assertTrue(StudioProposal.bind(desk, paper, run, mixed).template().contains("粘贴"));
        }
        String citation = TEXT + "\n[1] 《图论研究报告》. See Theorem 3.";
        assertEquals(citation, StudioProposal.bind(desk, paper, run, BLOCK.replace(TEXT, citation)).template());
    }

    @Test void quotedOldDraftsAndNearlyDuplicateMarkersDoNotPrefillTheEditor() throws IOException {
        var desk = open();
        var paper = new Paper("p", "Trees", home.resolve("p"), List.of());
        var run = ResearchRun.start("p", 3);
        for (String response : List.of(
                "引用旧稿：\n\n" + BLOCK,
                "### Previous draft\n" + BLOCK,
                "> original text\n" + BLOCK,
                "<blockquote cite=\"archive\">\nArchived text\n" + BLOCK + "\n</blockquote>",
                "\\begin{quotation}\n" + BLOCK + "\n\\end{quotation}",
                "<pre><code>\n" + BLOCK + "\n</code></pre>",
                BLOCK.replace(TEXT, "> Paths\n> A tree."),
                BLOCK.replace(TEXT, "Paths\n> A tree.\n\n> An earlier proof."),
                BLOCK + "\n" + BLOCK.toLowerCase(java.util.Locale.ROOT),
                BLOCK + "\n<<< DRAFT >>>\nAnother title\nAnother proof.\n<<< END_DRAFT >>>")) {
            assertTrue(StudioProposal.bind(desk, paper, run, response).template().contains("粘贴"));
        }
        String prior = "<blockquote>\nEarlier remarks\n</blockquote>\n以下为修订稿\n";
        assertEquals(TEXT, StudioProposal.bind(desk, paper, run, prior + BLOCK).template());
        assertFalse(Files.exists(paper.directory()));
    }

    @Test void aLargeArchivedSourceCanStillBindAndAcceptOneReviewedProposal() throws IOException {
        var desk = open();
        String id = start(desk).id();
        desk.saveDraft(id, "Trees", "A path.");
        // Expand a canonical note without building thousands of irrelevant PDF preview pages.
        String source = desk.store().readVersion(id, 1).replace("A path.", "A path. ".repeat(4_200_000));
        assertTrue(source.length() > 32 * 1024 * 1024);
        var edition = desk.store().saveDraft(id, 1, source, null);
        var run = desk.run(id).orElseThrow();
        var proposal = StudioProposal.bind(desk, edition, run, "").withReply(REPLY);
        assertEquals(3, proposal.save(desk, proposal.template()).versions().size());
        var reopened = open();
        assertTrue(source.equals(reopened.store().readVersion(id, 2)));
        assertEquals(run, reopened.run(id).orElseThrow());
        assertThrows(IOException.class, () -> proposal.save(desk, TEXT));
    }

    @Test void unchangedPathsDoNotConcealDamageToTheReviewedEdition() throws Exception {
        var desk = open();
        String id = start(desk).id();
        var base = desk.saveDraft(id, "Paths", "Take a finite tree.");
        var run = desk.run(id).orElseThrow();
        var proposal = StudioProposal.bind(desk, base, run, REPLY);
        var edition = base.versions().getFirst();
        for (Path artifact : List.of(edition.source(), edition.pdf().orElseThrow())) {
            byte[] intact = Files.readAllBytes(artifact);
            byte[] changed = intact.clone();
            changed[changed.length / 2] ^= 1;
            Files.write(artifact, changed);
            assertThrows(IOException.class, () -> proposal.save(desk, proposal.template()));
            assertArrayEquals(changed, Files.readAllBytes(artifact));
            assertEquals(1, desk.store().open(id).versions().size());
            assertEquals(run, desk.run(id).orElseThrow());
            Files.write(artifact, intact);
        }
        assertEquals(2, proposal.save(desk, proposal.template()).versions().size());
    }

    @Test void restoredCopyWithSamePathsWorkflowAndEditionNumberCannotAdoptTheOriginalProposal() throws Exception {
        var desk = open();
        var paper = start(desk);
        String id = paper.id();
        Path directory = paper.directory();
        Path backup = home.resolve("before-notes");
        try (var entries = Files.walk(directory)) {
            for (var entry : entries.toList()) Files.copy(entry, backup.resolve(directory.relativize(entry)));
        }
        var first = desk.saveDraft(id, "Trees", "All paths have odd length.");
        var run = desk.run(id).orElseThrow();
        var awaitingReply = StudioProposal.bind(desk, first, run, "");
        Files.move(directory, home.resolve("original"));
        Files.move(backup, directory);
        var replacement = desk.saveDraft(id, "Trees", "All paths have even length.");
        var proposal = awaitingReply.withReply(REPLY);
        assertEquals(first, replacement);
        assertEquals(run, desk.run(id).orElseThrow());
        String source = desk.store().readVersion(id, 1);
        assertThrows(IOException.class, () -> proposal.save(desk, TEXT));
        assertEquals(source, desk.store().readDraft(id));
        assertEquals(replacement, desk.store().open(id));
        var reviewedAgain = StudioProposal.bind(desk, replacement, run, REPLY);
        assertEquals(2, reviewedAgain.save(desk, TEXT).versions().size());
        assertThrows(IOException.class, () -> proposal.save(desk, TEXT));
        assertEquals(2, desk.store().open(id).versions().size());
    }

    @Test void aMissingBaseAtBindTimeCannotBeFilledInLater() throws Exception {
        var desk = open();
        String id = start(desk).id();
        var paper = desk.saveDraft(id, "Paths", "A finite path.");
        var run = desk.run(id).orElseThrow();
        Path source = paper.versions().getFirst().source();
        Path held = home.resolve("temporarily-unavailable.tex");
        Files.move(source, held);
        var proposal = StudioProposal.bind(desk, paper, run, REPLY);
        Files.move(held, source);
        assertEquals(TEXT, proposal.template());
        assertThrows(IOException.class, () -> proposal.save(desk, TEXT));
        assertEquals(paper, desk.store().open(id));
    }

    @Test void changedWorkflowOrNotebookInstanceInvalidatesTheProposal() throws Exception {
        var desk = open();
        var paper = start(desk);
        String id = paper.id();
        var initial = desk.run(id).orElseThrow();
        var proposal = StudioProposal.bind(desk, paper, initial, REPLY);
        var reopened = open();
        assertThrows(IOException.class, () -> proposal.save(reopened, TEXT));
        assertThrows(IOException.class, () -> StudioProposal.bind(desk, paper, null, REPLY).save(desk, TEXT));
        var changed = initial.instruct("instruction-1", "Check the even case.");
        desk.saveRun(id, changed);
        assertThrows(IOException.class, () -> proposal.save(desk, TEXT));
        assertTrue(desk.store().open(id).versions().isEmpty());
        assertEquals(changed, desk.run(id).orElseThrow());
    }
}
