package com.xenoamess.cyan_potion.laevateinn.venues;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.*;
import static org.junit.jupiter.api.Assertions.*;

class VenueCandidateTest {
    private static final String SOURCE = "https://mock.invalid/guide | 作者指南第 2 节 | 2026-03-01 | 2026-12-31";

    private static Map<String, String> route() {
        var fields = new HashMap<String, String>();
        VenueCandidate.template().lines().filter(line -> !line.startsWith("#") && !line.isBlank()).forEach(line -> {
            assertTrue(line.endsWith("="));
            assertNull(fields.put(line.substring(0, line.length() - 1), ""));
        });
        Map.of("期刊", "Synthetic", "路线", "regular", "级别", "主投", "分区体系", "模拟体系", "学科", "数学",
                "分区版本", "2026", "分区", "二区", "匹配", "是", "理由", "稿型匹配", "开放获取", "否")
                .forEach((key, value) -> assertEquals("", fields.replace(key, value)));
        assertEquals("", fields.replace("来源", SOURCE));
        return fields;
    }

    private static Candidate parse(Map<String, String> fields) {
        return VenueCandidate.parse(fields, "paper1", "revision2");
    }

    @Test void mapsEachPolicyAndKeepsIndependentSources() {
        var fields = route();
        fields.putAll(Map.of("别名", "Synthetic A | Synthetic B", "ISSN", "0000-0000|0000-0019",
                "AI研究", "允许", "AI写作", "未知", "AI披露", "要求", "AI署名", "禁止", "AI代投", "禁止",
                "AI披露来源", SOURCE.replace("guide", "disclosure")));
        var candidate = parse(fields);
        assertEquals(Tier.MAIN, candidate.tier());
        assertEquals(Set.of("Synthetic A", "Synthetic B"), candidate.target().journal().aliases());
        assertEquals(Set.of("0000-0000", "0000-0019"), candidate.target().journal().issns());
        assertEquals(5, candidate.policies().size());
        assertEquals(Rule.UNKNOWN, candidate.policies().get(Use.WRITING).rule());
        assertEquals(Rule.REQUIRED, candidate.policies().get(Use.DISCLOSURE).rule());
        assertEquals("/disclosure", candidate.policies().get(Use.DISCLOSURE).source().link().getPath());
        assertEquals("/guide", candidate.policies().get(Use.AUTOMATIC_SUBMISSION).source().link().getPath());
    }

    @Test void emptyUnknownAndZeroAreNotInterchangeable() {
        var fields = route();
        var initial = parse(fields);
        assertNull(initial.price().maximum());
        assertNull(initial.limits().waiting());
        assertNull(initial.limits().cooldownDays());
        assertTrue(initial.policies().isEmpty());
        assertNull(initial.forecast());
        fields.putAll(Map.of("费用", "0", "币种", "usd", "名额", "0", "冷却天数", "15",
                "冷却适用", "是", "触发条件", "决定日期", "起算日期", "2026-04-02"));
        var updated = parse(fields);
        assertEquals(BigDecimal.ZERO, updated.price().maximum());
        assertEquals("USD", updated.price().currency());
        assertEquals(0, updated.limits().waiting());
        assertEquals(15, updated.limits().cooldownDays());
        assertEquals(Applicability.APPLIES, updated.limits().applies());
        assertEquals(LocalDate.of(2026, 4, 2), updated.limits().event());
    }

    @Test void forecastRequiresManuscriptSpecificBasisAndUncertainty() {
        var fields = route();
        fields.put("本稿录用区间", "20-30");
        fields.put("不确定性", "仅有少量同类研究");
        assertThrows(IllegalArgumentException.class, () -> parse(fields));
        fields.put("录用估计来源", SOURCE.replace("guide", "paper1"));
        var candidate = parse(fields);
        assertEquals(candidate.target(), candidate.forecast().target());
        assertEquals("paper1", candidate.forecast().paperId());
        assertEquals("revision2", candidate.forecast().revision());
        assertEquals(30, candidate.forecast().high());
        fields.put("本稿录用区间", "30-20");
        assertThrows(IllegalArgumentException.class, () -> parse(fields));
        fields.put("本稿录用区间", "20-101");
        assertThrows(IllegalArgumentException.class, () -> parse(fields));
        fields.put("本稿录用区间", "20-30");
        fields.put("不确定性", "");
        assertThrows(IllegalArgumentException.class, () -> parse(fields));
    }

    @Test void rejectsTyposPrivateDataAndAmbiguousBindingsWithoutEcho() {
        Map.of("期刊", "Private | A", "路线", "OA | Private", "费用", "1E3000000", "名额", "-202",
                "AI研究", "unknown-policy", "未定义", "extraneous", "起算日期", "2026-02-30",
                "别名", "abc|abc", "理由", "private@example.invalid", "冷却天数", "30000000000").forEach((key, value) -> {
            var fields = route();
            fields.put(key, value);
            var failure = assertThrows(IllegalArgumentException.class, () -> parse(fields));
            assertFalse(failure.getMessage().contains(value));
            assertNull(failure.getCause());
        });
    }
}
