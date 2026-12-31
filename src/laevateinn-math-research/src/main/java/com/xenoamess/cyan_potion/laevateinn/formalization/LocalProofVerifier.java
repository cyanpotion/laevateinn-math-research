package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Inventory;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Replay;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Result;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Run;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Target;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Tool;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofSandbox.Observation;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;

/**
 * Local Lake replay of player-reviewed, independently inventoried proof sources. No model input or publication.
 * Windows uses a native build of reviewed, game-rendered declarations unless an explicit WSL
 * installation is selected. Linux prefers bubblewrap where installed. A trusted native toolchain
 * may be selected with laevateinn.proof.nativeRoot. No backend is retried under a different policy.
 * Only core Lean projects without external dependencies are supported.
 *
 * @see <a href="https://lean-lang.org/doc/reference/latest/ValidatingProofs/">Validating a Lean proof</a>
 * @see <a href="https://github.com/leanprover/lean4/blob/master/src/lake/Lake/CLI/Check.lean">Lake report format</a>
 */
public final class LocalProofVerifier {
    private static final Pattern LEAN = Pattern.compile("Lean \\(version ([^,\\s)]+)(?:, [^\\r\\n]*)?\\)");
    private static final Pattern LAKE = Pattern.compile("Lake version ([a-zA-Z0-9._+-]+) \\(Lean version ([^\\s)]+)\\)");
    private static final String VERSION = "本篇版本锁与本机 Lean 或 Lake 版本不符，或工具无法启动。";

    private LocalProofVerifier() { }

    // Only literal local guidance is fit for display. External exceptions can contain paths or copied output.
    static sealed class Diagnostic extends IOException permits ReviewFailure {
        private static final long serialVersionUID = 1L;

        Diagnostic(String message) { super(message); }
    }

    /** Keep the replay diagnostic stable. Only fixed source guidance and positions go to the next author. */
    public static final class ReviewFailure extends Diagnostic {
        private static final long serialVersionUID = 1L;
        private final String advice;

        ReviewFailure(String message, String advice) {
            super(message);
            this.advice = advice;
        }

        public String advice() { return advice; }

        public static boolean recognizes(String gap) { return ProofSource.recognizes(gap); }
    }

    static void require(boolean value, String guidance) throws IOException {
        if (!value) throw new Diagnostic(guidance);
    }

    /** Preserve both byte sequences exactly. Raw replay logs are private local evidence. */
    public record Outcome(Result result, byte[] inventoryBytes, byte[] replayBytes, boolean environmentUnavailable) {
        public Outcome(Result result, byte[] inventoryBytes, byte[] replayBytes) {
            this(result, inventoryBytes, replayBytes, false);
        }

        public Outcome {
            inventoryBytes = inventoryBytes.clone();
            replayBytes = replayBytes.clone();
        }

        @Override public byte[] inventoryBytes() { return inventoryBytes.clone(); }
        @Override public byte[] replayBytes() { return replayBytes.clone(); }
        @Override public String toString() { return result.summary(); }
    }

    @FunctionalInterface
    interface Runner {
        Observation invoke(List<String> command, byte[] input) throws IOException, InterruptedException;
    }

    /** Statement digests in Challenge order, for inventory review only. Never executes Lean. */
    public static Map<String, String> challengeHeaders(byte[] challenge) throws IOException {
        return ProofSource.challengeHeaders(challenge);
    }

    /** Check a new candidate's headers and target order before review. This never verifies the proofs. */
    public static Map<String, String> reviewHeaders(byte[] challenge, byte[] solution) throws IOException {
        return ProofSource.matchingHeaders(challenge, solution, true);
    }

    /** A complete one-to-one inventory may list the same targets in manuscript order. */
    public static void reviewSources(byte[] challenge, byte[] solution, List<String> targets) throws IOException {
        reviewedTargetOrder(challenge, solution, targets);
    }

    /** Preserve both source files verbatim and use their common order for the comparator and axiom audit. */
    public static List<String> reviewedTargetOrder(byte[] challenge, byte[] solution, List<String> targets)
            throws IOException {
        var names = reviewHeaders(challenge, solution).keySet();
        ProofSource.requireTargets(targets, names, true);
        return List.copyOf(names);
    }

    /**
     * The caller supplies a trusted inventory for the exact current archive and retains the returned artifacts.
     * Statement digests cover the UTF-8 theorem header from theorem through the type, trimmed before :=.
     */
    public static Outcome verify(Path paperRoot, Inventory inventory) throws IOException, InterruptedException {
        return verify(paperRoot, inventory, null, null, null);
    }

