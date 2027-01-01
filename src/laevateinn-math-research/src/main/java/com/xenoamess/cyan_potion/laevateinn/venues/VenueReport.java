package com.xenoamess.cyan_potion.laevateinn.venues;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner.*;

/** Render planner decisions without exposing evidence, submission IDs or other manuscripts. */
final class VenueReport {
    private static final Pattern LABEL = Pattern.compile("[\\p{L}\\p{M}\\p{N} .,&'’()（）·，、_+–—-]++");
    private static final Pattern DOMAIN = Pattern.compile("[\\p{L}\\d]\\.[a-zA-Z]{2,}");

    private VenueReport() {}

    // Only fixed labels and counts. Even apparently innocuous journal names and source labels are free text.
    static String excerpt(Request request, int edition, LocalDate today) {
        return excerpt(new VenueForm(request, null, false), edition, today);
    }

    static String excerpt(VenueForm form, int edition, LocalDate today) {
        var request = form.request();
        int total = request.options().size();
        var order = new ArrayList<Integer>(total);
        for (int i = 0; i < total; i++) {
            if (request.options().get(i).target().equals(form.choice())) order.addFirst(i);
            else order.add(i);
        }
        var out = new StringBuilder("第 ").append(edition).append(" 版选刊记录，共 ").append(total)
                .append(" 条路线，").append(form.choice() == null ? "按表单顺序列出。" : "先列玩家指定路线，编号沿用表单。指定不代表已登记。")
                .append(form.release() ? "表单选择取消计划。" : "")
                .append("仅据本版手工记录，未核对实时政策或在投状态。\n")
                .append("本稿登记的 AI 辅助  ").append(assistance(request));
        for (int i : order) {
            var candidate = request.options().get(i);
            var line = new StringBuilder("\n").append(i + 1).append(". ");
            if (candidate.target().equals(form.choice())) line.append("玩家指定，");
            line.append(tier(candidate))
                    .append(candidate.fits() ? "，自评适配" : "，自评不适配");
            if (!candidate.ranking().source().current(today) || !candidate.comparableWork().current(today))
                line.append("，分区或同类成果来源待复核");
            line.append("。").append(policies(today, candidate, false));
            if (prohibited(request, candidate, today)) line.append("。与已用 AI 辅助方式冲突");
            var limits = candidate.limits();
            if (!limits.cooldownCurrent(today)) line.append("。冷却依据待复核");
            else if (limits.cooldownDays() == null || limits.applies() == Applicability.UNKNOWN)
                line.append("。冷却期或适用情形未查明");
            else if (limits.applies() == Applicability.APPLIES && limits.cooldownDays() > 0)
                line.append("。冷却期 ").append(limits.cooldownDays()).append(" 天，须核对起算日与在投记录");
            line.append("。");
            out.append(line);
        }
        return out.toString();
    }

    static String render(Request request, Decision decision) {
        var out = new StringBuilder(reportText("选刊比较  ·  ")).append(decision.date()).append(reportText("  ·  仅据本机记录\n"));
        decision.playerChoice().ifPresent(target -> out.append(reportText("玩家指定  ")).append(name(target)).append('\n'));
        if (decision.recommendation().isPresent()) {
            var recommended = decision.recommendation().get();
            if (decision.playerChoice().isPresent()) {
                boolean registered = decision.registered().filter(slot -> !slot.submitted()
                        && slot.target().equals(recommended.candidate().target())
                        && slot.revision().equals(request.revision())).isPresent();
                out.append(registered ? reportText("本机计划已按玩家指定登记") : reportText("指定路线可考虑，请核对本版计划是否已登记"));
            } else out.append(reportText("首投建议  ")).append(name(recommended.candidate().target()));
            if (!recommended.risks().isEmpty()) out.append(reportText("  ·  仍需复核"));
            out.append('\n');
            explain(out, request, decision, recommended);
        } else if (decision.playerChoice().isPresent()) {
            out.append(reportText("指定路线不可用，暂不另荐。请核对候选、等待或改选。\n"));
        } else {
            out.append(reportText("暂无首投建议，请补充候选或核对下方冲突。\n"));
        }
        decision.registered().ifPresent(slot -> reservation(out, request, decision, slot));
        out.append(reportText("本稿登记的 AI 辅助  ")).append(assistance(request)).append('\n');
        var budget = request.budget();
        out.append(reportText("费用偏好  ")).append(switch (budget.preference()) {
            case PREFER_FREE -> reportText("优先免费");
            case FREE_ONLY -> reportText("仅免费");
            case CAP -> reportText("上限 ") + budget.cap() + " " + label(budget.currency()) + reportText("（含已付 ") + budget.paid() + reportText("）");
            case UNRESTRICTED -> reportText("不限金额");
        }).append(budget.needOpen() ? reportText("  ·  需要开放获取") : "");
        out.append(reportText("\n同刊上限  项目内计划与在投合计 ")).append(decision.projectLimit()).append(reportText(" 篇，按稿件去重。"));
        out.append(reportText("\n未向期刊发送材料或承诺付费。请在表单中核对原始依据。"));
        int index = 0;
        for (var assessment : decision.comparison()) {
            out.append("\n\n").append(++index).append(". ");
            describe(out, assessment, decision.date(), request, decision.projectLimit());
        }
        return out.toString();
    }

