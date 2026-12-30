package com.xenoamess.cyan_potion.laevateinn.rules;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader.Role.COORDINATOR;
import static org.junit.jupiter.api.Assertions.*;

class RuleLoaderFreshnessTest {
    @TempDir Path root;

    @Test void unchangedSectionFollowsEditedDefinitionsOutsideItEvenWithTheSameTimestamp() throws IOException {
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"2":["start.md"]}}
                """);
        Files.writeString(root.resolve("start.md"), "[rule](guide.md#active)");
        String source = "## Active\n[read][rule]\n## Notes\n[rule]: Aa.md";
        Path guide = Files.writeString(root.resolve("guide.md"), source);
        var stamp = Files.getLastModifiedTime(guide);
        Files.writeString(root.resolve("Aa.md"), "first version");
        Files.writeString(root.resolve("BB.md"), "second version");
        var loader = new RuleLoader(root);
        var first = loader.snapshot(2, COORDINATOR);
        assertTrue(first.text().contains("first version"));

        // Same length and String.hashCode(), same visible section, different dependency.
        Files.writeString(guide, source.replace("Aa.md", "BB.md"));
        Files.setLastModifiedTime(guide, stamp);
        var current = loader.snapshot(2, COORDINATOR);
        assertEquals(List.of("rules.json", "start.md", "guide.md", "BB.md"), current.paths());
        assertTrue(current.text().contains("second version"));
        assertFalse(current.text().contains("first version"));
        assertThrows(IOException.class, () -> loader.requiringDigest(first.digest()).snapshot(2, COORDINATOR));
    }

    @Test void repeatedLoadsCheckBothLinkedFileIdentityAndPublicText() throws IOException {
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"2":["start.md"]}}
                """);
        Files.writeString(root.resolve("start.md"), "[rule](guide.md)");
        Path guide = Files.writeString(root.resolve("guide.md"), "password on file");
        var stamp = Files.getLastModifiedTime(guide);
        var loader = new RuleLoader(root);
        var first = loader.snapshot(2, COORDINATOR);
        Path alias = Files.createLink(root.resolve("alias.md"), guide);
        assertThrows(IOException.class, () -> loader.snapshot(2, COORDINATOR));
        Files.delete(alias);
        assertEquals(first, loader.snapshot(2, COORDINATOR));

        Files.writeString(guide, "password=example");
        Files.setLastModifiedTime(guide, stamp);
        var failure = assertThrows(IOException.class, () -> loader.snapshot(2, COORDINATOR));
        assertTrue(failure.getMessage().contains("疑似凭据"));
    }
}
