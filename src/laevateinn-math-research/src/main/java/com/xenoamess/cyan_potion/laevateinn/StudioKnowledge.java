package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.crosspaper.SearchDesk;
import com.xenoamess.cyan_potion.laevateinn.crosspaper.ShelfResults;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CancellationException;

/** One read-only query over the visible shelf. No paper is opened or selected for the player. */
final class StudioKnowledge {
    private static final String RESULTS = "数学知识库", SOURCE = "知识库来源";
    private static final int X = 265, Y = 122, WIDTH = 394, HEIGHT = 42;
    final StudioKnowledgeFilters filters = new StudioKnowledgeFilters();
    private ShelfResults results;
    private record Visit(ShelfResults.Position position, int page, int dependency) {}
    private final ArrayDeque<Visit> history = new ArrayDeque<>();
    private ShelfResults.Position source;
    private StudioKnowledgeComparison comparison;
    private int returnPage, selected, selectedDependency;

    void clear() {
        filters.clear();
        results = null;
        source = null;
        comparison = null;
        history.clear();
        returnPage = selected = selectedDependency = 0;
    }

    boolean reading(ResearchSession s) {
        return s.screen == ResearchSession.Screen.REPORT && (SOURCE.equals(s.reportTitle) || comparison != null);
    }

    StudioKnowledgeComparison comparison() { return comparison; }

    private boolean current(ResearchSession s) {
        return s.screen == ResearchSession.Screen.REPORT && results != null && results.belongsTo(s.notebook)
                && s.report == results.report() && s.progress.isEmpty();
    }

    void paint(StudioCanvas c, ResearchSession s) {
        if (results == null || !s.progress.isEmpty()) return;
        if (reading(s)) {
            if (source != null && source.hasDependencies())
                c.button("knowledge_links", c.tr("ui.knowledge.viewDependencies"), X, Y, 206, HEIGHT, false, true);
            c.button("knowledge_source", history.isEmpty() ? c.tr("ui.knowledge.backToTheResults") : c.tr("ui.knowledge.backToTheSource"), 492, Y, 166, HEIGHT, false, true);
        } else if (current(s) && results.multiplePapers()) {
            c.button("knowledge_source", c.tr("ui.knowledge.viewSources"), X, Y, 192, HEIGHT, false, true);
            c.button("knowledge_compare", StudioKnowledgeComparison.TITLE, 470, Y, 189, HEIGHT, true, true);
        } else if (current(s)) c.button("knowledge_source", c.tr("ui.knowledge.viewSourcesSelectTheLocation"), X, Y, WIDTH, HEIGHT, false, true);
    }

    void compare(ResearchSession s) {
        if (!current(s) || !results.multiplePapers()) return;
        var shown = results;
        var labels = shown.labels();
        s.picker.open("左栏 · 选择当前目标", labels, selected, X, Y, WIDTH, HEIGHT, left -> {
            if (results != shown || !current(s)) return;
            var others = shown.otherPapers(left);
            s.picker.open("右栏 · 选择另一篇的来源", others.stream().map(labels::get).toList(), 0,
                    X, Y, WIDTH, HEIGHT, choice -> {
                        if (results == shown && current(s)) openComparison(s, left, others.get(choice));
                    });
        });
    }

    private void openComparison(ResearchSession s, int left, int right) {
        var shown = results;
        s.async("正在核对两篇稿件和原文定位…", () -> {
            StudioKnowledgeComparison pair;
            try {
                pair = new StudioKnowledgeComparison(shown.read(left), shown.read(right));
            } catch (IOException | SecurityException | CancellationException unavailable) {
                return () -> {
                    if (results == shown && current(s)) s.message = "来源现不可访问。请核对两篇稿件后重新检索。";
                };
            }
            return () -> {
                if (results != shown || !current(s)) return;
                selected = left;
                returnPage = s.reportPage;
                comparison = pair;
                s.reportTitle = StudioKnowledgeComparison.TITLE;
                s.report = "";
                s.reportPage = 0;
                s.message = "本机只读。点「回到结果」返回原检索页。";
            };
        });
    }

