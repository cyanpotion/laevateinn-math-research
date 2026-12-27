package com.xenoamess.cyan_potion.laevateinn.rules;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader.Role.COORDINATOR;
import static org.junit.jupiter.api.Assertions.*;

class RuleUpdateEdgeTest {
    @TempDir Path root;

    private RuleLoader rules(String entry) throws IOException {
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"5":["%s"]}}
                """.formatted(entry));
        return new RuleLoader(root);
    }

    @Test void invalidRubricUpdatesAreRejectedBeforeTheNextRound() throws IOException {
        var loader = rules("docs/RESEARCH_REVIEW_V2.json");
        Path policy = Files.createDirectory(root.resolve("docs")).resolve("RESEARCH_REVIEW_V2.json");
        String valid = """
                {"schema_version":2,"rubric_version":"v2",
                 "foundation":[{"key":"a","label_zh":"甲","description_zh":"条件"},
                               {"key":"b","label_zh":"乙","description_zh":"结论"}],
                 "composite":[{"key":"c","label_zh":"总分","description_zh":"综合","weights":{"a":20,"b":80}}]}
                """;
        Files.writeString(policy, valid);
        var original = loader.snapshot(5, COORDINATOR);
        for (String invalid : List.of(valid.replace("\"v2\"", "true"), valid.replace("20,\"b\":80", "0,\"b\":100"))) {
            Files.writeString(policy, invalid);
            assertThrows(IOException.class, () -> loader.snapshot(5, COORDINATOR));
        }
        Files.writeString(policy, valid);
        assertEquals(original, loader.snapshot(5, COORDINATOR));
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void caseAliasesShareOneHistoryEntryAndEditsInvalidateTheReservedRound() throws IOException {
        var loader = rules("guide.md");
        Files.writeString(root.resolve("guide.md"), "[规则](docs/核查 Guide.md)\n[Rule](docs/核查 guide.md)");
        Path rule = Files.createDirectory(root.resolve("docs")).resolve("核查 Guide.md");
        Files.writeString(rule, "检查条件");
        var stamp = Files.getLastModifiedTime(rule);
        var before = loader.snapshot(5, COORDINATOR);
        RuleHistory.remember(root, 5, before);
        assertEquals(List.of("rules.json", "guide.md", "docs/核查 Guide.md"), before.paths());
        assertEquals(before.text().indexOf("检查条件"), before.text().lastIndexOf("检查条件"));

        Files.writeString(rule, "检查结论");
        Files.setLastModifiedTime(rule, stamp);
        assertThrows(IOException.class, () -> loader.requiringDigest(before.digest()).snapshot(5, COORDINATOR));
        assertTrue(loader.snapshot(5, COORDINATOR).text().contains("检查结论"));
        assertEquals(before.hashes(), RuleHistory.sources(root, 5, before.digest()).orElseThrow());
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void newDirectoryOverrideSupersedesLinksUsingDifferentCase() throws IOException {
        var loader = rules("docs/guide.md");
        var docs = Files.createDirectory(root.resolve("docs"));
        Files.writeString(docs.resolve("guide.md"), "[Instructions](agents.md)");
        Files.writeString(docs.resolve("AGENTS.md"), "原指令");
        var first = loader.snapshot(5, COORDINATOR);
        assertTrue(first.text().contains("原指令"));
        Files.writeString(docs.resolve("AGENTS.override.md"), "新指令");
        var updated = loader.snapshot(5, COORDINATOR);
        assertTrue(updated.text().contains("新指令"));
        assertFalse(updated.text().contains("原指令"));
        Files.writeString(docs.resolve("AGENTS.md"), "被覆盖的改动");
        assertEquals(updated, loader.snapshot(5, COORDINATOR));
    }

    @Test void similarlyNamedDocumentsAreNotDirectoryOverrides() throws IOException {
        var loader = rules("guide.md");
        Files.writeString(root.resolve("guide.md"), "[A](team-AGENTS.override.md)\n[B](team-AGENTS.md)");
        Files.writeString(root.resolve("team-AGENTS.override.md"), "其他说明");
        Files.writeString(root.resolve("team-AGENTS.md"), "附加要求");
        var current = loader.snapshot(5, COORDINATOR);
        assertTrue(current.text().contains("附加要求"));
        Files.writeString(root.resolve("team-AGENTS.md"), "本轮新增");
        assertThrows(IOException.class, () -> loader.requiringDigest(current.digest()).snapshot(5, COORDINATOR));
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void packageIndexIsStillAnIndexWhenReferencedByAnotherCase() throws IOException {
        var loader = rules("readme.md");
        Files.writeString(root.resolve("README.md"), "[Other task](unrelated.md)");
        assertTrue(loader.snapshot(5, COORDINATOR).text().contains("Other task"));
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void aliasesNeverGrantPrivateConsentForAnotherSpelling() throws IOException {
        rules("guide.md");
        Files.writeString(root.resolve("guide.md"), "Local\n[Check](GUIDE.md)");
        var privateRules = RuleLoader.privateLibrary(root, Map.of("guide.md", List.of("[Check](GUIDE.md)")));
        assertThrows(IOException.class, () -> privateRules.snapshot(5, COORDINATOR));
    }
}
