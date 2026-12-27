package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class TopicScoutingTest {
    @Test void oneRequestKeepsTheOriginalTargetAndTheCandidateProtocol() throws IOException {
        var request = TopicPool.requestFor(1, "边界情形", List.of(), List.of(),
                Map.of("图论", 1), Map.of("图论", 3), "scouting-check");
        var workflow = TopicScouting.workflow().strip();
        assertFalse(workflow.isEmpty());
        assertTrue(request.contains(workflow));
        assertEquals(request.indexOf(workflow), request.lastIndexOf(workflow));
        assertTrue(workflow.contains("一次请求") && workflow.contains("不补抽") && workflow.contains("不凑数"));
        assertTrue(workflow.contains("初筛淘汰项") && workflow.contains("全部保留在 candidates"));
        assertTrue(request.contains("\"localDecision\":true"));
        var json = new JsonMapper();
        assertEquals(json.readTree("""
                {"requestId":"scouting-check","count":1,"focus":"边界情形","papers":[],"history":[],
                 "targets":{"图论":1},"weights":{"图论":3}}
                """), json.readTree(request.lines().toList().getLast()));
    }

    @Test void scoutingRequiresSpecificChecksAndSeparatesKnownCoverageFromResidualRisk() {
        var workflow = TopicScouting.workflow();
        for (var check : List.of("直接前作", "别名", "后续", "更强定理", "先导试算", "检查样例", "最小反例",
                "本次修正并重新核对", "不得虚构独立复核", "evidence", "原文 URL", "定理号或页码", "condition", "待查范围")) {
            assertTrue(workflow.contains(check), check);
        }
        assertTrue(workflow.contains("实查范围内能排除直接覆盖且说清差异才填 clear"));
        assertTrue(workflow.contains("无须穷尽全部文献"));
        assertTrue(workflow.contains("关键原文未核或具体同题疑点未排除填 uncertain"));
        assertTrue(workflow.contains("证实已覆盖填 duplicate"));
    }
}
