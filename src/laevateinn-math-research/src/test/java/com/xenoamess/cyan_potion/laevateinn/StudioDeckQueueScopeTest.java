package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicQueue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static org.junit.jupiter.api.Assertions.*;

final class StudioDeckQueueScopeTest {
    @TempDir Path home;

    private static void press(ResearchSession room, String... ids) {
        for (String id : ids) {
            assertTrue(room.execute("press", JSON.createObjectNode().put("id", id)).path("ok").asBoolean(), id);
        }
    }

    private static void filter(ResearchSession room, String keyword) {
        assertTrue(room.execute("filter_topics", JSON.createObjectNode().put("conditions", "关键词=" + keyword))
                .path("ok").asBoolean());
    }

    private static void cannotAddAll(ResearchSession room) {
        var state = room.state();
        assertTrue(state.required("poolQueueOpen").asBoolean());
        assertFalse(state.required("controls").valueStream().anyMatch(c -> c.path("id").asText().equals("queue_add_all")));
        assertThrows(IllegalArgumentException.class, () -> press(room, "queue_add_all"));
    }

    private List<String> saved(ResearchSession room) throws IOException {
        var queue = new TopicQueue(home.resolve("profile"), room.collection);
        return queue.read().entries().stream().map(TopicQueue.Entry::cardId).toList();
    }

    @Test void deckAddsEveryFilteredPageInOrderAndSingleCardKeepsItsOwnScope() throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            var pool = room.notebook.topics();
            pool.add("局外题", "五个球放进三个抽屉有多少种方法？");
            var extra = pool.add("补充题", "六人围坐有多少种排法？");
            var expected = new ArrayList<String>();
            for (int i = 1; i <= 8; i++) {
                expected.addFirst(pool.add("路径专题 " + i, "在路径中选出 " + i + " 个点有几种方法？").id());
            }
            press(room, "pool", "deck_row_0");
            filter(room, "补充题");
            press(room, "deck_open", "deck_tab_pool");
            filter(room, "路径专题");
            press(room, "deck_next", "queue_open", "queue_add_all");
            assertEquals(expected, saved(room));
            cannotAddAll(room);
            press(room, "queue_back");
            var state = room.state();
            assertEquals(2, state.required("deckPage").asInt());
            assertEquals(8, state.required("deckCount").asInt());
            assertEquals(1, state.required("cards").asInt());

            press(room, "deck_row_0");
            filter(room, "补充题");
            press(room, "queue_open", "queue_add_all");
            expected.add(extra.id());
            assertEquals(expected, saved(room));
            cannotAddAll(room);
            assertEquals(0, room.state().required("papers").asInt());
        }
    }

    @Test void trashAndUnclaimedCardsNeverEnableBulkAddition() throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            var pool = room.notebook.topics();
            var batch = pool.accept(1, "图论", List.of(), """
                    {"cutoff":"2026-01-01","candidates":[
                      {"title":"排除待核","question":"路径覆盖有几种？","field":"图论","overlap":"uncertain"},
                      {"title":"排除废牌","question":"环上染色有几种？","field":"图论","overlap":"duplicate"}
                    ]}
                    """);
            assertEquals(List.of("待核", "F"), batch.discards().stream().map(Card::grade).toList());
            pool.trash(pool.add("排除垃圾桶", "如何分拆正整数？").id());
            var keep = pool.add("合格手录", "正方形网格里有几个矩形？");
            press(room, "pool");
            for (var tab : List.of("trash", "pending", "f")) {
                press(room, "deck_tab_" + tab);
                assertEquals(1, room.state().required("deckCount").asInt());
                press(room, "queue_open");
                cannotAddAll(room);
                press(room, "queue_back");
            }
            press(room, "deck_tab_all");
            filter(room, "排除");
            assertEquals(3, room.state().required("deckCount").asInt());
            press(room, "queue_open");
            cannotAddAll(room);
            assertTrue(saved(room).isEmpty());
            press(room, "queue_back", "deck_clear", "queue_open", "queue_add_all");
            assertEquals(List.of(keep.id()), saved(room));
            cannotAddAll(room);
        }
    }

    @Test void changedMatchesAreRecheckedWithoutAddingNewRowsUntilRefresh() throws Exception {
        try (var room = new ResearchSession(home, home.resolve("profile"), false)) {
            var pool = room.notebook.topics();
            var old = pool.add("树的边数", "一棵树有多少条边？");
            pool.add("图着色", "圈有几种着色？");
            press(room, "pool");
            filter(room, "树");
            press(room, "queue_open");
            pool.trash(old.id());
            press(room, "queue_add_all");
            assertTrue(saved(room).isEmpty());
            cannotAddAll(room);

            var fresh = pool.add("树的叶子", "满足条件的叶子有多少个？");
            cannotAddAll(room);
            press(room, "queue_refresh", "queue_add_all");
            assertEquals(List.of(fresh.id()), saved(room));
            cannotAddAll(room);
        }
    }
}
