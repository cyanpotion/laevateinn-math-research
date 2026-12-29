package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class FormatRepairTest {
    private static final Message ORIGINAL = new Message("按本轮要求交表。", "冻结稿");
    private static final String DONE = """
            {"status":"INCOMPLETE","summary":"C4 待核","quote":"C4 待核","gaps":["C4 待核"],"data":{}}
            """;

    @Test void blindCorrectionsIdentifyOnlyTheLatestUnfinishedAnswer() throws Exception {
        String first = "C4 第一次摘录";
        String second = "C4 再次核对后仍待核";
        var fixed = FormatRepair.readBlind(ORIGINAL, first, StageReply::parse, (id, message, attempt) -> {
            assertEquals(ORIGINAL.input() + "\n\n你在本次独立审阅中写下的待修答复\n"
                    + (attempt == 1 ? first : second), message.input());
            String instructions = message.instructions();
            assertTrue(instructions.startsWith(ORIGINAL.instructions()));
            assertTrue(instructions.contains("你本人在本次独立审阅中尚未交付完毕的答复"));
            assertTrue(instructions.contains("不能据此推断本次审阅是否已检索或核实原文"));
            assertTrue(instructions.contains("接触禁用材料或无法确认判断来源"));
            assertFalse(instructions.contains("沿用此前的判断"));
            return attempt == 1 ? second : DONE;
        });
        assertEquals(2, fixed.corrections());
        assertEquals("C4 待核", fixed.value().gaps().getFirst());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  ", "隐藏\u200B内容", "Author: Example Person"})
    void hiddenOrMissingAnswersCannotBeOfferedAsEvidence(String answer) throws Exception {
        FormatRepair.readBlind(ORIGINAL, answer, StageReply::parse, (id, message, attempt) -> {
            assertEquals(ORIGINAL.input(), message.input());
            String instructions = message.instructions();
            assertTrue(instructions.contains(answer == null || answer.isBlank() ? "待修答复为空" : "原文已隐藏"));
            assertTrue(instructions.contains("不得推测缺失内容"));
            assertFalse(instructions.contains("末尾附的是"));
            assertTrue(instructions.contains("不能自称独立"));
            return DONE;
        });
    }

    @Test void ordinaryCorrectionsDoNotAttributeMaterialToABlindReader() throws Exception {
        FormatRepair.read(ORIGINAL, "主笔对照表", StageReply::parse, (id, message, attempt) -> {
            assertTrue(message.input().endsWith("主笔对照表"));
            assertFalse((message.instructions() + message.input()).contains("本次独立审阅"));
            return DONE;
        });
    }
}
