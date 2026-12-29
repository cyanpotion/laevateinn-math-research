package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.xenoamess.cyan_potion.laevateinn.formalization.LocalProofVerifier;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.ProofScratch.Draft;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Navigation only. A shared line is not evidence of an unchanged theorem or proof. */
final class StudioProofRevisionIndex {
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final Pattern THEOREM = Pattern.compile("(?m)^\\h*+(?:public\\h++)?theorem\\h++([^\\s:({\\[]++)");
    // A bare number is eligible only immediately after a matched L marker, as in L5—7 or L5、7.
    private static final Pattern PREMISE_LINE = Pattern.compile(
            "(?:(?<![\\w./\\\\])L|\\G(?<=[0-9])[-–—、]L?)([1-9][0-9]{0,9})(?!\\w|\\.[0-9])");
    private static final int TAIL_LENGTH = 800;
    private static final String COLUMNS = "oldClaim\toldTarget\toldLine\tline\toldEvidenceLine\tevidenceLine"
            + "\tchallengeOffset\tchallengeLength\tsolutionOffset\tsolutionLength\tpremiseMoves\thint\n";

    private StudioProofRevisionIndex() {}

    // The last tool write can outlive the last complete turn. Send numeric navigation
    // hints only, never interpolate a draft's names or text into trusted instructions.
    static String resume(Draft current) {
        return "已恢复上轮未核定草稿。中断前写入的文件可能比最近报告更新。先用 research_tools.read_files "
                + "核对本版源码末段和待办对应的声明，按实际文件续写，避免重复证明。"
                + "以下是编辑前的定位提示，按 Unicode 码点从 0 计。匹配的 theorem 行数不能证明覆盖或通过。\n"
                + tail("Challenge.lean", current.challenge()) + tail("Solution.lean", current.solution())
                + inventory(current);
    }

    private static String inventory(Draft current) {
        String text = current.claims();
        if (text.isBlank()) return "本版工作区尚无清单内容。请逐步建立 lean/claims.json。\n";
        int length = text.codePointCount(0, text.length());
        String tail = "已有结论清单草稿 lean/claims.json，共 " + length + " 个码点，末段 offset="
                + Math.max(0, length - TAIL_LENGTH) + "。";
        JsonNode claims;
        try {
            claims = JSON.readTree(text);
        } catch (IOException unfinished) {
            // A partial write still has a readable tail. Never echo parser diagnostics or draft text.
            claims = null;
        }
        if (claims == null || !claims.isArray()) return tail + "请先核对 JSON 数组格式。\n";
        return tail + "数组有 " + claims.size() + " 项，续写前请核对内容与声明顺序。\n" + next(current, claims);
    }

    private static String next(Draft current, JsonNode claims) {
        int listed = claims.size();
        try {
            var headers = LocalProofVerifier.reviewHeaders(
                    current.challenge().getBytes(UTF_8), current.solution().getBytes(UTF_8));
            if (listed >= headers.size()) return "";
            var names = List.copyOf(headers.keySet());
            for (int i = 0; i < listed; i++) {
                if (!names.get(i).equals(claims.get(i).path("target").textValue())) return "";
            }
            int[] questions = offsets(current.challenge(), names);
            int[] proofs = offsets(current.solution(), names);
            if (questions == null || proofs == null) return "";
            return "按声明名顺序，下一未列项为第 " + (listed + 1) + " 项，lean/Challenge.lean offset="
                    + questions[listed] + "，lean/Solution.lean offset=" + proofs[listed] + "。\n";
        } catch (IOException incomplete) {
            return "";
        }
    }

    private static String tail(String file, String source) {
        if (source.isEmpty()) return "lean/" + file + " 尚未写入。\n";
        var headers = THEOREM.matcher(source);
        int count = 0, last = 0;
        while (headers.find()) {
            count++;
            last = headers.start();
        }
        return "lean/" + file + " 匹配 " + count + " 行"
                + (count == 0 ? "" : "，最后一处 offset=" + source.codePointCount(0, last)) + "。\n";
    }

    // Align equal lines in order, using only unique, nonblank lines to resynchronise
    // after an edit. Ambiguous repeated lines stay inside the suggested review span.
    static String changes(String before, String after) {
        var old = before.lines().toList();
        var revised = after.lines().toList();
        if (old.equals(revised)) return "";
        var from = positions(old);
        var to = positions(revised);
        var spans = new StringBuilder();
        int left = 0, right = 0;
        for (int i = 0; i < old.size(); i++) {
            int next = locate(old, from, to, i + 1) - 1;
            if (next < right) continue;
            span(spans, old, revised, left, i, right, next);
            left = i + 1;
            right = next + 1;
        }
        span(spans, old, revised, left, old.size(), right, revised.size());
        return "正文改动定位（旧版行号→本版行号，— 表示该侧为空）：" + spans
                + "。先核对这些位置及依赖，注意新增、删除和移位。重复行可能一并标出。"
                + "行号只用于导航，仍须逐项核对本版全文。\n";
    }

    private static void span(StringBuilder spans, List<String> old, List<String> revised,
                             int first, int end, int start, int stop) {
        while (first < end && start < stop && old.get(first).equals(revised.get(start))) {
            first++;
            start++;
        }
        while (first < end && start < stop && old.get(end - 1).equals(revised.get(stop - 1))) {
            end--;
            stop--;
        }
        if (first == end && start == stop) return;
        if (!spans.isEmpty()) spans.append("、");
        spans.append(range(first, end)).append("→").append(range(start, stop));
    }

