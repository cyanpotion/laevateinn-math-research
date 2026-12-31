package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

class JournalSubmissionTest {
    @Test void playerGuideContainsACompleteThreeRouteExample() throws IOException {
        String guide = Files.readString(Path.of("docs/delivery/02-journal.md"));
        String sample = guide.split("```json", 2)[1].split("```", 2)[0];
        var data = (ObjectNode) new JsonMapper().readTree(sample);
        var checks = CoordinatorDecision.forStage(new JournalStage());
        assertEquals(3, checks.size());
        assertTrue(CoordinatorDecision.assess(checks, data.remove("selfCheck"), false).isEmpty());
        JournalSubmission.validate(data);
        assertEquals(3, JournalStage.routes(data, LocalDate.of(2026, 12, 28)).size());
    }

    private static ObjectNode second(ObjectNode data) {
        return (ObjectNode) data.at("/routes/1");
    }

    private static String correction(ObjectNode data) {
        var original = data.deepCopy();
        var error = assertThrows(IOException.class, () -> JournalSubmission.validate(data));
        assertEquals(original, data);
        assertNull(error.getCause());
        assertFalse(error.getMessage().contains("PRIVATE"));
        return error.getMessage();
    }

    @Test void noClockEvidenceOrFeasibilityDecisionsAreMadeByTheFormatCheck() throws IOException {
        var data = JournalStageTest.sample();
        var row = second(data).put("AI研究", "禁止").put("AI写作", "未知")
                .put("名额", "未知").put("冷却适用", "未知").put("冷却天数", "未知")
                .put("费用", "未知").put("本稿录用区间", "无法估计")
                .put("ISSN", "1234-5679 | 2434561x").put("别名", "Alternate | Former");
        for (String key : JournalStage.SOURCES)
            row.put(key, "https://synthetic.invalid/old | 相同检索结果 | 2000-02-29 | 2000-03-01");
        var original = data.deepCopy();
        JournalSubmission.validate(data);
        assertEquals(original, data);
        assertThrows(IOException.class, () -> JournalStage.routes(data, LocalDate.now()));
        assertThrows(IOException.class, () -> JournalStage.routes(data, null));
    }

    @Test void incompleteShapeHasActionableFeedbackWithoutCopyingUntrustedNames() throws IOException {
        var data = JournalStageTest.sample();
        second(data).put("PRIVATE", "PRIVATE");
        assertTrue(correction(data).contains("模板外字段"));
        second(data).remove("PRIVATE");
        second(data).put("费用", 0);
        assertTrue(correction(data).contains("data.routes[1].费用"));
        second(data).put("费用", "0").put("级别", "主投");
        JournalSubmission.validate(data);
        second(data).remove("AI研究来源");
        assertTrue(correction(data).contains("data.routes[1].AI研究来源"));
        data.withArray("routes").remove(1);
        JournalSubmission.validate(data);
        data.withArray("routes").removeAll();
        assertTrue(correction(data).contains("至少需要 1 条"));
        assertTrue(correction(data.put("PRIVATE", "PRIVATE")).contains("routes"));
    }

    @ParameterizedTest
    @CsvSource({"期刊,PRIVATE/Journal,公开标签", "路线,PRIVATE$100,公开标签", "分区,PRIVATE%,公开标签",
            "级别,PRIVATE,主投", "匹配,PRIVATE,是或否", "开放获取,未知,是或否",
            "条款支持,未查明,是或否", "费用有据,未知,是或否", "可预留,PRIVATE,是或否",
            "AI披露,PRIVATE,要求", "AI写作,未查明,未知", "费用,-1,非负", "币种,USDT,三位",
            "冷却天数,1.2,非负整数", "名额,未查明,未知", "冷却适用,不清楚,未知",
            "本稿录用区间,101-102,无法估计", "本稿录用区间,30-20,下界", "ISSN,PRIVATE,刊号",
            "别名,PRIVATE|PRIVATE,重复", "理由,PRIVATE@example.org,单行",
            "费用来源,PRIVATE|检索|2000-01-01|2000-02-02,公开",
            "费用来源,https://example.org?a=PRIVATE%40example.org|检索|2000-01-01|2000-02-02,公开",
            "费用来源,https://example.org|检索|PRIVATE|2000-02-02,YYYY-MM-DD",
            "费用来源,https://example.org|检索|2000-03-01|+10000-01-01,YYYY-MM-DD",
            "费用来源,https://example.org|检索|2001-02-29|2001-03-01,YYYY-MM-DD",
            "费用来源,https://example.org|检索|2000-03-01|2000-02-29,早于",
            "费用来源,https://example.org|PRIVATE,四栏"})
    void positionsAndFormatRulesOnly(String field, String value, String advice) {
        var data = JournalStageTest.sample();
        second(data).put(field, value);
        String message = correction(data);
        assertTrue(message.contains("data.routes[1]." + field), message);
        assertTrue(message.contains(advice), message);
    }

    @Test void anExplicitVetoIsAValidAnswerWhileAMissingVerdictNeedsCorrection() throws IOException {
        for (String key : JournalStage.REVIEW_FIELDS) {
            var data = JournalStageTest.sample();
            second(data).remove(key);
            assertTrue(correction(data).contains("data.routes[1]." + key));
            second(data).put(key, "否");
            JournalSubmission.validate(data);
        }
    }

    @Test void moreThanTwelveRowsRemainUsableIncludingDraftDiagnostics() throws IOException {
        var data = JournalStageTest.sample();
        var rows = data.withArray("routes");
        while (rows.size() < 51)
            rows.add(second(data).deepCopy().put("期刊", "Other " + rows.size()).put("理由", "说明".repeat(780)));
        JournalSubmission.validate(data);
        assertEquals(data, JournalDraftFields.clean(data));
        ((ObjectNode) rows.get(50)).put("费用", "PRIVATE\n");
        assertTrue(correction(data).contains("data.routes[50].费用"));
        String error = assertThrows(IOException.class, () -> JournalDraftFields.clean(data)).getMessage();
        assertEquals("第 51 条的费用含控制字符。", error);
        assertTrue(JournalStage.isFieldWarning(error));
    }
}
