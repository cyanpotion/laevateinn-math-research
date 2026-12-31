package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Claim;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Inputs;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Inventory;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Replay;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Run;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Tool;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofSandbox.Observation;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;

import java.io.IOException;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;

/** The model may review a complete local run only after independent verification of the on-disk files. */
public final class ProofExecution {
    private static final Pattern PRIVATE = Pattern.compile("(?i)(?:^|[\\s\"'(:=\\[])(?:~?/\\S|\\\\\\\\)"
            + "|(?:\\b|_)(?:account|user|login|e-?mail|token|secret|key|credentials?|账号|账户|用户名|凭据)"
            + "(?:[-_. ]?(?:name|id))?[\"']?\\s*[:=]");
    private static final Pattern FAILURE = Pattern.compile("(?i)\\b(?:sorry(?:Ax)?|admit(?:ted)?|placeholder)\\b"
            + "|(?<!\\.)\\b(?:unsolved goals?|failed|failure|fatal|errors?|truncated|incomplete|timeout|timed out)\\b(?!\\.[a-z_])"
            + "|占位|未完成|已截断|错误|失败|\\uFFFD");
    // Only the generated problem, in its own build step, may contain these diagnostics.
    private static final String LOCATION = "(?:\\./)*Challenge\\.lean:[1-9]\\d*:\\d+: ";
    private static final Pattern PROBLEM = Pattern.compile("(?m)^\\h*(?:" + LOCATION + "warning: |warning: "
            + LOCATION + ")declaration uses `sorry`\\h*$");

    private ProofExecution() {}

    /**
     * Extract both unabridged observations from the same passed LocalProofVerifier.Outcome.
     * Session names, manuscript paths and unrelated metadata stay local. Never mask a failing diagnostic.
     */
    public static String evidence(byte[] inventory, byte[] replay) throws IOException {
        try {
            var inv = JSON.readValue(inventory, Inventory.class);
            var document = JSON.readTree(replay);
            var receipt = JSON.treeToValue(document, Replay.class);
            require(inv.complete() && inv.unresolved().isEmpty() && !inv.claims().isEmpty()
                    && !inv.revision().isBlank() && inv.revision().equals(receipt.revision())
                    && !inv.session().isBlank() && inv.session().equals(receipt.session())
                    && sha256(inventory).equals(receipt.inventorySha256()) && receipt.runs().size() == 2);
            var ids = new HashSet<String>();
            var targets = new HashSet<String>();
            for (Claim claim : inv.claims()) {
                require(claim.exact() && !claim.id().isBlank() && ids.add(claim.id())
                        && !claim.target().isBlank() && targets.add(claim.target()) && digest(claim.statementSha256()));
                shareable(claim.id());
                shareable(claim.target());
            }
            var lean = receipt.runs().getFirst();
            var comparison = receipt.runs().getLast();
            var inputs = comparison.inputs();
            require(lean.tool() == Tool.LEAN && comparison.tool() == Tool.COMPARATOR
                    && lean.targets().equals(comparison.targets()) && lean.host().equals(comparison.host())
                    && lean.platform().equals(comparison.platform()) && lean.lakeVersion().equals(comparison.lakeVersion())
                    && comparison.toolVersion().equals(comparison.lakeVersion())
                    && "Challenge".equals(inputs.challengeModule()) && "Solution".equals(inputs.solutionModule())
                    && !inputs.challengeSha256().equals(inputs.solutionSha256())
                    && digest(inputs.manifestSha256()) && digest(inputs.challengeSha256())
                    && digest(inputs.solutionSha256()) && digest(inputs.configSha256())
                    && lean.inputs().equals(new Inputs(inputs.toolchain(), inputs.manifestSha256(),
                            "Challenge", inputs.challengeSha256(), "Solution", inputs.solutionSha256(), "")));
            for (Run run : receipt.runs()) {
                require(run.local() && run.cleanBuild() && !run.timedOut() && run.exitCode() == 0
                        && Set.of("Windows", "Linux").contains(run.host()));
                shareable(run.output());
            }
            var result = JSON.createObjectNode();
            boolean nativeRun = document.has("nativeAudit");
            result.put("mode", nativeRun ? "native" : "sandbox");
            if (document.has("reusedFrom")) {
                String original = document.path("reusedFrom").textValue();
                require(digest(original));
                result.put("reusedFrom", original);
            }
            result.set("claims", JSON.valueToTree(inv.claims()));
            result.set("runs", JSON.valueToTree(receipt.runs()));
            if (nativeRun) {
                var audit = document.path("nativeAudit");
                nativeEvidence(inv, lean, comparison, audit);
                // Native replay produces one transcript and one set of per-target results.
                // Only the outbound copy uses references, after both originals were checked.
                var second = (ObjectNode) result.at("/runs/1");
                for (String field : List.of("output", "targets")) {
                    String pointer = "/runs/0/" + field;
                    require(result.at(pointer).equals(second.remove(field)));
                    second.put(field + "Ref", pointer);
                }
                result.set("nativeAudit", audit);
            } else {
                require(lean.command().size() == comparison.command().size()
                        && sandboxEvidence(inv, lean, true).equals(sandboxEvidence(inv, comparison, true)));
            }
            String evidence = JSON.writeValueAsString(result);
            OutboundMaterial.check(evidence, true);
            return evidence;
        } catch (IOException | RuntimeException invalid) {
            // Neither parser diagnostics nor exception causes may expose the rejected material.
            throw new IOException("请核对本版两项核验的命令、完整输出、公理与目标清单，排除错误、占位和私密材料后重试。");
        }
    }

