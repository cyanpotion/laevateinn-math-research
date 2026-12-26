package com.xenoamess.cyan_potion.laevateinn.leandesk;

import java.util.ArrayList;
import java.util.List;

/** Lexical hints only. Neither comments nor string contents are proof obligations. */
final class LeanScan {
    private final List<String> locations = new ArrayList<>();
    private int holes;
    private int audit;
    private int declarations;
    private int line = 1;
    private int commentDepth;
    private String closing;
    private boolean escapedString;

    private LeanScan() {}

    static String describe(String source) {
        var scan = new LeanScan();
        source.lines().forEach(scan::line);
        StringBuilder text = new StringBuilder("草稿 ").append(scan.line - 1).append(" 行，定理与引理关键词 ")
                .append(scan.declarations).append(" 处。待补标记 ").append(scan.holes)
                .append(" 处，公理或计算依赖提示 ").append(scan.audit).append(" 处。");
        if (!scan.locations.isEmpty()) text.append("\n").append(String.join("，", scan.locations));
        if (scan.audit + scan.holes > scan.locations.size()) text.append("（仅列前 8 处）");
        if (scan.closing != null || scan.commentDepth > 0) text.append("\n发现未闭合的注释或引号，请核对后续行。");
        return text.toString();
    }

    private void line(String text) {
        int i = 0;
        while (i < text.length()) {
            if (commentDepth > 0) {
                if (text.startsWith("/-", i)) {
                    commentDepth++;
                    i += 2;
                } else if (text.startsWith("-/", i)) {
                    commentDepth--;
                    i += 2;
                } else i++;
            } else if (closing != null) {
                if (escapedString && text.charAt(i) == '\\') i += 2;
                else if (text.startsWith(closing, i)) {
                    i += closing.length();
                    closing = null;
                } else i++;
            } else if (text.startsWith("--", i)) {
                break;
            } else if (text.startsWith("/-", i)) {
                commentDepth = 1;
                i += 2;
            } else if (text.charAt(i) == '"' || text.charAt(i) == '«') {
                escapedString = text.charAt(i) == '"';
                closing = escapedString ? "\"" : "»";
                i++;
            } else if (text.startsWith("'\"'", i)) {
                i += 3;
            } else if (text.charAt(i) == 'r' && text.startsWith("r#", i)) {
                int quote = i + 2;
                while (quote < text.length() && text.charAt(quote) == '#') quote++;
                if (quote < text.length() && text.charAt(quote) == '"') {
                    escapedString = false;
                    closing = "\"" + text.substring(i + 1, quote);
                    i = quote + 1;
                } else i++;
            } else {
                int start = i;
                while (i < text.length()) {
                    int c = text.codePointAt(i);
                    if (!Character.isUnicodeIdentifierPart(c) && c != '\'' && c != '?' && c != '!') break;
                    i += Character.charCount(c);
                }
                if (start == i) i++;
                else token(text.substring(start, i));
            }
        }
        line++;
    }

    private void token(String token) {
        switch (token) {
            case "theorem", "lemma" -> {
                declarations++;
                return;
            }
            case "sorry", "admit", "sorryAx", "?_" -> holes++;
            case "axiom", "axioms", "native_decide", "ofReduceBool" -> audit++;
            default -> { return; }
        }
        if (locations.size() < 8) locations.add("第 " + line + " 行 " + token);
    }
}
