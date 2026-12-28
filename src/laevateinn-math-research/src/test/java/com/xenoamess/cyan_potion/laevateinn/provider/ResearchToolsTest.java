package com.xenoamess.cyan_potion.laevateinn.provider;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ResearchToolsTest {
    private static final JsonMapper JSON = new JsonMapper();

    private static ResearchTools.Definition shell() {
        return new ResearchTools.Definition("run_shell", "Run in this copy.",
                JSON.createObjectNode().put("type", "object"));
    }

    @Test void registeredNamesAndSchemasAreNotControlledByTheModel() {
        var spec = JSON.createObjectNode().put("type", "object");
        var tool = new ResearchTools.Definition("run_shell", "Private input", spec);
        spec.removeAll();
        ((ObjectNode) tool.inputSchema()).removeAll();
        assertEquals("object", tool.inputSchema().path("type").asText());
        assertFalse(tool.toString().contains("Private input"));
        assertThrows(IllegalArgumentException.class, () -> new ResearchTools(List.of(tool, shell()), (_, _) -> ""));
        var tools = new ResearchTools(List.of(tool), (_, _) -> fail("unapproved call"));
        assertThrows(UnsupportedOperationException.class, () -> tools.definitions().clear());
        assertThrows(IOException.class, () -> tools.call("a", "other", spec));
        assertThrows(IOException.class, () -> tools.call("a", "run_shell", JSON.createArrayNode()));
        assertThrows(IOException.class, () -> tools.call("", "run_shell", spec));
    }

    @Test void duplicateInFlightAndFailedCallsNeverRerunTheCommand() throws Exception {
        var entered = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var tools = new ResearchTools(List.of(shell()), (name, args) -> {
            calls.incrementAndGet();
            entered.countDown();
            if (!finish.await(10, TimeUnit.SECONDS)) throw new AssertionError();
            throw new IOException();
        });
        var args = JSON.createObjectNode();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = pool.submit(() -> assertThrows(IOException.class, () -> tools.call("a", "run_shell", args)));
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                assertThrows(IOException.class, () -> tools.call("a", "run_shell", args));
            } finally {
                finish.countDown();
            }
            result.get(10, TimeUnit.SECONDS);
            assertThrows(IOException.class, () -> tools.call("a", "run_shell", args));
            assertEquals(1, calls.get());
        }
        var other = new ResearchTools(List.of(shell()), (_, _) -> "separate");
        assertEquals("separate", other.call("a", "run_shell", args));
    }
}
