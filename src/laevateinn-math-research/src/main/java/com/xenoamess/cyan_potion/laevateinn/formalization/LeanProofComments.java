package com.xenoamess.cyan_potion.laevateinn.formalization;

/**
 * Whitespace view for the declaration scanner only. Keep character offsets for raw header
 * digests and line numbers. The compiler, comparator, axiom audit and reviewer see the original.
 */
final class LeanProofComments {
    private int depth, openedAt;

    int unclosedLine() { return depth == 0 ? 0 : openedAt; }

    String code(String line, int number) {
        if (depth == 0 && !line.contains("/-") && !line.contains("--")) return line;
        char[] view = null;
        for (int i = 0; i < line.length(); i++) {
            if (depth == 0) {
                if (line.startsWith("--", i)) return view == null ? line.substring(0, i) : new String(view, 0, i);
                // Documentation and quoted syntax are not whitespace. Leave them to the normal checks.
                if (line.startsWith("/--", i) || line.startsWith("/-!", i)) break;
                if (line.charAt(i) == '«') {
                    i = line.indexOf('»', i + 1);
                    if (i < 0) break;
                    continue;
                }
                if (line.charAt(i) == '"' || line.charAt(i) == '`') break;
                if (!line.startsWith("/-", i)) continue;
                openedAt = number;
            }
            if (view == null) view = line.toCharArray();
            view[i] = ' ';
            if (line.startsWith("/-", i)) {
                depth++;
                view[++i] = ' ';
            } else if (line.startsWith("-/", i)) {
                depth--;
                view[++i] = ' ';
            }
        }
        return view == null ? line : new String(view);
    }
}
