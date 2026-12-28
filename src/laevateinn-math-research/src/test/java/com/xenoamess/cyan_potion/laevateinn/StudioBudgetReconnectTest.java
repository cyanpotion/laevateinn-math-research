package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot.Unavailable;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Outcome;
import com.xenoamess.cyan_potion.laevateinn.budget.ResearchBudget.Usage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class StudioBudgetReconnectTest {
    @TempDir Path profile;
    private final UUID owner = UUID.randomUUID(), first = UUID.randomUUID();
    private final Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);

    @Test void explicitLinksSurviveInterleavingToolBoundariesAndReopening() throws Exception {
        var room = new StudioBudget(profile, clock);
        try (var posts = new StudioToolPosts(room.begin(owner, "paper", 4, false, "model", first), () -> true, true)) {
            var second = posts.reconnect(false);
            var pending = BudgetLog.load(profile).receipts().getLast();
            assertEquals(first, pending.reconnectOf());
            assertEquals(new Usage(Outcome.UNKNOWN, -1, -1), pending.usage());
            try (var other = room.begin(owner, "other", 4, false, "model", UUID.randomUUID())) {
                other.finish(Outcome.UNKNOWN);
            }
            var third = posts.reconnect(false);
            posts.beforeTool(6, 5);
            var toolResult = posts.next();
            var retry = posts.reconnect(true);
            posts.finish(new Usage(Outcome.COMPLETED, 12, 8));
            var rows = BudgetLog.load(profile).receipts();
            assertEquals(6, rows.size());
            assertNull(rows.getFirst().reconnectOf());
            assertNull(rows.get(1).reconnectOf());
            assertEquals("other", rows.get(1).request().paper());
            assertEquals(pending, rows.get(2));
            assertEquals(second, rows.get(3).reconnectOf());
            assertEquals(third.toString(), rows.get(3).request().requestId());
            assertEquals(new Usage(Outcome.COMPLETED, 6, 5), rows.get(3).usage());
            assertNull(rows.get(4).reconnectOf());
            assertEquals(Outcome.FAILED, rows.get(4).usage().outcome());
            assertEquals(toolResult, rows.get(5).reconnectOf());
            assertEquals(retry.toString(), rows.get(5).request().requestId());
        }
        var saved = BudgetLog.load(profile);
        var reopened = new StudioBudget(profile, clock);
        var report = reopened.report("paper");
        assertTrue(report.contains("第 2 笔 · 第 1 笔的重连"));
        assertTrue(report.contains("第 3 笔 · 第 2 笔的重连"));
        assertTrue(report.contains("第 5 笔 · 第 4 笔的重连"));
        assertTrue(report.contains("已报 18，3 次未知"));
        assertTrue(report.contains("已报 13，3 次未知"));
        assertFalse(report.contains(first.toString()));
        assertFalse(report.contains(owner.toString()));
        assertThrows(IOException.class, () -> reopened.begin(owner, "paper", 4, false, "model", first));
        assertEquals(saved, BudgetLog.load(profile));
        reopened.save("paper", reopened.template("paper").replace("本篇累计请求=不限", "本篇累计请求=5"));
        assertEquals(saved.receipts(), BudgetLog.load(profile).receipts());
        assertThrows(IOException.class, () -> reopened.begin(owner, "paper", 4, false, "model", UUID.randomUUID()));
    }

    @Test void deniedReconnectDoesNotLinkALaterIndependentRequest() throws Exception {
        var room = new StudioBudget(profile, clock);
        room.save("paper", room.template("paper").replace("本篇累计请求=不限", "本篇累计请求=1"));
        try (var posts = new StudioToolPosts(room.begin(owner, "paper", 4, false, "model", first), () -> true, false)) {
            assertThrows(Unavailable.class, () -> posts.reconnect(false));
            assertEquals(0, posts.reconnects());
        }
        assertEquals(1, BudgetLog.load(profile).receipts().size());
        room.save("paper", room.template("paper").replace("本篇累计请求=1", "本篇累计请求=2"));
        try (var fresh = room.begin(owner, "paper", 4, false, "model", UUID.randomUUID())) {
            fresh.finish(Outcome.COMPLETED);
        }
        var rows = BudgetLog.load(profile).receipts();
        assertEquals(2, rows.size());
        assertEquals(new Usage(Outcome.UNKNOWN, -1, -1), rows.getFirst().usage());
        assertNull(rows.getLast().reconnectOf());
    }

    @Test void aReplacedCheckpointCannotTurnAnOldTicketIntoANewAuthorization() throws Exception {
        var original = new StudioBudget(profile, clock);
        var ticket = original.begin(owner, "paper", 4, false, "model", first);
        ticket.finish(Outcome.UNKNOWN);
        var other = new StudioBudget(profile, clock);
        other.save("paper", other.template("paper").replace("本篇累计请求=不限", "本篇累计请求=10"));
        var before = BudgetLog.load(profile);
        assertThrows(IOException.class, () -> ticket.reconnect(UUID.randomUUID()));
        assertEquals(before, BudgetLog.load(profile));
    }
}
