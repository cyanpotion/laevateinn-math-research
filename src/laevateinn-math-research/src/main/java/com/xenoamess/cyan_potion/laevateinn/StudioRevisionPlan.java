package com.xenoamess.cyan_potion.laevateinn;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** A private, in-memory sequence of paragraph choices for one pair of manuscripts. */
final class StudioRevisionPlan {
    private static final String EOL = "(?:\\r\\n|\\r(?!\\n)|\\n)";
    private static final Pattern BREAK = Pattern.compile(EOL + "(?:[ \\t]*+" + EOL + ")++");
    private static final int LIMIT = 20_000;

    record Part(int number, String gap, String text) {
        String name() { return number == 0 ? "标题" : "第 " + number + " 段"; }
    }

    record Change(int slot, Part saved, Part proposed) {
        String initial() { return proposed == null ? saved.text : proposed.text; }
    }

    private final List<Part> result = new ArrayList<>();
    private final List<Change> changes = new ArrayList<>();
    private final List<String> edits = new ArrayList<>();
    private final String candidate;
    private int cursor, editLength;

    StudioRevisionPlan(String saved, String proposed) {
        candidate = proposed;
        int a = saved.indexOf('\n'), b = proposed.indexOf('\n');
        add(new Part(0, "", saved.substring(0, a)), new Part(0, "", proposed.substring(0, b)));
        var before = paragraphs(saved.substring(a + 1));
        var after = paragraphs(proposed.substring(b + 1));
        // Reuse the source view's bounded line alignment. Small integer IDs represent whole
        // paragraphs so a wrapped line or a multiline equation never becomes a separate choice.
        var ids = new HashMap<String, Integer>();
        var diff = new StudioDiff(keys(before, ids), keys(after, ids));
        int left = 0, right = 0;
        for (int page = 0; page < diff.pages(); page++) {
            for (var row : diff.pageRows(page)) {
                while (row.oldLine() > left + 1 || row.newLine() > right + 1) {
                    add(before.get(left++), after.get(right++));
                }
                add(row.oldLine() == 0 ? null : before.get(left++),
                        row.newLine() == 0 ? null : after.get(right++));
            }
        }
        while (left < before.size()) add(before.get(left++), after.get(right++));
    }

    private static List<Part> paragraphs(String text) {
        var parts = new ArrayList<Part>();
        var gaps = BREAK.matcher(text);
        int start = 0;
        String gap = "";
        while (gaps.find()) {
            if (gaps.start() == 0 || gaps.end() == text.length()) continue;
            if (parts.size() >= LIMIT - 1) throw new IllegalArgumentException("段落过多，请直接载入待修稿。");
            parts.add(new Part(parts.size() + 1, gap, text.substring(start, gaps.start())));
            gap = gaps.group();
            start = gaps.end();
        }
        parts.add(new Part(parts.size() + 1, gap, text.substring(start)));
        return parts;
    }

    private static String keys(List<Part> parts, Map<String, Integer> ids) {
        var text = new StringBuilder();
        for (var part : parts) text.append(ids.computeIfAbsent(part.text, ignored -> ids.size())).append('\n');
        return text.toString();
    }

    private void add(Part saved, Part proposed) {
        if (saved == null || proposed == null || !saved.text.equals(proposed.text)) {
            var change = new Change(result.size(), saved, proposed);
            changes.add(change);
            edits.add(change.initial());
            editLength += change.initial().length();
        } else if (saved.gap.isEmpty() && !proposed.gap.isEmpty()) {
            // An insertion before the old first paragraph supplies its previously absent separator.
            saved = proposed;
        }
        result.add(saved);
    }

    int size() { return changes.size(); }
    int done() { return cursor; }
    Change current() { return changes.get(cursor); }
    String input() { return edits.get(cursor); }

    boolean remember(String edited) {
        // A review may retain paragraphs from both drafts. Bound the accumulated edits across steps.
        int length = editLength - input().length() + edited.length();
        if (length > 2_010_000) return false;
        edits.set(cursor, edited);
        editLength = length;
        return true;
    }

    void choose(boolean accept) {
        var change = current();
        // A deletion shows the old paragraph, so editing it only affects the "keep" choice.
        Part chosen = accept ? change.proposed : change.saved;
        if (chosen != null && (accept || change.proposed == null)) {
            chosen = new Part(chosen.number, chosen.gap, input());
        }
        result.set(change.slot, chosen);
        cursor++;
    }

    void undo() {
        if (cursor > 0) cursor--;
    }

    String merged() {
        if (cursor != size()) throw new IllegalStateException("还有未核对的段落。");
        if (changes.stream().allMatch(c -> Objects.equals(result.get(c.slot), c.proposed))) return candidate;
        var text = new StringBuilder(result.getFirst().text).append('\n');
        boolean first = true;
        for (int i = 1; i < result.size(); i++) {
            Part part = result.get(i);
            if (part == null) continue;
            if (!first) text.append(part.gap.isEmpty() ? "\n\n" : part.gap);
            text.append(part.text);
            first = false;
        }
        return text.toString();
    }
}
