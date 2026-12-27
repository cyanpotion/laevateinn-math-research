package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.autopilot.JournalStage.FirstChoice;
import com.xenoamess.cyan_potion.laevateinn.autopilot.OptimizeStageProposal.Comparison;
import com.xenoamess.cyan_potion.laevateinn.autopilot.OptimizeStageProposal.Estimate;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.journal.JournalPlanner;
import com.xenoamess.cyan_potion.laevateinn.venues.VenueAutomation;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Local reading aid only. A URL match cannot validate a policy, a paper or a probability. */
final class OptimizeStageSearchReport {
    private static final Pattern URL = Pattern.compile("(?i)https?://[^\\s，。；、（）《》“”<>`|]+");
    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)姓名|邮箱|手机号|身份证|账号|帐号|口令|密码|令牌|凭据|密钥|投稿号|orcid|affiliation|"
                    + "@|\\\\|[a-z]+:/|(?:^|\\s)(?:~|\\.\\.?|)/|(?:机构|单位|住址|地址|作者)\\s*[:：=]|"
                    + "(?:auth|token|passwd|password|secret|cookie|api[ _-]?key|credential|signature|sig)\\s*[:=]");
    private static final int DISPLAY_LIMIT = 128;
    private final Map<String, Integer> pages = new LinkedHashMap<>();
    private final Set<Link> links = new LinkedHashSet<>();
    private final Set<String> reminders = new LinkedHashSet<>();
    private record Link(String kind, String page) {}

    private OptimizeStageSearchReport(Stage.Answer answer) {
        for (String address : answer.searchSources()) {
            if (pages.size() == DISPLAY_LIMIT) {
                reminders.add("仅展示前 " + DISPLAY_LIMIT + " 个不同的检索页面。");
                break;
            }
            ResponsesClient.publicPage(address).ifPresent(page -> pages.putIfAbsent(page, pages.size() + 1));
        }
        if (!answer.searched()) reminders.add("本轮没有已确认的检索记录，需另行核查公开资料。");
        else if (pages.isEmpty()) reminders.add("本轮未回传可比对的公开页面，需核对检索范围和原文。");
    }

    static String withoutLinks(String text) {
        return URL.matcher(text).replaceAll("");
    }

    private static String text(String value) {
        // Keep untrusted notes in a single indented text block, never an active Markdown link.
        String clean = URL.matcher(value).replaceAll("〔网址略〕").replaceAll("[\\p{C}\\p{Z}]+", " ").strip();
        return PRIVATE.matcher(clean).find() ? "〔可能包含私人信息，已略去〕" : clean;
    }

    private void add(String kind, String raw) {
        if (links.size() >= DISPLAY_LIMIT) {
            reminders.add("仅展示前 " + DISPLAY_LIMIT + " 条不同的引用线索。");
            return;
        }
        var page = ResponsesClient.publicPage(raw == null ? null : raw.strip());
        if (page.isEmpty()) reminders.add(kind + "含无法公开比对的网址，原地址已略去。");
        else links.add(new Link(kind, page.get()));
    }

    private void inline(String kind, String value) {
        var match = URL.matcher(value);
        while (match.find()) add(kind, match.group());
    }

    private void citations(Stage.Answer answer, Comparison current) {
        var sources = answer.data().path("sources");
        for (String key : new String[]{"estimate", "policy", "comparable"}) {
            String label = switch (key) {
                case "estimate" -> "本轮估计依据";
                case "policy" -> "本轮政策";
                default -> "本轮同类论文";
            };
            var urls = sources.path(key);
            if (urls.isArray()) {
                for (var item : urls) add(label, item.textValue());
            } else if (!urls.isMissingNode() && !urls.isNull()) reminders.add(label + "未按网址数组填写，请核对。");
        }
        if (current.estimate() != null) {
            inline("本轮估计依据", current.estimate().basis());
            inline("本轮不确定性", current.estimate().uncertainty());
        }
        inline("本轮评估说明", current.assessment());
        if (current.closure() != null) {
            inline("本轮适配排查", current.closure().fit());
            inline("本轮原创性排查", current.closure().originality());
        }
        if (links.isEmpty()) reminders.add("本轮未给出可比对的引用网址，请核对适配依据与可比工作。");
    }

    private void registered(Stage.Context context, FirstChoice choice) {
        if (choice == null) {
            reminders.add("已跳过选刊且未指定首投，不能按录用估计达标。");
            return;
        }
        // Never attach an old journal's links to a new choice. Only the active desk slot
        // identifies the applicable edition; do not reuse a previous search's page list.
        try {
            int edition = Integer.parseInt(choice.revision().substring(1, choice.revision().indexOf('-')));
            var plan = new VenueAutomation(context.notebook(), context.id(), edition,
                    context.home(), context.profile()).deskPlan();
            var target = plan.checkedSlot().target();
            if (!target.journal().name().equals(choice.journal()) || !target.routeId().equals(choice.route()))
                throw new IOException();
            var candidate = plan.selected().candidate();
            add("选刊表同类论文", candidate.comparableWork().link().toString());
            add("选刊表政策 · 名额", candidate.limits().waitingSource().link().toString());
            add("选刊表政策 · 冷却", candidate.limits().cooldownSource().link().toString());
            add("选刊表政策 · 费用", candidate.price().source().link().toString());
            if (candidate.limits().waiting() == null) reminders.add("期刊并行等待上限未查明，请核实适用名额。");
            if (candidate.limits().cooldownDays() == null
                    || candidate.limits().applies() == JournalPlanner.Applicability.UNKNOWN)
                reminders.add("冷却期或适用条件未查明，请核对起算事件和日期。");
            var estimate = plan.selected().estimate();
            if (estimate.isPresent() && estimate.get().low() == choice.low() && estimate.get().high() == choice.high()
                    && choice.basis().equals(estimate.get().basis().link().getHost() + " · " + estimate.get().basis().finding())
                    && choice.uncertainty().equals(estimate.get().uncertainty()))
                add("选刊表估计依据", estimate.get().basis().link().toString());
            else reminders.add("选刊表没有与首投估计一致的有效概率来源，请核对依据和不确定性。");
            for (var use : JournalPlanner.Use.values()) {
                var policy = candidate.policies().get(use);
                String label = "选刊表政策 · " + switch (use) {
                    case RESEARCH -> "AI 研究";
                    case WRITING -> "AI 写作";
                    case DISCLOSURE -> "AI 披露";
                    case AUTHORSHIP -> "AI 署名";
                    case AUTOMATIC_SUBMISSION -> "AI 代投";
                };
                if (policy == null || policy.rule() == JournalPlanner.Rule.UNKNOWN)
                    reminders.add(label + "未查明，不能推断为允许。");
                if (policy != null) add(label, policy.source().link().toString());
            }
        } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException unavailable) {
            reminders.add("无法将本次首投与选刊表原始页面逐项核对，请在研究助手中复查。");
        }
    }

    private static String range(Estimate value) {
        return value == null ? "无法估计" : value.low() + "% 至 " + value.high() + "%";
    }

    static String render(Stage.Context context, Stage.Answer answer, FirstChoice choice,
                         Estimate prior, Comparison current, boolean replay, int round) {
        var report = new OptimizeStageSearchReport(answer);
        report.citations(answer, current);
        report.registered(context, choice);
        var now = current.estimate();
        var out = new StringBuilder("# 优化估计与检索线索\n\n第 ").append(context.edition())
                .append(" 版 · ").append(replay ? "同版复核" : "实际修订")
                .append(" · 目标 ").append(context.targetPercent()).append("%\n\n")
                .append("对应本轮修订记录 `round-").append(round).append(".json`。\n\n")
                .append(choice == null ? "无首投期刊" : "首投 " + choice.journal() + " · " + choice.route())
                .append("。本稿估计由「").append(range(prior)).append("」变为「").append(range(now))
                .append("」。区间表示主观判断，不构成录用承诺。\n\n");
        if (prior != null && now != null) {
            out.append("下界变化 ").append(now.low() - prior.low()).append(" 个百分点，上界变化 ")
                    .append(now.high() - prior.high()).append(" 个百分点。\n\n");
        }
        if (prior != null) {
            out.append("    上次依据　").append(text(prior.basis()))
                    .append("\n    上次不确定性　").append(text(prior.uncertainty())).append('\n');
        }
        out.append("    修订影响　").append(text(current.impact()))
                .append("\n    评估说明　").append(text(current.assessment())).append('\n');
        if (now == null) {
            report.reminders.add("本轮没有可靠的本稿概率，不能据此认定达标。");
        } else {
            out.append("    本稿依据　").append(text(now.basis()))
                    .append("\n    不确定性　").append(text(now.uncertainty())).append('\n');
        }
        if (current.closure() != null) {
            out.append("    主线收束依据　").append(text(current.closure().reason()))
                    .append("\n    剩余风险　").append(text(current.closure().risks())).append('\n');
        }
        out.append("\n## 引用页面对照\n\n忽略查询参数与片段。匹配仅说明本轮检索元数据列出该页面，不能证实政策、论文结论或估计。")
                .append("未匹配也不能断定未检索。\n\n");
        if (!report.links.isEmpty()) {
            out.append("| 资料 | 公开页面 | 本轮检索元数据 |\n| --- | --- | --- |\n");
            for (var link : report.links) {
                var number = report.pages.get(link.page());
                out.append("| ").append(link.kind()).append(" | `").append(link.page()).append("` | ")
                        .append(number == null ? "待核对" : "检索页 " + number).append(" |\n");
                if (number == null) report.reminders.add("请核对表中未匹配页面的原文与适用范围。");
            }
        }
        out.append("\n## 本轮回传页面\n\n");
        if (report.pages.isEmpty()) out.append("无可用回传。\n");
        report.pages.forEach((page, index) -> out.append("- 检索页 ").append(index).append("　`").append(page).append("`\n"));
        out.append("\n## 风险与后续核对\n\n");
        if (report.reminders.isEmpty()) out.append("请复查政策生效日期、稿型和比对样本的可比性。\n");
        report.reminders.forEach(note -> out.append("- ").append(note).append('\n'));
        return out.toString();
    }
}
