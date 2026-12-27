package com.xenoamess.cyan_potion.laevateinn.orchestration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class OutboundReferenceClaimTest {
    private static final String MESSAGE = " 两表摘录的主张不重叠，请对照原句重核。若有多个主张，请拆分引用标记。";

    @Test
    void onlyTheCoordinatorReceivesTheBoundedCorrectionOnRetry() throws Exception {
        var pending = ResearchRun.start("p", 6).dispatch("rev", "rules");
        var report = new StepReport("rev", "未完成", StepReport.Meaning.INCOMPLETE, "未完成",
                List.of("未授权原句", "C1" + MESSAGE), List.of(), 1);
        var run = pending.finish(pending.pending().id(), report);
        var paper = new ResearchInstructions.Paper("p", "rev", "Title", "Question", "Context", "Frozen paper");
        var instructions = new ResearchInstructions(new RuleLoader(Path.of("math_research_public")));
        var round = instructions.prepare(run, paper);
        String input = round.coordinator().input();
        var gaps = new ObjectMapper().readTree(input).path("本步待处理项");
        assertEquals("C1" + MESSAGE, gaps.get(0).textValue());
        assertFalse(input.contains("未授权原句"));
        assertEquals(paper.frozen(), round.independent().orElseThrow().input());
    }

    @Test
    void aSimilarIdOrFreeTextCannotRideAlong() {
        String valid = "C9999" + MESSAGE;
        for (String invalid : List.of("R1" + MESSAGE, "C0" + MESSAGE, "C01" + MESSAGE, "C10000" + MESSAGE,
                "Ｃ１" + MESSAGE, "C1 " + MESSAGE, valid + "附加信息", valid + "\n", "说明 " + valid)) {
            assertEquals(List.of(valid, "本地另有 1 项未核实记录，详情未授权，不得推断已完成"),
                    OutboundMaterial.gaps(List.of(invalid, valid)));
        }
    }
}
