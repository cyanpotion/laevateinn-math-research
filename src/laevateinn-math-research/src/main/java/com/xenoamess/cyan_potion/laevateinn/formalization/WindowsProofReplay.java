package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.formalization.NativeLeanCommands.Invocation;
import com.xenoamess.cyan_potion.laevateinn.formalization.NativeLeanProcess.Attempt;
import com.xenoamess.cyan_potion.laevateinn.formalization.NativeLeanProcess.Step;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofSandbox.Observation;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.WindowsVerifier;

import com.xenoamess.cyan_potion.laevateinn.provider.workspace.WindowsLeanExporter;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier.require;
import static com.xenoamess.cyan_potion.laevateinn.formalization.ProofInputs.sha256;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Every step starts clean. No process or file from the editable workspace supplies a verification result. */
final class WindowsProofReplay {
    private static final int EXPORT_LIMIT = 128 << 20;
    private static final int LOG_LIMIT = 512 << 10;
    private static final String INVALID = "无法核对待重放的隔离源码与本版清单。";
    private final Map<String, byte[]> material = new HashMap<>();
    private final Path installation;
    private final List<Step> journal;
    private boolean solutionTruncated;

    /** A single use continuation, held only while the pilot freezes the approved source. */
    static final class Start {
        private final Path paper;
        private final NativeToolEvidence tools;
        private final String digest;
        private WindowsProofReplay replay;
        private final List<Observation> observations;

        private Start(Path paper, NativeToolEvidence tools, String digest, WindowsProofReplay replay,
                      List<Observation> observations) {
            this.paper = paper;
            this.tools = tools;
            this.digest = digest;
            this.replay = replay;
            this.observations = List.copyOf(observations);
        }

        private synchronized void resume(WindowsProofReplay target, Path root, NativeToolEvidence current,
                                         List<Invocation> plan, List<Observation> completed) throws IOException {
            var started = replay;
            replay = null;
            require(started != null && paper.equals(root.toRealPath()) && tools.equals(current)
                    && started.installation.equals(target.installation)
                    && plan.subList(0, observations.size()).equals(NativeLeanCommands.isolatedStart())
                    && digest.equals(sha256(target.material.remove("Solution.lean"))), INVALID);
            var module = started.material.remove("Solution.olean");
            require(module != null && sha256(module).equals(started.journal.getLast().oleanSha256()), INVALID);
            target.material.put("Solution.olean", module);
            target.journal.addAll(started.journal);
            completed.addAll(observations);
        }
    }

    static AutomaticLeanTrial.Prepared begin(Path paper, String lock, String solution)
            throws IOException, InterruptedException {
        var root = NativeProofReplay.locate(paper, lock);
        var tools = NativeToolEvidence.capture(root);
        var preflight = new WindowsProofReplay(root, new ArrayList<>());
        var actions = NativeLeanCommands.isolatedStart();
        var completed = new ArrayList<Observation>();
        for (int i = 0; i < 2; i++) completed.add(preflight.observe(actions.get(i)));
        LocalProofVerifier.versions(completed.get(0), completed.get(1), lock);
        var bytes = solution.getBytes(UTF_8);
        preflight.material.put("Solution.lean", bytes);
        try {
            completed.add(preflight.observe(actions.getLast()));
        } catch (IOException invalid) {
            Step failed = preflight.journal.getLast();
            if (failed.exitCode() == null) throw invalid;
            return new AutomaticLeanTrial.Prepared(AutomaticLeanTrial.compilerFeedback(failed, false, preflight.solutionTruncated), null);
        }
        var step = preflight.journal.getLast();
        require(tools.equals(NativeToolEvidence.capture(root)), INVALID);
        var result = AutomaticLeanTrial.compilerFeedback(step, AutomaticLeanTrial.completeSource(solution),
                preflight.solutionTruncated);
        var start = result.clean() ? new Start(paper.toRealPath(), tools, sha256(bytes), preflight, completed) : null;
        return new AutomaticLeanTrial.Prepared(result, start);
    }

    WindowsProofReplay(Path installation, List<Step> journal) {
        this.installation = installation;
        this.journal = journal;
    }

