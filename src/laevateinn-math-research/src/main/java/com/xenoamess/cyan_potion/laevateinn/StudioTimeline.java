package com.xenoamess.cyan_potion.laevateinn;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.auditdesk.ReviewStageArchive;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.StudioReviewScores;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** Read-only desk summary. Only local labels and counts are safe to display in screenshots. */
final class StudioTimeline {
    private static final int EVENTS = 24;
    private static final int GAPS = 10;
    private static final String MISSING_CONCLUSION = "主任务尚无明确完成结论及原句";
    private static final String OPTIMIZATION_GAP = "需核实同刊估计达标或主线已讲透且无可执行改进";
    private static final String[] STEPS = {"选题", "开题与初稿", "选刊", "迭代优化", "本机形式化",
            "审计与修稿", "核验参考文献", "梳理经验与上架"};
    private static final Map<String, String> GAP_LABELS = gapLabels();

    private StudioTimeline() { }

    static String report(ResearchRun run) {
        return report(run, null, null);
    }

    static String report(ResearchRun run, Notebook book, Path profile) {
        if (run == null) return reportText("研究时间线\n没有可读取的研究记录，无法判断进度。");

        int dispatches = 0, answers = 0, rejected = 0, interrupted = 0, instructions = 0;
        for (var event : run.history()) {
            switch (event.action()) {
                case DISPATCH -> dispatches++;
                case REJECT -> rejected++;
                case INTERRUPT -> interrupted++;
                case INSTRUCT -> instructions++;
                default -> { }
            }
            // A local retry records an accepted turn, but carries no model answer.
            if (event.report() != null && !event.report().localRetryOnly()) answers++;
        }
        var text = new StringBuilder(reportText("研究时间线  ·  第 ")).append(run.step()).append(reportText(" 步  "))
                .append(reportText(STEPS[run.step()])).append('\n');
        switch (run.hold()) {
            case PAUSED -> text.append(reportText("已暂停，恢复前不再派发。\n"));
            case STOPPED -> text.append(reportText("已停止，已保留进度和本组计数。\n"));
            case NONE -> { }
        }
        if (run.hold() != ResearchRun.Hold.NONE) {
            text.append(reportText("先在最新版「研究记录」点「恢复研究」，再处理待办。\n"));
        }
        text.append(status(run));
        var target = currentTarget(run.history());
        var skippedSteps = run.skipped();
        appendProofHistory(text, run);
        if (run.step() == 5 && book != null) appendReviewProgress(text, run, target, book, profile);
        if (run.step() > 0 && run.pending() != null) text.append('\n').append(reportText(StudioReview.REQUEST_ID_HINT));
        text.append('\n').append(ReportText.format("timeline.group", "第 " + run.group() + " 组  ·  已用 ",
                "group", run.group())).append(StudioResearch.roundUsage(run, " / ", reportText(" 轮")));
        if (run.pending() != null) text.append(reportText("  ·  另预留 1 轮"));
        text.append(reportText("\n累计派发记录 ")).append(dispatches).append(reportText(" 条  ·  已发且确认受理 "))
                .append(run.total()).append(reportText(" 轮  ·  有结果 ")).append(answers).append(reportText(" 轮"));
        if (rejected + interrupted > 0) {
            text.append(reportText("\n未受理 ")).append(rejected).append(reportText(" 次，不计轮次。受理后中断 "))
                    .append(interrupted).append(reportText(" 轮，已计入轮次。"));
        }
        String skipped = skippedSteps.stream().sorted().map(String::valueOf).collect(Collectors.joining(reportText("、")));
        text.append(reportText("\n本地指令 ")).append(instructions).append(reportText(" 条  ·  本目标人工跳过"))
                .append(skipped.isEmpty() ? reportText("  无") : reportText("第 ") + skipped + reportText(" 步，仍未核实"));
        StudioInstructions.append(text, run, instructions);
        for (String hint : StudioReview.guidance(run)) text.append("\n· ").append(hint);
        if (run.phase() == ResearchRun.Status.SHELVED) appendShelfChecks(text, run);
        if (!skipped.isEmpty()) appendSkipped(text, target);
        if (!run.gaps().isEmpty() && !skippedSteps.contains(run.step())) {
            var gaps = summary(run.gaps(), target);
            text.append(reportText("\n\n本步缺口与待核记录  ·  ")).append(gaps.count()).append(reportText(" 项"));
            appendGaps(text, gaps);
            if (run.step() == 5 && gaps.checks().contains("缺少核验 · " + StepReport.Check.EQUAL_REVIEWS.description())) {
                text.append('\n').append(reportText(StudioReview.PAIR_REQUIREMENT))
                        .append(reportText("可在「研究助手 → 审稿轮次」查看记录。"));
            }
        }

        int size = run.history().size();
        if (size == 0) return text.append(reportText("\n\n暂无研究事件。")).toString();
        if (target.size() > EVENTS) appendEarlierIssues(text, target.subList(0, target.size() - EVENTS));
        text.append(reportText("\n\n最近记录  ·  从新到旧"));
        boolean priorAudit = false;
        var supplementary = run.step() == 6 ? StudioReview.recentReview(run) : null;
        String supplement = StudioReview.supplementaryReview(run, supplementary);
        for (int i = size; i > Math.max(0, size - EVENTS); i--) {
            var event = run.history().get(i - 1);
            if (event.action() == ResearchRun.Action.REAUDIT) priorAudit = true;
            text.append('\n').append(i).append(ReportText.format("timeline.event",
                    "  第 " + event.step() + " 步  " + event.group() + " 组",
                    "step", event.step(), "group", event.group()));
            if (event.attempt() != null) {
                String round = Integer.toString(event.attempt().number());
                // Group numbers restart on a new target, and step 7 restarts after a fresh audit.
                if (i > size - target.size() && !(priorAudit && event.step() == 7)) {
                    int limit = run.groupLimit(event.step(), event.group());
                    if (limit != ResearchRun.UNLIMITED) round += " / " + limit;
                }
                text.append(ReportText.format("timeline.round", " 第 " + round + " 轮", "round", round));
            }
            text.append("  ·  ").append(event == supplementary && !supplement.isEmpty()
                    ? supplement : describe(run.history(), i - 1, instructions));
            if (event.action() == ResearchRun.Action.EXTEND) {
                int rounds = event.nextLimit() == null ? run.limit() : event.nextLimit();
                if (rounds == ResearchRun.UNLIMITED) text.append(reportText("，轮次不限"));
                else text.append(reportText("，上限 ")).append(rounds).append(reportText(" 轮"));
            }
            if (event.action() == ResearchRun.Action.INSTRUCT) instructions--;
        }
        if (size > EVENTS) text.append(reportText("\n另有 ")).append(size - EVENTS).append(reportText(" 条更早的记录。"));
        return text.toString();
    }

