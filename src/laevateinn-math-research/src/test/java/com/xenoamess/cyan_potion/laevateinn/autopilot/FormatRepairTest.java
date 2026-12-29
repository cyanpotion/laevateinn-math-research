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

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "hidden\u200Bprivate", "Author: Private Person", "{\"api\\u004bey\":\"private\"}"})
    void mainCorrectionCannotAskForAnUnavailableAnswer(String answer) throws Exception {
        var result = FormatRepair.read(ORIGINAL, answer, StageReply::parse, (id, message, attempt) -> {
            assertEquals(ORIGINAL.input(), message.input());
            assertFalse(message.instructions().contains("private"));
            assertFalse(message.instructions().contains("下方附上原资料和上一版输出"));
            assertTrue(message.instructions().contains("不要猜测、索取或恢复"));
            assertTrue(message.instructions().contains("INCOMPLETE"));
            return DONE;
        });
        assertEquals(1, result.corrections());
    }

    @Test void verdictCorrectionKeepsItsOwnSchemaEvenWhenTheRejectedTextIsHidden() throws Exception {
        for (String answer : java.util.List.of("unfinished opinion", "Author: Private Person")) {
            var result = FormatRepair.readVerdict(ORIGINAL, answer, text -> {
                if (text.equals(answer)) throw new StageReply.Invalid("缺少证据摘要。");
                return text;
            }, (id, message, attempt) -> {
                assertTrue(message.instructions().contains("缺少证据摘要"));
                assertTrue(message.instructions().contains("UNKNOWN"));
                assertTrue(message.instructions().contains("problem"));
                assertFalse(message.instructions().contains("INCOMPLETE"));
                assertFalse(message.instructions().contains("gaps"));
                assertFalse(message.input().contains("Private Person"));
                assertEquals(answer.startsWith("unfinished"), message.input().endsWith(answer));
                return "corrected";
            });
            assertEquals("corrected", result.value());
        }
    }

    @Test void ordinaryCorrectionsDoNotAttributeMaterialToABlindReader() throws Exception {
        FormatRepair.read(ORIGINAL, "主笔对照表", StageReply::parse, (id, message, attempt) -> {
            assertTrue(message.input().endsWith("主笔对照表"));
            assertFalse((message.instructions() + message.input()).contains("本次独立审阅"));
            return DONE;
        });
    }
}
