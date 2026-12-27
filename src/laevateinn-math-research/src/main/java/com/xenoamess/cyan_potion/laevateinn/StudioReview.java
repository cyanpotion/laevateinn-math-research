package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport.Check;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** A local decision form. The caller owns checkpoint persistence and any later dispatch. */
final class StudioReview {
    private static final String FIELD = "选择=";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern LOCATOR = Pattern.compile(
            "(?:(?:定理|引理|命题|公式|推论|Theorem|Lemma|Proposition|Equation|Corollary|Thm\\.) ?"
                    + "(?:[A-Z]\\.)?[0-9]{1,6}(?:\\.[0-9]{1,6}){0,4})"
                    + "(?:[,，] ?(?:p\\. ?[0-9]{1,6}|第 ?[0-9]{1,6} ?页))?");
    private static final Choice STOP = new Choice("停下", "保留当前进度，停止新请求，之后可恢复。", ResearchRun::stop);
    private static final Choice PAUSE = new Choice("暂停", "暂停新请求，保留当前记录。", ResearchRun::pause);

    private record Choice(String key, String detail, UnaryOperator<ResearchRun> action) {}

    private StudioReview() {}

    static String template(ResearchRun run) {
        var choices = choices(run);
        var text = new StringBuilder();
        if (!choices.isEmpty()) {
            text.append(FIELD).append("\n# 只在首行填一项，保留其余说明。这里不会发送请求。\n");
        }
        text.append("# 第 ").append(run.step()).append(" 步 · 第 ").append(run.group())
                .append(" 组 · 已用 ").append(run.used()).append('/').append(run.limit())
                .append(" 次 · 累计 ").append(run.total()).append(" 次\n");
        if (run.status() == ResearchRun.Status.LIMIT) {
            text.append("# 本组次数已用完。取消后仍可回到这里决定。\n");
        } else if (run.status() == ResearchRun.Status.BLOCKED) {
            text.append("# 先核实阻碍已消除，再填「已解除」。");
            if (run.used() == run.limit()) {
                text.append("本组次数已用完，解除后还须再次点「处理研究」。\n");
            } else {
                text.append("解除后本组还剩 ").append(run.limit() - run.used()).append(" 次。\n");
            }
        }
        for (var choice : choices) {
            text.append("# 「").append(choice.key).append("」 ").append(choice.detail).append('\n');
        }
        if (run.step() > 0 && (run.status() == ResearchRun.Status.LIMIT || run.status() == ResearchRun.Status.BLOCKED
                || run.status() == ResearchRun.Status.COLLISION)) {
            text.append("# 如需继续，待本篇就绪后回到「研究记录」，点「自动研究」重新授权。\n");
        }
        if (choices.isEmpty()) text.append("# 本次研究已结束，没有可执行的操作。\n");
        var skippedSteps = run.skipped();
        String skipped = skippedSteps.stream().sorted().map(String::valueOf).collect(Collectors.joining("、"));
        text.append("# 本目标已跳过").append(skipped.isEmpty() ? "  无" : "第 " + skipped + " 步，保留未核验标记。")
                .append('\n');
        if (run.pending() != null) {
            text.append("# 第 ").append(run.pending().number()).append(" 次请求待核对，保留本次名额，不会重发。\n");
        }
        if (skippedSteps.contains(run.step())) {
            text.append("# 本步已跳过，未验证。以下仅保留当时的核对记录。\n");
        } else if (!run.gaps().isEmpty() && run.phase() != ResearchRun.Status.COLLISION) {
            text.append("# 本步未验证，还有 ").append(run.gaps().size()).append(" 项待核对。\n");
        }
        appendRounds(run, text);
        summarizeLastRound(run, text);
        int shown = 0;
        for (var event : run.history().reversed()) {
            String decision = switch (event.action()) {
                case EXTEND -> "续组";
                case SKIP -> "跳过";
                case STOP -> "停下";
                case PAUSE -> "暂停";
                case RESUME -> "恢复";
                case RECOVER -> "解除阻碍";
                case DERIVE -> "A · 寻找衍生问题";
                case ABANDON -> "C · 结束研究";
                default -> null;
            };
            if (decision != null) {
                if (++shown > 8) {
                    text.append("# 更早决定见研究历程。\n");
                    break;
                }
                text.append("# 先前决定 · 第 ").append(event.step()).append(" 步第 ")
                        .append(event.group()).append(" 组 · ").append(decision).append('\n');
            }
            if (event.action() == ResearchRun.Action.DERIVE) break;
        }
        return text.append("# 记录 ").append(run.history().size()).append(" · 绑定 ").append(binding(run)).append('\n')
                .toString();
    }

