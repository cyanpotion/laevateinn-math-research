package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioDeskEntries.Entry;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;
import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** The saved desk conversation for one export. Never consult a live channel or a topic by title. */
final class ProjectTimeline {
    private ProjectTimeline() {}

    static String render(Notebook book, Path profile, Path collection, String paperId, ResearchRun run)
            throws IOException {
        if (!run.id().equals(paperId) || !book.collection().equals(StudioDeskTimes.absolute(collection))) {
            throw new IOException("论文、研究进度与论文集合不符。");
        }
        var times = StudioDeskTimes.read(profile, collection, paperId);
        try (var activity = new StudioDeskActivity(profile, collection, paperId)) {
            if (activity.failed()) throw new IOException("无法核对本篇研究进度记录。");
            String result = book.readPaper(paperId, (source, kind, saved, origin) -> {
                if (saved.filter(run::equals).isEmpty() || origin.isEmpty()) return null;
                var paper = source.paper();
                var card = origin.get();
                var rows = StudioDeskEntries.build(paper, run, card, card.question(), times, "");
                return markdown(paper.title(), run, activity.merge(rows), times, activity.times());
            });
            if (result == null) throw new IOException("本篇研究记录已变化，请重新导出。");
            return result;
        }
    }

    private static String markdown(String title, ResearchRun run, List<Entry> rows,
                                   Map<String, Instant> times, Map<String, Instant> activityTimes) {
        var out = new StringBuilder("# 研究对话与进度\n\n");
        block(out, visible(title));
        out.append("第 ").append(run.step()).append(" 步 · ").append(StudioResources.status(run, false))
                .append(" · 第 ").append(run.group()).append(" 组 · 累计 ").append(run.total()).append(" 轮\n\n");
        if (run.pending() != null) {
            out.append("**本轮未决** · ").append(StudioResources.reservation(run, false)).append("\n\n");
        }
        out.append("以下按研究桌顺序列出已保存的记录。莱雯婷的回复保留记录中的完整可见文字，部分轮次只保存了摘要。")
                .append("插话和进度的时间以 UTC 表示。\n\n");

        int number = 0;
        for (var row : rows) {
            out.append("## ").append(++number).append(" · ").append(row.title());
            if (!row.player() && row.id().startsWith("reply:")) {
                int index = Integer.parseInt(row.id().substring("reply:".length()));
                var attempt = run.history().get(index).attempt();
                if (attempt != null) out.append(" · 第 ").append(attempt.group()).append(" 组 · 第 ")
                        .append(attempt.number()).append(" 轮");
            }
            if (row.version() > 0) out.append(" · 第 ").append(row.version()).append(" 版");
            Instant stamp = (row.player() ? times : activityTimes).get(row.id());
            out.append(" · ").append(stamp == null ? "时间未记录" : stamp.toString()).append("\n\n");
            if (!row.player() && row.id().startsWith("event:")) {
                int index = Integer.parseInt(row.id().substring("event:".length()));
                var event = run.history().get(index);
                // Automatic and manual group extensions share the same journal action.
                if (event.action() == ResearchRun.Action.EXTEND) {
                    block(out, "本组已达上限，续至第 " + (event.group() + 1) + " 组。");
                    continue;
                }
                // Old checkpoints can contain text without a corroborating quote. Keep it
                // with its result, never as a doctor's message or delivery acknowledgement.
                var report = event.report();
                if (report != null && !report.localRetryOnly() && !report.reply().isBlank()
                        && (report.quote().isBlank() || !report.reply().contains(report.quote()))) {
                    out.append("工作流留存文本（未判读）\n\n");
                    block(out, visible(report.reply()));
                }
            }
            block(out, row.text());
        }
        if (!run.gaps().isEmpty()) {
            out.append("## 当前待核事项\n\n");
            var remaining = new LinkedHashSet<>(run.gaps());
            for (var row : rows) remaining.remove(row.text());
            if (remaining.isEmpty()) out.append("待核内容已列在上文。\n");
            else for (String gap : remaining) block(out, visible(gap));
        }
        return out.toString();
    }

    // These fields do not pass through StudioDeskEntries. Apply the same disclosure rules.
    private static String visible(String text) {
        try {
            OutboundMaterial.check(text, true);
            return ResponsesClient.publicProgress(text).orElse("（私人信息已隐藏）");
        } catch (IOException privateText) {
            return "（私人信息已隐藏）";
        }
    }

    // Preserve multiline text literally, including any Markdown fences in a reply.
    private static void block(StringBuilder out, String text) {
        int longest = 2, current = 0;
        for (int i = 0; i < text.length(); i++) {
            current = text.charAt(i) == '~' ? current + 1 : 0;
            longest = Math.max(longest, current);
        }
        String fence = "~".repeat(longest + 1);
        out.append(fence).append("text\n").append(text);
        if (!text.endsWith("\n")) out.append('\n');
        out.append(fence).append("\n\n");
    }
}