    // Runs on the inspection worker. Only display counts from the same saved paper.
    private static void appendReviewProgress(StringBuilder text, ResearchRun run, List<ResearchRun.Event> target,
                                             Notebook book, Path profile) {
        try {
            var pending = ReviewStageArchive.outstanding(book, run.id(), profile);
            if (pending.isEmpty()) return;
            var revision = Stage.revisionOf(book, run.id());
            if (book.run(run.id()).filter(run::equals).isEmpty()) return;
            int current = edition(revision);
            if (current == 0 || pending.values().stream().anyMatch(issue -> issue.edition() > current)) return;
            long prior = pending.values().stream().filter(issue -> issue.edition() < current).count();
            text.append(reportText("\n自动审稿  ·  "));
            switch (lastReviewMatch(target, revision)) {
                case RAW -> text.append(reportText("上次审稿已取得同版两轮独审回执。"));
                case ADJUDICATED -> text.append(reportText("上次审稿")).append(reportText(StudioReview.ADJUDICATED)).append(reportText("。"));
                case NONE -> { }
            }
            text.append(reportText("待核对的旧版意见 ")).append(prior).append(reportText(" 条，本版意见 "))
                    .append(pending.size() - prior).append(reportText(" 条。"));
            text.append(reportText("\n可在「研究助手 → 审稿轮次」查看意见。主笔复核后才能逐条关闭。"));
        } catch (IOException | IllegalArgumentException | SecurityException unavailable) {
            text.append(reportText("\n暂时无法核对审稿意见数，请刷新本篇研究记录。"));
        }
    }