    // One line per settled attempt in this group. A rejected reservation can reuse its
    // number, while an interrupted or quarantined response consumes it. Never show IDs.
    private static void appendRounds(ResearchRun run, StringBuilder text) {
        boolean first = true;
        var history = run.history();
        for (int i = history.size() - 1; i >= 0; i--) {
            var event = history.get(i);
            if (event.step() != run.step() || event.group() != run.group()
                    || event.action() == ResearchRun.Action.DERIVE) break;
            if (event.attempt() == null) continue;
            String result = switch (event.action()) {
                case REJECT -> "未受理，不计次" + transportReason(history, i);
                case INTERRUPT -> "受理后中断，已计次" + transportReason(history, i);
                case QUARANTINE -> "版本或指令变化，旧提案已隔离，已计次";
                case PASS -> "本轮验收通过";
                case COLLISION -> covered(event) ? "前作覆盖核心问题" : "缺少可核验的衍生目标";
                case RETRY, BLOCK -> roundResult(event);
                default -> null;
            };
            if (result == null) continue;
            if (first) {
                text.append("# 本组逐轮结果 · 从新到旧，仅说明各轮当时的判定\n");
                first = false;
            }
            text.append("# 第 ").append(event.attempt().number()).append(" 次 · ").append(result).append('\n');
        }
    }

    // reject() and interrupted() carry earlier gaps forward. Only a newly appended,
    // recognized reason may be attributed to this particular transport attempt.
    private static String transportReason(List<ResearchRun.Event> history, int index) {
        if (index == 0) return "";
        var before = history.get(index - 1).gaps();
        var after = history.get(index).gaps();
        if (after.size() != before.size() + 1 || !after.subList(0, before.size()).equals(before)) return "";
        return switch (after.getLast()) {
            case "授权问题" -> " · 请核对授权问题";
            case "本轮未受理，请核对账号、模型、订阅和可用额度。" -> " · 请核对模型、方案授权及可用额度";
            case "本轮已受理但缺完整结果或检索凭据，请检查账号和检索能力。" ->
                    " · 缺完整答复或检索凭据，请核对授权和检索能力";
            case "缺少能交给复核人的匿名稿件。" -> " · 请备好同版匿名稿件再独立复核";
            case "本轮授权资料或规范已变化，请重新核对", "无法重新核对本轮授权或规范" ->
                    " · 请重新核对本轮授权资料和规范";
            case "本地准备未完成，请核对本步要求及稿件。" -> " · 请核对本步要求和本机稿件";
            case "人工已核实请求未受理" -> " · 已人工核实";
            case "人工已核实请求已受理但结果无法恢复" -> " · 已人工核实结果无法恢复";
            default -> "";
        };
    }

    private static String roundResult(ResearchRun.Event event) {
        var report = event.report();
        if (report == null) return "缺少本轮报告，请核对研究记录";
        String verdict = switch (report.meaning()) {
            case COMPLETE -> "答复称已完成，验收条件不足";
            case INCOMPLETE -> "答复明确未完成";
            case UNCLEAR -> "本轮答复或本机证据未能完整核对。".equals(report.reply())
                    ? "答复格式或本机证据未能核对，请检查本步资料" : "答复缺少明确结论";
            case BLOCKED -> "本轮遇到阻碍";
            case COLLISION -> "疑似撞题，缺少可确认覆盖的原句或唯一同版回执";
        };
        var result = new StringBuilder(verdict);
        if (!report.unresolved().isEmpty()) result.append(" · 待处理 ").append(report.unresolved().size()).append(" 项");
        // The model can supply arbitrary gaps. Only inspect the suffix added by the local verifier.
        var checks = localChecks(event);
        var missing = EnumSet.noneOf(Check.class);
        for (Check check : StepReport.required(event.step())) {
            if (checks.contains("缺少核验 · " + check.description())) missing.add(check);
        }
        if (!missing.isEmpty()) {
            result.append(" · 缺 ").append(missing.stream().limit(2).map(Check::description)
                    .collect(Collectors.joining("、")));
            if (missing.size() > 2) result.append("等 ").append(missing.size()).append(" 项");
        }
        if (checks.stream().anyMatch(g -> g.startsWith("回执版本不符 · ") || g.startsWith("回执重复 · "))) {
            result.append(" · 回执版本不符或重复");
        }
        return result.toString();
    }

