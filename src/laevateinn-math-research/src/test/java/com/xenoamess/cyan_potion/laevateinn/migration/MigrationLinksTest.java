package com.xenoamess.cyan_potion.laevateinn.migration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.xenoamess.cyan_potion.laevateinn.migration.LegacyPreview.Issue.LINK_OR_SPECIAL;
import static org.junit.jupiter.api.Assertions.*;

class MigrationLinksTest {
    @TempDir Path root;

    private void linked(String relative, String external, String content) throws IOException {
        Path file = root.resolve("workspace").resolve(relative);
        Files.createDirectories(file.getParent());
        Files.createLink(file, Files.writeString(root.resolve(external), content));
    }

    @Test void externalManuscriptAndIdentityCannotBecomeLegacyMaterial() throws IOException {
        linked("papers/a/main.tex", "other-project.tex", "Confidential draft");
        linked("papers/a/research/state.json", "other-state.json",
                "{\"paper_id\":\"unrelated\",\"title\":\"Confidential\"}");
        Path good = Files.createDirectories(root.resolve("workspace/papers/b"));
        Files.writeString(good.resolve("main.tex"), "Ordinary manuscript");
        var report = LegacyPreview.scan(root.resolve("workspace"));
        assertEquals(2, report.papers().size());
        var first = report.papers().getFirst();
        assertTrue(first.issues().contains(LINK_OR_SPECIAL));
        assertTrue(first.items().isEmpty());
        assertEquals("", first.paperId());
        assertFalse(report.toString().contains("Confidential"));
        var second = report.papers().getLast();
        assertEquals(List.of("main.tex"), second.items().stream().map(LegacyPreview.Item::path).toList());
        assertEquals("Confidential draft", Files.readString(root.resolve("other-project.tex")));
    }

    @Test void linkedIndexAndRegistryCannotInjectUnrelatedRecoveryTargets() throws IOException {
        linked("papers/INDEX.md", "external.md", "[secret](./private-entry/)");
        linked(".gitmodules", "external-modules", "path = papers/private-module");
        var report = LegacyPreview.scan(root.resolve("workspace"));
        assertTrue(report.issues().contains(LINK_OR_SPECIAL));
        assertTrue(report.papers().isEmpty());
    }
}