    private static StudioReviewScores.Match lastReviewMatch(List<ResearchRun.Event> target, String revision) {
        for (var event : target.reversed()) {
            if (event.step() != 5) break;
            if (event.report() == null) continue;
            var last = event.report();
            if (event.action() != ResearchRun.Action.RETRY || !revision.equals(last.revision())
                    || event.attempt() == null || !revision.equals(event.attempt().revision())) break;
            return StudioReviewScores.match(last);
        }
        return StudioReviewScores.Match.NONE;
    }

    // Only the edition number from a canonical archived revision is safe to show. Compare the full keys.
    static int edition(String revision) {
        return revision.matches("v[1-9][0-9]{0,8}-[0-9a-f]{64}")
                ? Integer.parseInt(revision, 1, revision.indexOf('-'), 10) : 0;
    }

    record ProofHistory(int passed, int revised, int revisionStep, boolean localChange) { }

    static ProofHistory proofHistory(ResearchRun run) {
        if (run.step() < 4 || run.step() > 6 || run.phase() == ResearchRun.Status.COLLISION
                || run.phase() == ResearchRun.Status.FAILED || run.phase() == ResearchRun.Status.PAUSED
                || run.skipped().contains(4)) return null;
        var target = currentTarget(run.history());
        int i = target.size() - 1;
        int local = -1;
        // The completed review of the same edition can lie between proof and a citation edit.
        while (i >= 0 && (target.get(i).action() != ResearchRun.Action.PASS || target.get(i).step() == 5)) {
            if (target.get(i).action() == ResearchRun.Action.REPROVE && local < 0) local = i;
            i--;
        }
        if (i < 0) return null;
        var pass = target.get(i);
        var proof = pass.report();
        if (pass.step() != 4 || proof == null || pass.attempt() == null || pass.attempt().step() != 4
                || pass.attempt().group() != pass.group() || !pass.attempt().revision().equals(proof.revision())
                || !pass.gaps().isEmpty() || !proof.gaps(4).isEmpty()
                || proof.receipts().stream().noneMatch(r -> r.check() == StepReport.Check.MODEL_OPINION)) return null;
        String revision = proof.revision();
        int passed = edition(revision);
        if (passed == 0) return null;

        // The latest proof can be older than the visible event list. Follow the actual edit, never a quoted gap.
        int revised = 0, revisionStep = 0;
        // A saved draft can already have been reviewed before the local version check ran.
        // Only the check identifies which revision now needs proof, not those earlier replies.
        if (local >= 0) {
            var change = target.get(local);
            revision = change.proofRevision();
            revisionStep = change.step();
            revised = edition(revision);
            if (revised <= passed) return null;
            i = local;
        }
        for (var event : target.subList(i + 1, target.size())) {
            if (event.action() == ResearchRun.Action.QUARANTINE || event.action() == ResearchRun.Action.UNKNOWN
                    || event.step() < 4 || event.step() > 6) return null;
            if (event.attempt() != null && !revision.equals(event.attempt().revision())) return null;
            if (event.report() == null || revision.equals(event.report().revision())) continue;
            if (revised != 0 || !ResearchRun.requiresRevisionProof(event)) return null;
            revisionStep = event.step();
            revision = event.report().revision();
            revised = edition(revision);
            if (revised <= passed) return null;
        }
        if (run.pending() != null && !revision.equals(run.pending().revision())) return null;
        // Ready and capped runs have no pending request. Once dispatched the workflow must agree.
        if (run.step() == 4 && run.status() == ResearchRun.Status.PENDING
                && run.proofRevisionStep() != revisionStep) return null;
        return new ProofHistory(passed, revised, revisionStep, local >= 0);
    }

