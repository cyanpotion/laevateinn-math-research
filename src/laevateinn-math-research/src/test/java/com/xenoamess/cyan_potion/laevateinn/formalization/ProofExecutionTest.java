package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier.Outcome;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofDraft.Declaration;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class ProofExecutionTest {
    @TempDir Path root;
    private Formalization.Inventory inventory;
    private String config;
    private static final String VERSION = System.getProperty("laevateinn.test.nativeVersion", "4.37.1");
    private static final String WARNING = "Challenge.lean:1:8: warning: declaration uses `sorry`";
    private static final String REPORT = """
            {"version":"0.2.0","sandboxed":true,"judgement":"accepted","report":{
             "resolve_dependencies":{"judgement":"success"},"check_axioms":{"judgement":"success"},
             "kernel_reports":{"Lean default":{"judgement":"success"}},%s}}
            """;

    @BeforeEach void freeze() throws Exception {
        LeanToolchains.lock(root, VERSION);
        String statement = ": (2 : Nat) + 2 = 4";
        var declaration = new Declaration("Trial.sum", statement, "rfl");
        var second = new Declaration("Trial.self", "(n : Nat) : n = n", "rfl");
        var draft = ProofDraft.assemble(List.of("Trial.sum", "Trial.self"), JSON.valueToTree(List.of(declaration, second)));
        for (var file : draft.files().entrySet()) Files.write(root.resolve(file.getKey()), file.getValue());
        config = Files.readString(root.resolve("lean/comparator.json"));
        var text = "Arithmetic.".getBytes(UTF_8);
        var claims = JSON.writeValueAsBytes(Map.of("claims", List.of(Map.of("id", "A", "target", "Trial.sum"),
                Map.of("id", "B", "target", "Trial.self"))));
        Files.write(Files.createDirectories(root.resolve("manuscript")).resolve("main.tex"), text);
        Files.write(Files.createDirectories(root.resolve("research")).resolve("claims.json"), claims);
        inventory = new Formalization.Inventory("local-edition", "private-session", sha256(claims),
                Map.of("main.tex", sha256(text)), true, List.of(),
                List.of(new Formalization.Claim("A", "Trial.sum",
                                sha256(("theorem Trial.sum " + statement).getBytes(UTF_8)), true),
                        new Formalization.Claim("B", "Trial.self",
                                sha256(("theorem Trial.self " + second.statement()).getBytes(UTF_8)), true)));
    }

    private Outcome sandbox(boolean json) throws Exception {
        return sandbox(json, json ? "all clear" : "");
    }

    private Outcome sandbox(boolean json, String solutionOutput) throws Exception {
        String kernel = "Running Lean default kernel on solution\nLean default kernel accepts the solution\n";
        return LocalProofVerifier.verify(root, inventory, (argv, bytes) -> new ProofSandbox.Observation(0, false,
                switch (String.join(" ", argv)) {
                    case "lean --version" -> "Lean (version " + VERSION + ", x86_64-unknown-linux-gnu, Release)";
                    case "lake --version" -> "Lake version 5.0.0-src+abc (Lean version " + VERSION + ")";
                    case "lake help comparator" -> "lake comparator " + (json ? "[--json]" : "[--config <FILE>]");
                    case "lean Audit.lean" -> "'Trial.sum' does not depend on any axioms\n"
                            + "'Trial.self' does not depend on any axioms";
                    case "lake check --json" -> REPORT.formatted("\"build_report\":{\"judgement\":\"success\"}");
                    case "lake comparator --json" -> REPORT.formatted("""
                            "build_challenge":{"judgement":"success","output":{"str":{"string":"%s"}}},
                            "build_solution":{"judgement":"success","output":{"str":{"string":"%s"}}},
                            "export_challenge":{"judgement":"success"},"export_solution":{"judgement":"success"},
                            "compare_statements":{"comparator":{"judgement":"success"}},"config":%s
                            """.formatted(WARNING, solutionOutput, config));
                    case "lake check" -> "Resolving dependencies\nBuilding and exporting\n" + kernel + "Uses no axioms";
                    case "lake comparator" -> "Resolving dependencies\nBuilding Challenge\n" + WARNING
                            + "\nExporting #[Trial.sum, Trial.self] from Challenge\nBuilding Solution\n"
                            + solutionOutput + "Exporting #[Trial.sum, Trial.self] from Solution\n" + kernel + "Your solution is okay!";
                    default -> throw new AssertionError(argv);
                }));
    }

    private static JsonNode evidence(Outcome outcome, String mode) throws Exception {
        assertTrue(outcome.result().passed(), outcome.result()::report);
        String text = ProofExecution.evidence(outcome.inventoryBytes(), outcome.replayBytes());
        assertFalse(text.contains("private-session") || text.contains("local-edition") || text.contains("main.tex"));
        var evidence = JSON.readTree(text);
        assertEquals(mode, evidence.path("mode").textValue());
        assertEquals(JSON.readTree(outcome.inventoryBytes()).path("claims"), evidence.path("claims"));
        var expanded = evidence.path("runs").deepCopy();
        if ("native".equals(mode)) {
            var second = (ObjectNode) expanded.get(1);
            for (String field : List.of("output", "targets")) {
                assertFalse(second.has(field));
                var pointer = second.remove(field + "Ref").textValue();
                assertEquals("/runs/0/" + field, pointer);
                second.set(field, evidence.at(pointer));
            }
        }
        assertEquals(JSON.readTree(outcome.replayBytes()).path("runs"), expanded);
        return evidence;
    }

    private static void rejected(Outcome outcome, Consumer<ObjectNode> change) throws Exception {
        var replay = (ObjectNode) JSON.readTree(outcome.replayBytes());
        change.accept(replay);
        var failure = assertThrows(IOException.class,
                () -> ProofExecution.evidence(outcome.inventoryBytes(), JSON.writeValueAsBytes(replay)));
        assertNull(failure.getCause());
        assertFalse(failure.getMessage().contains("PRIVATE"));
    }

    private static void replace(JsonNode run, String from, String to) {
        String text = run.path("output").textValue();
        assertTrue(text.contains(from));
        ((ObjectNode) run).put("output", text.replace(from, to));
    }

    @Test void exitZeroLakeReportsWithSolutionHolesCannotEarnLocalReceipts() throws Exception {
        for (var outcome : List.of(sandbox(true, "sorr\\u0079Ax"),
                sandbox(false, WARNING.replace("Challenge", "Solution") + "\n"))) {
            assertFalse(outcome.result().passed());
            assertEquals(1, outcome.result().receipts().size());
            assertEquals(outcome.result().known(), outcome.result().lean());
            assertTrue(outcome.result().comparator().isEmpty());
        }
    }

    @Test void lakeRequiresBothBoundCommandsFullDiagnosticsAndAllClaims() throws Exception {
        Outcome attempt = sandbox(true);
        assertFalse(evidence(attempt, "sandbox").has("nativeAudit"));
        rejected(attempt, doc -> doc.put("inventorySha256", "0".repeat(64)));
        rejected(attempt, doc -> ((ObjectNode) doc.at("/runs/1")).put("exitCode", 7));
        rejected(attempt, doc -> ((ObjectNode) doc.at("/runs/0")).put("timedOut", true));
        rejected(attempt, doc -> ((ObjectNode) doc.at("/runs/0/targets/0")).put("hasPlaceholders", true));
        rejected(attempt, doc -> ((ObjectNode) doc.at("/runs/1/inputs")).put("solutionSha256", "0".repeat(64)));
        rejected(attempt, doc -> ((ObjectNode) doc.at("/runs/1")).put("output", "accepted"));
        rejected(attempt, doc -> replace(doc.at("/runs/1"), "compare_statements", "omitted"));
        rejected(attempt, doc -> replace(doc.at("/runs/1"), "\"Trial.sum\"", "\"Trial.other\""));
        rejected(attempt, doc -> replace(doc.at("/runs/0"), "any axioms", "sorryAx"));
        rejected(attempt, doc -> doc.path("runs").forEach(run -> {
            ((ArrayNode) run.path("targets")).remove(1);
            replace(run, "\n'Trial.self' does not depend on any axioms", "");
        }));
        for (String diagnostic : List.of(WARNING, "Solution.lean:1:8: warning: declaration uses `sorry`",
                "admit", "unsolved goals", "error: failure", "output truncated", "sorr\\u0079Ax",
                "C:\\\\Users\\\\PRIVATE", "/srv/PRIVATE/paper", "\\u002fhome/PRIVATE", "user=PRIVATE",
                "account: PRIVATE", "USER_NAME＝PRIVATE", "api_key=PRIVATE", "PRIVATE@example.com", "Bearer PRIVATE")) {
            rejected(attempt, doc -> replace(doc.at("/runs/1"), "all clear", diagnostic));
        }
    }

    @Test void oldLakeTraceKeepsTheProblemWarningOnlyInItsOwnStep() throws Exception {
        Outcome attempt = sandbox(false);
        assertTrue(evidence(attempt, "sandbox").at("/runs/1/output").asText().contains(WARNING));
        rejected(attempt, doc -> replace(doc.at("/runs/1"), "Building Solution", "Building Solution\n" + WARNING));
        rejected(attempt, doc -> replace(doc.at("/runs/0"), "Building and exporting", "skipped"));
        rejected(attempt, doc -> doc.path("runs").forEach(run -> {
            ((ObjectNode) run.at("/targets/1")).putArray("axioms").add("propext");
            replace(run, "'Trial.self' does not depend on any axioms", "'Trial.self' depends on axioms: [propext]");
        }));
    }

    /** Convert a real trace into the pre-module order, preserving every command and its output. */
    private static void checkHistoricalOrder(Outcome attempt) throws Exception {
        var old = JSON.readTree(attempt.replayBytes());
        for (var run : old.path("runs")) {
            String trace = run.path("output").textValue();
            String lean = "Windows".equals(run.path("platform").asText()) ? "lean.exe" : "lean";
            int solution = trace.indexOf("\n" + lean + " -o Solution.olean ");
            int challenge = trace.indexOf("\n" + lean + " -o Challenge.olean ");
            int audit = trace.indexOf("\n" + lean + " Audit.lean ");
            int export = trace.indexOf("\nleanexport", audit);
            assertTrue(0 < solution && solution < challenge && challenge < audit && audit < export);
            ((ObjectNode) run).put("output", trace.substring(0, solution) + trace.substring(audit, export)
                    + trace.substring(challenge, audit) + trace.substring(solution, challenge) + trace.substring(export));
        }
        // The new command journal cannot vouch for a historical trace.
        assertThrows(IOException.class, () -> ProofExecution.evidence(attempt.inventoryBytes(), JSON.writeValueAsBytes(old)));
        var steps = (ArrayNode) old.at("/nativeAudit/commands");
        var build = steps.get(2);
        steps.set(2, steps.get(4));
        steps.set(4, build);
        assertDoesNotThrow(() -> ProofExecution.evidence(attempt.inventoryBytes(), JSON.writeValueAsBytes(old)));
    }

    @Test @EnabledIfSystemProperty(named = "laevateinn.test.nativeLean", matches = ".+")
    void realNativeReceiptMustAgreeWithBothLogsAndTheCompleteCommandJournal() throws Exception {
        String previous = System.setProperty(NativeProofReplay.ROOT, System.getProperty("laevateinn.test.nativeLean"));
        Outcome attempt;
        try {
            attempt = LocalProofVerifier.verify(root, inventory);
        } finally {
            if (previous == null) System.clearProperty(NativeProofReplay.ROOT);
            else System.setProperty(NativeProofReplay.ROOT, previous);
        }
        var result = evidence(attempt, "native");
        checkHistoricalOrder(attempt);
        assertEquals(9, result.at("/nativeAudit/commands").size());
        assertTrue(result.at("/runs/0/output").asText().contains(WARNING));
        var previousFormat = JSON.readTree(attempt.replayBytes());
        previousFormat.at("/nativeAudit/commands").forEach(step -> ((ObjectNode) step).remove("diagnostics"));
        assertDoesNotThrow(() -> ProofExecution.evidence(attempt.inventoryBytes(), JSON.writeValueAsBytes(previousFormat)));
        rejected(attempt, doc -> doc.remove("nativeAudit"));
        rejected(attempt, doc -> ((ObjectNode) doc.at("/nativeAudit/commands/4")).put("exitCode", 1));
        rejected(attempt, doc -> ((ObjectNode) doc.at("/nativeAudit/commands/2")).put("timedOut", true));
        rejected(attempt, doc -> replace(doc.at("/runs/0"), "exit=0", "exit=3"));
        rejected(attempt, doc -> replace(doc.at("/runs/1"), WARNING, "discrepant log"));
        rejected(attempt, doc -> ((ObjectNode) doc.at("/runs/1/targets/0")).put("accepted", false));
        for (String diagnostic : List.of(WARNING, "Solution.lean:1:8: warning: declaration uses `sorry`",
                "error: incomplete proof", "sorryAx", "username=PRIVATE", "API_KEY=PRIVATE")) {
            String marker = "Solution.lean [exit=0]\n";
            rejected(attempt, doc -> doc.path("runs").forEach(run -> replace(run, marker, marker + diagnostic + "\n")));
        }
    }
}
