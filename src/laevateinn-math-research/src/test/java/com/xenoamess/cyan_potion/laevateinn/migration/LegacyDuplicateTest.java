package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.migration.LegacyImport.Status.CONFLICT;
import static com.xenoamess.cyan_potion.laevateinn.migration.LegacyImport.Status.READY;
import static com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview.Issue.DUPLICATE_ID;
import static org.junit.jupiter.api.Assertions.*;

class LegacyDuplicateTest {
    @TempDir Path home;

    private Path workspace() { return home.resolve("旧工作区"); }

    private Path put(String relative, String text) throws IOException {
        var path = workspace().resolve("papers").resolve(relative);
        Files.createDirectories(path.getParent());
        return Files.writeString(path, text);
    }

    private LegacyImport.Plan plan() throws IOException {
        return LegacyImport.plan(workspace(), new Notebook(home, home.resolve("profile")));
    }

    @Test void decomposedAccentsCannotBypassDuplicateIdOrTitleChecks() throws Exception {
        for (String folder : List.of("a", "b", "c", "d")) put(folder + "/main.md", "Manuscript " + folder);
        put("a/research/state.json", "{\"paper_id\":\"É-1\"}");
        put("b/research/state.json", "{\"paper_id\":\"e\u0301-1\"}");
        put("c/research/state.json", "{\"title\":\"Étude\"}");
        put("d/research/state.json", "{\"title\":\"e\u0301tude\"}");

        var plan = plan();
        assertEquals(List.of(CONFLICT, CONFLICT, READY, READY),
                plan.rows().stream().map(LegacyImport.Row::status).toList());
        assertThrows(IOException.class, () -> plan.select("1-4"));
        assertTrue(plan.rows().subList(2, 4).stream().allMatch(row -> row.detail().contains("同名")));
    }

    @Test void equivalentIdInTheIndexDoesNotProduceAMissingPaperOrRewriteHistory() throws Exception {
        put("local/main.md", "Synthetic manuscript");
        put("local/research/state.json", "{\"paper_id\":\"e\u0301-1\"}");
        var original = LegacyCopy.fingerprint(LegacyPreview.scan(workspace()).papers().getFirst());
        put("INDEX.md", "| paper_id | title |\n| --- | --- |\n| É-1 | Example |");

        var candidates = LegacyPreview.scan(workspace()).papers();
        assertEquals(1, candidates.size());
        var candidate = candidates.getFirst();
        assertTrue(candidate.indexed());
        assertEquals("e\u0301-1", candidate.paperId());
        assertEquals(original, LegacyCopy.prepare(workspace(), candidate).fingerprint());

        put("INDEX.md", """
                | paper_id | file |
                | --- | --- |
                | É-1 | [paper](./local/) |
                | e\u0301-1 | [source](./local/main.md) |
                """);
        assertEquals(candidates, LegacyPreview.scan(workspace()).papers());
    }

    @Test void repeatedLinkedIdsConflictEvenWithoutStateFilesAndNeverSupplyAnArchiveId() throws Exception {
        put("INDEX.md", """
                | paper_id | file |
                | --- | --- |
                | same | [text](./one/main.md) |
                | same | [other](./two/main.md) |
                """);
        put("one/main.md", "First");
        put("two/main.md", "Second");

        var papers = LegacyPreview.scan(workspace()).papers();
        assertEquals(2, papers.size());
        assertTrue(papers.stream().allMatch(p -> p.paperId().isEmpty() && p.issues().contains(DUPLICATE_ID)));
        assertTrue(plan().rows().stream().allMatch(row -> row.status() == CONFLICT));
    }
}