    private static void appendProofHistory(StringBuilder text, ResearchRun run) {
        var proof = proofHistory(run);
        if (proof == null) return;
        String previous = reportText("\n按研究记录，第 ") + proof.passed() + reportText(" 版已通过第 4 步全文核验。");
        if (proof.revised() != 0) {
            text.append(previous).append(reportText("第 ")).append(proof.revisionStep())
                    .append(proof.localChange() ? reportText(" 步发现稿件已换版，第 ") : reportText(" 步修稿后，第 "))
                    .append(proof.revised()).append(reportText(" 版待补验。"));
        } else if (run.step() == 5) {
            text.append(previous).append(reportText("当前为第 5 步审稿。"));
        } else if (run.step() == 6) {
            text.append(previous).append(reportText("当前为第 6 步。"));
        }
    }

    private static List<ResearchRun.Event> currentTarget(List<ResearchRun.Event> history) {
        int start = history.size();
        while (start > 0 && history.get(start - 1).action() != ResearchRun.Action.DERIVE) start--;
        return history.subList(start, history.size());
    }

    // Retain the location of earlier issues even after a successful retry clears the live gaps.
    private static void appendEarlierIssues(StringBuilder text, List<ResearchRun.Event> history) {
        var counts = new TreeMap<Integer, Map<String, Integer>>();
        int[] lastGroup = new int[STEPS.length];
        for (var event : history) {
            if (event.step() < 0 || event.step() >= STEPS.length) continue;
            String label = switch (event.action()) {
                case REJECT -> reportText("未受理");
                case INTERRUPT -> reportText("中断");
                case RETRY -> reportText("需重试");
                case BLOCK -> reportText("遇阻");
                case QUARANTINE -> reportText("隔离旧提案");
                default -> null;
            };
            if (label == null) continue;
            counts.computeIfAbsent(event.step(), ignored -> new LinkedHashMap<>()).merge(label, 1, Integer::sum);
            lastGroup[event.step()] = event.group();
        }
        if (counts.isEmpty()) return;
        text.append(reportText("\n\n本目标更早的异常记录  ·  不含最近 ")).append(EVENTS).append(reportText(" 条"));
        counts.forEach((step, issues) -> text.append(reportText("\n· 第 ")).append(step).append(reportText(" 步  ")).append(reportText(STEPS[step]))
                .append("  ·  ").append(issues.entrySet().stream()
                        .map(entry -> entry.getKey() + " " + entry.getValue() + reportText(" 次")).collect(Collectors.joining(reportText("、"))))
                .append(ReportText.format("timeline.lastGroup", "  ·  最后出现在第 " + lastGroup[step] + " 组",
                                "group", lastGroup[step])));
    }

    private static String status(ResearchRun run) {
        if (run.awaitingReferenceChoice()) {
            return reportText("引用尚未核实。请回研究对话选择再试一次、保留未核项跳到第 7 步，或写下其他做法。离开后仍会等待。");
        }
        return switch (run.phase()) {
            case READY -> run.hold() != ResearchRun.Hold.NONE ? reportText("本步尚未结束。")
                    : run.step() == 0 ? reportText("就绪，等待派发。") : reportText("本步已就绪。若研究尚未启动，可在「研究记录」点「继续研究」。");
            case PENDING -> run.step() == 0 ? reportText("已预留请求，尚无回执。")
                    : reportText("原请求已预留，尚无回执。若显示「原请求待核对」，请先确认其他窗口和后台都已停止处理本篇，"
                    + "再到「研究记录 → 核对请求」核实，不自动重发。");
            case UNKNOWN -> reportText("原请求待核对。尚未确认请求是否受理。确认后台处理已停止后，到「研究记录 → 核对请求」核实，不自动重发。");
            case BLOCKED -> reportText("遇到阻碍。请在「研究记录」核对本轮情况，再决定是否继续。")
                    + (StudioResearch.exhausted(run) ? reportText("本组已用完，继续前还须决定") + StudioReview.limitOptions(run) + reportText("。") : "")
                    + run.skipBlock();
            case PAUSED -> run.needsNewPass() ? reportText("原回执须重新核验，恢复后留在本步。") + run.skipBlock()
                    : reportText("本步结果已通过，恢复后才推进。");
            case STOPPED -> reportText("本步已停止。");
            case LIMIT -> reportText("本组已达上限，本步未通过。") + run.skipBlock()
                    + (run.hold() == ResearchRun.Hold.NONE ? reportText("请选择") : reportText("恢复后可选择"))
                    + (run.skipBlock().isEmpty() ? reportText("继续一组、停止或跳过本步") : StudioReview.limitOptions(run))
                    + reportText("。请到「研究记录 → 调整轮次」决定。") + StudioResearch.extensionHint(run);
            case COLLISION -> reportText("遇到撞题。到「研究记录 → 处理撞题」决定寻找衍生问题，或保留文件并结束本篇。");
            case SHELVED -> reportText("流程已结束，论文已上架。结论和引用仍以核验记录为准。");
            case POOL -> reportText("本批已结束，仅保留核实的题卡。");
            case FAILED -> reportText("本篇研究已终止，未上架。");
        };
    }