    private static void nativeEvidence(Inventory inv, Run lean, Run comparison, JsonNode audit) throws IOException {
        boolean windows = "Windows".equals(lean.host());
        var names = inv.claims().stream().map(Claim::target).toList();
        var plan = NativeComparatorReport.tracePlan(lean, names, Formalization.AXIOMS);
        require(lean.host().equals(lean.platform()) && lean.isolated() == comparison.isolated() && (!lean.isolated() || windows)
                && lean.output().equals(comparison.output()) && lean.command().equals(plan.get(7).argv())
                && comparison.command().equals(plan.get(8).argv())
                && NativeComparatorReport.checkedExports(lean, inv, Formalization.AXIOMS).size() == 2);

        var tools = audit.path("toolSha256");
        var steps = audit.path("commands");
        require(audit.size() == 4 && audit.path("reviewedDeclarations").isInt()
                && audit.path("reviewedDeclarations").intValue() == names.size()
                && "".equals(audit.path("failure").textValue()) && tools.size() == 4
                && steps.isArray() && steps.size() == plan.size());
        for (String tool : List.of("lean", "lake", "leanchecker", "leanexport")) {
            require(digest(tools.path(tool + (windows ? ".exe" : "")).textValue()));
        }
        for (int i = 0; i < plan.size(); i++) {
            var step = steps.get(i);
            var time = step.path("elapsedMillis");
            String name = plan.get(i).name();
            require(step.size() == (step.has("diagnostics") ? 7 : 6)
                    && name.equals(step.path("name").textValue()) && time.isIntegralNumber()
                    && time.canConvertToLong() && time.longValue() >= 0
                    && step.path("exitCode").isInt() && step.path("exitCode").intValue() == 0
                    && step.path("timedOut").isBoolean() && !step.path("timedOut").booleanValue()
                    && (!step.has("diagnostics") || "".equals(step.path("diagnostics").textValue())));
            String compiled = step.path("oleanSha256").textValue();
            String stderr = step.path("stderrSha256").textValue();
            require(("challenge".equals(name) || "solution".equals(name) ? digest(compiled) : "".equals(compiled))
                    && ("".equals(stderr) || !lean.isolated() && digest(stderr)));
        }
    }

    // Local acceptance also needs the decoded Lake diagnostics, independently of any later model review.
    static void localDiagnostics(Inventory inv, Run run) throws IOException {
        try {
            if (run.output().startsWith("lean --version\n")) sandboxEvidence(inv, run, false);
            else diagnostics(run.output(), false);
        } catch (IOException | RuntimeException invalid) {
            throw new LocalProofVerifier.Diagnostic("请核对本机输出、占位证明、公理审计和目标清单");
        }
    }

