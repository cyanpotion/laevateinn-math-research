package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchPrompt;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleHistory;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleSelection;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StudioSelectedRulesTest {
    @TempDir Path temp;
    private Path home, profile, library;
    private RuleSelection selection;

    @BeforeEach void setup() throws IOException {
        home = Files.createDirectory(temp.resolve("game"));
        profile = temp.resolve("profile");
        library = Files.createDirectory(temp.resolve("unlisted-library"));
        selection = new RuleSelection(home, profile);
    }

    @Test void privateReportDoesNotLoadBundledManifestOrListSourcesFromEarlierRounds() throws IOException {
        var bundled = Files.createDirectory(home.resolve("math_research_public"));
        var manifest = Files.writeString(bundled.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["former.md"]}}
                """);
        Files.writeString(bundled.resolve("former.md"), "Public procedure");
        var loader = RuleLoader.selected(home, profile);
        var previous = loader.snapshot(1, RuleLoader.Role.COORDINATOR);
        RuleHistory.remember(profile, 1, previous);
        var sent = ResearchRun.start("paper", 1).dispatch("v1", previous.digest());
        var run = sent.finish(sent.pending().id(), StepReport.unverified("v1", "待核对"));
        Files.delete(manifest);

        Files.writeString(library.resolve("rules.json"), """
                {"format":1,"common":[],"steps":{"1":["local.md"],"2":["unrelated.md"]}}
                """);
        Files.writeString(library.resolve("local.md"), "Local notes\nCheck each premise.");
        selection.choosePrivate(library);
        selection.approve(selection.preview("local.md", "2"));
        var actual = loader.snapshot(1, RuleLoader.Role.COORDINATOR);
        String report = StudioRules.report(home, profile, run);
        assertTrue(report.contains("私人研究规范") && report.contains("已核准"));
        assertTrue(report.contains(actual.digest()) && report.contains("只比较整体版本"));
        for (String hidden : List.of("math_research_public", "former.md", "local.md", "unrelated.md",
                "Local notes", "Check each premise.", library.toString())) assertFalse(report.contains(hidden));

        selection.revoke("local.md");
        String revoked = StudioRules.report(home, profile, run);
        assertTrue(revoked.contains("未就绪") && revoked.contains("核准"));
        assertFalse(revoked.contains("公共") || revoked.contains("local.md") || revoked.contains(actual.digest()));
        selection.useBundled();
        assertTrue(StudioRules.report(home, profile, run).contains("math_research_public"));
    }

    @Test void scriptFingerprintDoesNotAuthorizePrivateExecution() throws IOException {
        Files.writeString(library.resolve("rules.json"), """
                {"format":1,"common":[],"steps":{"5":["checks.md","analysis/render_review_zh.py"]}}
                """);
        Files.writeString(library.resolve("checks.md"), "Reserved\nReview the evidence.");
        Files.writeString(Files.createDirectory(library.resolve("analysis")).resolve("render_review_zh.py"),
                "raise Exception('local-script')");
        selection.choosePrivate(library);
        selection.approve(selection.preview("checks.md", "2"));
        var report = StudioRules.report(home, profile, ResearchRun.start("paper", 5));
        assertTrue(report.contains("脚本摘要") && report.contains("内置评分器") && report.contains("未执行脚本"));
        assertFalse(report.contains("Python"));
        assertFalse(report.contains("render_review_zh") || report.contains("local-script") || report.contains("公共"));
    }

    @Test void disappearingLibraryDoesNotFallBackToInstalledRulesOrExposeTheDirectory() throws IOException {
        var bundled = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(bundled.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"1":["former.md"]}}
                """);
        Files.writeString(bundled.resolve("former.md"), "Public procedure");
        var loader = RuleLoader.selected(home, profile);
        selection.choosePrivate(library);
        Files.delete(library);
        String report = StudioRules.report(home, profile, ResearchRun.start("paper", 1));
        assertTrue(report.contains("未就绪") && report.contains("核准"));
        var failure = assertThrows(IOException.class, () -> ResearchPrompt.prepare(loader, 1, false));
        for (String hidden : List.of("math_research_public", "former.md", "公共", "unlisted-library")) {
            assertFalse(report.contains(hidden) || failure.getMessage().contains(hidden));
        }
    }

    @Test void privateAuditRequiresBothRolesWithoutShowingEitherSection() throws IOException {
        Files.writeString(library.resolve("rules.json"), """
                {"format":1,"common":[],
                 "steps":{"6":["REFERENCE_AUDIT_PROMPT.md","REFERENCE_AUDIT.md","REFERENCE_AUDIT_TEMPLATE.md"]},
                 "sections":{"6":{"use":"Coordinator","independent":"Blind"}}}
                """);
        String prompt = "REFERENCE_AUDIT_PROMPT.md";
        Files.writeString(library.resolve(prompt), "Reserved\n## Coordinator\nEdit\n## Blind\nReport");
        selection.choosePrivate(library);
        for (String name : List.of("REFERENCE_AUDIT.md", "REFERENCE_AUDIT_TEMPLATE.md")) {
            Files.writeString(library.resolve(name), "Reserved\nAudit the sources.");
            selection.approve(selection.preview(name, "2"));
        }
        var run = ResearchRun.start("paper", 6);
        selection.approve(selection.preview(prompt, "2-3"));
        assertTrue(StudioRules.report(home, profile, run).contains("未就绪"));
        selection.approve(selection.preview(prompt, "2-3,4-5"));
        String report = StudioRules.report(home, profile, run);
        assertTrue(report.contains("依赖版本一致"));
        assertFalse(report.contains("Coordinator") || report.contains("Blind") || report.contains(prompt));
    }
}
