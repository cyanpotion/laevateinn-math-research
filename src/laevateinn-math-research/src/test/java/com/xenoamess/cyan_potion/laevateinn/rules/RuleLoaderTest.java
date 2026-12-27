package com.xenoamess.cyan_potion.laevateinn.rules;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader.Role.COORDINATOR;
import static com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader.Role.INDEPENDENT;
import static org.junit.jupiter.api.Assertions.*;

class RuleLoaderTest {
    private static final Path PUBLIC = Path.of("math_research_public");
    private static final String AUDIT = "docs/research/REFERENCE_AUDIT.md";
    private static final String TEMPLATE = "docs/research/REFERENCE_AUDIT_TEMPLATE.md";
    private static final String PROMPT = "docs/research/REFERENCE_AUDIT_PROMPT.md";
    private static final String POLICY = "docs/research/RESEARCH_REVIEW_V2.json";

    @TempDir Path root;

    @Test
    void realPackageSupportsAllStepsAndOptionalTasksWithoutRunningScripts() throws IOException {
        var loader = new RuleLoader(PUBLIC);
        for (int step = 0; step < 8; step++) {
            var snapshot = loader.snapshot(step, COORDINATOR);
            assertTrue(snapshot.paths().contains("rules.json"));
            assertFalse(snapshot.paths().contains("templates/author-card.example.json"));
            assertFalse(snapshot.paths().contains("docs/research/ZENODO_RELEASE_GUIDE.md"));
            assertTrue(snapshot.digest().matches("[a-f0-9]{64}"));
        }
        for (String task : List.of("publication_watch", "reproduction", "journal_delivery", "zenodo_preprint")) {
            assertFalse(loader.snapshot(task, COORDINATOR).text().isBlank());
        }
        var assessment = loader.snapshot(5, INDEPENDENT);
        assertTrue(assessment.paths().contains("analysis/render_review_zh.py"));
        assertFalse(assessment.text().contains("def research_indices"));
        assertThrows(UnsupportedOperationException.class, assessment.hashes()::clear);
        assertThrows(IOException.class, () -> loader.snapshot(8, COORDINATOR));
        assertThrows(IOException.class, () -> loader.snapshot("unknown", COORDINATOR));
    }

    @Test
    void publicDrawFollowsEachTopicGuideEvenWhenTheScorerAndTimestampsStayUnchanged() throws IOException {
        var original = new RuleLoader(PUBLIC).snapshot(0, COORDINATOR);
        for (String file : original.paths()) write(file, Files.readString(PUBLIC.resolve(file)));
        var loader = new RuleLoader(root);
        var before = loader.snapshot(0, COORDINATOR);
        String tool = "analysis/review_topics.py";
        assertTrue(before.paths().containsAll(List.of(tool, "papers/INDEX.md", "docs/research/Research_Scouting_Index.md")));
        assertFalse(before.text().contains("def rate("));
        for (String name : List.of("TOPIC_REVIEW.md", "TOPIC_SELECTION.md", "JOURNAL_POOL.md")) {
            String file = "docs/research/" + name;
            Path path = root.resolve(file);
            FileTime stamp = Files.getLastModifiedTime(path);
            String marker = "本次增加的核查项 " + name;
            write(file, Files.readString(path) + "\n" + marker);
            Files.setLastModifiedTime(path, stamp);
            var current = loader.snapshot(0, COORDINATOR);
            assertTrue(current.text().contains(marker));
            assertFalse(before.text().contains(marker));
            assertNotEquals(before.hashes().get(file), current.hashes().get(file));
            assertEquals(before.hashes().get(tool), current.hashes().get(tool));
            var reserved = loader.requiringDigest(before.digest());
            assertThrows(IOException.class, () -> reserved.snapshot(0, COORDINATOR));
            before = current;
        }
    }

    @Test
    void auditRolesGetDistinctSectionsOfSameVersionAndObserveUncommittedChanges() throws IOException {
        var original = new RuleLoader(PUBLIC).snapshot(6, COORDINATOR);
        for (String path : original.paths()) {
            write(path, Files.readString(PUBLIC.resolve(path)));
        }
        var loader = new RuleLoader(root);
        var coordinator = loader.snapshot(6, COORDINATOR);
        var independent = loader.snapshot(6, INDEPENDENT);
        assertEquals(coordinator.digest(), independent.digest());
        assertTrue(coordinator.text().contains("### 自动修订完整提示词"));
        assertFalse(coordinator.text().contains("## 仅核验"));
        assertTrue(independent.text().contains("## 仅核验"));
        assertFalse(independent.text().contains("自动修订并复核至通过"));
        assertFalse(independent.text().contains("直接修正所有可解决的问题"));
        FileTime old = Files.getLastModifiedTime(root.resolve(TEMPLATE));
        Files.writeString(root.resolve(TEMPLATE), "请登记定理号");
        Files.setLastModifiedTime(root.resolve(TEMPLATE), old);
        var updated = loader.snapshot(6, INDEPENDENT);
        assertNotEquals(independent.digest(), updated.digest());
        assertTrue(updated.text().contains("请登记定理号"));
        assertFalse(independent.text().contains("请登记定理号"));
        assertTrue(loader.snapshot(6, COORDINATOR).text().contains("请登记定理号"));
        write(PROMPT, "## 自动修订并复核至通过\nA\n## 仅核验\nB\n## 仅核验\nC");
        assertThrows(IOException.class, () -> loader.snapshot(6, INDEPENDENT));
        write(PROMPT, "[仅核验](#仅核验)\n## 自动修订并复核至通过\nA\n```\n## 仅核验\nB\n```");
        assertThrows(IOException.class, () -> loader.snapshot(6, INDEPENDENT));
    }

