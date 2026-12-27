package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.crosspaper.SearchDesk;

/** One read-only query over the visible shelf. No paper is opened or selected for the player. */
final class StudioKnowledge {
    private StudioKnowledge() {}

    static boolean available(ResearchSession s) {
        return s.progress.isEmpty() && s.papers.stream().anyMatch(paper -> !paper.versions().isEmpty());
    }

    static void open(ResearchSession s) {
        if (s.screen != ResearchSession.Screen.LIBRARY || !available(s)) return;
        var book = s.notebook;
        var visible = s.papers;
        s.edit("数学知识库  ·  确认后只在本机检索当前书架", SearchDesk.shelfTemplate(), form -> {
            if (!available(s) || !s.papers.equals(visible)) {
                s.message = "书架记录已变化，请重新打开数学知识库。";
                return;
            }
            s.async("正在检索本机书架…", () -> {
                String result = SearchDesk.searchShelf(book, visible, form);
                return () -> {
                    if (s.screen != ResearchSession.Screen.LIBRARY || s.notebook != book) return;
                    if (!s.papers.equals(visible)) {
                        s.message = "书架记录已变化，请重新打开数学知识库。";
                        return;
                    }
                    s.reportFromHere(result);
                    s.reportTitle = "数学知识库";
                    s.message = "请按题名、版本和命中位置核对原稿。未保存检索词。";
                };
            });
        });
    }
}