    // Registration is not a new verification of the file currently on disk. Compare only recorded revisions.
    private static void appendShelfChecks(StringBuilder text, ResearchRun run) {
        String latest = null;
        StepReport proof = null, references = null;
        boolean uncertain = false;
        boolean priorAudit = false;
        for (var event : run.history().reversed()) {
            if (event.action() == ResearchRun.Action.DERIVE) break;
            if (event.action() == ResearchRun.Action.REAUDIT) priorAudit = true;
            if (priorAudit && event.step() >= 6) continue;
            if (latest == null && (event.action() == ResearchRun.Action.QUARANTINE
                    || event.action() == ResearchRun.Action.INTERRUPT
                    || event.action() == ResearchRun.Action.INSTRUCT && !event.conversation())) uncertain = true;
            if (event.report() == null || event.action() == ResearchRun.Action.QUARANTINE) continue;
            if (latest == null && event.step() == 7) latest = event.report().revision();
            if (event.action() == ResearchRun.Action.PASS) {
                if (event.step() == 4 && proof == null) proof = event.report();
                if (event.step() == 6 && references == null) references = event.report();
            }
        }
        text.append(reportText("\n\n上架时的核验记录  ·  仅对照历程，未重读磁盘稿件"));
        for (int step : new int[]{4, 6}) {
            StepReport recorded = step == 4 ? proof : references;
            text.append("\n· ").append(reportText(STEPS[step])).append("  ·  ");
            if (run.skipped().contains(step)) {
                text.append(reportText("人工跳过，未核验"));
            } else if (step == 6 && run.auditNeedsRecheck()) {
                text.append(reportText("上架前未能确认引用核验仍适用，待重核"));
            } else if (recorded == null || !recorded.gaps(step).isEmpty()) {
                text.append(reportText("缺少完整验收记录，待核对"));
            } else if (latest == null || uncertain) {
                text.append(reportText("上架版本未能确认，请核对补验记录"));
            } else if (!recorded.revision().equals(latest)) {
                text.append(reportText("与最近回执的稿件版本不同，请核对补验记录"));
            } else {
                text.append(step == 4 ? reportText("同版已记录 Lean 与本机 Comparator 双检") : reportText("同版已记录初核与独立盲核"));
            }
        }
        text.append(reportText("\n官方核验未执行。"));
    }

    // A skip's unresolved items are cleared from the live checkpoint when the next step starts.
    // Keep a short, local-only summary even after that decision leaves the recent-event window.
    private static void appendSkipped(StringBuilder text, List<ResearchRun.Event> history) {
        for (int i = 0; i < history.size(); i++) {
            var event = history.get(i);
            if (event.action() != ResearchRun.Action.SKIP || event.step() < 0 || event.step() >= STEPS.length) continue;
            var gaps = summary(event.gaps(), history.subList(0, i));
            text.append(reportText("\n· 第 ")).append(event.step()).append(reportText(" 步  ")).append(reportText(STEPS[event.step()]))
                    .append(reportText("  ·  第 ")).append(event.group())
                    .append(event.referenceChoiceRevision() == null ? reportText(" 组已达上限，仍有 ") : reportText(" 组由你选择跳过，仍有 "))
                    .append(gaps.count()).append(reportText(" 项待核"));
            appendGaps(text, gaps);
        }
    }

