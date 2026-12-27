package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.rules.RuleHistory;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class StudioRuleHistoryTest {
    @TempDir Path home;

    private Path rules() throws Exception {
        var root = Files.createDirectories(home.resolve("math_research_public"));
        Files.writeString(root.resolve("rules.json"), """
            {"name":"math_research_public","format":1,"common":["shared.md"],"steps":{"1":["step.md"]}}
            """);
        Files.writeString(root.resolve("shared.md"), "Scope");
        Files.writeString(root.resolve("step.md"), "Private test body [before](old.md)");
        Files.writeString(root.resolve("old.md"), "Original instructions");
        return root;
    }

    private ResearchRun answered(String version) {
        var pending = ResearchRun.start("local", 1).dispatch("v1", version);
        return pending.finish(pending.pending().id(), StepReport.unverified("v1", "缺少证据"));
    }

    @Test void refusalDoesNotEraseTheMostRecentReplyAndHistoryIsUsedOnlyForComparison() throws Exception {
        Path root = rules();
        Path profile = home.resolve("profile");
        var loader = new RuleLoader(root);
        var old = loader.snapshot(1, RuleLoader.Role.COORDINATOR);
        RuleHistory.remember(profile, 1, old);
        var previous = answered(old.digest());
        assertTrue(StudioRules.report(home, profile, previous).contains("规范版本一致"));
        Files.writeString(root.resolve("step.md"), "Private test body [after](new.md)");
        Files.writeString(root.resolve("new.md"), "More private test body");
        var current = loader.snapshot(1, RuleLoader.Role.COORDINATOR);
        var pending = previous.dispatch("v1", current.digest());
        var refused = pending.reject(pending.pending().id(), "Transport");
        var report = StudioRules.report(home, profile, refused);
        assertTrue(report.contains("新增  new.md") && report.contains("修改  step.md"), report);
        assertTrue(report.contains("不再引用  old.md") && report.contains("第 1 组第 1 轮"));
        assertTrue(report.contains(old.digest().substring(0, 12)) && report.contains(current.digest()));
        assertFalse(report.contains("test body") || report.contains("Original instructions"));
        assertTrue(RuleHistory.sources(profile, 1, current.digest()).isEmpty());
    }

    @Test void oldUnavailableRecordsCannotInvalidateCurrentRulesOrBeDisplayedAsRawUserText() throws Exception {
        Path root = rules();
        var profile = home.resolve("empty");
        String missing = "b".repeat(64);
        var report = StudioRules.report(home, profile, answered(missing));
        assertTrue(report.contains("只能比较整体版本") && report.contains("规则包已就绪"));
        String unsafe = "../PRIVATE-PATH";
        var other = StudioRules.report(home, profile, answered(unsafe));
        assertFalse(other.contains(unsafe));
        assertTrue(other.contains("旧版摘要不可核对"));
        assertFalse(Files.exists(profile));
        Files.delete(root.resolve("shared.md"));
        assertTrue(StudioRules.report(home, profile, answered(missing)).contains("未就绪"));
    }
}
