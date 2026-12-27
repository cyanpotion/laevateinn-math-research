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
                {"format":1,"common":[],"steps":{"0":["internal.md"],"1":["internal.md"],"2":["internal.md"]}}
                """);
        String excerpt = "Check the boundary cases.";
        Files.writeString(root.resolve("internal.md"), "Unshared notes\n" + excerpt);
        var loader = RuleLoader.privateLibrary(root, Map.of("internal.md", List.of(excerpt)));
        for (int step : List.of(0, 1, 2)) {
            var snapshot = loader.snapshot(step, RuleLoader.Role.COORDINATOR);
            var prompt = ResearchPrompt.prepare(loader, step, true);
            var text = prompt.instructions();
            assertTrue(text.endsWith(snapshot.text()) && text.contains(excerpt));
            assertTrue(text.contains("已核准摘录") && text.contains("必须使用 web_search"));
            if (step == 2) {
                assertTrue(ResearchPrompt.requiresAdviceSearch(step));
                assertTrue(text.contains("只搜索公开刊名") && text.contains("私人资料或内部规则"));
                for (String hidden : List.of("JOURNAL_POOL.md", "数学期刊检索线索", "0095-8956", "0002-9327")) {
                    assertFalse(text.contains(hidden));
                }
            }
            for (String hidden : List.of(root.toString(), "math_research_public", "internal.md", "rules.json",
                    "Unshared notes", "SHA-256", snapshot.digest())) assertFalse(text.contains(hidden));
            snapshot.hashes().values().forEach(hash -> assertFalse(text.contains(hash)));
            if (step == 0) assertTrue(prompt.header().isEmpty());
            else assertTrue(prompt.header().contains(snapshot.digest()) && prompt.header().contains("私人规范"));
        }
    }

    @Test void journalSearchCannotPrepareARequestWithMissingStaleOrSensitiveConsent() throws IOException {
        Files.writeString(root.resolve("rules.json"), """
                {"format":1,"common":["general.md"],"steps":{"2":["docs/research/shortlist.md"]}}
                """);
        String common = "Check publication costs.";
        String journal = "Compare stated AI policies.";
        String privatePath = "C:/research-group/internal-review.pdf";
        Files.writeString(root.resolve("general.md"), "Internal memo\n" + common);
        var file = Files.createDirectories(root.resolve("docs/research")).resolve("shortlist.md");
        Files.writeString(file, privatePath + "\n" + journal);
        var partial = RuleLoader.privateLibrary(root, Map.of("general.md", List.of(common)));
        var sensitive = RuleLoader.privateLibrary(root, Map.of("general.md", List.of(common),
                "docs/research/shortlist.md", List.of(privatePath)));
        var approved = RuleLoader.privateLibrary(root, Map.of("general.md", List.of(common),
                "docs/research/shortlist.md", List.of(journal)));
        var prompt = ResearchPrompt.prepare(approved, 2, true);
        assertTrue(prompt.instructions().contains(common) && prompt.instructions().contains(journal));
        var hidden = List.of(root.toString(), root.toUri().toString(), "general.md", "shortlist.md",
                privatePath, "Internal memo", "Unapproved replacement", "math_research_public");
        assertTrue(hidden.stream().noneMatch(prompt.instructions()::contains));
        assertTrue(hidden.stream().noneMatch(prompt.header()::contains));
        Files.writeString(file, privatePath + "\nUnapproved replacement");
        for (var loader : List.of(partial, sensitive, approved)) {
            var failure = assertThrows(IOException.class, () -> ResearchPrompt.prepare(loader, 2, true));
            assertTrue(failure.getMessage().contains("核准"));
            assertTrue(hidden.stream().noneMatch(failure.getMessage()::contains));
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
