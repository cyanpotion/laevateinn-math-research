package com.xenoamess.cyan_potion.laevateinn.auditdesk;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReviewIssuesTest {
    private static final String CLEAN = "无建设性意见=是\n无实质改进空间=是\n";
    private static final String PAIR = "意见=第 2 节补 x=y 的情形\n意见=补引理的前提";
    private static final String CLOSE = "处理.1.1=已另证等号情形 | 修订稿第 2 节\n";

    @Test void emptyFormHasNoPositiveDefaultsAndRequiresInput() {
        var empty = ReviewIssues.evaluate(List.of());
        assertFalse(empty.clear());
        assertFalse(empty.improvementsExhausted());
        String template = ReviewIssues.template(List.of());
        assertFalse(template.contains("=是"));
        invalid(template);
        var filled = template.replace("无建设性意见=", "无建设性意见=是")
                .replace("无实质改进空间=", "无实质改进空间=是");
        var state = ReviewIssues.evaluate(List.of(filled.replace("\n", "\r\n")));
        assertTrue(state.clear());
        assertTrue(state.improvementsExhausted());
    }

    @Test void closingOneItemPreservesTheOthersWithStableIds() {
        var second = ReviewIssues.template(List.of(PAIR));
        assertTrue(second.contains("第 2 节补 x=y 的情形"));
        assertTrue(second.contains("处理.1.2="));
        var revised = second.replace("处理.1.1=\n", CLOSE).replace("\n意见=\n", "\n意见=第 4 节补常数范围\n");
        var third = ReviewIssues.template(List.of(PAIR, revised));
        assertFalse(third.contains("处理.1.1="));
        assertTrue(third.contains("处理.1.2="));
        assertTrue(third.contains("处理.2.1="));
        var state = ReviewIssues.evaluate(List.of(PAIR, revised, CLEAN));
        assertFalse(state.clear());
        assertFalse(state.improvementsExhausted());
        assertTrue(state.summary().contains("1.2、2.1"));
        var closed = ReviewIssues.evaluate(List.of(PAIR, revised, CLEAN,
                "处理.1.2=补前提 | 引理 A\n处理.2.1=写明范围 | 见第 4 节\n" + CLEAN));
        assertTrue(closed.clear());
        assertTrue(closed.improvementsExhausted());
    }

    @Test void onlyTheLatestDeclarationsCountAndTheyAreSeparate() {
        var partial = ReviewIssues.evaluate(List.of(CLEAN, "无建设性意见=是"));
        assertTrue(partial.clear());
        assertFalse(partial.improvementsExhausted());
        var other = ReviewIssues.evaluate(List.of(CLEAN, "无建设性意见=否\n无实质改进空间=是"));
        assertFalse(other.clear());
        assertTrue(other.improvementsExhausted());
    }

    @Test void aDeferredChangeOrMissingRecheckStaysOpenUntilVerifiedByOriginalId() {
        for (String detail : List.of("首行尚未修改，下一轮再补 | 新版第二段", "已修改 | 仍未逐项复核",
                "已修改 | 尚未复核原文", "下一轮再补 | 第 3 页", "此项暂缓处理 | 见第 2 节")) {
            String note = "处理.1.1=" + detail + "\n" + CLEAN;
            var archived = List.of("意见=首行补有限性条件", note, CLEAN);
            var pending = ReviewIssues.evaluate(archived);
            assertFalse(pending.clear());
            assertEquals(List.of("1.1"), pending.pending());
            assertFalse(ReviewIssues.hasDisposition(note));
            assertTrue(ReviewIssues.template(archived).contains("处理.1.1="));
            assertFalse(pending.summary().contains(detail));
            var corrected = new java.util.ArrayList<>(archived);
            corrected.add("处理.1.1=已补有限性，未修改结论 | 第三版首行已复核，无未解决意见\n" + CLEAN);
            assertTrue(ReviewIssues.evaluate(corrected).clear());
        }
    }

    @Test void rejectsUnknownDuplicateOrUnsubstantiatedClosures() {
        invalid(PAIR + "\n" + CLOSE);
        invalid(PAIR, CLOSE, CLOSE);
        invalid(PAIR, CLOSE + CLOSE);
        invalid(PAIR, "处理.1.3=补证 | 第三节");
        invalid(PAIR, "处理.1.1=已改");
        invalid(PAIR, "处理.1.1=补证 |  ");
        invalid(PAIR, "处理.1.1= | 第 2 节");
        invalid(PAIR, "处理.1.1=修改说明 | 复核依据");
        invalid(PAIR, "处理.1.1=已改 | 待复核");
        invalid(PAIR, "处理.1.1=补引理 ||");
    }

    @Test void rejectsAmbiguityRatherThanIgnoringUnparsedLines() {
        invalid("意见=补证\n无建设性意见=是");
        invalid("意见=补证\n无实质改进空间=是");
        invalid("无建设性意见=是\n无建设性意见=否");
        invalid("无建设性意见=不确定");
        invalid(CLEAN + "意建=补证");
        invalid(CLEAN + "这行没有等号");
    }

    @Test void summariesExcludePrivateNotesAndTheirDisposition() {
        var state = ReviewIssues.evaluate(List.of("意见=private.pdf\n意见=note1", "处理.1.1=note2 | note3"));
        assertTrue(state.summary().contains("1.2"));
        assertFalse(state.summary().contains("note"));
        assertFalse(state.summary().contains("private"));
    }

    private static void invalid(String... forms) {
        assertThrows(IllegalArgumentException.class, () -> ReviewIssues.evaluate(List.of(forms)));
    }
}