    @Test
    void readsOnlyActiveDependenciesAndResolvesCyclesAnchorsAndOverrides() throws IOException {
        manifest("docs/start.md");
        write("AGENTS.md", "ignored");
        write("AGENTS.override.md", "override");
        write("docs/AGENTS.md", "nested");
        write("docs/start.md", "[definition](other.md#definition)\n[web](https://example.invalid)");
        write("docs/other.md", "## Definition\n[back](start.md)\n## Unrelated\n[ignore](unused.md)");
        var loader = new RuleLoader(root);
        var view = loader.snapshot(2, COORDINATOR);
        assertTrue(view.text().contains("override"));
        assertTrue(view.text().contains("nested"));
        assertFalse(view.text().contains("ignored"));
        assertTrue(view.text().contains("## Definition"));
        assertFalse(view.text().contains("## Unrelated"));
        write("docs/unrelated.md", "changed");
        assertEquals(view, loader.snapshot(2, COORDINATOR));
        write("docs/other.md", "## Renamed\nDefinition");
        assertThrows(IOException.class, () -> loader.snapshot(2, COORDINATOR));
    }

    @Test
    void rejectsUnsupportedFormatsInvalidWeightsAndUnsafeDirectOrLinkedPaths() throws IOException {
        var loader = new RuleLoader(root);
        manifest("docs/x.md");
        write("docs/x.md", "valid");
        String original = Files.readString(root.resolve("rules.json"));
        write("rules.json", original.replace("\"format\":1", "\"format\":1,\"required\":[\"new-feature\"]"));
        assertThrows(IOException.class, () -> loader.snapshot(2, COORDINATOR));
        write("rules.json", original.replace("\"format\":1", "\"format\":2"));
        assertThrows(IOException.class, () -> loader.snapshot(2, COORDINATOR));
        for (String invalid : List.of("../x.md", "C:/x.md", "/x.md", "docs/../x.md", "docs/research/AUTHOR_PROFILE.md",
                "docs/research/acknowledgments.tex", "templates/author-card.example.json", "analysis/unknown.py")) {
            manifest(invalid);
            assertThrows(IOException.class, () -> loader.snapshot(2, COORDINATOR));
        }
        manifest("docs/x.md");
        write("docs/x.md", "[forbidden](research/author_profile.md)");
        assertThrows(IOException.class, () -> loader.snapshot(2, COORDINATOR));
        manifest(POLICY);
        write(POLICY, Files.readString(PUBLIC.resolve(POLICY)).replace("\"correctness\": 30", "\"correctness\": 31"));
        assertThrows(IOException.class, () -> loader.snapshot(2, COORDINATOR));
    }

    @Test
    void privateManifestRequiresUnchangedApprovedExcerptsAndFiltersSensitiveData() throws IOException {
        manifest("docs/rule.md");
        write("docs/rule.md", "local-only\nCheck each proof.\nowner@example.invalid");
        var loader = RuleLoader.privateLibrary(root, Map.of("docs/rule.md", List.of("Check each proof.")));
        String text = loader.snapshot(2, COORDINATOR).text();
        assertTrue(text.contains("Check each proof."));
        assertFalse(text.contains("local-only"));
        assertFalse(text.contains("owner"));
        assertThrows(IOException.class, () -> RuleLoader.privateLibrary(root, Map.of()).snapshot(2, COORDINATOR));
        for (String sensitive : List.of("owner@example.invalid", "D:\\machine\\papers", "默认署名 甲", "API_KEY=123")) {
            write("docs/rule.md", "local-only\n" + sensitive);
            var blocked = RuleLoader.privateLibrary(root, Map.of("docs/rule.md", List.of(sensitive)));
            assertThrows(IOException.class, () -> blocked.snapshot(2, COORDINATOR));
        }
        assertThrows(IOException.class, () -> loader.snapshot(2, COORDINATOR));
    }

    @Test
    void legacyPrivateLibraryDoesNotFallBackToPublicOrShareOtherRole() throws IOException {
        String editing = "## 自动修订并复核至通过\nedit";
        String readonly = "## 仅核验\nreport";
        write(PROMPT, editing + "\n" + readonly);
        var approved = new java.util.LinkedHashMap<String, List<String>>();
        approved.put(PROMPT, List.of(editing, readonly));
        for (String path : List.of("AGENTS.md", "README.md", "MEMORY.md", AUDIT, TEMPLATE)) {
            write(path, "private\nperform checks");
            approved.put(path, List.of("perform checks"));
        }
        var loader = RuleLoader.privateLibrary(root, approved);
        assertTrue(loader.snapshot(6, INDEPENDENT).text().contains("report"));
        assertFalse(loader.snapshot(6, INDEPENDENT).text().contains("edit"));
        assertFalse(loader.snapshot(6, COORDINATOR).text().contains("private"));
        assertThrows(IOException.class, () -> new RuleLoader(root).snapshot(6, COORDINATOR));
        write("rules.json", "{");
        assertThrows(IOException.class, () -> loader.snapshot(6, COORDINATOR));
    }

    private void manifest(String file) throws IOException {
        write("rules.json", """
                {"format":1,"name":"math_research_public","common":[],"steps":{"2":["%s"]}}
                """.formatted(file));
    }

    private void write(String file, String data) throws IOException {
        Path target = root.resolve(file);
        Files.createDirectories(target.getParent());
        Files.writeString(target, data);
    }
}
