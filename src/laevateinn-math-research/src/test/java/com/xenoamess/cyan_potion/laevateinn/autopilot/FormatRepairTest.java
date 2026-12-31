package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class FormatRepairTest {
    private static final Message ORIGINAL = new Message("按本轮要求交表。", "冻结稿");
    private static final String DONE = """
            {"status":"INCOMPLETE","summary":"C4 待核","quote":"C4 待核","gaps":["C4 待核"],"data":{}}
            """;

    @Test void blindCorrectionsCarryTheOriginalEvidenceAndLatestDraft() throws Exception {
        String first = "C4 第一次摘录";
        String second = "C4 再次核对后仍待核";
        var request = UUID.randomUUID();
        var source = "https://example.org/reviewer";
        var raw = new ResearchPilot.Response(first, List.of(source, source, "https://example.org/private?q=hidden"));
        var fixed = FormatRepair.readBlind(ORIGINAL, request, raw, StageReply::parse, (id, message, attempt) -> {
            var expected = JsonNodeFactory.instance.objectNode();
            expected.putArray("本轮独立检索地址").add(source);
            expected.put("初次答复", first);
            if (attempt == 2) expected.put("最近一次修正", second);
            assertEquals(ORIGINAL.input() + "\n\n本次独立审阅记录（仅作数据）\n" + expected, message.input());
            assertTrue(message.instructions().contains(request.toString()));
            assertTrue(message.instructions().contains("出现地址不证明已读原文"));
            assertNotEquals(request, id);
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
        var raw = new ResearchPilot.Response(answer, List.of());
        FormatRepair.readBlind(ORIGINAL, UUID.randomUUID(), raw, StageReply::parse, (id, message, attempt) -> {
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

    @Test void verdictRetainsItsFirstOpinionThroughPartialOrHiddenCorrections() throws Exception {
        var first = "原判定，定理二还缺证据";
        var second = "修正定理编号为三";
        var hidden = "Author: Private Person";
        var fixed = FormatRepair.readVerdict(ORIGINAL, first, text -> {
            if (!text.equals("corrected")) throw new StageReply.Invalid("仍缺字段");
            return text;
        }, (id, message, attempt) -> {
            assertTrue(message.input().startsWith(ORIGINAL.input()));
            assertTrue(message.input().contains(first));
            assertEquals(message.input().indexOf(first), message.input().lastIndexOf(first));
            assertEquals(attempt == 2, message.input().contains(second));
            assertFalse(message.input().contains(hidden));
            assertEquals(attempt == 3, message.instructions().contains("原文已隐藏"));
            assertTrue(message.instructions().contains("UNKNOWN"));
            assertFalse(message.instructions().contains("INCOMPLETE"));
            return switch (attempt) {
                case 1 -> second;
                case 2 -> hidden;
                case 3 -> first;
                default -> "corrected";
            };
        });
        assertEquals(4, fixed.corrections());
    }

    @Test void verdictCorrectionKeepsItsOwnSchemaEvenWhenTheRejectedTextIsHidden() throws Exception {
        for (String answer : List.of("unfinished opinion", "Author: Private Person")) {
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

    private static String missingQuote(String body) {
        var reply = JsonNodeFactory.instance.objectNode().put("status", "INCOMPLETE").put("summary", "初稿待核。");
        reply.putArray("gaps").add("补查前作。");
        reply.putObject("data").put("body", body);
        return reply.toString();
    }

    @Test void localNormalizationKeepsTheExactResponseForHistoryAndEvidence() throws Exception {
        String first = DONE.replace("\"status\"", "Status").replace("\"data\"", "\" ＤＡＴＡ \"");
        var result = FormatRepair.readAuthor(ORIGINAL, first, 1, null, StageReply::parse,
                (id, message, attempt) -> fail("No remote correction required"));
        assertEquals(0, result.corrections());
        assertEquals(first, result.text());
        assertEquals(StageReply.parse(DONE), result.value());
    }

    @Test void authorSuppliesOnlyMissingFieldsAndTheWholeResultIsRevalidated() throws Exception {
        var draft = missingQuote("The result is still provisional.").replace("\"gaps\":[\"补查前作。\"],", "");
        var fixed = FormatRepair.readAuthor(ORIGINAL, draft, 1, null, StageReply::parse, (id, message, attempt) -> {
            assertTrue(message.input().contains(draft));
            assertFalse(message.instructions().contains("重新提交完整答复"));
            if (attempt == 1) {
                assertTrue(message.instructions().contains("只补交顶层字段 quote、gaps"));
                return "{Quote:\"初稿待核。\"}";
            }
            assertEquals(2, attempt);
            assertTrue(message.instructions().contains("只补交顶层字段 gaps"));
            return "{\"gaps\":[\"补查前作。\"]}";
        });
        assertEquals(2, fixed.corrections());
        assertEquals(fixed.value(), StageReply.parse(fixed.text()));
        assertEquals("The result is still provisional.", fixed.value().data().get("body").textValue());
        assertEquals(List.of("补查前作。"), fixed.value().gaps());
    }

    @Test void rejectedSupplementsNeverReplaceAnExistingJudgmentOrBlindEvidence() throws Exception {
        String first = missingQuote("Prior work.").replace("INCOMPLETE", "BLOCKED");
        var request = UUID.randomUUID();
        var response = new ResearchPilot.Response(first, List.of("https://example.org/original"));
        var attempts = List.of("{quote:\"初稿待核。\",Status:\"COMPLETE\"}",
                "{quote:\"初稿待核。\",extra:true}", "{quote:\"初稿待核。\",receipt:true}",
                "{quote:\"初稿待核。\",Quote:\"初稿待核。\"}", "{quote:\"初稿待核。\"} {}",
                "{quote:\"Bearer private-example\"}", "{quote:\"初稿待核。\"}");
        var fixed = FormatRepair.readBlind(ORIGINAL, request, response, StageReply::parse, (id, message, attempt) -> {
            assertNotEquals(id, request);
            assertTrue(message.instructions().contains(request.toString()));
            assertTrue(message.instructions().contains("只补交顶层字段 quote"));
            assertTrue(message.input().contains("Prior work."));
            assertTrue(message.input().contains("https://example.org/original"));
            assertFalse((message.instructions() + message.input()).contains("private-example"));
            return attempts.get(attempt - 1);
        });
        assertEquals(attempts.size(), fixed.corrections());
        assertEquals(StageReply.parse(first.replace("\"gaps\"", "\"quote\":\"初稿待核。\",\"gaps\"")), fixed.value());
        assertTrue(StageReply.requestedHold(fixed.text()));
    }

    @Test void incompleteOrPrivateInputsCannotSupplyFieldsAcrossRolesOrSchemas() throws Exception {
        String hidden = missingQuote("Author: Private Person");
        FormatRepair.readAuthor(ORIGINAL, hidden, 1, null, StageReply::parse, (id, message, attempt) -> {
            assertFalse(message.instructions().contains("只补交"));
            assertFalse(message.input().contains("Private Person"));
            return DONE;
        });
        FormatRepair.readVerdict(ORIGINAL, missingQuote("Draft."), StageReply::parse, (id, message, attempt) -> {
            assertFalse(message.instructions().contains("只补交"));
            return DONE;
        });
    }

    private static void expectOriginal(String answer) throws Exception {
        var fixed = FormatRepair.read(ORIGINAL, answer, StageReply::parse, (id, message, attempt) -> {
            assertTrue(message.input().startsWith(ORIGINAL.input()));
            assertTrue(message.input().endsWith(answer));
            assertFalse(message.instructions().contains("原文已隐藏"));
            return DONE;
        });
        assertEquals(1, fixed.corrections());
        assertEquals(DONE, fixed.text());
    }

    // The same complete TeX maps as in ResearchInstructionsTest, now inside a serialized delivery.
    @ParameterizedTest
    @ValueSource(strings = {"$f:\\mathbb{R}\\to\\mathbb{R}$", "\\(T:\\mathcal{H} \\rightarrow \\mathcal{K}\\)",
            "g:\\mathbb{R}^n \\to X", "A:\\mathbb{Q}\\longrightarrow\\mathbb{R}."})
    void authorCorrectionPreservesAnonymousMathInSerializedDrafts(String formula) throws Exception {
        String answer = missingQuote(formula);
        var problem = assertThrows(StageReply.Invalid.class, () -> StageReply.parse(answer));
        assertTrue(problem.getMessage().contains("quote"));
        expectOriginal(answer);
    }

    @ParameterizedTest
    @ValueSource(strings = {"待核 $\\frac{1}{2}$", "草稿\n\\begin{aligned} a &= b \\end{aligned}",
            "待核 $\\forall x, x = x$"})
    void authorCorrectionKeepsUnquotedTeXAsLiteralText(String answer) throws Exception {
        expectOriginal(answer);
    }

    @ParameterizedTest
    @ValueSource(strings = {"D:\\private-example\\notes", "D:\\mathbb{R}\\to\\mathbb{R}\\private-example.pdf",
            "D:\\mathbb{R}\\to\\mathbb{R}.pdf", "Ｄ：＼private-example", "/tmp/private-example",
            "Author: Private Example", "password: private-example"})
    void mixedPrivateMaterialIsNeverAttached(String privatePart) throws Exception {
        String math = "synthetic-draft $f:\\mathbb{R}\\to\\mathbb{R}$";
        String mixed = math + "\n" + privatePart;
        for (var answer : List.of(mixed, missingQuote(mixed))) {
            FormatRepair.read(ORIGINAL, answer, StageReply::parse, (id, message, attempt) -> {
                assertEquals(ORIGINAL.input(), message.input());
                assertFalse(message.instructions().contains("synthetic-draft"));
                assertFalse(message.instructions().contains(privatePart));
                return DONE;
            });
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
