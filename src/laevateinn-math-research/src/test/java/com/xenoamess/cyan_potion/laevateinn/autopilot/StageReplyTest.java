package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

final class StageReplyTest {
    private static final String VALID = """
            {"status":"COMPLETE","summary":"已检查有限和。证明已写完。","quote":"证明已写完。",
             "gaps":[],"data":{"body":"A basic identity for pairs.\\nUse \\\\sum.","score":0.1234567890123456789}}
            """.strip();
    private static final String FENCE = "```";

    @Test void parsesBothRolesWithoutGrantingAnyReceiptOrRoundingNumbers() throws IOException {
        var main = StageReply.parse(VALID);
        assertEquals(StepReport.Meaning.COMPLETE, main.meaning());
        assertEquals("证明已写完。", main.quote());
        assertEquals(new BigDecimal("0.1234567890123456789"), main.data().get("score").decimalValue());
        assertEquals("A basic identity for pairs.\nUse \\sum.", main.data().get("body").textValue());
        ((ObjectNode) main.data()).remove("body");
        assertTrue(main.data().has("body"));
        assertFalse(main.toString().contains("证明"));
        var report = new StepReport("v1", main.summary(), main.meaning(), main.quote(), main.gaps(), List.of());
        assertFalse(report.gaps(1).isEmpty());

        String blind = """
                {"status":"INCOMPLETE","summary":"独立核查仍有遗漏。","quote":"仍有遗漏。",
                 "gaps":["核对原文第二页","确认引理的条件"],"data":{"issues":["需补出处"]}}
                """;
        var independent = StageReply.parse(blind);
        assertEquals(StepReport.Meaning.INCOMPLETE, independent.meaning());
        assertEquals(List.of("核对原文第二页", "确认引理的条件"), independent.gaps());
        assertThrows(UnsupportedOperationException.class, () -> independent.gaps().clear());
        assertFalse(independent.data().has("body"));
        assertTrue(main.gaps().isEmpty());
    }

    @Test void keepsClaimsAndGapsSeparateAndAcceptsOnlyOneJsonBlock() throws IOException {
        for (var status : StepReport.Meaning.values()) {
            String content = VALID.replace("COMPLETE", status.name()).replace("[]", "[\"仍须查证\"]");
            var parsed = StageReply.parse("  " + FENCE + "json\r\n" + content + "\r\n" + FENCE + "\n");
            assertEquals(status, parsed.meaning());
            assertEquals(List.of("仍须查证"), parsed.gaps());
        }
        String fenced = FENCE + "\n" + VALID + "\n" + FENCE;
        assertEquals(StageReply.parse(VALID), StageReply.parse(fenced));
        for (String invalid : List.of(VALID + VALID, VALID + " null", VALID + " 后记", "前言" + VALID,
                fenced + "\n" + fenced, fenced + "补充", FENCE + "py\n" + VALID + "\n" + FENCE,
                FENCE + "json\n" + VALID, VALID.replace("\"status\":", "\"status\":\"BLOCKED\",\"status\":"),
                VALID.replace("\"body\":", "\"bo\\u0064y\":\"first\",\"body\":"))) reject(invalid);
    }

    @Test void rejectsMissingUnexpectedOrCoercedFieldsAndFabricatedQuotes() {
        reject(null);
        for (String invalid : List.of("", "null", "[]", "{}", VALID.replace("\"status\":", "\"meaning\":"),
                VALID.replace("COMPLETE", "complete"), VALID.replace("\"COMPLETE\"", "false"),
                VALID.replace("已检查有限和。证明已写完。", "已检查有限和。"),
                VALID.replace("已检查有限和。", "").replace("证明已写完。", "Proof finished."),
                VALID.replace("\"quote\":\"证明已写完。\"", "\"quote\":\" \""),
                VALID.replace("[]", "[1]"), VALID.replace("[]", "[null]"), VALID.replace("[]", "[\" \"]"),
                VALID.replace("[]", "{}"), VALID.replace("\"data\":", "\"extra\":0,\"data\":"),
                VALID.replace("\"data\":", "\"receipts\":[],\"data\":"),
                VALID.replace("\"body\":", "\"receipts\":[{\"check\":\"PDF\"}],\"body\":"),
                withData("[]"), withData("null"))) {
            reject(invalid);
        }
    }

    @Test void rejectsDecodedCredentialsAndNeverIncludesTheOffendingTextInErrors() {
        for (String material : List.of("{\"api\\u004bey\":\"private-example\"}",
                "{\"OPENAI_API_KEY\":\"private-example\"}",
                "{\"nested\":[{\"refresh_token\":\"private-example\"}]}",
                "{\"nested\":[\"Bearer private-example\"]}",
                "{\"note\":\"ＡＰＩ＿ＫＥＹ＝private-example\"}",
                "{\"note\":\"\\u0073k-private-example\"}",
                "{\"note\":\"https://demo:private-example@example.test/\"}",
                "{\"note\":\"private-example\\u200B\"}")) {
            reject(withData(material));
        }
        reject(VALID.replace("已检查有限和。", "密码：private-example"));
        reject(VALID.replace("[]", "[\"Authorization: private-example\"]"));
        reject(VALID.replace("\"body\":", "\"private-example\":0,\"private-example\":2,\"body\":"));
    }