    private static List<String> localChecks(ResearchRun.Event event) {
        var issues = event.report().unresolved();
        var gaps = event.gaps();
        if (gaps.size() < issues.size() || !gaps.subList(0, issues.size()).equals(issues)) return List.of();
        return gaps.subList(issues.size(), gaps.size());
    }

    private static boolean covered(ResearchRun.Event event) {
        var report = event.report();
        return event.action() == ResearchRun.Action.COLLISION && report != null
                && report.meaning() == StepReport.Meaning.COLLISION && event.gaps().equals(List.of(report.quote()));
    }

    // Only local journal actions and typed receipts can describe the last round.
    // Do not render instructions hidden in a model reply, receipt source, gap or task ID.
    private static void summarizeLastRound(ResearchRun run, StringBuilder text) {
        for (var event : run.history().reversed()) {
            if (event.step() != run.step() || event.action() == ResearchRun.Action.DERIVE) return;
            if (event.action() == ResearchRun.Action.INSTRUCT) {
                text.append("# 指令已更新，旧证据待复查。\n");
                return;
            }
            if (event.action() == ResearchRun.Action.QUARANTINE || event.action() == ResearchRun.Action.INTERRUPT
                    || event.action() == ResearchRun.Action.REJECT) return;
            if (event.report() == null) continue;
            if (run.pending() != null && (!run.pending().revision().equals(event.report().revision())
                    || event.attempt() == null
                    || !run.pending().rulesVersion().equals(event.attempt().rulesVersion()))) {
                text.append("# 稿件或规范已变化，上轮证据需重新核对。\n");
                return;
            }
            text.append("# 上次回执 · 第 ").append(event.group()).append(" 组");
            if (event.attempt() != null) text.append("第 ").append(event.attempt().number()).append(" 次");
            text.append("，仅核对该轮稿件。\n");
            var report = event.report();
            boolean covered = covered(event);
            if (covered) {
                text.append("# 已有前作覆盖核心问题。请对照原文的假设、结论和覆盖范围后决定。\n");
            } else {
                summarizeGaps(event, text);
            }
            var matches = new EnumMap<Check, StepReport.Receipt>(Check.class);
            var ambiguous = EnumSet.noneOf(Check.class);
            var outdated = EnumSet.noneOf(Check.class);
            int stale = 0, repeated = 0;
            for (var receipt : report.receipts()) {
                if (!report.revision().equals(receipt.revision())) {
                    outdated.add(receipt.check());
                    stale++;
                } else if (matches.putIfAbsent(receipt.check(), receipt) != null) {
                    ambiguous.add(receipt.check());
                    repeated++;
                }
            }
            if (stale + repeated > 0) {
                text.append("# 版本不符 ").append(stale).append(" 项，重复回执 ").append(repeated).append(" 项，需复核。\n");
            }
            for (var receipt : matches.values()) {
                if (covered && receipt.check() != Check.OVERLAP) continue;
                text.append("# 同版记录 · ").append(receipt.check().description());
                String location = receipt.location();
                if (ambiguous.contains(receipt.check())) {
                    text.append(" · 回执重复，请核对位置");
                } else if (outdated.contains(receipt.check())) {
                    text.append(" · 另有旧版回执，请核对版本");
                } else if (LOCATOR.matcher(location).matches()
                        || receipt.check() == Check.INDEX && location.equals("paper_lessons_learned/README.md")
                        || receipt.check() == Check.CHECKLIST && location.equals("paper_lessons_learned/paper_checklist.md")) {
                    text.append(" · ").append(location);
                } else if (location.matches("sha256:[0-9a-f]{64}")) {
                    text.append(" · 摘要前 12 位 ").append(location, 7, 19);
                }
                text.append('\n');
            }
            // A confirmed collision suspends the usual step checks until the player decides.
            if (covered) return;
            var missing = StepReport.required(run.step()).stream().sorted().filter(check -> !matches.containsKey(check))
                    .map(Check::description).collect(Collectors.joining("、"));
            if (!missing.isEmpty()) text.append("# 缺少证据 · ").append(missing).append('\n');
            if (run.step() == 3 && !matches.containsKey(Check.TARGET) && !matches.containsKey(Check.EXHAUSTED)) {
                text.append("# 缺少证据 · 录用目标已达或主线已讲透。\n");
            }
            return;
        }
    }

