package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft.Declaration;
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
        var statement = ": (2 : Nat) + 2 = " + (valid ? 4 : 5);
        return check(tools, "Test arithmetic.", new Declaration("Trial.sum", statement, "rfl"));
    }

    private LocalProofVerifier.Outcome check(Path tools, String sentence, Declaration item) throws Exception {
        LeanToolchains.lock(root, System.getProperty("laevateinn.test.nativeVersion", "4.37.1"));
        var draft = ProofDraft.assemble(List.of(item.target()), JSON.valueToTree(List.of(item)));
        for (var file : draft.files().entrySet()) {
            Files.write(root.resolve(file.getKey()), file.getValue());
        }
        var text = sentence.getBytes(UTF_8);
        var claims = JSON.writeValueAsBytes(Map.of("claims", List.of(Map.of("id", "A", "target", item.target()))));
        Files.write(Files.createDirectories(root.resolve("manuscript")).resolve("main.tex"), text);
        Files.write(Files.createDirectories(root.resolve("research")).resolve("claims.json"), claims);
        String header = "theorem " + item.target() + " " + item.statement();
        var inventory = new Formalization.Inventory("edition", "session", sha256(claims),
                Map.of("main.tex", sha256(text)), true, List.of(),
                List.of(new Formalization.Claim("A", item.target(), sha256(header.getBytes(UTF_8)), true)));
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
        String target = JSON.readTree(outcome.inventoryBytes()).at("/claims/0/target").textValue();
        assertFalse(log.toString().contains(target) || log.toString().contains("PRIVATE"));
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
        assertTrue(report.startsWith("本版清单含 2 项声明。"), report);
        assertFalse(report.contains("已核定"));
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
        var names = List.of("leanVersion", "lakeVersion", "solution", "challenge", "audit", "exportChallenge",
                "exportSolution", "replay", "compare");
        assertEquals(names.size(), steps.size());
        for (int i = 0; i < steps.size(); i++) {
            JsonNode item = steps.get(i);
            assertEquals(names.get(i), item.get("name").textValue());
            assertTrue(item.get("elapsedMillis").longValue() >= 0);
            assertEquals(0, item.get("exitCode").intValue());
            assertEquals("", item.get("diagnostics").textValue());
            assertFalse(item.get("timedOut").booleanValue());
            boolean compiled = List.of("challenge", "solution").contains(item.get("name").textValue());
            assertEquals(compiled, item.get("oleanSha256").textValue().matches("[0-9a-f]{64}"));
        }
        var original = (ObjectNode) JSON.readTree(attempt.replayBytes());
        var historical = original.deepCopy();
        for (JsonNode step : historical.at("/nativeAudit/commands")) ((ObjectNode) step).remove("diagnostics");
        assertTrue(Formalization.verify(root, "edition", "session", attempt.inventoryBytes(),
                JSON.writeValueAsBytes(historical)).passed());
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
        assertSolutionRejected(attempt);
        String error = audit(attempt).at("/commands/2/diagnostics").textValue();
        assertTrue(error.contains("Solution.lean:2:") && error.contains("error:") && error.contains("rfl"));
        assertFalse(error.contains(root.toString()) || error.contains("sorryAx"));
    }

    private static void assertSolutionRejected(LocalProofVerifier.Outcome attempt) throws Exception {
        assertTrue(attempt.result().inventoryVerified());
        assertFalse(attempt.result().passed());
        var log = audit(attempt);
        var steps = log.get("commands");
        assertEquals(3, steps.size());
        assertEquals("leanVersion", steps.get(0).get("name").textValue());
        assertEquals("lakeVersion", steps.get(1).get("name").textValue());
        assertEquals("solution", steps.get(2).get("name").textValue());
        assertNotEquals(0, steps.get(2).get("exitCode").intValue());
        assertTrue(attempt.result().report().contains("最后一条退出码"));
        assertTrue(log.get("failure").asText().contains("（solution）"));
        assertTrue(JSON.readValue(attempt.replayBytes(), Formalization.Replay.class).runs().isEmpty());
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    void explicitAppendFailsTheCountRewriteButSimplificationPassesBothChecks() throws Exception {
        var tools = Path.of(System.getProperty("laevateinn.test.nativeLean"));
        String text = "A list split around a missing entry has a nonzero count of missing entries.";
        String statement = "(w u v : List (Option Bool)) (h : w = List.append u (List.cons Option.none v))"
                + " : ¬ List.count Option.none w = 0";
        // In Lean 4.37.1 the rewrite pattern uses ++ and misses the explicit List.append.
        var failed = check(tools, text, new Declaration("Path.noMark", statement, "rw [h, List.count_append]\nsimp"));
        assertSolutionRejected(failed);

        var fixed = check(tools, text, new Declaration("Path.noMark", statement, "simp [h]"));
        assertArrayEquals(failed.inventoryBytes(), fixed.inventoryBytes());
        assertTrue(fixed.result().passed(), fixed.result()::report);
        assertEquals(9, audit(fixed).get("commands").size());
        var replay = JSON.readValue(fixed.replayBytes(), Formalization.Replay.class);
        assertEquals(List.of(Formalization.Tool.LEAN, Formalization.Tool.COMPARATOR),
                replay.runs().stream().map(Formalization.Run::tool).toList());
        for (var run : replay.runs()) {
            assertEquals("Path.noMark", run.targets().getFirst().target());
            assertEquals(List.of("propext"), run.targets().getFirst().axioms());
        }
        var report = Formalization.verify(root, "edition", "session", fixed.inventoryBytes(), fixed.replayBytes());
        assertTrue(report.passed(), report::report);
        assertTrue(report.both().contains("A"));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    void splitRewriteNeedsTheSameAppendNotation() throws Exception {
        var tools = Path.of(System.getProperty("laevateinn.test.nativeLean"));
        String text = "Cutting at any index and joining the two parts recovers the list.";
        String statement = "(w : List Bool) (i : Nat) : List.append (List.take i w) (List.drop i w) = w";
        String name = "Cut.reconstruct";
        var failed = check(tools, text, new Declaration(name, statement, "rw [List.take_append_drop]"));
        assertSolutionRejected(failed);

        assertTrue(ProofDraft.instructions().contains("先用 List.append_eq 改写"));
        var fixed = check(tools, text, new Declaration(name, statement, "rw [List.append_eq, List.take_append_drop]"));
        assertFixed(failed, fixed);
    }

    private void assertFixed(LocalProofVerifier.Outcome failed, LocalProofVerifier.Outcome fixed) throws Exception {
        assertArrayEquals(failed.inventoryBytes(), fixed.inventoryBytes());
        assertTrue(fixed.result().passed(), fixed.result()::report);
        var replay = Formalization.verify(root, "edition", "session", fixed.inventoryBytes(), fixed.replayBytes());
        assertTrue(replay.passed(), replay::report);
        assertTrue(replay.both().contains("A"));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    void countingPositionsRequiresRelatingTwoDifferentLists() throws Exception {
        var tools = Path.of(System.getProperty("laevateinn.test.nativeLean"));
        String text = "One base choice plus the red indices has size one plus the number of red steps.";
        String statement = "(p : List (Option Bool)) : List.length"
                + " (List.cons Option.none (List.map Option.some (List.filter"
                + " (fun j : Nat => BEq.beq (List.getD p j Option.none) (Option.some true))"
                + " (List.range (List.length p))))) = 1 + List.count (Option.some true) p";
        String name = "Cut.weightChoices";
        String incomplete = "rw [List.count_eq_countP, List.countP_eq_length_filter]\nsimp [Nat.add_comm]";
        var failed = check(tools, text, new Declaration(name, statement, incomplete));
        assertSolutionRejected(failed);

        String proof = """
                induction p with
                | nil => rfl
                | cons b t ih =>
                  rw [List.count_cons, ← Nat.add_assoc, ← ih]
                  simp
                  rw [← List.countP_eq_length_filter, ← List.countP_eq_length_filter]
                  simp [List.range_succ_eq_map, List.countP_map, Function.comp_def, List.countP_cons, Nat.add_comm, Nat.add_left_comm]""";
        var fixed = check(tools, text, new Declaration(name, statement, proof));
        assertFixed(failed, fixed);
    }
}
