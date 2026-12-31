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
    private static final Source UNDATED = new Source(SOURCE.link(), SOURCE.finding(), DATE, null);
    private static final Target FIRST = new Target(new Journal("Alpha", Set.of(), Set.of()), "open");
    private static final Target SECOND = new Target(new Journal("Beta", Set.of(), Set.of()), "open");
    @TempDir Path profile;

    private JournalPlanner planner(LocalDate date) throws Exception {
        return new JournalPlanner(profile, new RuleLoader(Path.of("math_research_public")),
                Clock.fixed(date.atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
    }

    private static Candidate candidate(Target target, Limits limits) {
        return candidate(target, limits, SOURCE);
    }

    private static Candidate candidate(Target target, Limits limits, Source source) {
        var policies = new EnumMap<Use, Clause>(Use.class);
        for (Use use : Use.values()) policies.put(use, new Clause(switch (use) {
            case RESEARCH, WRITING -> Rule.PERMITTED;
            case DISCLOSURE -> Rule.REQUIRED;
            case AUTHORSHIP, AUTOMATIC_SUBMISSION -> Rule.PROHIBITED;
        }, source));
        return new Candidate(target, Tier.MAIN, new Ranking("体系", "数学", "2026", "二区", source), source,
                "隐藏资料", true, policies, limits, new Price(true, BigDecimal.TEN, "CNY", source),
                new Forecast("article", "v1", target, 20, 31, source, "隐藏资料"));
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
        assertTrue(text.contains("依据最早到期 2026-03-01"));
        assertFalse(text.contains("未注明截止日"));
        for (String hidden : List.of("隐藏资料", "article", "https", "private", "hidden")) assertFalse(text.contains(hidden));
    }

    @Test void noPublishedDeadlineAllowsSameDayUseWithoutInventingAnExpiry() throws Exception {
        var limits = new Limits(2, UNDATED, 14, "拒稿日", Applicability.APPLIES, DATE.minusDays(14), UNDATED);
        var req = request("article", candidate(FIRST, limits, UNDATED));
        String text = VenueReport.render(req, planner(DATE).compare(req));
        for (String part : List.of("首投建议  Alpha", "核对日  2026-03-01", "所有依据均未注明截止日，条款变更时及投稿前须复核",
                "研究允许", "按较严上限", "期满 2026-03-01", "20%–31%")) assertTrue(text.contains(part), text);
        for (String absent : List.of("null", "最早到期", "有效至", "已过期", "待复核", "隐藏资料"))
            assertFalse(text.contains(absent), text);
        var excerpt = VenueReport.excerpt(req, 1, DATE);
        assertTrue(excerpt.contains("研究允许"));
        assertFalse(excerpt.contains("待复核"));
        assertFalse(excerpt.contains("2026-03-01"));
    }

    @Test void undatedTermsStillShowActiveCooldownAndForecastTomorrow() throws Exception {
        var limits = new Limits(2, UNDATED, 14, "拒稿日", Applicability.APPLIES, DATE, UNDATED);
        var req = request("article", candidate(FIRST, limits, UNDATED));
        var tomorrow = DATE.plusDays(1);
        String text = VenueReport.render(req, planner(tomorrow).compare(req));
        for (String part : List.of("暂无首投建议", "研究允许", "按较严上限", "期满 2026-03-15",
                "核对日  2026-03-01", "未注明截止日，条款变更时及投稿前须复核", "20%–31%"))
            assertTrue(text.contains(part), text);
        for (String absent : List.of("null", "最早到期", "有效至", "已过期", "待复核"))
            assertFalse(text.contains(absent), text);
        var excerpt = VenueReport.excerpt(req, 1, tomorrow);
        for (String part : List.of("研究允许", "冷却期 14 天"))
            assertTrue(excerpt.contains(part), excerpt);
        assertFalse(excerpt.contains("2026-03-01"));
    }

    @Test void mixedSourcesKeepTheEarliestRealExpiryAndBothDateWarnings() throws Exception {
        var expired = new Source(SOURCE.link(), SOURCE.finding(), DATE.minusDays(4), DATE.minusDays(1));
        var future = new Source(SOURCE.link(), SOURCE.finding(), DATE.plusDays(1), null);
        var limits = new Limits(1, expired, 14, "拒稿日", Applicability.APPLIES, DATE, future);
        var req = request("article", candidate(FIRST, limits));
        String text = VenueReport.render(req, planner(DATE).compare(req));
        for (String part : List.of("核对日  2026-02-25 至 2026-03-02", "已注明截止日的依据最早到期 2026-02-28（含已过期记录）",
                "部分依据未注明截止日", "含未来核查日期", "名额依据待复核", "冷却依据待复核，核对日 2026-03-02，未注明截止日"))
            assertTrue(text.contains(part), text);
        for (String absent : List.of("null", "按较严上限", "期满", "所有依据均")) assertFalse(text.contains(absent), text);
    }

    @Test void undatedAiProhibitionStillAppliesTomorrow() throws Exception {
        var limits = new Limits(1, SOURCE, 0, "决定日", Applicability.DOES_NOT_APPLY, null, SOURCE);
        var item = candidate(FIRST, limits);
        var policies = new EnumMap<>(item.policies());
        policies.put(Use.RESEARCH, new Clause(Rule.PROHIBITED, UNDATED));
        var req = request("article", new Candidate(FIRST, item.tier(), item.ranking(), SOURCE, item.rationale(),
                true, policies, limits, item.price(), item.forecast()));
        var today = VenueReport.render(req, planner(DATE).compare(req));
        assertTrue(today.contains("AI研究禁用依据  核对日 2026-03-01，未注明截止日"));
        assertTrue(VenueReport.excerpt(req, 1, DATE).contains("与已用 AI 辅助方式冲突"));
        assertFalse(today.contains("null"));
        assertTrue(VenueReport.excerpt(req, 1, DATE.plusDays(1)).contains("与已用 AI 辅助方式冲突"));
        var before = DATE.minusDays(1);
        var future = VenueReport.render(req, planner(before).compare(req));
        assertTrue(future.contains("研究待复核（核对日在未来）"));
        assertTrue(future.contains("含未来核查日期"));
        assertFalse(future.contains("禁用依据"));
        assertFalse(VenueReport.excerpt(req, 1, before).contains("与已用 AI 辅助方式冲突"));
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
