package com.xenoamess.cyan_potion.laevateinn.topics;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SingleDrawRecoveryBoundaryTest {
    private static final Path RULES = Path.of("math_research_public");
    private static final String REPLY = """
            {"cutoff":"2026-01-01","candidates":[{
              "title":"Tree centres","question":"Which trees have two centres?","field":"图论",
              "source":"https://example.invalid/trees","evidence":"第 2 节","overlap":"clear",
              "points":[4,4,4,4,4,4,4,4],"confidence":"中","decision":"未入选",
              "reason":"需复核","condition":"核对推广"
            },{
              "title":"Tree leaves","question":"Which trees have three leaves?","field":"图论",
              "source":"https://example.invalid/leaves","evidence":"第 3 节","overlap":"clear",
              "points":[4,4,4,4,4,4,4,4],"confidence":"中","decision":"未入选",
              "reason":"需复核","condition":"核对推广"
            }]}
            """;

    @TempDir Path profile;
    private final UUID owner = UUID.randomUUID();
    private final List<String> sent = new ArrayList<>();
    private byte[] firstReservation;

    private TopicDraw reopen(boolean authorized) throws IOException {
        return new TopicDraw(new TopicPool(profile, RULES), owner, profile.resolve("shelf"),
                1, "树的中心", Map.of(), List::of, () -> authorized, request -> {
                    sent.add(request);
                    if (sent.size() == 1) {
                        firstReservation = Files.readAllBytes(profile.resolve("topics/pool.json"));
                        throw new IOException("Lost the first response");
                    }
                    return REPLY;
                }, 1);
    }

    @Test void lostSingleSearchNeedsANewIdAndFreshConsentThenKeepsBothEligibleCards() throws IOException {
        var first = reopen(true);
        var stopped = first.run(first.preview(), ignored -> {});
        assertTrue(stopped.message().contains("本轮未确认"), stopped::message);
        assertTrue(first.preview().contains("请求编号 " + stopped.batch().id()));
        assertEquals(1, stopped.batch().deficit());
        var file = profile.resolve("topics/pool.json");
        assertNotNull(firstReservation, "The first attempt must be reserved before dispatch");
        assertArrayEquals(firstReservation, Files.readAllBytes(file));
        assertTrue(new TopicPool(profile, RULES).latestReveal().isEmpty());

        var denied = reopen(false);
        var warning = denied.preview();
        assertTrue(warning.contains("可能已送达"));
        assertTrue(warning.contains("目标 1 张"));
        assertTrue(warning.contains("仅发起 1 次检索"));
        assertFalse(warning.contains("续组"));
        assertTrue(denied.run(warning, ignored -> {}).message().contains("账号或授权已变化"));
        var stale = reopen(true);
        assertThrows(IOException.class, () -> stale.run(first.preview(), ignored -> {}));

        var retry = reopen(true);
        var otherWindow = reopen(true);
        assertNotEquals(warning, retry.preview());
        assertNotEquals(retry.preview(), otherWindow.preview());
        assertTrue(retry.preview().contains("可能已送达"));
        assertTrue(otherWindow.preview().contains("可能已送达"));
        assertEquals(List.of(first.preview()), sent);
        assertArrayEquals(firstReservation, Files.readAllBytes(file));

        var complete = retry.run(retry.preview(), ignored -> {});
        assertNotEquals(stopped.batch().id(), complete.batch().id());
        assertTrue(retry.preview().contains("请求编号 " + complete.batch().id()));
        assertEquals(0, complete.batch().deficit(), complete::message);
        assertEquals(2, complete.batch().registered());
        assertEquals(1, complete.batch().target());
        assertEquals(List.of("Tree centres", "Tree leaves"),
                complete.batch().cards().stream().map(TopicPool.Card::title).toList());
        assertEquals("实际收录 2 张。", complete.message());
        assertTrue(complete.batch().issues().isEmpty());
        byte[] saved = Files.readAllBytes(file);
        var json = new JsonMapper();
        var firstRecord = json.readTree(firstReservation).path("draws").elements().next();
        var records = json.readTree(saved).path("draws");
        assertEquals(2, records.size());
        assertTrue(records.properties().stream().anyMatch(entry -> entry.getValue().equals(firstRecord)));
        assertTrue(records.properties().stream().map(Map.Entry::getValue).anyMatch(checkpoint ->
                checkpoint.path("id").asText().equals(complete.batch().id())
                        && checkpoint.path("turns").size() == 1
                        && checkpoint.path("turns").get(0).path("batch").asText().equals(complete.batch().id())));
        assertThrows(IOException.class, () -> retry.run(retry.preview(), ignored -> {}));
        assertThrows(IOException.class, () -> otherWindow.run(otherWindow.preview(), ignored -> {}));

        var pool = new TopicPool(profile, RULES);
        assertEquals(1, pool.batches().size());
        assertEquals(complete.batch(), pool.latestReveal().orElseThrow());
        assertEquals(complete.batch().cards(), pool.cards());
        assertFalse(reopen(true).preview().contains("可能已送达"));
        assertEquals(List.of(first.preview(), retry.preview()), sent);
        assertArrayEquals(saved, Files.readAllBytes(file));
    }
}
