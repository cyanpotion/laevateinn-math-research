package com.xenoamess.cyan_potion.laevateinn.story;

import com.xenoamess.cyan_potion.laevateinn.story.StoryBook.Chapter;
import com.xenoamess.cyan_potion.laevateinn.story.StoryBook.Choice;
import com.xenoamess.cyan_potion.laevateinn.story.StoryBook.Page;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

final class StoryBookTest {
    @Test void savedChapterIdsKeepTheirOrderAndThresholds() {
        assertEquals(List.of("clean", "date", "lecture", "draft", "proofs", "letter", "slips", "bookmarks", "ending"),
                StoryBook.chapters().stream().map(Chapter::id).toList());
        assertEquals(List.of(0, 0, 3, 10, 30, 30, 50, 100, 100),
                StoryBook.chapters().stream().map(Chapter::threshold).toList());
        assertEquals(List.of("sugar", "notes", "gate"), StoryBook.moments().stream().map(Chapter::id).toList());
        assertEquals(List.of(0, 3, 10), StoryBook.moments().stream().map(Chapter::threshold).toList());
        assertEquals("今天，我们研究什么？", StoryBook.chapters().getLast().pages().getLast().text());
    }

    @Test void everyReplyFitsTheCaptionAndReturnsToACommonPage() {
        for (var chapter : Stream.concat(StoryBook.chapters().stream(), StoryBook.moments().stream()).toList()) {
            fits(chapter.title(), 13);
            assertFalse(chapter.pages().isEmpty());
            assertTrue(chapter.pages().getLast().choices().isEmpty(), chapter.id());
            int branches = 0;
            for (Page page : chapter.pages()) {
                assertTrue(Set.of("你", "莱雯婷").contains(page.speaker()));
                fits(page.text(), 64);
                var choices = page.choices();
                if (choices.isEmpty()) continue;
                branches++;
                assertTrue(choices.size() == 2 || choices.size() == 3);
                assertEquals(choices.size(), choices.stream().map(Choice::label).distinct().count());
                assertEquals(choices.size(), choices.stream().map(Choice::reply).distinct().count());
                for (Choice choice : choices) {
                    fits(choice.label(), 16);
                    fits(choice.reply(), 64);
                }
            }
            if (chapter.id().equals("ending")) assertEquals(0, branches);
            else assertTrue(branches > 0, chapter.id());
        }
    }

    private static void fits(String caption, int limit) {
        assertFalse(caption.isBlank());
        assertTrue(caption.codePointCount(0, caption.length()) <= limit, caption);
        assertFalse(caption.chars().anyMatch(c -> Character.isISOControl(c) || c == 0xfffd));
    }

    @Test void replaysCannotAlterTheScriptOrOtherReadersChoices() {
        var choices = new ArrayList<>(List.of(new Choice("问题", "回复")));
        var page = new Page("你", "提问", choices);
        var pages = new ArrayList<>(List.of(page));
        var chapter = new Chapter("test", "标题", 0, pages);
        choices.clear();
        pages.clear();
        assertEquals("回复", chapter.pages().getFirst().choices().getFirst().reply());
        assertThrows(UnsupportedOperationException.class, StoryBook.chapters()::clear);
        assertThrows(UnsupportedOperationException.class, StoryBook.moments()::clear);
        assertThrows(UnsupportedOperationException.class, chapter.pages()::clear);
        assertThrows(UnsupportedOperationException.class, page.choices()::clear);
    }

    @Test void envelopeDialogueAgreesWithBothDrawingRulesForEveryFirstPath() {
        var pages = StoryBook.chapters().stream().filter(c -> c.id().equals("slips")).findFirst().orElseThrow().pages();
        String reply = pages.stream().flatMap(p -> p.choices().stream())
                .filter(c -> c.label().contains("放回")).findFirst().orElseThrow().reply();
        String explanation = pages.stream().map(Page::text).filter(t -> t.contains("不放回")).findFirst().orElseThrow();
        // Encode each undirected path by the two leaves whose incident edges it traverses.
        var paths = List.of("AB", "AC", "AD", "BC", "BD", "CD");
        for (String first : paths) {
            long hits = paths.stream().filter(other -> other.chars().anyMatch(c -> first.indexOf(c) >= 0)).count();
            assertTrue(reply.contains(hits + "/" + paths.size()));
            assertTrue(explanation.contains((hits - 1) + "/" + (paths.size() - 1)));
        }
        String problem = StoryBook.question();
        fits(problem, 180);
        for (String condition : List.of("n 个顶点", "直径为 d", "最大度不超过 Δ", "1 ≤ k ≤ d", "至少有两条",
                "无向直径路径", "等概率不放回", "至少共用 k 条边", "最小值")) {
            assertTrue(problem.contains(condition), condition);
        }
    }
}
