package com.xenoamess.cyan_potion.laevateinn.claims;

import com.xenoamess.cyan_potion.laevateinn.claims.ClaimForm.Entry;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/** Adjacent annotations only. A changed entry prompts review, without asserting truth or proof coverage. */
final class ClaimChanges {
    private static final int DETAIL_LIMIT = 20;

    private ClaimChanges() { }

    static String report(List<Entry> previous, List<Entry> current) {
        var old = index(previous);
        var now = index(current);
        var users = new HashMap<String, List<String>>();
        var reasons = new LinkedHashMap<String, String>();
        int added = 0, moved = 0;
        for (Entry row : now.values()) {
            for (String dependency : row.dependencies()) {
                users.computeIfAbsent(dependency, ignored -> new ArrayList<>()).add(row.id());
            }
            Entry before = old.get(row.id());
            if (before == null) {
                added++;
                reasons.put(row.id(), "新增，待核对");
                continue;
            }
            var changes = new ArrayList<String>();
            if (!before.statement().equals(row.statement())) changes.add("结论");
            if (!before.premises().equals(row.premises())) changes.add("前提");
            if (!Set.copyOf(before.dependencies()).equals(Set.copyOf(row.dependencies()))) changes.add("依赖");
            if (!before.evidence().equals(row.evidence())) changes.add("证据");
            if (!before.lean().equals(row.lean())) changes.add("Lean 声明名");
            if (!changes.isEmpty()) {
                reasons.put(row.id(), String.join("、", changes) + "有变，待复核");
            } else if (!Set.copyOf(before.lines()).equals(Set.copyOf(row.lines()))) {
                moved++;
            }
        }
        int edited = reasons.size() - added;
        for (String id : old.keySet()) if (!now.containsKey(id)) reasons.put(id, "已移除");

        // Changed dependency lists already count as edits. Follow current users once per ID.
        int direct = reasons.size();
        int removed = direct - added - edited;
        var pending = new ArrayDeque<>(reasons.keySet());
        while (!pending.isEmpty()) {
            String source = pending.removeFirst();
            for (String id : users.getOrDefault(source, List.of())) {
                if (reasons.putIfAbsent(id, "依赖 " + source + "，待复核") == null) pending.addLast(id);
            }
        }

        var text = new StringBuilder("与上一版清单相比，新增 " + added + " 项，移除 " + removed
                + " 项，改动 " + edited + " 项。另有 " + (reasons.size() - direct) + " 项受依赖变化影响。");
        if (moved > 0) text.append("\n有 ").append(moved).append(" 项仅行号改变，移行本身不触发复核。");
        reasons.entrySet().stream().limit(DETAIL_LIMIT).forEach(item -> {
            Entry before = old.get(item.getKey()), row = now.get(item.getKey());
            text.append('\n').append(item.getKey()).append(" · ").append(item.getValue());
            if (before != null) text.append("，上版第 ").append(before.displayLines()).append(" 行");
            if (row == null) {
                text.append("。请核对是否漏标或改号。");
                return;
            }
            text.append("，本版第 ").append(row.displayLines()).append(" 行");
            var missing = new ArrayList<String>();
            if (row.statement().isBlank()) missing.add("结论");
            if (row.premises().isBlank()) missing.add("前提");
            if (row.evidence().isBlank()) missing.add("证据位置");
            if (row.lean().isBlank()) missing.add("Lean 声明名");
            if (!missing.isEmpty()) text.append("。请补充").append(String.join("、", missing)).append("。");
        });
        if (reasons.size() > DETAIL_LIMIT) text.append("\n仅列出前 ").append(DETAIL_LIMIT).append(" 项。");
        return text.toString();
    }

    private static LinkedHashMap<String, Entry> index(List<Entry> entries) {
        var claims = new LinkedHashMap<String, Entry>();
        for (Entry entry : entries) {
            if (!ClaimForm.ID.matcher(entry.id()).matches() || claims.put(entry.id(), entry) != null) {
                throw new IllegalArgumentException("无法对照无效或重复的结论编号。");
            }
        }
        return claims;
    }
}