    // Return the common version probes and axiom audit verbatim. Lake did not record separate probe exit codes.
    private static String sandboxEvidence(Inventory inv, Run run, boolean outbound) throws IOException {
        boolean json = run.command().size() == 3;
        boolean lean = run.tool() == Tool.LEAN;
        String action = lean ? "check" : "comparator";
        require("Linux".equals(run.platform()) && run.command().equals(json
                ? List.of("lake", action, "--json") : List.of("lake", action)));
        String command = "\n" + String.join(" ", run.command()) + "\n";
        int start = run.output().indexOf(command);
        require(start > 0 && start == run.output().lastIndexOf(command));
        String probesAndAudit = run.output().substring(0, start);
        diagnostics(probesAndAudit, false);
        String[] probes = probesAndAudit.split("\n", 6);
        require(probes.length == 6 && probes[0].equals("lean --version") && probes[2].equals("lake --version")
                && probes[4].equals("lean Audit.lean"));
        var versions = LocalProofVerifier.versions(new Observation(0, false, probes[1]),
                new Observation(0, false, probes[3]), run.inputs().toolchain());
        require(versions.lake().equals(run.lakeVersion()) && (!lean || versions.lean().equals(run.toolVersion())));
        require(LocalProofVerifier.audited(inv, new Observation(0, false, probes[5])).equals(run.targets()));
        String output = run.output().substring(start + command.length());
        var config = JSON.createObjectNode().put("challenge_module", "Challenge").put("solution_module", "Solution");
        var names = inv.claims().stream().map(Claim::target).toList();
        config.set("theorem_names", JSON.valueToTree(names));
        if (json) {
            var report = JSON.readTree(output);
            if (!lean) {
                var returned = report.at("/report/config");
                var axioms = strings(returned.path("permitted_axioms"));
                require(Formalization.AXIOMS.containsAll(axioms)
                        && run.targets().stream().allMatch(target -> axioms.containsAll(target.axioms()))
                        && strings(returned.path("theorem_names")).equals(Set.copyOf(names)));
                config.set("theorem_names", returned.path("theorem_names"));
                config.set("permitted_axioms", returned.path("permitted_axioms"));
            }
            require(LocalProofVerifier.accepted(report, run.tool(), config)
                    && report.path("sandboxed").booleanValue() == run.isolated());
            inspect(report, lean ? null : report.at("/report/build_challenge/output"), false, outbound);
        } else {
            require(LocalProofVerifier.acceptedProgress(output, run.tool(), config)
                    && run.isolated() == !output.contains("no-sandbox"));
            var lines = output.strip().lines().map(String::strip).toList();
            boolean challenge = false, built = false;
            for (var line : lines) {
                if (!lean && line.equals("Building Challenge")) {
                    require(!built);
                    built = true;
                    challenge = true;
                }
                if (line.startsWith("Exporting ") || line.equals("Building Solution")) challenge = false;
                diagnostics(line, challenge);
            }
            if (lean) {
                String last = lines.getLast();
                var axioms = last.equals("Uses no axioms") ? Set.of()
                        : Set.of(last.substring("Uses axioms: ".length()).split(",\\s*"));
                require(run.targets().stream().allMatch(target -> axioms.containsAll(target.axioms())));
            }
        }
        return probesAndAudit;
    }

    private static Set<String> strings(JsonNode list) throws IOException {
        var values = new HashSet<String>();
        require(list.isArray());
        for (var item : list) require(item.isTextual() && values.add(item.textValue()));
        return values;
    }

    private static void inspect(JsonNode node, JsonNode challenge, boolean problem, boolean outbound) throws IOException {
        if (node.isTextual()) {
            if (outbound) shareable(node.textValue());
            diagnostics(node.textValue(), problem);
        } else if (node.isObject()) {
            for (var entry : node.properties()) {
                if (outbound) shareable(entry.getKey() + ":");
                diagnostics(entry.getKey(), false);
                inspect(entry.getValue(), challenge, problem || entry.getValue() == challenge, outbound);
            }
        } else if (node.isArray()) {
            for (var item : node) inspect(item, challenge, problem, outbound);
        }
    }

    static void diagnostics(String text, boolean problem) throws IOException {
        String checked = problem ? PROBLEM.matcher(text).replaceAll("") : text;
        LocalProofVerifier.require(!FAILURE.matcher(checked).find(), "命令输出含错误或未完成标记，请核对占位证明、未解目标和工具报告");
    }

    private static void shareable(String value) throws IOException {
        OutboundMaterial.check(value, true);
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).replaceAll("\\p{Cf}", "");
        require(!PRIVATE.matcher(normalized).find());
    }

    private static boolean digest(String value) {
        return value != null && value.matches("[a-f0-9]{64}");
    }

    private static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException();
    }
}
