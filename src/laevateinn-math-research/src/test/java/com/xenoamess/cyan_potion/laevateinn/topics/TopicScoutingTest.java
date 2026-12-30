package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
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

    @Test void actualSearchWithNoKnownSolutionProceedsToScoringWithinItsStatedLimits() {
        var workflow = TopicScouting.workflow();
        for (var check : List.of("直接前作", "别名", "后续", "更强定理", "先导试算", "检查样例", "最小反例",
                "本次修正并重新核对", "不得虚构独立复核", "evidence", "实际检索的关键词、日期、检索范围和限制",
                "完成实际检索后", "实查范围内未发现主问已有解填 clear，进入八维评分", "检索成功且没有命中也按此处理",
                "无须穷尽全部文献或证明不存在已有解", "不得把 clear 写成首创保证", "condition", "待查范围")) {
            assertTrue(workflow.contains(check), check);
        }
    }

    @Test void failedOrMissingSearchIsUnscoredAndNeverPresentedAsAnOverlapDecision() throws IOException {
        var request = TopicPool.requestFor(1, "", List.of(), List.of(), Map.of(), Map.of(), "failed-search");
        for (var check : List.of("未实际检索或检索失败", "仅登记异常", "overlap 填 search_failed",
                "points 八项全填 null", "freeze 留空", "检索失败、证据不完整、未评分", "不得据此判为 clear 或认定创新")) {
            assertTrue(request.contains(check), check);
        }
        for (var obsolete : List.of("uncertain", "待核", "不能仅凭检索无结果判为 clear", "能排除直接覆盖且说清差异才填 clear")) {
            assertFalse(request.contains(obsolete), obsolete);
        }
    }

    @Test void singleTopicDistinguishesPartialAnswersFromGroundsForFreezing() throws IOException {
        var request = TopicPool.requestFor(1, "", List.of(), List.of(), Map.of(), Map.of(), "coverage-check");
        for (var check : List.of("固定主问的对象、量词、参数范围和例外", "预印本修订、正式版及勘误", "按主问判定 overlap",
                "局部覆盖须列明剩余范围", "附问未解也不能把已解决的主问当成新题", "查到主问已解决填 duplicate",
                "freeze 和 evidence 均写出该解答的实读原文 URL、版本、定理号或页码", "说明原文结论如何覆盖主问",
                "可复算的输入和违反的结论",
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
                "逐题检索后作", "先导推导", "检索范围", "实读后作的 URL 与定位", "不得沿用母题的查重结论")) {
            assertTrue(workflow.contains(check), check);
        }
    }

    @Test void oneDrawRecordsButNeverScoresOrRevealsAFailedSearch(@TempDir Path profile) throws IOException {
        var pool = new TopicPool(profile, Path.of("math_research_public"));
        var reply = new JsonMapper().createObjectNode().put("cutoff", "2025-01-01");
        var candidates = reply.putArray("candidates");
        for (String overlap : List.of("clear", "clear", "search_failed", "duplicate")) {
            int number = candidates.size() + 1;
            var row = candidates.addObject().put("title", "题目 " + number).put("question", "问题 " + number)
                    .put("field", "图论").put("source", "https://example.org/trees").put("overlap", overlap)
                    .put("confidence", "中").put("localDecision", true)
                    .put("reason", "分类").put("condition", "核对边界");
            var points = row.putArray("points");
            if (overlap.equals("search_failed")) {
                row.put("reason", "检索失败、证据不完整、未评分").put("evidence", "后作检索超时").put("freeze", "");
                for (int i = 0; i < 8; i++) points.addNull();
            } else {
                if (overlap.equals("duplicate")) {
                    String solution = "https://example.org/trees v1 定理 4 已解决问题 4";
                    row.put("freeze", solution).put("evidence", solution);
                } else {
                    row.put("evidence", "2025-01-01 在期刊站内检索问题 " + number + "，限英文，未命中后作");
                }
                for (int i = 0; i < 8; i++) points.add(4);
            }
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
        assertEquals(0, batch.pendingCount());
        assertEquals(1, batch.rejectedCount());
        assertEquals(List.of("题目 4"), batch.discards().stream().map(TopicPool.Card::title).toList());
        assertEquals("F", batch.discards().getFirst().grade());
        assertEquals(3, batch.faces().size());
        assertTrue(batch.issues().contains("T3 检索失败，未评分"), batch.issues()::toString);
        assertFalse(batch.selectionSummary().contains("待核"));
        String report = Files.readString(Path.of(batch.report()));
        assertTrue(report.contains("| T2 |"));
        assertFalse(report.contains("| T3 |"));
        assertTrue(report.contains("| T4 |"));
    }
}
