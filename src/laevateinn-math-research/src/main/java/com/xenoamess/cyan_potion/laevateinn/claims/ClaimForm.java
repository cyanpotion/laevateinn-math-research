package com.xenoamess.cyan_potion.laevateinn.claims;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** A player's local inventory. The full-width separator leaves mathematical ASCII bars intact. */
final class ClaimForm {
    static final int MAX_ENTRIES = 4096;
    static final int MAX_LINE = 8192;
    static final Pattern ID = Pattern.compile("[A-Za-z][A-Za-z0-9._-]{0,63}");
    private static final Pattern POSITION = Pattern.compile("[0-9]{1,10}");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]");

    private ClaimForm() {}

    record Entry(String id, List<Integer> lines, String statement, String premises, List<String> dependencies,
                 String evidence, String lean) {
        Entry {
            lines = List.copyOf(lines);
            if (lines.isEmpty()) throw new IllegalArgumentException("请填写正文行号。");
            dependencies = List.copyOf(dependencies);
        }

        Entry(String id, int line, String statement, String premises, List<String> dependencies,
              String evidence, String lean) {
            this(id, List.of(line), statement, premises, dependencies, evidence, lean);
        }

        public int line() { return lines.getFirst(); }

        String positions() {
            return lines.stream().map(Object::toString).collect(Collectors.joining(","));
        }

        String displayLines() {
            return lines.stream().limit(12).map(Object::toString).collect(Collectors.joining("、"))
                    + (lines.size() > 12 ? "…" : "");
        }
    }

    static String format(List<Entry> entries) {
        var out = new StringBuilder();
        for (Entry e : entries) {
            String row = String.join("｜", e.id(), e.positions(), e.statement(), e.premises(),
                    String.join(",", e.dependencies()), e.evidence(), e.lean());
            // Imported suggestions must not be able to introduce extra fields, rows or dependencies.
            if (!ID.matcher(e.id()).matches() || e.dependencies().stream().anyMatch(d -> !ID.matcher(d).matches())
                    || CONTROL.matcher(row).find() || row.chars().filter(c -> c == '｜').count() != 6) {
                throw new IllegalArgumentException("清单栏位包含无效编号、控制字符或分隔符。");
            }
            out.append(row).append('\n');
        }
        return out.toString();
    }

    static List<Entry> parse(String form, int lineCount) {
        if (form == null || lineCount < 0) throw new IllegalArgumentException("缺少表单或正文行数。");
        var rows = new LinkedHashMap<String, Entry>();
        var targets = new HashSet<String>();
        int number = 0;
        for (var lines = form.lines().iterator(); lines.hasNext();) {
            String row = lines.next();
            number++;
            if (CONTROL.matcher(row).find()) throw error(number, "请移除控制字符。");
            if (row.isBlank() || row.stripLeading().startsWith("#")) continue;
            if (rows.size() == MAX_ENTRIES) throw error(number, "清单不能超过 " + MAX_ENTRIES + " 项。");
            if (row.codePointCount(0, row.length()) > MAX_LINE) {
                throw error(number, "每行不能超过 " + MAX_LINE + " 个字符。");
            }
            String[] fields = row.split("｜", 8);
            if (fields.length != 7) throw error(number, "请用六个全角竖线「｜」分隔七栏。");
            Arrays.setAll(fields, i -> fields[i].strip());
            String id = fields[0];
            if (!ID.matcher(id).matches()) throw error(number, "编号格式无效。");
            if (rows.containsKey(id)) throw error(number, "结论编号重复。");
            if (!fields[6].isEmpty() && !targets.add(fields[6])) throw error(number, "Lean 声明名重复。");
            var positions = new LinkedHashSet<Integer>();
            for (String raw : fields[1].split("[,，]", -1)) {
                String value = raw.strip();
                if (!POSITION.matcher(value).matches()) throw error(number, "请填写正文行号，多处用逗号分隔。");
                long line = Long.parseLong(value);
                if (line < 1 || line > lineCount) throw error(number, "行号超出本版正文范围。");
                if (!positions.add((int) line)) throw error(number, "同一项中行号重复。");
            }
            List<String> deps = fields[4].isEmpty() ? List.of()
                    : Arrays.stream(fields[4].split("[,，]", -1)).map(String::strip).toList();
            if (deps.stream().anyMatch(d -> !ID.matcher(d).matches())) throw error(number, "依赖编号格式无效。");
            if (new HashSet<>(deps).size() != deps.size()) throw error(number, "同一项中依赖编号重复。");
            rows.put(id, new Entry(id, List.copyOf(positions), fields[2], fields[3], deps, fields[5], fields[6]));
        }
        checkDependencies(rows);
        return List.copyOf(rows.values());
    }

    // Peel off claims with no remaining users. This also handles long chains without recursion.
    private static void checkDependencies(Map<String, Entry> rows) {
        var users = new HashMap<String, Integer>();
        for (Entry entry : rows.values()) {
            for (String dependency : entry.dependencies()) {
                if (!rows.containsKey(dependency)) {
                    throw new IllegalArgumentException(entry.id() + " 依赖的 " + dependency + " 不在清单中。");
                }
                users.merge(dependency, 1, Integer::sum);
            }
        }
        var pending = new ArrayDeque<>(rows.keySet());
        pending.removeIf(users::containsKey);
        int remaining = rows.size();
        while (!pending.isEmpty()) {
            remaining--;
            for (String dependency : rows.get(pending.remove()).dependencies()) {
                if (users.merge(dependency, -1, Integer::sum) == 0) pending.add(dependency);
            }
        }
        if (remaining > 0) throw new IllegalArgumentException("结论清单存在循环依赖，请核对前提。");
    }

    private static IllegalArgumentException error(int line, String message) {
        return new IllegalArgumentException("清单第 " + line + " 行  " + message);
    }
}
