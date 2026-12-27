package com.xenoamess.cyan_potion.laevateinn.formalization;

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

import static com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier.require;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** One clean local build of reviewed declarations. Both checkers consume the very same Solution export. */
final class NativeProofReplay {
    static final String ROOT = "laevateinn.proof.nativeRoot";
    private static final boolean WINDOWS = File.separatorChar == '\\';
    private static final String MISSING = "未找到与本篇锁匹配的原生 Lean 工具链，请安装同版 Elan 工具链或指定可信的原生工具链根目录。";
    private static final String INVALID = "请检查本机原生工具链与临时目录，不能从论文中加载工具或构建配置。";

    private NativeProofReplay() {}

    /** Never silently change an explicitly selected execution mode after an error. */
    static boolean selected(Path profile, Path paper) throws IOException {
        if (System.getProperty(ROOT) != null) {
            require(!ProofEnvironment.overridden(), "请只指定一套启动参数，选择原生工具链或 WSL。");
            return true;
        }
        if (WINDOWS) return ProofEnvironment.status(profile, paper) == ProofEnvironment.Status.UNSET;
        return "Linux".equals(System.getProperty("os.name")) && !Files.isExecutable(Path.of("/usr/bin/bwrap"));
    }

    static List<Run> replay(Path paper, ProofSource source, Inventory inventory)
            throws IOException, InterruptedException {
        NativeProofInputs inputs = NativeProofInputs.freeze(source);
        String lock = source.inputs().toolchain();
        Path root = locate(paper, lock);
        var before = toolKeys(root);
        var plan = NativeLeanCommands.plan(root, inputs.targets(), inputs.axioms());
        var observations = NativeLeanProcess.run(root, inputs);
        require(before.equals(toolKeys(root)), "重放期间工具链发生变化，请重新核对后运行。");
        return evaluate(source, inventory, inputs, plan, observations);
    }

    private static Path locate(Path paper, String lock) throws IOException {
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

    private static List<Object> toolKeys(Path root) throws IOException {
        var keys = new ArrayList<>();
        for (String command : List.of("lean", "lake", "leanchecker", "leanexport")) {
            var tool = root.resolve("bin").resolve(command + (WINDOWS ? ".exe" : ""));
            require(Files.isRegularFile(tool, NOFOLLOW_LINKS) && Files.isExecutable(tool), MISSING);
            keys.add(RecoveryFiles.fileKey(tool));
        }
        return List.copyOf(keys);
    }

    private static List<String> localCommand(NativeLeanCommands.Invocation action) {
        var args = new ArrayList<>(action.argv());
        args.set(0, Path.of(args.getFirst()).getFileName().toString());
        return List.copyOf(args);
    }

    static List<Run> evaluate(ProofSource source, Inventory inventory, NativeProofInputs inputs,
                              List<NativeLeanCommands.Invocation> plan, List<Observation> observations)
            throws IOException {
        require(observations.size() == 9 && observations.size() == plan.size()
                && observations.stream().allMatch(Observation::ok), "本机重放步骤未全部成功。");
        var versions = LocalProofVerifier.versions(observations.get(0), observations.get(1), source.inputs().toolchain());
        var targets = LocalProofVerifier.audited(inventory, observations.get(2));
        require(inputs.targets().equals(targets.stream().map(Formalization.Target::target).toList()),
                "公理审计与目标清单不一致。");
        StringBuilder trace = new StringBuilder();
        for (int i = 0; i < plan.size(); i++) {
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
        NativeComparatorReport.verify(observations.getLast().output().getBytes(UTF_8), inputs.targets(), inputs.axioms());
        var platform = WINDOWS ? "Windows" : "Linux";
        var log = trace.toString();
        return List.of(new Run(Tool.LEAN, source.forTool(Tool.LEAN), versions.lean(), versions.lake(),
                        platform, platform, true, false, true, localCommand(plan.get(7)), log, 0, false, targets),
                new Run(Tool.COMPARATOR, source.forTool(Tool.COMPARATOR), versions.lake(), versions.lake(),
                        platform, platform, true, false, true, localCommand(plan.get(8)), log, 0, false, targets));
    }
}