    private static void summarizeGaps(ResearchRun.Event event, StringBuilder text) {
        var report = event.report();
        if (report.meaning() == StepReport.Meaning.BLOCKED) text.append("# 主任务遇到阻碍，本轮已计次。\n");
        if (!report.unresolved().isEmpty()) {
            text.append("# 回复另列 ").append(report.unresolved().size()).append(" 项未解决事项，请核对原记录。\n");
        }
        // finish() appends its own checks after the report's free-form unresolved entries.
        // Never let a pasted issue masquerade as one of those local checks.
        for (String check : localChecks(event)) {
            switch (check) {
                case "主任务尚无明确完成结论及原句" -> text.append("# 主任务缺少明确的完成结论或支持原句。\n");
                case "回复仍含条件或未完成事项，请核对全文" -> text.append("# 回复仍含条件或未完成事项，请核对全文。\n");
                case "审稿仍有建设性意见或提高空间，须处理后复审" ->
                        text.append("# 审稿仍有建设性意见或提高空间，须处理后复审。\n");
                case "核验中途停下，请继续全量初核、独立盲核和修复复核" ->
                        text.append("# 核验中途停下，请继续全量初核、独立盲核和修复复核。\n");
                case "回复表明核验沿用旧稿或未重做，请对本版重新完成全量初核和独立盲核" ->
                        text.append("# 核验沿用旧稿或没有重做，请对当前版本重新全量初核并独立盲核。\n");
                case "请核对盲核会话和表格的独立性" ->
                        text.append("# 初核与盲核可能共用会话或表格，需独立复核。\n");
                case "须在两次独立轮次分别提交审稿记录" ->
                        text.append("# 缺少可比的两轮独立审稿记录，请核对规范版本、审稿来源和原分表。\n");
                case "请另存衍生目标并重新查重" ->
                        text.append("# 缺少可独立核验的衍生目标，请另存新问题并重新查重。\n");
            }
        }
    }

    static boolean awaitingReceipt(ResearchRun run) {
        return run != null && run.step() > 0 && run.pending() != null
                && (run.status() == ResearchRun.Status.PENDING || run.status() == ResearchRun.Status.UNKNOWN);
    }

    // Reconciliation never shares choices with the ordinary pause, resume or blocker dialogs.
    static String receiptTemplate(ResearchRun run) {
        if (!awaitingReceipt(run)) throw new IllegalStateException("没有待核对的请求。");
        return FIELD + "\n# 先确认其他窗口和后台都已停止处理这篇论文。若仍在运行或无法确认，请取消。\n"
                + "# 第 " + run.step() + " 步 · 第 " + run.group() + " 组 · 预留第 " + run.pending().number()
                + " 次 · 已用 " + run.used() + "/" + run.limit() + " 次\n"
                + "# 核对原请求的受理记录。断线、超时或没收到回复都不能证明未受理。\n"
                + "# 只在首行填一项，保留其余说明。本次只更新本机记录，不发送请求。\n"
                + "# 「保持未知」 无法判断是否受理或结果仍可找回。保留原编号和名额，不计次。\n"
                + "# 「确认未受理」 已核实请求未送出或在受理前被拒绝。释放预留，不计次。\n"
                + "# 「确认结果丢失」 已核实请求已受理，且结果无法恢复。计 1 次。\n"
                + (run.pending().number() == run.limit()
                        ? "# 这是本组最后一个名额。若确认结果丢失，解除阻碍后还须决定续组、停下或跳过。\n"
                        : "")
                + "# 后两项都会进入等待处理状态。核实阻碍消除后，另点「处理研究」。\n"
                + "# 记录 " + run.history().size() + " · 绑定 " + binding(run) + "\n";
    }

