package com.xenoamess.cyan_potion.laevateinn.venues;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

    @Test void labelsCanMentionAuthorshipButNotContactDataOrCredentials() {
        assertTrue(VenueSources.safe("作者指南第 4 条，禁止 AI 署名"));
        assertTrue(VenueSources.safe("Journal of Synthetic Mathematics"));
        assertFalse(VenueSources.safe(null));
        assertFalse(VenueSources.safe("机构 样本"));
        assertFalse(VenueSources.safe("alice＠synthetic.invalid"));
        assertFalse(VenueSources.safe("Bearer value"));
        assertFalse(VenueSources.safe("sk-synthetic-key"));
    }

    @Test void invalidOverrideCannotFallBackOrLeakItsContent() {
        for (String invalid : List.of(GUIDE + "|invalid", GUIDE.replace("2025-06-30", "2024-12-31"),
                GUIDE.replace("2025-06-30", "2025-02-29"), GUIDE.replace("作者指南第 2 条", ""),
                GUIDE.replace("https://", "file://"), GUIDE.replace("https:", ""),
                GUIDE.replace("https://", "https://person:secret@"),
                GUIDE.replace("page=1", "access_%74oken=secret"), GUIDE.replace("page=1", "key=secret"),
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
