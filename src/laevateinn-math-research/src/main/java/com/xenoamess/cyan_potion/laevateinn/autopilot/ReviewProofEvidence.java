package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.formalization.DeclarationNames;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Links an editor's resolution to the current proof already verified by ProofStage.forPeerReview. */
final class ReviewProofEvidence {
    private static final Pattern UNSAFE = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]");
    private static final String UNAVAILABLE = "无法核对本版证明映射和执行记录，请重新核验本版证明。";
    private static final String TARGETS = "请在 proofTargets 中逐项填写本版 claims.json 的 target 声明名，"
            + "使用非空字符串数组，不重复。每项都须有有效的正文行号。";
    private static final String EXCERPT = "请在 excerpt 逐字摘录 proofTargets 中至少一项的正文行或论证起始行，"
            + "从 claims.json 的 lines 或 evidenceLine 定位，摘句不得跨行。";

    private record Location(List<Integer> lines, int evidenceLine) {}

    private final List<String> body;
    private final Map<String, Location> locations;
    private final String executionHash;

    private ReviewProofEvidence(List<String> body, Map<String, Location> locations, String executionHash) {
        this.body = body;
        this.locations = locations;
        this.executionHash = executionHash;
    }

    static ReviewProofEvidence read(String body, String locations, String execution) throws IOException {
        if (body == null || locations == null || execution == null || execution.isBlank()) throw new IOException(UNAVAILABLE);
        JsonNode claims;
        try {
            claims = ProofStageInventory.JSON.readTree(locations);
        } catch (IOException invalid) {
            // Parser errors can contain fragments of the frozen manuscript or its proof.
            throw new IOException(UNAVAILABLE);
        }
        if (claims == null || !claims.isArray()) throw new IOException(UNAVAILABLE);
        var lines = body.lines().toList();
        var index = new HashMap<String, Location>();
        for (var claim : claims) {
            String target = claim.path("target").textValue();
            if (!DeclarationNames.source(target) || !claim.path("lines").isArray() || index.containsKey(target)) {
                throw new IOException(UNAVAILABLE);
            }
            var mapped = new LinkedHashSet<Integer>();
            for (var coordinate : claim.path("lines")) {
                int line = line(coordinate, lines);
                if (line != 0) mapped.add(line);
            }
            index.put(target, new Location(List.copyOf(mapped), line(claim.path("evidenceLine"), lines)));
        }
        return new ReviewProofEvidence(lines, index, ProofStageInventory.hash(execution.getBytes(UTF_8)));
    }

    private static int line(JsonNode number, List<String> body) {
        if (!number.isIntegralNumber() || !number.canConvertToInt()) return 0;
        int line = number.intValue();
        return line > 0 && line <= body.size() && !body.get(line - 1).isBlank() ? line : 0;
    }

    String evidence(JsonNode targets, String excerpt) throws StageReply.Invalid {
        if (targets == null || !targets.isArray() || targets.isEmpty()) throw new StageReply.Invalid(TARGETS);
        if (excerpt == null || excerpt.isBlank() || UNSAFE.matcher(excerpt).find()) throw new StageReply.Invalid(EXCERPT);
        var seen = new HashSet<String>();
        var declarations = new StringJoiner("、");
        int match = 0;
        for (var node : targets) {
            String target = node.textValue();
            var location = locations.get(target);
            if (location == null || location.lines.isEmpty() || !seen.add(target)) throw new StageReply.Invalid(TARGETS);
            var coordinates = new StringJoiner("、");
            for (int line : location.lines) {
                coordinates.add("L" + line);
                if (match == 0 && body.get(line - 1).contains(excerpt)) match = line;
            }
            int start = location.evidenceLine;
            if (start != 0) {
                coordinates.add("论证 L" + start);
                if (match == 0 && body.get(start - 1).contains(excerpt)) match = start;
            }
            declarations.add(target + "（" + coordinates + "）");
        }
        if (match == 0) throw new StageReply.Invalid(EXCERPT);
        // Only syntax-checked names, line numbers and the digest enter the single-line review form.
        return "本版 Lean 声明 " + declarations + " · 摘句 L" + match + " · execution.json SHA-256 " + executionHash;
    }
}
