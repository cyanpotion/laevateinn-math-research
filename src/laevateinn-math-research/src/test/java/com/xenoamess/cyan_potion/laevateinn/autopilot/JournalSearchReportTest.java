package com.xenoamess.cyan_potion.laevateinn.autopilot;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class JournalSearchReportTest {
    @Test void badLinksAreOmittedAndMatchingRequiresAnExactPublicPage() {
        String source = "https://example.invalid/Fee";
        var row = new HashMap<String, String>();
        row.put("期刊", "Example");
        row.put("路线", "常规");
        for (var field : JournalStage.SOURCES) row.put(field, source + " | 记录 | 日期 | 截止日");
        row.put("冷却来源", "not a website");
        row.put("费用来源", "https://example.invalid/fee");
        row.put("AI代投来源", "https://user@example.invalid/Fee");
        row.put("分区来源", "https://localhost/private");
        row.put("名额来源", "https://example.invalid/Fee?sig=private");
        row.put("AI写作来源", "http://example.invalid/Fee");
        var result = JournalSearchReport.render(1, LocalDate.of(2027, 1, 1), "digest", List.of(row), 0,
                List.of(source, "not a website", "https://localhost/private", "https://user@example.invalid/Fee"));
        assertTrue(result.contains("共 11 栏，其中 5 栏"));
        assertTrue(result.contains("分区来源、AI代投来源、名额来源、冷却来源"));
        assertTrue(result.contains("AI写作来源、费用来源"));
        assertFalse(result.contains("not a website"));
        assertFalse(result.contains("private"));
        assertFalse(result.contains("localhost"));
        assertFalse(result.contains("user@"));
        var invalid = JournalSearchReport.render(1, LocalDate.of(2027, 1, 1), "digest", List.of(row), 0,
                List.of("https://example.invalid/Fee?sig=private", "bad url"));
        assertTrue(invalid.contains("回传的网址均不可用于公开页面比对"));
        assertTrue(invalid.contains("另有 11 栏需补核"));
    }
}
