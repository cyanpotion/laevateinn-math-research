package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class NativeReceiptAuditTest {
    @TempDir Path root;

    private LocalProofVerifier.Outcome check(Path tools, boolean valid) throws Exception {
        LeanToolchains.lock(root, System.getProperty("laevateinn.test.nativeVersion", "4.37.1"));
        var statement = ": (2 : Nat) + 2 = " + (valid ? 4 : 5);
        var rows = JSON.createArrayNode();
        rows.addObject().put("target", "Trial.sum").put("statement", statement).put("proof", "rfl");
        for (var file : ProofDraft.assemble(List.of("Trial.sum"), rows).files().entrySet()) {
            Files.write(root.resolve(file.getKey()), file.getValue());
        }
        var text = "Test arithmetic.".getBytes(UTF_8);
        var claims = "{\"claims\":[{\"id\":\"A\",\"target\":\"Trial.sum\"}]}".getBytes(UTF_8);
        Files.write(Files.createDirectories(root.resolve("manuscript")).resolve("main.tex"), text);
        Files.write(Files.createDirectories(root.resolve("research")).resolve("claims.json"), claims);
        String header = "theorem Trial.sum " + statement;
        var inventory = new Formalization.Inventory("edition", "session", sha256(claims),
                Map.of("main.tex", sha256(text)), true, List.of(),
                List.of(new Formalization.Claim("A", "Trial.sum", sha256(header.getBytes(UTF_8)), true)));
        String previous = System.setProperty(NativeProofReplay.ROOT, tools.toString());
        try {
            return LocalProofVerifier.verify(root, inventory);
        } finally {
            if (previous == null) System.clearProperty(NativeProofReplay.ROOT);
            else System.setProperty(NativeProofReplay.ROOT, previous);
        }
    }

    private static JsonNode audit(LocalProofVerifier.Outcome outcome) throws Exception {
        var log = JSON.readTree(outcome.replayBytes()).path("nativeAudit");
        assertEquals(1, log.path("reviewedDeclarations").asInt());
        assertTrue(log.path("commands").isArray());
        assertFalse(log.toString().contains("Trial.sum") || log.toString().contains("PRIVATE"));
        return log;
    }

    @Test void unavailableToolsDoNotInventCommandsOrDisclosePaths() throws Exception {
        var attempt = check(root.resolve("PRIVATE"), true);
        assertFalse(attempt.result().passed());
        var log = audit(attempt);
        assertTrue(log.get("commands").isEmpty());
        assertTrue(log.get("toolSha256").isEmpty());
        assertFalse(log.get("failure").asText().isBlank());
        assertTrue(JSON.readValue(attempt.replayBytes(), Formalization.Replay.class).runs().isEmpty());
        assertFalse(attempt.result().report().contains("PRIVATE"));
    }

    @Test void aTimeoutIsSeparateFromAnExitStatus() {
        var timed = new NativeLeanProcess.Step("audit", 120010, null, true, "", "");
        var report = new NativeProofReplay.Audit(2, Map.of(), List.of(timed), "timeout").summary();
        assertTrue(report.contains("超时") && report.contains("正常退出 0 条"));
        assertFalse(report.contains("退出码"));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    void successfulNativeAuditAndHistoricalReceiptBothReplay() throws Exception {
        Path tools = Path.of(System.getProperty("laevateinn.test.nativeLean"));
        var attempt = check(tools, true);
        assertTrue(attempt.result().passed(), attempt.result()::report);
        var log = audit(attempt);
        assertEquals(4, log.get("toolSha256").size());
        for (var digest : log.get("toolSha256").properties()) {
            assertEquals(Path.of(digest.getKey()).getFileName().toString(), digest.getKey());
            assertTrue(digest.getValue().asText().matches("[0-9a-f]{64}"));
        }
        assertEquals("", log.get("failure").textValue());
        var steps = log.get("commands");
        assertEquals(9, steps.size());
        for (JsonNode item : steps) {
            assertTrue(item.get("elapsedMillis").longValue() >= 0);
            assertEquals(0, item.get("exitCode").intValue());
            assertFalse(item.get("timedOut").booleanValue());
            boolean compiled = List.of("challenge", "solution").contains(item.get("name").textValue());
            assertEquals(compiled, item.get("oleanSha256").textValue().matches("[0-9a-f]{64}"));
        }
        var original = (ObjectNode) JSON.readTree(attempt.replayBytes());
        var historical = original.deepCopy();
        historical.remove("nativeAudit");
        assertTrue(Formalization.verify(root, "edition", "session", attempt.inventoryBytes(),
                JSON.writeValueAsBytes(historical)).passed());
        original.putArray("runs");
        assertFalse(Formalization.verify(root, "edition", "session", attempt.inventoryBytes(),
                JSON.writeValueAsBytes(original)).passed());
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    void unsuccessfulAuditRetainsOnlyAttemptedCommandsAndNoProofVerdict() throws Exception {
        var attempt = check(Path.of(System.getProperty("laevateinn.test.nativeLean")), false);
        assertFalse(attempt.result().passed());
        var log = audit(attempt);
        var steps = log.get("commands");
        assertEquals(3, steps.size());
        assertEquals("audit", steps.get(2).get("name").textValue());
        assertNotEquals(0, steps.get(2).get("exitCode").intValue());
        assertTrue(attempt.result().report().contains("最后一条退出码"));
        assertTrue(log.get("failure").asText().contains("（audit）"));
        assertTrue(JSON.readValue(attempt.replayBytes(), Formalization.Replay.class).runs().isEmpty());
    }
}