    /** Profile must be supplied by the desktop session. No path or launch setting is accepted from a paper. */
    public static Outcome verifyForProfile(Path profile, Path paperRoot, Inventory inventory)
            throws IOException, InterruptedException {
        return verifyForProfile(profile, paperRoot, inventory, null);
    }

    public static Outcome verifyForProfile(Path profile, Path paperRoot, Inventory inventory,
                                           AutomaticLeanTrial.Prepared prepared) throws IOException, InterruptedException {
        require(profile != null && profile.isAbsolute() && profile.equals(profile.normalize()),
                "本机证明环境配置无效，请在研究设置中重新核对。");
        require(prepared == null || !prepared.result().ran() || prepared.result().clean(),
                "本轮隔离试编未通过，请修正解答后重新提交。");
        return verify(paperRoot, inventory, null, profile, prepared == null ? null : prepared.start);
    }

    static Outcome verify(Path root, Inventory inventory, Runner fixture) throws IOException, InterruptedException {
        return verify(root, inventory, fixture, null, null);
    }

    private record NativeReceipt(@JsonUnwrapped Replay replay, NativeProofReplay.Audit nativeAudit) {}

    private static Outcome verify(Path root, Inventory inventory, Runner fixture, Path profile,
                                  WindowsProofReplay.Start start) throws IOException, InterruptedException {
        require(inventory != null, "请先完成独立的全文清点。");
        byte[] bytes = JSON.writeValueAsBytes(inventory);
        var runs = new ArrayList<Run>();
        var issues = new ArrayList<String>();
        NativeProofReplay nativeReplay = null;
        boolean environmentUnavailable = false;
        var initial = Formalization.verify(root, inventory.revision(), inventory.session(), bytes, null);
        if (initial.inventoryVerified()) {
            try {
                var frozen = JSON.readValue(bytes, Inventory.class);
                var source = ProofSource.freeze(new ProofInputs(root), frozen);
                // Failure to open the runtime cannot be remedied by generating more proofs.
                environmentUnavailable = fixture == null;
                if (fixture == null && NativeProofReplay.selected(profile, root)) {
                    nativeReplay = new NativeProofReplay();
                    runs.addAll(nativeReplay.replay(root, source, frozen, issues, start));
                } else {
                    require(start == null, "试编期间本机核验环境已变化，请重新核对。");
                    Runner runner = fixture == null
                            ? ProofSandbox.open(root, source.inputs().toolchain(), profile)::invoke : fixture;
                    environmentUnavailable = false;
                    replay(runner, source, frozen, runs, issues);
                }
            } catch (IOException | IllegalArgumentException | SecurityException failed) {
                issues.add(failed instanceof Diagnostic ? failed.getMessage()
                        : "本机重放未完成，请核对清单、同版证明材料、锁定工具链及所选运行环境。");
            }
        }
        var replay = new Replay(inventory.revision(), inventory.session(), sha256(bytes), runs);
        byte[] evidence;
        if (nativeReplay != null) {
            var audit = nativeReplay.audit(initial.known().size(), issues.isEmpty() ? "" : issues.getFirst());
            environmentUnavailable = audit.commands().stream().noneMatch(command -> switch (command.name()) {
                case "solution", "challenge", "audit", "compare", "replay" -> true;
                default -> false;
            });
            if (!issues.isEmpty()) {
                issues.add(audit.summary());
                for (var command : audit.commands()) {
                    if (command.diagnostics().isBlank()) continue;
                    issues.add("本机诊断 " + command.name() + " exit=" + command.exitCode()
                            + " timeout=" + command.timedOut() + "，以下内容仅供排错。\n"
                            + AutomaticLeanTrial.shareableDiagnostics(command));
                }
            }
            evidence = JSON.writeValueAsBytes(new NativeReceipt(replay, audit));
        } else {
            evidence = JSON.writeValueAsBytes(replay);
        }
        var result = Formalization.verify(root, inventory.revision(), inventory.session(), bytes, evidence);
        if (!issues.isEmpty()) {
            issues.addAll(result.gaps());
            result = new Result(result.inventoryVerified(), result.known(), result.lean(), result.comparator(),
                    result.both(), issues, result.receipts(), result.isolation());
        }
        return new Outcome(result, bytes, evidence, environmentUnavailable && !result.passed());
    }

