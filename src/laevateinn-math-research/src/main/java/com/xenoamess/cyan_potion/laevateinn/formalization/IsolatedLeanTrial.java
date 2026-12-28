package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.regex.Pattern;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Disposable single-file compilation. No child output, files or exit codes are proof evidence. */
public final class IsolatedLeanTrial {
    private static final int MAX_BYTES = 1024 * 1024;
    private static final String LEAN = File.separatorChar == '\\' ? "tools\\bin\\lean.exe" : "./tools/bin/lean";
    private static final Pattern VERSION = Pattern.compile("exit=0\nLean \\(version 4\\.37\\.1, [^\\r\\n]+\\)\\R?");
    private static final String UNAVAILABLE = "未能完成隔离试编。请核对本篇版本锁、Lean 4.37.1 工具链和研究隔离环境。";
    private static final String SCOPE = "\n退出码不能证明结论成立。仅试编 Solution.lean，未审计公理、未运行 Comparator，不产生核定或通过记录。";

    private IsolatedLeanTrial() {}

    /** The paper supplies only its version lock. No earlier workspace, imports or command strings are reused. */
    public static String compile(Path paper, String solution) throws InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        if (solution == null || solution.length() > MAX_BYTES || solution.isBlank() || solution.indexOf('\0') >= 0
                || !UTF_8.newEncoder().canEncode(solution) || solution.getBytes(UTF_8).length > MAX_BYTES)
            return "未试编。请提供非空、有效且不超过 1 MiB 的 UTF-8 源码。";
        try {
            Path parent = Path.of(System.getProperty("java.io.tmpdir", ""));
            if (paper == null || !parent.isAbsolute() || parent.toRealPath().startsWith(paper.toRealPath()))
                return UNAVAILABLE;
            String lock = LeanToolchains.readLock(paper).orElseThrow(IOException::new);
            if (!"v4.37.1".equals(LeanToolchains.choose(lock).version())) return UNAVAILABLE;
            String report;
            try (var work = PaperWorkspace.open(parent, "", lock, () -> true)) {
                work.restore(new ProofScratch.Draft("", solution));
                var tools = work.tools();
                if (!VERSION.matcher(run(tools, "version", LEAN + " --version")).matches()) return UNAVAILABLE;
                // Arbitrary Lean can modify its own copy. Never run another command or import a file after this.
                report = run(tools, "trial", LEAN + " --root=lean --json lean/Solution.lean");
            }
            if (Thread.interrupted()) throw new InterruptedException();
            if (LeanToolchains.readLock(paper).filter(lock::equals).isEmpty()) return UNAVAILABLE;
            return describe(solution, report) + SCOPE;
        } catch (IOException | IllegalArgumentException | SecurityException invalid) {
            if (Thread.interrupted()) throw new InterruptedException();
            return UNAVAILABLE;
        }
    }

    private static String run(ResearchTools tools, String id, String command) throws IOException, InterruptedException {
        return tools.call(id, "run_shell", JsonNodeFactory.instance.objectNode().put("command", command));
    }

    // Only the first line is framed by PaperWorkspace. A program can print arbitrary JSON or exit early.
    static String describe(String solution, String report) {
        if (report.equals("exit=0\n")) return "隔离试编进程以退出码 0 结束。";
        if (report.startsWith("exit=0\n")) return "隔离试编进程返回 0 并有输出，请检查警告和占位证明。";
        if (report.startsWith("exit=-1 timeout\n") || report.startsWith("exit=-1 timeout truncated\n"))
            return "隔离试编超时，未能完成。";
        if (report.startsWith("exit=0 truncated\n") || report.startsWith("exit=1 truncated\n"))
            return "隔离试编输出超过上限，未能完成诊断。";
        if (!report.startsWith("exit=1\n")) return UNAVAILABLE;
        String failed = "隔离试编进程返回 1。";
        long lines = solution.lines().count();
        try {
            for (String line : report.substring("exit=1\n".length()).lines().toList()) {
                if (line.isBlank()) continue;
                var event = JSON.readTree(line);
                if (!"lean/Solution.lean".equals(event.path("fileName").textValue())) return failed;
                if (!"error".equals(event.path("severity").textValue())) continue;
                var at = event.path("pos").path("line");
                if (!at.isInt() || at.intValue() < 1 || at.intValue() > lines) return failed;
                return failed + "请核对进程报告的源码第 " + at.intValue() + " 行。";
            }
        } catch (IOException invalid) {
            // Diagnostics may contain private source text or paths. Never quote them.
        }
        return failed;
    }
}
