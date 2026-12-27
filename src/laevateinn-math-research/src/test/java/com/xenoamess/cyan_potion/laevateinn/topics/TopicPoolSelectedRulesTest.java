package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader.Role.COORDINATOR;
import static org.junit.jupiter.api.Assertions.*;

class TopicPoolSelectedRulesTest {
    private static final String REVIEW = "docs/research/TOPIC_REVIEW.md";
    private static final String TOOL = "analysis/review_topics.py";
    private static final String RESPONSE = """
            {"cutoff":"2025-01-01","candidates":[
              {"title":"Tree paths","question":"How many endpoints?","source":"https://example.invalid/test",
               "field":"graphs","confidence":"中","decision":"未入选","reason":"需复核","overlap":"clear",
               "points":[4,4,4,4,4,4,4,4],"condition":"检查推广","evidence":"第 2 节"}]}
            """;
    @TempDir Path root;
    private Path bundled, library, profile;
    private RuleLoader loader;
    private RuleSelection selection;
    private TopicPool pool;

    @BeforeEach void chooseSyntheticLibrary() throws IOException {
        var home = root.resolve("game");
        bundled = home.resolve("math_research_public");
        library = root.resolve("synthetic-private");
        profile = root.resolve("profile");
        for (Path source : List.of(bundled, library)) {
            Files.createDirectories(source.resolve("docs/research"));
            Files.createDirectories(source.resolve("analysis"));
            Files.copy(Path.of("math_research_public", TOOL), source.resolve(TOOL));
            Files.writeString(source.resolve(REVIEW), "Review guide\nVerify each score.");
            Files.writeString(source.resolve("MEMORY.md"), "Local marker\nCheck evidence.");
            Files.writeString(source.resolve("rules.json"), """
                    {"format":1,"name":"math_research_public","common":["MEMORY.md"],
                     "steps":{"0":["docs/research/TOPIC_REVIEW.md","analysis/review_topics.py"]}}
                    """);
        }
        loader = RuleLoader.selected(home, profile);
        pool = new TopicPool(profile, bundled, loader);
        selection = new RuleSelection(home, profile);
        selection.choosePrivate(library);
        for (String file : List.of("MEMORY.md", REVIEW)) selection.approve(selection.preview(file, "2"));
    }

    private TopicDraw plan(TopicDraw.PinnedSearch search) throws IOException {
        return new TopicDraw(pool, UUID.randomUUID(), root.resolve("shelf"), 10, "graphs",
                Map.of(), List::of, () -> true, search, 1);
    }

    private TopicDraw.Result draw(TopicDraw.PinnedSearch search) throws IOException {
        var draw = plan(search);
        return draw.run(draw.preview(), ignored -> {});
    }

    @Test void switchingSourcesAfterThePreviewStopsBeforeReservingASearch() throws Exception {
        var draw = plan((request, digest) -> fail("private consent cannot authorize bundled rules"));
        assertTrue(draw.usesPrivateRules());
        assertFalse(draw.preview().contains(loader.selectionRevision()));
        selection.useBundled();
        var result = draw.run(draw.preview(), ignored -> {});
        assertTrue(result.message().contains("重新预览"), result.message());
        assertTrue(Files.notExists(profile.resolve("topics/pool.json")));
        assertFalse(plan((request, digest) -> fail("preview only")).usesPrivateRules());
    }

    @Test void changedPrivateManifestInvalidatesThePreviewEvenWithoutASettingsChange() throws Exception {
        var draw = plan((request, digest) -> fail("an updated manifest requires fresh consent"));
        var revision = loader.selectionRevision();
        Files.writeString(library.resolve("rules.json"), "\n", StandardOpenOption.APPEND);
        assertEquals(revision, loader.selectionRevision());
        var result = draw.run(draw.preview(), ignored -> {});
        assertTrue(result.message().contains("重新预览"), result.message());
        assertTrue(Files.notExists(profile.resolve("topics/pool.json")));
    }

    @Test void reservationUsesTheApprovedPrivateSnapshotWhileTheBundledToolScores() throws Exception {
        var selected = loader.scoringSnapshot(0, COORDINATOR);
        assertTrue(selected.privateSource());
        assertNotEquals(new RuleLoader(bundled).snapshot(0, COORDINATOR).digest(), selected.digest());
        var result = draw((request, digest) -> {
            assertEquals(selected.digest(), digest);
            assertFalse(request.contains(digest) || request.contains("synthetic-private") || request.contains("Local marker"));
            var saved = new JsonMapper().readTree(Files.readString(profile.resolve("topics/pool.json")));
            var draw = saved.path("draws").properties().iterator().next().getValue();
            assertEquals(digest, draw.path("turns").get(0).path("rules").textValue());
            return RESPONSE;
        });
        assertEquals(1, result.batch().cards().size(), result.message());
        assertEquals("B", result.batch().cards().getFirst().grade());
    }

    @ParameterizedTest
    @ValueSource(strings = {REVIEW, TOOL})
    void mismatchedDependencyBlocksSearchAndDirectReviewEvenWithApprovedText(String file) throws Exception {
        Files.writeString(library.resolve(file), "\n", StandardOpenOption.APPEND);
        if (file.equals(REVIEW)) selection.approve(selection.preview(file, "2"));
        assertTrue(loader.snapshot(0, COORDINATOR).privateSource());
        var failure = assertThrows(IOException.class, pool::prepareDraw);
        assertFalse(failure.getMessage().contains("synthetic-private"));
        assertThrows(IOException.class, () -> pool.accept(10, "graphs", List.of(), RESPONSE));
        assertTrue(Files.notExists(profile.resolve("topics/pool.json")));
    }

    @Test void matchingEditedScriptsCannotBypassTheBundledScorerPin() throws Exception {
        for (Path source : List.of(bundled, library)) {
            Files.writeString(source.resolve(TOOL), "# synthetic change\n", StandardOpenOption.APPEND);
        }
        assertTrue(loader.scoringSnapshot(0, COORDINATOR).privateSource());
        assertThrows(IOException.class, pool::prepareDraw);
        assertTrue(Files.notExists(profile.resolve("topics/pool.json")));
    }

    @Test void changingSourceDuringSearchCannotAdmitTheOldResponse() throws Exception {
        var result = draw((request, digest) -> {
            selection.useBundled();
            return RESPONSE;
        });
        assertTrue(result.message().contains("已停止"), result.message());
        assertTrue(pool.batches().isEmpty());
        assertTrue(pool.cards().isEmpty());
        assertEquals(new RuleLoader(bundled).snapshot(0, COORDINATOR).digest(), pool.prepareDraw());
    }
}
