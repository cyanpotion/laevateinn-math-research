package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicQueue.Entry;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.StudioQueueEditor.parse;
import static com.xenoamess.cyan_potion.laevateinn.StudioQueueEditor.template;
import static org.junit.jupiter.api.Assertions.*;

class StudioQueueEditorTest {
    private final Card first = new Card("drawn", "Rainbow cycles", "Question", "Graph theory", "Synthetic notes",
            "B", false, false, "", "", "", "", "batch");
    private final Card second = new Card("manual", "Integer sets", "Question", "", "手录",
            "待评", true, false, "", "", "", "", "");
    private final Card third = new Card("third", "Random maps", "Question", "", "Example",
            "A", false, false, "", "", "", "", "batch");
    private final Map<String, Card> cards = Map.of(first.id(), first, second.id(), second, third.id(), third);
    private final List<Entry> entries = List.of(Entry.of(first, 70), Entry.of(second, 63), Entry.of(third, 90));

    @Test void initialFormIsLosslessAndUsesOneCommentedLinePerCard() {
        String text = template(entries, cards);
        assertTrue(text.contains("1=  # 当前 70% · 抽取 · B · Rainbow cycles · 出处 Synthetic notes"));
        assertTrue(text.contains("手录 X · 待评 · Integer sets"));
        assertEquals(entries, parse(entries, cards, text.replace("\n", "\r\n")));
        assertEquals(List.of(), parse(List.of(), cards, template(List.of(), cards)));
        assertEquals(List.of(Entry.of(first, 81), Entry.of(second, 0), Entry.of(third, 81)),
                parse(entries, cards, text.replace("统一目标=", "统一目标=81%").replace("2=  #", "2=0 #")));
    }

    @Test void originalNumbersAndFingerprintsSurviveReorderingRemovalAndIndividualOverrides() {
        var result = parse(entries, cards, "3=100 ％\n1=  # 2=1\n统一目标=0%\n");
        assertEquals(List.of(Entry.of(third, 100), Entry.of(first, 0)), result);
        assertThrows(UnsupportedOperationException.class, result::clear);
        assertEquals(List.of(entries.get(1), entries.get(0)), parse(entries, cards, "2=\n1="));
        assertEquals(List.of(Entry.of(first, 70), Entry.of(second, 100)),
                parse(entries, cards, "统一目标=100\n1=70\n2="));
    }

    @Test void clearRequiresTheExactStandaloneConfirmation() {
        for (String invalid : List.of("", "\n", "确认", "# 确认清空", "统一目标=80", "确认清空\n1=2",
                "1=2\n确认清空", "确认清空 # 注释", "统一目标=\n# 1=90")) {
            assertThrows(IllegalArgumentException.class, () -> parse(entries, cards, invalid));
        }
        assertEquals(List.of(), parse(entries, Map.of(), " 确认清空\r\n"));
    }

    @Test void noDuplicateOrExternalCardAndNoPartiallyParsedPercentages() {
        assertThrows(IllegalArgumentException.class, () -> parse(entries, cards, null));
        for (String invalid : List.of("1=1\n1=1", "统一目标=\n统一目标=70\n1=", "0=1", "01=1", "4=80",
                "1", "1==70", "1=-1", "1=101%", "1=70.5", "1=70%%", "1=%", "1=7 0", "1=07",
                "1=0x10", "1=70\u20282=1", "1= # item\u20292=", "1= #\u202E", "1=+5", "1=10000000000000", "drawn=1", "新增=40", "统一目标=101\n1=70")) {
            assertThrows(IllegalArgumentException.class, () -> parse(entries, cards, invalid));
        }
        assertThrows(IllegalArgumentException.class, () -> parse(entries.subList(0, 1), cards, "2=70"));
        assertThrows(IllegalArgumentException.class, () -> parse(entries, cards, "1=2#" + "x".repeat(524288)));
    }

