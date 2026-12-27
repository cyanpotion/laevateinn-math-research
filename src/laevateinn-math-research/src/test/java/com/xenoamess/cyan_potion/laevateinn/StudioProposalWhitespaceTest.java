package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioProposalWhitespaceTest {
    @TempDir Path home;

    @Test void copiedSpacesCannotMakeQuotedMaterialLookLikeANewManuscript() throws IOException {
        var desk = new Notebook(home, home.resolve("profile"));
        var paper = new Paper("p", "Trees", home.resolve("p"), List.of());
        var run = ResearchRun.start("p", 1);
        String block = "<<<DRAFT>>>\nPaths\nA path in a tree.\n<<<END_DRAFT>>>";
        for (String example : List.of("\u00a0Previous draft:\u202f\n" + block,
                block.replace("Paths", "\u2007> Paths"),
                block.replace("A path", "> A proof.\n\u00a0\n\u202f> A path"))) {
            assertTrue(StudioProposal.bind(desk, paper, run, example).template().contains("粘贴"));
        }
    }

    @Test void pastedReportWithNonBreakingPaddingDoesNotCreateAnEdition() throws IOException {
        var desk = new Notebook(home, home.resolve("profile"));
        var paper = desk.start(desk.topics().add("Paths", "Count paths").id(), "stable");
        var run = desk.run(paper.id()).orElseThrow();
        String report = "Status report\nThe literature review is pending.";
        var proposal = StudioProposal.bind(desk, paper, run, report);
        for (String form : List.of("\u00a0" + report, "Paths\n" + report + "\u202f")) {
            assertThrows(IOException.class, () -> proposal.save(desk, form));
        }
        assertEquals(paper, desk.store().open(paper.id()));
        String body = "See Theorem\u00a01.";
        proposal.save(desk, "Paths\n" + body);
        assertEquals(body, desk.draft(paper.id()).orElseThrow().body());
    }
}