    private static void replay(Runner runner, ProofSource source, Inventory inventory, List<Run> runs,
                               List<String> issues) throws IOException, InterruptedException {
        String lock = source.inputs().toolchain();
        var compiler = runner.invoke(List.of("lean", "--version"), source.payload());
        var lake = runner.invoke(List.of("lake", "--version"), source.payload());
        var versions = versions(compiler, lake, lock);
        String lakeVersion = versions.lake();
        // Discover the installed protocol before running either check. Never retry a failed JSON
        // check in text mode. Older Lake releases expose only the sandboxed progress protocol.
        var help = runner.invoke(List.of("lake", "help", "comparator"), source.payload());
        require(help.ok() && help.output().contains("lake comparator "), "当前 Lake 未提供可核实的比较功能。");
        boolean json = help.output().contains("--json");
        String probes = "lean --version\n" + compiler.output().strip() + "\nlake --version\n"
                + lake.output().strip() + "\nlean Audit.lean\n";
        var audit = runner.invoke(List.of("lean", "Audit.lean"), source.payload());
        var targets = audited(inventory, audit);
        for (var tool : Tool.values()) {
            boolean lean = tool == Tool.LEAN;
            String subcommand = lean ? "check" : "comparator";
            List<String> args = json ? List.of("lake", subcommand, "--json") : List.of("lake", subcommand);
            var process = runner.invoke(args, source.payload());
            JsonNode report = null;
            if (json && process.ok()) {
                try {
                    report = JSON.readTree(process.output());
                } catch (IOException malformed) {
                    // A malformed report is a failed observation. Never copy raw parser errors to the player.
                }
            }
            boolean valid = process.ok() && (json ? accepted(report, tool, source.config())
                    : acceptedProgress(process.output(), tool, source.config()));
            boolean isolated = json ? report != null && report.path("sandboxed").asBoolean(false)
                    : !process.output().contains("no-sandbox");
            if (!valid) issues.add((lean ? "Lean" : "本机 Comparator")
                    + (process.timedOut() ? " 核验超时。" : " 缺少重放、内核、公理或目标比对的完整通过记录。"));
            runs.add(new Run(tool, source.forTool(tool), lean ? versions.lean() : lakeVersion,
                    lakeVersion, java.io.File.separatorChar == '\\' ? "Windows" : "Linux", "Linux",
                    true, isolated, valid, args, probes + audit.output() + "\n" + String.join(" ", args) + "\n" + process.output(),
                    process.exitCode(), process.timedOut(), valid ? targets : List.of()));
        }
    }

    record Versions(String lean, String lake) {}

    static Versions versions(Observation compiler, Observation lake, String lock) throws IOException {
        var compilerLine = LEAN.matcher(compiler.output().strip());
        var lakeLine = LAKE.matcher(lake.output().strip());
        require(compiler.ok() && lake.ok() && compilerLine.matches() && lakeLine.matches()
                && locked(compilerLine.group(1), lock) && locked(lakeLine.group(2), lock), VERSION);
        return new Versions(compilerLine.group(1), lakeLine.group(1));
    }