    void links(ResearchSession s) {
        if (!reading(s) || source == null || !s.progress.isEmpty()) return;
        var origin = source;
        var book = s.notebook;
        s.picker.open("依赖哪些结论 · 用于哪些论文", origin.dependencies(), selectedDependency, X, Y, WIDTH, HEIGHT, index -> {
            if (source == origin && s.notebook == book && reading(s)) openSource(s, index, null);
        });
    }

    void choose(ResearchSession s) {
        if (results == null || !s.progress.isEmpty()) return;
        if (reading(s)) {
            if (!history.isEmpty()) openSource(s, selected, history.getFirst());
            else returnToResults(s);
            return;
        }
        if (!current(s)) return;
        var shown = results;
        var book = s.notebook;
        s.picker.open("选择一处查看本机原文", shown.labels(), selected, X, Y, WIDTH, HEIGHT, index -> {
            if (results != shown || s.notebook != book || !current(s)) return;
            openSource(s, index, null);
        });
    }

    private void returnToResults(ResearchSession s) {
        source = null;
        comparison = null;
        history.clear();
        s.report = results.report();
        s.reportTitle = RESULTS;
        s.reportPage = returnPage;
        s.message = "已回到原检索页。可继续核对其他命中位置。";
    }

    private void openSource(ResearchSession s, int index, Visit back) {
        var shown = results;
        var book = s.notebook;
        var origin = source;
        var report = s.report;
        s.async("正在核对来源版本和原文…", () -> {
            ShelfResults.Position next;
            String content;
            try {
                next = back != null ? back.position : origin == null ? shown.position(index) : origin.follow(index);
                content = next.read();
            } catch (IOException | SecurityException | CancellationException unavailable) {
                return () -> {
                    if (results != shown || s.notebook != book || s.report != report) return;
                    if (origin != null) returnToResults(s);
                    s.message = "来源现不可访问。请核对稿件、结论和规范后重新检索。";
                };
            }
            return () -> {
                if (results != shown || s.notebook != book || s.report != report) return;
                if (origin == null) {
                    returnPage = s.reportPage;
                    selected = index;
                } else if (back == null) {
                    history.push(new Visit(origin, s.reportPage, index));
                } else {
                    history.pop();
                }
                source = next;
                selectedDependency = back == null ? 0 : back.dependency;
                s.report = content;
                s.reportTitle = SOURCE;
                s.reportPage = back == null ? 0 : back.page;
                s.message = next.hasDependencies() ? "本机只读。点「查看依赖」核对本次范围内的直接证明关系。"
                        : "本机只读。点「回到结果」继续查阅，点「收起」返回书架。";
            };
        });
    }

    static boolean available(ResearchSession s) {
        return s.progress.isEmpty() && s.papers.stream().anyMatch(paper -> !paper.versions().isEmpty());
    }

    static void open(ResearchSession s) {
        if (s.screen != ResearchSession.Screen.LIBRARY || !available(s)) return;
        var book = s.notebook;
        var visible = List.copyOf(s.papers);
        s.editKnowledge(form -> {
            if (s.notebook != book || !available(s) || !s.papers.equals(visible)) {
                s.message = "书架记录已变化，请重新打开数学知识库。";
                return;
            }
            s.async("正在检索本机书架…", () -> {
                var result = SearchDesk.shelfResults(book, visible, form);
                return () -> {
                    if (s.screen != ResearchSession.Screen.LIBRARY || s.notebook != book) return;
                    if (!s.papers.equals(visible)) {
                        s.message = "书架记录已变化，请重新打开数学知识库。";
                        return;
                    }
                    s.knowledge.clear();
                    if (!result.labels().isEmpty()) s.knowledge.results = result;
                    s.reportFromHere(result.report());
                    s.reportTitle = RESULTS;
                    s.message = s.knowledge.results == null ? "本次仅在本机检索，未保存检索词。"
                            : "点「查看来源」按编号核对原文。未保存检索词。";
                };
            });
        });
    }
}
