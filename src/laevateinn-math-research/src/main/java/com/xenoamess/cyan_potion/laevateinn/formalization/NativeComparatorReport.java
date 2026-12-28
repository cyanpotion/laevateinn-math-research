package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.provider.workspace.WindowsLakeComparator;
import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Inventory;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Run;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Tool;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofSandbox.Observation;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Checks a native Lake comparison of two fixed exports. The caller binds both inputs to their builds. */
final class NativeComparatorReport {
    private static final Pattern TARGET = Pattern.compile("[a-zA-Z_][a-zA-Z_0-9']*(?:\\.[a-zA-Z_][a-zA-Z_0-9']*)*");
    private static final String INVALID = "原生 Comparator 核验未通过，请核对导出内容、目标、公理清单与报告格式。";

    private NativeComparatorReport() {}

    // A standalone kernel replay has its own format. Never infer it from a truncated nine-step log.
    static final String LEAN_ONLY = "[lean-only:v1]\n";

    /** Read both recorded orders. The parser below still requires every exact command boundary. */
    static List<NativeLeanCommands.Invocation> tracePlan(Run run, List<String> targets, Set<String> axioms)
            throws IOException {
        boolean windows = "Windows".equals(run.platform());
        var plan = windows && run.isolated() ? NativeLeanCommands.isolatedPlan(targets, axioms)
                : NativeLeanCommands.recordedPlan(windows, targets, axioms);
        // Historical releases compiled the full solution in Audit.lean before building Solution.olean.
        String marker = " [exit=0]\n";
        String log = run.output();
        int offset = 0;
        for (int i = 0; i < 3; i++) {
            int boundary = log.indexOf(marker, offset);
            require(boundary >= 0);
            offset = boundary + marker.length();
        }
        String audit = "\n" + String.join(" ", plan.get(4).argv()) + marker;
        if (log.startsWith(audit, offset - audit.length())) {
            var historical = new java.util.ArrayList<>(plan);
            java.util.Collections.swap(historical, 2, 4);
            return List.copyOf(historical);
        }
        return plan;
    }

    static List<String> checkedExports(Run run, Inventory inventory, Set<String> axioms) throws IOException {
        var log = run.output();
        boolean leanOnly = log.startsWith(LEAN_ONLY);
        var command = run.command();
        if (!leanOnly && !NativeLeanCommands.library(command) && !command.contains("--from-export") && !command.contains("--challenge-from-export")
                && !command.contains("--solution-from-export")) return List.of();

        var targets = inventory.claims().stream().map(Formalization.Claim::target).toList();
        boolean library = run.isolated() && "Windows".equals(run.platform());
        if (library) require(run.tool() != Tool.LEAN || "4.37.1".equals(run.toolVersion()));
        var plan = tracePlan(run, targets, axioms);
        require(command.equals(plan.get(run.tool() == Tool.LEAN ? 7 : 8).argv()));

        if (leanOnly) {
            require(run.tool() == Tool.LEAN);
            plan = plan.subList(0, 8);
            log = log.substring(LEAN_ONLY.length());
        }
        // Each delimiter follows an exact command. A process can emit empty or multiline output.
        var blocks = log.split(" \\[exit=0]\\n", plan.size() + 2);
        require(blocks.length == plan.size() + 1 && blocks[0].equals(String.join(" ", plan.getFirst().argv())));
        var observations = new Observation[plan.size()];
        for (int i = 0; i < plan.size(); i++) {
            String suffix = i + 1 < plan.size() ? "\n" + String.join(" ", plan.get(i + 1).argv()) : "\n";
            String block = blocks[i + 1];
            require(block.endsWith(suffix));
            String output = block.substring(0, block.length() - suffix.length());
            if (!plan.get(i).output().isEmpty()) require(output.matches("sha256:[a-f0-9]{64}"));
            observations[i] = new Observation(0, false, output);
        }
        var versions = LocalProofVerifier.versions(observations[0], observations[1], run.inputs().toolchain());
        require(versions.lake().equals(run.lakeVersion()));
        int audit = plan.get(2).name().equals("audit") ? 2 : 4;
        require(LocalProofVerifier.audited(inventory, observations[audit]).equals(run.targets()));
        // The extra marker prevents pairing a standalone result with any other run's comparison.
        if (leanOnly) return List.of(observations[5].output(), observations[6].output(), LEAN_ONLY);
        if (library) WindowsLakeComparator.verify(observations[8].output(), targets, axioms);
        else verify(observations[8].output().getBytes(UTF_8), targets, axioms);
        return List.of(observations[5].output(), observations[6].output());
    }

    /**
     * @return the sandbox state reported by Lake for the comparison itself
     * @throws IOException if the report does not establish the requested comparison
     * @see <a href="https://github.com/leanprover/lean4/blob/v4.38.0-rc2/src/lake/Lake/CLI/Check.lean#L928-L1042">CompareReport 0.2.0</a>
     */
    static boolean verify(byte[] json, List<String> targets, Set<String> axioms) throws IOException {
        require(json != null && json.length > 0);
        require(targets != null && !targets.isEmpty() && axioms != null);
        var seen = new HashSet<String>();
        for (String target : targets) {
            require(target != null && target.length() <= 240 && TARGET.matcher(target).matches() && seen.add(target));
        }
        JsonNode actual;
        try {
            actual = JSON.readTree(UTF_8.newDecoder().decode(ByteBuffer.wrap(json)).toString());
        } catch (IOException invalid) {
            // Parser exceptions can quote private process output.
            throw new LocalProofVerifier.Diagnostic(INVALID);
        }
        require(actual != null && actual.isObject() && actual.path("sandboxed").isBoolean());
        boolean sandboxed = actual.path("sandboxed").booleanValue();
        String version = actual.path("version").textValue();
        require("0.1.0".equals(version) || "0.2.0".equals(version));
        var permitted = actual.path("report").path("config").path("permitted_axioms");
        require(permitted.isArray() && permitted.size() == axioms.size());
        var allowed = new HashSet<String>();
        for (var name : permitted) {
            require(name.isTextual() && Formalization.AXIOMS.contains(name.textValue()) && allowed.add(name.textValue()));
        }
        require(allowed.equals(axioms));

        // Exact tree equality rejects extra commands, checkers or unexpected output at any depth.
        var config = Map.of("challenge_module", "Challenge", "solution_module", "Solution",
                "theorem_names", targets, "definition_names", List.of(), "permitted_axioms", permitted);
        var empty = Map.of("str", Map.of("string", ""));
        var skipped = Map.of("judgement", "skipped", "output", empty);
        var success = Map.of("judgement", "success", "output", empty);
        var comparisons = "0.1.0".equals(version) ? success : Map.of("comparator", success);
        var kernel = Map.of("judgement", "success", "output", Map.of("proc", Map.of("stdout", "", "stderr", "")));
        var report = Map.of("config", config, "resolve_dependencies", skipped,
                "build_challenge", skipped, "build_solution", skipped,
                "export_challenge", skipped, "export_solution", skipped,
                "compare_statements", comparisons, "check_axioms", success,
                "kernel_reports", Map.of("Lean default", kernel));
        require(actual.equals(JSON.valueToTree(Map.of("version", version, "sandboxed", sandboxed,
                "judgement", "accepted", "report", report))));
        return sandboxed;
    }

    private static void require(boolean valid) throws IOException {
        if (!valid) throw new LocalProofVerifier.Diagnostic(INVALID);
    }
}
