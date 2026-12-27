package com.xenoamess.cyan_potion.laevateinn;

/** Read-only notes in the local manuscript form. Never put the result in a session message or report. */
final class StudioArticleComparison {
    private static final int MAX_TEXT = 200_000, MAX_LINES = 20_000, MAX_PAIRS = 24;

    private StudioArticleComparison() { }

    static String notes(int edition, String saved, String failed) {
        String[] before = saved.split("\\r\\n|\\r|\\n", 2);
        String[] after = failed.split("\\r\\n|\\r|\\n", 2);
        var result = new StringBuilder("第 ").append(edition).append(" 版与未保存稿对照  ·  仅反映打开时的差异\n");
        if (before[0].equals(after[0])) result.append("标题未变\n");
        else pair(result, "标题", before[0], "标题", after[0]);
        String original = before.length == 2 ? before[1] : "";
        String revised = after.length == 2 ? after[1] : "";
        if (original.equals(revised)) return result.append("正文未变").toString();
        result.append("− 已存稿    + 未保存稿    正文行号不计标题\n");
        // The form lays out all its notes when opened. Bound both the alignment work and the preview.
        if (original.length() > MAX_TEXT || revised.length() > MAX_TEXT
                || original.lines().limit(MAX_LINES + 1).count() > MAX_LINES
                || revised.lines().limit(MAX_LINES + 1).count() > MAX_LINES) {
            var a = original.lines().iterator();
            var b = revised.lines().iterator();
            for (int line = 1; a.hasNext() || b.hasNext(); line++) {
                String old = a.hasNext() ? a.next() : null;
                String next = b.hasNext() ? b.next() : null;
                if (old != null && old.equals(next)) continue;
                result.append("稿件较长，仅列首个不同位置。\n");
                pair(result, "正文 " + line, old, "正文 " + line, next);
                return result.toString();
            }
            return result.append("正文仅换行方式或末尾换行不同。").toString();
        }
        var changes = new StudioDiff(original, revised);
        var a = original.lines().toList();
        var b = revised.lines().toList();
        int oldLine = 0, newLine = 0, pairs = 0;
        for (int page = 0; page < changes.pages(); page++) {
            for (var row : changes.pageRows(page)) {
                // StudioDiff can wrap one line over several pages. Show its original text only once.
                if (row.oldLine() <= oldLine && row.newLine() <= newLine) continue;
                if (++pairs > MAX_PAIRS) return result.append("仅列前 ").append(MAX_PAIRS).append(" 组改动。").toString();
                String old = row.oldLine() > oldLine ? a.get(row.oldLine() - 1) : null;
                String next = row.newLine() > newLine ? b.get(row.newLine() - 1) : null;
                oldLine = Math.max(oldLine, row.oldLine());
                newLine = Math.max(newLine, row.newLine());
                pair(result, "正文 " + oldLine, old, "正文 " + newLine, next);
            }
        }
        if (pairs == 0) result.append("正文仅换行方式或末尾换行不同。");
        return result.toString();
    }

    private static void pair(StringBuilder out, String left, String before, String right, String after) {
        int first = 0;
        if (before != null && after != null) {
            while (first < before.length() && first < after.length()
                    && before.charAt(first) == after.charAt(first)) first++;
        }
        if (before != null) out.append("− ").append(left).append("  ").append(sample(before, first)).append('\n');
        if (after != null) out.append("+ ").append(right).append("  ").append(sample(after, first)).append('\n');
    }

    // Keep the first changed symbol in view even in an unusually long paragraph or formula.
    private static String sample(String line, int first) {
        if (line.isEmpty()) return "（空行）";
        int start = line.length() <= 128 ? 0 : Math.max(0, first - 32);
        if (start > 0 && Character.isLowSurrogate(line.charAt(start))) start--;
        int end = Math.min(start + 128, line.length());
        if (end < line.length() && Character.isLowSurrogate(line.charAt(end))) end++;
        String text = line.substring(start, end).replace('\t', '⇥').replaceAll("[\\p{Cf}\\p{Zl}\\p{Zp}]", "\uFFFD");
        return (start > 0 ? "…" : "") + text + (end < line.length() ? "…" : "");
    }
}
