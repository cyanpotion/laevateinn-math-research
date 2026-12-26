package com.xenoamess.cyan_potion.laevateinn.leandesk;

import java.util.ArrayDeque;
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
    private boolean interpolated;
    private int braces;
    private final ArrayDeque<Integer> outerExpressions = new ArrayDeque<>();

    private LeanScan() {}

    static String describe(String source) {
        return describe(source, null);
    }

    static String describe(String source, String previous) {
        var scan = new LeanScan();
        source.lines().forEach(scan::line);
        StringBuilder text = new StringBuilder("草稿 ").append(scan.line - 1).append(" 行，定理与引理关键词 ")
                .append(scan.declarations).append(" 处。待补标记 ").append(scan.holes)
                .append(" 处，公理或计算依赖提示 ").append(scan.audit).append(" 处。");
        if (!scan.locations.isEmpty()) text.append("\n").append(String.join("，", scan.locations));
        if (scan.audit + scan.holes > scan.locations.size()) text.append("（仅列前 8 处）");
        if (scan.closing != null || scan.commentDepth > 0 || !scan.outerExpressions.isEmpty()) {
            text.append("\n发现未闭合的注释、引号或插值，请核对后续行。");
        }
        if (previous != null && !source.equals(previous)) {
            var old = new LeanScan();
            previous.lines().forEach(old::line);
            if (scan.declarations < old.declarations) {
                text.append("\n定理与引理关键词从 ").append(old.declarations).append(" 处减少到 ")
                        .append(scan.declarations).append(" 处。请在「数学结论」核对合并、移除或漏写的目标。");
            }
            if (scan.holes > old.holes || scan.audit > old.audit) {
                text.append("\n与上一版草稿相比，待补标记 ").append(old.holes).append(" → ").append(scan.holes)
                        .append("，公理或计算依赖提示 ").append(old.audit).append(" → ").append(scan.audit)
                        .append("。请逐处核对新增依赖和未完成证明。");
            }
        }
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
                else if (interpolated && text.startsWith("{{", i)) i += 2;
                else if (interpolated && text.charAt(i) == '{') {
                    // An interpolation contains code, including comments and nested strings.
                    outerExpressions.push(braces);
                    braces = 1;
                    closing = null;
                    i++;
                }
                else if (text.startsWith(closing, i)) {
                    i += closing.length();
                    closing = null;
                } else i++;
            } else if (text.startsWith("--", i)) {
                break;
            } else if (text.startsWith("/-", i)) {
                commentDepth = 1;
                i += 2;
            } else if (braces > 0 && text.charAt(i) == '{') {
                braces++;
                i++;
            } else if (braces > 0 && text.charAt(i) == '}') {
                if (--braces == 0) {
                    braces = outerExpressions.pop();
                    closing = "\"";
                    interpolated = escapedString = true;
                }
                i++;
            } else if (text.charAt(i) == '"' || text.charAt(i) == '«') {
                escapedString = text.charAt(i) == '"';
                interpolated = escapedString && i > 0 && text.charAt(i - 1) == '!';
                closing = escapedString ? "\"" : "»";
                i++;
            } else if (text.charAt(i) == '\'' && i + 2 < text.length() && text.charAt(i + 2) == '\'') {
                i += 3;
            } else if (text.startsWith("'\\", i) && i + 3 < text.length() && text.charAt(i + 3) == '\'') {
                i += 4;
            } else if (text.startsWith("r\"", i) || text.startsWith("r#", i)) {
                int quote = i + 1;
                while (quote < text.length() && text.charAt(quote) == '#') quote++;
                if (quote < text.length() && text.charAt(quote) == '"') {
                    interpolated = escapedString = false;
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
