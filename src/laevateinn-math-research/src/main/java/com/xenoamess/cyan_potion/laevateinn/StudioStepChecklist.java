package com.xenoamess.cyan_potion.laevateinn;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;

import java.util.EnumSet;
import java.util.List;
import java.util.StringJoiner;

/** Read-only checklist for the current goal. A prior pass describes its own revision only. */
final class StudioStepChecklist {
    private static final String[] STEPS = {"选题", "开题与初稿", "选刊", "迭代优化", "本机形式化",
            "审计与修稿", "核验参考文献", "梳理经验与上架"};

    private StudioStepChecklist() {}

    static String report(ResearchRun run) {
        if (run == null) return reportText("研究步骤清单\n没有可读取的研究记录，无法判断进度。");
        boolean derivative = false;
        boolean priorAudit = false;
        int revisedAt = 0;
        boolean localChange = false;
        var passed = new boolean[STEPS.length];
        var lastDecision = new ResearchRun.Event[STEPS.length];
        var skips = new ResearchRun.Event[STEPS.length];
        for (var event : run.history().reversed()) {
            if (event.action() == ResearchRun.Action.DERIVE) {
                derivative = true;
                break;
            }
            if (event.action() == ResearchRun.Action.REAUDIT) priorAudit = true;
            int step = event.step();
            if (priorAudit && step >= 6) continue;
            if (step < 0 || step >= STEPS.length) continue;
            if (event.action() == ResearchRun.Action.SKIP) skips[step] = event;
            if (lastDecision[step] != null) continue;
            if (event.action() == ResearchRun.Action.REPROVE && run.step() == 4 && revisedAt == 0) {
                revisedAt = step;
                localChange = true;
                continue;
            }
            // Earlier proof decisions belong to the previous edition.
            if (localChange && step == 4) continue;
            if (event.action() == ResearchRun.Action.RECHECK) {
                lastDecision[step] = event;
                continue;
            }
            if (event.report() == null) continue;
            lastDecision[step] = event;
            // Only the most recent local edit can identify which step is waiting for a new proof.
            if (revisedAt == 0 && ResearchRun.requiresRevisionProof(event)
                    && (run.step() == 4 || run.phase() == ResearchRun.Status.LIMIT && step == run.step()
                    && event.group() == run.group() && event.attempt().number() == run.groupLimit())) {
                revisedAt = step;
            }
            if (event.action() != ResearchRun.Action.PASS) continue;
            passed[step] = event.attempt() != null && event.attempt().step() == step && event.gaps().isEmpty()
                    && event.report().gaps(step).isEmpty();
        }
        var skipped = run.skipped();
        if (skipped.contains(4) || run.phase() == ResearchRun.Status.COLLISION
                || run.phase() == ResearchRun.Status.FAILED) revisedAt = 0;
        var out = new StringBuilder(reportText("研究步骤清单  ·  仅列本目标记录，验收只对应当时版本。"));
        for (int step = 0; step < STEPS.length; step++) {
            out.append(reportText("\n第 ")).append(step).append(reportText(" 步  ")).append(reportText(STEPS[step])).append("  ·  ");
            if (skipped.contains(step)) {
                out.append(reportText("人工跳过，未核实"));
                if (step == 7 && run.phase() == ResearchRun.Status.SHELVED) out.append(reportText("  ·  已上架"));
                if (step == 0 && run.phase() == ResearchRun.Status.POOL) out.append(reportText("  ·  已入思维池"));
            } else if (step == 6 && run.auditNeedsRecheck()) {
                out.append(reportText("原验收记录已保留，引用待重核"));
            } else if (step == run.step()) {
                out.append(current(run, passed[step], lastDecision[step]));
                out.append("  ·  ").append(StudioResearch.attempts(run));
                // Collision gaps can be a private supporting quote. Ordinary work is suspended or finished.
                if (run.phase() == ResearchRun.Status.COLLISION || run.phase() == ResearchRun.Status.FAILED) continue;
                if (step == 4 && revisedAt != 0 && !passed[4])
                    out.append(ReportText.format("checklist.recheckStep", "  ·  第 " + revisedAt, "step", revisedAt))
                            .append(localChange ? reportText(" 步发现稿件已换版，补验新版") : reportText(" 步修稿后补验新版"));
            } else if (step == 0) {
                out.append(reportText("抽题批次另记"));
            } else if (step == 4 && revisedAt != 0) {
                out.append(reportText("新版待补验，处理本组上限后返回第 4 步"));
            } else if (step == 5 && revisedAt == 6) {
                if (passed[5]) out.append(reportText("旧版已验收，"));
                out.append(reportText("新版待第 6 步补审"));
            } else if (step == revisedAt) {
                out.append(localChange ? reportText("稿件已换版，") : reportText("已修稿，"))
                        .append(step == 5 ? reportText("第 4 步后重新审阅新版") : reportText("第 4 步后重新核验引用"));
            } else if (step == 6 && revisedAt == 5 && skipped.contains(5)) {
                out.append(reportText("新版证明通过后进入"));
            } else if (step < run.step()) {
                out.append(passed[step] ? reportText("当时已验收") : reportText("无本目标验收记录"));
            } else if (run.step() == 0) {
                out.append(reportText("选卡开题后另记"));
            } else {
                out.append(reportText("尚未进入"));
            }
            var materials = new StringJoiner(reportText("、"));
            for (Check check : EnumSet.copyOf(StepReport.required(step))) materials.add(reportText(check.description()));
            if (step == 1 && derivative) materials.add(reportText(Check.DERIVATIVE.description()));
            if (step == 3) materials.add(reportText(Check.TARGET.description()) + reportText("或") + reportText(Check.EXHAUSTED.description()));
            if (step == 4 || step == 6) materials.add(reportText(Check.MODEL_OPINION.description()));
            if (step == 5) materials.add(reportText("同一规范下两次独立审稿"));
            if (step == 6) materials.add(reportText("初核与盲核的会话和表格各自独立"));
            out.append(reportText("\n  要求  ")).append(materials);
            if (skips[step] != null) {
                var gaps = skips[step].gaps();
                appendGaps(out, lastDecision[step], gaps, reportText("跳过时待核 ") + gaps.size() + reportText(" 项"));
            } else if (step == run.step()) {
                var review = StudioReview.recentReview(run);
                if (review != null && ResearchPilot.missingSourceRetry(review)) {
                    out.append("\n  ").append(reportText(StudioReview.SOURCE_NOTICE));
                    continue;
                }
                String supplement = StudioReview.supplementaryReview(run, review);
                if (!supplement.isEmpty()) {
                    out.append("\n  ").append(supplement);
                    continue;
                }
                String transport = StudioReview.transportNotice(run);
                appendGaps(out, lastDecision[step], run.gaps(),
                        transport.isEmpty() ? reportText("当前待核 ") + run.gaps().size() + reportText(" 项") : transport);
            }
        }
        return out.toString();
    }

