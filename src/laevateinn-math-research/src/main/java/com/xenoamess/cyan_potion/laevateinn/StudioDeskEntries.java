package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Event;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;

import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.format;
import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

/** Local desk conversation projected from a single immutable paper checkpoint, in journal order. */
final class StudioDeskEntries {
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("MM-dd HH:mm")
            .withZone(ZoneId.systemDefault());
    private static final String HIDDEN = "（私人信息已隐藏）";

    private StudioDeskEntries() { }

    record Entry(String id, int step, int version, String title, String time, String text, boolean player,
                 String replyId) {
        Entry(String id, int step, int version, String title, String time, String text, boolean player) {
            this(id, step, version, title, time, text, player, "");
        }

        @Override public String toString() { return "Entry[step=" + step + ", version=" + version + "]"; }
    }

    static List<Entry> build(ResearchSession s) {
        return build(s, Set.of());
    }

    static List<Entry> build(ResearchSession s, Set<UUID> delivered) {
        return ReportText.project(s.language, () -> build(s.paper, s.run, s.deskOrigin, s.question, s.deskTimes,
                s.automating() ? s.automationLine() : "", delivered));
    }

    static List<Entry> build(Paper paper, ResearchRun run, Card origin, String question,
                             Map<String, Instant> times, String activity) {
        return build(paper, run, origin, question, times, activity, Set.of());
    }

