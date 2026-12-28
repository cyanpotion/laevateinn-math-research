package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.PaperWorkspace;

import java.io.IOException;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Disposable single-file compilation. No child output, files or exit codes are proof evidence. */
public final class IsolatedLeanTrial {
    static final String UNAVAILABLE = "未能完成隔离试编。请核对本篇版本锁、Lean 4.37.1 工具链和研究隔离环境。";
    private static final String SCOPE = "\n退出码不能证明结论成立。仅试编 Solution.lean，未审计公理、未运行 Comparator，不产生核定或通过记录。";

    private IsolatedLeanTrial() {}

    /** The paper supplies only its version lock. No earlier workspace, imports or command strings are reused. */
    public static String compile(Path paper, String solution) throws InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        if (!validSource(solution)) return "未试编。请提供非空、有效的 UTF-8 源码。";
        String report = run(paper, solution);
        return report == null ? UNAVAILABLE : describe(solution, report) + SCOPE;
    }

    static boolean validSource(String solution) {
        return solution != null && !solution.isBlank() && solution.indexOf('\0') < 0
                && UTF_8.newEncoder().canEncode(solution);
    }

    // Local-only host framing followed by untrusted compiler output. Never forward this value directly.
    static String run(Path paper, String solution) throws InterruptedException {
        try {
            Path parent = Path.of(System.getProperty("java.io.tmpdir", ""));
            if (paper == null || !parent.isAbsolute() || parent.toRealPath().startsWith(paper.toRealPath()))
                return null;
            String lock = LeanToolchains.readLock(paper).orElseThrow(IOException::new);
            if (!"v4.37.1".equals(LeanToolchains.choose(lock).version())) return null;
            String report = PaperWorkspace.trialSolution(parent, lock, solution, Formalization.readBudget());
            if (Thread.interrupted()) throw new InterruptedException();
            return LeanToolchains.readLock(paper).filter(lock::equals).isPresent() ? report : null;
        } catch (IOException | IllegalArgumentException | SecurityException invalid) {
            if (Thread.interrupted()) throw new InterruptedException();
            return null;
        }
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
