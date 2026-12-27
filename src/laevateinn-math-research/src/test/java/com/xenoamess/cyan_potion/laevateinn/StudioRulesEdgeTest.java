package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.rules.RuleHistory;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

final class StudioRulesEdgeTest {
    @TempDir Path home;

    private ResearchRun answered(RuleLoader.Snapshot version) throws IOException {
        RuleHistory.remember(home.resolve("profile"), 1, version);
        var pending = ResearchRun.start("example", 1).dispatch("v1", version.digest());
        return pending.finish(pending.pending().id(), StepReport.unverified("v1", "待补"));
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void reopeningAfterRepairComparesTheSameSourcesEvenIfTheManifestChangedCase() throws IOException {
        Path root = Files.createDirectory(home.resolve("math_research_public"));
        Path manifest = Files.writeString(root.resolve("rules.json"), """
                {"name":"math_research_public","format":1,"common":[],"steps":{"1":["研究 Guide.md","Check.md"]}}
                """);
        Files.writeString(root.resolve("研究 Guide.md"), "Unchanged");
        Path check = Files.writeString(root.resolve("Check.md"), "Before");
        var old = new RuleLoader(root).snapshot(1, RuleLoader.Role.COORDINATOR);
        var run = answered(old);
        Path profile = home.resolve("profile");
        Files.writeString(manifest, """
                {"name":"math_research_public","format":1,"common":[],
                 "steps":{"1":["研究 guide.md","check.md"],"2":["研究 Guide.md","研究 GUIDE.md"]}}
                """);
        Files.delete(check);
        String unavailable = StudioRules.report(home, profile, run);
        assertTrue(unavailable.contains("未就绪") && unavailable.contains("check.md"), unavailable);
        assertTrue(unavailable.contains("研究记录 → 本步规范"));
        Files.writeString(check, "After");
        String repaired = StudioRules.report(home, profile, run);
        assertTrue(repaired.contains("原版本 " + old.digest().substring(0, 12)), repaired);
        assertTrue(repaired.contains("修改  check.md  " + old.hashes().get("Check.md").substring(0, 12)), repaired);
        assertFalse(repaired.contains("新增  ") || repaired.contains("不再引用  "), repaired);
        assertTrue(repaired.contains("研究 guide.md  ·  第 1、2 步入口"), repaired);
        assertFalse(repaired.contains("Before") || repaired.contains("After"));
    }

    @Test void corruptOfflineHistoryLeavesLiveRulesUsableAndIsRecheckedOnceRestored() throws IOException {
        Path root = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(root.resolve("rules.json"), """
                {"name":"math_research_public","format":1,"common":[],"steps":{"1":["entry.md"]}}
                """);
        Path entry = Files.writeString(root.resolve("entry.md"), "First");
        var old = new RuleLoader(root).snapshot(1, RuleLoader.Role.COORDINATOR);
        var run = answered(old);
        Path profile = home.resolve("profile");
        Path record = profile.resolve("rules-history").resolve(old.digest() + ".json");
        String valid = Files.readString(record);
        Files.writeString(entry, "Next");
        Files.writeString(record, "{\"hidden-history\":");
        String fallback = StudioRules.report(home, profile, run);
        assertTrue(fallback.contains("规则包已就绪") && fallback.contains("只能比较整体版本"), fallback);
        assertTrue(fallback.contains(old.digest().substring(0, 12)));
        assertFalse(fallback.contains("hidden-history"));
        assertEquals("{\"hidden-history\":", Files.readString(record));
        Files.writeString(record, valid);
        assertTrue(StudioRules.report(home, profile, run).contains("修改  entry.md"));
    }
}
