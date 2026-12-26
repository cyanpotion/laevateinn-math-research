package com.xenoamess.cyan_potion.laevateinn.venues;

import com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.List;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.*;
import static org.junit.jupiter.api.Assertions.*;

class VenueReportTest {
    private static final LocalDate DATE = LocalDate.of(2026, 3, 1);
    private static final Source SOURCE = new Source(URI.create("https://private.invalid/test"), "隐藏资料", DATE, DATE);
    private static final Target FIRST = new Target(new Journal("Alpha", Set.of(), Set.of()), "open");
    private static final Target SECOND = new Target(new Journal("Beta", Set.of(), Set.of()), "open");
    @TempDir Path profile;

    private JournalPlanner planner(LocalDate date) throws Exception {
        return new JournalPlanner(profile, new RuleLoader(Path.of("math_research_public")),
                Clock.fixed(date.atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
    }

    private static Candidate candidate(Target target, Limits limits) {
        var policies = new EnumMap<Use, Clause>(Use.class);
        for (Use use : Use.values()) policies.put(use, new Clause(switch (use) {
            case RESEARCH, WRITING -> Rule.PERMITTED;
            case DISCLOSURE -> Rule.REQUIRED;
            case AUTHORSHIP, AUTOMATIC_SUBMISSION -> Rule.PROHIBITED;
        }, SOURCE));
        return new Candidate(target, Tier.MAIN, new Ranking("体系", "数学", "2026", "二区", SOURCE), SOURCE,
                "隐藏资料", true, policies, limits, new Price(true, BigDecimal.TEN, "CNY", SOURCE),
                new Forecast("article", "v1", target, 20, 31, SOURCE, "隐藏资料"));
    }

    private static Request request(String id, Candidate... candidates) {
        return new Request(id, "v1", List.of(candidates), Set.of(Use.RESEARCH), Budget.standard());
    }

    @Test void comparesKnownAndUnknownValuesWithoutExposingPrivateDetails() throws Exception {
        var limits = new Limits(null, SOURCE, null, "C:\\hidden\\file", Applicability.UNKNOWN, null, SOURCE);
        var req = request("article", candidate(FIRST, limits));
        String text = VenueReport.render(req, planner(DATE).compare(req));
        for (String part : List.of("首投建议  Alpha", "仅研究", "二区", "10 CNY", "20%–31%", "披露必需", "自动代投禁止",
                "等待上限未查明", "冷却期  未查明")) assertTrue(text.contains(part), text);
        for (String hidden : List.of("隐藏资料", "article", "https", "private", "hidden")) assertFalse(text.contains(hidden));
    }

    @Test void blockedManualChoiceDoesNotRepresentTheOldPlanAsANewRecommendation() throws Exception {
        var planner = planner(DATE);
        var limits = new Limits(1, SOURCE, 0, "决定日", Applicability.DOES_NOT_APPLY, null, SOURCE);
        var alpha = candidate(FIRST, limits);
        var beta = candidate(SECOND, limits);
        planner.select(request("another_article", alpha));
        planner.select(request("article", beta));
        var req = request("article", alpha, beta);
        String text = VenueReport.render(req, planner.override(req, FIRST));
        assertTrue(text.contains("玩家指定  Alpha"));
        assertTrue(text.contains("本篇已占计划名额  Beta"));
        assertTrue(text.contains("计划 1 篇"));
        assertTrue(text.contains("期刊等待名额已满"));
        assertFalse(text.contains("首投建议  Beta"));
        assertFalse(text.contains("another_article"));
    }

    @Test void doesNotCarryForwardAStaleProbabilityOrConflateCooldownWithApproval() throws Exception {
        var limits = new Limits(2, SOURCE, 14, "拒稿日", Applicability.APPLIES, DATE, SOURCE);
        var req = request("article", candidate(FIRST, limits));
        String text = VenueReport.render(req, planner(DATE.plusDays(1)).compare(req));
        assertTrue(text.contains("期满 2026-03-15"));
        assertTrue(text.contains("暂无首投建议"));
        assertTrue(text.contains("已过期"));
        assertTrue(text.contains("核对日  2026-03-01"));
        assertTrue(text.contains("写作待复核"));
        assertFalse(text.contains("写作允许"));
        assertTrue(text.contains("无法估计"));
        assertFalse(text.contains("20%"));
    }
}
