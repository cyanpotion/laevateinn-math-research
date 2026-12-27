package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StudioCardReasonTest {
    private static Card card(String grade, boolean manual, String reason) {
        return new Card("one", "随机树的高度", "如何控制上界？", "图论", "", grade, manual, false,
                "", "", reason, "补齐上界", "batch");
    }

    @Test void deferredFacesShowTheOpinionAfterReviewAndReassessmentHeaders() {
        String record = """
                本轮初评 · 待独立复核
                旧题复评 补充文献
                初评意见　缺少边界估计
                T1  ·  总分 52 / 100
                """;
        for (boolean manual : new boolean[]{false, true}) {
            var face = StudioCardArt.copy(card("D", manual, record));
            assertEquals("暂缓 · 缺少边界估计", face.reason());
            assertEquals(manual ? "复评 D · 再议 补齐上界" : "再议 · 补齐上界", face.note());
        }
    }

    @Test void frozenPreviewUsesTheFreezeReasonAndPreservesTheManualBadge() {
        String record = "本轮初评 · 待独立复核\r\n冻结理由　前作已覆盖\r\n初评意见　核对定义";
        var frozen = card("冻结", true, record);
        assertEquals("前作已覆盖", StudioCard.reviewReason(frozen));
        assertEquals("手录 · 冻结", StudioCardArt.copy(frozen).note());
    }

    @Test void legacyDeferralsUseTheFirstLineAndKeepTheEmptyReasonFallback() {
        assertEquals("暂缓 · 缺少样本", StudioCardArt.copy(card("D", false, "缺少样本\n评分表")).reason());
        assertEquals("建议暂缓", StudioCardArt.copy(card("D", false, "")).reason());
    }
}
