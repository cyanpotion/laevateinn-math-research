package com.xenoamess.cyan_potion.laevateinn.formalization;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.xenoamess.cyan_potion.laevateinn.formalization.ProofSandbox.Observation;
import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;

import java.io.IOException;
import java.nio.file.Path;

import static com.xenoamess.cyan_potion.laevateinn.formalization.Formalization.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Type checking only. Never writes evidence, creates a review or feeds diagnostics to a model. */
public final class ProofTrial {
    private static final String INCOMPLETE = "试编未完成。请核对本篇 Lean 版本、工具链和暂存证明后重试。";
    private static final String SCOPE = "\n仅在本机试编，未核定全文，未运行 Comparator，不产生通过记录。";

    private ProofTrial() {}

    public static String compile(Path profile, Path paper, ProofDraft draft) throws InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        String failure = "未试编。请核对本篇版本锁和本机 Lean 工具链。";
        try {
            if (!NativeProofReplay.selected(profile, paper))
                return "未试编。当前使用隔离环境，试编暂存只支持本机原生 Lean。";
            String lock = LeanToolchains.readLock(paper).orElseThrow(IOException::new);
            Path tools = NativeProofReplay.locate(paper, lock);
            var before = NativeToolEvidence.capture(tools);
            failure = INCOMPLETE;
            var report = NativeLeanProcess.trial(tools, draft, lock);
            if (Thread.interrupted()) throw new InterruptedException();
            if (!before.equals(NativeToolEvidence.capture(tools)) || !NativeProofReplay.selected(profile, paper)
                    || LeanToolchains.readLock(paper).filter(lock::equals).isEmpty()) return INCOMPLETE;
            return describe(draft, report) + SCOPE;
        } catch (IOException | RuntimeException invalid) {
            if (Thread.interrupted()) throw new InterruptedException();
            return failure;
        }
    }

    // Lean may report several errors out of source order. Never echo an arbitrary tool message or file name.
    static String describe(ProofDraft draft, Observation report) {
        if (report.timedOut() || (report.exitCode() != 0 && report.exitCode() != 1)) return INCOMPLETE;
        String[] lines = new String(draft.files().get("lean/Solution.lean"), UTF_8).lines().toArray(String[]::new);
        int[] headers = new int[lines.length + 1];
        for (int i = 1; i <= lines.length; i++)
            headers[i] = lines[i - 1].startsWith("theorem ") ? i : headers[i - 1];
        int first = 0;
        boolean unsolved = false;
        String reason = "";
        var reader = JSON.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        try {
            for (String line : report.output().lines().toList()) {
                if (line.isBlank()) continue;
                var event = reader.readTree(line);
                if (!"Solution.lean".equals(event.path("fileName").textValue())) return INCOMPLETE;
                switch (event.path("severity").asText("")) {
                    case "warning", "information" -> { continue; }
                    case "error" -> {
                        var location = event.path("pos").path("line");
                        if (!location.isInt() || location.intValue() < 1 || location.intValue() > lines.length)
                            return INCOMPLETE;
                        int at = location.intValue();
                        if (headers[at] == 0) return INCOMPLETE;
                        String data = event.path("data").asText("");
                        boolean remaining = data.startsWith("unsolved goals");
                        // A failed tactic can also give an earlier, secondary unsolved goal at the theorem header.
                        if (first == 0 || headers[at] < headers[first] || (headers[at] == headers[first]
                                && (remaining == unsolved ? at < first : !remaining))) {
                            first = at;
                            unsolved = remaining;
                            reason = hint(data);
                        }
                    }
                    default -> { return INCOMPLETE; }
                }
            }
        } catch (IOException badReport) {
            return INCOMPLETE;
        }
        if (first == 0)
            return report.ok() ? "前 " + draft.declarations().size() + " 项 Lean 试编通过。" : INCOMPLETE;
        if (report.ok()) return INCOMPLETE;
        int index = 0, header = headers[first];
        for (int i = 1; i <= first; i++) if (headers[i] == i) index++;
        String part = first == header ? "命题行" : "展开后的证明第 " + (first - header) + " 行";
        return "第 " + index + " 项试编失败。请检查预览第 " + first + " 行（" + part + "）。" + reason;
    }

    private static String hint(String data) {
        if (data.startsWith("unsolved goals")) return "仍有目标未证明。";
        if (data.startsWith("Type mismatch") || data.startsWith("Application type mismatch")) return "类型不匹配。";
        if (data.startsWith("Tactic `rfl` failed")) return "等式两边不能直接用 rfl 证明相等。";
        if (data.startsWith("Tactic `rewrite` failed")) return "无法按给定等式改写当前目标。";
        return "";
    }
}
