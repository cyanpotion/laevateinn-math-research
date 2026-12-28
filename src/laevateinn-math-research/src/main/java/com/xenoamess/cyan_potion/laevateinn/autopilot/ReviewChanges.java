package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/** Compare the edition that received an outstanding automatic comment with the frozen manuscript. */
final class ReviewChanges {
    private final int oldEdition, edition;
    private final List<String> oldLines, lines;
    private final String prior, current;
    private final List<Change> changes = new ArrayList<>();

    // Both ranges are half-open. An empty new range means a whole passage was removed.
    private record Change(int oldStart, int oldEnd, int start, int end) {}

    ReviewChanges(int oldEdition, String original, int edition, String frozen) throws IOException {
        OutboundMaterial.check(original, true);
        this.oldEdition = oldEdition;
        this.edition = edition;
        oldLines = original.lines().toList();
        lines = frozen.lines().toList();
        prior = ReviewStage.withoutWhitespace(original);
        current = ReviewStage.withoutWhitespace(frozen);
        if (!prior.equals(current)) compare();
    }

    // Match unchanged lines in order. Consume each position once instead of allocating a matrix
    // for the two full manuscripts. Repeated lines can give more than one valid alignment.
    private void compare() {
        var positions = new HashMap<String, ArrayDeque<Integer>>();
        for (int i = 0; i < lines.size(); i++) {
            String line = ReviewStage.withoutWhitespace(lines.get(i));
            if (!line.isEmpty()) positions.computeIfAbsent(line, _ -> new ArrayDeque<>()).add(i);
        }
        int oldStart = 0, start = 0;
        for (int i = 0; i < oldLines.size(); i++) {
            var matches = positions.get(ReviewStage.withoutWhitespace(oldLines.get(i)));
            if (matches == null) continue;
            while (!matches.isEmpty() && matches.getFirst() < start) matches.removeFirst();
            if (matches.isEmpty()) continue;
            int next = matches.removeFirst();
            add(oldStart, i, start, next);
            oldStart = i + 1;
            start = next + 1;
        }
        add(oldStart, oldLines.size(), start, lines.size());
    }

    private void add(int oldStart, int oldEnd, int start, int end) {
        while (oldStart < oldEnd && oldLines.get(oldStart).isBlank()) oldStart++;
        while (start < end && lines.get(start).isBlank()) start++;
        if (oldStart != oldEnd || start != end) changes.add(new Change(oldStart, oldEnd, start, end));
    }

    String material() throws IOException {
        if (changes.isEmpty()) return "";
        var out = new StringBuilder("\n第 ").append(oldEdition).append(" 版与第 ").append(edition)
                .append(" 版的正文对照。旧、新分别标出各版行号，邻为删除处保留的本版原文。\n");
        for (var change : changes) {
            out.append("〔对照〕\n");
            for (int i = change.oldStart; i < change.oldEnd; i++) append(out, "旧", oldLines, i);
            if (change.start == change.end) {
                for (int i : neighbours(change.start)) append(out, "邻", lines, i);
            } else {
                for (int i = change.start; i < change.end; i++) append(out, "新", lines, i);
            }
        }
        String text = out.toString();
        OutboundMaterial.check(text, true);
        return text;
    }

    private static void append(StringBuilder out, String side, List<String> source, int index) {
        out.append(side).append(' ').append(index + 1).append("  ").append(source.get(index)).append('\n');
    }

    private List<Integer> neighbours(int position) {
        var result = new ArrayList<Integer>(2);
        int previous = position - 1;
        while (previous >= 0 && lines.get(previous).isBlank()) previous--;
        if (previous >= 0) result.add(previous);
        if (position < lines.size()) result.add(position);
        return result;
    }

    boolean added(String excerpt) {
        return !prior.contains(ReviewStage.withoutWhitespace(excerpt));
    }

    // Both citations must locate one displayed change. Whether it resolves the issue is the
    // coordinator's judgment, recorded separately from these mechanical checks.
    String evidence(String before, String excerpt) {
        if (current.contains(ReviewStage.withoutWhitespace(before))) return null;
        String evidence = null;
        for (var change : changes) {
            int old = locate(oldLines, change.oldStart, change.oldEnd, before);
            if (old == ABSENT) continue;
            int now = change.start == change.end ? neighbour(change.start, excerpt)
                    : locate(lines, change.start, change.end, excerpt);
            if (now == ABSENT) continue;
            if (old == AMBIGUOUS || now == AMBIGUOUS || evidence != null) return null;
            evidence = "第 " + oldEdition + " 版第 " + (old + 1) + " 行「" + before
                    + "」 → 第 " + edition + " 版第 " + (now + 1) + " 行「" + excerpt + "」";
        }
        return evidence;
    }

    private static final int ABSENT = -1, AMBIGUOUS = -2;

    private int neighbour(int position, String excerpt) {
        var adjacent = neighbours(position);
        return adjacent.isEmpty() ? ABSENT : locate(lines, adjacent.getFirst(), adjacent.getLast() + 1, excerpt);
    }

    private static int locate(List<String> lines, int start, int end, String excerpt) {
        int match = ABSENT;
        for (int i = start; i < end; i++) {
            if (!lines.get(i).contains(excerpt)) continue;
            if (match != ABSENT) return AMBIGUOUS;
            match = i;
        }
        return match;
    }
}
