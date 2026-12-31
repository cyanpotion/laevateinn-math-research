package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class JournalDraftFieldsTest {
    private static final String FINDING = " | 费用表第 2 条，未查明减免 | 2024-02-29 | 2024-03-01";

    private static ObjectNode last(ObjectNode data) {
        return (ObjectNode) data.path("routes").get(2);
    }

    private static String rejected(ObjectNode data) {
        var failure = assertThrows(IOException.class, () -> JournalDraftFields.clean(data));
        assertNull(failure.getCause());
        assertFalse(failure.getMessage().contains("sensitive"));
        return failure.getMessage();
    }

    private static String help(ObjectNode data, int row, String field) {
        String detail = rejected(data);
        String prefix = "第 " + row + " 条的" + field + "未通过字段检查。";
        assertTrue(detail.startsWith(prefix), detail);
        assertTrue(JournalDraftFields.isDiagnostic(detail), detail);
        assertFalse(JournalDraftFields.isDiagnostic(detail + "sensitive"));
        assertFalse(JournalDraftFields.isDiagnostic(detail + "\n"));
        String advice = detail.substring(prefix.length());
        assertFalse(advice.isBlank());
        return advice;
    }

    @Test void aMissingOrMalformedColumnCanBeLocatedButAnUnknownKeyCannotBeEchoed() {
        var data = JournalStageTest.sample();
        last(data).remove("AI研究来源");
        assertTrue(help(data, 3, "AI研究来源").contains("公开网址 | 条款定位与核查结果 | 核查日 | 有效至"));
        data = JournalStageTest.sample();
        last(data).put("名额来源", "https://synthetic.invalid/sensitive | incomplete");
        assertTrue(help(data, 3, "名额来源").contains("三个半角竖线"));
        last(data).put("费用", 42);
        assertTrue(help(data, 3, "费用").contains("数字也要加双引号"));
        data = JournalStageTest.sample();
        last(data).remove("理由");
        assertTrue(help(data, 3, "理由").contains("非空单行文字"));
        data = JournalStageTest.sample();
        last(data).put("https://synthetic.invalid/sensitive", "sensitive");
        assertFalse(JournalDraftFields.isDiagnostic(rejected(data)));
        for (var key : List.of("期刊", "路线", "分区", "级别")) {
            data = JournalStageTest.sample();
            last(data).put(key, "sensitive/value");
            assertTrue(help(data, 3, key).contains(key.equals("级别") ? "冲刺、主投或备选" : "公开的简短标签"));
        }
    }

    @Test void aDisclosureSourceIdentifiesTheRejectedColumnWithoutRepeatingAnyContent() {
        for (var sample : List.of(
                List.of("https://example.org/sensitive | extra | column | 2024-02-29 | 2024-03-01", "四栏"),
                List.of("https://127.0.0.1/sensitive" + FINDING, "第一栏"),
                List.of("https://example.org/sensitive#ref=secret%40example.org" + FINDING, "第一栏"),
                List.of("https://example.org/sensitive |   | 2024-02-29 | 2024-03-01", "第二栏"),
                List.of("https://example.org/article | https://example.org/sensitive | 2024-02-29 | 2024-03-01", "第二栏"),
                List.of("https://example.org/article | sensitive | 2024-02-31 | 2024-03-01", "第三栏核查日"),
                List.of("https://example.org/article | sensitive | 2024-02-29 | bad-date", "第四栏有效至请按"),
                List.of("https://example.org/article | sensitive | 2024-02-29 | 2024-02-28", "有效至不能早于"))) {
            var data = JournalStageTest.sample();
            ((ObjectNode) data.at("/routes/0")).put("AI披露来源", sample.getFirst());
            String advice = help(data, 1, "AI披露来源");
            assertTrue(advice.contains(sample.getLast()), advice);
            assertFalse(advice.contains("example.org") || advice.contains("bad-date") || advice.contains("2024-"));
            assertFalse(JournalDraftFields.isDiagnostic("第 1 条的AI披露未通过字段检查。" + advice));
        }
    }

    @Test void fieldGuidanceDistinguishesHiddenCharactersLinksSeparatorsAndRepeatedFindings() {
        var data = JournalStageTest.sample();
        last(data).put("理由", "sensitive\u034F");
        assertTrue(help(data, 3, "理由").contains("不可见字符"));
        last(data).put("理由", "https://example.org/sensitive");
        assertTrue(help(data, 3, "理由").contains("删除私有信息、路径和链接"));
        last(data).put("理由", "a | sensitive");
        assertTrue(help(data, 3, "理由").contains("去掉半角竖线"));
        data = JournalStageTest.sample();
        for (var field : JournalStage.SOURCES) last(data).put(field, "https://example.org/sensitive" + FINDING);
        String detail = rejected(data);
        assertTrue(detail.contains("分别记录判断"));
        assertTrue(JournalDraftFields.isDiagnostic(detail));
        assertFalse(JournalDraftFields.isDiagnostic(detail + "sensitive"));
    }

    @Test void aRejectedSourceRetainsOnlyItsPositionAndFixedPrivacyClass() {
        for (String[] example : List.of(
                new String[]{"sensitive\n", "控制字符"},
                new String[]{"sensitive@example.invalid", "身份或联系信息"},
                new String[]{"C:\\Users\\sensitive", "私人路径"},
                new String[]{"token=sensitive", "凭据标记"})) {
            var data = withGuideFinding(example[0]);
            String detail = rejected(data);
            assertEquals("第 3 条的AI署名来源含" + example[1] + "。", detail);
            assertTrue(JournalStage.isFieldWarning(detail));
            assertTrue(JournalDraftFields.isDiagnostic(detail));
        }
    }

    @Test void onlyTemplateLabelsAndBoundedRouteNumbersCanAppearInANotice() {
        var row = last(JournalStageTest.sample()).put("别名", "Example").put("ISSN", "0012-3456");
        for (var key : row.properties()) {
            assertTrue(JournalDraftFields.isDiagnostic("第 136 条的" + key.getKey() + "未通过字段检查。"));
        }
        for (var detail : List.of("第 0 条的币种未通过字段检查。", "第 1234567890123456 条的费用未通过字段检查。",
                "第 01 条的名额含控制字符。", "第 2 条的未知列未通过字段检查。", "第 3 条的费用含sensitive。",
                "第 1 条的理由含身份或联系信息。\n", "第 1 条的费用未通过字段检查。https://synthetic.invalid")) {
            assertFalse(JournalDraftFields.isDiagnostic(detail));
        }
    }

    @Test void onlyPublicPagesAndTheOriginalFindingsSurviveRepeatedCleaning() throws Exception {
        var data = JournalStageTest.sample();
        last(data).put("别名", "Example | Alternate").put("ISSN", "1234-5679 | 2434561x")
                .put("AI写作", "禁止").put("冷却适用", "未知").put("冷却天数", "未知")
                .put("本稿录用区间", "无法估计").put("费用", "未知").put("名额", "未知");
        for (var field : JournalStage.SOURCES) {
            String source = last(data).path(field).textValue();
            last(data).put(field, source.replace("/evidence", "/evidence?q=sensitive#section"));
        }
        last(data).put("费用来源", "HTTPS://EXAMPLE.ORG:443/fees?ref=sensitive#anchor" + FINDING);
        var original = data.deepCopy();
        var cleaned = JournalDraftFields.clean(data);
        assertEquals(original, data);
        assertEquals(cleaned, JournalDraftFields.clean(cleaned));
        assertFalse(cleaned.toString().contains("sensitive"));
        assertFalse(cleaned.toString().contains("#"));
        assertEquals("https://example.org/fees" + FINDING, last(cleaned).path("费用来源").textValue());
        assertEquals("禁止", last(cleaned).path("AI写作").textValue());
        assertEquals("未知", last(cleaned).path("名额").textValue());
        assertEquals("无法估计", last(cleaned).path("本稿录用区间").textValue());
        assertEquals(data.path("routes").get(0), cleaned.path("routes").get(0));
    }

    private static ObjectNode withGuideFinding(String finding) {
        var data = JournalStageTest.sample();
        last(data).put("AI署名来源", "https://synthetic.invalid/guide | " + finding + " | 2024-02-29 | 2024-03-01");
        return data;
    }

    // Public submission requirements from the four ORCID entries in JOURNAL_POOL.md.
    @ParameterizedTest
    @ValueSource(strings = {
            "作者指南要求投稿人提供 ORCID，稿件须含大规模应用与计算结果。",
            "通讯作者投稿时须提供 ORCID。",
            "投稿人须提供 ORCID，修回时图表分文件上传。",
            "全刊仅接受约稿，受邀作者可参考期刊 LaTeX模板准备综述，通讯作者须提供 ORCID。"})
    void publicOrcidRequirementsSurviveInGuideFindings(String finding) throws IOException {
        var expected = withGuideFinding(finding);
        var cleaned = JournalDraftFields.clean(expected.deepCopy());
        assertEquals(expected, cleaned);
        assertEquals(expected, JournalDraftFields.clean(cleaned));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "通讯作者投稿时须提供 ORCID 0000-0000-0000-001X。",
            "通讯作者投稿时须提供 ORCID。0000-0000-0000-001X",
            "通讯作者投稿时须提供 ORCID，００００－００００－００００－００１Ｘ。",
            "通讯作者投稿时须提供 ORCID。0000000000000001",
            "通讯作者投稿时须提供 ORCID。0000 0000 0000 0001",
            "通讯作者投稿时须提供 ORCID。0000—0000—0000—0001",
            "通讯作者投稿时须提供 ORCID。署名：sensitive",
            "通讯作者投稿时须提供 ORCID。https://orcid.org/0000-0000-0000-001X",
            "通讯作者投稿时须提供 ORCID。https://synthetic.invalid/extra",
            "通讯作者投稿时须提供 ORCID。ＯＲＣＩＤ ＝ sensitive",
            "通讯作者投稿时须提供 ORCID。O R C I D：sensitive",
            "通讯作者投稿时须提供 ORCID。作 者：sensitive",
            "通讯作者投稿时须提供 ORCID。署 名：sensitive"})
    void aPublicRequirementCannotHideAnIdentityOrLinkInTheSameFinding(String finding) {
        rejected(withGuideFinding(finding));
    }

    @Test void theTemplateAcceptsRepeatedTiersAndRejectsUnexpectedFields() throws IOException {
        rejected(null);
        rejected(JournalStageTest.sample().put("receipts", "sensitive"));
        var missing = JournalStageTest.sample();
        last(missing).remove("费用来源");
        rejected(missing);
        var wrongTier = JournalStageTest.sample();
        last(wrongTier).put("级别", "冲刺");
        assertEquals(wrongTier, JournalDraftFields.clean(wrongTier));
        wrongTier.withArray("routes").removeAll();
        assertTrue(rejected(wrongTier).contains("至少提交一条"));
        var extra = JournalStageTest.sample();
        last(extra).put("起算日期", "2024-02-01");
        rejected(extra);
        var number = JournalStageTest.sample();
        last(number).put("费用", 0);
        rejected(number);
    }

    @Test void publishedSeriesTitleAndRouteSeparatorSurviveWithoutRelaxingSourcePrivacy() throws Exception {
        var data = JournalStageTest.sample();
        last(data).put("期刊", "Series B: Statistical Methodology").put("路线", "S2O / 常规");
        assertEquals(data, JournalDraftFields.clean(data));
        last(data).put("路线", "profile/sensitive");
        rejected(data);
    }

    @Test void hiddenCharactersCannotDisappearDuringTrimmingOrNormalization() {
        for (var field : List.of("期刊", "路线", "理由", "别名", "费用来源", "AI署名")) {
            for (var hidden : List.of("\r", "\n", "\t", "\u0000", "\u2028", "\u202e", "\u200b", "\uFEFF", "\uD800")) {
                var data = JournalStageTest.sample();
                last(data).put(field, last(data).path(field).asText("Example") + hidden);
                rejected(data);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"C:\\sensitive\\draft", "/home/sensitive/notes", "../sensitive", "file:///tmp/sensitive",
            "邮箱：sensitive", "sensitive＠example.org", "ＯＲＣＩＤ：sensitive", "作者：sensitive",
            "Authorization: sensitive", "Bearer sensitive", "api_key=sensitive", "sk-sensitive012345",
            "github_pat_sensitive", "https://example.org/more?x=sensitive", "https://127.0.0.1/sensitive",
            "profile/sensitive", ".codex/sensitive", "\u00A0"})
    void sensitiveTextIsRejectedInLabelsNotesAndSourceFindings(String text) {
        for (var field : List.of("别名", "理由", "分区体系", "不确定性", "AI研究来源")) {
            var data = JournalStageTest.sample();
            last(data).put(field, field.endsWith("来源") ? "https://example.org/page" + FINDING.replace(
                    "费用表第 2 条，未查明减免", text) : text);
            rejected(data);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost/sensitive", "https://127.0.0.1", "http://[::1]/", "http://10.0.0.1",
            "https://host.local/sensitive", "file:///tmp/sensitive", "https://sensitive@example.org",
            "https://example.org/fees?token=sensitive", "https://example.org/fees#api_key=sensitive",
            "https://example.org/%E2%80%AEhidden", "https://example.org/%2E%2E/sensitive",
            "https://example.org/%6Frcid/sensitive", "https://example.org/fees%40sensitive",
            "https://example.org/fees?ref=sensitive%40example.org", "https://example.org/#sensitive%0Ahidden"})
    void aNonPublicCitationDisqualifiesTheRecord(String url) {
        var data = JournalStageTest.sample();
        last(data).put("费用来源", url + FINDING);
        rejected(data);
    }

    @ParameterizedTest
    @CsvSource({"匹配,通过", "开放获取,未知", "AI披露,已核准", "冷却适用,未查", "冷却天数,-1", "名额,1e9",
            "费用,-1", "费用,NaN", "币种,USDT", "本稿录用区间,99-101", "本稿录用区间,30-20", "ISSN,1234",
            "别名,Example||Other"})
    void malformedFieldsAreNeverCoercedToPlausibleDecisions(String field, String value) {
        var data = JournalStageTest.sample();
        last(data).put(field, value);
        String advice = help(data, 3, field);
        if (field.equals("ISSN")) assertTrue(advice.contains("八位刊号"));
        else if (field.equals("别名")) assertTrue(advice.contains("不能留空项"));
        else assertEquals(JournalSubmission.correction(field, value, last(data).path("费用").asText()), advice);
    }

    @Test void sourceDatesMustBeRealAndOrdered() {
        for (var day : List.of("2024-02-30", "2024-03-02", "sensitive", "2024-2-29")) {
            var data = JournalStageTest.sample();
            last(data).put("费用来源", "https://example.org/page" + FINDING.replace("2024-02-29", day));
            String advice = help(data, 3, "费用来源");
            assertTrue(advice.contains(day.equals("2024-03-02") ? "有效至不能早于" : "第三栏核查日请按 YYYY-MM-DD"));
        }
    }
}