    // Never print Decision.reason(). It contains the player's free-text fit notes.
    private static void explain(StringBuilder out, Request request, Decision decision, Assessment selected) {
        Candidate candidate = selected.candidate();
        boolean manual = decision.playerChoice().isPresent();
        out.append(reportText("首投理由  ")).append(manual ? reportText("按玩家指定") : reportText("自动比较"))
                .append(reportText("，选中表中第 ")).append(request.options().indexOf(candidate) + 1)
                .append(reportText(" 条")).append(tier(candidate)).append(reportText("路线，稿型与学科匹配。"));
        var price = candidate.price();
        boolean paid = price.maximum().signum() > 0;
        if (!manual) {
            if (request.budget().preference() == Preference.PREFER_FREE)
                out.append(paid ? reportText("没有可行的免费路线。") : reportText("优先选择免费路线。"));
            if (selected.occupancyUncertain()) out.append(reportText("已考虑刊名不明的在投或计划可能占用的名额。"));
            else out.append(selected.occupied().isEmpty() ? reportText("同刊暂无其他在投或计划。") : reportText("同刊已有其他稿件。"));
            out.append(reportText("同等条件按表内适配顺序选择。"));
        }
        if (paid) out.append(reportText("新增必付费用最高 ")).append(price.maximum()).append(' ')
                .append(label(price.currency())).append(reportText("，请核对费用和适配理由。"));
        out.append('\n');
    }

    private static void reservation(StringBuilder out, Request request, Decision decision, Slot slot) {
        out.append(slot.submitted() ? reportText("本篇在投  ") : reportText("本篇已占计划名额  ")).append(name(slot.target())).append('\n');
        // Manual submission entries have an edition number in this field and their own provenance.
        if (slot.submitted() || !slot.revision().matches("v[1-9][0-9]*-[0-9a-f]{64}")) return;
        boolean changed = false;
        if (!slot.revision().equals(request.revision())) {
            out.append(reportText("已占名额对应另一版稿件。"));
            changed = true;
        }
        if (!slot.evidence().equals(decision.rulesDigest())
                && !slot.evidence().startsWith(decision.rulesDigest() + "#")) {
            out.append(reportText("登记名额后第 2 步规范已变化。"));
            changed = true;
        }
        if (decision.recommendation().isEmpty()) {
            out.append(reportText("当前没有可用建议，原计划仍保留。"));
            changed = true;
        } else if (!decision.recommendation().get().candidate().target().equals(slot.target())) {
            out.append(reportText("当前建议与原计划不同，名额尚未切换。"));
            changed = true;
        }
        if (changed) out.append(reportText("请在最新稿复核后重新保存选刊表，或取消计划。\n"));
    }

    private static String assistance(Request request) {
        var assistance = request.actualAssistance();
        return assistance.isEmpty() ? reportText("无") : assistance.size() == 2
                ? reportText("研究和写作") : assistance.contains(Use.RESEARCH) ? reportText("仅研究") : reportText("仅写作");
    }

    private static String tier(Candidate candidate) {
        return switch (candidate.tier()) {
            case STRETCH -> reportText("冲刺");
            case MAIN -> reportText("主投");
            case BACKUP -> reportText("备选");
        };
    }

    private static String policies(LocalDate today, Candidate candidate, boolean includeDates) {
        return reportText("AI 政策  研究") + rule(today, candidate, Use.RESEARCH, includeDates)
                + reportText("、写作") + rule(today, candidate, Use.WRITING, includeDates)
                + reportText("、披露") + rule(today, candidate, Use.DISCLOSURE, includeDates)
                + reportText("、署名") + rule(today, candidate, Use.AUTHORSHIP, includeDates)
                + reportText("、自动代投") + rule(today, candidate, Use.AUTOMATIC_SUBMISSION, includeDates);
    }

