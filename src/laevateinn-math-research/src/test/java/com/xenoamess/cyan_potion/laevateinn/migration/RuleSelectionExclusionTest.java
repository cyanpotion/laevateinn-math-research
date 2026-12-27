package com.xenoamess.cyan_potion.laevateinn.migration;

import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class RuleSelectionExclusionTest {
    @TempDir Path root;

    @Test void localRulePathAndApprovalsAreNotResearchEvidence() throws Exception {
        Path profile = root.resolve("player");
        Path library = Files.createDirectory(root.resolve("本机规范"));
        Files.writeString(library.resolve("README.md"), "Check the citations.\nLocal notes.\n");
        var rules = new RuleSelection(root, profile);
        rules.choosePrivate(library);
        rules.approve(rules.preview("README.md", "1"));
        Path selection = profile.resolve("rules/selection.json");
        var status = rules.status();

        Path workspace = root.resolve("old");
        Path paper = Files.createDirectories(workspace.resolve("papers/entry"));
        Files.writeString(paper.resolve("main.tex"), "Trees");
        Path research = Files.createDirectory(paper.resolve("research"));
        Path folder = Files.createDirectory(research.resolve("Rules"));
        Files.writeString(folder.resolve("SELECTION.json"), "incomplete");
        Files.writeString(folder.resolve("results.csv"), "n,count\n1,2\n");
        Files.writeString(research.resolve("selection.json"), "{\"revision\":1,\"approvals\":{}}");
        Files.copy(selection, research.resolve("notes.json"));

        var candidate = LegacyPreview.scan(workspace).papers().getFirst();
        assertTrue(candidate.issues().contains(LegacyPreview.Issue.PRIVATE_OMITTED));
        assertEquals(List.of("main.tex", "research/Rules/results.csv", "research/selection.json"),
                candidate.items().stream().map(LegacyPreview.Item::path).sorted().toList());
        byte[] data = Files.readAllBytes(selection);
        var error = assertThrows(IOException.class, () -> new CollectionHistory.CredentialCheck().accept(data, data.length));
        assertEquals(CollectionMigration.PRIVATE, error.getMessage());
        assertEquals(status, rules.status());
    }
}
