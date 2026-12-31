package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioCustomDrawJourneyTest {
    @ParameterizedTest
    @ValueSource(ints = {1, 7, 10})
    void customAndPresetDrawsReopenWithTheSameReviewedBatch(int count, @TempDir Path home) throws Exception {
        var source = Path.of("math_research_public");
        var rules = home.resolve(source);
        for (String name : new RuleLoader(source).snapshot(0, RuleLoader.Role.COORDINATOR).paths()) {
            Files.createDirectories(rules.resolve(name).getParent());
            Files.copy(source.resolve(name), rules.resolve(name));
        }
        var profile = home.resolve("player");
        FullJourneyDraw.start(home, profile, "Leaves in labelled trees", "How many leaves has a labelled tree?",
                "https://example.org/trees", count);
        var reopened = new TopicPool(profile, rules);
        var batch = reopened.latestReveal().orElseThrow();
        assertEquals(List.of(batch), reopened.batches());
        assertEquals(count, batch.target());
        assertEquals(count, batch.cards().size());
        assertEquals("图论中的计数", batch.focus());
    }
}
