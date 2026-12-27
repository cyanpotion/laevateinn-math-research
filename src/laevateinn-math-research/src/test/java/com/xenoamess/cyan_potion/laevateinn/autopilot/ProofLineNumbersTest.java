package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.numberedProofManuscript;
import static org.junit.jupiter.api.Assertions.*;

final class ProofLineNumbersTest {
    private static final String TITLE = "Paths in finite trees";

    @Test void onlyBodyLinesReceiveNumbersAndAllNonTerminatorCharactersSurvive() throws IOException {
        var line = "  Lemma.  $\\alpha ≤ 𝑛$.\t ";
        var draft = new Notebook.Draft(TITLE, "\r\n" + line + "\r\n \t \r" + line + "\n\n");
        assertEquals(TITLE + "\nL1\t\nL2\t" + line + "\nL3\t \t \nL4\t" + line + "\nL5\t",
                numberedProofManuscript(draft));
        assertEquals(TITLE, numberedProofManuscript(new Notebook.Draft(TITLE, "")));
        assertEquals(TITLE + "\nL1\tProof.", numberedProofManuscript(new Notebook.Draft(TITLE, "Proof.\r\n")));
    }

    @Test void privacyChecksSeeTheUnnumberedTitleBodyAndReferenceBoundaries() throws IOException {
        for (var draft : List.of(
                new Notebook.Draft("By Example Writer", "Proof."),
                new Notebook.Draft(TITLE, "Author: Example Writer\r\n# Theorem"),
                new Notebook.Draft(TITLE, "# Introduction\n\n  **Au\u200Bthor: Example Writer**"),
                new Notebook.Draft(TITLE, "# References\nAuthor: Sample Citation\n# Appendix\nBy Example Writer"),
                new Notebook.Draft(TITLE, "# References\n[1] Example. writer\u200B＠example.invalid"))) {
            var error = assertThrows(IOException.class, () -> numberedProofManuscript(draft));
            assertFalse(error.getMessage().contains("Writer"));
            assertFalse(error.getMessage().contains("example.invalid"));
        }
        var references = "# References\r\nAuthor: Sample Citation\r\n[1] Trees (2024). https://example.invalid/trees";
        assertEquals(TITLE + "\nL1\t# References\nL2\tAuthor: Sample Citation\nL3\t[1] Trees (2024). https://example.invalid/trees",
                numberedProofManuscript(new Notebook.Draft(TITLE, references)));
    }

    private static ArrayNode claim(int line, String statement, int proof) {
        var items = new JsonMapper().createArrayNode();
        items.addObject().put("line", line).put("statement", statement).put("target", "Paths.unique")
                .put("premises", "The graph is a tree.").put("evidenceLine", proof);
        return items;
    }

    @Test void candidateValidationUsesTheSameArchivedLinesWithoutTheirPrefixes(@TempDir Path profile)
            throws IOException {
        var home = Path.of(".");
        var book = new Notebook(home, profile, profile.resolve("collection"));
        var id = book.start(book.topics().add(TITLE, "Is the path unique?").id(), "stable").id();
        var statement = "A simple path  is unique.";
        var body = "# Theorem\r\n\r\n  Theorem. " + statement + "\r\n \t \n"
                + "Proof. Two distinct paths would give a cycle.\r\n# References\n[1] Trees.\n";
        book.saveDraft(id, TITLE, body);
        var draft = book.draft(id, 1).orElseThrow();
        assertEquals(body, draft.body());
        var context = new Stage.Context(book, home, profile, ResearchRun.start(id, 4), 1, 70, Stage.revisionOf(book, id));
        var lines = numberedProofManuscript(draft).lines().toList();
        assertEquals(8, lines.size());
        assertEquals("L3\t  Theorem. " + statement, lines.get(3));
        assertEquals("L5\tProof. Two distinct paths would give a cycle.", lines.get(5));
        var rows = ProofStage.candidates(context, claim(3, statement, 5));
        assertNotNull(rows);
        assertEquals(List.of(3), rows.getFirst().lines());
        assertEquals(statement, rows.getFirst().statement());
        assertEquals("正文第 5 行", rows.getFirst().evidence());
        for (var invalid : List.of(claim(1, TITLE, 5), claim(2, statement, 5), claim(5, statement, 5),
                claim(3, lines.get(3), 5), claim(3, statement.replace("  ", " "), 5),
                claim(3, statement, 4), claim(3, statement, 8))) {
            assertNull(ProofStage.candidates(context, invalid));
        }
    }
}
