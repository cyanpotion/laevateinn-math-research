package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofSandbox.Observation;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.workflow.StepReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.AXIOMS;
import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static com.xenoamess.cyan_potion.laevateinn.formalization.NativeComparatorReport.verify;
import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class NativeComparatorReportTest {
    private static final List<String> TRIAL = List.of("trial");
    // Lake from Lean 4.37.1 on Windows, using a synthetic pair of matching fixed exports.
    private static final String MATCH = """
            {"version": "0.1.0",
             "sandboxed": false,
             "report":
             {"resolve_dependencies":
              {"output": {"str": {"string": ""}}, "judgement": "skipped"},
              "kernel_reports":
              {"Lean default":
               {"output": {"proc": {"stdout": "", "stderr": ""}}, "judgement": "success"}},
              "export_solution":
              {"output": {"str": {"string": ""}}, "judgement": "skipped"},
              "export_challenge":
              {"output": {"str": {"string": ""}}, "judgement": "skipped"},
              "config":
              {"theorem_names": ["trial"],
               "solution_module": "Solution",
               "permitted_axioms": ["propext", "Quot.sound", "Classical.choice"],
               "definition_names": [],
               "challenge_module": "Challenge"},
              "compare_statements":
              {"output": {"str": {"string": ""}}, "judgement": "success"},
              "check_axioms": {"output": {"str": {"string": ""}}, "judgement": "success"},
              "build_solution": {"output": {"str": {"string": ""}}, "judgement": "skipped"},
              "build_challenge":
              {"output": {"str": {"string": ""}}, "judgement": "skipped"}},
             "judgement": "accepted"}
            """;

    private static ObjectNode match() throws IOException {
        return (ObjectNode) JSON.readTree(MATCH);
    }

    // CompareReport 0.2.0 names the built-in statement comparison alongside any optional comparers.
    private static ObjectNode nestedMatch() throws IOException {
        var root = match().put("version", "0.2.0");
        var report = object(root, "/report");
        var comparison = report.remove("compare_statements");
        report.putObject("compare_statements").set("comparator", comparison);
        return root;
    }

    private static ObjectNode object(ObjectNode root, String path) {
        return (ObjectNode) root.at(path);
    }

    private static void reject(ObjectNode root) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(root);
        assertThrows(IOException.class, () -> verify(bytes, TRIAL, AXIOMS));
    }

    @Test void acceptsTheCapturedFixedExportReportAndAnExactStricterAxiomList() throws Exception {
        assertFalse(verify(MATCH.getBytes(UTF_8), TRIAL, AXIOMS));
        var root = match();
        var config = object(root, "/report/config");
        config.putArray("theorem_names").add("Paths.count").add("Paths.count'");
        config.putArray("permitted_axioms").add("Classical.choice").add("propext");
        var targets = List.of("Paths.count", "Paths.count'");
        verify(JSON.writeValueAsBytes(root), targets, Set.of("propext", "Classical.choice"));
        config.putArray("permitted_axioms");
        verify(JSON.writeValueAsBytes(root), targets, Set.of());
    }

    @Test void longTargetsInTheReportMustStillBeExactAndWellFormed() throws Exception {
        String deep = "_A'.".repeat(20_000);
        for (String name : List.of("x".repeat(241), deep + "tail")) {
            byte[] report = MATCH.replace("trial", name).getBytes(UTF_8);
            assertFalse(verify(report, List.of(name), AXIOMS));
            assertThrows(IOException.class, () -> verify(report, List.of(name + "x"), AXIOMS));
        }
        String bad = deep + ".bad";
        assertThrows(IOException.class, () -> verify(MATCH.replace("trial", bad).getBytes(UTF_8), List.of(bad), AXIOMS));
    }

    @Test void returnsTheReportedSandboxStateOnlyForAnExplicitBoolean() throws Exception {
        for (var root : List.of(match(), nestedMatch())) {
            for (boolean sandboxed : List.of(false, true)) {
                root.put("sandboxed", sandboxed);
                assertEquals(sandboxed, verify(JSON.writeValueAsBytes(root), TRIAL, AXIOMS));
            }
            root.remove("sandboxed");
            reject(root);
            reject(root.putNull("sandboxed"));
            reject(root.put("sandboxed", "false"));
            reject(root.put("sandboxed", 1));
        }
    }

    @Test void theVersionBindsTheExactSetOfComparers() throws Exception {
        reject(match().put("version", "0.2.0"));
        reject(nestedMatch().put("version", "0.1.0"));
        reject(nestedMatch().put("version", "0.3.0"));
        var root = nestedMatch();
        var comparisons = object(root, "/report/compare_statements");
        comparisons.set("extra", comparisons.get("comparator"));
        reject(root);
        comparisons.remove("comparator");
        reject(root);
        comparisons.removeAll();
        reject(root);
    }

    @Test void statementMismatchStillFailsWhenOnlyTheTopLevelVerdictIsChanged() throws Exception {
        var root = match();
        root.put("judgement", "failure");
        var comparison = object(root, "/report/compare_statements");
        comparison.put("judgement", "failure");
        object(comparison, "/output/str").put("string", "Challenge and solution theorem statement do not match: 'trial'");
        object(root, "/report/check_axioms").put("judgement", "skipped");
        var kernel = object(root, "/report/kernel_reports/Lean default");
        kernel.put("judgement", "skipped").putObject("output").putObject("str").put("string", "");
        reject(root);
        reject(root.put("judgement", "accepted"));
    }

    @Test void everyStepMustHaveExactlyTheObservedRole() throws Exception {
        for (var match : List.of(match(), nestedMatch())) {
            var compare = match.path("version").asText().equals("0.1.0")
                    ? "compare_statements" : "compare_statements/comparator";
            for (String step : List.of("resolve_dependencies", "build_solution", "build_challenge",
                    "export_solution", "export_challenge", compare, "check_axioms", "kernel_reports/Lean default")) {
                var root = match.deepCopy();
                var part = object(root, "/report/" + step);
                String required = part.path("judgement").textValue();
                part.remove("judgement");
                reject(root);
                for (String wrong : List.of("skipped", "success", "failure")) {
                    if (!wrong.equals(required)) {
                        part.put("judgement", wrong);
                        reject(root);
                    }
                }
            }
            reject(match.put("judgement", "failure"));
        }
    }

    @Test void rejectsMissingConfigurationExtraCommandsAndAdditionalKernels() throws Exception {
        for (String field : List.of("challenge_module", "solution_module", "theorem_names",
                "definition_names", "permitted_axioms")) {
            var root = match();
            object(root, "/report/config").remove(field);
            reject(root);
        }
        for (String field : List.of("external_kernels", "enable_nanoda", "command")) {
            var root = match();
            object(root, "/report/config").putNull(field);
            reject(root);
        }
        var extra = match();
        var kernels = object(extra, "/report/kernel_reports");
        kernels.set("extra", kernels.get("Lean default"));
        reject(extra);
        kernels.remove("Lean default");
        reject(extra);
        var output = match();
        object(output, "/report/kernel_reports/Lean default/output/proc").put("stderr", "failure");
        reject(output);
        reject(match().put("tool", "additional"));
    }

    @Test void bindsBothModulesTargetsAndPermittedAxiomsWithoutDuplicates() throws Exception {
        for (String module : List.of("solution_module", "challenge_module")) {
            var root = match();
            object(root, "/report/config").put(module, "Other");
            reject(root);
        }
        for (String field : List.of("theorem_names", "permitted_axioms", "definition_names")) {
            var root = match();
            object(root, "/report/config").withArray(field).add("extra");
            reject(root);
        }
        var root = match();
        var config = object(root, "/report/config");
        config.putArray("permitted_axioms").add("propext").add("propext").add("Quot.sound");
        reject(root);
        config.putArray("permitted_axioms").add("sorryAx");
        assertThrows(IOException.class, () -> verify(JSON.writeValueAsBytes(root), TRIAL, Set.of("sorryAx")));
        var empty = match();
        object(empty, "/report/config").putArray("theorem_names");
        assertThrows(IOException.class, () -> verify(JSON.writeValueAsBytes(empty), List.of(), AXIOMS));
        var duplicates = match();
        object(duplicates, "/report/config").withArray("theorem_names").add("trial");
        reject(duplicates);
        assertThrows(IOException.class, () -> verify(JSON.writeValueAsBytes(duplicates), List.of("trial", "trial"), AXIOMS));
        assertThrows(IOException.class, () -> verify(MATCH.getBytes(UTF_8), List.of("other"), AXIOMS));
        assertThrows(IOException.class, () -> verify(MATCH.getBytes(UTF_8), TRIAL, Set.of("Quot.sound")));
    }

    private static Formalization.Inventory prepare(Path root) throws IOException {
        LeanToolchains.lock(root, "4.37.1");
        var rows = JSON.createArrayNode();
        rows.addObject().put("target", "trial").put("statement", ": True").put("proof", "trivial");
        var draft = ProofDraft.assemble(TRIAL, rows);
        for (var file : draft.files().entrySet()) Files.write(root.resolve(file.getKey()), file.getValue());
        var text = Files.createDirectories(root.resolve("manuscript")).resolve("main.tex");
        var claims = Files.createDirectories(root.resolve("research")).resolve("claims.json");
        Files.writeString(text, "Theorem A. True.");
        Files.writeString(claims, "{\"claims\":[{\"id\":\"A\",\"target\":\"trial\"}]}");
        var claim = new Formalization.Claim("A", "trial", sha256("theorem trial : True".getBytes(UTF_8)), true);
        return new Formalization.Inventory("rev", "session", sha256(Files.readAllBytes(claims)),
                Map.of("main.tex", sha256(Files.readAllBytes(text))), true, List.of(), List.of(claim));
    }

    private static final String AUDIT = "'trial' does not depend on any axioms";
    private static final String FIRST = "sha256:" + "a".repeat(64), SECOND = "sha256:" + "b".repeat(64);
    private static final List<Observation> OBSERVATIONS = List.of(
            "Lean (version 4.37.1)", "Lake version 5.0 (Lean version 4.37.1)",
            "", "Challenge.lean:1:8: warning: declaration uses `sorry`\n", AUDIT, FIRST, SECOND, "", MATCH).stream()
            .map(output -> new Observation(0, false, output)).toList();

    @Test void missingNativeEvidenceCannotBeReplacedBySuccessfulTargetFlags(@TempDir Path root) throws IOException {
        var inventory = prepare(root);
        byte[] bytes = JSON.writeValueAsBytes(inventory);
        var source = ProofSource.freeze(new ProofInputs(root), inventory);
        var inputs = NativeProofInputs.freeze(source);
        var plan = NativeLeanCommands.plan(root.resolve("tools"), TRIAL, AXIOMS);
        var runs = NativeProofReplay.evaluate(source, inventory, inputs, plan, new NativeLeanProcess.Attempt(OBSERVATIONS, ""));
        ObjectNode replay = JSON.valueToTree(new Formalization.Replay("rev", "session", sha256(bytes), runs));
        var valid = Formalization.verify(root, "rev", "session", bytes, JSON.writeValueAsBytes(replay));
        assertTrue(valid.passed(), valid::report);

        String log = runs.getFirst().output();
        String solution = "Solution.lean [exit=0]\n";
        for (String replacement : List.of("success", log.replace(MATCH, ""), log.replace(FIRST, ""),
                log.replace(solution, solution + "Solution.lean:1:8: warning: declaration uses `sorry`\n"),
                log.replace(SECOND, ""), log.replace(FIRST, SECOND), log.replace(AUDIT, ""),
                log.replace(" [exit=0]", " [exit=1]"), log.replace("\"trial\"", "\"other\""),
                log.replace("\"accepted\"", "\"failure\""), log.replace(MATCH, "private-marker"))) {
            for (int index = 0; index < 2; index++) {
                var damaged = replay.deepCopy();
                object(damaged, "/runs/" + index).put("output", replacement);
                var result = Formalization.verify(root, "rev", "session", bytes, JSON.writeValueAsBytes(damaged));
                assertFalse(result.passed());
                assertTrue(result.both().isEmpty());
                assertFalse(result.report().contains("private-marker"));
                assertEquals(List.of(StepReport.Check.INVENTORY),
                        result.receipts().stream().map(StepReport.Receipt::check).toList());
            }
        }
    }

    @Test void unavailableComparatorPreservesOnlyIndependentlyVerifiedLeanResults(@TempDir Path root) throws Exception {
        var inventory = prepare(root);
        byte[] bytes = JSON.writeValueAsBytes(inventory);
        var source = ProofSource.freeze(new ProofInputs(root), inventory);
        var inputs = NativeProofInputs.freeze(source);
        var tools = root.resolve("PRIVATE-missing");
        var plan = NativeLeanCommands.plan(tools, TRIAL, AXIOMS);
        var steps = new ArrayList<NativeLeanProcess.Step>();
        var completed = OBSERVATIONS.subList(0, 8);
        var attempt = NativeLeanProcess.compare(plan.getLast(), root, Map.of(), steps, completed);
        assertTrue(attempt.comparisonFailure().contains("Comparator 未执行"));
        assertFalse(attempt.comparisonFailure().contains("PRIVATE"));
        assertNull(steps.getFirst().exitCode());
        var runs = NativeProofReplay.evaluate(source, inventory, inputs, plan, attempt);
        assertEquals(List.of(Formalization.Tool.LEAN), runs.stream().map(Formalization.Run::tool).toList());
        ObjectNode partial = JSON.valueToTree(new Formalization.Replay("rev", "session", sha256(bytes), runs));
        var result = Formalization.verify(root, "rev", "session", bytes, JSON.writeValueAsBytes(partial));
        assertEquals(Set.of("A"), result.lean(), result::report);
        assertTrue(result.comparator().isEmpty());
        assertTrue(result.both().isEmpty());
        assertFalse(result.passed());
        assertEquals(List.of(StepReport.Check.INVENTORY),
                result.receipts().stream().map(StepReport.Receipt::check).toList());

        // A truncated full receipt cannot become a partial one. The prefix is never inferred.
        var log = runs.getFirst().output();
        for (String invalid : List.of(log.replace(NativeComparatorReport.LEAN_ONLY, ""), log.replace(AUDIT, ""),
                log.replace(FIRST, ""), log.replace(SECOND, ""), log.replace("4.37.1", "4.37.2"),
                log.replace("[exit=0]", "[exit=1]"), log.replace(" --silent", ""))) {
            var damaged = partial.deepCopy();
            object(damaged, "/runs/0").put("output", invalid);
            assertTrue(Formalization.verify(root, "rev", "session", bytes, JSON.writeValueAsBytes(damaged)).lean().isEmpty());
        }
        var relabeled = partial.deepCopy();
        object(relabeled, "/runs/0").putArray("command").add("lean").add("Solution.lean");
        assertTrue(Formalization.verify(root, "rev", "session", bytes, JSON.writeValueAsBytes(relabeled)).lean().isEmpty());
        assertThrows(IOException.class, () -> NativeProofReplay.evaluate(source, inventory, inputs, plan,
                new NativeLeanProcess.Attempt(completed, "")));
        assertThrows(IOException.class, () -> NativeProofReplay.evaluate(source, inventory, inputs, plan,
                new NativeLeanProcess.Attempt(completed.subList(0, 7), attempt.comparisonFailure())));

        var full = NativeProofReplay.evaluate(source, inventory, inputs, plan, new NativeLeanProcess.Attempt(OBSERVATIONS, ""));
        partial.withArray("runs").add(JSON.valueToTree(full.getLast()));
        var mixed = Formalization.verify(root, "rev", "session", bytes, JSON.writeValueAsBytes(partial));
        assertFalse(mixed.passed());
        assertTrue(mixed.both().isEmpty());
        assertEquals(1, mixed.receipts().size());
    }

    @Test void rejectsDuplicateKeysTrailingDataAndMalformedInputWithoutPrintingIt() {
        for (String input : List.of("", "null", "[]", MATCH + "{}", MATCH + "private-marker",
                MATCH.replace("\"trial\"", "\"trial\"], \"theorem_names\": [\"trial\""),
                MATCH.replace("\"sandboxed\": false", "\"sandboxed\": true, \"sandboxed\": false"))) {
            var failure = assertThrows(LocalProofVerifier.Diagnostic.class,
                    () -> verify(input.getBytes(UTF_8), TRIAL, AXIOMS));
            assertTrue(failure.getMessage().contains("原生 Comparator"));
            assertFalse(failure.getMessage().contains("private-marker"));
            assertNull(failure.getCause());
        }
        assertThrows(IOException.class, () -> verify(null, TRIAL, AXIOMS));
        assertThrows(IOException.class, () -> verify(new byte[]{(byte) 0xff}, TRIAL, AXIOMS));
    }
}
