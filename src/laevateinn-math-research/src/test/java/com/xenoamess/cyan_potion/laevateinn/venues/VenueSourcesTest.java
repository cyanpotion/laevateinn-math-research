package com.xenoamess.cyan_potion.laevateinn.venues;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VenueSourcesTest {
    private static final String GUIDE = "https://synthetic.invalid/rules?page=1#ai | 作者指南第 2 条 | 2025-01-01 | 2025-06-30";
    private static final List<String> ITEMS = List.of("分区", "同类成果", "AI研究", "AI写作", "AI披露",
            "AI署名", "AI代投", "费用", "名额", "冷却", "录用估计");

    @Test void templateListsOnlyKnownBlankSourcesAndNeverInventsEvidence() {
        var fields = new HashMap<String, String>();
        VenueSources.template().lines().filter(s -> !s.startsWith("#")).forEach(row -> {
            assertTrue(row.endsWith("="));
            String key = row.substring(0, row.length() - 1);
            assertTrue(VenueSources.handles(key));
            assertNull(fields.put(key, ""));
        });
        assertEquals(ITEMS.size() + 1, fields.size());
        var sources = VenueSources.from(fields);
        for (String item : ITEMS) {
            assertTrue(fields.containsKey(item + "来源"));
            assertThrows(IllegalArgumentException.class, () -> sources.get(item));
        }
        assertFalse(VenueSources.handles("费用"));
        assertFalse(VenueSources.handles("未定义来源"));
    }

    @Test void overridesRemainIndependentAndDatesAreNeverRefreshedByReading() {
        var fields = new HashMap<String, String>();
        fields.put("来源", GUIDE);
        for (String item : ITEMS) fields.put(item + "来源", GUIDE.replace("作者指南第 2 条", item + "未查明"));
        var sources = VenueSources.from(fields);
        fields.clear();
        for (String item : ITEMS) {
            var source = sources.get(item);
            assertEquals(item + "未查明", source.finding());
            assertEquals("page=1", source.link().getQuery());
            assertEquals("ai", source.link().getFragment());
            assertEquals(LocalDate.of(2025, 1, 1), source.checked());
            assertEquals(LocalDate.of(2025, 6, 30), source.validThrough());
        }
    }

    @Test void missingOrBlankFieldsShareFallbackExceptForPaperSpecificForecast() {
        var sources = VenueSources.from(Map.of("来源", GUIDE, "AI研究来源", " ", "期刊", "合成期刊"));
        assertEquals("作者指南第 2 条", sources.get("AI研究").finding());
        assertEquals(sources.get("AI研究"), sources.get("费用"));
        assertThrows(IllegalArgumentException.class, () -> sources.get("录用估计"));
        assertThrows(IllegalArgumentException.class, () -> sources.get("机构"));
    }

    @Test void omittedExpiryDoesNotBorrowTheDefaultDateOrBecomeAnIndefiniteApproval() {
        var day = LocalDate.of(2025, 1, 1);
        for (String expiry : List.of("未注明", " 未公布 ", "", "  ")) {
            var sources = VenueSources.from(Map.of("来源", GUIDE, "费用来源", GUIDE.replace("2025-06-30", expiry)));
            var fee = sources.get("费用");
            assertEquals(day, fee.checked());
            assertNull(fee.validThrough());
            assertFalse(fee.current(day.minusDays(1)));
            assertTrue(fee.current(day));
            assertTrue(fee.current(day.plusDays(1)));
            assertTrue(fee.checkedForSubmission(day));
            assertFalse(fee.checkedForSubmission(day.plusDays(1)));
            assertTrue(sources.get("分区").current(LocalDate.of(2025, 6, 30)));
        }
    }

    @Test void onlyTheExpiryColumnCanBeUndatedAndAnInvalidDateStillFails() {
        for (String invalid : List.of(GUIDE.replace("2025-01-01", "未注明"), GUIDE.replace("2025-01-01", ""),
                GUIDE.replace("2025-06-30", "永久"), GUIDE.replace("2025-06-30", "2025-06-31"),
                GUIDE.replace(" | 2025-06-30", ""))) {
            assertThrows(IllegalArgumentException.class, () -> VenueSources.from(Map.of("来源", invalid)));
        }
    }

    @Test void publicJournalNamesPoliciesAndSourceLinksRemainUsable() {
        assertFalse(VenueSources.safe(null));
        for (String value : List.of("作者指南第 4 条，禁止 AI 署名", "机构协议涵盖开放获取费用",
                "Journal of Synthetic Mathematics", "Geometry & Topology", "Journal of Combinatorial Theory, Series B",
                "ＡＩ 写作须披露，作者对全文负责。", "https://synthetic.invalid/guidelines-for-authors",
                "https://synthetic.invalid/author-policy?keyword=proof&signal=2#signatures",
                "https://synthetic.invalid/journals/0095-8956/submission-guidelines")) {
            assertEquals(Optional.empty(), VenueFieldIssue.detect(value), value);
            assertTrue(VenueSources.safe(value), value);
        }
    }

    private static void blocked(VenueFieldIssue expected, String... examples) {
        for (int i = 0; i < examples.length; i++) {
            String label = expected + " sample " + i;
            assertEquals(Optional.of(expected), VenueFieldIssue.detect(examples[i]), label);
            assertFalse(VenueSources.safe(examples[i]), label);
        }
    }

    @Test void controlsInvisibleFormattingUnpairedSurrogatesAndLineSeparatorsAreClassified() {
        blocked(VenueFieldIssue.CONTROL, "A\tB", "A\rB", "A\nB", "A\u0085B", "A\u200bB", "A\u202eB",
                "A\ud800B", "A\udc00B", "A\u2028B", "A\u2029B");
    }

    @Test void identityFieldsAndContactDetailsIncludeCompatibilityForms() {
        blocked(VenueFieldIssue.IDENTITY, "alice@synthetic.invalid", "alice＠synthetic.invalid",
                "姓名", "邮箱", "手机号", "身份证", "账号", "帐号", "投稿号",
                "机构 样本", "单位：样本", "地址=样本", "人员　样本", "ORCID", "aﬃliation",
                "Name = sample", "email:sample", "Ｅ－ｍａｉｌ＝sample", "author:sample",
                "USER=sample", "username : sample");
    }

    @Test void privateLocalPathsIncludeBackslashesAndNormalizedDriveLetters() {
        blocked(VenueFieldIssue.PATH, "draft\\notes", "F:/papers", "Ｆ：／papers", "FILE:notes",
                "/home/sample", "/Users/sample", "/tmp/sample", "/root/sample");
    }

    @Test void credentialLabelsUrlParametersAndTokenPrefixesAreClassified() {
        blocked(VenueFieldIssue.SECRET, "口令", "密码", "令牌", "凭据", "密钥", "Password", "PASSWD",
                "Bearer value", "token=sample", "secret:sample", "APIKEY/sample", "api_key =sample",
                "api-key:sample", "ＡＰＩ　ＫＥＹ＝sample", "session=sample", "SessionID:sample",
                "signature/sample", "cookie=sample", "Authorization : sample",
                "?key=sample", "&key=sample", "#key=sample", "?sig=sample", "&sig=sample", "#sig=sample",
                "sk-synthetic-key", "ghp_synthetic", "gho_synthetic", "ghu_synthetic", "ghs_synthetic",
                "ghr_synthetic", "github_pat_synthetic");
    }

    @Test void invalidOverrideCannotFallBackOrLeakItsContent() {
        for (String invalid : List.of(GUIDE + "|invalid", GUIDE.replace("2025-06-30", "2024-12-31"),
                GUIDE.replace("2025-06-30", "2025-02-29"), GUIDE.replace("作者指南第 2 条", ""),
                GUIDE.replace("https://", "file://"), GUIDE.replace("https:", ""),
                GUIDE.replace("https://", "https://person:secret@"),
                GUIDE.replace("page=1", "access_%74oken=secret"), GUIDE.replace("page=1", "key=secret"),
                GUIDE.replace("page=1", "page=%E2%80%AEsecret"), GUIDE.replace("page=1", "page=alice%EF%BC%A0secret"),
                GUIDE.replace("page=1", "page=%2Ftmp%2Fsecret"), GUIDE.replace("page=1", "%73ig=secret"),
                GUIDE.replace("page=1", "page=%GG"), GUIDE.replace("#ai", "#id_token=secret"),
                GUIDE.replace("作者指南第 2 条", "姓名＝样本"), GUIDE.replace("作者指南第 2 条", "机构:样本"),
                GUIDE.replace("作者指南第 2 条", "F:\\local\\secret"))) {
            var error = assertThrows(IllegalArgumentException.class,
                    () -> VenueSources.from(Map.of("来源", GUIDE, "费用来源", invalid)));
            assertTrue(error.getMessage().contains("费用来源"));
            assertFalse(error.getMessage().contains("secret"));
            assertFalse(error.getMessage().contains("样本"));
            assertNull(error.getCause());
        }
    }
}
