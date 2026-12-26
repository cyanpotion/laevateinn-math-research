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
        assertFalse(text.contains("按较严上限"), "Unknown capacity cannot be inferred from the project cap");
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
        assertFalse(text.contains("期满 2026-03-15"), "An expired policy must not imply an eligible date");
        assertTrue(text.contains("暂无首投建议"));
        assertTrue(text.contains("已过期"));
        assertTrue(text.contains("名额依据待复核，暂不计算余量"));
        assertTrue(text.contains("冷却依据待复核"));
        assertFalse(text.contains("按较严上限"));
        assertTrue(text.contains("核对日  2026-03-01"));
        assertTrue(text.contains("写作待复核"));
        assertFalse(text.contains("写作允许"));
        assertTrue(text.contains("无法估计"));
        assertFalse(text.contains("20%"));
        assertTrue(text.contains("写作待复核（已于 2026-03-01 到期）"));
        assertTrue(text.contains("核对期刊最新 AI 政策"));
        assertFalse(text.contains("本稿已使用期刊禁止"));
    }

    @Test void aLegacyAssessmentCannotDisplayAnExpiryDateFromAnOutdatedCooldownPolicy() throws Exception {
        var limits = new Limits(2, SOURCE, 14, "拒稿日", Applicability.APPLIES, DATE, SOURCE);
        var req = request("article", candidate(FIRST, limits));
        var stale = planner(DATE.plusDays(1)).compare(req);
        var old = planner(DATE).compare(req);
        assertTrue(old.comparison().getFirst().eligibleFrom().isPresent());
        var earlier = old.comparison().getFirst();
        var assessed = stale.comparison().getFirst();
        var legacy = new Assessment(assessed.candidate(), assessed.occupied(), assessed.conflicts(),
                assessed.risks(), earlier.estimate(), earlier.eligibleFrom());
        var text = VenueReport.render(req, new Decision(stale.rulesDigest(), stale.projectLimit(), stale.date(),
                List.of(legacy), stale.playerChoice(), stale.recommendation(), stale.registered(), stale.reason()));
        assertTrue(text.contains("冷却依据待复核"));
        assertFalse(text.contains("期满 2026-03-15"));
        assertFalse(text.contains("20%–31%"));
    }

    @Test void onlyProhibitedUsesActuallyRecordedOnThisManuscriptRequireAnotherJournal() throws Exception {
        var item = candidate(FIRST, new Limits(2, SOURCE, 0, "决定日", Applicability.DOES_NOT_APPLY, null, SOURCE));
        var policies = new EnumMap<>(item.policies());
        policies.put(Use.WRITING, new Clause(Rule.PROHIBITED, SOURCE));
        var revised = new Candidate(FIRST, item.tier(), item.ranking(), SOURCE, item.rationale(), true,
                policies, item.limits(), item.price(), item.forecast());
        var planner = planner(DATE);
        var research = request("article", revised);
        String allowed = VenueReport.render(research, planner.compare(research));
        assertTrue(allowed.contains("首投建议  Alpha"));
        assertFalse(allowed.contains("改选允许该用途"));
        assertFalse(allowed.contains("核对期刊最新 AI 政策"));
        var writing = new Request("article", "v1", List.of(revised), Set.of(Use.WRITING), Budget.standard());
        String blocked = VenueReport.render(writing, planner.compare(writing));
        assertTrue(blocked.contains("暂无首投建议"));
        assertTrue(blocked.contains("保留真实使用记录，改选允许该用途的期刊"));
    }

    @Test void showsExactShortfallOnlyForComparableCostsExceedingBudget() throws Exception {
        var item = candidate(FIRST, new Limits(2, SOURCE, 0, "决定日", Applicability.DOES_NOT_APPLY, null, SOURCE));
        var planner = planner(DATE);
        var paid = new BigDecimal("2.35");
        for (var currency : List.of("cny", "EUR")) {
            var req = new Request("article", "v1", List.of(item), Set.of(),
                    new Budget(Preference.CAP, false, paid, BigDecimal.TEN, currency));
            String report = VenueReport.render(req, planner.compare(req));
            assertTrue(report.contains("暂无首投建议"));
            assertEquals(currency.equals("cny"), report.contains("合计最高 12.35 cny，超出预算 2.35 cny"));
            assertEquals(currency.equals("EUR"), report.contains("统一为预算币种"));
        }
        var exact = new Request("article", "v1", List.of(item), Set.of(),
                new Budget(Preference.CAP, false, paid, new BigDecimal("12.35"), "CNY"));
        String report = VenueReport.render(exact, planner.compare(exact));
        assertTrue(report.contains("首投建议  Alpha"));
        assertFalse(report.contains("超出预算"));
    }
}
