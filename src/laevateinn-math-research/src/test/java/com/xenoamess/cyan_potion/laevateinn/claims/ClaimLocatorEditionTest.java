package com.xenoamess.cyan_potion.laevateinn.claims;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ClaimLocatorEditionTest {
    @Test void tracksOnlyDeclaredStarredNamesAcrossMixedLineEndings() {
        String source = "\\begin{bound*}\r\n"
                + "\\newtheorem*{bound*}{Main Theorem}\r"
                + "\\begin{bound}\n"
                + "\\begin{bound*}A bound.\\end{bound*}\r\n"
                + "\\newtheorem{estimate}% shared counter\n  [thm]\r  {Lemma}\n"
                + "\\begin% opening\n% a comment\n {estimate}An estimate.\\end{estimate}\n"
                + "Fact. Next item.";
        assertEquals(List.of(4, 8, 11), ClaimLocator.find(source).stream()
                .map(ClaimLocator.Candidate::line).toList());
    }

    @Test void ignoresExamplesAndNeverConsumesTheNextHeadingAfterAnIncompleteCommand() {
        String source = """
                \\begin
                {verbatim}
                \\newtheorem{sample}{Claim}
                \\begin{theorem}
                \\end{verbatim}
                \\begin{sample}
                \\newtheorem{unfinished}
                Lemma. First item.
                \\begin
                Theorem. Second item.
                """;
        assertEquals(List.of(8, 10), ClaimLocator.find(source).stream().map(ClaimLocator.Candidate::line).toList());
    }

    @Test void movingAStarredTheoremPreservesItsIdButNeverImportsOldEvidence(@TempDir Path root) throws IOException {
        var notebook = new Notebook(root, root);
        String id = notebook.start(notebook.topics().add("Trees", "A finite example.").id(), "stable").id();
        String body = """
                \\newtheorem*
                {estimate*}
                {Lemma}
                \\begin{estimate*}Every tree is connected.\\end{estimate*}
                """;
        notebook.saveDraft(id, "Trees", body);
        Path game = Path.of(".");
        String first = ClaimDesk.template(notebook, id, 1, game, root);
        assertTrue(first.contains("C1｜4｜\\begin{estimate*}"), first);
        ClaimDesk.save(notebook, id, 1, game, root, first.replace("C1｜4｜", "TreeLemma｜4｜")
                .replace("｜｜｜｜\n", "｜无｜｜Old evidence｜Example.old\n"));
        notebook.saveDraft(id, "Trees", "Introduction.\n" + body);
        String next = ClaimDesk.template(notebook, id, 2, game, root);
        assertTrue(next.contains("TreeLemma｜5｜\\begin{estimate*}"), next);
        assertFalse(next.contains("Old evidence"));
        assertFalse(next.contains("Example.old"));
        assertTrue(ClaimDesk.report(notebook, id, 2, game, root).contains("上版第 4 行，本版候选第 5 行"));
        assertTrue(ClaimDesk.report(notebook, id, 1, game, root).contains("TreeLemma · 第 4 行"));
    }
}
