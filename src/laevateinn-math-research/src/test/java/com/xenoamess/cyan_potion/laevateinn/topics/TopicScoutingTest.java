package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class TopicScoutingTest {
    @Test void oneRequestKeepsTheOriginalTargetAndTheCandidateProtocol() throws IOException {
        var request = TopicPool.requestFor(1, "边界情形", List.of(), List.of(),
                Map.of("图论", 1), Map.of("图论", 3), "scouting-check");
        var workflow = TopicScouting.workflow().strip();
        assertFalse(workflow.isEmpty());
        assertTrue(request.contains(workflow));
        assertEquals(request.indexOf(workflow), request.lastIndexOf(workflow));
        assertTrue(workflow.contains(TopicScouting.priorWorkCheck()));
        for (String check : List.of("原文定义", "否定、例外和推理方向", "已有转述", "验算过程", "对主问的影响")) {
            assertTrue(TopicScouting.priorWorkCheck().contains(check), check);
        }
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

    @Test void singleTopicDistinguishesPartialAnswersFromGroundsForFreezing() throws IOException {
        var request = TopicPool.requestFor(1, "", List.of(), List.of(), Map.of(), Map.of(), "coverage-check");
        for (var check : List.of("固定主问的对象、量词、参数范围和例外", "预印本修订、正式版及勘误", "按主问判定 overlap",
                "局部覆盖须列明剩余范围", "附问未解也不能把已解决的主问当成新题", "仅重合待核时 freeze 留空",
                "freeze 和 evidence 均写出该解答的实读 URL", "可复算的输入和违反的结论",
                "评 0 分时必填冻结理由", "材料不足以判断时该项填 null")) {
            assertTrue(request.contains(check), check);
        }
    }

    @Test void compareIndependentLeadsBeforeFollowingAnyOnePaper() {
        var workflow = TopicScouting.workflow();
        int leads = workflow.indexOf("独立线索");
        assertTrue(leads >= 0 && leads < workflow.indexOf("再深查"));
        for (var check : List.of("跨刊", "不同检索词", "同一工作的预印本", "不设来源配额", "只换参数",
                "形成可陈述的问题即登记", "同源或同一母题", "其他变体的实质差异",
                "逐题检索后作", "先导推导", "检索范围", "实读后作的 URL 与定位", "不得沿用母题的查重结论",
                "不能仅凭检索无结果判为 clear")) {
            assertTrue(workflow.contains(check), check);
        }
    }

    @Test void aSingleSearchRetainsAllOutcomesEvenFromOneSource(@TempDir Path profile) throws IOException {
        var pool = new TopicPool(profile, Path.of("math_research_public"));
        var reply = new JsonMapper().createObjectNode().put("cutoff", "2025-01-01");
        var candidates = reply.putArray("candidates");
        for (String overlap : List.of("clear", "clear", "uncertain", "duplicate")) {
            int number = candidates.size() + 1;
            var row = candidates.addObject().put("title", "题目 " + number).put("question", "问题 " + number)
                    .put("field", "图论").put("source", "https://example.org/trees").put("overlap", overlap)
                    .put("evidence", "定理 " + number).put("confidence", "中").put("localDecision", true)
                    .put("reason", "分类").put("condition", "核对边界");
            var points = row.putArray("points");
            for (int i = 0; i < 8; i++) points.add(4);
        }
        var sent = new ArrayList<String>();
        var draw = new TopicDraw(pool, UUID.randomUUID(), profile.resolve("shelf"), 30, "树", Map.of("图论", 1),
                List::of, () -> true, (request, digest) -> {
                    sent.add(request);
                    return reply.toString();
                }, 3);
        var batch = draw.run(draw.preview(), ignored -> {}).batch();
        assertEquals(List.of(draw.preview()), sent);
        assertTrue(sent.getFirst().contains(TopicScouting.workflow()));
        assertEquals(30, batch.target());
        assertEquals(4, batch.registered());
        assertEquals(List.of("题目 1", "题目 2"), batch.cards().stream().map(TopicPool.Card::title).toList());
        assertEquals(List.of("待核", "F"), batch.discards().stream().map(TopicPool.Card::grade).toList());
    }
}
