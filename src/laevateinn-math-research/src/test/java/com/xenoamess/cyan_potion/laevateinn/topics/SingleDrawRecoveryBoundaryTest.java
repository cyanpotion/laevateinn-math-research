package com.xenoamess.cyan_potion.laevateinn.topics;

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

    @Test void onlyOneNewConsentCanReplaceAnUnconfirmedSingleSearchAtTheGroupLimit() throws IOException {
        var first = reopen(true);
        var stopped = first.run(first.preview(), ignored -> {});
        assertTrue(stopped.message().contains("本轮未确认"), stopped::message);
        assertEquals(1, stopped.batch().deficit());
        var file = profile.resolve("topics/pool.json");
        assertNotNull(firstReservation, "The first attempt must be reserved before dispatch");
        assertArrayEquals(firstReservation, Files.readAllBytes(file));
        assertTrue(new TopicPool(profile, RULES).latestReveal().isEmpty());

        var denied = reopen(false);
        var warning = denied.preview();
        assertTrue(warning.contains("可能已送达"));
        assertTrue(warning.contains("确认后将新发检索请求"));
        assertTrue(warning.contains("第 2 组，第 1 次"));
        assertTrue(warning.contains("最多再检索 1 次"));
        assertTrue(denied.run(warning, ignored -> {}).message().contains("账号或授权已变化"));
        var stale = reopen(true);
        assertThrows(IOException.class, () -> stale.run(first.preview(), ignored -> {}));

        var retry = reopen(true);
        var otherWindow = reopen(true);
        assertEquals(warning, retry.preview());
        assertEquals(warning, otherWindow.preview());
        assertEquals(List.of(first.preview()), sent);
        assertArrayEquals(firstReservation, Files.readAllBytes(file));

        var complete = retry.run(retry.preview(), ignored -> {});
        assertEquals(stopped.batch().id(), complete.batch().id());
        assertEquals(0, complete.batch().deficit(), complete::message);
        assertEquals(1, complete.batch().cards().size());
        byte[] saved = Files.readAllBytes(file);
        assertThrows(IOException.class, () -> retry.run(retry.preview(), ignored -> {}));
        assertThrows(IOException.class, () -> otherWindow.run(otherWindow.preview(), ignored -> {}));

        var pool = new TopicPool(profile, RULES);
        assertEquals(1, pool.batches().size());
        assertEquals(complete.batch(), pool.latestReveal().orElseThrow());
        assertEquals(complete.batch().cards(), pool.cards());
        assertTrue(reopen(true).preview().startsWith("新批次"));
        assertEquals(List.of(first.preview(), retry.preview()), sent);
        assertArrayEquals(saved, Files.readAllBytes(file));
    }
}
