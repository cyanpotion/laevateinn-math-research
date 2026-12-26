package com.xenoamess.cyan_potion.laevateinn.rules;

import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader.Snapshot;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader.Role.COORDINATOR;
import static org.junit.jupiter.api.Assertions.*;

class RuleRevisionTest {
    @TempDir Path home;

    private RuleLoader library() throws IOException {
        Files.writeString(home.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"2":["source.md"]}}
                """);
        Files.writeString(home.resolve("source.md"), "[Check](guide.md#basis)");
        Files.writeString(home.resolve("guide.md"), "## Basis\nFirst version");
        return new RuleLoader(home);
    }

    @Test void oneChangeCanSettleButSwitchingBackCannotReuseAnOlderView() throws IOException {
        var loader = library();
        var first = loader.snapshot(2, COORDINATOR);
        Files.writeString(home.resolve("guide.md"), "## Basis\nSecond version");
        var second = loader.snapshot(2, COORDINATOR);
        var settled = List.of(first, second, second).iterator();
        assertEquals(second, loader.stable(settled::next));
        var changes = List.of(first, second, first).iterator();
        var error = assertThrows(IOException.class, () -> loader.stable(changes::next));
        assertTrue(error.getMessage().contains("混用不同版本"));
        assertTrue(error.getMessage().contains("guide.md"));
        assertFalse(error.getMessage().contains("First version"));
        assertFalse(error.getMessage().contains(home.toString()));
    }

    @Test void reservedRoundCannotSendAfterAnIndirectlyReferencedPolicyChangesInPlace() throws Exception {
        var loader = library();
        Files.writeString(home.resolve("guide.md"), """
                ## Basis
                [本轮量表][Policy  v2]
                ## Other
                [not for this step][unused]
                [policy v2]: docs/research/RESEARCH_REVIEW_V2.json
                [unused]: missing.md
                """);
        Path policy = Files.createDirectories(home.resolve("docs/research")).resolve("RESEARCH_REVIEW_V2.json");
        String first = """
                {"schema_version":2,"rubric_version":"v2",
                 "foundation":[{"key":"a","label_zh":"基础","description_zh":"旧说明"}],
                 "composite":[{"key":"b","label_zh":"综合","description_zh":"总分","weights":{"a":100}}]}
                """;
        Files.writeString(policy, first);
        var stamp = Files.getLastModifiedTime(policy);
        var assembly = new ResearchInstructions(loader);
        var ready = ResearchRun.start("p", 2);
        var material = new ResearchInstructions.Paper("p", "r", "Trees", "Path length?", "Local notes", "");
        var plan = assembly.planner(run -> material, (run, round) -> fail("Stale instructions reached sender"))
                .prepare(ready);
        var pending = ready.dispatch(plan.revision(), plan.rulesVersion());
        Files.writeString(policy, first.replace("旧说明", "新说明"));
        Files.setLastModifiedTime(policy, stamp);
        plan.worker().send(pending, "");

        var current = assembly.prepare(ready, material);
        assertNotEquals(plan.rulesVersion(), current.rules().digest());
        assertTrue(current.coordinator().instructions().contains("新说明"));
        assertFalse(current.coordinator().instructions().contains("旧说明"));
        assertFalse(current.rules().paths().contains("missing.md"));
        Files.delete(policy);
        assertThrows(IOException.class, () -> assembly.prepare(ready, material));
    }

    @Test void referencesInFencesAndInactiveDefinitionsNeverExtendTheAllowedScope() throws IOException {
        var loader = library();
        Files.writeString(home.resolve("guide.md"), """
                ## Basis
                [local][]
                [local]: definitions.md#basis
                [unused]: ../outside.md
                ~~~
                [sample][unused]
                ~~~
                """);
        Path definitions = home.resolve("definitions.md");
        Files.writeString(definitions, "## Basis\n[cycle](guide.md#basis)\n## Extra\nExcluded");
        var initial = loader.snapshot(2, COORDINATOR);
        assertTrue(initial.paths().contains("definitions.md"));
        assertFalse(initial.text().contains("Excluded"));
        Files.writeString(definitions, "## Basis\n[rule][bad]\n[bad]: ../outside.md");
        assertThrows(IOException.class, () -> loader.snapshot(2, COORDINATOR));
    }

    @Test void directoryReplacementWithIdenticalBytesRequiresANewLoad() throws IOException {
        Path root = Files.createDirectory(home.resolve("source"));
        var loader = new RuleLoader(root);
        var view = new Snapshot("text", "id", Map.of());
        loader.stable(() -> view);
        var error = assertThrows(IOException.class, () -> loader.stable(() -> {
            if (Files.notExists(home.resolve("old"))) {
                Files.move(root, home.resolve("old"));
                Files.createDirectory(root);
            }
            return view;
        }));
        assertTrue(error.getMessage().contains("目录发生变化"));
        assertFalse(error.getMessage().contains(home.toString()));
    }

    @Test void invalidatedLinkIdentifiesItsRelativeSourceButNeverEchoesItsUntrustedAnchor() throws IOException {
        var loader = library();
        var valid = loader.snapshot(2, COORDINATOR);
        Files.writeString(home.resolve("source.md"), "[Check](guide.md#C:/private/credentials)");
        var first = List.of(valid).iterator();
        var error = assertThrows(IOException.class, () -> loader.stable(
                () -> first.hasNext() ? first.next() : loader.snapshot(2, COORDINATOR)));
        String message = error.getMessage();
        assertTrue(message.contains("失效"));
        assertTrue(message.contains("guide.md"));
        assertTrue(message.contains("文档链接"));
        assertFalse(message.contains("private"));
        assertFalse(message.contains(home.toString()));
    }

    @Test void changedPrivateSourcesDoNotEchoPathsOrApprovedText() {
        var loader = RuleLoader.privateLibrary(home, Map.of());
        var first = new Snapshot("confidential", "id-1", Map.of("sensitive.md", "a"));
        var second = new Snapshot("secret", "id-2", Map.of("sensitive.md", "b"));
        var updates = List.of(first, second, first).iterator();
        String error = assertThrows(IOException.class, () -> loader.stable(updates::next)).getMessage();
        assertTrue(error.contains("重新核准"));
        assertFalse(error.contains("sensitive"));
        assertFalse(error.contains("secret"));
    }
}