    static ResearchRun reconcile(ResearchRun run, String form) {
        String selection = selection(form, receiptTemplate(run));
        String id = run.pending().id();
        return switch (selection) {
            case "保持未知" -> run.uncertain(id);
            case "确认未受理" -> run.reject(id, "人工已核实请求未受理");
            case "确认结果丢失" -> run.interrupted(id, "人工已核实请求已受理但结果无法恢复");
            default -> throw new IllegalArgumentException("请只选择一种受理情况。");
        };
    }

    static ResearchRun apply(ResearchRun run, String form) {
        var choices = choices(run);
        if (choices.isEmpty()) throw new IllegalStateException("本次研究已经结束。");
        String selection = selection(form, template(run));
        for (var choice : choices) {
            if (choice.key.equals(selection)) return choice.action.apply(run);
        }
        throw new IllegalArgumentException("请在首行等号后填写一个列出的选项。");
    }

    private static String selection(String form, String template) {
        String text = form == null ? "" : form.replace("\r\n", "\n");
        int end = text.indexOf('\n');
        // Never interpret the model's reply, a gap, or a second pasted command as authorization.
        if (!text.startsWith(FIELD) || end < 0
                || !text.substring(end).equals(template.substring(FIELD.length()))) {
            throw new IllegalArgumentException("研究进度或表单说明已变化，请重新打开并只填写首行。");
        }
        return text.substring(FIELD.length(), end).strip();
    }

    private static List<Choice> choices(ResearchRun run) {
        return switch (run.status()) {
            case LIMIT -> List.of(
                    new Choice("续组", "留在本步，保留待核项。第 " + (run.group() + 1) + " 组可用 "
                            + run.limit() + " 次。", ResearchRun::extend),
                    new Choice("停下", "保留进度。恢复后仍须处理本组上限。", ResearchRun::stop),
                    new Choice("跳过", switch (run.step()) {
                        case 0 -> "保留已核实的卡，带着缺额进入思维池。";
                        case 7 -> "保留未核实项，直接上架。";
                        default -> "保留未核实项，进入第 " + (run.step() + 1) + " 步。";
                    }, ResearchRun::skip));
            case BLOCKED -> List.of(new Choice("已解除", "只清除阻碍，已用次数不变。",
                    ResearchRun::recover), STOP);
            case COLLISION -> List.of(
                    new Choice("A", "撞题后保留原稿，从第 1 步另找衍生问题，重新查重。", ResearchRun::derive),
                    new Choice("C", "结束本次研究并记为失败，保留原稿和证据，不上架。", ResearchRun::abandon));
            case PAUSED -> List.of(resume(run), STOP);
            case STOPPED -> List.of(resume(run));
            case READY, PENDING, UNKNOWN -> List.of(PAUSE, STOP);
            case SHELVED, POOL, FAILED -> List.of();
        };
    }

    private static Choice resume(ResearchRun run) {
        String effect = switch (run.phase()) {
            case LIMIT -> "恢复后仍需处理本组上限。";
            case BLOCKED -> "恢复后仍需核对阻碍。";
            case COLLISION -> "恢复后仍需处理撞题。";
            case PENDING, UNKNOWN -> "恢复后继续等待原请求的核对结果。";
            case PAUSED -> "暂停期间本步已通过，恢复后将按流程推进。";
            default -> "从当前进度恢复，保留已用次数。";
        };
        return new Choice("恢复", effect, ResearchRun::resume);
    }

    // Two redacted summaries can look identical even when the author must decide again.
    private static String binding(ResearchRun run) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(run)));
        } catch (NoSuchAlgorithmException | JsonProcessingException failed) {
            throw new IllegalStateException("未能读取研究记录，请重新核对。");
        }
    }
}