    private static void appendGaps(StringBuilder out, ResearchRun.Event decision, List<String> gaps, String label) {
        if (gaps.isEmpty()) return;
        String proof = StudioReview.proofRetry(decision);
        if (!proof.isEmpty() && gaps.equals(decision.gaps())) {
            out.append("\n  ").append(proof).append(reportText(StudioReview.PROOF_PENDING));
            return;
        }
        out.append("\n  ").append(label);
        if (decision == null || decision.action() != ResearchRun.Action.RETRY
                && decision.action() != ResearchRun.Action.BLOCK) return;
        // Free-form reasons precede the local checks. A pasted reason can look exactly like a failed check.
        int start = decision.report().unresolved().size();
        int end = decision.gaps().size();
        if (start > end || gaps.size() < end || !gaps.subList(0, end).equals(decision.gaps())) return;
        var checks = decision.gaps().subList(start, end);
        // Only records with a local suffix distinguish model issues from diagnostics. Never infer
        // that distinction from the wording of a free-form reason, especially in older journals.
        int local = decision.report().localGapCount();
        if (local > 0) {
            out.append(reportText("\n  答复列出 ")).append(start - local).append(reportText(" 项 · 本机反馈 ")).append(local)
                    .append(reportText(" 项 · 验收条件 ")).append(checks.size()).append(reportText(" 项"));
            if (gaps.size() > end) out.append(reportText(" · 后续新增 ")).append(gaps.size() - end).append(reportText(" 项"));
        }
        var affected = EnumSet.noneOf(Check.class);
        for (String kind : List.of("缺少核验", "回执版本不符", "回执重复")) {
            var names = new StringJoiner(reportText("、"));
            for (Check check : Check.values()) {
                if (checks.contains(kind + " · " + check.description())) {
                    names.add(reportText(check.description()));
                    affected.add(check);
                }
            }
            if (names.length() > 0) out.append("\n  ").append(reportText(kind)).append("  ").append(names);
        }
        if (decision.step() == 4 && (affected.contains(Check.INVENTORY) || affected.contains(Check.LOCAL_PROOFS))) {
            out.append(reportText("\n  按全文清单逐项对齐同版 Lean 源码重放和本机 Comparator 结果。"))
                    .append(reportText("同一编号两项都通过，且声明、证明和依赖一致，才计入交集。此处只验本机。"));
        }
        if (decision.step() == 6) {
            boolean shared = checks.contains("请核对盲核会话和表格的独立性");
            if (shared) out.append(reportText("\n  初核与盲核的独立性未通过。"));
            if (shared || affected.contains(Check.BLIND)) {
                out.append(reportText("\n  另开只读会话，独立核对同版全部引用并单独留表，再对齐两表、裁决分歧。"));
            }
            if (checks.contains("核验中途停下，请继续全量初核、独立盲核和修复复核")) {
                out.append(reportText("\n  核验中途停下，仍需继续。修订后重新全量初核和独立盲核。"));
            }
        }
    }

