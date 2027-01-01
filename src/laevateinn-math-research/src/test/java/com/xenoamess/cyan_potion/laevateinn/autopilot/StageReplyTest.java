package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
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
                VALID.replace("\"COMPLETE\"", "false"),
                VALID.replace("已检查有限和。证明已写完。", "已检查有限和。"),
                VALID.replace("已检查有限和。证明已写完。", "Proof finished."),
                VALID.replace("\"quote\":\"证明已写完。\"", "\"quote\":\" \""),
                VALID.replace("[]", "[1]"), VALID.replace("[]", "[null]"), VALID.replace("[]", "[\" \"]"),
                VALID.replace("[]", "{}"),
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

    @Test void repairChecksDecodedEscapesEvenAfterTheFirstBrokenField() throws IOException {
        StageReply.checkForRepair(VALID);
        StageReply.checkForRepair("{broken \"formula\":\"\\\\frac{1}{2}\"}");
        StageReply.checkForRepair("{broken \"note\":\"\\u6d4b\\u8bd5\"}");
        for (String material : List.of("\"api\\u004bey\":\"private-example\"",
                "\"note\":\"\\u0073k-private-example\"", "\"note\":\"Bearer\\tprivate-example\"",
                "\"link\":\"https:\\/\\/demo:private-example@example.test/\"",
                "\"note\":\"\\u005cu0073k-private-example\"", "\"note\":\"private-example\\u200b\"",
                "\"note\":\"\\u002ftmp/private-example\"")) {
            var failure = assertThrows(StageReply.Invalid.class,
                    () -> StageReply.checkForRepair("{broken " + material + "}"));
            assertFalse(failure.toString().contains("private-example"));
            assertNull(failure.getCause());
        }
    }

    @Test void repairTreatsBareTeXOutsideJsonAsText() throws IOException {
        StageReply.checkForRepair("正文 $\\frac{1}{2}$，再核对 $\\forall x, x=x$。");
        StageReply.checkForRepair("\\begin{aligned}\n  \\beta &= \\binom{n}{2}\n\\end{aligned}");
        StageReply.checkForRepair("草稿 $f:\\mathbb{R}\\to\\mathbb{R}$");
        assertThrows(StageReply.Invalid.class, () -> StageReply.checkForRepair("Bearer\\tordinary-example"));
    }

    @Test void repairStillRejectsHiddenControlsAndEscapedPathsInBrokenJson() {
        for (String value : List.of("\\bprivate-example", "\\fprivate-example", "\\u000Bprivate-example",
                "\\uD800private-example", "\\u005cu200Bprivate-example", "\\u0044\\u003a\\u005cprivate-example",
                "D:\\\\mathbb{R}\\\\to\\\\mathbb{R}\\\\private-example.pdf", "password\\u003a private-example")) {
            String reply = "{broken \"formula\":\"$\\\\frac{1}{2}$\",\"note\":\"" + value + "\"}";
            var failure = assertThrows(StageReply.Invalid.class, () -> StageReply.checkForRepair(reply));
            assertFalse(failure.toString().contains("private-example"));
            assertNull(failure.getCause());
        }
    }

    @Test void allStepsAndRolesAcceptLargeEnvelopesAndKeepTheFinalGap() throws IOException {
        String longBody = "p".repeat((1 << 20) + 1);
        String quote = "乙".repeat(1025);
        String summary = "甲".repeat(4097) + quote;
        String gap = "丙".repeat(513);
        String envelope = """
                {"status":"INCOMPLETE","summary":"%s","quote":"%s","gaps":[%s"%s"],
                 "data":{"body":"%s","rows":[%s100000]}}
                """.formatted(summary, quote, "\"待查\",\n".repeat(10_000), gap, longBody, "0,".repeat(65_536));
        for (int step = 1; step <= 7; step++) {
            for (boolean blind : List.of(false, true)) {
                var reply = StageReply.parse(envelope, step, blind);
                assertEquals(summary, reply.summary());
                assertEquals(quote, reply.quote());
                assertEquals(10_001, reply.gaps().size());
                assertEquals(gap, reply.gaps().getLast());
                var data = reply.data();
                assertEquals(longBody.length(), data.get("body").textValue().length());
                assertEquals(100000, data.at("/rows/65536").intValue());
            }
        }
        assertEquals(StageReply.parse(VALID), StageReply.parse(" ".repeat(1 << 20) + VALID));
    }

    @Test void harmlessVariationsKeepTheReportedMeaningAndEveryGap() throws IOException {
        String relaxed = VALID.replace("COMPLETE", " complete ")
                .replace("[]", "\"仍须核对\"").replace("\"data\":", "\"extra\":0,\"data\":");
        var reply = StageReply.parse("\ufeff" + relaxed.substring(0, relaxed.length() - 1) + ",}");
        assertEquals(StepReport.Meaning.COMPLETE, reply.meaning());
        assertEquals(List.of("仍须核对"), reply.gaps());
        assertEquals(StageReply.parse(VALID).data(), reply.data());
        reject(relaxed.replace("\"extra\":0", "\"extra\":{\"receipt\":true}"));
        reject(relaxed.replace("\"extra\":0", "\"extra\":\"Bearer private-example\""));
        problem(relaxed.replace("\"extra\":0", "\"Status\":\"BLOCKED\""), "status 有重复写法");
    }

    @Test void recoversOnlyEnvelopeLabelsAndPreservesLiteralNewlinesAndStageKeys() throws IOException {
        String original = VALID.replace("\"body\"", "\" Body \"");
        String relaxed = original.replace("\"status\"", "STATUS").replace("\"summary\"", "\" Ｓｕｍｍａｒｙ \"")
                .replace("\"quote\"", "\"Quote\"").replace("\"gaps\"", "gaps").replace("\"data\"", "DATA")
                .replace("\\nUse", "\nUse");
        for (boolean blind : List.of(false, true)) {
            assertEquals(StageReply.parse(original), StageReply.parse(relaxed, 5, blind));
        }
        assertThrows(StageReply.Invalid.class, () -> StageReply.checkedDocument(relaxed));
        reject(relaxed.replace("STATUS:", "Status:\"COMPLETE\",STATUS:"));
        reject(relaxed.replace("\"Quote\":", "\" ＱＵＯＴＥ \":\"证明已写完。\",\"Quote\":"));
        reject(relaxed.replace("\nUse", "\u0001Use"));
        reject(relaxed.replace("DATA:", "receipt:true,DATA:"));
        reject(relaxed + " {}");
    }

    @Test void serializedObjectsAreDecodedOnlyAtObjectBoundariesAndCheckedAgain() throws IOException {
        var expected = StageReply.parse(VALID);
        var data = expected.data().toString();
        for (String text : List.of(encoded(VALID), withData(encoded(data)), encoded(withData(encoded(data))))) {
            assertEquals(expected, StageReply.parse(text));
            StageReply.checkForRepair(text);
        }
        assertEquals(List.of("[]"), StageReply.parse(VALID.replace("[]", "\"[]\"")).gaps());
        reject(encoded(VALID + VALID));
        reject(encoded(encoded(VALID)));
        for (String invalid : List.of(data + " {}", "{\"body\":1,\"body\":2}", "{\"receipt\":{}}",
                "{\"note\":\"Bearer private-example\"}", "{\"note\":\"\\u0073k-private-example\"}")) {
            reject(withData(encoded(invalid)));
        }
        for (String hidden : List.of("{\"note\":\"first\\nAuthor: Private Example\"}",
                "{\"note\":\"first\\n/tmp/private-example\"}", "{broken \"note\":\"Bearer\\tprivate-example\"}")) {
            assertThrows(StageReply.Invalid.class, () -> StageReply.checkForRepair(withData(encoded(hidden))));
            assertThrows(StageReply.Invalid.class, () -> StageReply.checkForRepair(encoded(withData(hidden))));
            String unicode = encoded(hidden).replace("\\\"", "\\u0022").replace("\\\\", "\\u005c");
            assertThrows(StageReply.Invalid.class, () -> StageReply.checkForRepair(withData(unicode)));
        }
    }

    @Test void repairNeverResendsUnverifiedQueriesFromAnInvalidDraft() throws IOException {
        String base = "https://example.org/search";
        StageReply.checkForRepair("[原文](" + base + "?doi=10.1234%2Fgraphs#page=8)。");
        StageReply.checkForRepair("{\"sourceUrls\":[\"" + base + "?article=42#theorem-2\"]}");
        for (String suffix : List.of("?q=private-example", "?id=2&sig=private-example", "#session=private-example",
                "?page=2\\u0026q=private-example", "\\u003f%73ignature=private-example", "/login?id=42")) {
            String bad = "{broken \"sourceUrls\":[\"" + base + suffix + "\"]}";
            for (String answer : List.of(bad, bad.replace("/", "\\/"), withData(encoded(bad)))) {
                var failure = assertThrows(StageReply.Invalid.class, () -> StageReply.checkForRepair(answer));
                assertFalse(failure.getMessage().contains("private-example"));
            }
        }
    }

    @Test void summaryLanguageDoesNotChangeValidationForEitherRole() throws Exception {
        for (String result : List.of("Proof checked.", "Preuve vérifiée.", "証明を確認。", "تم التحقق.")) {
            String reply = VALID.replace("已检查有限和。", "").replace("证明已写完。", result);
            for (boolean independent : List.of(false, true)) {
                assertEquals(result, StageReply.parse(reply, 4, independent).summary());
            }
            problem(reply.replace("\"quote\":\"" + result, "\"quote\":\"unrelated"), "quote");
        }
    }

    private static String encoded(String text) { return TextNode.valueOf(text).toString(); }

    @Test void invalidExplainsTheFieldOrPositionWithoutEchoingTheReport() {
        problem(VALID.replace("\"data\":", "\"private-example\":"), "缺少 data");
        problem(VALID.replace("\"COMPLETE\"", "\"private-example\""), "status");
        problem(VALID.replace("已检查有限和。证明已写完。", "未完成。"), "quote");
        problem(VALID.replace("已检查有限和。证明已写完。", " "), "summary");
        problem(VALID.replace("[]", "[\"待查\",false]"), "gaps 第 2 项");
        problem(withData("[]"), "data");
        problem(withData("{\"issues\":[{}, {\"private-example\":\"Bearer private-example\"}]}"), "issues 第 2 项");
        problem(withData("{\"body\":\"private-example\\u200B\"}"), "body 含隐藏字符");
        problem(withData("{\"body\":\"Bearer private-example\"}"), "body 疑似包含凭据");
        problem(withData("{\"private-example\":0,\"private-example\":1}"), "重复");
        problem(VALID + " null", "多余");
        problem("{\n\"private-example\":", "第 2 行");
        problem("{\"body\":\"\\q\"}", "转义");
        problem(withData("{\"n\":1e100000000}"), "指数");
        problem(withData("{\"n\":" + "[".repeat(35) + "0" + "]".repeat(35) + "}"), "嵌套");
        problem(withData("{\"n\":" + "9".repeat(1200) + "}"), "数值");
    }

    private static void problem(String malformed, String reason) {
        var failure = assertThrows(StageReply.Invalid.class, () -> StageReply.parse(malformed));
        assertTrue(failure.getMessage().contains(reason), failure.getMessage());
        assertFalse(failure.toString().contains("private-example"));
        assertNull(failure.getCause());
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
        }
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
        assertFalse(instruction.contains("最多"));
        assertTrue(instruction.contains("本机独立核验"));
    }

    private static String withData(String material) {
        return VALID.substring(0, VALID.indexOf("\"data\":")) + "\"data\":" + material + "}";
    }

    private static void reject(String input) {
        var failure = assertThrows(StageReply.Invalid.class, () -> StageReply.parse(input));
        assertFalse(failure.toString().contains("private-example"));
        assertNull(failure.getCause());
    }
}
