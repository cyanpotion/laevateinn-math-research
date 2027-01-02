package com.xenoamess.cyan_potion.laevateinn;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.auditdesk.StudioReviewScores;
import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalDraft;
import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.LessonsStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.OpeningStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ProofStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceStage;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable.Issue;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ReviewStage;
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
    private static final String RETRY = "重试本轮";
    private static final Pattern CUSTOM_ROUNDS = Pattern.compile("续组\\h+([0-9０-９]+)");
    private static final String BUDGET = ResearchPilot.budgetGap(List.of());
    private static final String REFUSAL = "本轮未受理，请核对账号、模型、订阅和可用额度。";
    static final String HELD_REPLY = "本轮曾暂停或停止，回复仅供核对，未采纳提案。";
    static final String REQUEST_ID_HINT = "原请求编号仅供核对，不能凭编号续接回复。";
    static final String LOCAL_REPROOF = "本机发现稿件版本已变，返回第 4 步补验。返回时未发请求，不计轮次";
    private static final String CHECK_CONNECTION = "请核对网络连接和服务状态。" + REQUEST_ID_HINT;
    private static final String CHECK_ACCOUNT = "到「研究设置 → 账号管理」核对原账号。登录失效时请重新登录。"
            + "若显示用量暂停，请先查「管理用量」，确认可用后选原账号点「核对后恢复」。";
    private static final String ACCOUNT_BINDING = "恢复账号不会重发未决请求。新任务首选不会接手本篇。";
    private static final String CHECK_FILES = "请在研究对话中核对本轮记录，点「版本与工具 → 打开论文目录」查看最新稿件。";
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
        String unit = run.unlimited() || budgetPause(run) ? " 轮" : " 次";
        text.append("# 第 ").append(run.step()).append(" 步 · 第 ").append(run.group())
                .append(" 组 · 已用 ").append(StudioResearch.roundUsage(run, "/", unit))
                .append(" · 累计 ").append(run.total()).append(unit).append('\n');
        if (run.status() == ResearchRun.Status.LIMIT) {
            text.append("# 本组次数已用完。取消后仍可回到这里决定。\n");
            if (run.step() > 0) text.append("# 只改下一组可填「续组 3」给 3 轮，轮数须为正整数。"
                    + "每轮可能用多次请求，不改变研究预算。\n");
        } else if (run.status() == ResearchRun.Status.BLOCKED) {
            text.append("# ");
            if (run.unlimited()) {
                text.append("本组轮数不限，重试时仍按研究预算执行。\n");
            } else if (run.used() == run.groupLimit()) {
                text.append("本组次数已用完。准备重试后请点「调整轮次」选择是否续组。\n");
            } else {
                text.append("本组还剩 ").append(run.groupLimit() - run.used()).append(unit).append("。\n");
            }
        }
        if ((run.phase() == ResearchRun.Status.LIMIT || run.phase() == ResearchRun.Status.BLOCKED)
                && !run.skipBlock().isEmpty()) {
            text.append("# ").append(run.skipBlock()).append('\n');
        }
        for (String hint : guidance(run)) text.append("# ").append(hint).append('\n');
        for (var choice : choices) {
            text.append("# 「").append(choice.key).append("」 ").append(choice.detail).append('\n');
        }
        if (run.step() > 0 && (run.status() == ResearchRun.Status.LIMIT || run.status() == ResearchRun.Status.BLOCKED
                || run.status() == ResearchRun.Status.COLLISION)) {
            text.append("# 本篇就绪后，点「继续研究」从当前步骤接着写。\n");
        }
        if (choices.isEmpty()) text.append("# 本次研究已结束，没有可执行的操作。\n");
        var skippedSteps = run.skipped();
        String skipped = skippedSteps.stream().sorted().map(String::valueOf).collect(Collectors.joining("、"));
        text.append("# 本目标已跳过").append(skipped.isEmpty() ? "  无" : "第 " + skipped + " 步，保留未核验标记。")
                .append('\n');
        if (run.pending() != null) {
            text.append("# 原请求待核对，保留本组第 ").append(run.pending().number()).append(" 个名额，不会重发。\n");
            if (mayHaveTwoRequests(run)) text.append(requestOrder(run));
            if (run.step() > 0) text.append("# ").append(REQUEST_ID_HINT).append('\n');
        }
        var latest = recentReview(run);
        String supplement = supplementaryReview(run, latest);
        if (skippedSteps.contains(run.step())) {
            text.append("# 本步已跳过，未验证。以下仅保留当时的核对记录。\n");
        } else if (!supplement.isEmpty()) {
            text.append("# ").append(supplement).append("。\n");
        } else if (!run.gaps().isEmpty() && run.phase() != ResearchRun.Status.COLLISION) {
            String review = reviewNotice(latest);
            String transport = transportNotice(run);
            if (!transport.isEmpty()) text.append("# 本步未验证。").append(transport).append("。\n");
            else if (!proofRetry(latest).isEmpty()) text.append("# ").append(PROOF_PENDING).append('\n');
            else if (!review.isEmpty()) text.append("# ").append(review).append("。待核记录可能重叠，不能据此计算论文错误数。\n");
            else text.append("# 本步未验证，还有 ").append(run.gaps().size()).append(" 项待核对。\n");
        }
        appendRounds(run, text, latest, supplement);
        summarizeLastRound(run, text, !supplement.isEmpty());
        int shown = 0;
        for (var event : run.history().reversed()) {
            String decision = switch (event.action()) {
                case EXTEND -> event.nextLimit() == null ? "续组" : "续组 " + event.nextLimit() + " 轮";
                case SKIP -> "跳过";
                case STOP -> "停下";
                case PAUSE -> "暂停";
                case RESUME -> "恢复";
                case RECOVER -> "准备重试";
                case REPROVE -> LOCAL_REPROOF;
                case REAUDIT -> "重核引用";
                case DERIVE -> "A · 寻找衍生问题";
                case ABANDON -> "C · 结束研究";
                default -> null;
            };
            if (decision != null) {
                if (++shown > 8) {
                    text.append("# 更早决定见研究历程。\n");
                    break;
                }
                text.append(event.action() == ResearchRun.Action.REPROVE ? "# 本机记录 · 第 " : "# 先前决定 · 第 ")
                        .append(event.step()).append(" 步第 ")
                        .append(event.group()).append(" 组 · ").append(decision).append('\n');
            }
            if (event.action() == ResearchRun.Action.DERIVE) break;
        }
        return text.append("# 记录 ").append(run.history().size()).append(" · 绑定 ").append(binding(run)).append('\n')
                .toString();
    }

    // One line per settled attempt in this group. A rejected reservation can reuse its
    // number, while an interrupted or quarantined response consumes it. Never show IDs.
    private static void appendRounds(ResearchRun run, StringBuilder text, ResearchRun.Event latest, String supplement) {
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
                case RETRY, BLOCK -> event == latest && !supplement.isEmpty() ? supplement : roundResult(event);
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

    private static boolean transportSettlement(ResearchRun.Event previous, ResearchRun.Event event) {
        return (event.action() == ResearchRun.Action.REJECT || event.action() == ResearchRun.Action.INTERRUPT)
                && event.report() == null && previous.report() == null
                && event.attempt() != null && event.attempt().equals(previous.attempt())
                && event.step() == event.attempt().step() && event.group() == event.attempt().group()
                && event.step() == previous.step() && event.group() == previous.group();
    }

    // Older saves deduplicated a repeated budget stop. With persisted review call IDs,
    // accepted issues already had distinct record numbers and could not have been deduplicated.
    // Trace every carried gap back to its settlement. A report or a second possible cause is ambiguous.
    private static boolean repeatedBudget(List<ResearchRun.Event> history, int index) {
        var current = history.get(index);
        if (!current.gaps().contains(BUDGET)) return false;
        boolean budget = false;
        for (int i = index - 1; i > 0; i--) {
            var event = history.get(i);
            if (event.step() != current.step() || event.report() != null || event.action() == ResearchRun.Action.DERIVE)
                return false;
            var previous = history.get(i - 1);
            var before = previous.gaps();
            var after = event.gaps();
            if (after.equals(before)) continue;
            if (!transportSettlement(previous, event) || after.size() != before.size() + 1
                    || !after.subList(0, before.size()).equals(before)) return false;
            if (BUDGET.equals(after.getLast())) budget = true;
            else if (current.attempt().calls() == null || acceptedIssue(history, i, after.getLast()) == null) return false;
            if (before.isEmpty()) return budget;
        }
        return false;
    }

    private static String transportGap(List<ResearchRun.Event> history, int index) {
        if (index == 0 || !transportSettlement(history.get(index - 1), history.get(index))) return "";
        var before = history.get(index - 1).gaps();
        var after = history.get(index).gaps();
        if (after.equals(before)) return repeatedBudget(history, index) ? BUDGET : "";
        if (after.size() != before.size() + 1 || !after.subList(0, before.size()).equals(before)) return "";
        String reason = after.getLast();
        if (!reason.startsWith(BUDGET)) return reason;
        return reason.equals(ResearchPilot.budgetGap(before)) ? BUDGET : "";
    }

    // A model can quote a diagnosis in an earlier report. Only the exact next record on
    // the same interrupted request qualifies, and only the fixed label is displayed.
    private static Issue acceptedIssue(List<ResearchRun.Event> history, int index, String reason) {
        if (index == 0 || reason.isEmpty()) return null;
        var event = history.get(index);
        var previous = history.get(index - 1);
        if (event.action() != ResearchRun.Action.INTERRUPT) return null;
        for (var issue : Issue.values()) {
            if (reason.startsWith(issue.acceptedGap()) && reason.equals(issue.acceptedGap(previous.gaps()))) return issue;
        }
        return null;
    }

    static String transportReason(List<ResearchRun.Event> history, int index) {
        String reason = transportGap(history, index);
        if (reason.equals(BUDGET)) return reportText(" · 本机预算暂停");
        var issue = acceptedIssue(history, index, reason);
        if (issue == Issue.UNKNOWN) return reportText(" · 缺完整答复或检索凭据，请核对账号和检索能力");
        if (issue != null) return " · " + reportText(issue.label());
        return switch (reason) {
            case "暂停前尚未发出请求", "停机前尚未发出请求" -> reportText(" · 尚未发出请求");
            case "授权问题" -> reportText(" · 请核对原账号的登录状态和方案");
            case REFUSAL -> reportText(" · 请核对模型、订阅及可用额度");
            // Historical saves may contain either of the two former interpreter diagnostics.
            case ReviewStage.PREPARATION_FAILED,
                    "审稿规范已变或评分工具不可用，请核对第 5 步所选规范、内置量表和 Python 环境。",
                    "审稿规范已变或评分工具不可用，请核对第 5 步公共规范包和 Python 环境。" ->
                    reportText(" · 请核对第 5 步所选规范和内置量表后恢复研究");
            case "缺少能交给复核人的匿名稿件。" -> reportText(" · 请备好同版匿名稿件再独立复核");
            case "本轮规范或核准范围已变化，请重新核对后继续。" -> reportText(" · 规范或核准范围已变化，请核对本步规范和研究范围");
            case "本轮授权资料或规范已变化，请重新核对", "无法重新核对本轮授权或规范" ->
                    reportText(" · 请核对本轮研究资料和规范");
            case "本地准备未完成，请核对本步要求及稿件。" -> reportText(" · 请核对本步要求和本机稿件");
            case "人工已核实请求未受理" -> reportText(" · 已人工核实");
            case "人工已核实请求已受理但结果无法恢复" -> reportText(" · 已人工核实结果无法恢复");
            default -> "";
        };
    }

    // Never match free-form model gaps, transport details, absolute paths or tool output by substring.
    // Older records lack provenance for stage diagnostics. Their typed outcomes are still useful.
    private static final String CHECKLIST = "请在「整理结论」逐条核对全文与本篇 Lean 声明，补齐前提、证据位置和声明名，再将「全文核定」改为是并保存。";
    private static final String CHECKLIST_WITH_SUPPLEMENTS = "请在「整理结论」逐条核对全文与本篇 Lean 声明，逐项处理补项，"
            + "补齐前提、证据位置和声明名，再将「全文核定」改为是并保存。";
    private static final String EXISTING_PROOF = "本篇已有证明文件或核定记录，已保留原件。请先核对本篇 Lean 输入。";
    private static final String PROOF_CONFLICT = "本版结论或证明文件已有其他改动，已保留原件。请在「整理结论」核对差异。";
    private static final Pattern NATIVE_PROGRESS = Pattern.compile(
            "本版(?:清单含|已核定) ([1-9][0-9]{0,9}) 项声明。原生核验尝试 ([0-9]) 条命令，正常退出 ([0-9]) 条。"
                    + "(最后一条(?:超时|未取得退出码|退出码 (-?[1-9][0-9]{0,9}))。)?");
    private static final String CLAIMS = "在最新版「研究记录 → 研究助手 → 数学结论 → 整理结论」";
    private static final String MANUAL_PROOF = "人工接管或文件冲突时，" + CLAIMS + "核对清单。只查看请直接关闭。";
    private static final String MISSING_CHALLENGE = "缺少本篇 lean/Challenge.lean 独立声明。请按目标准备声明和独立的 Solution.lean。";
    private static final String REVISED = "新版须重新形式化核验。请到「研究助手 → 数学结论 → 整理结论」核对新版并完成全文核定，"
            + "再在「处理研究」选择「";
    private static final Pattern MISSING_SOURCE = Pattern.compile("([RC][1-9][0-9]{0,3}) 缺原文");
    private static final Pattern JOURNAL_LABEL = Pattern.compile(
            "第 [1-9][0-9]{0,8} 条的(?:期刊|路线|分区)标签需先在本机核对。");

    private static String acceptedCheck(Issue issue) {
        return switch (issue) {
            case SEARCH_STATUS_MISSING -> reportText("缺少与网页工具对应的完成事件。请核对本轮请求记录。");
            case SEARCH_ACTION_FAILED -> reportText("网页操作未成功，未采用本次检索。请核对本轮请求记录。");
            case SEARCH_PAGES_ONLY -> reportText("本轮打开了网页，还需独立检索并核对来源。");
            case SEARCH_UNVERIFIED -> reportText("请核对本篇所用模型和通道能否完成联网检索。");
            case NO_SOURCE -> reportText("请核对检索工具能否返回实际查阅的网页来源。");
            case DISCONNECTED -> reportText("记录未说明断开的具体原因。") + reportText(CHECK_CONNECTION);
            case CODEX_PROCESS_EXITED, CODEX_CHANNEL -> reportText("请检查本机 Codex 能否正常启动和通信。") + reportText(REQUEST_ID_HINT);
            case CODEX_TOOL_EVENT -> reportText("请核对本轮启用的工具与工作副本。未采用该事件或回复。") + reportText(REQUEST_ID_HINT);
            case CODEX_RESTRICTED -> reportText("请核对服务提示和本轮研究内容。") + reportText(REQUEST_ID_HINT);
            case CODEX_SESSION_BUDGET -> reportText("请核对 Codex 会话的用量。此提示来自 Codex，调整游戏的研究预算无法解除。");
            case CODEX_API_KEY_SPEND_LIMIT, CODEX_PROJECT_SPEND_LIMIT, CODEX_ORGANIZATION_SPEND_LIMIT,
                    CODEX_GATEWAY_SPEND_LIMIT -> reportText("请核对服务端的支出设置。此提示不能说明 ChatGPT 订阅用量已耗尽。");
            case CODEX_BAD_REQUEST -> reportText("请核对所选模型与请求参数，保留本轮记录。");
            case CODEX_SANDBOX_ERROR -> reportText("请检查 Codex 运行环境与执行权限。");
            case CODEX_ROLLBACK_FAILED, CODEX_NOT_STEERABLE -> reportText("请先核对已保存的稿件和本轮记录。");
            case CODEX_INTERRUPTED, CODEX_NO_ANSWER, CODEX_TURN_FAILED -> reportText("请核对本轮请求记录，不能用回复片段代替最终答复。") + reportText(REQUEST_ID_HINT);
            case CONNECTION, DEADLINE, HEADERS_TIMEOUT, HEADERS_IO, STREAM_READ_TIMEOUT,
                    STREAM_PROGRESS_TIMEOUT, STREAM_SILENCE_TIMEOUT, SOCKET_INTERRUPTED,
                    SOCKET_RESET, SOCKET_CLOSED -> reportText(CHECK_CONNECTION);
            case MISSING_COMPLETION, TRUNCATED_EVENT, TRUNCATED_BODY, INVALID_DELTA, INVALID_MESSAGE,
                    INVALID_TEXT_PART -> reportText("回复片段不能作为完整结果。") + reportText(CHECK_CONNECTION);
            case STREAM_EOF_TIMEOUT, TRAILING_EVENT, RESET_AFTER_DONE, RESET_DONE_ONLY,
                    INTERRUPTED_AFTER_DONE, INTERRUPTED_DONE_ONLY -> reportText("结束标记本身不能证明传输完整。") + reportText(CHECK_CONNECTION);
            case RESET_AFTER_COMPLETION, INTERRUPTED_AFTER_COMPLETION ->
                    reportText("完成事件本身不能证明传输完整。") + reportText(CHECK_CONNECTION);
            case PROTOCOL -> reportText("记录未说明格式异常的具体原因。") + reportText(CHECK_CONNECTION);
            case MALFORMED_JSON, CONFLICTING_EVENT, MISSING_EVENT_DATA -> reportText("无法核对完整的回复事件。") + reportText(CHECK_CONNECTION);
            case CONFLICTING_RESPONSE -> reportText("无法确认片段属于同一条回复。") + reportText(CHECK_CONNECTION);
            case SEQUENCE_MISSING, SEQUENCE_INVALID, SEQUENCE_REPEATED, SEQUENCE_REVERSED, SEQUENCE_GAP ->
                    reportText("无法核实回复事件的顺序。") + reportText(CHECK_CONNECTION);
            case INVALID_COMPLETION -> reportText("无法确认本轮已正常完成。") + reportText(CHECK_CONNECTION);
            case INVALID_TOOL_CALL -> reportText("请核对服务状态，并确认当前通道支持所需工具。") + reportText(REQUEST_ID_HINT);
            case TOOL_FAILED -> reportText("请核对本轮工具权限、工作副本和最新稿件，再决定是否重试。");
            default -> reportText(CHECK_FILES);
        };
    }

    // A revision returns from another step. A model quoting the same gap cannot establish that transition.
    private static ResearchRun.Event backForProof(ResearchRun run) {
        if (run.step() != 4 || !run.gaps().equals(List.of(ResearchRun.REVISION_PROOF_GAP))) return null;
        for (var event : run.history().reversed()) {
            switch (event.action()) {
                case STOP, PAUSE, RESUME, INSTRUCT, EXTEND, SKIP -> { continue; }
                case REPROVE -> { return event; }
                default -> { return ResearchRun.requiresRevisionProof(event) ? event : null; }
            }
        }
        return null;
    }

    static int lastResult(ResearchRun run) {
        var history = run.history();
        boolean instructed = false;
        for (int i = history.size() - 1; i >= 0; i--) {
            var event = history.get(i);
            if (event.step() != run.step() || event.group() != run.group()) break;
            switch (event.action()) {
                case STOP, PAUSE, RESUME -> { }
                // A new instruction invalidates manuscript advice but cannot clear a transport block.
                case INSTRUCT -> instructed |= !event.conversation();
                case REJECT, INTERRUPT -> { return i; }
                default -> { return instructed ? -1 : i; }
            }
        }
        return -1;
    }

    // Recovery, a new reservation and a group extension all retain earlier gaps. Follow that
    // exact history only as far as the last settled request. Never classify the retained text.
    static String transportNotice(ResearchRun run) {
        if (run.step() == 0 || run.gaps().isEmpty()) return "";
        var history = run.history();
        boolean recovered = false;
        for (int i = history.size() - 1; i > 0; i--) {
            var event = history.get(i);
            if (event.step() != run.step() || !event.gaps().equals(run.gaps())) return "";
            switch (event.action()) {
                case STOP, PAUSE, RESUME, INSTRUCT, DISPATCH, UNKNOWN, EXTEND -> { }
                case RECOVER -> recovered = true;
                case REJECT, INTERRUPT -> {
                    var previous = history.get(i - 1);
                    if (event.report() != null || event.attempt() == null
                            || !event.attempt().equals(previous.attempt())) return "";
                    if (recovered) return reportText("上次请求的阻碍已解除，本步保留 ") + run.gaps().size() + reportText(" 条记录");
                    if (run.phase() != ResearchRun.Status.BLOCKED || event.group() != run.group()) return "";
                    String reason = transportReason(history, i);
                    int prior = previous.gaps().size();
                    if (reason.isEmpty() && prior == 0) return "";
                    String retained = prior == event.gaps().size() ? reportText(" · 保留 ") : reportText(" · 另有 ");
                    return (event.action() == ResearchRun.Action.REJECT ? reportText("本轮未受理") : reportText("本轮中断"))
                            + reason + (prior == 0 ? "" : retained + prior + reportText(" 条先前记录"));
                }
                default -> { return ""; }
            }
        }
        return "";
    }

    static String stepNotice(ResearchRun run) {
        String transport = transportNotice(run);
        if (!transport.isEmpty()) return transport;
        String citation = citationNotice(run);
        return citation.isEmpty() ? reviewNotice(run) : citation;
    }

    // A failed source probe or a page outside the registered range blocks the attempt.
    // With a successful probe the audit can retry a quotation or page mismatch on its own.
    private static String citationNotice(ResearchRun run) {
        if (run.step() != 6 || run.phase() != ResearchRun.Status.READY && run.phase() != ResearchRun.Status.PENDING
                && run.phase() != ResearchRun.Status.LIMIT) return "";
        var event = recentReview(run);
        if (event == null || event.action() != ResearchRun.Action.RETRY) return "";
        var report = event.report();
        var attempt = event.attempt();
        if (attempt.step() != 6 || attempt.group() != event.group() || !report.revision().equals(attempt.revision())
                || report.localGapCount() != 1 || report.receipts().size() != 1) return "";
        var receipt = report.receipts().getFirst();
        if (receipt.check() != Check.COMMIT || !receipt.source().equals("reference-audit-git")
                || !receipt.revision().equals(report.revision()) || !receipt.location().matches("sha256:[0-9a-f]{64}")) {
            return "";
        }
        String gap = report.localGaps().getFirst();
        if (ReferenceStage.citationMismatch(gap)) {
            int split = gap.indexOf(' ');
            return ReportText.format("deskLog.citationMismatch", "上轮 " + gap + "，来源 PDF 已登记",
                    "item", gap.substring(0, split), "reason", reportText(gap.substring(split + 1)));
        }
        var row = MISSING_SOURCE.matcher(gap);
        return row.matches() ? ReportText.format("deskLog.citationCheck",
                "上轮 " + row.group(1) + " 的来源 PDF 已登记，引文与页码仍待核对", "item", row.group(1)) : "";
    }

    static boolean budgetPause(ResearchRun run) {
        if (run.status() != ResearchRun.Status.BLOCKED || run.step() == 0) return false;
        int i = lastResult(run);
        return i >= 0 && run.history().get(i).gaps().equals(run.gaps()) && BUDGET.equals(transportGap(run.history(), i));
    }

    static List<String> guidance(ResearchRun run) {
        String rateLimit = StudioReviewBudget.rateLimit(run);
        if (!rateLimit.isEmpty()) return List.of(rateLimit, reportText(CHECK_ACCOUNT), reportText(ACCOUNT_BINDING));
        String citation = citationNotice(run);
        if (!citation.isEmpty()) {
            return List.of(citation + reportText("。继续研究时，莱雯婷会重新核对逐字引文和精确页码。")
                    + reportText("来源 PDF 从第 1 页起算，逐字引文须在同一页连续出现。匹配多处时补入相邻原文，跨页时分段并分别标明页码。"));
        }
        boolean betweenBatches = run.step() == 4 && run.phase() == ResearchRun.Status.READY;
        if (!betweenBatches && run.phase() != ResearchRun.Status.BLOCKED && run.phase() != ResearchRun.Status.LIMIT)
            return List.of();
        if (betweenBatches && run.gaps().isEmpty()) return List.of(reportText(StudioLean.AUTOMATIC_PROOF));
        var change = backForProof(run);
        if (change != null) {
            if (change.action() == ResearchRun.Action.REPROVE) {
                return List.of(reportText("旧版的核验记录只适用于当时的稿件。第 4 步须重新核验新版全文证明，"
                        + "取得独立复核意见后再继续第 ") + change.step() + reportText(" 步。"));
            }
            return List.of(reportText("修订稿已返回第 4 步。自动研究将重新核验新版全文证明，并由独立模型复核后继续研究。"));
        }
        var history = run.history();
        int i = lastResult(run);
        if (i >= 0) {
            var event = history.get(i);
            switch (event.action()) {
                case RECHECK -> {
                    return List.of(reportText("上架前未能确认第 6 步引用核验仍适用。请核对公共规范包，选择「重核引用」从初核重新开始。"));
                }
                case REJECT, INTERRUPT -> {
                    if (run.phase() != ResearchRun.Status.BLOCKED) return List.of();
                    String reason = transportGap(history, i);
                    if (reason.equals(BUDGET)) {
                        var hints = new java.util.ArrayList<String>();
                        hints.add(reportText("本机预算暂停不代表订阅额度耗尽。一轮研究可能用多次请求。"));
                        if (run.step() == 5 || run.step() == 6) hints.add(reportText(StudioBudget.REVIEW_MINIMUM));
                        hints.add(reportText("到「更多功能 → 研究状态 → 研究预算」核对或调整全室和本篇上限。"));
                        hints.add(reportText("在「研究状态 → 用量记录」查明细。等并发请求结束或预算可用后再重试。"));
                        return List.copyOf(hints);
                    }
                    if (event.action() == ResearchRun.Action.INTERRUPT) {
                        var issue = acceptedIssue(history, i, reason);
                        if (issue != null && issue != Issue.UNKNOWN) {
                            String prior = history.get(i - 1).gaps().isEmpty() ? ""
                                    : reportText("先前记录仍保留，请按本轮提示处理当前阻碍。");
                            return List.of(ReportText.format("timeline.interruption", issue.acceptedGap(),
                                            "reason", reportText(issue.label())),
                                    reportText("本轮已计次，不会自动重发。") + acceptedCheck(issue) + prior);
                        }
                        String review = reportText("本轮已受理但结果不完整。") + reportText(CHECK_FILES);
                        return run.step() > 0 && issue == Issue.UNKNOWN
                                ? List.of(review, reportText(CHECK_ACCOUNT), reportText(ACCOUNT_BINDING)) : List.of(review);
                    }
                    if (run.step() > 0 && (reason.equals(REFUSAL) || reason.equals("授权问题"))) {
                        return List.of(reportText(CHECK_ACCOUNT), reportText(ACCOUNT_BINDING));
                    }
                    return List.of();
                }
                case BLOCK, RETRY -> {
                    if (event.report() == null || !event.gaps().equals(run.gaps())) return List.of();
                    var local = event.report().localGaps();
                    if (event.step() == 4 && event.report().receipts().isEmpty()) {
                        if (local.size() == 1) {
                            String hint = ProofStage.batchHint(local.getFirst());
                            if (!hint.isEmpty()) return List.of(hint);
                        } else if (local.size() == 2) {
                            var hints = ProofStage.partialBatchAdvice(local.getFirst(), local.getLast());
                            if (!hints.isEmpty()) return hints;
                        }
                    }
                    if (betweenBatches) return List.of();
                    // The checklist cannot offer final approval until a declaration is available.
                    return local.stream()
                            .sorted(java.util.Comparator.comparing(gap -> !MISSING_CHALLENGE.equals(gap)))
                            .map(gap -> advice(run, event, gap))
                            .filter(hint -> !hint.isEmpty()).distinct().limit(6).toList();
                }
                default -> { return List.of(); }
            }
        }
        return List.of();
    }

    private static String journalAdvice(ResearchRun.Event event, String localGap) {
        if (!event.report().receipts().isEmpty()) return "";
        String reason = JournalDraft.reason(event, localGap);
        String recovery = journalRecovery(event, reason);
        if (recovery.isEmpty() && !(event.action() == ResearchRun.Action.RETRY
                && (event.report().meaning() == StepReport.Meaning.COMPLETE
                || reason.equals("本轮选刊答复尚未完成，请继续逐刊核查。"))
                || event.action() == ResearchRun.Action.BLOCK && event.report().meaning() == StepReport.Meaning.BLOCKED
                && reason.equals("指定的首投路线有冲突，请在「期刊选择」核对政策、费用和名额后再继续。"))) return "";
        if (reason.equals(localGap) && JournalStage.isFieldWarning(reason)) {
            return recovery.isEmpty() ? "" : reportText("选刊草案未通过字段检查，未保存。") + recovery;
        }
        return JournalDraft.notice(event, localGap) + recovery;
    }

    private static String journalRecovery(ResearchRun.Event event, String reason) {
        if (event.action() == ResearchRun.Action.BLOCK && event.report().meaning() == StepReport.Meaning.BLOCKED
                && JournalStage.isReportedBlock(reason)) {
            return reportText("选刊受阻，本轮未登记首投。请逐刊查阅现行作者指南和收费页，确认本稿必付费用上限。"
                    + "对照 AI 政策核实研究和写作中的实际用途，并查明分区体系、年份和原始出处。"
                    + "若原站无法访问，可另查资料公开的其他期刊。不得编造依据，关键证据未核实前不能通过选刊。");
        }
        if (reason.equals("期刊或路线标签需先在本机核对。") || JOURNAL_LABEL.matcher(reason).matches()) {
            return reason + reportText("期刊只填正式刊名，路线只填简短路线名，分区只填简短分区标签。")
                    + reportText("网址和依据请另填对应的来源字段。");
        }
        // Only a completed proposal that failed the local survey check can produce a field warning.
        var attempt = event.attempt();
        var unresolved = event.report().unresolved();
        if (event.action() != ResearchRun.Action.RETRY || event.report().meaning() != StepReport.Meaning.COMPLETE
                || attempt == null || attempt.step() != 2 || attempt.group() != event.group()
                || !attempt.revision().equals(event.report().revision()) || event.report().localGapCount() != 1
                || event.gaps().size() < unresolved.size()
                || !event.gaps().subList(0, unresolved.size()).equals(unresolved)) return "";
        if (reason.equals("选刊结果包含异常字段或私人信息。")) {
            return reason + reportText("请逐栏核对，只保留公开的期刊信息和来源。");
        }
        if (JournalStage.isReviewWarning(reason)) return reason;
        if (!JournalStage.isFieldWarning(reason)) return "";
        if (reason.endsWith("含控制字符。")) return reason + reportText("请去掉换行、制表符和不可见字符，保留单行文字。");
        if (reason.endsWith("含身份或联系信息。")) return reason + reportText("请去掉姓名、邮箱和电话，仅保留公开条款。");
        if (reason.endsWith("含私人路径。")) return reason + reportText("请去掉本机路径，引用资料时改用公开网页。");
        if (reason.endsWith("含凭据标记。")) return reason + reportText("请移除密钥、令牌等凭据，引用无需登录的公开网页。");
        return "";
    }

    private static String advice(ResearchRun run, ResearchRun.Event event, String gap) {
        int step = event.step();
        if (step > 0 && HELD_REPLY.equals(gap)) return HELD_REPLY + reportText("已计入本组次数，不会自动重发。");
        if (step == 1) return OpeningStage.failureAdvice(gap);
        if (step == 2) return journalAdvice(event, gap);
        if (step == 7 && LessonsStage.STORAGE_GAP.equals(gap)
                && event.action() == ResearchRun.Action.BLOCK && event.report().meaning() == StepReport.Meaning.BLOCKED
                && event.attempt() != null && event.attempt().revision().equals(event.report().revision())
                && event.report().receipts().isEmpty() && event.report().localGaps().equals(List.of(gap))) {
            String choice = run.phase() == ResearchRun.Status.LIMIT ? reportText("续组") : RETRY;
            return LessonsStage.STORAGE_GAP + reportText("请关闭占用文件的程序，核对游戏目录 paper_lessons_learned 下的本篇经验、")
                    + reportText("README.md 和 paper_checklist.md。若已有记录损坏，先从备份恢复。")
                    + reportText("排除故障后选择「") + choice + reportText("」。继续研究时会重新整理经验。");
        }
        if (step < 4 || step > 6) return "";
        if (step == 4 && PROOF_CONFLICT.equals(gap)) return PROOF_CONFLICT;
        String nativeHint = ProofStage.nativeFailureAdvice(gap);
        if (!nativeHint.isEmpty()) return nativeHint;
        // The native plan stops at the first failure. Only display its fixed, numeric summary.
        var progress = NATIVE_PROGRESS.matcher(gap);
        if (progress.matches()) {
            int attempts = Integer.parseInt(progress.group(2));
            int normal = Integer.parseInt(progress.group(3));
            if (Long.parseLong(progress.group(1)) > Integer.MAX_VALUE
                    || attempts - normal != (progress.group(4) == null ? 0 : 1)) return "";
            if (progress.group(5) != null) {
                long code = Long.parseLong(progress.group(5));
                if (code < Integer.MIN_VALUE || code > Integer.MAX_VALUE) return "";
            }
            // Historical reports counted submitted declarations even when the player never approved them.
            return reportText("本版清单含 ") + gap.substring(progress.start(1)) + reportText("正常退出不代表证明通过。");
        }
        // Derive available choices exclusively from the saved status, even on a revised edition.
        if (step == 5 || step == 6) {
            if (ResearchRun.REVISION_PROOF_GAP.equals(gap) && ResearchRun.requiresRevisionProof(event)
                    && !run.skipped().contains(4)) {
                return reportText("修订稿已保存。继续自动研究时，先回第 4 步重新核验新版全文证明并取得独立复核意见。");
            }
            if (ReviewStage.revisionNotice(gap)) return gap;
            switch (gap) {
                case REVISED + "已解除」并继续自动研究。", REVISED + "续组」并继续自动研究。" -> {
                    return reportText("修订后须重新形式化核验。人工接管时，") + CLAIMS + reportText("重新完成全文核定，保存后继续研究。");
                }
                case "未取得与新稿和当前规范一致的完整 Lean 候选，请先核对本篇证明文件。" -> {
                    return reportText("新版缺少符合当前规范的完整 Lean 候选。点「打开论文目录」核对本篇 lean 下的声明和证明，再看「研究记录 → 形式化准备」。");
                }
                case "缺少本版正式编译记录，请先核对并重编。",
                        "本版正式稿 PDF 或构建记录无法核实，请核对存档后使用「正式排版」或「编辑正式稿」重新编译。" -> {
                    return reportText("正式稿 PDF 或构建记录待核实。请核对存档，在研究对话中请莱雯婷重新编译。");
                }
            }
        }
        if (step == 6) {
            if (ReferenceStage.sourceGuidance(gap)) {
                // Only local bibliography numbers and one exact known diagnosis can reach this branch.
                int split = gap.indexOf(' ');
                if (split <= 32) return gap;
                return gap.substring(0, gap.lastIndexOf('、', 32)) + reportText("等") + gap.substring(split + 1);
            }
            var source = MISSING_SOURCE.matcher(gap);
            boolean missing = source.matches();
            if (missing || gap.equals("原文版本或页码已变化，请重新初核。")) {
                return (missing ? source.group(1) + reportText(" 未能定位原文。") : reportText("原文版本或页码有变。"))
                        + reportText("在最新版「研究记录 → 研究助手 → 资料档案 → 登记资料」核对来源、PDF 版本及引文所在页。");
            }
        }
        return switch (gap) {
            case "已将未验证的 Lean 候选保存到本篇 Git。在「整理结论」核对文件后可将「启用候选」改为是。"
                    + "全文核定可一并确认，保存后继续研究以执行本机重放。" ->
                    reportText("Lean 候选已保存，尚未核验。人工接管时，") + CLAIMS + reportText("逐项比对声明、证明与原文。")
                            + reportText("确认采用后把「启用候选」改为是。另行确认「全文核定」，保存后仍需本机重放。");
            case "无法新增或回读本版 Lean 候选。请检查本篇 Git 和已有候选，在「整理结论」核对后继续。",
                    EXISTING_PROOF + CHECKLIST, EXISTING_PROOF + CHECKLIST_WITH_SUPPLEMENTS ->
                    CLAIMS + reportText("检查已有候选与核定记录。点「打开论文目录」核对本篇 Lean 文件，保留原件。");
            case CHECKLIST_WITH_SUPPLEMENTS, "发现未登记的候选结论。请在「整理结论」逐项核对补项并重新全文核定。" ->
                    reportText("人工接管时，") + CLAIMS + reportText("逐条核对前提、证据位置和声明名，处理全部补项后将「全文核定」改为是并保存。");
            case "Solution 中有定理只写了 by，请为每条声明补齐证明策略。" ->
                    reportText("点「打开论文目录」检查 Solution.lean。每个定理的 by 后都要有证明策略，续行须缩进。");
            case "原生 Comparator 核验未通过，请核对导出内容、目标、公理清单与报告格式。" ->
                    reportText("本机比较未通过。核对本版导出、目标和公理清单，重新运行并保留完整报告。");
            case CHECKLIST, "本轮发现清单外的候选行，请对照原文复核漏项后重新核定。",
                    "请核对本版登记清单、前提与 Challenge 中的单行 theorem 声明。已有独立登记不会自动覆盖。",
                    "声明、核定记录、核验会话或规范已变更，请重新核定本版。", "核验期间清单或规范已变更，请重新核定。" ->
                    reportText("人工接管时，") + CLAIMS + reportText("逐条核对前提、证据位置和声明名，确认无漏项后将「全文核定」改为是并保存。");
            case MISSING_CHALLENGE -> event.report().localGaps().stream().anyMatch(
                    value -> CHECKLIST.equals(value) || CHECKLIST_WITH_SUPPLEMENTS.equals(value))
                    ? reportText("人工接管时，点「打开论文目录」，先在本篇 lean 目录准备 Challenge.lean 独立声明和 Solution.lean 证明。"
                            + "重新打开「整理结论」，读取声明后才会显示「全文核定」。")
                    : reportText("本版尚缺声明。可由自动研究准备 Challenge.lean 独立声明和 Solution.lean 证明，无需手改文件。");
            case "请在研究记录中固定本篇 Lean 版本。", "无法确认版本锁，请在研究记录中固定本篇 Lean 版本并重新核对。" ->
                    reportText("到「研究记录 → 固定 Lean」核对本篇版本。版本锁不会安装工具。");
            case "本机证明环境配置无效，请在研究设置中重新核对。" ->
                    reportText("到「研究设置 → 证明环境」重新核对本机配置，再回本篇「研究记录 → 形式化准备」检查。");
            case "原生检查仅接受本版受限声明生成的完整题面、解答、配置与公理检查。请重新核对证明草案。" ->
                    reportText("本次原生核验无法从受限证明草案重建同版输入。先到「研究记录 → 形式化准备」核对证明材料。") + MANUAL_PROOF;
            case "请只指定一套启动参数，选择原生工具链或 WSL。" ->
                    reportText("原生与 WSL 启动参数冲突。保留 laevateinn.proof.nativeRoot 或成对的 WSL 启动参数后重启。");
            case "请检查本机原生工具链与临时目录，不能从论文中加载工具或构建配置。" ->
                    reportText("请将可信的原生工具链和本机临时目录放在论文目录以外，再到「研究记录 → 形式化准备」核对。");
            case "重放期间工具链发生变化，请重新核对后运行。" ->
                    reportText("本次重放期间工具链发生变化。请先核对「研究记录 → 形式化准备」，再重新运行。");
            case "未找到与本篇锁匹配的原生 Lean 工具链，请安装同版 Elan 工具链或指定可信的原生工具链根目录。" ->
                    reportText("先看「研究记录 → 形式化准备」。请安装与本篇锁一致的 Elan 工具链，或用启动属性 "
                            + "laevateinn.proof.nativeRoot 指定可信的原生工具链根目录。");
            case "选用 WSL 隔离时须同时指定发行版和 Linux 工具链根目录，未运行本机重放。" ->
                    reportText("请在「研究设置 → 证明环境」核对 WSL 设置。启动参数也须成对填写。"
                            + "如要原生检查受限草案，请清除这两项设置和 WSL 启动参数。");
            // Existing paper histories can contain diagnostics from the earlier isolated-only runner.
            case "Windows 未配置专用 WSL 核验环境和本篇 Linux 工具链，未运行本机重放。",
                    "缺少本篇的 Linux 工具链或 bubblewrap 隔离环境，未获得本机核验结果。",
                    "本篇版本锁与隔离环境的 Lean 或 Lake 版本不符，或工具无法启动。",
                    "所选隔离环境缺少本篇的 Linux 工具链或 bubblewrap。可改用本机原生工具链。",
                    "本篇版本锁与本机 Lean 或 Lake 版本不符，或工具无法启动。",
                    "当前 Lake 未提供可核实的比较功能。",
                    "当前 Lake 未提供可核实的隔离比较功能。" ->
                    reportText("先看「研究记录 → 形式化准备」，核对同版 Lean 和 Lake 比较功能。受限草案可用可信工具链原生检查。"
                            + "若选用 WSL 隔离，请在「研究设置 → 证明环境」核对配置，并检查发行版内的 bubblewrap。");
            case "本机重放未完成，请核对清单、同版证明材料、锁定工具链及 Linux 隔离环境。",
                    "本机重放未完成，请核对清单、同版证明材料、锁定工具链及所选运行环境。",
                    "本版缺少有效的本机形式化补验，请核对本版结论清单与证明材料。",
                    "本版缺少有效的本机形式化补验。请先核对「形式化准备」和「数学结论 → 整理结论」。",
                    "本版需补验受影响的 Lean 和本机 Comparator 证明。" ->
                    reportText("本版仍缺证明核验。先到「研究记录 → 形式化准备」检查工具链和材料。"
                            + "材料和工具齐备后，莱雯婷会继续补验。") + MANUAL_PROOF;
            default -> "";
        };
    }

    private record ReviewCounts(int replies, int feedback, int checks) {
        String summary() {
            return reportText("答复列出 ") + replies + reportText(" 条 · 本机核验 ") + (feedback + checks) + reportText(" 条");
        }
    }

    // Older reports have no source boundary. A reply can quote any local diagnostic verbatim.
    private static ReviewCounts reviewCounts(ResearchRun.Event event) {
        if (event.step() != 5 || (event.action() != ResearchRun.Action.RETRY
                && event.action() != ResearchRun.Action.BLOCK)) return null;
        var report = event.report();
        if (report == null || report.localGapCount() == 0 || event.attempt() == null
                || !event.attempt().revision().equals(report.revision())) return null;
        int size = report.unresolved().size();
        if (size > event.gaps().size() || !event.gaps().subList(0, size).equals(report.unresolved())) return null;
        return new ReviewCounts(size - report.localGapCount(), report.localGapCount(), event.gaps().size() - size);
    }

    static final String SOURCE_NOTICE = "上轮缺少可核对的网页检索来源，意见未采用";
    static final String PAIR_REQUIREMENT = "同版须完成两轮独立审稿。主笔按证据逐项复核评分差异，分数可以不同。"
            + "结论分歧和实质问题须解决后才能通过。";
    static final String ADJUDICATED = "原分不同，主笔已逐项复核";

    static String reviewNotice(ResearchRun run) {
        var event = recentReview(run);
        String supplement = supplementaryReview(run, event);
        return supplement.isEmpty() ? reviewNotice(event) : supplement;
    }

    private static String reviewNotice(ResearchRun.Event event) {
        if (event == null) return "";
        if (ResearchPilot.missingSourceRetry(event)) return reportText(SOURCE_NOTICE);
        var counts = reviewCounts(event);
        return counts == null ? "" : reportText("上轮审稿待核 · ") + counts.summary();
    }

    // A supplementary review settles as RETRY because the citation checks still belong to step six.
    // Only the local review receipts identify this subtask. Its gaps are not a count of citation errors.
    static String supplementaryReview(ResearchRun run, ResearchRun.Event latest) {
        if (latest == null || run.step() != 6 || run.skipped().contains(5)) return "";
        if (run.status() != ResearchRun.Status.READY && run.status() != ResearchRun.Status.PENDING
                && run.status() != ResearchRun.Status.LIMIT) return "";
        var history = run.history();
        int last = history.size() - 1;
        while (last >= 0 && history.get(last) != latest) last--;
        if (!supplementaryRound(history, last)) return "";
        if (latest.report().receipts().size() == 2) {
            return reportText("本版补审无待修项，需再独立复审。评分差异由主笔逐项复核");
        }
        if (!previousSupplementMatches(history, last)) return "";
        return StudioReviewScores.match(latest.report()) == StudioReviewScores.Match.ADJUDICATED
                ? reportText("本版补审已通过。") + reportText(ADJUDICATED) + reportText("。接着初核引用，再盲核")
                : reportText("本版补审已通过，接下来先做引用初核，再做盲核");
    }

    // A past supplementary review is not a failed citation audit or a live instruction.
    static String supplementaryRecord(List<ResearchRun.Event> history, int index) {
        if (!supplementaryRound(history, index)) return "";
        var report = history.get(index).report();
        if (report.receipts().size() == 2) return reportText("已记录独立补审，未提出待修项");
        if (!previousSupplementMatches(history, index)) return "";
        return StudioReviewScores.match(report) == StudioReviewScores.Match.ADJUDICATED
                ? reportText("同版两轮补审通过，") + reportText(ADJUDICATED) : reportText("同版两轮补审通过，原分逐项相同");
    }

    // The current seal binds both replies, but the comparison also needs the previous scorecard.
    private static boolean previousSupplementMatches(List<ResearchRun.Event> history, int last) {
        var latest = history.get(last);
        for (int i = last - 2; i >= 1; i--) {
            var event = history.get(i);
            if (event.step() != 6) return false;
            switch (event.action()) {
                case EXTEND, PAUSE, STOP, RESUME -> { continue; }
                default -> {
                    return supplementaryRound(history, i)
                            && event.report().revision().equals(latest.report().revision())
                            && event.attempt().rulesVersion().equals(latest.attempt().rulesVersion())
                            && !event.attempt().calls().independent().equals(latest.attempt().calls().independent());
                }
            }
        }
        return false;
    }

    private static boolean supplementaryRound(List<ResearchRun.Event> history, int index) {
        if (index < 1) return false;
        var event = history.get(index);
        var sent = history.get(index - 1);
        var attempt = event.attempt();
        var report = event.report();
        if (event.step() != 6 || event.action() != ResearchRun.Action.RETRY || report == null
                || attempt == null || attempt.step() != 6 || attempt.group() != event.group() || attempt.calls() == null
                || sent.action() != ResearchRun.Action.DISPATCH || !attempt.equals(sent.attempt())
                || sent.step() != 6 || sent.group() != event.group()
                || !report.revision().equals(attempt.revision()) || !report.revision().matches("v[1-9][0-9]*-[0-9a-f]{64}")
                || report.meaning() != StepReport.Meaning.COMPLETE || report.localGaps().contains(HELD_REPLY)) return false;
        var calls = attempt.calls();
        var delivered = event.instructionReceipt();
        if (delivered != null && (!delivered.answered() || !delivered.coordinator().equals(calls.coordinator())
                || delivered.resumedReview() != null)) return false;
        var matches = new EnumMap<Check, StepReport.Receipt>(Check.class);
        for (var receipt : report.receipts()) {
            if (!report.revision().equals(receipt.revision()) || matches.putIfAbsent(receipt.check(), receipt) != null) {
                return false;
            }
        }
        String reviewer = ResearchRun.automaticReviewer(calls.independent().toString());
        String path = "research/reviews/" + reviewer + ".json";
        for (var check : List.of(Check.REVIEW, Check.NO_IMPROVEMENTS)) {
            var receipt = matches.get(check);
            if (receipt == null || !reviewer.equals(receipt.source()) || !path.equals(receipt.location())) return false;
        }
        if (matches.size() == 2) return report.localGapCount() == 1 && report.unresolved().size() == 1;
        if (!matches.keySet().equals(StepReport.required(5)) || !report.gaps(5).isEmpty()) return false;
        var binding = report.reviewBinding();
        return StudioReviewScores.match(report) != StudioReviewScores.Match.NONE
                && binding.coordinator().equals(ResearchRun.automaticReviewer(calls.coordinator().toString()))
                && !binding.coordinatorDigest().isEmpty();
    }

    static ResearchRun.Event recentReview(ResearchRun run) {
        if (run.step() < 4 || run.step() > 6 || run.gaps().isEmpty()) return null;
        for (var event : run.history().reversed()) {
            if (event.step() != run.step() || !event.gaps().equals(run.gaps())) return null;
            switch (event.action()) {
                case PAUSE, STOP, RESUME, DISPATCH, EXTEND, RECOVER -> { continue; }
                default -> {
                    if (event.report() == null || event.attempt() == null || run.pending() != null
                            && (!event.report().revision().equals(run.pending().revision())
                            || !event.attempt().rulesVersion().equals(run.pending().rulesVersion()))) return null;
                    return event;
                }
            }
        }
        return null;
    }

    static final String PROOF_PENDING = "第 4 步尚未通过，本轮未取得完整验收回执。";

    // A local failure gives a location only. Only a recorded objection establishes prior local success.
    static String proofRetry(ResearchRun.Event event) {
        if (event == null || event.step() != 4 || event.action() != ResearchRun.Action.RETRY
                || event.attempt() == null || event.report() == null || event.attempt().step() != 4
                || event.attempt().group() != event.group()
                || !event.attempt().revision().equals(event.report().revision())) return "";
        String failure = ResearchPilot.localFailure(event);
        return failure.isEmpty() ? ProofStage.previousOpinion(event.report()).replace("上轮", "该轮") : failure;
    }

    static String retryNotice(ResearchRun.Event event) {
        return event.step() == 4 ? proofRetry(event) : ResearchPilot.localFailure(event);
    }

    private static String roundResult(ResearchRun.Event event) {
        var report = event.report();
        if (report == null) return reportText("缺少本轮报告，请核对研究记录");
        if (ResearchPilot.missingSourceRetry(event)) return reportText("缺少可核对的网页检索来源，意见未采用");
        String failure = retryNotice(event);
        if (!failure.isEmpty()) return failure;
        String verdict = switch (report.meaning()) {
            case COMPLETE -> reportText("答复称已完成，验收条件不足");
            case INCOMPLETE -> reportText("答复明确未完成");
            case UNCLEAR -> "本轮答复或本机证据未能完整核对。".equals(report.reply())
                    ? reportText("答复格式或本机证据未能核对，请检查本步资料") : reportText("答复缺少明确结论");
            case BLOCKED -> reportText("本轮遇到阻碍");
            case COLLISION -> reportText("疑似撞题，缺少可确认覆盖的原句或唯一同版回执");
        };
        var result = new StringBuilder(verdict);
        var review = reviewCounts(event);
        if (review != null) result.append(" · ").append(review.summary());
        else if (!report.unresolved().isEmpty()) result.append(reportText(" · 待处理 ")).append(report.unresolved().size()).append(reportText(" 项"));
        // The model can supply arbitrary gaps. Only inspect the suffix added by the local verifier.
        var checks = localChecks(event);
        var missing = EnumSet.noneOf(Check.class);
        for (Check check : StepReport.required(event.step())) {
            if (checks.contains("缺少核验 · " + check.description())) missing.add(check);
        }
        if (!missing.isEmpty()) {
            result.append(reportText(" · 缺 ")).append(missing.stream().limit(2).map(check -> reportText(check.description()))
                    .collect(Collectors.joining(reportText("、"))));
            if (missing.size() > 2) result.append(reportText("等 ")).append(missing.size()).append(reportText(" 项"));
        }
        if (checks.stream().anyMatch(g -> g.startsWith("回执版本不符 · ") || g.startsWith("回执重复 · "))) {
            result.append(reportText(" · 回执版本不符或重复"));
        }
        return result.toString();
    }

    static List<String> localChecks(ResearchRun.Event event) {
        var issues = event.report().unresolved();
        var gaps = event.gaps();
        if (gaps.size() < issues.size() || !gaps.subList(0, issues.size()).equals(issues)) return List.of();
        var checks = gaps.subList(issues.size(), gaps.size());
        // Older journals stored these verifier labels verbatim. Leave the journal and quoted replies intact.
        if (event.step() != 5 && event.step() != 6) return checks;
        return checks.stream().map(StudioReview::currentReviewLabel).toList();
    }

    private static String currentReviewLabel(String check) {
        for (String prefix : List.of("缺少核验 · ", "回执版本不符 · ", "回执重复 · ")) {
            if (check.startsWith(prefix)) return switch (check.substring(prefix.length())) {
                case "相邻可比审稿原分逐项相同", "同版相邻两轮原分相同或逐项裁定后同分" ->
                        prefix + Check.EQUAL_REVIEWS.description();
                default -> check;
            };
        }
        return check;
    }

    private static boolean covered(ResearchRun.Event event) {
        var report = event.report();
        return event.action() == ResearchRun.Action.COLLISION && report != null
                && report.meaning() == StepReport.Meaning.COLLISION && event.gaps().equals(List.of(report.quote()));
    }

    // Only local journal actions and typed receipts can describe the last round.
    // Do not render instructions hidden in a model reply, receipt source, gap or task ID.
    private static void summarizeLastRound(ResearchRun run, StringBuilder text, boolean supplement) {
        for (var event : run.history().reversed()) {
            if (event.step() != run.step() || event.action() == ResearchRun.Action.DERIVE) return;
            if (event.conversation()) continue;
            if (event.action() == ResearchRun.Action.INSTRUCT) {
                text.append("# 指令已更新，旧证据待复查。\n");
                return;
            }
            if (event.action() == ResearchRun.Action.RECHECK) {
                text.append("# 引用待重核，经验回执保留，未据此上架。\n");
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
            String failure = retryNotice(event);
            if (!failure.isEmpty()) {
                // The current group already shows this diagnosis in its list of attempts.
                if (event.group() != run.group()) text.append("# 上轮记录 · ").append(failure).append('\n');
                return;
            }
            text.append("# 上次回执 · 第 ").append(event.group()).append(" 组");
            if (event.attempt() != null) text.append("第 ").append(event.attempt().number()).append(" 次");
            text.append("，仅核对该轮稿件。\n");
            if (ResearchPilot.missingSourceRetry(event)) {
                text.append("# 未取得网页检索证据，仍须重新检索并核对原文。\n");
                return;
            }
            var report = event.report();
            boolean covered = covered(event);
            if (covered) {
                text.append("# 已有前作覆盖核心问题。请对照原文的假设、结论和覆盖范围后决定。\n");
            } else if (!supplement) {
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
                String label = receipt.check().description();
                if (receipt.check() == Check.EQUAL_REVIEWS && (event.step() == 5 || supplement)) {
                    label = switch (StudioReviewScores.match(report)) {
                        case RAW -> "同版相邻两轮原分逐项相同";
                        case ADJUDICATED -> ADJUDICATED;
                        case NONE -> label;
                    };
                }
                text.append("# 同版记录 · ").append(label);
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
            // Neither a collision nor a supplementary review attempted the ordinary step checks.
            if (covered || supplement) return;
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
        var review = reviewCounts(event);
        if (review != null) {
            text.append("# 主笔和独立审稿人共列出 ").append(review.replies()).append(" 条。本机反馈 ")
                    .append(review.feedback()).append(" 条，验收条件 ").append(review.checks()).append(" 条。\n");
        } else if (!report.unresolved().isEmpty()) {
            text.append("# 本轮另列 ").append(report.unresolved().size()).append(" 项未解决事项，请核对原记录。\n");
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

    // A local interruption explains why we stopped waiting. It cannot establish delivery.
    static String interruptionNotice(ResearchRun run) {
        var issue = run.pendingIssue();
        if (issue == null) return "";
        String cause = switch (issue) {
            case TIMEOUT -> "等待回复超时";
            case CONNECTION -> "连接失败";
            case DISCONNECTED -> "连接中断";
            case PROCESS_EXIT -> "本机进程已退出";
            case LOCAL_CHANNEL -> "本机通信中断";
            case CODEX_TURN_FAILED -> "Codex 报告本轮失败，具体原因不明";
            case CODEX_INTERRUPTED -> "Codex 本轮调用中断";
            case INVALID_REPLY -> "回复格式异常";
            case SERVICE -> "服务异常";
            case CANCELLED -> "本机已取消等待";
            case LOCAL_IO -> "本机读写出错";
            case LOCAL_FAILURE -> "本机处理出错";
        };
        return ReportText.format("deskLog.interrupted", "本轮中断原因 · " + cause + "。受理情况仍须核对。",
                "cause", reportText(cause));
    }

    static boolean mayHaveTwoRequests(ResearchRun run) {
        return run.step() == 5 || run.step() == 6;
    }

    private static String requestOrder(ResearchRun run) {
        String review = run.step() == 5 ? "独立审稿" : "独立盲核";
        return "# 本轮可能先发" + review + "请求，再发协调请求。两次请求共用一个名额，请逐一核对。\n";
    }

    private static String receiptChoices(ResearchRun run, StudioReceiptStatus status) {
        if (mayHaveTwoRequests(run)) {
            String release = status.releaseBlock().isEmpty()
                    ? "# 「确认未受理」 仅当已核实本轮全部请求均未受理，才可释放预留，不计次。\n"
                    : "# " + status.releaseBlock() + "。不可选「确认未受理」。\n";
            return "# 「保持未知」 无法判断是否有请求已受理，或尚未确认本轮结果丢失。保留原编号和名额，不计次。\n"
                    + release
                    + "# 「确认结果丢失」 任一请求已受理且本轮结果无法恢复，按本轮中断计 1 次。即使后一次被拒也一样。\n";
        }
        String release = status.releaseBlock().isEmpty()
                ? "# 「确认未受理」 已核实请求未送出或在受理前被拒绝。释放预留，不计次。\n"
                : "# " + status.releaseBlock() + "。不可选「确认未受理」。\n";
        return "# 「保持未知」 无法判断是否受理，或已受理但尚未确认结果丢失。保留原编号和名额，不计次。\n"
                + release
                + "# 「确认结果丢失」 已核实请求已受理，且结果无法恢复。计 1 次。\n";
    }

    // Reconciliation never shares choices with the ordinary pause, resume or blocker dialogs.
    static String receiptTemplate(ResearchRun run) {
        return receiptTemplate(run, StudioReceiptStatus.unavailable(run));
    }

    static String receiptTemplate(ResearchRun run, StudioReceiptStatus status) {
        if (!awaitingReceipt(run)) throw new IllegalStateException("没有待核对的请求。");
        String unit = run.unlimited() ? " 轮" : " 次";
        String interruption = interruptionNotice(run);
        return FIELD + "\n# 先确认其他窗口和后台都已停止处理这篇论文。若仍在运行或无法确认，请取消。\n"
                + "# 第 " + run.step() + " 步 · 第 " + run.group() + " 组 · 预留第 " + run.pending().number()
                + unit + " · 已用 " + StudioResearch.roundUsage(run, "/", unit) + "\n"
                + (interruption.isEmpty() ? "" : "# " + interruption + "\n")
                + (mayHaveTwoRequests(run) ? requestOrder(run) : "")
                + status.summary()
                + "# 原请求待核对。断线、超时或没收到回复都不能证明未受理。重发可能重复消耗用量。\n"
                + "# " + REQUEST_ID_HINT + "\n"
                + "# 只在首行填一项，保留其余说明。本次只更新本机记录，不会自动重发。\n"
                + receiptChoices(run, status)
                + (!run.unlimited() && run.pending().number() == run.groupLimit()
                        ? "# 这是本组最后一个名额。若确认结果丢失，重试前还须决定" + limitOptions(run)
                                + "。" + run.skipBlock() + "\n"
                        : "")
                + "# 无法判断时请保留原请求。核实受理情况并结算后，才可回研究对话重试。\n"
                + "# 记录 " + run.history().size() + " · 绑定 " + binding(run) + "\n";
    }

    static ResearchRun reconcile(ResearchRun run, String form) {
        return reconcile(run, form, StudioReceiptStatus.unavailable(run));
    }

    static ResearchRun reconcile(ResearchRun run, String form, StudioReceiptStatus status) {
        String selection = selection(form, receiptTemplate(run, status));
        String id = run.pending().id();
        return switch (selection) {
            case "保持未知" -> run.uncertain(id);
            case "确认未受理" -> {
                if (!status.releaseBlock().isEmpty()) throw new IllegalArgumentException(status.releaseBlock());
                yield run.reject(id, "人工已核实请求未受理");
            }
            case "确认结果丢失" -> run.interrupted(id, "人工已核实请求已受理但结果无法恢复");
            default -> throw new IllegalArgumentException("请只选择一种受理情况。");
        };
    }

    static ResearchRun apply(ResearchRun run, String form) {
        var choices = choices(run);
        if (choices.isEmpty()) throw new IllegalStateException("本次研究已经结束。");
        String selection = selection(form, template(run));
        // Legacy local editors used this spelling. It never settles a pending receipt.
        if (run.status() == ResearchRun.Status.BLOCKED && "已解除".equals(selection)) selection = RETRY;
        if ("跳过".equals(selection) && !run.skipBlock().isEmpty()) {
            throw new IllegalArgumentException(run.skipBlock());
        }
        if (run.status() == ResearchRun.Status.LIMIT && run.step() > 0 && selection.startsWith("续组")
                && !selection.equals("续组")) {
            var custom = CUSTOM_ROUNDS.matcher(selection);
            if (!custom.matches()) throw new IllegalArgumentException("请填「续组」或在其后加正整数，例如「续组 3」。");
            int rounds;
            try {
                rounds = Integer.parseInt(custom.group(1));
            } catch (NumberFormatException overflow) {
                throw new IllegalArgumentException("续组轮数过大，请填写较小的正整数。");
            }
            return run.extend(rounds);
        }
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
        if (!run.canReaudit()) return standardChoices(run);
        var again = new Choice("重核引用", "返回第 6 步，按现行规范从初核开始。保留原记录，旧结论不沿用。", ResearchRun::reaudit);
        if (run.status() == ResearchRun.Status.READY) return List.of(again);
        var choices = new java.util.ArrayList<>(standardChoices(run));
        choices.add(again);
        return choices;
    }

    static String limitOptions(ResearchRun run) {
        return run.skipBlock().isEmpty() ? "续组、停下或跳过" : "续组、暂停或停下";
    }

    private static List<Choice> standardChoices(ResearchRun run) {
        return switch (run.status()) {
            case LIMIT -> {
                boolean recheck = (run.step() == 5 || run.step() == 6) && run.extend().step() == 4;
                String effect = recheck ? "先回第 4 步核验修订稿，核验后继续第 " + run.step() + " 步。"
                        : "留在本步，保留待核项。";
                String allowance = run.limit() == ResearchRun.UNLIMITED ? "轮数不限。" : "可用 " + run.limitText() + " 次。";
                var extend = new Choice("续组", effect + "第 " + (run.group() + 1) + " 组" + allowance, ResearchRun::extend);
                var stop = new Choice("停下", "保留进度。恢复后仍须处理本组上限。", ResearchRun::stop);
                if (!run.skipBlock().isEmpty()) yield List.of(extend, PAUSE, stop);
                yield List.of(extend, stop, new Choice("跳过", switch (run.step()) {
                    case 0 -> "按实际合格数收录题卡，进入思维池。";
                    case 5 -> recheck ? "保留审稿未核实项，先回第 4 步核验修订稿，核验后进入第 6 步。"
                            : "保留未核实项，进入第 6 步。";
                    case 7 -> "保留未核实项，直接上架。";
                    default -> "保留未核实项，进入第 " + (run.step() + 1) + " 步。";
                }, ResearchRun::skip));
            }
            case BLOCKED -> List.of(new Choice(RETRY, "仅在本机准备重试，保留已用次数，不发送请求。",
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
            case PAUSED -> run.needsNewPass() ? "原回执须重新核验，恢复后留在本步。" + run.skipBlock()
                    : "暂停期间本步已通过，恢复后将按流程推进。";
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