    static List<Entry> build(Paper paper, ResearchRun run, Card origin, String question,
                             Map<String, Instant> times, String activity, Set<UUID> delivered) {
        if (paper == null || run == null || !paper.id().equals(run.id())) return List.of();
        var entries = new ArrayList<Entry>();
        if (origin == null || run.id().equals(Notebook.paperId(origin))) topic(entries, origin, question);

        var history = run.history();
        boolean referenceChoice = run.awaitingReferenceChoice();
        int referenceVersion = 0;
        String current = run.status() == ResearchRun.Status.PENDING ? StudioResearch.currentActivity(run, activity) : "";
        String waiting = reportText(waitingReason(run, current));
        Set<String> confirmed = run.phase() == ResearchRun.Status.PENDING && !delivered.isEmpty()
                ? delivered.stream().map(UUID::toString).collect(Collectors.toSet()) : Set.of();
        // Screen each answer once even when several messages point to the same reply.
        var replies = new String[history.size()];
        int target = 0;
        for (int i = 0; i < history.size(); i++) {
            if (history.get(i).action() == Action.DERIVE) target = i + 1;
            replies[i] = summary(history.get(i).report());
        }
        var notes = StudioInstructions.notes(run, i -> !replies[i].isEmpty());
        var decisions = new java.util.HashMap<String, ResearchRun.Instruction>();
        var accepted = new java.util.HashMap<String, ResearchRun.Proposal>();
        for (var item : run.instructions()) if (item.reference() != null) decisions.put(item.reference(), item);
        int instruction = 0;
        for (int i = 0; i < history.size(); i++) {
            var event = history.get(i);
            int version = pdf(paper, event);
            String step = step(event.step());
            if (event.action() == Action.INSTRUCT) {
                var note = notes.get(instruction++);
                var message = event.instruction();
                if (message == null) continue;
                Instant stamp = times.get(message.id());
                if (message.kind() == ResearchRun.MessageKind.ANSWER) {
                    String body = message.text();
                    var change = message.proposal();
                    if (change != null) {
                        var choice = decisions.get(message.id());
                        if (choice != null && choice.kind() == ResearchRun.MessageKind.ACCEPT
                                && ResearchRun.changeText(message).equals(choice.text())) accepted.put(choice.id(), change);
                        String label = choice == null ? "变更建议" : choice.kind() == ResearchRun.MessageKind.ACCEPT
                                ? "已确认变更" : "已保留原要求";
                        body += "\n\n" + reportText(label) + " · " + change.scope() + reportText("\n原话　") + change.quote()
                                + "\n" + change.before() + " → " + change.after();
                    }
                    entries.add(new Entry(message.id(), event.step(), version, reportText("莱雯婷") + " · " + step + reportText(" · 对话回复"),
                            "", visible(body), false));
                    continue;
                }
                if (message.kind() != null && !message.message()) {
                    String text = message.text();
                    var change = accepted.get(message.id());
                    if (change != null) {
                        text = format("deskLog.applied", text, "scope", change.scope(), "change", change.after());
                    } else if (message.kind() == ResearchRun.MessageKind.WITHDRAW && "已撤回排队消息".equals(text)
                            || message.kind() == ResearchRun.MessageKind.DISMISS && "保留原研究要求".equals(text)) {
                        text = reportText(text);
                    }
                    entries.add(new Entry(message.id(), event.step(), version, reportText("研究记录 · ") + step,
                            "", visible(text), false));
                    continue;
                }
                // Earlier targets are retained for reading, but their instructions won't be resent.
                boolean canWait = i >= target && (run.pending() == null || run.pending().equals(event.attempt()));
                Set<String> receipts = canWait ? confirmed : Set.of();
                String status = note.delivery(canWait ? waiting : "", receipts);
                String link = "";
                if (message.message()) {
                    var response = decisions.get(message.id());
                    if (response != null && response.kind() == ResearchRun.MessageKind.ANSWER) {
                        status = reportText("已回应");
                        link = response.id();
                    } else if (response != null) status = reportText("已撤回");
                    else if (message.kind() == ResearchRun.MessageKind.QUEUED && canWait)
                        status = reportText("已排队 · 等待下一轮主笔");
                    else if (note.delivered(receipts)) status += reportText(" · 等待答复");
                    else if (!waiting.isEmpty() && canWait) status = reportText("已记录 · ") + waiting + reportText("，等待主笔");
                } else if (note.replyIndex() >= 0) {
                    status += reportText(" · 已回应");
                    link = "reply:" + note.replyIndex();
                }
                entries.add(new Entry(message.id(), event.step(), version, reportText("你 · ") + step + " · " + status,
                        stamp == null ? "" : CLOCK.format(stamp), visible(StudioInstructionMaterials.forDisplay(message.text())), true, link));
                continue;
            }
            if (!replies[i].isEmpty()) {
                String label = event.action() == Action.QUARANTINE ? "莱雯婷 · 旧答复已隔离" : "莱雯婷";
                entries.add(new Entry("reply:" + i, event.step(), version, reportText(label) + " · " + step, "", replies[i], false));
            }
            // Present the final block as the question itself, keeping its PDF link and round number.
            if (referenceChoice && i + 1 == history.size() && ResearchRun.referenceChoice(event)) {
                referenceVersion = version;
                continue;
            }
            String round = event.attempt() == null ? step : round(step, event.group(), event.attempt().number());
            String details = description(run, i);
            if (event.action() == Action.DISPATCH && current.isEmpty() && run.status() == ResearchRun.Status.PENDING
                    && run.pending().equals(event.attempt())) details += reportText("。原请求待核对。");
            entries.add(new Entry("event:" + i, event.step(), version, reportText("研究记录 · ") + round, "", details, false));
        }
        if (run.phase() == ResearchRun.Status.SHELVED) {
            entries.add(new Entry("shelf", 7, 0, reportText("第 7 步 · 本机书架"), "", reportText(run.skipped().isEmpty()
                    ? "本篇论文已上架。" : "本篇论文已上架，人工跳过的步骤仍未核验。"), false));
        } else if (referenceChoice) {
            String reason = run.referenceChoiceReason();
            if (reason.isBlank()) reason = reportText("核验暂时没有进展。");
            reason = StudioDialogue.safe(reason) ? visible(reason) : reportText(HIDDEN);
            String title = round(step(6), run.group(), run.used()) + reportText(" · 引用尚未核实，接下来怎么做？");
            entries.add(new Entry("reference-choice", 6, referenceVersion, title, "",
                    reportText(HIDDEN).equals(reason) ? reportText("核验详情含私人信息，已隐藏。") : reason, false));
        } else if (!current.isEmpty()) {
            entries.add(new Entry("live", run.step(), 0, reportText("当前操作 · ") + step(run.step()), "",
                    visible(current), false));
        }
        return List.copyOf(entries);
    }

    private static String step(int step) {
        return format("deskLog.step", "第 " + step + " 步", "step", step);
    }

    private static String round(String step, int group, int round) {
        return format("deskLog.round", step + " · 第 " + group + " 组 · 第 " + round + " 轮",
                "step", step, "group", group, "round", round);
    }

    // Use the pilot's own progress labels. A step number alone cannot distinguish the two roles.
    private static String waitingReason(ResearchRun run, String current) {
        if (ResearchPilot.awaitingChoice(run)) return "等你选择";
        return switch (run.status()) {
            case PAUSED -> "已暂停";
            case UNKNOWN -> "原请求待核对";
            case BLOCKED -> "当前遇阻";
            case PENDING -> switch (current) {
                case "" -> "原请求待核对";
                case "新版补审 · 独立审稿与检索", "引用盲核 · 独立查证原文", "独立只读复核与公开检索",
                        "独立复核全文、证明和本机执行结果", "独立复核全文引用、盲核与修正结果" -> "独立复核中";
                case "隔离试编解答并核对 Lean 退出码与诊断" -> "本机试编中";
                case "核对结果并保存本篇证据" -> "核对证据中";
                default -> current.startsWith("本机核验第 ") ? "本机核验中" : "";
            };
            default -> "";
        };
    }