    Attempt run(ProofSource source, List<String> targets, List<Invocation> plan, Path paper,
                NativeToolEvidence tools, Start start) throws IOException, InterruptedException {
        try {
            var frame = new String(source.payload(), US_ASCII).split("\n", 8);
            require(frame.length == 7 && frame[6].isEmpty(), INVALID);
            var f = source.inputs();
            var decoder = Base64.getDecoder();
            var challenge = decoder.decode(frame[2]);
            var solution = decoder.decode(frame[3]);
            var config = decoder.decode(frame[4]);
            require(sha256(challenge).equals(f.challengeSha256()) && sha256(solution).equals(f.solutionSha256())
                    && sha256(config).equals(f.configSha256()) && Formalization.JSON.readTree(config).equals(source.config())
                    && List.copyOf(ProofSource.matchingHeaders(challenge, solution, false).keySet()).equals(targets), INVALID);
            var audit = new StringBuilder(new String(solution, UTF_8)).append('\n');
            for (String name : targets) audit.append("#print axioms ").append(name).append('\n');
            byte[] text = audit.toString().getBytes(UTF_8);
            require(java.util.Arrays.equals(decoder.decode(frame[5]), text), INVALID);
            material.put("Symbols.txt", WindowsLeanExporter.symbols(NativeLeanCommands.symbols(targets, Formalization.AXIOMS)));
            material.put("Challenge.lean", challenge);
            material.put("Solution.lean", solution);
            material.put("comparator.json", config);
            material.put("Audit.lean", NativeLeanCommands.moduleAudit(targets));
        } catch (IllegalArgumentException malformed) {
            throw new LocalProofVerifier.Diagnostic(INVALID);
        }
        var completed = new ArrayList<Observation>();
        if (start != null) start.resume(this, paper, tools, plan, completed);
        for (var action : plan.subList(completed.size(), plan.size())) {
            if (Thread.interrupted()) throw new InterruptedException();
            try {
                completed.add(observe(action));
            } catch (IOException | RuntimeException failed) {
                if (Thread.interrupted()) throw new InterruptedException();
                String reason = "本机 Lean 核验未完成（" + action.name() + "）。请核对工具链和本版证明。";
                if (action.name().equals("compare")) return new Attempt(completed, reason);
                throw new LocalProofVerifier.Diagnostic(reason);
            }
        }
        return new Attempt(completed, "");
    }

    private Map<String, byte[]> inputs(String action) throws IOException {
        List<String> names = switch (action) {
            case "leanVersion", "lakeVersion" -> List.of();
            case "audit" -> List.of("Audit.lean", "Solution.olean");
            case "challenge" -> List.of("Challenge.lean");
            case "solution" -> List.of("Solution.lean");
            case "exportChallenge" -> List.of("Challenge.olean", "Symbols.txt");
            case "exportSolution" -> List.of("Solution.olean", "Symbols.txt");
            case "replay" -> List.of("Solution.ndjson");
            case "compare" -> List.of("Challenge.ndjson", "Solution.ndjson", "comparator.json");
            default -> throw new LocalProofVerifier.Diagnostic(INVALID);
        };
        var files = new HashMap<String, byte[]>();
        for (var name : names) {
            // The exporter must read exactly the module we supplied to the axiom check.
            boolean retain = action.equals("replay") || name.equals("Symbols.txt")
                    || action.equals("audit") && name.equals("Solution.olean");
            var data = retain ? material.get(name) : material.remove(name);
            require(data != null && data.length > 0, INVALID);
            files.put(name, data);
        }
        return files;
    }

    private Observation observe(Invocation action) throws IOException, InterruptedException {
        String artifact = switch (action.name()) {
            case "challenge" -> "Challenge.olean";
            case "solution" -> "Solution.olean";
            default -> "";
        };
        long start = System.nanoTime();
        WindowsVerifier.Result result = null;
        String module = "";
        boolean ok = false;
        try {
            var files = inputs(action.name());
            boolean export = !action.output().isEmpty();
            int max = export ? EXPORT_LIMIT : switch (action.name()) {
                case "audit", "compare" -> Math.max(LOG_LIMIT, Formalization.readBudget());
                default -> LOG_LIMIT;
            };
            result = WindowsVerifier.run(installation, action.argv(), files, artifact, 120_000, max);
            if (action.name().equals("solution")) solutionTruncated = result.truncated();
            require(result.exitCode() == 0 && !result.timedOut() && !result.truncated()
                    && result.stderr().isEmpty(), INVALID);
            String output = result.output();
            if (export) {
                byte[] data = output.getBytes(UTF_8);
                require(data.length > 0, INVALID);
                material.put(action.output(), data);
                output = "sha256:" + sha256(data);
            } else {
                ProofExecution.diagnostics(output, action.name().equals("challenge"));
            }
            if (!artifact.isEmpty()) {
                byte[] data = result.artifact();
                require(data != null && data.length > 0, INVALID);
                material.put(artifact, data);
                module = sha256(data);
            }
            ok = true;
            return new Observation(0, false, output);
        } finally {
            String err = result == null ? "" : result.stderr();
            String detail = ok || result == null ? "" : NativeLeanProcess.filterDiagnostics(
                    (action.output().isEmpty() ? result.output() : "") + "\n" + err);
            if (result != null && result.truncated()) detail = "本机输出截断，不能完整核对。\n" + detail;
            journal.add(new Step(action.name(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start),
                    result == null ? null : result.exitCode(), result != null && result.timedOut(), module,
                    err.isEmpty() ? "" : sha256(err.getBytes(UTF_8)), detail));
        }
    }
}
