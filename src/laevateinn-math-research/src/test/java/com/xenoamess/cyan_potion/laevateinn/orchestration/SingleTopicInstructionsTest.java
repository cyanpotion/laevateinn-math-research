package com.xenoamess.cyan_potion.laevateinn.orchestration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Batch;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SingleTopicInstructionsTest {
    private static final Path PUBLIC = Path.of("math_research_public");
    private static final ObjectMapper JSON = new ObjectMapper();
    private final ResearchInstructions instructions = new ResearchInstructions(new RuleLoader(PUBLIC));

    @Test void singlePlaceKeepsTheApprovedFieldAndTheFullCandidateArray(@TempDir Path profile) throws Exception {
        var weights = new LinkedHashMap<String, Integer>();
        weights.put("代数", 0);
        weights.put("图论", 5);
        weights.put("组合数学", 5);
        var request = new TopicPool(profile, PUBLIC).request(1, "树的边界问题", List.of(), weights);
        var batch = new Batch("single", "selection", 1, 0, request);
        var round = instructions.prepare(ResearchRun.start("single", 0), batch);
        var message = round.coordinator();
        var input = JSON.readTree(message.input());
        assertEquals(1, input.path("本批剩余张数").intValue());
        assertEquals(request, input.path("本批选题要求与返回格式").textValue());
        var targets = JSON.readTree(request.lines().toList().getLast()).path("targets");
        assertEquals(1, targets.path("图论").intValue());
        assertEquals(0, targets.path("组合数学").asInt(-1));
        assertEquals(0, targets.path("代数").asInt(-1));
        assertTrue(round.independent().isEmpty());
        assertTrue(message.instructions().contains(round.rules().text()));
        assertFalse(message.instructions().contains("树的边界问题"));
        for (var term : List.of("只补 1 张", "单抽", "cutoff", "candidates", "targets", "field",
                "权重不影响评分", "证据不足不凑数", "不自动开题")) {
            assertTrue(message.instructions().contains(term), term);
        }
    }

    @Test void singlePlaceStaysOpenUntilVerifiedAndCannotBeReservedAgainWhenFilled() throws Exception {
        var batch = new Batch("single", "selection", 1, 0, "全领域选题");
        var pending = ResearchRun.start("single", 0).dispatch("selection", "previous");
        var next = pending.finish(pending.pending().id(), StepReport.unverified("selection", "缺少可核查来源"));
        var round = instructions.prepare(next, batch);
        assertEquals(1, JSON.readTree(round.coordinator().input()).path("本批剩余张数").intValue());
        assertTrue(round.coordinator().instructions().contains("已核实 0 张，只补 1 张"));
        assertThrows(IllegalArgumentException.class, () -> new Batch("single", "selection", 1, 1, "全领域选题"));
        assertThrows(IllegalArgumentException.class, () -> new Batch("single", "selection", 1, -1, "全领域选题"));
    }
}
