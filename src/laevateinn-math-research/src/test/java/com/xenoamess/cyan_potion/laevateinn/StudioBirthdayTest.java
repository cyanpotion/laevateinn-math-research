package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.story.StoryBook.Choice;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class StudioBirthdayTest {
    @Test void firstBirthdayOffersThreeWaysToShareTheFifthStrawberry() {
        var insert = StudioBirthday.PAGE;
        assertEquals("birthday", insert.id());
        assertEquals("最后一颗草莓", insert.title());
        assertEquals(0, insert.threshold());
        var pages = insert.pages();
        var questions = pages.stream().filter(page -> !page.choices().isEmpty()).toList();
        assertEquals(1, questions.size());
        var question = questions.getFirst();
        assertEquals("莱雯婷", question.speaker());
        assertEquals("……这个条件，你刚才怎么不说？", question.text());
        var choices = question.choices();
        assertEquals(List.of("第五颗留给寿星", "一人一半", "让她来分"), choices.stream().map(Choice::label).toList());
        assertEquals(3, choices.stream().map(Choice::reply).distinct().count());
        assertTrue(choices.getFirst().reply().endsWith("你看。现在就可以平分了。"));
        assertTrue(pages.getLast().choices().isEmpty());
    }

    @Test void pagesAndRepliesFitTheNotebook() {
        for (var page : StudioBirthday.PAGE.pages()) {
            assertTrue(Set.of("你", "莱雯婷").contains(page.speaker()));
            fits(page.text(), 64);
            for (var choice : page.choices()) {
                fits(choice.label(), 16);
                fits(choice.reply(), 64);
            }
        }
    }

    private static void fits(String text, int limit) {
        assertFalse(text.isBlank());
        assertTrue(text.codePointCount(0, text.length()) <= limit, text);
        assertFalse(text.codePoints().anyMatch(c -> Character.isISOControl(c) || c == 0xfffd));
    }
}
