package com.xenoamess.cyan_potion.laevateinn.researchagent;

import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class PrivateResearchPromptTest {
    @TempDir Path root;

    @Test void onlyApprovedTextAndAnAnonymousSourceReachTheTransport() throws IOException {
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"common":[],"steps":{"0":["internal.md"],"1":["internal.md"]}}
                """);
        String excerpt = "Check the boundary cases.";
        Files.writeString(root.resolve("internal.md"), "Unshared notes\n" + excerpt);
        var loader = RuleLoader.privateLibrary(root, Map.of("internal.md", List.of(excerpt)));
        for (int step : List.of(0, 1)) {
            var snapshot = loader.snapshot(step, RuleLoader.Role.COORDINATOR);
            var prompt = ResearchPrompt.prepare(loader, step, true);
            var text = prompt.instructions();
            assertTrue(text.endsWith(snapshot.text()) && text.contains(excerpt));
            assertTrue(text.contains("已核准摘录") && text.contains("必须使用 web_search"));
            for (String hidden : List.of(root.toString(), "math_research_public", "internal.md", "rules.json",
                    "Unshared notes", "SHA-256", snapshot.digest())) assertFalse(text.contains(hidden));
            snapshot.hashes().values().forEach(hash -> assertFalse(text.contains(hash)));
            if (step == 0) assertTrue(prompt.header().isEmpty());
            else assertTrue(prompt.header().contains(snapshot.digest()) && prompt.header().contains("私人规范"));
        }
    }

    @Test void revisionAndFailureNoticesNeverSubstituteThePublicSource() throws IOException {
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"common":[],"steps":{"3":["restricted.md"]}}
                """);
        var file = Files.writeString(root.resolve("restricted.md"), "Reserved\nFirst rule\nSecond rule");
        var loader = RuleLoader.privateLibrary(root, Map.of("restricted.md", List.of("First rule")));
        var round = ResearchPrompt.prepareRound(loader, 3, false);
        assertEquals("", round.revisionNotice(loader));
        var updated = RuleLoader.privateLibrary(root, Map.of("restricted.md", List.of("Second rule")));
        assertTrue(round.revisionNotice(updated).contains("私人规范有新版"));
        Files.delete(file);
        var failure = assertThrows(IOException.class, () -> ResearchPrompt.prepare(loader, 3, false));
        String notice = round.revisionNotice(loader);
        assertTrue(notice.contains("无法核对"));
        assertTrue(failure.getMessage().contains("核准"));
        for (String hidden : List.of(root.toString(), "restricted.md", "math_research_public", "公共规范")) {
            assertFalse(failure.getMessage().contains(hidden) || notice.contains(hidden));
        }
    }
}