    @Test void aLargeGeneratedFormRemainsEditableThroughItsLastFiveDigitNumber() {
        var pool = new java.util.LinkedHashMap<String, Card>();
        for (int i = 1; i <= 10_001; i++) {
            String id = "card-" + i;
            pool.put(id, new Card(id, "📏".repeat(40), "Question", "", "📏".repeat(20),
                    "A", false, false, "", "", "", "", "batch"));
        }
        var all = pool.values().stream().map(c -> Entry.of(c, 70)).toList();
        String text = template(all, pool);
        assertTrue(text.length() > 512 * 1024);
        assertEquals(all, parse(all, pool, text.replace("\n", "\r\n")));
        assertEquals(List.of(Entry.of(pool.get("card-10001"), 9), all.getFirst()), parse(all, pool, "10001=9\n1="));
        for (String bad : List.of("10002=7", "10001=5\n10001=6", "01001=0", "2147483648=1", "１0001=9")) {
            assertThrows(IllegalArgumentException.class, () -> parse(all, pool, bad));
        }
    }

    @Test void reappraisalMustBeRemovedBeforeRejoiningEvenForTheSameTitleAndGrade() {
        Card revised = changed(false, "", "next-batch");
        var current = Map.of(first.id(), revised, second.id(), second);
        String text = template(entries, current);
        assertTrue(text.contains("已复评"));
        assertTrue(text.contains("缺失"));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> parse(entries, current, "1=\n2=")).getMessage().contains("重新加入"));
        assertThrows(IllegalArgumentException.class, () -> parse(entries, current, "3="));
        assertEquals(List.of(entries.get(1)), parse(entries, current, "2="));
        var discarded = Map.of(first.id(), changed(true, "", first.batchId()));
        assertTrue(template(entries, discarded).contains("垃圾桶"));
        assertThrows(IllegalArgumentException.class, () -> parse(entries, discarded, "1="));
    }

    @Test void openedPapersKeepTheirTargetsEvenIfTheUniversalGoalChanges() {
        Card opened = changed(false, "paper", first.batchId());
        var current = Map.of(first.id(), opened, second.id(), second, third.id(), third);
        var text = template(entries, current);
        assertTrue(text.contains("已开题"));
        assertEquals(entries, parse(entries, current, text));
        var result = parse(entries, current, "统一目标=12\n2=\n1=");
        assertEquals(List.of(Entry.of(second, 12), entries.getFirst()), result);
        assertEquals(List.of(entries.getFirst()), parse(entries, current, "1=70%"));
        assertThrows(IllegalArgumentException.class, () -> parse(entries, current, "1=71"));
        assertEquals(List.of(entries.get(1)), parse(entries, current, "2="));
    }

    private Card changed(boolean trashed, String paper, String batch) {
        return new Card(first.id(), first.title(), first.question(), first.field(), first.source(), first.grade(),
                first.manual(), trashed, paper, first.evidence(), first.reason(), first.condition(), batch);
    }

    @Test void multilineTitlesAndAttributionsCannotCreateInstructionsOrSplitCodePoints() {
        var card = new Card("unsafe", "A\r\n2=90\n确认清空\u202E\u0000" + "📏".repeat(5000), "Question",
                "", "a#\n统一目标=3\u2029\u2028\u0085", "D", false, false, "", "", "", "", "batch");
        var current = Map.of(card.id(), card);
        var selection = List.of(Entry.of(card, 44));
        String text = template(selection, current);
        assertTrue(text.length() < 500);
        assertEquals(1, text.lines().filter(s -> s.startsWith("1=")).count());
        assertFalse(text.contains("2=90"));
        assertFalse(text.contains("统一目标=3"));
        assertTrue(text.contains("📏…"));
        assertFalse(text.codePoints().anyMatch(c -> c != '\n' && (Character.isISOControl(c)
                || Character.getType(c) == Character.FORMAT || Character.getType(c) == Character.SURROGATE
                || Character.getType(c) == Character.LINE_SEPARATOR || Character.getType(c) == Character.PARAGRAPH_SEPARATOR)));
        assertEquals(selection, parse(selection, current, text));
    }
}
