package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.StageHistory;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Action;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Hold;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun.Status;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Read-only supplement for papers predating the project archive. Never enumerate profiles or history files. */
final class ProjectStageHistory {
    private static final Pattern FENCE = Pattern.compile("~{3,}");

    private ProjectStageHistory() {}

    static String render(Path profile, String paperId, ResearchRun run) throws IOException {
        return render(profile, paperId, run, Map.of()).markdown();
    }

    record Channel(int step, String mode) {}
    record Supplement(String markdown, boolean hasHistory) {
        @Override public String toString() { return "Project history[private]"; }
    }

    static Supplement render(Path profile, String paperId, ResearchRun run, Map<Channel, Set<UUID>> captured)
            throws IOException {
        if (!run.id().equals(paperId)) throw new IOException("论文与研究进度不符。");
        var owners = new LinkedHashSet<UUID>();
        for (var receipt : BudgetLog.load(profile).receipts()) {
            var request = receipt.request();
            if (paperId.equals(request.paper()) && request.step() > 0 && "coordinator".equals(request.role()))
                owners.add(request.owner().registration());
        }
        UUID current = new StudioConsent(profile).binding(paperId);
        if (current != null) owners.add(current);

        var out = new StringBuilder("""
                # 本篇旧版研究历史

                这里只收录本机仍能按本篇登记或请求记录找回的答复、诊断与复核意见。
                主笔编号只用于区分本文件中的记录。每组按保存顺序排列，组间先后无法核对。
                旧版未保存的原文、工具过程和其他步骤无法从此处补回。

                ## 第 1 步 · 开题

                仅收录已结算且能按当时的稿件、规范与指令核对的重试或受阻答复。不同条件下的轮次分组展示。

                """);
        int before = out.length();
        if (!owners.isEmpty()) openings(out, profile, run, owners, captured);
        boolean found = before != out.length();
        if (!found) missing(out);
        for (int step = 4; step <= 6; step++) {
            out.append("## 第 ").append(step).append(" 步\n\n");
            before = out.length();
            int number = 0;
            for (UUID owner : owners) {
                number++;
                for (var mode : StudioExecution.Mode.values()) {
                    String text = StageHistory.readExcluding(profile, paperId, step, owner.toString(), mode.name(),
                            captured.getOrDefault(new Channel(step, mode.name()), Set.of()));
                    append(out, number, mode, text);
                }
            }
            if (before == out.length()) missing(out);
            else found = true;
        }
        return new Supplement(out.toString(), found);
    }

    private static void missing(StringBuilder out) {
        out.append("未找到本步可核对的历史。请对照本篇研究历程查看已保存的进度。\n\n");
    }

    // Opening.preview verifies all eligible rounds in a scope against the exact instruction and request
    // receipts. Use the last settled prefix of each scope so that later edits do not hide earlier work.
    private record Scope(int generation, int instructions, String revision, String rules) {}
    private record Settlement(int end, Status phase, Hold hold) {}

    private static void openings(StringBuilder out, Path profile, ResearchRun run, Set<UUID> owners,
                                 Map<Channel, Set<UUID>> captured) throws IOException {
        var scopes = new LinkedHashMap<Scope, Settlement>();
        int generation = 0, limit = run.limit();
        Hold hold = Hold.NONE;
        for (int i = 0; i < run.history().size(); i++) {
            var event = run.history().get(i);
            switch (event.action()) {
                case PAUSE -> hold = Hold.PAUSED;
                case STOP -> hold = Hold.STOPPED;
                case RESUME -> hold = Hold.NONE;
                case DERIVE -> {
                    generation++;
                    limit = run.limit();
                }
                case EXTEND -> {
                    if (event.step() == 1) limit = event.nextLimit() == null ? run.limit() : event.nextLimit();
                }
                default -> { }
            }
            if (event.step() != 1 || event.action() != Action.RETRY && event.action() != Action.BLOCK) continue;
            var attempt = event.attempt();
            var receipt = event.instructionReceipt();
            if (attempt == null || attempt.step() != 1 || receipt == null || !receipt.answered()
                    || event.report() == null || !attempt.revision().equals(event.report().revision())) continue;
            var key = new Scope(generation, attempt.instructionCount(), attempt.revision(), attempt.rulesVersion());
            var phase = attempt.number() == limit ? Status.LIMIT
                    : event.action() == Action.BLOCK ? Status.BLOCKED : Status.READY;
            scopes.put(key, new Settlement(i + 1, phase, hold));
        }
        for (var at : scopes.values()) {
            var events = run.history().subList(0, at.end());
            var last = events.getLast();
            ResearchRun settled;
            try {
                settled = new ResearchRun(run.id(), run.limit(), 1, last.group(), last.attempt().number(),
                        at.phase(), at.hold(), null, last.gaps(), events);
            } catch (IllegalArgumentException damaged) {
                throw new IOException("开题进度与已结算的研究记录不符。");
            }
            var attempt = last.attempt();
            int number = 0;
            for (UUID owner : owners) {
                number++;
                for (var mode : StudioExecution.Mode.values()) {
                    var opening = StageHistory.opening(profile, settled, attempt.revision(), attempt.rulesVersion(),
                            owner.toString(), mode.name());
                    append(out, number, mode, opening.previewExcluding(
                            captured.getOrDefault(new Channel(1, mode.name()), Set.of())));
                }
            }
        }
    }

    private static void append(StringBuilder out, int number, StudioExecution.Mode mode, String text) throws IOException {
        if (text.isEmpty()) return;
        // The local attachment check accepts bylines and contact details. Keep the original text verbatim.
        try {
            ChatDocument.text("研究历史", text);
        } catch (IOException unsafe) {
            throw new IOException("研究历史含疑似凭据或无法读取的文字，请核对本机记录。");
        }
        out.append("### 主笔 ").append(number).append(" · ").append(mode.label()).append("\n\n");
        var fences = FENCE.matcher(text);
        int width = 3;
        while (fences.find()) width = Math.max(width, fences.end() - fences.start() + 1);
        String fence = "~".repeat(width);
        out.append(fence).append("text\n").append(text).append(fence).append("\n\n");
    }
}
