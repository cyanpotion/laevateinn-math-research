package com.xenoamess.cyan_potion.laevateinn.prior;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook.LocalTopic;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/** Compares archived wording and opening questions. The shelf is read in one bounded pass. */
final class PriorShelf {
    private static final int LIMIT = 500;
    private static final int THRESHOLD = 45;
    private static final int SHOWN = 8;

    private PriorShelf() { }

    private static final List<String> FIELDS = List.of("笔记标题", "书架题名", "题卡问题", "笔记摘要");

    // A directory scan can return several copies of one permanent paper ID.
    private static final class PaperMatch {
        boolean incomplete;
        boolean titleOnly = true;
        boolean comparedAbstract;
        Hit best;
    }

    private record Hit(String title, int left, int right, PriorSimilarity.Match match) {
        int points() { return match.points(); }

        String explanation() {
            return "本篇" + FIELDS.get(left) + " ↔ 对方" + FIELDS.get(right) + "  ·  "
                    + (match.mainTitle() ? "按主标题比较，副标题另核  ·  " : "")
                    + (match.commonTerms() == 0 ? "仅有拼写片段相似" : "共有 " + match.commonTerms() + " 个主题词或汉字词组");
        }
    }

    static String report(Notebook notebook, String id, int edition) throws IOException {
        var paper = notebook.store().open(id);
        var draft = notebook.draft(id, edition);
        String manuscript = draft.map(Notebook.Draft::title).orElse("");
        String question = notebook.origin(id).map(c -> c.question()).orElse("");
        var current = new LocalTopic(id, paper.title(), question, manuscript, false,
                draft.map(Notebook.Draft::abstractText).orElse(""));
        return compare(current, notebook.localTopics(LIMIT + 1));
    }

    static String compare(LocalTopic current, List<LocalTopic> rows) throws IOException {
        var papers = new LinkedHashMap<String, PaperMatch>();
        int directories = 0;
        var query = keys(current);
        var abstractTerms = PriorSimilarity.abstractTerms(prefix(current.abstractText()));
        for (LocalTopic other : rows.subList(0, Math.min(LIMIT, rows.size()))) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("前作比对已中断");
            if (other.id().equals(current.id())) continue;
            directories++;
            var paper = papers.computeIfAbsent(other.id(), ignored -> new PaperMatch());
            paper.incomplete |= other.incomplete();
            paper.titleOnly &= other.manuscriptTitle().isBlank() && other.question().isBlank()
                    && other.abstractText().isBlank();
            var candidate = keys(other);
            Hit best = paper.best;
            for (int i = 0; i < query.size(); i++) {
                for (int j = 0; j < candidate.size(); j++) {
                    var match = PriorSimilarity.compare(query.get(i), candidate.get(j));
                    if (match.points() >= THRESHOLD && (best == null || match.points() > best.points()
                            || match.points() == best.points() && match.commonTerms() > best.match().commonTerms())) {
                        best = new Hit(other.title(), i, j, match);
                    }
                }
            }
            if (!abstractTerms.isEmpty() && !other.abstractText().isBlank()) {
                var terms = PriorSimilarity.abstractTerms(prefix(other.abstractText()));
                if (!terms.isEmpty()) paper.comparedAbstract = true;
                var match = PriorSimilarity.compare(abstractTerms, terms);
                if (match.commonTerms() >= 2 && match.points() >= THRESHOLD
                        && (best == null || match.points() > best.points())) {
                    best = new Hit(other.title(), 3, 3, match);
                }
            }
            paper.best = best;
        }
        var hits = new ArrayList<Hit>();
        int incomplete = 0, lacking = 0, abstracts = 0;
        for (var paper : papers.values()) {
            if (paper.incomplete) incomplete++;
            if (paper.titleOnly) lacking++;
            if (paper.comparedAbstract) abstracts++;
            if (paper.best != null) hits.add(paper.best);
        }
        hits.sort(Comparator.comparingInt(Hit::points).reversed().thenComparing(Hit::title));
        var out = new StringBuilder("本机书架  ·  排除本篇后比对 ").append(papers.size()).append(" 项，近似线索 ")
                .append(hits.size()).append(" 项。");
        if (rows.size() > LIMIT) out.append("\n本次只检查书架前 ").append(LIMIT).append(" 项，超出部分未检查。");
        if (directories > papers.size()) out.append("\n同一论文编号有多个副本，按篇计数并保留最高分线索。请核对工作副本。");
        if (incomplete > 0) out.append("\n有 ").append(incomplete).append(" 项材料损坏、缺失或超出读取限额。");
        if (lacking > 0) out.append("\n有 ").append(lacking).append(" 项仅用书架题名比对。");
        if (current.manuscriptTitle().isBlank()) out.append("\n本篇没有可提取的笔记标题。");
        if (current.question().isBlank()) out.append("\n本篇没有关联题卡问题。");
        if (abstractTerms.isEmpty()) out.append("\n本版没有可比对的明确摘要。");
        else out.append("\n另比对 ").append(abstracts).append(" 份笔记摘要，至少共有两个主题词或汉字词组才列为线索。");
        for (Hit hit : hits.stream().limit(SHOWN).toList()) {
            out.append("\n").append(hit.left() == 3 ? "摘要" : hit.left() == 2 || hit.right() == 2 ? "问题" : "题名")
                    .append("接近度 ").append(hit.points()).append(" / 100  ·  ")
                    .append(PriorComparison.summary(hit.title())).append("\n").append(hit.explanation());
        }
        if (hits.size() > SHOWN) out.append("\n仅显示前 ").append(SHOWN).append(" 项，请继续核对书架。");
        return out.append("\n比对本版和其他论文最新笔记的标题、摘要、书架题名及题卡问题，各取前 1024 字符。")
                .append("\n合并常见别名和词形后取最接近的一组字段。仅有通用修饰词相同不计分。")
                .append("达到 ").append(THRESHOLD).append(" 分提示复查，分数只反映措辞。")
                .append("\n未比对全文、其他历史版及未识别目录。别名有限，公式、同构改写和同义表述可能漏检。")
                .toString();
    }

    private static List<PriorSimilarity.Field> keys(LocalTopic topic) {
        return List.of(PriorSimilarity.title(prefix(topic.manuscriptTitle())), PriorSimilarity.title(prefix(topic.title())),
                new PriorSimilarity.Field(PriorSimilarity.features(prefix(topic.question())), Set.of()));
    }

    private static String prefix(String text) {
        return text.length() <= 1024 ? text : text.substring(0, text.offsetByCodePoints(0,
                Math.min(1024, text.codePointCount(0, text.length()))));
    }
}
