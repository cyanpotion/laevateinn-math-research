package com.xenoamess.cyan_potion.laevateinn.orchestration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Batch;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.scheduler.ResearchScheduler;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class SingleTopicInstructionsTest {
    private static final Path PUBLIC = Path.of("math_research_public");
    private static final ObjectMapper JSON = new ObjectMapper();
    private final ResearchInstructions instructions = new ResearchInstructions(new RuleLoader(PUBLIC));

    @ParameterizedTest @ValueSource(ints = {1, 7, 10, 30, 100, 101, Integer.MAX_VALUE})
    void ordinaryDrawKeepsTheFocusWithoutFieldQuotas(int count, @TempDir Path profile) throws Exception {
        var request = new TopicPool(profile, PUBLIC).request(count, "树的边界问题", List.of());
        var batch = new Batch("draw", "selection", count, 0, request);
        var message = instructions.prepare(ResearchRun.start("draw", 0), batch).coordinator();
        var input = JSON.readTree(message.input());
        assertEquals(count, input.path("本批目标张数").intValue());
        assertEquals(request, input.path("本批选题要求与返回格式").textValue());
        var query = JSON.readTree(request.lines().toList().getLast());
        assertEquals(count, query.path("count").intValue());
        assertEquals("树的边界问题", query.path("focus").textValue());
        assertTrue(request.contains("field 主领域"));
        assertFalse(request.contains("weights"));
        for (String term : List.of("targets", "正权重", "领域配比")) {
            assertFalse(request.contains(term), term);
            assertFalse(message.instructions().contains(term), term);
        }
    }

    @Test void singleSearchKeepsAllCandidatesEvenForPositiveWeightsRoundedToZero(@TempDir Path profile) throws Exception {
        var weights = new LinkedHashMap<String, Integer>();
        weights.put("代数", 0);
        weights.put("图论", 5);
        weights.put("组合数学", 5);
        var request = new TopicPool(profile, PUBLIC).request(1, "树的边界问题", List.of(), weights);
        var batch = new Batch("single", "selection", 1, 0, request);
        var round = instructions.prepare(ResearchRun.start("single", 0), batch);
        var message = round.coordinator();
        var input = JSON.readTree(message.input());
        assertEquals(1, input.path("本批目标张数").intValue());
        assertFalse(input.has("本批剩余张数"));
        assertEquals(request, input.path("本批选题要求与返回格式").textValue());
        var query = JSON.readTree(request.lines().toList().getLast());
        assertEquals(1, query.path("count").asInt());
        assertEquals(JSON.valueToTree(weights), query.path("weights"));
        var targets = query.path("targets");
        assertEquals(1, targets.path("图论").intValue());
        assertEquals(0, targets.path("组合数学").asInt(-1));
        assertEquals(0, targets.path("代数").asInt(-1));
        assertTrue(round.independent().isEmpty());
        assertTrue(message.instructions().contains(round.rules().text()));
        assertFalse(message.instructions().contains("树的边界问题"));
        String local = message.instructions().split("本轮规范原文", 2)[0];
        for (var term : List.of("先整批公开检索一次", "断流接续时沿用同一批", "仅在收到本批原题补查请求时", "每题一次，不添加新题",
                "单抽也可收录 0 张或多张", "cutoff", "candidates", "空数组",
                "field", "不得按目标截断", "证据不足不凑数", "不自动开题")) {
            assertTrue(local.contains(term), term);
        }
        for (var term : List.of("targets 是各领域的建议数量", "仅在正权重领域搜题", "正权重领域即使建议数为 0 也可收录", "权重不影响评分")) {
            assertTrue(request.contains(term), term);
        }
    }

    @Test void noSecondRequestAfterAnUnverifiedReplyOrInterruption() throws Exception {
        var batch = new Batch("single", "selection", 1, 0, "全领域选题");
        var ready = ResearchRun.start("single", 0);
        var calls = new AtomicInteger();
        var report = StepReport.unverified("selection", "缺少可核查来源");
        var planner = instructions.planner(run -> batch, (run, round) -> {
            calls.incrementAndGet();
            return ResearchScheduler.Result.reply(report);
        });
        var prepared = planner.prepare(ready);
        var pending = ready.dispatch(prepared.revision(), prepared.rulesVersion());
        prepared.worker().send(pending, "");
        assertThrows(IllegalStateException.class, () -> prepared.worker().send(pending, ""));
        String id = pending.pending().id();
        var retry = pending.finish(id, report);
        assertEquals(ResearchRun.Status.READY, retry.status());
        assertThrows(IllegalStateException.class, () -> planner.prepare(retry));
        assertThrows(IllegalStateException.class, () -> planner.prepare(pending.interrupted(id, "传输中断").recover()));
        assertEquals(1, calls.get());
    }

    @Test void extendingThePaperAttemptLimitCannotReopenAnOldSearch() {
        var batch = new Batch("single", "selection", 1, 0, "全领域选题");
        var pending = ResearchRun.start("single", 0, 1).dispatch("selection", "previous");
        var next = pending.finish(pending.pending().id(), StepReport.unverified("selection", "缺少可核查来源")).extend();
        assertThrows(IllegalStateException.class, () -> instructions.prepare(next, batch));
        assertThrows(IllegalArgumentException.class, () -> new Batch("single", "selection", 0, 0, "全领域选题"));
        assertThrows(IllegalArgumentException.class, () -> new Batch("single", "selection", -1, 0, "全领域选题"));
        assertThrows(IllegalArgumentException.class, () -> new Batch("single", "selection", 1, 1, "全领域选题"));
        assertThrows(IllegalArgumentException.class, () -> new Batch("single", "selection", 1, -1, "全领域选题"));
    }
}
