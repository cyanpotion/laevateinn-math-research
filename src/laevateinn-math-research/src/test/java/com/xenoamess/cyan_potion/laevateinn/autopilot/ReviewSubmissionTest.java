package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReviewSubmissionTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String QUOTE = "A path has two endpoints.";
    private static final String SECRET = "private-fixture-marker";
    private static final String DIGEST = "b".repeat(64);

    private static ObjectNode blind() {
        var data = JSON.createObjectNode().put("basis", "R1").put("excerpt", QUOTE).put("review", "核对路径定义")
                .put("noAdvice", false).put("exhausted", false);
        data.putArray("issues").add("请在第一段列出适用条件");
        var scores = data.putObject("scores");
        var row = scores.putObject("基础·本轮自定义维度").put("score", 4.5).put("at", "首段")
                .put("reason", "说明路径定义").put("gap", "无").put("confidence", "高");
        scores.set("已验证贡献·本轮自定义维度", row.deepCopy().putNull("score"));
        for (int i = 1; i < 10; i++) scores.set("基础·维度" + i, row.deepCopy());
        scores.set("已验证贡献·维度1", row.deepCopy().putNull("score"));
        return data;
    }

    private static ObjectNode main() {
        var data = JSON.createObjectNode().put("excerpt", QUOTE).put("impact", "复核原稿首段").put("clear", false)
                .putNull("replacement");
        data.putArray("resolutions").addObject().put("id", "3.2").put("change", "补入路径定义").put("excerpt", QUOTE);
        return data;
    }

    private static ObjectNode adjudication() {
        var sheet = JSON.createObjectNode().put("previous", "auto-43d24147-0db2-44c4-ac3c-4ec580a7f25e");
        sheet.putObject("differences").putObject("基础·成果深度").put("previous", 4.5).put("current", 3)
                .put("excerpt", QUOTE).put("reason", "端点计数只覆盖路径，不能推广到一般图。");
        return sheet;
    }

    @Test void onlyTheCoordinatorCanSubmitScoreDifferencesIncludingDuringSupplementaryReview() throws IOException {
        var main = main();
        var blind = blind();
        for (var data : List.of(main, blind)) data.set("adjudication", adjudication());
        for (boolean supplement : List.of(false, true)) {
            if (supplement) {
                main.put("reviewRules", DIGEST);
                blind.put("reviewRules", DIGEST);
            }
            var before = main.deepCopy();
            ReviewSubmission.validate(main, false);
            assertEquals(before, main);
            invalid(blind, true, "adjudication");
        }
        invalid(main.put(SECRET, SECRET), false, "多余字段");
    }

    @Test void malformedAdjudicationKeepsSpecificCorrectionHintsWithoutRepeatingUntrustedText() {
        var main = main();
        invalid(main.putNull("adjudication"), false, "data.adjudication");
        var sheet = adjudication();
        main.set("adjudication", sheet);
        var row = (ObjectNode) sheet.at("/differences/基础·成果深度");
        row.put("previous", 4.25);
        invalid(main, false, "半分");
        row.put("previous", 4.5).put("current", 5.5);
        invalid(main, false, "0 至 5");
        row.put("current", 3).put(SECRET, SECRET);
        invalid(main, false, "data.adjudication");
        row.remove(SECRET);
        sheet.put("previous", SECRET);
        invalid(main, false, "UUID");
    }

    @Test void anEvidenceOnlyResolutionNamesOneKindOfSupportAndNeverSuppliesItsOwnAuthority()
            throws Exception {
        for (String field : List.of("proofTargets", "sourceUrls")) {
            var data = main();
            var row = (ObjectNode) data.at("/resolutions/0");
            var array = row.putArray(field);
            invalid(data, false, field);
            array.add(field.equals("proofTargets") ? "Example.endpoints" : "https://example.org/article");
            ReviewSubmission.validate(data, false);
            row.put("before", QUOTE);
            invalid(data, false, "仅可选填一种");
            row.remove("before");
            array.add("bad\nline");
            invalid(data, false, field);
        }
        var data = main();
        var row = (ObjectNode) data.at("/resolutions/0");
        row.putArray("proofTargets").add("Example.endpoints");
        row.putArray("sourceUrls").add("https://example.org/article");
        invalid(data, false, "仅可选填一种");
    }

    private static void invalid(JsonNode data, boolean independent, String field) {
        var before = data.deepCopy();
        var error = assertThrows(IOException.class, () -> ReviewSubmission.validate(data, independent));
        assertTrue(error.getMessage().contains(field), error::getMessage);
        assertFalse(error.getMessage().contains(SECRET));
        assertEquals(before, data);
    }

    @Test void checksBothRolesAndSupplementaryDigestsWithoutOpeningLocalRecords() throws IOException {
        for (boolean independent : List.of(true, false)) {
            var data = independent ? blind() : main();
            var before = data.deepCopy();
            ReviewSubmission.validate(data, independent);
            assertEquals(before, data);
            ReviewSubmission.validate(data.put("reviewRules", DIGEST), independent);
            invalid(data.put("reviewRules", SECRET), independent, "reviewRules");
            data.remove("reviewRules");
            invalid(data.put(SECRET, SECRET), independent, "多余字段");
        }
        invalid(blind().put("noAdvice", true), true, "issues");
        invalid(blind().put("exhausted", "false"), true, "exhausted");
        invalid(blind().put("excerpt", " "), true, "excerpt");
        invalid(blind().put("review", "同上"), true, "review");
        invalid(main().put("impact", "首段\n" + SECRET), false, "impact");
        var omitted = main();
        omitted.remove("replacement");
        invalid(omitted, false, "replacement");
    }

    @Test void shortFormulasStillNeedRealSingleLineCitations() throws IOException {
        var report = blind().put("excerpt", "$0=1$");
        ReviewSubmission.validate(report, true);
        ReviewStage.checkBlindDelivery(new Stage.Answer(report, "test", false), QUOTE + "\n$0=1$", null, null);
        report.put("excerpt", "short");
        assertThrows(StageReply.Invalid.class, () -> ReviewStage.checkBlindDelivery(
                new Stage.Answer(report, "test", false), QUOTE + "\n$0=1$", null, null));
        var data = main().put("excerpt", "$0=0$");
        var row = (ObjectNode) data.at("/resolutions/0");
        row.put("before", "$0=1$").put("excerpt", "$0=0$");
        ReviewSubmission.validate(data, false);
        for (String bad : new String[]{null, "  ", "a\n" + SECRET}) {
            row.put("before", bad);
            invalid(data, false, "第 1 项.before");
        }
        row.put("before", "$0=1$").put("excerpt", " ");
        invalid(data, false, "第 1 项.excerpt");
    }

    @Test void givesAFieldAndIndexWithoutReturningScoreNamesOrValues() throws Exception {
        var data = blind();
        var row = (ObjectNode) data.at("/scores/基础·本轮自定义维度");
        ReviewSubmission.validate(data, true);
        row.put("score", "不适用");
        ReviewSubmission.validate(data, true);
        for (var bad : List.of("\"4.5\"", "4.25", "5.5", "-0.5", "false", "{}")) {
            row.set("score", JSON.readTree(bad));
            invalid(data, true, "第 1 项.score");
        }
        row.put("score", 4).put("at", "无");
        invalid(data, true, "第 1 项.at");
        row.put("at", "首段").put("reason", "The endpoint count holds for paths.");
        ReviewSubmission.validate(data, true);
        row.put("reason", "Line 1\n" + SECRET);
        invalid(data, true, "第 1 项.reason");
        row.put("reason", "逐句复核");
        ((ObjectNode) data.at("/scores/已验证贡献·本轮自定义维度")).put("score", "不适用");
        invalid(data, true, "第 2 项.score");
        var rogue = blind();
        rogue.withObject("/scores").putNull(SECRET);
        invalid(rogue, true, "第 13 项");
        var partial = blind();
        partial.withObject("/scores").remove("基础·维度9");
        invalid(partial, true, "10 个基础项");
    }

    @Test void rejectsOnlyStructuralErrorsInDispositionsAndDrafts() throws IOException {
        var data = main();
        var first = (ObjectNode) data.at("/resolutions/0");
        var rows = data.withArray("resolutions");
        rows.add(first.deepCopy());
        invalid(data, false, "第 2 项.id");
        rows.remove(1);
        first.put("change", "说明 | " + SECRET);
        invalid(data, false, ".change");
        first.put("change", "已补齐定义");
        data.putNull("proofDraft");
        invalid(data, false, "proofDraft");
        data.putObject("replacement").put("title", "Natural numbers").put("body", "Each number equals itself.\nProof. Reflexivity.");
        invalid(data.put("clear", true), false, "clear");
        data.put("clear", false);
        var edit = (ObjectNode) data.get("replacement");
        var before = edit.path("body").textValue();
        edit.put("body", before + "\n$\\badcommand$");
        invalid(data, false, "data.replacement.body 第 3 行第 2 列");
        edit.put("body", before);
        var draft = data.putObject("proofDraft");
        var proof = draft.putObject("data");
        proof.putArray("claims").addObject().put("line", 1).put("statement", "Each number equals itself.")
                .put("target", "Example.identity").put("premises", "无").put("evidenceLine", 2);
        invalid(data, false, "declarations");
        proof.putArray("declarations").addObject().put("target", "Example.identity")
                .put("statement", "(n : Nat) : n = n").put("proof", "rfl");
        ReviewSubmission.validate(data, false);
        draft.put("rulesVersion", DIGEST);
        ReviewSubmission.validate(data, false);
        ((ObjectNode) proof.at("/declarations/0")).put("target", SECRET);
        invalid(data, false, "declarations");
    }

    @Test void neverTruncatesLateFieldsOrCountsIssuesAgainstTheWholeReply() throws IOException {
        var independent = blind();
        var main = main().put("impact", "核对各句语义。".repeat(20_000));
        var issues = independent.withArray("issues");
        var resolutions = main.withArray("resolutions");
        for (int i = 0; i < 10_000; i++) {
            issues.add("请核对第 " + i + " 行");
            resolutions.addObject().put("id", "4." + (i + 1)).put("change", "补入适用条件").put("excerpt", QUOTE);
        }
        ReviewSubmission.validate(independent, true);
        ReviewSubmission.validate(main, false);
        issues.add("Check the endpoint count in the first paragraph.");
        ReviewSubmission.validate(independent, true);
        issues.set(10_001, JSON.getNodeFactory().textNode("Line 1\n" + SECRET));
        invalid(independent, true, "第 10002 项");
        resolutions.addObject().put("id", "5.1").put("change", "补入条件").putNull("excerpt");
        invalid(main, false, "第 10002 项.excerpt");
    }
}
