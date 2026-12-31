package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicDraw.Sources;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TopicRecheckReceiptTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final TopicPool.Card ORIGINAL = new TopicPool.Card("card", "路径", "计数", "图论",
            "https://example.org/question", "待核", false, false, "", "仅见摘要", "待核", "查后作", "batch");
    private static final String PAGE = "HTTPS://Papers.Example.org:443/论文/A%2fb";
    // Both channels pass the receipt through publicPage before TopicRecheck sees it.
    private static final String OPENED = ResponsesClient.publicPage(PAGE + "#page=3").orElseThrow();

    private static TopicReview.Row review(String page, boolean solved) {
        var row = JSON.createObjectNode().put("title", ORIGINAL.title()).put("question", ORIGINAL.question())
                .put("field", ORIGINAL.field()).put("source", solved ? ORIGINAL.source() : page + "#page=4")
                .put("overlap", solved ? "duplicate" : "clear").put("confidence", "中").put("localDecision", true)
                .put("reason", "核对前提").put("condition", "查附录")
                .put("evidence", "[定理二](" + page + "#page=4) " + (solved ? "已覆盖" : "只涉及偶数阶"));
        if (solved) row.put("freeze", "后作 " + page + " 定理二已覆盖。");
        for (int i = 0; i < 8; i++) row.withArray("points").add(4);
        return TopicReview.parse("T1", row);
    }

    @Test void samePageMatchesTheReceiptForClearanceAndFollowUpEvidence() {
        var codex = new Sources(List.of(OPENED), List.of());
        var direct = new Sources(List.of(OPENED), List.of(ORIGINAL.source()));
        for (var sources : List.of(codex, direct)) {
            assertTrue(TopicRecheck.opened(review(PAGE, false), sources));
            assertTrue(TopicRecheck.supportsExclusion(ORIGINAL, review(PAGE, true), sources));
        }
    }

    @Test void queryPortPathCaseAndEscapedSeparatorsRemainSignificant() {
        var sources = new Sources(List.of(OPENED), List.of());
        String canonical = ResponsesClient.publicPage(PAGE).orElseThrow();
        for (String other : List.of(canonical + "?id=2", canonical.replace(".org/", ".org:8443/"),
                canonical.replace("/A", "/a"), canonical.replace("%2F", "/"))) {
            assertFalse(TopicRecheck.opened(review(other, false), sources), other);
            assertFalse(TopicRecheck.supportsExclusion(ORIGINAL, review(other, true), sources), other);
        }
    }
}