    private static void topic(List<Entry> entries, Card card, String question) {
        if (card != null) question = card.question();
        if (question == null || question.isBlank()) return;
        String label = card != null && card.manual() ? "自拟题" : "选题";
        entries.add(new Entry("topic", 0, 0, step(0) + " · " + reportText(label), "", visible(question), false));
        if (card == null) return;
        var evidence = new StringBuilder();
        field(evidence, "来源", card.manual() && "手录".equals(card.source()) ? reportText("手录") : card.source());
        field(evidence, "检索与查重", card.evidence());
        field(evidence, "评级", switch (card.grade()) {
            case "待评", "冻结", "待核" -> reportText(card.grade());
            case null, default -> card.grade();
        });
        field(evidence, "取舍依据", card.reason());
        field(evidence, "复评条件", card.condition());
        if (!evidence.isEmpty()) {
            entries.add(new Entry("topic-evidence", 0, 0, reportText("第 0 步 · 选题依据"), "", evidence.toString(), false));
        }
    }

    private static void field(StringBuilder text, String label, String value) {
        if (value == null || value.isBlank()) return;
        if (!text.isEmpty()) text.append('\n');
        text.append(reportText(label)).append(" · ").append(visible(value));
    }

    private static int pdf(Paper paper, Event event) {
        String revision = event.report() != null ? event.report().revision() : event.proofRevision() != null
                ? event.proofRevision() : event.attempt() != null ? event.attempt().revision() : "";
        int number = StudioTimeline.edition(revision);
        if (number == 0 || number > paper.versions().size()) return 0;
        var version = paper.versions().get(number - 1);
        return version.number() == number && version.pdf().isPresent() ? number : 0;
    }

    private static String description(ResearchRun run, int index) {
        var event = run.history().get(index);
        if (event.action() == Action.UNKNOWN && event.attempt() != null && event.attempt().equals(run.pending())) {
            String cause = StudioReview.interruptionNotice(run);
            return reportText("原请求待核对。") + (cause.isEmpty() ? reportText("没有收到本轮结束回执。") : cause);
        }
        if (index == run.history().size() - 1 && !run.awaitingReferenceChoice() && ResearchPilot.awaitingChoice(run))
            return reportText("已保留当前稿件。请在这里回答莱雯婷的问题，发送后自动继续。");
        String text = StudioTimeline.describe(run.history(), index, 0);
        if (event.action() == Action.QUARANTINE || event.report() == null) return text;
        if (ResearchRun.requiresRevisionProof(event)) text += "\n" + reportText(ResearchRun.REVISION_PROOF_GAP);
        // Sources, locations and arbitrary gap text can contain private data. Only show check labels
        // with exactly one receipt and the same full revision as this round's output.
        var verified = EnumSet.noneOf(StepReport.Check.class);
        var invalid = EnumSet.noneOf(StepReport.Check.class);
        for (var receipt : event.report().receipts()) {
            if (!receipt.revision().equals(event.report().revision()) || !verified.add(receipt.check())) {
                invalid.add(receipt.check());
            }
        }
        verified.removeAll(invalid);
        if (!verified.isEmpty()) text += reportText("\n本版回执 · ") + verified.stream()
                .map(check -> reportText(check.description())).collect(Collectors.joining(reportText("、")));
        if (!invalid.isEmpty()) text += reportText("\n回执重复或版本不符，需重新核对。");
        return text;
    }

    // The pilot journals the public summary with a literal quote. Raw legacy replies, drafts,
    // verifier diagnostics and independent review payloads are never chat messages.
    private static String summary(StepReport report) {
        if (report == null || report.localRetryOnly() || report.quote().isBlank()
                || !report.reply().contains(report.quote())) return "";
        String text = visible(report.reply());
        return reportText(HIDDEN).equals(text) ? "" : text;
    }

    private static String visible(String text) {
        try {
            OutboundMaterial.check(text, true);
            return ResponsesClient.publicProgress(text).orElseGet(() -> reportText(HIDDEN));
        } catch (IOException privateText) {
            return reportText(HIDDEN);
        }
    }
}
