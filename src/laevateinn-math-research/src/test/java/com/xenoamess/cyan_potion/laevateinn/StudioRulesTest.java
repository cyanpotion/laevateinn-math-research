package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

final class StudioRulesTest {
    @TempDir Path home;


    @Test void manifestLabelsRefreshWithoutCopyingOtherStepsOrPrivateHeaders() throws IOException {
        var root = Files.createDirectories(home.resolve("math_research_public"));
        var manifest = root.resolve("rules.json");
        String original = """
                {"name":"math_research_public","format":1,"common":["shared.md"],
                 "steps":{"1":["iteration.md"],"4":["iteration.md","other-private.md"],"5":["iteration.md"]}}
                """;
        Files.writeString(manifest, original);
        Files.writeString(root.resolve("shared.md"), "共同条款");
        Files.writeString(root.resolve("iteration.md"), "[依据](scope.md#private-heading)\n[补充](token-private.md)");
        Files.writeString(root.resolve("scope.md"), "## private-heading\nprivate content");
        Files.writeString(root.resolve("token-private.md"), "private supplement");
        Files.writeString(root.resolve("AGENTS.md"), "目录说明");
        String report = StudioRules.report(home, 1);
        assertTrue(report.contains("稿件用英文，报告语言可自行指定。"), report);
        assertTrue(report.contains("shared.md  ·  共享入口"), report);
        assertTrue(report.contains("AGENTS.md  ·  目录指令"), report);
        assertTrue(report.contains("iteration.md  ·  第 1、4、5 步入口"), report);
        assertTrue(report.contains("scope.md  ·  关联资料"), report);
        assertFalse(report.contains("private"), report);

        var modified = Files.getLastModifiedTime(manifest);
        Files.writeString(manifest, original.replace("\"4\":", "\"3\":"));
        Files.setLastModifiedTime(manifest, modified);
        assertTrue(StudioRules.report(home, 1).contains("iteration.md  ·  第 1、3、5 步入口"));
        String audit = StudioRules.report(home, 5);
        assertTrue(audit.contains("评分对照脚本未列入本步依赖"));
        assertTrue(audit.contains("analysis/render_review_zh.py"));
        assertTrue(audit.contains("同版须完成两轮独立审稿"));
        assertTrue(audit.contains("逐项复核评分差异，分数可以不同"));
        assertFalse(audit.contains("同分"));
        assertTrue(audit.contains("量表变动后先按新版复评"));
    }

    @Test void localFormalizationScopeDoesNotPinAToolchainOrRequirePublication() throws IOException {
        var root = Files.createDirectories(home.resolve("math_research_public"));
        Files.writeString(root.resolve("rules.json"), """
                {"name":"math_research_public","format":1,"common":[],"steps":{"4":["local.md"]}}
                """);
        Files.writeString(root.resolve("local.md"), "Public comparison procedure");
        String result = StudioRules.report(home, 4);
        assertTrue(result.contains("本篇锁定的 Lean 版本"));
        assertTrue(result.contains("官方核验未执行"));
        assertTrue(result.contains("无须公开预印本"));
        assertFalse(result.contains("内置评分器"));
    }

    @Test void allInstalledStepsReportTheActualRevisionAndRelativeSources() throws IOException {
        Path game = Files.isDirectory(Path.of("math_research_public")) ? Path.of(".") : Path.of("src/laevateinn-math-research");
        var loader = new RuleLoader(game.resolve("math_research_public"));
        for (int step = 0; step < 8; step++) {
            var snapshot = loader.snapshot(step, RuleLoader.Role.COORDINATOR);
            String report = StudioRules.report(game, step);
            assertTrue(report.contains("第 " + step + " 步"));
            assertTrue(report.contains("规则包已就绪"));
            assertTrue(report.contains("本步流程要求核对"));
            if (step == 3) assertTrue(report.contains("同刊估计达标或主线收束依据与风险"));
            assertTrue(report.contains(snapshot.digest()));
            snapshot.hashes().forEach((name, hash) -> assertTrue(report.contains(hash.substring(0, 12) + "  " + name)));
            assertEquals(step == 6, report.contains("独立复核者"));
            assertFalse(report.contains("ZENODO_RELEASE_GUIDE"));
            assertFalse(report.contains(Path.of(".").toRealPath().toString()));
            assertTrue(report.contains("未执行脚本"));
            assertFalse(report.contains("Python"));
            if (step == 0 || step == 5) assertTrue(report.contains("内置评分器"));
        }
    }

