package com.xenoamess.cyan_potion.laevateinn.claims;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.StringJoiner;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.xenoamess.cyan_potion.laevateinn.claims.ClaimStore.digest;

/** Append-only observations, scoped to the paper, edition and manuscript. Never an approval. */
final class ClaimDeskFindings {
    private static final String CATEGORY = "claim-findings";
    private static final String DECISION = "# 已核对补项=";
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]");
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE).build()).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();

    private record Anchor(int line, String statement) {}
    private record Finding(int line, String statement, String target) {
        Anchor anchor() { return new Anchor(line, statement); }
        @Override public String toString() { return "Local finding"; }
    }

    private final List<Finding> items;

    private ClaimDeskFindings(List<Finding> items) {
        this.items = items;
    }

    static ClaimDeskFindings read(Path profile, String key, int lines) throws IOException {
        return new ClaimDeskFindings(decode(ProfileFiles.readFormalization(profile.toAbsolutePath().normalize(),
                CATEGORY, digest(key) + ".json"), lines));
    }

    private static List<Finding> decode(Optional<byte[]> bytes, int lines) throws IOException {
        if (bytes.isEmpty()) return List.of();
        try {
            var rows = List.of(JSON.readValue(bytes.get(), Finding[].class));
            validate(rows, lines);
            return rows;
        } catch (IOException | IllegalArgumentException | NullPointerException invalid) {
            throw new IOException("本版补核记录无法读取，请核对本机档案。");
        }
    }

    private static void validate(List<Finding> rows, int lines) throws IOException {
        for (Finding item : rows) {
            if (item.line < 1 || item.line > lines || item.statement == null || item.statement.isBlank()
                    || CONTROL.matcher(item.statement).find()
                    || item.target == null || item.target.length() > 240 || CONTROL.matcher(item.target).find()) {
                throw new IOException("请检查补核结论的行号、原文和声明名。");
            }
        }
    }

    /** Count distinct proposed targets within one reply, but do not multiply a finding on later renames. */
    static void observe(Path profile, String key, int lines, List<ClaimDesk.Row> rows) throws IOException {
        if (rows.isEmpty()) return;
        var incoming = rows.stream().flatMap(row -> row.lines().stream()
                .map(line -> new Finding(line, row.statement(), row.target()))).distinct().toList();
        validate(incoming, lines);
        ProfileFiles.updateFormalization(profile.toAbsolutePath().normalize(), CATEGORY, digest(key) + ".json", retained -> {
            var merged = new ArrayList<>(decode(retained, lines));
            var counts = new HashMap<Anchor, Integer>();
            for (var item : merged) counts.merge(item.anchor(), 1, Integer::sum);
            var known = new HashSet<>(merged);
            // Match the prior targets first. A reordered response [new, old] must retain the new name.
            for (var item : incoming) {
                if (known.contains(item)) counts.merge(item.anchor(), -1, Integer::sum);
            }
            for (var item : incoming) {
                if (!known.contains(item) && counts.merge(item.anchor(), -1, Integer::sum) < 0) merged.add(item);
            }
            return JSON.writeValueAsBytes(merged);
        });
    }

    // The player's theorem name is authoritative. A single entry may cover several occurrences,
    // but the same occurrence may only discharge one independent observation on that line.
    private List<Integer> missing(List<ClaimForm.Entry> entries) {
        var available = new HashMap<Anchor, Integer>();
        for (var entry : entries) {
            for (int line : entry.lines()) available.merge(new Anchor(line, entry.statement()), 1, Integer::sum);
        }
        var missing = new ArrayList<Integer>();
        for (int i = 0; i < items.size(); i++) {
            if (available.merge(items.get(i).anchor(), -1, Integer::sum) < 0) missing.add(i + 1);
        }
        return missing;
    }

    /** Earlier observations may be rewrites or false positives. Return only matching manuscript lines. */
    List<Integer> unlistedLines(List<ClaimForm.Entry> entries, List<String> body) {
        var omitted = missing(entries).stream().map(i -> items.get(i - 1).anchor()).toList();
        var found = matches(omitted, body);
        return omitted.stream().filter(found::contains).map(Anchor::line).toList();
    }

    static boolean allExcerptsPresent(List<ClaimForm.Entry> entries, List<String> body) {
        var excerpts = new ArrayList<Anchor>(entries.size());
        for (var entry : entries) {
            if (entry.lines().size() != 1 || entry.statement().isBlank()) return false;
            excerpts.add(new Anchor(entry.line(), entry.statement()));
        }
        return matches(excerpts, body).containsAll(excerpts);
    }

    // A whole section can occupy a single manuscript line. Scan it once for all the
    // requested excerpts while keeping duplicates and display order in the original list.
    private static Set<Anchor> matches(List<Anchor> excerpts, List<String> body) {
        var found = new HashSet<Anchor>();
        var groups = excerpts.stream().collect(Collectors.groupingBy(Anchor::line));
        groups.forEach((line, group) -> {
            String text = body.get(line - 1);
            if (group.size() == 1) {
                var only = group.getFirst();
                if (text.contains(only.statement)) found.add(only);
            } else {
                Prefix.search(text, group, found);
            }
        });
        return found;
    }

    /** Aho-Corasick over literal UTF-16 code units, with the same matching semantics as String.contains. */
    private static final class Prefix {
        private final HashMap<Character, Prefix> children = new HashMap<>();
        private Prefix suffix;
        private Anchor complete;
        private boolean visited;

        private Prefix advance(char c) {
            Prefix at = this;
            while (at.suffix != null && !at.children.containsKey(c)) at = at.suffix;
            return at.children.getOrDefault(c, at);
        }

        static void search(String text, List<Anchor> group, Set<Anchor> found) {
            var root = new Prefix();
            for (var excerpt : group) {
                if (excerpt.statement.length() > text.length()) continue;
                Prefix node = root;
                for (int i = 0; i < excerpt.statement.length(); i++)
                    node = node.children.computeIfAbsent(excerpt.statement.charAt(i), ignored -> new Prefix());
                node.complete = excerpt;
            }
            var queue = new ArrayDeque<Prefix>();
            queue.add(root);
            while (!queue.isEmpty()) {
                var node = queue.remove();
                node.children.forEach((c, child) -> {
                    child.suffix = node == root ? root : node.suffix.advance(c);
                    queue.add(child);
                });
            }
            Prefix current = root;
            for (int i = 0; i < text.length(); i++) {
                current = current.advance(text.charAt(i));
                // Existence is enough. All suffixes of a visited node were already reported.
                for (var node = current; node != null && !node.visited; node = node.suffix) {
                    node.visited = true;
                    if (node.complete != null) found.add(node.complete);
                }
            }
        }
    }

    private String item(int number) {
        var row = items.get(number - 1);
        return "# 补项 " + number + " · 正文第 " + row.line + " 行 · "
                + (row.target.isEmpty() ? "未建议声明名" : row.target) + " · " + row.statement + "\n";
    }

    String binding() {
        if (items.isEmpty()) return "";
        var text = new StringBuilder();
        for (int i = 1; i <= items.size(); i++) text.append(item(i));
        return digest(text.toString());
    }

    String template(List<ClaimForm.Entry> displayed) {
        if (items.isEmpty()) return "";
        var unlisted = missing(displayed);
        var out = new StringBuilder(unlisted.isEmpty() ? "# 下方清单已逐项列出候选，请核对数学内容。\n"
                : "# 请优先核对未按原文登记的补项编号 " + ids(unlisted) + "。\n");
        out.append("""
                # 请按行号、原文逐项登记。可自行改 Lean 声明名。同一行不同结论须分别登记。
                # 若属误报、已合并或改写，核实后在下行列出相应补项编号，升序逗号分隔。其余留空。
                """).append(DECISION).append('\n');
        // Show all observations, including previously covered ones the player might delete or reword.
        for (int i = 1; i <= items.size(); i++) out.append(item(i));
        return out.toString();
    }

    private static String ids(List<Integer> numbers) {
        var ids = new StringJoiner(",");
        numbers.forEach(n -> ids.add(n.toString()));
        return ids.toString();
    }

    String decision(List<ClaimForm.Entry> entries, String form) throws IOException {
        var omitted = missing(entries);
        var answers = form.lines().filter(line -> line.startsWith(DECISION)).toList();
        if (!(answers.isEmpty() && omitted.isEmpty()) && !answers.equals(List.of(DECISION + ids(omitted)))) {
            throw new IOException("请逐项登记补核结论，或仅在核实误报、合并及改写后列出对应补项编号。");
        }
        if (omitted.isEmpty()) return "";
        var previews = form.lines().filter(line -> line.startsWith("# 补项 ")).collect(java.util.stream.Collectors.toSet());
        for (int i : omitted) {
            if (!previews.contains(item(i).stripTrailing())) throw new IOException("补项预览已变化，请重新打开核对。");
        }
        return marker(omitted);
    }

    private String marker(List<Integer> omitted) {
        if (omitted.isEmpty()) return "";
        var preview = new StringBuilder();
        for (int i : omitted) preview.append(item(i));
        return DECISION + ids(omitted) + " " + digest(preview.toString());
    }

    Optional<String> approved(List<ClaimForm.Entry> entries, String record) {
        String expected = marker(missing(entries));
        var recorded = record.lines().filter(line -> line.startsWith(DECISION)).toList();
        if (expected.isEmpty() && recorded.isEmpty()) return Optional.of("");
        return recorded.equals(List.of(expected)) ? Optional.of(digest(expected)) : Optional.empty();
    }
}