    private static String collision(ResearchRun run, ResearchRun.Event decision) {
        String reason = reportText("撞题记录待核对。");
        if (decision != null && decision.action() == ResearchRun.Action.COLLISION && decision.report() != null) {
            var report = decision.report();
            if (report.meaning() == StepReport.Meaning.COLLISION && decision.gaps().equals(List.of(report.quote()))) {
                var evidence = report.receipts().stream().filter(r -> r.check() == Check.OVERLAP).toList();
                if (evidence.size() == 1 && evidence.getFirst().revision().equals(report.revision()))
                    reason = reportText("撞题，前作覆盖核心问题。请核对原文的假设、结论和覆盖范围。");
            } else if (decision.step() == 1 && StudioReview.localChecks(decision).contains("请另存衍生目标并重新查重")) {
                reason = reportText("缺少可核验的衍生目标。");
            }
        }
        return reason + "\n  " + (run.hold() == ResearchRun.Hold.NONE ? reportText("在") : reportText("恢复后再到"))
                + reportText("「研究记录 → 处理撞题」选「A」从第 1 步另找衍生问题并重新查重，或选「C」结束本篇，记为失败，不上架。")
                + reportText("两种选择都保留原稿和证据。");
    }

    private static String current(ResearchRun run, boolean passed, ResearchRun.Event decision) {
        String hold = switch (run.hold()) {
            case PAUSED -> reportText("已暂停，");
            case STOPPED -> reportText("已停止，");
            case NONE -> "";
        };
        return hold + switch (run.phase()) {
            case READY -> run.gaps().isEmpty() || !StudioReview.transportNotice(run).isEmpty()
                    ? reportText("当前步骤，等待派发") : reportText("当前步骤，待补核");
            case PENDING -> reportText("已预留请求，尚无回执");
            case UNKNOWN -> reportText("送达情况未知，先核对记录");
            case BLOCKED -> reportText("有阻碍待处理");
            case PAUSED -> run.needsNewPass() ? reportText("原回执须重新核验，恢复后留在本步")
                    : passed ? reportText("当时已验收，恢复后推进") : reportText("待核对验收记录");
            case STOPPED -> reportText("停止派发");
            case LIMIT -> reportText("已达本组上限，待人工决定");
            case COLLISION -> collision(run, decision);
            case SHELVED -> passed ? reportText("已上架，已记录本步验收") : reportText("已上架，待核对验收记录");
            case POOL -> passed ? reportText("已入思维池") : reportText("已入思维池，待核对批次");
            case FAILED -> reportText("已终止，未上架");
        };
    }
}