    private static boolean prohibited(Request request, Candidate candidate, LocalDate today) {
        return request.actualAssistance().stream().map(candidate.policies()::get)
                .anyMatch(c -> c != null && c.source().current(today) && c.rule() == Rule.PROHIBITED);
    }

    private static void describe(StringBuilder out, Assessment assessment, LocalDate today, Request request,
                                 int projectLimit) {
        var candidate = assessment.candidate();
        out.append(tier(candidate)).append("  ·  ").append(name(candidate.target()))
                .append(assessment.feasible() ? reportText("  ·  可考虑") : assessment.writingTarget()
                        ? reportText("  ·  有冲突，仅作写作参考，不预留名额") : reportText("  ·  有冲突"));
        var ranking = candidate.ranking();
        out.append(reportText("\n分区  ")).append(label(ranking.system())).append("  ").append(label(ranking.edition()))
                .append("  ").append(label(ranking.subject())).append("  ").append(label(ranking.division()));
        out.append('\n').append(policies(today, candidate, true));
        if (candidate.policies().size() != Use.values().length ||
                candidate.policies().values().stream().anyMatch(clause -> !clause.source().current(today))) {
            out.append(reportText("\n请核对期刊最新 AI 政策，更新条款来源和核对日。来源注明截止日时请一并填写。"));
        }
        if (prohibited(request, candidate, today)) {
            out.append(reportText("\n本稿已使用期刊禁止的 AI 辅助方式。请保留真实使用记录，改选允许该用途的期刊。"));
            for (Use use : Use.values()) {
                var policy = candidate.policies().get(use);
                if (request.actualAssistance().contains(use) && policy != null
                        && policy.source().current(today) && policy.rule() == Rule.PROHIBITED) {
                    out.append("\n").append(use == Use.RESEARCH ? reportText("AI研究") : reportText("AI写作"))
                            .append(reportText("禁用依据  ")).append(sourceDates(policy.source())).append(reportText("。来源见本段表单。"));
                }
            }
        }
        long submitted = assessment.occupied().stream().filter(Slot::submitted).count();
        var limits = candidate.limits();
        out.append(assessment.occupancyUncertain() ? reportText("\n已识别的同刊其他稿件") : reportText("\n同刊其他稿件"))
                .append(reportText("  在投 ")).append(submitted).append(reportText(" 篇，计划 "))
                .append(assessment.occupied().size() - submitted).append(reportText(" 篇。期刊等待上限"))
                .append(limits.waiting() == null ? reportText("未查明") : " " + limits.waiting() + reportText(" 篇"));
        if (!limits.waitingCurrent(today)) {
            out.append(reportText("（名额依据待复核，暂不计算余量，")).append(sourceDates(limits.waitingSource())).append(reportText("）"));
        } else if (assessment.occupancyUncertain()) {
            out.append(reportText("（部分记录的刊名无法识别，暂不显示确切余量）"));
        } else if (limits.waiting() != null) {
            int cap = Math.min(projectLimit, limits.waiting());
            int remaining = Math.max(0, cap - assessment.occupied().size());
            out.append(reportText("。按较严上限 ")).append(cap).append(reportText(" 篇，扣除其他稿件后剩 "))
                    .append(remaining).append(reportText(" 个名额（含本篇可能已占名额）"));
        }
        out.append(reportText("\n冷却期  ")).append(limits.cooldownDays() == null ? reportText("未查明") : limits.cooldownDays() + reportText(" 天"))
                .append(reportText("  ·  起算点 ")).append(label(limits.trigger())).append("  ·  ").append(switch (limits.applies()) {
                    case DOES_NOT_APPLY -> reportText("本稿不适用");
                    case UNKNOWN -> reportText("适用情形未查明");
                    case APPLIES -> limits.event() == null ? reportText("本稿适用") : reportText("起算日 ") + limits.event();
                });
        if (!limits.cooldownCurrent(today)) out.append(reportText("（冷却依据待复核，"))
                .append(sourceDates(limits.cooldownSource())).append(reportText("）"));
        else assessment.eligibleFrom().ifPresent(day -> out.append(reportText("  ·  期满 ")).append(day));
        var price = candidate.price();
        out.append("\n").append(price.openAccess() ? reportText("开放获取") : reportText("非开放获取")).append(reportText("  ·  新增必付费用上限 "))
                .append(price.maximum() == null ? reportText("未查明") : price.maximum() + " " + label(price.currency()));
        budgetAdvice(out, request.budget(), price, today);
        var estimate = assessment.estimate().filter(forecast -> forecast.basis().current(today));
        estimate.ifPresent(forecast -> out.append(reportText("\n本稿录用估计  ")).append(forecast.low()).append("%–")
                .append(forecast.high()).append(reportText("%（有不确定性，请复核表单中的估计依据）")));
        var sources = new ArrayList<Source>();
        sources.add(ranking.source());
        sources.add(candidate.comparableWork());
        if (limits.waitingSource() != null) sources.add(limits.waitingSource());
        if (limits.cooldownSource() != null) sources.add(limits.cooldownSource());
        sources.add(price.source());
        candidate.policies().values().forEach(policy -> sources.add(policy.source()));
        estimate.ifPresent(forecast -> sources.add(forecast.basis()));
        summarizeDates(out, sources, today);
        if (!assessment.conflicts().isEmpty()) out.append(reportText("\n冲突  ")).append(String.join(reportText("。"), assessment.conflicts()));
        if (!assessment.risks().isEmpty()) out.append(reportText("\n待核对  ")).append(String.join(reportText("。"), assessment.risks()));
    }

