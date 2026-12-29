package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class StudioReviewPagingTest {
    @ParameterizedTest @ValueSource(ints = {11, 13})
    void tenthReadCanBeCorrectedOnlyWithRoomForBothTheContinuationAndCoordinator(
            int limit, @TempDir Path profile) throws Exception {
        var room = new StudioBudget(profile);
        room.save("paper", room.template("paper").replace("本篇累计请求=不限", "本篇累计请求=" + limit));
        var tools = ResearchTools.reviewEvidence(Map.of("pages.txt", "0123456789"), () -> true);
        var ticket = room.begin(UUID.randomUUID(), "paper", 5, true, true, "model", UUID.randomUUID());
        var page = JsonNodeFactory.instance.objectNode().put("path", "pages.txt").put("length", 1);
        try (var posts = new StudioToolPosts(ticket, () -> true, tools)) {
            for (int i = 0; i < 9; i++) {
                posts.beforeTool(i + 1, 1);
                assertEquals(i + "\n[next offset=" + (i + 1) + "]",
                        tools.call("read-" + i, "read_evidence", page.put("offset", i)));
                posts.next();
            }
            if (limit == 11) {
                assertTrue(assertThrows(Unavailable.class, () -> posts.beforeTool(10, 1)).budgetLimited());
                assertThrows(Unavailable.class, posts::next);
            } else {
                posts.beforeTool(10, 1);
                var completed = BudgetLog.load(profile).receipts();
                assertEquals(10, completed.size());
                assertEquals(new Usage(Outcome.COMPLETED, 10, 1), completed.getLast().usage());
                assertTrue(tools.call("past-end", "read_evidence", page.put("offset", 11))
                        .contains("Retry with an offset from 0 to 9"));
                posts.next();
                posts.beforeTool(11, 1);
                assertEquals("9", tools.call("corrected", "read_evidence", page.put("offset", 9)));
                posts.next();
                posts.finish(new Usage(Outcome.COMPLETED, 12, 1));
            }
        }
        var receipts = BudgetLog.load(profile).receipts();
        assertEquals(limit - 1, receipts.size());
        for (int i = 0; i < receipts.size(); i++) {
            assertEquals(new Usage(Outcome.COMPLETED, i + 1, 1), receipts.get(i).usage());
            assertNull(receipts.get(i).reconnectOf());
        }
    }
}