    private static String dispatchLabel(List<ResearchRun.Event> history, int index) {
        for (int i = index - 1; i >= 0; i--) {
            if (history.get(i).step() != history.get(index).step()) return reportText("预留请求");
            switch (history.get(i).action()) {
                case INSTRUCT, PAUSE, STOP, RESUME -> { }
                case RECOVER -> { return ResearchRun.retriedReferences(history.get(i))
                        ? reportText("再次核对引用，预留请求") : reportText("解除阻碍后重新派发，预留请求"); }
                case EXTEND -> { return reportText("新一组首次派发，预留请求"); }
                case RETRY, QUARANTINE -> { return reportText("仍有待核项，重新派发并预留请求"); }
                default -> { return reportText("预留请求"); }
            }
        }
        return reportText("预留请求");
    }

    static String describe(List<ResearchRun.Event> history, int index, int instruction) {
        var event = history.get(index);
        if (ResearchRun.retriedReferences(event)) return reportText("已选择再次核对引用，保留未核项");
        if (event.action() == ResearchRun.Action.SKIP && event.referenceChoiceRevision() != null)
            return reportText("已选择跳到第 7 步。未核项已保留，引用仍未核实。");
        return switch (event.action()) {
            case DISPATCH -> dispatchLabel(history, index);
            case UNKNOWN -> reportText("受理情况待核对");
            case REJECT -> reportText("未受理，已释放预留") + StudioReview.transportReason(history, index);
            case INTERRUPT -> reportText("受理后中断，未取得结果") + StudioReview.transportReason(history, index);
            case INSTRUCT -> reportText("记录第 ") + instruction + reportText(" 条本地指令");
            case QUARANTINE -> reportText("版本或指令已变，隔离旧提案");
            case RETRY -> {
                String review = StudioReview.supplementaryRecord(history, index);
                if (!review.isEmpty()) yield review;
                String failure = StudioReview.retryNotice(event);
                if (!failure.isEmpty()) yield failure;
                yield event.report() != null && event.report().localRetryOnly()
                        ? reportText("本机检查未通过，本轮结果未采纳")
                        : retryLabel(event) + scoreNote(event) + reportText("，仍有 ") + summary(event).count() + reportText(" 项待核");
            }
            case BLOCK -> ResearchRun.referenceChoice(event) ? reportText("引用尚未核实，已请你选择下一步") : reportText("收到答复，本轮遇到阻碍");
            case PASS -> reportText("本步验收通过") + scoreNote(event);
            case PAUSE -> reportText("暂停研究");
            case STOP -> reportText("停止研究");
            case RESUME -> event.attempt() == null ? reportText("恢复研究") : reportText("恢复研究，保留原请求，未重发");
            case RECOVER -> reportText("已解除阻碍，保留本组计数");
            case REPROVE -> reportText(StudioReview.LOCAL_REPROOF);
            case EXTEND -> ReportText.format("timeline.extension",
                    "本组已达上限，人工同意续至第 " + (event.group() + 1) + " 组", "group", event.group() + 1);
            case SKIP -> reportText("本组已达上限，人工跳过，保留 ")
                    + summary(event.gaps(), history.subList(0, index)).count() + reportText(" 项缺口");
            case COLLISION -> reportText("撞题，等候决定");
            case RECHECK -> reportText("上架前未能确认引用核验仍适用，需重核引用");
            case REAUDIT -> reportText("人工返回第 6 步，从初核重新核验引用，旧审计保留");
            case DERIVE -> reportText("撞题后改找衍生问题，重新开题，原目标的跳过记录不沿用");
            case ABANDON -> reportText("撞题后结束本篇，保留稿件和证据，未上架");
        };
    }

    private static String scoreNote(ResearchRun.Event event) {
        return event.step() == 5 && event.report() != null && event.attempt() != null
                && event.attempt().revision().equals(event.report().revision())
                && StudioReviewScores.match(event.report()) == StudioReviewScores.Match.ADJUDICATED
                ? reportText("，") + reportText(StudioReview.ADJUDICATED) : "";
    }

