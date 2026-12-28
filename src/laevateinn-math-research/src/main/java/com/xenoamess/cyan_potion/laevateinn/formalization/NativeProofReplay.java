package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.provider.workspace.WindowsLakeComparator;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Inventory;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Run;
import com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.Tool;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofSandbox.Observation;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.lean.NativeLeanInventory;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier.require;
import static com.xenoamess.cyan_potion.laevateinn.formalization.NativeToolEvidence.MISSING;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** One clean local build of reviewed declarations. Both checkers consume the very same Solution export. */
final class NativeProofReplay {
    static final String ROOT = "laevateinn.proof.nativeRoot";
    private static final boolean WINDOWS = File.separatorChar == '\\';
    private static final String INVALID = "请检查本机原生工具链与临时目录，不能从论文中加载工具或构建配置。";

    // Kept per attempt so a failure partway through the plan still leaves a local accounting.
    private final List<NativeLeanProcess.Step> commands = new ArrayList<>();
    private Map<String, String> tools = Map.of();

    record Audit(int reviewedDeclarations, Map<String, String> toolSha256, List<NativeLeanProcess.Step> commands,
                 String failure) {
        String summary() {
            long completed = commands.stream().filter(step -> Integer.valueOf(0).equals(step.exitCode())
                    && !step.timedOut()).count();
            String status = "本版清单含 " + reviewedDeclarations + " 项声明。原生核验尝试 " + commands.size()
                    + " 条命令，正常退出 " + completed + " 条。";
            if (commands.isEmpty()) return status;
            var last = commands.getLast();
            if (last.timedOut()) return status + "最后一条超时。";
            if (last.exitCode() == null) return status + "最后一条未取得退出码。";
            return last.exitCode() == 0 ? status : status + "最后一条退出码 " + last.exitCode() + "。";
        }
    }

    Audit audit(int reviewedDeclarations, String failure) {
        return new Audit(reviewedDeclarations, tools, List.copyOf(commands), failure);
    }

    /** Never silently change an explicitly selected execution mode after an error. */
    static boolean selected(Path profile, Path paper) throws IOException {
        if (System.getProperty(ROOT) != null) {
            require(!ProofEnvironment.overridden(), "请只指定一套启动参数，选择原生工具链或 WSL。");
            return true;
        }
        if (WINDOWS) return ProofEnvironment.status(profile, paper) == ProofEnvironment.Status.UNSET;
        return "Linux".equals(System.getProperty("os.name")) && !Files.isExecutable(Path.of("/usr/bin/bwrap"));
    }

    List<Run> replay(Path paper, ProofSource source, Inventory inventory, List<String> issues,
                     WindowsProofReplay.Start start) throws IOException, InterruptedException {
        NativeProofInputs inputs;
        try {
            inputs = start == null ? NativeProofInputs.freeze(source) : null;
        } catch (LocalProofVerifier.Diagnostic failedReconstruction) {
            if (!WINDOWS) throw failedReconstruction;
            inputs = null;
        }
        String lock = source.inputs().toolchain();
        Path root = locate(paper, lock);
        var before = NativeToolEvidence.capture(root);
        tools = before.digests();
        var names = inventory.claims().stream().map(Formalization.Claim::target).toList();
        // Reserve room for the executable, fixed symbols and quoting before expanding any target names.
        boolean useNameFile = inputs != null && WINDOWS && names.stream().mapToLong(n -> n.length() + 3L).sum()
                + 1024 + root.toString().length() >= 32767;
        boolean isolated = inputs == null || useNameFile;
        if (isolated) require(lock.equals("leanprover/lean4:v4.37.1"), useNameFile
                ? "Windows 导出命令接近或超过长度上限。请缩短工具链目录或声明名，或使用锁定 Lean 4.37.1 的版本通过符号文件导出。"
                : "当前 Windows 隔离核验需要所选工具链为 Lean 4.37.1。");
        var plan = isolated ? NativeLeanCommands.isolatedPlan(names, Formalization.AXIOMS)
                : NativeLeanCommands.plan(root, inputs.targets(), inputs.axioms());
        var attempt = isolated ? new WindowsProofReplay(root, commands).run(source, names, plan, paper, before, start)
                : NativeLeanProcess.run(root, inputs, commands);
        require(before.equals(NativeToolEvidence.capture(root)), "重放期间工具链发生变化，请重新核对后运行。");
        var runs = isolated ? evaluate(source, inventory, names, plan, attempt, true)
                : evaluate(source, inventory, inputs, plan, attempt);
        if (!attempt.comparisonFailure().isEmpty()) issues.add(attempt.comparisonFailure());
        return runs;
    }

