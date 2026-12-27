package com.xenoamess.cyan_potion.laevateinn.review;

import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader.Role.INDEPENDENT;
import static org.junit.jupiter.api.Assertions.*;

@Isolated("Temporarily sets a legacy interpreter preference")
class ReviewScorerSelectionTest {
    private static final Path HOME = Path.of("").toAbsolutePath();
    private static final Path BUNDLED = HOME.resolve("math_research_public");
    private static final String RUBRIC = "docs/research/REVIEW_RUBRIC.md";

    private static ReviewScorer.Input input(String id) {
        return new ReviewScorer.Input("paper", "v1", id, "basis", Map.of(), Map.of(), null);
    }

    private static RuleSelection select(Path profile, Path library) throws IOException {
        for (String name : List.of(ReviewTool.POLICY, RUBRIC, ReviewTool.SCRIPT)) {
            Files.createDirectories(library.resolve(name).getParent());
            Files.copy(BUNDLED.resolve(name), library.resolve(name));
        }
        Files.writeString(library.resolve("rules.json"), """
                {"format":1,"common":["MEMORY.md"],"steps":{"5":[
                  "docs/research/REVIEW_RUBRIC.md","docs/research/RESEARCH_REVIEW_V2.json",
                  "analysis/render_review_zh.py"]}}
                """);
        Files.writeString(library.resolve("MEMORY.md"), "Local only\nCheck every lemma\nCheck all bounds\n");
        var choice = new RuleSelection(HOME, profile);
        choice.choosePrivate(library);
        choice.approve(choice.preview("MEMORY.md", "2"));
        choice.approve(choice.preview(RUBRIC, "1"));
        choice.approve(choice.preview(ReviewTool.POLICY, "1-3"));
        return choice;
    }

    @Test
    void existingScorerFollowsSelectionAndInvalidatesOldReceipts(@TempDir Path temp) throws IOException {
        Path profile = Files.createDirectory(temp.resolve("profile"));
        var scorer = new ReviewScorer(HOME, profile);
        var bundled = new ReviewScorer(BUNDLED);
        assertEquals(new RuleLoader(BUNDLED).snapshot(5, INDEPENDENT), scorer.snapshot());
        var original = bundled.evaluate(input("one"), null);
        assertTrue(scorer.isCurrent(original, "paper", "v1"));

        var choice = select(profile, temp.resolve("library"));
        var snapshot = scorer.snapshot();
        assertEquals(RuleLoader.selected(HOME, profile).scoringSnapshot(5, INDEPENDENT), snapshot);
        assertTrue(snapshot.text().contains("Check every lemma"));
        assertFalse(snapshot.text().contains("Local only"));
        assertEquals(snapshot.digest(), scorer.preflight());
        assertFalse(scorer.isCurrent(original, "paper", "v1"));
        var reviewed = scorer.evaluate(input("two"), original);
        assertEquals(snapshot.digest(), reviewed.rulesDigest());
        assertTrue(reviewed.summary().contains("复评上一冻结稿"));
        assertTrue(scorer.isCurrent(reviewed, "paper", "v1"));

        choice.approve(choice.preview("MEMORY.md", "3"));
        assertFalse(scorer.isCurrent(reviewed, "paper", "v1"));
        choice.revoke("MEMORY.md");
        assertThrows(IOException.class, scorer::snapshot);
        choice.useBundled();
        assertTrue(scorer.isCurrent(original, "paper", "v1"));
        assertFalse(scorer.isCurrent(reviewed, "paper", "v1"));
    }

    @Test
    void approvedPrivateRulesCanPreflightAndScoreWithoutAnInterpreter(@TempDir Path temp) throws IOException {
        Path profile = Files.createDirectory(temp.resolve("profile"));
        select(profile, temp.resolve("library"));
        var scorer = new ReviewScorer(HOME, profile);
        var first = scorer.evaluate(input("one"), null);
        String old = System.setProperty("laevateinn.python", temp.resolve("missing").toString());
        try {
            assertEquals(first.rulesDigest(), scorer.snapshot().digest());
            assertTrue(scorer.isCurrent(first, "paper", "v1"));
            assertEquals(first.rulesDigest(), scorer.preflight());
            assertEquals(first.scores(), scorer.evaluate(input("two"), first).scores());
        } finally {
            if (old == null) System.clearProperty("laevateinn.python");
            else System.setProperty("laevateinn.python", old);
        }
    }

    @Test
    void changedWeightsOrScriptBlockEveryScoringEntryPoint(@TempDir Path temp) throws IOException {
        Path profile = Files.createDirectory(temp.resolve("profile"));
        Path library = temp.resolve("library");
        var choice = select(profile, library);
        var scorer = new ReviewScorer(HOME, profile);
        var first = scorer.evaluate(input("one"), null);
        Path policy = library.resolve(ReviewTool.POLICY);
        String original = Files.readString(policy);
        Files.writeString(policy, original.replace("\"novelty\": 55", "\"novelty\": 54")
                .replace("\"depth\": 45", "\"depth\": 46"));
        choice.approve(choice.preview(ReviewTool.POLICY, "1-3"));
        assertBlocked(profile, scorer, first);

        Files.writeString(policy, original);
        choice.approve(choice.preview(ReviewTool.POLICY, "1-3"));
        assertEquals(first.rulesDigest(), scorer.preflight());
        Files.writeString(library.resolve(ReviewTool.SCRIPT), "# unapproved tool version\n");
        assertBlocked(profile, scorer, first);
    }

    private static void assertBlocked(Path profile, ReviewScorer scorer, ReviewScorer.Result first) throws IOException {
        // The text is valid and approved. Only compatibility with the bundled calculator should fail.
        RuleLoader.selected(HOME, profile).snapshot(5, INDEPENDENT);
        assertThrows(IOException.class, scorer::snapshot);
        assertThrows(IOException.class, scorer::preflight);
        assertThrows(IOException.class, () -> scorer.evaluate(input("two"), first));
        assertThrows(IOException.class, () -> scorer.isCurrent(first, "paper", "v1"));
    }
}