    private static String range(int start, int end) {
        if (start == end) return "—";
        return start + 1 == end ? "L" + end : "L" + (start + 1) + "–" + end;
    }

    static String build(Draft prior, Draft current, String before, String after) {
        try {
            var claims = JSON.readTree(prior.claims());
            if (claims == null || !claims.isArray() || claims.isEmpty()) return "";
            var headers = LocalProofVerifier.reviewHeaders(
                    prior.challenge().getBytes(UTF_8), prior.solution().getBytes(UTF_8));
            var names = List.copyOf(headers.keySet());
            if (claims.size() != names.size()) return "";
            int[] questions = offsets(prior.challenge(), names);
            int[] proofs = offsets(prior.solution(), names);
            if (questions == null || proofs == null) return "";

            // Only a unique claim can identify a copied row. Duplicate or Lean-only names stay reserved.
            var used = new HashMap<String, JsonNode>();
            if (current != null) {
                if (!current.claims().isBlank()) {
                    var active = JSON.readTree(current.claims());
                    if (active == null || !active.isArray()) return "";
                    for (var claim : active) {
                        String name = claim.path("target").textValue();
                        if (name != null) used.merge(name, claim, (a, b) -> MissingNode.getInstance());
                    }
                }
                reserveNames(current.challenge(), used);
                reserveNames(current.solution(), used);
            }
            var lines = before.lines().toList();
            var previous = positions(lines);
            var revised = positions(after.lines().toList());
            var out = new StringBuilder();
            for (int i = 0; i < names.size(); i++) {
                var claim = claims.get(i);
                String name = names.get(i);
                if (!name.equals(claim.path("target").textValue())) return "";
                var existing = used.get(name);
                if (existing != null && !claim.equals(existing)) continue;
                if (claim.size() != 5 || !claim.path("premises").isTextual()
                        || claim.get("premises").textValue().isBlank()) continue;
                int line = number(claim.path("line"));
                int evidence = number(claim.path("evidenceLine"));
                int newLine = locate(lines, previous, revised, line);
                int newEvidence = locate(lines, previous, revised, evidence);
                String quote = claim.path("statement").textValue();
                if (newLine < 1 || newEvidence < 1 || quote == null || quote.isBlank()
                        || !lines.get(line - 1).contains(quote)) continue;
                String moves = premiseMoves(claim.get("premises").textValue(), lines, previous, revised);
                if (existing != null && line == newLine && evidence == newEvidence && moves.isEmpty()) continue;
                if (out.isEmpty()) out.append(COLUMNS);
                out.append(i + 1).append('\t').append(name).append('\t')
                        .append(line).append('\t').append(newLine).append('\t')
                        .append(evidence).append('\t').append(newEvidence).append('\t')
                        .append(questions[i]).append('\t').append(questions[i + 1] - questions[i]).append('\t')
                        .append(proofs[i]).append('\t').append(proofs[i + 1] - proofs[i])
                        .append('\t').append(moves)
                        .append(existing == null ? "\treference\n" : "\trelocate\n");
            }
            return out.toString();
        } catch (IOException incomplete) {
            // Scratch files can be mid-edit. Omitting the optional index must preserve the drafts.
            return "";
        }
    }

    private static int number(JsonNode value) {
        return value.isInt() ? value.intValue() : 0;
    }

    private static String premiseMoves(String premises, List<String> lines,
                                       Map<String, Integer> previous, Map<String, Integer> revised) {
        var matches = PREMISE_LINE.matcher(premises);
        var moves = new LinkedHashSet<String>();
        while (matches.find()) {
            long old = Long.parseLong(matches.group(1));
            if (old > lines.size()) continue;
            int next = locate(lines, previous, revised, (int) old);
            if (next > 0 && next != old) moves.add("L" + old + "→L" + next);
        }
        return String.join(",", moves);
    }

    private static Map<String, Integer> positions(List<String> lines) {
        var result = new HashMap<String, Integer>();
        for (int i = 0; i < lines.size(); i++) result.merge(lines.get(i), i + 1, (a, b) -> 0);
        return result;
    }

    private static int locate(List<String> lines, Map<String, Integer> old, Map<String, Integer> revised, int number) {
        if (number < 1 || number > lines.size()) return 0;
        String line = lines.get(number - 1);
        if (line.isBlank() || old.get(line) != number) return 0;
        return revised.getOrDefault(line, 0);
    }

    private static void reserveNames(String source, Map<String, JsonNode> names) {
        var declarations = THEOREM.matcher(source);
        while (declarations.find()) names.putIfAbsent(declarations.group(1), MissingNode.getInstance());
    }

    // The verifier supplies the names and order. The scanner only locates the matching spans
    // in each original file, preserving CRLF and supplementary characters for read_file.
    private static int[] offsets(String source, List<String> names) {
        int[] offsets = new int[names.size() + 1];
        var declarations = THEOREM.matcher(source);
        int previous = 0;
        int position = 0;
        for (int i = 0; i < names.size(); i++) {
            if (!declarations.find() || !names.get(i).equals(declarations.group(1))) return null;
            position += source.codePointCount(previous, declarations.start());
            offsets[i] = position;
            previous = declarations.start();
        }
        if (declarations.find()) return null;
        offsets[names.size()] = position + source.codePointCount(previous, source.length());
        return offsets;
    }
}