    @Test void boundsTheEnvelopeAndNestedStageMaterial() {
        reject(" ".repeat(1 << 20) + VALID);
        reject(VALID.replace("已检查有限和。", "甲".repeat(4096)));
        reject(VALID.replace("证明已写完。", "乙".repeat(1025)));
        reject(VALID.replace("[]", "[\"缺口\"" + ",\"缺口\"".repeat(48) + "]"));
        reject(VALID.replace("[]", "[\"" + "丙".repeat(513) + "\"]"));
        reject(VALID.replace("0.1234567890123456789", "[".repeat(35) + "0" + "]".repeat(35)));
        reject(VALID.replace("0.1234567890123456789", "1e100000000"));
        reject(VALID.replace("0.1234567890123456789", "9".repeat(129)));
        reject(withData("{\"rows\":[" + "0,".repeat(65_536) + "0]}"));
    }

    @Test void readsEveryClaimAndDeclarationInAFullManuscriptOrRevision() throws IOException {
        int count = 10_001;
        String claims = IntStream.rangeClosed(1, count).mapToObj(i -> """
                {"line":%d,"statement":"An identity for natural numbers.","target":"claim%d","premises":"无","evidenceLine":%d}
                """.formatted(i, i, i)).collect(Collectors.joining(",", "[", "]"));
        assertTrue(claims.length() > 1 << 20);
        String declarations = declarations(count);
        String data = "{\"claims\":" + claims + ",\"declarations\":" + declarations + "}";
        var fourth = StageReply.parse(withData(data), 4, false).data();
        assertEquals(count, fourth.get("claims").size());
        assertEquals(count, fourth.get("declarations").size());
        assertEquals("claim10001", fourth.at("/claims/10000/target").textValue());
        String revision = withData("{\"proofDraft\":{\"data\":" + data + "}}");
        for (int step : List.of(5, 6)) {
            assertEquals(fourth, StageReply.parse(revision, step, false).data().at("/proofDraft/data"));
            assertThrows(IOException.class, () -> StageReply.parse(revision, step, true));
        }
        reject(withData(data));
        assertThrows(IOException.class, () -> StageReply.parse(withData(data), 3, false));
    }

    @Test void acceptsProofBatchesAboveTheTokenLimitButStillChecksTheirLastItem() throws IOException {
        String items = declarations(12_000);
        String batch = withData("{\"claims\":[],\"proofBatch\":{\"key\":\"batch\",\"start\":1,\"items\":" + items + "}}");
        assertTrue(batch.length() < 1 << 20);
        assertEquals(12_000, StageReply.parse(batch, 4, false).data().at("/proofBatch/items").size());
        String offending = batch.replace("]}}}", ",{\"note\":\"Bearer private-example\"}]}}}");
        var failure = assertThrows(IOException.class, () -> StageReply.parse(offending, 4, false));
        assertFalse(failure.toString().contains("private-example"));
        assertNull(failure.getCause());
        assertThrows(IOException.class, () -> StageReply.parse(batch + " null", 4, false));
        reject(batch);
    }

    @Test void evenOnProofRoundsOnlyTheDesignatedArraysMayGrow() throws IOException {
        String proof = "p".repeat((1 << 20) + 1);
        var envelope = withData("{\"declarations\":[{\"proof\":\"" + proof + "\"}]}");
        assertEquals(proof, StageReply.parse(envelope, 4, false).data().at("/declarations/0/proof").textValue());
        for (String invalid : List.of(" ".repeat(1 << 20) + VALID,
                withData("{\"rows\":[" + "0,".repeat(65_536) + "0]}"),
                withData("{\"nested\":{\"claims\":[\"" + proof + "\"]}}"),
                withData("{\"claims\":[{\"proof\":\"" + proof + "\",\"proof\":1}]}"))) {
            assertThrows(IOException.class, () -> StageReply.parse(invalid, 4, false));
        }
        assertThrows(IOException.class, () -> StageReply.parse(envelope, 5, false));
    }

    private static String declarations(int count) {
        String item = "{\"statement\":\"(n : Nat) : n = n\",\"proof\":\"rfl\"}";
        return "[" + (item + ",").repeat(count - 1) + item + "]";
    }

    @Test void appendsTheActualRoleFormatLiterally() {
        String format = "data 只含 score 与原始条目。70% 不是本轮实测值。";
        String instruction = StageReply.instruction(format);
        for (var status : StepReport.Meaning.values()) assertTrue(instruction.contains(status.name()));
        for (String field : List.of("status", "summary", "quote", "gaps", "data")) {
            assertTrue(instruction.contains(field));
        }
        assertTrue(instruction.endsWith(format));
        assertTrue(instruction.contains("本机独立核验"));
    }

    private static String withData(String material) {
        return VALID.substring(0, VALID.indexOf("\"data\":")) + "\"data\":" + material + "}";
    }

    private static void reject(String input) {
        var failure = assertThrows(IOException.class, () -> StageReply.parse(input));
        assertFalse(failure.toString().contains("private-example"));
        assertNull(failure.getCause());
    }
}
