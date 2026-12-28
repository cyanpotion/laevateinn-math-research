package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch.Draft;
import com.xenoamess.cyan_potion.mcp.AutomationBridge;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class StudioProofRevisionTest {
    private static final String BEFORE = "First result\nFirst proof\nSecond result\nSecond proof";
    private static final String AFTER = "Revised\nSecond result\nSecond proof\nMoved\nFirst proof\nFirst result";
    private static final String CLAIMS = """
            [{"line":1,"statement":"First","evidenceLine":2,"premises":"secret premise","target":"Demo.one"},
             {"line":3,"statement":"Second","evidenceLine":4,"premises":"none","target":"Demo.two'"}]
            """;
    private static final String FIRST = "theorem Demo.one : 1 = 1 := by ";
    private static final String SECOND = "public theorem Demo.two'\r\n  (x : Nat) : x = x := by ";
    private static final String QUESTION = "-- 🧩\r\n" + FIRST + "sorry\r\n" + SECOND + "sorry\r\n";
    private static final String SOLUTION = "-- theorem unrelated\n" + FIRST + "rfl\n-- 𐐀\n" + SECOND + "rfl\n";
    private static final Draft PRIOR = new Draft(QUESTION, SOLUTION, CLAIMS);

    @Test void offsetsUseCodePointsAndKeepEachFileSeparate() {
        String index = StudioProofRevisionIndex.build(PRIOR, null, BEFORE, AFTER);
        var rows = index.lines().toList();
        assertEquals(3, rows.size());
        assertTrue(rows.get(1).startsWith("1\tDemo.one\t1\t6\t2\t5\t"));
        assertTrue(rows.get(2).startsWith("2\tDemo.two'\t3\t2\t4\t3\t"));
        String[] row = rows.get(2).split("\t");
        assertEquals(SECOND + "sorry\r\n", slice(QUESTION, row, 6));
        assertEquals(SECOND + "rfl\n", slice(SOLUTION, row, 8));
        assertFalse(index.contains("secret premise"));
        assertFalse(index.contains("First"));
        assertFalse(index.contains("rfl"));
    }

    private static String slice(String text, String[] row, int column) {
        int from = text.offsetByCodePoints(0, Integer.parseInt(row[column]));
        int end = text.offsetByCodePoints(from, Integer.parseInt(row[column + 1]));
        return text.substring(from, end);
    }

    @Test void exactUniqueWholeLinesAreNecessaryForStatementAndEvidence() {
        for (String changed : new String[]{AFTER + "\nFirst result", AFTER + "\nFirst proof",
                AFTER.replace("First result", "First result changed"), AFTER.replace("First proof", "First proof "),
                AFTER.replace("First proof", "")}) {
            var index = StudioProofRevisionIndex.build(PRIOR, null, BEFORE, changed);
            assertFalse(index.contains("Demo.one"));
            assertTrue(index.contains("Demo.two'"));
        }
        assertFalse(StudioProofRevisionIndex.build(PRIOR, null, BEFORE + "\nFirst result", AFTER).contains("Demo.one"));
        var misquoted = new Draft(QUESTION, SOLUTION, CLAIMS.replace("\"First\"", "\"Second\""));
        assertFalse(StudioProofRevisionIndex.build(misquoted, null, BEFORE, AFTER).contains("Demo.one"));
        var missing = new Draft(QUESTION, SOLUTION, CLAIMS.replace("\"evidenceLine\":2,", ""));
        assertFalse(StudioProofRevisionIndex.build(missing, null, BEFORE, AFTER).contains("Demo.one"));
    }

    @Test void malformedNamesAndInconsistentPairsDoNotProduceHints() {
        for (var invalid : new Draft[]{
                new Draft(QUESTION, SOLUTION),
                new Draft(QUESTION, "", CLAIMS),
                new Draft(QUESTION, SOLUTION, CLAIMS + "{}"),
                new Draft(QUESTION, SOLUTION, CLAIMS.replace("\"line\":1", "\"line\":1,\"line\":3")),
                new Draft(QUESTION, SOLUTION, CLAIMS.replace("Demo.one", "Demo.two'")),
                new Draft(QUESTION, SOLUTION.replace("1 = 1", "2 = 2"), CLAIMS),
                new Draft(QUESTION.replace("Demo.one", "Demo.two'"), SOLUTION, CLAIMS)
        }) assertEquals("", StudioProofRevisionIndex.build(invalid, null, BEFORE, AFTER));
    }

    @Test void evenIncompleteCurrentFilesReserveTheirNames() {
        for (var current : new Draft[]{new Draft(FIRST, ""), new Draft("", FIRST),
                new Draft("", "", "[{\"target\":\"Demo.one\"}]")}) {
            var index = StudioProofRevisionIndex.build(PRIOR, current, BEFORE, AFTER);
            assertEquals(2, index.lines().count());
            assertFalse(index.contains("Demo.one"));
            assertTrue(index.contains("Demo.two'"));
        }
        assertEquals("", StudioProofRevisionIndex.build(PRIOR, PRIOR, BEFORE, AFTER));
    }

    @Test void keepsEveryMatchingClaimEvenWhenTheyShareOneLine() {
        var challenge = new StringBuilder();
        var solution = new StringBuilder();
        var claims = JsonNodeFactory.instance.arrayNode();
        for (int i = 1; i <= 2_001; i++) {
            String statement = "theorem claim" + i + " : 1 = 1 := by ";
            challenge.append(statement).append("sorry\n");
            solution.append(statement).append("rfl\n");
            claims.addObject().put("line", 1).put("statement", "First").put("target", "claim" + i)
                    .put("premises", "none").put("evidenceLine", 2);
        }
        var prior = new Draft(challenge.toString(), solution.toString(), claims.toString());
        String index = StudioProofRevisionIndex.build(prior, null, BEFORE, AFTER);
        assertEquals(2_002, index.lines().count());
        assertTrue(index.contains("2001\tclaim2001\t1\t6\t2\t5\t"));
    }

    @Test void indexesOnlyTheImmediatelyPreviousEditionWithoutChangingDrafts(@TempDir Path home) throws Exception {
        var book = new Notebook(home, home.resolve("profile"));
        var card = book.topics().add("Reflexivity", "Does every natural number equal itself?");
        String id = book.startReviewed(card, "", 1).id();
        book.saveDraft(id, 0, "Numbers", BEFORE);
        var previous = Stage.revisionOf(book, id);
        book.saveDraft(id, 1, "Numbers", AFTER);
        var revision = Stage.revisionOf(book, id);
        var current = new Draft(FIRST + "sorry", FIRST + "rfl");
        try (var work = PaperWorkspace.open(home, "body", "", () -> true)) {
            work.restore(current);
            String help = StudioProofRevision.restore(work, PRIOR, current, book, id, revision);
            assertTrue(help.contains("previous/locations.tsv"));
            assertTrue(help.contains("previous/lean/Challenge.lean"));
            assertTrue(help.contains("对照本版全文"));
            assertFalse(help.contains("secret premise"));
            String index = read(work.tools(), "previous/locations.tsv");
            assertEquals(StudioProofRevisionIndex.build(PRIOR, current, BEFORE, AFTER), index);
            String[] row = index.lines().skip(1).findFirst().orElseThrow().split("\t");
            var args = JsonNodeFactory.instance.objectNode();
            var reads = args.putArray("reads");
            reads.addObject().put("path", "previous/lean/Challenge.lean")
                    .put("offset", Integer.parseInt(row[6])).put("length", Integer.parseInt(row[7]));
            reads.addObject().put("path", "previous/lean/Solution.lean")
                    .put("offset", Integer.parseInt(row[8])).put("length", Integer.parseInt(row[9]));
            var pages = AutomationBridge.JSON.readTree(work.tools().call("both", "read_files", args));
            assertEquals(SECOND + "sorry\r\n", pages.get(0).asText());
            assertEquals(SECOND + "rfl\n", pages.get(1).asText());
            assertEquals(current, work.draft());
            assertEquals(SOLUTION, read(work.tools(), "previous/lean/Solution.lean"));
        }
        try (var work = PaperWorkspace.open(home, "body", "", () -> true)) {
            String help = StudioProofRevision.restore(work, PRIOR, null, book, id, revision);
            assertTrue(help.contains("previous/locations.tsv"));
            assertFalse(help.contains("previous/lean/"));
            assertTrue(read(work.tools(), "previous/locations.tsv").contains("Demo.one"));
            assertEquals(PRIOR, work.draft());
        }
        try (var work = PaperWorkspace.open(home, "body", "", () -> true)) {
            String help = StudioProofRevision.restore(work, PRIOR, null, book, id, previous);
            assertFalse(help.contains("previous/locations.tsv"));
            assertTrue(read(work.tools(), "previous/locations.tsv").contains("无法访问"));
        }
    }

    private static String read(ResearchTools tools, String path) throws Exception {
        return tools.call(UUID.randomUUID().toString(), "read_file",
                JsonNodeFactory.instance.objectNode().put("path", path));
    }
}