    private static String sourceDates(Source source) {
        if (source == null) return reportText("缺少来源");
        return reportText("核对日 ") + source.checked() + (source.validThrough() == null
                ? reportText("，未注明截止日") : reportText("，有效至 ") + source.validThrough());
    }

    private static void summarizeDates(StringBuilder out, List<Source> sources, LocalDate today) {
        var dates = sources.stream().map(Source::checked).distinct().sorted().toList();
        out.append(reportText("\n核对日  ")).append(dates.getFirst());
        if (dates.size() > 1) out.append(reportText(" 至 ")).append(dates.getLast());
        var deadlines = sources.stream().map(Source::validThrough).filter(Objects::nonNull).sorted().toList();
        if (!deadlines.isEmpty()) {
            out.append(deadlines.size() == sources.size() ? reportText("  ·  依据最早到期 ") : reportText("  ·  已注明截止日的依据最早到期 "))
                    .append(deadlines.getFirst());
            if (deadlines.getFirst().isBefore(today)) out.append(reportText("（含已过期记录）"));
        }
        if (deadlines.size() < sources.size()) {
            out.append(deadlines.isEmpty() ? reportText("  ·  所有依据均") : reportText("  ·  部分依据"))
                    .append(reportText("未注明截止日，条款变更时及投稿前须复核"));
        }
        if (dates.getLast().isAfter(today)) out.append(reportText("（含未来核查日期）"));
    }

    private static void budgetAdvice(StringBuilder out, Budget budget, Price price, LocalDate today) {
        if (!price.source().current(today) || price.maximum() == null) {
            out.append(reportText("\n请核实期刊收费标准与减免条件，更新新增必付费用上限。"));
        } else if (budget.preference() == Preference.FREE_ONLY && price.maximum().signum() > 0) {
            out.append(reportText("\n请选择免费路线，或在确认全额减免后更新费用。"));
        } else if (budget.preference() == Preference.CAP) {
            if (price.maximum().signum() > 0 && !budget.currency().equalsIgnoreCase(price.currency())) {
                out.append(reportText("\n请先核实换算依据，将费用统一为预算币种后重新比较。"));
                return;
            }
            var total = budget.paid().add(price.maximum());
            var excess = total.subtract(budget.cap());
            if (excess.signum() > 0) {
                out.append(reportText("\n含已付费用合计最高 ")).append(total).append(" ").append(label(budget.currency()))
                        .append(reportText("，超出预算 ")).append(excess).append(" ").append(label(budget.currency()))
                        .append(reportText("。请核对预算与减免条件。"));
            }
        }
    }

    private static String rule(LocalDate today, Candidate candidate, Use use, boolean includeDates) {
        var clause = candidate.policies().get(use);
        if (clause == null) return reportText("缺记录");
        var source = clause.source();
        if (!source.current(today)) {
            if (!includeDates) return reportText("待复核");
            if (source.checked().isAfter(today)) return reportText("待复核（核对日在未来）");
            return reportText("待复核（已于 ") + source.validThrough() + reportText(" 到期）");
        }
        return switch (clause.rule()) {
            case PERMITTED -> reportText("允许");
            case REQUIRED -> reportText("必需");
            case PROHIBITED -> reportText("禁止");
            case UNKNOWN -> reportText("未查明");
        };
    }

    private static String name(Target target) {
        return label(target.journal().name()) + "（" + label(target.routeId()) + "）";
    }

    private static String label(String text) {
        return LABEL.matcher(text).matches() && !DOMAIN.matcher(text).find() && VenueSources.safe(text)
                ? text : reportText("〔详见表单〕");
    }
}
