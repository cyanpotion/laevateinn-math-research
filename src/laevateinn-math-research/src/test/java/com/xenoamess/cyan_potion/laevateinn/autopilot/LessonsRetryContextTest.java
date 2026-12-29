package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LessonsRetryContextTest {
    private static final String FAILURE = "请按本轮经验绑定码重新整理本篇经验。";
    private final LessonsStage stage = new LessonsStage();

    private ResearchRun retry(String rules, String issue, int local) {
        var request = ResearchRun.start("paper", 7).dispatch("v1", rules);
        var report = new StepReport("v1", "隐藏的上轮原文。", StepReport.Meaning.COMPLETE, "上轮原文",
                List.of("未核实的模型缺口", issue), List.of(), local);
        return request.finish(request.pending().id(), report);
    }

    private String contract(ResearchRun request) throws Exception {
        return stage.format(new Stage.Context(null, null, null, request, 1, 70, request.pending().revision()), false);
    }

    @Test void thePreviousFieldAndNewPlayerInstructionReachTheCoordinatorSeparately() throws Exception {
        var loader = new RuleLoader(Path.of("math_research_public"));
        String rules = loader.snapshot(7, RuleLoader.Role.COORDINATOR).digest();
        var ready = retry(rules, FAILURE, 1).instruct("note", "请再检查单点情形。");
        var paper = new ResearchInstructions.Paper("paper", "v1", "Trees", "How many edges?",
                "A singleton tree has no edges.", "");
        var round = new ResearchInstructions(loader).prepare(ready, paper);
        var format = contract(ready.dispatch("v1", rules));
        assertTrue(format.contains(FAILURE));
        assertTrue(round.coordinator().input().contains("请再检查单点情形。"));
        assertFalse(format.contains("请再检查单点情形。"));
        String delivered = format + round.coordinator().input();
        assertFalse(delivered.contains("上轮原文") || delivered.contains("未核实的模型缺口"));
    }

    @Test void aRejectedLessonNamesTheFieldWithoutRepeatingItsContents() throws Exception {
        String body = "A singleton tree has no edges.";
        var data = JsonNodeFactory.instance.objectNode()
                .put("judgment", "起初忽略了空边集。").put("discovery", "单点树没有边。")
                .put("scope", "适用于有限树。").put("nextCheck", "先检查只有一个顶点时的计数。");
        var anchor = new LessonSubmission.Anchor(1, body);
        assertNull(LessonsStage.noteIssue(data, body, anchor, List.of()));
        for (String field : LessonSubmission.NOTES) {
            var rejected = data.deepCopy().put(field, "项目资金来自某大学的基金");
            String issue = LessonsStage.noteIssue(rejected, body, anchor, List.of());
            assertNotNull(issue);
            assertTrue(issue.contains("data." + field));
            String contract = contract(retry("rules", issue, 1).dispatch("v1", "rules"));
            assertTrue(contract.contains(issue));
            assertFalse(contract.contains("项目资金") || contract.contains("大学的基金"));
        }
    }

    @Test void neverCopyAnUnverifiedGapOrUseAStaleDiagnosis() throws Exception {
        for (var next : List.of(retry("rules", FAILURE, 0).dispatch("v1", "rules"),
                retry("rules", FAILURE + "private", 1).dispatch("v1", "rules"),
                retry("rules", FAILURE, 1).dispatch("v2", "rules"),
                retry("rules", FAILURE, 1).dispatch("v1", "changed"))) {
            assertEquals(stage.format(false), contract(next));
        }
    }
}
