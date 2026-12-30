package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw.Sources;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class TopicRecheckTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String SOURCE = "https://example.org/paths";
    private static final Sources VISITED = new Sources(List.of(SOURCE + "#theorem-2"), List.of("https://example.org/index"));
    private static final String ORIGINAL = "摘要未列出奇偶条件。";
    private static final String FOUND = "原文定理二只讨论偶数阶，未覆盖奇数阶。";
    private final UUID owner = UUID.randomUUID();
    @TempDir Path profile;

    private TopicPool pool() throws IOException {
        return new TopicPool(profile, Path.of("math_research_public"));
    }

    private static ObjectNode row(String overlap, String evidence) {
        var row = JSON.createObjectNode().put("title", "奇数阶路径").put("question", "奇数阶路径有多少种匹配？")
                .put("field", "图论").put("source", SOURCE).put("overlap", overlap).put("evidence", evidence)
                .put("reason", "核对匹配公式").put("condition", "核定定理二的阶数限制")
                .put("confidence", "中").put("localDecision", true);
        for (int i = 0; i < 8; i++) row.withArray("points").add(4);
        return row;
    }

    private static String reply(ObjectNode... rows) {
        var response = JSON.createObjectNode().put("cutoff", "2026-01-01");
        response.putArray("candidates").addAll(List.of(rows));
        return response.toString();
    }

    private Batch seed() throws IOException {
        var batch = pool().accept(1, "图论", List.of(), reply(row("uncertain", ORIGINAL)));
        assertEquals(1, batch.pendingCount(), batch::selectionSummary);
        assertTrue(batch.cards().isEmpty());
        return batch;
    }

    private TopicDraw preview(Card card, String response, Sources evidence) throws IOException {
        var observed = new AtomicReference<Sources>();
        return new TopicDraw(pool(), owner, profile.resolve("shelf"), 1, "", Map.of(), List::of, () -> true,
                (request, rules) -> {
                    assertTrue(observed.compareAndSet(null, evidence), "one search per approval");
                    assertTrue(request.contains(card.evidence()) && request.contains(card.condition()));
                    return response;
                }, 1, card, observed::get);
    }

    private Batch confirmed(TopicDraw draw, Sources evidence) throws IOException {
        assertEquals(1, draw.allowance());
        String request = draw.requestId().toString();
        assertTrue(draw.preview().contains(request));
        var result = draw.run(draw.preview(), ignored -> { });
        var batch = result.batch();
        assertEquals(request, batch.id());
        assertEquals(1, batch.registered(), result::message);
        assertEquals(1, batch.faces().size(), result::message);
        assertEquals(request, batch.faces().getFirst().batchId());
        assertThrows(IOException.class, () -> draw.run(draw.preview(), ignored -> { }));
        var sources = profile.resolve("topics").resolve(request).resolve("search-sources.json");
        assertEquals(evidence, JSON.readValue(Files.readString(sources), Sources.class));
        assertEquals(batch, pool().latestReveal().orElseThrow());
        return batch;
    }

    @Test void oldUncertainFCanBeAdmittedOnlyWithANewApprovalAndVisitedSource() throws Exception {
        var original = seed();
        var file = profile.resolve("topics/pool.json");
        var legacy = JSON.readTree(Files.readString(file));
        ((ObjectNode) legacy.at("/batches/0/discards/0")).put("grade", "F");
        Files.writeString(file, legacy.toString());
        var card = pool().discards().getFirst();
        assertTrue(card.pendingReview());
        assertEquals(original, pool().latestReveal().orElseThrow());
        assertEquals(legacy.toString(), Files.readString(file));
        assertThrows(IllegalArgumentException.class, () -> pool().rescue(card.id()));
        var draw = preview(card, reply(row("clear", FOUND)), VISITED);
        assertNotEquals(original.id(), draw.requestId().toString());
        var reviewed = confirmed(draw, VISITED);
        assertEquals(1, reviewed.cards().size(), reviewed::selectionSummary);
        var admitted = reviewed.cards().getFirst();
        assertEquals(card.id(), admitted.id());
        assertEquals("B", admitted.grade());
        assertEquals(FOUND, admitted.evidence());
        assertEquals(List.of(admitted), pool().cards());
        assertTrue(pool().discards().isEmpty());
        assertEquals(List.of(original, reviewed), pool().batches());
        assertThrows(IOException.class, () -> preview(card, reply(row("clear", FOUND)), VISITED));
    }

    @Test void recheckingAnExceptionCorrectsTheEvidenceWithoutChangingTheQuestionOrHistory() throws Exception {
        // Knor–Škrekovski, arXiv:2612.27530v1, pp. 11–12. A shortcut would join two vertices of Ψ.
        var first = Set.of(6, 10);
        var via = Set.of(7, 10);
        var otherPair = Set.of(7, 11);
        var samePair = Set.of(8, 11);
        var psi = List.of(first, via, otherPair, samePair, Set.of(6, 13), Set.of(8, 12),
                Set.of(9, 12), Set.of(9, 13), Set.of(10, 12), Set.of(11, 13));
        assertFalse(Collections.disjoint(first, via));
        assertFalse(Collections.disjoint(via, otherPair));
        assertFalse(Collections.disjoint(otherPair, samePair));
        assertTrue(Collections.disjoint(first, otherPair));
        assertTrue(Collections.disjoint(first, samePair));
        assertTrue(psi.stream().noneMatch(edge -> !Collections.disjoint(first, edge)
                && !Collections.disjoint(samePair, edge)));

        var old = row("uncertain", "第12页 P1 列出五对冲突边。").put("title", "六色分离的最小阶数")
                .put("question", "最小阶数是 10、12 还是 14？").put("condition", "核查 10、12 阶。")
                .put("reason", "核查强边着色的列表障碍");
        var original = pool().accept(30, "图论", List.of(), reply(old));
        var card = original.discards().getFirst();
        String correction = "第12页 P1 的五对边各自不冲突。(6,10) 到 (8,11) 的线图距离为 3，"
                + "到 (7,11) 为 2。定理13 给出 14 阶见证，未决定最小阶数。";
        var unresolved = old.deepCopy().put("evidence", correction).put("condition", "待查最小阶数的后续论文。");
        var pending = confirmed(preview(card, reply(unresolved), VISITED), VISITED);
        assertEquals(1, pending.pendingCount());
        assertTrue(pending.cards().isEmpty());
        var revised = unresolved.deepCopy().put("overlap", "clear")
                .put("evidence", correction + "已核对后作定理 2，仅讨论普通强色指数为 7 的图。")
                .put("condition", "核查 10、12 阶的列表可选性。");
        var draw = preview(pending.discards().getFirst(), reply(revised), VISITED);
        assertTrue(draw.preview().contains(TopicScouting.priorWorkCheck()));
        var result = confirmed(draw, VISITED);
        var admitted = result.cards().getFirst();
        assertEquals(card.id(), admitted.id());
        assertEquals(card.question(), admitted.question());
        assertEquals(revised.path("evidence").asText(), admitted.evidence());
        assertEquals(original, pool().batches().getFirst());
        assertEquals(old.path("evidence").asText(), card.evidence());
    }

    @Test void citationAloneLeavesTheLatestEvidencePendingAndOnlyThatVersionCanBeRetried() throws Exception {
        var original = seed();
        var card = original.discards().getFirst();
        var cited = new Sources(List.of(SOURCE + "-other", SOURCE + "?id=2"), List.of(SOURCE));
        var draw = preview(card, reply(row("clear", FOUND)), cited);
        assertTrue(draw.preview().contains("检索结果或引用列表"));
        assertTrue(draw.preview().contains("实际打开的版本"));
        var first = confirmed(draw, cited);
        assertTrue(first.selectionSummary().contains("来源网址缺少本轮打开记录"));
        assertFalse(first.selectionSummary().contains("重合情况待核"));
        assertTrue(first.cards().isEmpty());
        assertEquals(1, first.pendingCount());
        var stillPending = first.discards().getFirst();
        assertTrue(stillPending.reason().contains("打开记录"));
        assertEquals(FOUND, stillPending.evidence());
        assertEquals(card.id(), stillPending.id());
        assertEquals(List.of(stillPending), pool().discards());
        assertThrows(IOException.class, () -> preview(card, reply(row("clear", FOUND)), VISITED));
        String openIssue = "正文只给出偶数阶的推导，附录仍待核对。";
        var followUp = preview(stillPending, reply(row("uncertain", openIssue)), VISITED);
        assertTrue(stillPending.condition().startsWith("上次缺少来源网址的打开记录"));
        assertTrue(followUp.preview().contains(stillPending.condition()));
        assertTrue(followUp.preview().contains(SOURCE));
        var second = confirmed(followUp, VISITED);
        assertFalse(second.discards().getFirst().condition().contains("上次缺少来源网址的打开记录"));
        assertEquals(1, second.pendingCount());
        var latest = second.discards().getFirst();
        assertEquals(List.of(latest), pool().discards());
        assertEquals(openIssue, latest.evidence());
        var third = confirmed(preview(latest, reply(row("duplicate", "附录公式三已完全覆盖。")), VISITED), VISITED);
        assertEquals(1, third.rejectedCount());
        assertEquals(0, third.pendingCount());
        var rejected = third.discards().getFirst();
        assertEquals(card.id(), rejected.id());
        assertEquals("F", rejected.grade());
        assertThrows(IllegalArgumentException.class, () -> preview(rejected, reply(row("clear", FOUND)), VISITED));
        assertEquals(rejected, pool().rescue(card.id()));
        assertEquals(List.of(rejected), pool().cards());
        assertTrue(pool().discards().isEmpty());
        assertEquals(List.of(original, first, second, third), pool().batches());
        assertEquals(4, pool().batches().stream().map(Batch::id).distinct().count());
        assertEquals(third, pool().latestReveal().orElseThrow());
    }

    @ParameterizedTest
    @ValueSource(strings = {SOURCE, "原文待查"})
    void incompleteReviewCannotMakeAnUnverifiedClearanceRescuable(String source) throws Exception {
        var original = seed();
        var card = original.discards().getFirst();
        var cited = new Sources(List.of(SOURCE + "-other"), List.of(SOURCE));
        var candidate = row("clear", FOUND).put("source", source);
        if (source.equals(SOURCE)) candidate.withArray("points").set(4, JSON.nullNode());
        var batch = confirmed(preview(card, reply(candidate), cited), cited);
        assertEquals(1, batch.pendingCount(), batch::selectionSummary);
        assertEquals(0, batch.rejectedCount());
        assertTrue(batch.cards().isEmpty());
        var pending = pool().discards().getFirst();
        assertTrue(pending.pendingReview());
        assertEquals(card.id(), pending.id());
        assertTrue(pending.reason().contains("打开记录"));
        assertTrue(pending.reason().contains(source.equals(SOURCE) ? "八项原分待补" : "缺少可定位的前作链接"));
        assertThrows(IllegalArgumentException.class, () -> pool().rescue(card.id()));
        var verified = row("clear", "已查原文定理二及附录，仍未覆盖奇数阶。");
        var admitted = confirmed(preview(pending, reply(verified), VISITED), VISITED);
        assertEquals(card.id(), admitted.cards().getFirst().id());
        assertEquals(List.of(original, batch, admitted), pool().batches());
    }

    @Test void anExistingFreezeStillAppliesWhenTheRecheckLacksAnOpenedSource() throws Exception {
        var card = seed().discards().getFirst();
        var frozen = row("duplicate", "附录已覆盖奇数阶。").put("freeze", "已覆盖");
        pool().accept(1, "图论", List.of(), reply(frozen));
        var cited = new Sources(List.of(), List.of(SOURCE));
        var batch = confirmed(preview(card, reply(row("clear", FOUND)), cited), cited);
        assertEquals(1, batch.rejectedCount());
        assertTrue(batch.discards().getFirst().reason().contains("旧题已冻结"));
    }

    @Test void oneUnchangedQuestionAndNewEvidenceAreMandatory() throws Exception {
        var original = seed();
        var card = original.discards().getFirst();
        var candidate = row("clear", FOUND);
        for (String response : List.of(reply(), reply(candidate, candidate), reply(row("clear", ORIGINAL)),
                reply(row("clear", "摘要\n未列出\u200B奇偶条件。")),
                reply(candidate.deepCopy().put("change", "绕过旧题冻结的复评说明")),
                reply(candidate.deepCopy().put("title", "偶数阶路径")),
                reply(candidate.deepCopy().put("question", "奇数阶树有多少种匹配？")),
                reply(candidate.deepCopy().put("field", "代数")),
                reply(candidate.deepCopy().put("previousId", card.id())))) {
            var draw = preview(card, response, VISITED);
            var result = draw.run(draw.preview(), ignored -> { });
            assertTrue(result.batch().cutoff().isEmpty(), result::message);
            assertEquals(List.of(original), pool().batches());
            assertEquals(original.discards(), pool().discards());
            assertTrue(pool().cards().isEmpty());
            assertEquals(original, pool().latestReveal().orElseThrow());
        }
    }

    @Test void aCitationCannotFreezeTheOriginalOrEstablishDuplication() throws Exception {
        var original = seed();
        var card = original.discards().getFirst();
        var cited = new Sources(List.of("https://example.org/index"), List.of(SOURCE));
        for (var row : List.of(row("duplicate", "据称已被附录覆盖。"),
                row("clear", "据称命题不成立。").put("freeze", "需要冻结"))) {
            var draw = preview(card, reply(row), cited);
            var result = draw.run(draw.preview(), ignored -> { });
            assertTrue(result.batch().cutoff().isEmpty(), result::message);
            assertEquals(List.of(original), pool().batches());
            assertEquals(List.of(card), pool().discards());
            assertEquals(original, pool().latestReveal().orElseThrow());
        }
        var valid = confirmed(preview(card, reply(row("clear", FOUND)), VISITED), VISITED);
        assertEquals(card.id(), valid.cards().getFirst().id());
    }

    @Test void aLaterPaperCanResolveTheOriginalConjectureWhenTheResultIdentifiesTheOpenedWork() throws Exception {
        var card = seed().discards().getFirst();
        String followUp = "https://arxiv.org/pdf/2501.12345";
        var visited = new Sources(List.of(followUp + "#page=8"), List.of(SOURCE));
        var solved = row("duplicate", "原文 " + SOURCE + "\n后作 " + followUp + " 第 8 页推论 3.7 解决了原猜想。")
                .put("freeze", "已覆盖，arXiv:2501.12345，第 8 页推论 3.7。");
        var batch = confirmed(preview(card, reply(solved), visited), visited);
        assertEquals(1, batch.rejectedCount());
        assertEquals(0, batch.pendingCount());
        var frozen = pool().discards().getFirst();
        assertEquals(card.id(), frozen.id());
        assertEquals(SOURCE, frozen.source());
        assertTrue(frozen.evidence().contains(followUp));
        assertTrue(pool().cards().isEmpty());
    }

    @Test void openingTheOriginalDoesNotVerifyAResultAttributedToAnUnopenedFollowUp() throws Exception {
        var original = seed();
        var card = original.discards().getFirst();
        String later = "https://arxiv.org/pdf/2501.12345v2";
        var solved = row("duplicate", "原文 " + SOURCE + " 只提出问题。后作 " + later + " 第 8 页已解决。")
                .put("freeze", "原题 " + SOURCE + " 已由后作 " + later + " 覆盖。");
        var cited = new Sources(List.of(SOURCE + "#question"), List.of(later));
        var ambiguous = solved.deepCopy().put("freeze", "后作已解决原题。");
        assertFalse(TopicRecheck.supportsExclusion(card, TopicReview.parse("T1", ambiguous), cited));
        var draw = preview(card, reply(solved), cited);
        assertTrue(draw.run(draw.preview(), ignored -> { }).batch().cutoff().isEmpty());
        assertEquals(List.of(original), pool().batches());
        assertEquals(List.of(card), pool().discards());
        assertEquals(original, pool().latestReveal().orElseThrow());

        var visited = new Sources(List.of(SOURCE, later + "#page=8"), List.of());
        var batch = confirmed(preview(card, reply(solved), visited), visited);
        assertEquals(1, batch.rejectedCount());
        assertEquals(card.id(), batch.discards().getFirst().id());
        assertEquals(List.of(original, batch), pool().batches());
    }

    @Test void aFreezeCitationMustIdentifyTheExactVersionEvenWhenBothPapersWereOpened() throws Exception {
        var card = seed().discards().getFirst();
        String later = "https://arxiv.org/pdf/2501.12345v2";
        var both = new Sources(List.of(SOURCE, later + "#page=8"), List.of());
        var solved = row("duplicate", "后作 " + later + " 第 8 页已覆盖。").put("freeze", "覆盖，arXiv：2501.12345v2。");
        assertTrue(TopicRecheck.supportsExclusion(card, TopicReview.parse("T1", solved), both));
        assertFalse(TopicRecheck.supportsExclusion(card, TopicReview.parse("T1", solved), VISITED));
        for (String incorrect : List.of("arXiv:2501.12345", "arXiv:2501.12345v20", "arXiv:2501.12345v2extra",
                later + "?v=2", later + "0", "https://example.org/?target=" + later, later + " arXiv:2501.12345v1")) {
            var mismatch = solved.deepCopy().put("freeze", "已被覆盖 " + incorrect);
            assertFalse(TopicRecheck.supportsExclusion(card, TopicReview.parse("T1", mismatch), both), incorrect);
        }
        var direct = row("duplicate", "经核对原文附录已有推导。").put("freeze", "见 " + SOURCE + "#appendix");
        assertTrue(TopicRecheck.supportsExclusion(card, TopicReview.parse("T1", direct), VISITED));
    }

    @Test void anOpenedReplacementSourceMustAlsoMatchTheEvidenceAndFreeze() throws Exception {
        var original = seed();
        var card = original.discards().getFirst();
        String later = "https://arxiv.org/pdf/2501.12345v2";
        String earlier = "https://arxiv.org/pdf/2501.12345v1";
        var visited = new Sources(List.of(later + "#page=8"), List.of(earlier));
        var solved = row("duplicate", "后作 " + later + " 第 8 页推论 3.7 已覆盖。")
                .put("source", later).put("freeze", "见 arXiv:2501.12345v2 推论 3.7。");
        for (var invalid : List.of(
                solved.deepCopy().put("freeze", "改引 " + earlier),
                solved.deepCopy().put("freeze", "见 arXiv:2501.12345v1"),
                solved.deepCopy().put("freeze", "后作已覆盖"),
                solved.deepCopy().put("evidence", "旧版 " + earlier + " 仅提出问题。"))) {
            assertFalse(TopicRecheck.supportsExclusion(card, TopicReview.parse("T1", invalid), visited));
        }
        var mismatch = solved.deepCopy().put("freeze", "见 arXiv:2501.12345v1");
        var draw = preview(card, reply(mismatch), visited);
        assertTrue(draw.run(draw.preview(), ignored -> { }).batch().cutoff().isEmpty());
        assertEquals(List.of(original), pool().batches());
        assertEquals(List.of(card), pool().discards());

        var batch = confirmed(preview(card, reply(solved), visited), visited);
        assertEquals(1, batch.rejectedCount());
        assertEquals(later, batch.discards().getFirst().source());
    }

    @Test void anIndependentFreezeNeedsItsOwnCitedWorkAndAnOpenedSource() throws Exception {
        var card = seed().discards().getFirst();
        String correction = "https://example.org/correction";
        var frozen = row("uncertain", "原文 " + SOURCE + " 定理二的修正见 " + correction + "。")
                .put("freeze", "更正 " + correction + " 给出反例。");
        var parsed = TopicReview.parse("T1", frozen);
        assertFalse(TopicRecheck.supportsExclusion(card, parsed, VISITED));
        assertFalse(TopicRecheck.supportsExclusion(card, parsed, new Sources(List.of(correction), List.of())));
        assertTrue(TopicRecheck.supportsExclusion(card, parsed, new Sources(List.of(SOURCE, correction), List.of())));
        var direct = frozen.deepCopy().put("freeze", "按原定义复算，三点路径即反例。");
        assertTrue(TopicRecheck.supportsExclusion(card, TopicReview.parse("T1", direct), VISITED));
    }

    @Test void followUpRequiresAnExactMatchAcrossEvidenceFreezeAndTheCurrentOpenedPages() throws Exception {
        var card = seed().discards().getFirst();
        String next = "https://arxiv.org/pdf/2501.12345";
        var visited = new Sources(List.of(next), List.of(SOURCE));
        var solved = row("duplicate", "核实了后作 [定理](%s#page=2)".formatted(next)).put("freeze", "覆盖 " + next);
        assertTrue(TopicRecheck.supportsExclusion(card, TopicReview.parse("T1", solved), visited));
        for (var invalid : List.of(
                solved.deepCopy().put("source", "https://example.org/different"),
                solved.deepCopy().put("overlap", "clear"),
                solved.deepCopy().put("freeze", "arXiv:2501.123456"),
                solved.deepCopy().put("freeze", "arXiv:2501.12345v2"),
                solved.deepCopy().put("freeze", "覆盖 " + next + "?other"),
                solved.deepCopy().put("freeze", "仅有原题链接 " + SOURCE),
                solved.deepCopy().put("evidence", "链接 " + next + "0"),
                solved.deepCopy().put("evidence", "链接 https://example.org/?target=" + next))) {
            assertFalse(TopicRecheck.supportsExclusion(card, TopicReview.parse("T1", invalid), visited));
        }
        var parsed = TopicReview.parse("T1", solved);
        assertFalse(TopicRecheck.supportsExclusion(card, parsed, new Sources(List.of(), List.of(next))));
        assertFalse(TopicRecheck.supportsExclusion(card, parsed, new Sources(List.of(next + "v2"), List.of())));
        assertFalse(TopicRecheck.opened(parsed, visited));
    }

    @Test void aCompetingWindowInvalidatesBothOldPreviewsAndAlreadyRunningChecks() throws Exception {
        var original = seed();
        var card = original.discards().getFirst();
        var winner = preview(card, reply(row("uncertain", "只查到定理二，仍需查附录。")), VISITED);
        var attempts = new AtomicInteger();
        var stale = new TopicDraw(pool(), UUID.randomUUID(), profile.resolve("shelf"), 1, "", Map.of(),
                List::of, () -> true, (request, rules) -> fail("an obsolete preview must not send"), 1, card, () -> VISITED);
        // A second account uses a different draw lock. Settle it between dispatch and admission.
        var late = new TopicDraw(pool(), UUID.randomUUID(), profile.resolve("shelf"), 1, "", Map.of(),
                List::of, () -> true, (request, rules) -> {
                    assertEquals(1, attempts.incrementAndGet());
                    confirmed(winner, VISITED);
                    return reply(row("clear", FOUND));
                }, 1, card, () -> VISITED);
        var result = late.run(late.preview(), ignored -> { });
        assertEquals(1, attempts.get());
        assertTrue(result.batch().cutoff().isEmpty());
        assertThrows(IOException.class, () -> stale.run(stale.preview(), ignored -> { }));
        var latest = pool().latestReveal().orElseThrow();
        assertEquals(winner.requestId().toString(), latest.id());
        assertEquals(List.of(original, latest), pool().batches());
        assertEquals(latest.discards(), pool().discards());
        assertTrue(pool().cards().isEmpty());
    }
}