    @Test void changesAreReadImmediatelyWithoutEchoingTheDocumentOrRunningScripts() throws IOException {
        var root = Files.createDirectories(home.resolve("math_research_public"));
        Files.writeString(root.resolve("rules.json"), """
                {"name":"math_research_public","format":1,"common":[],
                 "steps":{"0":["topic.md","analysis/review_topics.py"]}}
                """);
        Files.createDirectory(root.resolve("analysis"));
        var script = root.resolve("analysis/review_topics.py");
        Files.writeString(script, "raise Exception('private-script')");
        var source = root.resolve("topic.md");
        Files.writeString(source, "# private-heading\nlocal-secret");
        var timestamp = Files.getLastModifiedTime(source);
        String first = StudioRules.report(home, 0);
        assertTrue(first.contains("analysis/review_topics.py"));
        assertTrue(first.contains("脚本摘要"));
        assertFalse(first.contains("private"));
        assertFalse(first.contains("local-secret"));
        Files.writeString(source, "# private-heading\nlocal-edited");
        Files.setLastModifiedTime(source, timestamp);
        assertNotEquals(first, StudioRules.report(home, 0));
        Files.delete(script);
        String missing = StudioRules.report(home, 0);
        assertTrue(missing.contains("未就绪"));
        assertTrue(missing.contains("analysis/review_topics.py"));
        assertFalse(missing.contains(home.toString()));
    }

    @Test void invalidRulesReportActionableFailuresWithoutPathsOrRawParserText() throws IOException {
        Path root = home.resolve("math_research_public");
        assertTrue(StudioRules.report(home, 8).contains("0 至 7"));
        String missing = StudioRules.report(home, 3);
        assertTrue(missing.contains("未就绪"));
        assertFalse(missing.contains(home.toString()));
        Files.createDirectories(root);
        Files.writeString(root.resolve("rules.json"), "{bad private-token");
        String invalid = StudioRules.report(home, 1);
        assertTrue(invalid.contains("rules.json"));
        assertFalse(invalid.contains("private-token"));
        Files.writeString(root.resolve("rules.json"), """
                {"name":"math_research_public","format":1,"common":[],"steps":{"1":["topic.md"]}}
                """);
        Files.writeString(root.resolve("topic.md"), "[anchor](guide.md#C:/Users/private)");
        Files.writeString(root.resolve("guide.md"), "# Guide\npublic");
        String heading = StudioRules.report(home, 1);
        assertTrue(heading.contains("章节"));
        assertTrue(heading.contains("guide.md"), heading);
        assertFalse(heading.contains("private"));
        Files.writeString(root.resolve("topic.md"), "[escape](../private.md)");
        String traversal = StudioRules.report(home, 1);
        assertTrue(traversal.contains("路径"));
        assertFalse(traversal.contains("private"));
    }

    @Test void identifiesBrokenMarkdownWithoutRevealingHeadingsOrSensitiveFilenames() throws IOException {
        var root = Files.createDirectories(home.resolve("math_research_public"));
        Files.createDirectories(root.resolve("docs"));
        Files.writeString(root.resolve("rules.json"), """
                {"name":"math_research_public","format":1,"common":[],"steps":{"1":["topic.md"]}}
                """);
        var topic = root.resolve("topic.md");
        Files.writeString(topic, "[See these rules](docs/guide.md#private-marker)");
        var guide = root.resolve("docs/guide.md");
        Files.writeString(guide, "## private-marker\nFirst\n## private-marker\nSecond");
        String duplicate = StudioRules.report(home, 1);
        assertTrue(duplicate.contains("docs/guide.md") && duplicate.contains("章节重复"), duplicate);
        assertFalse(duplicate.contains("private-marker"));
        assertFalse(duplicate.contains(home.toString()));
        Files.writeString(guide, "## private-marker\n~~~\nC:/Users/private");
        String fence = StudioRules.report(home, 1);
        assertTrue(fence.contains("docs/guide.md") && fence.contains("代码块"), fence);
        assertFalse(fence.contains("private"));
        Files.writeString(topic, "[See these rules](docs/password-private.md#missing)");
        Files.writeString(root.resolve("docs/password-private.md"), "No such section");
        String hidden = StudioRules.report(home, 1);
        assertTrue(hidden.contains("章节"), hidden);
        assertFalse(hidden.contains("private"), hidden);
    }

