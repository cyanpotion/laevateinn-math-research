package com.xenoamess.cyan_potion.laevateinn.venues;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.*;

/** Render planner decisions without exposing evidence, submission IDs or other manuscripts. */
final class VenueReport {
    private static final Pattern LABEL = Pattern.compile("[\\p{L}\\p{M}\\p{N} .,&'’()（）·，、_+–—-]{1,96}");
    private static final Pattern DOMAIN = Pattern.compile("[\\p{L}\\d]\\.[a-zA-Z]{2,}");

    private VenueReport() {}

    static String render(Request request, Decision decision) {
        var out = new StringBuilder("选刊比较  ·  ").append(decision.date()).append("  ·  仅据本机记录\n");
        decision.playerChoice().ifPresent(target -> out.append("玩家指定  ").append(name(target)).append('\n'));
        if (decision.recommendation().isPresent()) {
            var recommended = decision.recommendation().get();
            out.append("首投建议  ").append(name(recommended.candidate().target()));
            if (decision.playerChoice().isEmpty()) out.append("（综合费用偏好、空刊与适配顺序）");
            if (!recommended.risks().isEmpty()) out.append("  ·  仍需复核");
            out.append('\n');
        } else if (decision.playerChoice().isPresent()) {
            out.append("指定路线不可用，暂不另荐。请核对候选、等待或改选。\n");
        } else {
            out.append("暂无首投建议，请补充候选或核对下方冲突。\n");
        }
        decision.registered().ifPresent(slot -> out.append(slot.submitted() ? "本篇在投  " : "本篇已占计划名额  ")
                .append(name(slot.target())).append('\n'));
        var assistance = request.actualAssistance();
        out.append("本稿登记的 AI 辅助  ").append(assistance.isEmpty() ? "无" : assistance.size() == 2
                ? "研究和写作" : assistance.contains(Use.RESEARCH) ? "仅研究" : "仅写作").append('\n');
        var budget = request.budget();
        out.append("费用偏好  ").append(switch (budget.preference()) {
            case PREFER_FREE -> "优先免费";
            case FREE_ONLY -> "仅免费";
            case CAP -> "上限 " + budget.cap() + " " + label(budget.currency()) + "（含已付 " + budget.paid() + "）";
            case UNRESTRICTED -> "不限金额";
        }).append(budget.needOpen() ? "  ·  需要开放获取" : "");
        out.append("\n同刊上限  项目内计划与在投合计 ").append(decision.projectLimit()).append(" 篇，按稿件去重。");
        out.append("\n未向期刊发送材料或承诺付费。请在表单中核对原始依据。");
        int index = 0;
        for (var assessment : decision.comparison()) {
            out.append("\n\n").append(++index).append(". ");
            describe(out, assessment, decision.date());
        }
        return out.toString();
    }

    private static void describe(StringBuilder out, Assessment assessment, LocalDate today) {
        var candidate = assessment.candidate();
        out.append(switch (candidate.tier()) {
            case STRETCH -> "冲刺";
            case MAIN -> "主投";
            case BACKUP -> "备选";
        }).append("  ·  ").append(name(candidate.target()))
                .append(assessment.feasible() ? "  ·  可考虑" : "  ·  有冲突");
        var ranking = candidate.ranking();
        out.append("\n分区  ").append(label(ranking.system())).append("  ").append(label(ranking.edition()))
                .append("  ").append(label(ranking.subject())).append("  ").append(label(ranking.division()));
        out.append("\nAI 政策  研究").append(rule(today, candidate, Use.RESEARCH))
                .append("、写作").append(rule(today, candidate, Use.WRITING))
                .append("、披露").append(rule(today, candidate, Use.DISCLOSURE))
                .append("、署名").append(rule(today, candidate, Use.AUTHORSHIP))
                .append("、自动代投").append(rule(today, candidate, Use.AUTOMATIC_SUBMISSION));
        long submitted = assessment.occupied().stream().filter(Slot::submitted).count();
        var limits = candidate.limits();
        out.append("\n同刊其他稿件  在投 ").append(submitted).append(" 篇，计划 ")
                .append(assessment.occupied().size() - submitted).append(" 篇。期刊等待上限")
                .append(limits.waiting() == null ? "未查明" : " " + limits.waiting() + " 篇");
        out.append("\n冷却期  ").append(limits.cooldownDays() == null ? "未查明" : limits.cooldownDays() + " 天")
                .append("  ·  起算点 ").append(label(limits.trigger())).append("  ·  ").append(switch (limits.applies()) {
                    case DOES_NOT_APPLY -> "本稿不适用";
                    case UNKNOWN -> "适用情形未查明";
                    case APPLIES -> limits.event() == null ? "本稿适用" : "起算日 " + limits.event();
                });
        assessment.eligibleFrom().ifPresent(day -> out.append("  ·  期满 ").append(day));
        var price = candidate.price();
        out.append("\n").append(price.openAccess() ? "开放获取" : "非开放获取").append("  ·  新增必付费用上限 ")
                .append(price.maximum() == null ? "未查明" : price.maximum() + " " + label(price.currency()));
        assessment.estimate().ifPresent(forecast -> out.append("\n本稿录用估计  ").append(forecast.low()).append("%–")
                .append(forecast.high()).append("%（有不确定性，请复核表单中的估计依据）"));
        var sources = new ArrayList<Source>();
        sources.add(ranking.source());
        sources.add(candidate.comparableWork());
        sources.add(limits.waitingSource());
        sources.add(limits.cooldownSource());
        sources.add(price.source());
        candidate.policies().values().forEach(policy -> sources.add(policy.source()));
        assessment.estimate().ifPresent(forecast -> sources.add(forecast.basis()));
        var earliestExpiry = sources.stream().map(Source::validThrough).min(LocalDate::compareTo).orElseThrow();
        var dates = sources.stream().map(Source::checked).distinct().sorted().toList();
        out.append("\n核对日  ").append(dates.getFirst());
        if (dates.size() > 1) out.append(" 至 ").append(dates.getLast());
        out.append("  ·  依据最早到期 ").append(earliestExpiry);
        if (earliestExpiry.isBefore(today)) out.append("（含已过期记录）");
        if (dates.getLast().isAfter(today)) out.append("（含未来核查日期）");
        if (!assessment.conflicts().isEmpty()) out.append("\n冲突  ").append(String.join("。", assessment.conflicts()));
        if (!assessment.risks().isEmpty()) out.append("\n待核对  ").append(String.join("。", assessment.risks()));
    }

    private static String rule(LocalDate today, Candidate candidate, Use use) {
        var clause = candidate.policies().get(use);
        if (clause == null) return "缺记录";
        if (clause.source().checked().isAfter(today) || clause.source().validThrough().isBefore(today)) return "待复核";
        return switch (clause.rule()) {
            case PERMITTED -> "允许";
            case REQUIRED -> "必需";
            case PROHIBITED -> "禁止";
            case UNKNOWN -> "未查明";
        };
    }

    private static String name(Target target) {
        return label(target.journal().name()) + "（" + label(target.routeId()) + "）";
    }

    private static String label(String text) {
        return LABEL.matcher(text).matches() && !DOMAIN.matcher(text).find() && VenueSources.safe(text)
                ? text : "〔详见表单〕";
    }
}
