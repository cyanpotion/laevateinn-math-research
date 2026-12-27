package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicQueue.Entry;
import org.junit.jupiter.api.Test;

import javax.swing.text.PlainDocument;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.StudioQueueEditor.parse;
import static org.junit.jupiter.api.Assertions.*;

final class StudioQueueEditorInputTest {
    private final Card first = new Card("one", "甲", "Question", "", "手录",
            "待评", true, false, "", "", "", "", "");
    private final Card second = new Card("two", "乙", "Question", "", "手录",
            "待评", true, false, "", "", "", "", "");
    private final List<Entry> entries = List.of(Entry.of(first, 70), Entry.of(second, 80));
    private final Map<String, Card> cards = Map.of(first.id(), first, second.id(), second);

    @Test void aCarriageReturnWithinOneEditorLineCannotActivateCommentedInstructions() throws Exception {
        var document = new PlainDocument();
        document.insertString(0, "1= # 本行备注\r统一目标=100", null);
        assertEquals(1, document.getDefaultRootElement().getElementCount());
        String text = document.getText(0, document.getLength());
        assertThrows(IllegalArgumentException.class, () -> parse(entries, cards, text));
        assertThrows(IllegalArgumentException.class, () -> parse(entries, cards, "1=0\r2=10"));
    }

    @Test void mixedLineEndingsAndChinesePercentSignsPreserveOrderAndGoalBoundaries() {
        assertEquals(List.of(Entry.of(second, 100), Entry.of(first, 0)),
                parse(entries, cards, "统一目标=100％\r\n2=\t# 保留第二张\n1=0 ％\r\n"));
    }

    @Test void goalsAndCardNumbersRequireAsciiDigitsWithoutHiddenCharacters() {
        for (String row : List.of("1=七十", "1=７０％", "1=7０%", "一=70", "１=70", "1\u200b=70",
                "\ufeff1=70", "1\u2060=70", "1\ufe0f=70", "1=7\u200d0", "统一目标=一百")) {
            assertThrows(IllegalArgumentException.class, () -> parse(entries, cards, "2=90\n" + row), row);
        }
    }
}