    @Test void auditAlsoChecksDependenciesUniqueToTheIndependentReviewer() throws IOException {
        var root = Files.createDirectories(home.resolve("math_research_public"));
        Files.writeString(root.resolve("rules.json"), """
                {"name":"math_research_public","format":1,"common":[],
                 "steps":{"6":["REFERENCE_AUDIT_PROMPT.md","REFERENCE_AUDIT.md","REFERENCE_AUDIT_TEMPLATE.md"]},
                 "sections":{"6":{"use":"Coordinator","independent":"Blind"}}}
                """);
        Files.writeString(root.resolve("REFERENCE_AUDIT_PROMPT.md"),
                "## Coordinator\nRepair\n## Blind\n[Check](missing.md)");
        Files.writeString(root.resolve("REFERENCE_AUDIT.md"), "Shared rules");
        Files.writeString(root.resolve("REFERENCE_AUDIT_TEMPLATE.md"), "Blank form");
        String result = StudioRules.report(home, 6);
        assertTrue(result.contains("未就绪"));
        assertTrue(result.contains("missing.md"));
        assertFalse(result.contains("依赖版本一致"));
    }

    @Test void directsRepairToTheSelectedEntryAndFollowsAReplacementImmediately() throws IOException {
        var root = Files.createDirectories(home.resolve("math_research_public"));
        var manifest = root.resolve("rules.json");
        Files.writeString(manifest, """
                {"name":"math_research_public","format":1,"common":[],"steps":{"1":["other.md"]}}
                """);
        String absent = StudioRules.report(home, 4);
        assertTrue(absent.contains("steps[\"4\"]") && absent.contains("本机形式化"), absent);
        assertTrue(absent.contains("非空") && absent.contains("本步规范"), absent);
        assertFalse(absent.contains("other.md"));
        Files.writeString(manifest, """
                {"name":"math_research_public","format":1,"common":[],"steps":{"4":["custom.md"]}}
                """);
        var source = root.resolve("custom.md");
        Files.writeString(source, "  \n");
        var empty = StudioRules.report(home, 4);
        assertTrue(empty.contains("custom.md") && empty.contains("正文"), empty);
        Files.writeString(source, "# Public\n[read](changes.md)");
        String broken = StudioRules.report(home, 4);
        assertTrue(broken.contains("changes.md") && broken.contains("链接"), broken);
        Files.writeString(root.resolve("changes.md"), "New rules");
        assertTrue(StudioRules.report(home, 4).contains("规则包已就绪"));
    }

    @Test void distinguishesMissingAuditRolesFromEmptyScriptsAndBrokenLinks() throws IOException {
        var root = Files.createDirectories(home.resolve("math_research_public"));
        Files.createDirectories(root.resolve("analysis"));
        Files.writeString(root.resolve("rules.json"), """
                {"name":"math_research_public","format":1,"common":[],
                 "steps":{"5":["analysis/render_review_zh.py"],
                          "6":["REFERENCE_AUDIT_PROMPT.md","REFERENCE_AUDIT.md","REFERENCE_AUDIT_TEMPLATE.md"]},
                 "sections":{"6":{"use":"private-heading","independent":"private-heading"}}}
                """);
        Files.writeString(root.resolve("analysis/render_review_zh.py"), "");
        var script = StudioRules.report(home, 5);
        assertTrue(script.contains("analysis/render_review_zh.py") && script.contains("脚本"), script);
        var audit = StudioRules.report(home, 6);
        assertTrue(audit.contains("sections[\"6\"]") && audit.contains("independent") && audit.contains("二级标题"), audit);
        assertFalse(audit.contains("private-heading"));
    }
}
