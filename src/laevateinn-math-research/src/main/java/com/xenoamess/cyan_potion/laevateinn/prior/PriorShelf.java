package com.xenoamess.cyan_potion.laevateinn.prior;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook.LocalTopic;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/** Compares archived wording and opening questions. The shelf is read in one bounded pass. */
final class PriorShelf {
    private static final int LIMIT = 500;
    private static final int THRESHOLD = 45;
    private static final int SHOWN = 8;

    private PriorShelf() { }

    private record Hit(String title, String field, int points) { }

    static String report(Notebook notebook, String id, int edition) throws IOException {
        var paper = notebook.store().open(id);
        String manuscript = notebook.draft(id, edition).map(Notebook.Draft::title).orElse("");
        String question = notebook.origin(id).map(c -> c.question()).orElse("");
        var current = new LocalTopic(id, paper.title(), question, manuscript, false);
        return compare(current, notebook.localTopics(LIMIT + 1));
    }

    static String compare(LocalTopic current, List<LocalTopic> rows) throws IOException {
        var hits = new ArrayList<Hit>();
        int checked = 0, incomplete = 0, lacking = 0;
        var query = keys(current);
        for (LocalTopic other : rows.subList(0, Math.min(LIMIT, rows.size()))) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("前作比对已中断");
            if (other.id().equals(current.id())) continue;
            checked++;
            if (other.incomplete()) incomplete++;
            if (other.manuscriptTitle().isBlank() && other.question().isBlank()) lacking++;
            var candidate = keys(other);
            int best = 0;
            String field = "";
            for (int i = 0; i < query.size(); i++) {
                for (int j = 0; j < candidate.size(); j++) {
                    int score = PriorSimilarity.overlap(query.get(i), candidate.get(j));
                    if (score > best) {
                        best = score;
                        field = i == 2 || j == 2 ? "问题" : "题名";
                    }
                }
            }
            if (best >= THRESHOLD) hits.add(new Hit(other.title(), field, best));
        }
        hits.sort(Comparator.comparingInt(Hit::points).reversed().thenComparing(Hit::title));
        var out = new StringBuilder("本机书架  ·  排除本篇后比对 ").append(checked).append(" 项，近似线索 ")
                .append(hits.size()).append(" 项。");
        if (rows.size() > LIMIT) out.append("\n本次只检查书架前 ").append(LIMIT).append(" 项，超出部分未检查。");
        if (incomplete > 0) out.append("\n有 ").append(incomplete).append(" 项材料损坏、缺失或超出读取限额。");
        if (lacking > 0) out.append("\n有 ").append(lacking).append(" 项仅用书架题名比对。");
        if (current.manuscriptTitle().isBlank()) out.append("\n本篇没有可提取的笔记标题。");
        if (current.question().isBlank()) out.append("\n本篇没有关联题卡问题。");
        for (Hit hit : hits.stream().limit(SHOWN).toList()) {
            out.append("\n").append(hit.field()).append("接近度 ").append(hit.points()).append(" / 100  ·  ")
                    .append(PriorComparison.summary(hit.title()));
        }
        if (hits.size() > SHOWN) out.append("\n仅显示前 ").append(SHOWN).append(" 项，请继续核对书架。");
        return out.append("\n比对本版和其他论文最新笔记的标题、书架题名及题卡问题，各取前 1024 字符。")
                .append("达到 ").append(THRESHOLD).append(" 分提示复查，分数只反映措辞。")
                .append("\n未比对全文、其他历史版及未识别目录。别名有限，公式、同构改写和同义表述可能漏检。")
                .toString();
    }

    private static List<Set<String>> keys(LocalTopic topic) {
        return List.of(topic.manuscriptTitle(), topic.title(), topic.question()).stream()
                .map(text -> text.length() <= 1024 ? text : text.substring(0, text.offsetByCodePoints(0,
                        Math.min(1024, text.codePointCount(0, text.length())))))
                .map(PriorSimilarity::features).toList();
    }
}