    private static boolean locked(String version, String lock) {
        try {
            return LeanToolchains.resolve(LeanToolchains.choose(version), LeanToolchains.offline())
                    .filter(lock::equals).isPresent();
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static List<Target> audited(Inventory inventory, Observation audit) throws IOException {
        var lines = audit.output().lines().filter(line -> !line.isBlank()).toList();
        String error = "逐项目标公理审计未完成，请核对本机证明、占位和额外公理。";
        require(audit.ok() && lines.size() == inventory.claims().size(), error);
        var targets = new ArrayList<Target>();
        for (var claim : inventory.claims()) {
            String line = lines.get(targets.size()).strip();
            String name = "'" + claim.target() + "'";
            List<String> axioms = List.of();
            if (!line.equals(name + " does not depend on any axioms")) {
                String prefix = name + " depends on axioms: [";
                require(line.startsWith(prefix) && line.endsWith("]"), error);
                axioms = List.of(line.substring(prefix.length(), line.length() - 1).split(",\\s*", -1));
                require(Formalization.AXIOMS.containsAll(axioms), error);
            }
            targets.add(new Target(claim.id(), claim.target(), claim.statementSha256(), true, true,
                    true, true, false, List.of(), axioms));
        }
        return List.copyOf(targets);
    }

    // Lake/CLI/Check.lean, Report CheckReport and Report CompareReport. Never infer success from text or exit alone.
    static boolean accepted(JsonNode root, Tool tool, JsonNode config) {
        boolean firstFormat = root != null && "0.1.0".equals(root.path("version").textValue());
        if (root == null || !(firstFormat || "0.2.0".equals(root.path("version").textValue()))
                || !root.path("sandboxed").isBoolean()
                || !"accepted".equals(root.path("judgement").textValue())) return false;
        var report = root.path("report");
        if (!success(report.path("resolve_dependencies")) || !success(report.path("check_axioms"))
                || !report.path("kernel_reports").isObject() || report.path("kernel_reports").size() != 1
                || !success(report.path("kernel_reports").path("Lean default"))) return false;
        if (tool == Tool.LEAN) return success(report.path("build_report"));
        for (var step : List.of("build_challenge", "build_solution", "export_challenge", "export_solution")) {
            if (!success(report.path(step))) return false;
        }
        if (comparisonTargets(config).isEmpty()) return false;
        var returned = report.path("config");
        var compared = report.path("compare_statements");
        if (!(firstFormat ? success(compared) : compared.size() == 1 && success(compared.path("comparator")))) {
            return false;
        }
        for (var key : List.of("challenge_module", "solution_module", "theorem_names", "permitted_axioms")) {
            if (!config.path(key).equals(returned.path(key))) return false;
        }
        var definitions = returned.path("definition_names");
        return (!returned.hasNonNull("definition_names") || definitions.isArray() && definitions.isEmpty())
                && !returned.hasNonNull("external_kernels") && !returned.hasNonNull("enable_nanoda");
    }

    private static Set<String> comparisonTargets(JsonNode config) {
        var names = config.path("theorem_names");
        if (!names.isArray()) return Set.of();
        var targets = new HashSet<String>();
        for (var name : names) {
            if (!DeclarationNames.source(name.textValue()) || !targets.add(name.textValue())) return Set.of();
        }
        return targets;
    }

    // Older Lake/CLI/Check.lean. Require the complete ordered trace from the fixed clean project.
    // A success sentence or a successful exit alone never establishes target coverage.
    static boolean acceptedProgress(String output, Tool tool, JsonNode config) {
        var lines = output.lines().map(String::strip).filter(line -> !line.isEmpty()).toList();
        int index = lines.indexOf("Resolving dependencies");
        if (index < 0 || lines.stream().anyMatch(line -> line.startsWith("error:"))) {
            return false;
        }
        if (tool == Tool.LEAN) {
            index = after(lines, index, "Building and exporting");
        } else {
            var targets = comparisonTargets(config);
            if (targets.isEmpty()) return false;
            for (String module : List.of("Challenge", "Solution")) {
                String suffix = " from " + module;
                if (lines.stream().filter(line -> line.startsWith("Exporting ") && line.endsWith(suffix)).count() != 1)
                    return false;
                index = after(lines, index, "Building " + module);
                if (index < 0) return false;
                do {
                    index++;
                    if (index >= lines.size()) return false;
                } while (!lines.get(index).startsWith("Exporting ") || !lines.get(index).endsWith(suffix));
                String export = lines.get(index);
                int start = "Exporting ".length(), end = export.length() - suffix.length();
                if (end <= start) return false;
                String exported = export.substring(start, end);
                if ((exported.startsWith("#[") || exported.startsWith("[")) != exported.endsWith("]")) return false;
                // Older Lake releases include dependencies. Each registered theorem must appear exactly once.
                var seen = new HashSet<String>();
                for (String name : exported.replaceAll("^#?\\[|]$", "").split(",\\s*", -1)) {
                    if (name.isBlank() || targets.contains(name) && !seen.add(name)) return false;
                }
                if (!seen.equals(targets)) return false;
            }
        }
        index = after(lines, index, "Running Lean default kernel on solution");
        index = after(lines, index, "Lean default kernel accepts the solution");
        if (index < 0 || index != lines.size() - 2) return false;
        String last = lines.getLast();
        if (tool == Tool.COMPARATOR) return last.equals("Your solution is okay!");
        if (last.equals("Uses no axioms")) return true;
        return last.startsWith("Uses axioms: ") && Formalization.AXIOMS.containsAll(
                List.of(last.substring("Uses axioms: ".length()).split(",\\s*", -1)));
    }

    private static int after(List<String> lines, int index, String expected) {
        if (index < 0) return -1;
        for (int i = index + 1; i < lines.size(); i++) if (lines.get(i).equals(expected)) return i;
        return -1;
    }

    private static boolean success(JsonNode step) {
        return "success".equals(step.path("judgement").textValue());
    }
}