    static Path locate(Path paper, String lock) throws IOException {
        String property = System.getProperty(ROOT);
        String tag = LeanToolchains.choose(lock).version();
        try {
            Path root = property == null ? LeanToolchains.installed().stream()
                    .filter(choice -> tag.equals(choice.version())).map(choice -> Path.of(choice.localRoot()))
                    .findFirst().orElseThrow(() -> new LocalProofVerifier.Diagnostic(MISSING)) : Path.of(property);
            Path manuscript = paper.toRealPath();
            Path temp = Path.of(System.getProperty("java.io.tmpdir"));
            require(root.isAbsolute() && root.getParent() != null && root.equals(root.normalize())
                    && !root.startsWith(manuscript) && !manuscript.startsWith(root)
                    && !temp.startsWith(manuscript) && !temp.startsWith(root)
                    && !root.toString().startsWith("\\\\") && root.toString().indexOf(File.pathSeparatorChar) < 0, INVALID);
            for (Path dir = root; dir != null; dir = dir.getParent()) {
                require(Files.notExists(dir.resolve("paper.json"), NOFOLLOW_LINKS), INVALID);
            }
            require(RecoveryFiles.attributes(root.resolve("lib/lean")).isDirectory(), MISSING);
            if (WINDOWS) {
                var found = NativeLeanInventory.inspect(root, lock);
                require(found.filesPresent() && found.version() != NativeLeanInventory.Version.CONFLICT
                        && found.version() != NativeLeanInventory.Version.UNREADABLE, MISSING);
            }
            return root;
        } catch (LocalProofVerifier.Diagnostic problem) {
            throw problem;
        } catch (IOException | IllegalArgumentException | SecurityException invalid) {
            throw new LocalProofVerifier.Diagnostic(MISSING);
        }
    }

    private static List<String> localCommand(NativeLeanCommands.Invocation action) {
        var args = new ArrayList<>(action.argv());
        args.set(0, Path.of(args.getFirst()).getFileName().toString());
        return List.copyOf(args);
    }

    static List<Run> evaluate(ProofSource source, Inventory inventory, NativeProofInputs inputs,
                              List<NativeLeanCommands.Invocation> plan, NativeLeanProcess.Attempt attempt)
            throws IOException {
        return evaluate(source, inventory, inputs.targets(), plan, attempt, false);
    }

    private static List<Run> evaluate(ProofSource source, Inventory inventory, List<String> names,
                                      List<NativeLeanCommands.Invocation> plan, NativeLeanProcess.Attempt attempt,
                                      boolean isolated) throws IOException {
        var observations = attempt.completed();
        boolean leanOnly = !attempt.comparisonFailure().isEmpty();
        require(plan.size() == 9 && observations.size() == (leanOnly ? 8 : 9)
                && observations.stream().allMatch(Observation::ok), "本机重放步骤未全部成功。");
        var versions = LocalProofVerifier.versions(observations.get(0), observations.get(1), source.inputs().toolchain());
        var targets = LocalProofVerifier.audited(inventory, observations.get(4));
        require(names.equals(targets.stream().map(Formalization.Target::target).toList()),
                "公理审计与目标清单不一致。");
        StringBuilder trace = new StringBuilder(leanOnly ? NativeComparatorReport.LEAN_ONLY : "");
        for (int i = 0; i < observations.size(); i++) {
            var observation = observations.get(i);
            var action = plan.get(i);
            if (!action.output().isEmpty()) {
                require(observation.output().matches("sha256:[a-f0-9]{64}"), "缺少本机导出摘要。");
            }
            trace.append(String.join(" ", localCommand(action))).append(" [exit=0]\n")
                    .append(observation.output()).append('\n');
        }
        // The first eight processes, including both exports and the kernel replay, ran natively.
        // Lake's own sandbox flag for its comparison is also preserved in the raw report.
        var platform = WINDOWS ? "Windows" : "Linux";
        var log = trace.toString();
        var lean = new Run(Tool.LEAN, source.forTool(Tool.LEAN), versions.lean(), versions.lake(),
                platform, platform, true, isolated, true, localCommand(plan.get(7)), log, 0, false, targets);
        if (leanOnly) return List.of(lean);
        if (isolated) WindowsLakeComparator.verify(observations.getLast().output(), names, Formalization.AXIOMS);
        else NativeComparatorReport.verify(observations.getLast().output().getBytes(UTF_8), names, Formalization.AXIOMS);
        return List.of(lean, new Run(Tool.COMPARATOR, source.forTool(Tool.COMPARATOR), versions.lake(), versions.lake(),
                platform, platform, true, isolated, true, localCommand(plan.get(8)), log, 0, false, targets));
    }
}