    private static String retryLabel(ResearchRun.Event event) {
        if (event.report() == null) return reportText("收到结果");
        return switch (event.report().meaning()) {
            case COMPLETE -> reportText("回复称已完成，验收条件不足");
            case INCOMPLETE -> reportText("回复明确未完成");
            case UNCLEAR -> reportText("回复没有明确结论");
            case COLLISION -> reportText("撞题依据待核对");
            case BLOCKED -> reportText("回复提到阻碍");
        };
    }

    private record GapSummary(int count, List<String> checks, String proof) {
        GapSummary(int count, List<String> checks) { this(count, checks, ""); }
    }

    private static GapSummary summary(ResearchRun.Event event) {
        var report = event.report();
        if (report == null) return new GapSummary(event.gaps().size(), List.of());
        String proof = StudioReview.proofRetry(event);
        if (!proof.isEmpty()) return new GapSummary(1, List.of(), proof);
        var checks = StudioReview.localChecks(event);
        if (!ResearchPilot.localFailure(event).isEmpty()) {
            // The local check stopped before the reply could be judged. Keep the recorded count.
            checks = checks.stream().filter(gap -> !MISSING_CONCLUSION.equals(gap)).toList();
        }
        // The optimization stage and the final receipt check can flag the same missing evidence.
        // Only merge a proven local pair. Model text and unattributed legacy entries still count.
        boolean repeated = event.step() == 3 && report.localGaps().contains(OPTIMIZATION_GAP)
                && checks.contains(OPTIMIZATION_GAP);
        return new GapSummary(event.gaps().size() - (repeated ? 1 : 0), checks);
    }

    // Only label the verifier's own suffix, including after a skip.
    private static GapSummary summary(List<String> gaps, List<ResearchRun.Event> history) {
        for (var event : history.reversed()) {
            if (!event.gaps().equals(gaps)) break;
            switch (event.action()) {
                case RETRY, BLOCK -> { return summary(event); }
                case PAUSE, STOP, RESUME, EXTEND, RECOVER, DISPATCH, UNKNOWN, INSTRUCT -> { }
                default -> { return new GapSummary(gaps.size(), List.of()); }
            }
        }
        return new GapSummary(gaps.size(), List.of());
    }

    private static void appendGaps(StringBuilder text, GapSummary gaps) {
        if (!gaps.proof().isEmpty()) {
            text.append("\n    · ").append(gaps.proof()).append(reportText(StudioReview.PROOF_PENDING));
            return;
        }
        int shown = 0;
        for (String gap : gaps.checks()) {
            String label = GAP_LABELS.get(gap);
            if (label != null) {
                int split = label.indexOf(" · ");
                text.append("\n    · ");
                if (split < 0) text.append(reportText(label));
                else text.append(reportText(label.substring(0, split))).append(" · ")
                        .append(reportText(label.substring(split + 3)));
                if (++shown == GAPS) break;
            }
        }
        if (shown < gaps.count()) {
            int remaining = gaps.count() - shown;
            text.append(ReportText.format("timeline.remaining", "\n    另有 " + remaining + " 项，详情未在此展开。",
                    "count", remaining));
        }
    }

    // Unknown gaps may be free text from a rejected request, a private document or a player.
    private static Map<String, String> gapLabels() {
        var labels = new HashMap<String, String>();
        for (var check : StepReport.Check.values()) {
            for (String prefix : List.of("缺少核验", "回执版本不符", "回执重复")) {
                String label = prefix + " · " + check.description();
                labels.put(label, label);
            }
        }
        labels.put(MISSING_CONCLUSION, MISSING_CONCLUSION);
        labels.put("回复仍含条件或未完成事项，请核对全文", "回复仍含条件或未完成事项");
        labels.put("请核对盲核会话和表格的独立性", "需核对盲核会话和表格的独立性");
        labels.put("须在两次独立轮次分别提交审稿记录", "需两轮独立审稿记录");
        labels.put(OPTIMIZATION_GAP, "需核对录用目标或主线收束依据");
        return Map.copyOf(labels);
    }
}
