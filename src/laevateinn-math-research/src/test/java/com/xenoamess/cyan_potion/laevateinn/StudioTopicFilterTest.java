package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class StudioTopicFilterTest {
    private static Card card(String id, String title, String grade, boolean manual, String batch, String paper) {
        return new Card(id, title, "Study n=3", "图论", "Trees", grade, manual, false, paper,
                "Lemma 4", "旧题复评 appears in the text", "补充先导实验", batch);
    }

    private static Batch batch(String id, Card... cards) {
        return new Batch(id, 10, "数学", "2026-01-01", cards.length, List.of(cards),
                List.of(), "", Map.of(), Map.of());
    }

    private final Card initial = card("1", "Old wording", "D", false, "first", "");
    private final Card revised = card("1", "New wording", "B", false, "second", "paper");
    private final Card fresh = card("2", "New result", "B", false, "second", "");
    private final Card handwritten = card("3", "Manual", "待评", true, "", "");
    private final Card reassessed = card("4", "Manual reviewed", "B", true, "second", "");
    private final Card frozen = new Card("5", "冻结题", "图", "", "", "冻结", false,
            true, "", "", "", "", "third");
    private final List<Card> visible = List.of(reassessed, fresh, handwritten, revised);
    private final List<Batch> history = List.of(batch("first", initial, card("5", "冻结题", "C", false, "first", "")),
            batch("second", revised, fresh, reassessed), batch("third"));

    @Test void filteringForFSeesOnlyRecoveredCardsInTheCurrentView() {
        var recovered = card("rescued", "待核", "F", false, "first", "");
        var pending = card("pending", "尚未捞回", "F", false, "first", "");
        var started = card("started", "已开题", "F", false, "first", "paper");
        var pool = List.of(fresh, recovered, started);
        var original = new Batch("first", 1, "数学", "2026-01-01", 2, List.of(), List.of("T1 待核", "T2 待核"),
                "", Map.of(), Map.of(), List.of(recovered, pending));
        var filter = StudioTopicFilter.parse("评级=ｆ\n开题=否\n批次=first\n来源=抽取\n复评=否");
        assertTrue(filter.template().contains("评级=F"));
        assertEquals(List.of(recovered), StudioTopicFilter.parse(filter.template()).filter(pool, List.of(original)));
        assertEquals(List.of(started), StudioTopicFilter.parse("评级=F\n开题=是").filter(pool, history));
        var checked = card("rescued", "已复评", "B", false, "second", "");
        var batches = List.of(original, batch("second", checked));
        assertEquals(List.of(checked), StudioTopicFilter.parse("批次=first\n复评=是").filter(List.of(checked), batches));
        assertTrue(StudioTopicFilter.parse("评级=F").filter(List.of(checked), batches).isEmpty());
    }

    @Test void combinesSevenFieldsWithoutChangingTheEditorOrTheCards() {
        var query = StudioTopicFilter.parse("""
                # 如 n=3，保留值内的等号
                关键词=Ｎ=3
                领域= 图论
                评级=b
                来源=手录
                批次=SEC
                复评=是
                开题=否
                """);
        assertTrue(query.active());
        assertEquals("X", reassessed.badge());
        assertEquals(List.of(reassessed), query.filter(visible, history));
        var again = StudioTopicFilter.parse(query.template());
        assertEquals(query.template(), again.template());
        assertEquals(List.of(reassessed), again.filter(visible, history));
        assertEquals(List.of(revised), StudioTopicFilter.parse("开题=是\n来源=抽取").filter(visible, history));
        assertEquals(List.of(handwritten), StudioTopicFilter.parse("评级=待评").filter(visible, history));
        assertTrue(StudioTopicFilter.parse("领域=图").filter(visible, history).isEmpty());
    }

    @Test void reappraisalUsesStableIdsAndDistinctAuditsNotMutableReasonTextOrBadge() {
        assertEquals(List.of(reassessed, revised), StudioTopicFilter.parse("复评=是").filter(visible, history));
        assertEquals(List.of(fresh, handwritten), StudioTopicFilter.parse("复评=否").filter(visible, history));
        assertEquals(List.of(fresh), StudioTopicFilter.parse("复评=否").filter(List.of(fresh),
                List.of(history.get(1), history.get(1))));
        assertEquals(List.of(frozen), StudioTopicFilter.parse("复评=是\n评级=冻结\n批次=third")
                .filter(List.of(frozen), history));
    }

    @Test void historicalBatchUsesCurrentVersionAndRespectsPoolOrTrashSelection() {
        var first = StudioTopicFilter.parse("批次=first");
        assertEquals(List.of(revised), first.filter(visible, history));
        assertSame(revised, first.filter(visible, history).getFirst());
        assertEquals(List.of(frozen), first.filter(List.of(frozen), history));
        assertTrue(StudioTopicFilter.parse("批次=first\n评级=D").filter(visible, history).isEmpty());
        assertTrue(StudioTopicFilter.parse("关键词=old wording").filter(visible, history).isEmpty());
        assertEquals(List.of(reassessed, fresh, revised), StudioTopicFilter.parse("批次=second").filter(visible, history));
        for (String word : List.of("tREes", "LEMMA", "补充先导", "Ｎ=3")) {
            assertEquals(visible, StudioTopicFilter.parse("关键词=" + word).filter(visible, history));
        }
    }

    @Test void emptyRestoresTheWholeCurrentViewAndMalformedFiltersAreRejected() {
        assertFalse(StudioTopicFilter.ALL.active());
        for (String clear : List.of("", "  # 说明\r\n\r\n", "关键词=   \n复评=", StudioTopicFilter.ALL.template())) {
            assertSame(StudioTopicFilter.ALL, StudioTopicFilter.parse(clear));
            assertEquals(visible, StudioTopicFilter.parse(clear).filter(visible, history));
        }
        for (String text : List.of("关键词", "名称=图", "=值", "评级=X", "来源=A", "复评=已评",
                "开题=Y", "批次=\n批次=first", "开题=是\n开题=否")) {
            assertThrows(IllegalArgumentException.class, () -> StudioTopicFilter.parse(text), text);
        }
    }
}
