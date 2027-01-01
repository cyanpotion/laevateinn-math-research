package com.xenoamess.cyan_potion.laevateinn.leandesk;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Lexical hints only. Neither comments nor string contents are proof obligations. */
final class LeanScan {
    private final List<String> locations = new ArrayList<>();
    private int holes;
    private int audit;
    private int declarations;
    private enum Next { NONE, NAMESPACE, DECLARATION }
    private Next next = Next.NONE;
    private boolean expectsTerm;
    private record Name(int parent, String part) { }
    private final Map<Name, Integer> identifiers;
    private final Set<Integer> names = new HashSet<>();
    private final ArrayDeque<Integer> scopes = new ArrayDeque<>();
    private int namespace;
    private int line = 1;
    private int commentDepth;
    private String closing;
    private boolean escapedString;
    private boolean interpolated;
    private int braces;
    private final ArrayDeque<Integer> outerExpressions = new ArrayDeque<>();

    private LeanScan(Map<Name, Integer> identifiers) { this.identifiers = identifiers; }

    static String describe(String source) {
        return describe(source, null);
    }

    static String describe(String source, String previous) {
        boolean compare = previous != null && !source.equals(previous);
        var scan = new LeanScan(compare ? new HashMap<>() : null);
        source.lines().forEach(scan::line);
        StringBuilder text = new StringBuilder(reportText("草稿 ")).append(scan.line - 1).append(reportText(" 行，定理与引理关键词 "))
                .append(scan.declarations).append(reportText(" 处。待补标记 ")).append(scan.holes)
                .append(reportText(" 处，公理或计算依赖提示 ")).append(scan.audit).append(reportText(" 处。"));
        if (!scan.locations.isEmpty()) text.append("\n").append(String.join(reportText("，"), scan.locations));
        if (scan.audit + scan.holes > scan.locations.size()) text.append(reportText("（仅列前 8 处）"));
        if (scan.closing != null || scan.commentDepth > 0 || !scan.outerExpressions.isEmpty()) {
            text.append(reportText("\n发现未闭合的注释、引号或插值，请核对后续行。"));
        }
        if (compare) {
            var old = new LeanScan(scan.identifiers);
            previous.lines().forEach(old::line);
            if (scan.declarations < old.declarations) {
                text.append(reportText("\n定理与引理关键词从 ")).append(old.declarations).append(reportText(" 处减少到 "))
                        .append(scan.declarations).append(reportText(" 处。请在「数学结论」核对合并、移除或漏写的目标。"));
            }
            old.names.removeAll(scan.names);
            if (!old.names.isEmpty()) {
                text.append(reportText("\n有 ")).append(old.names.size()).append(reportText(" 项声明名或命名空间在本版未找到。"))
                        .append(reportText("请核对改名、移除及 Comparator 目标映射。"));
            }
            if (scan.holes > old.holes || scan.audit > old.audit) {
                text.append(reportText("\n与上一版草稿相比，待补标记 ")).append(old.holes).append(" → ").append(scan.holes)
                        .append(reportText("，公理或计算依赖提示 ")).append(old.audit).append(" → ").append(scan.audit)
                        .append(reportText("。请逐处核对新增依赖和未完成证明。"));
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
            } else if (text.startsWith(":=", i)) {
                expectsTerm = true;
                i += 2;
            } else if (text.charAt(i) == '"' || text.charAt(i) == '«'
                    && (next == Next.NONE || text.indexOf('»', i) < 0)) {
                expectsTerm = false;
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
                    if (next != Next.NONE && c == '«' && (i == start || text.charAt(i - 1) == '.')) {
                        int end = text.indexOf('»', i);
                        if (end < 0) break;
                        i = end + 1;
                        continue;
                    }
                    if (c == '.' && i > start && next != Next.NONE && i + 1 < text.length()
                            && (text.charAt(i + 1) == '«' || Character.isUnicodeIdentifierPart(text.codePointAt(i + 1)))) {
                        i++;
                        continue;
                    }
                    if (!identifierPart(c)) break;
                    i += Character.charCount(c);
                }
                if (start == i) i++;
                else token(text.substring(start, i), text.startsWith("«", i));
            }
        }
        line++;
    }

    // Share namespace prefixes across both drafts instead of copying them into every name.
    private void recordName(String token) {
        if (identifiers == null) return;
        boolean root = token.startsWith("_root_.");
        int qualified = root ? 0 : namespace;
        for (String part : (root ? token.substring(7) : token).split("\\.", -1)) {
            var name = new Name(qualified, part);
            qualified = identifiers.computeIfAbsent(name, ignored -> identifiers.size() + 1);
        }
        if (next == Next.NAMESPACE) {
            scopes.push(namespace);
            namespace = qualified;
        } else {
            names.add(qualified);
        }
    }

    private static boolean identifierPart(int c) {
        // Lean indices such as the digit in h₁ are outside Java's Unicode identifier class.
        return Character.isUnicodeIdentifierPart(c) || c >= '₀' && c <= '₉' || c == '\'' || c == '?' || c == '!';
    }

    private void token(String token, boolean quotedNameFollows) {
        if (next != Next.NONE) {
            recordName(token);
            next = Next.NONE;
        }
        boolean placeholder = expectsTerm && token.equals("_");
        expectsTerm = token.equals("exact") || token.equals("refine");
        switch (token) {
            case "namespace" -> { next = Next.NAMESPACE; return; }
            case "section" -> {
                if (identifiers != null) scopes.push(namespace);
                return;
            }
            case "end" -> {
                if (!scopes.isEmpty()) namespace = scopes.pop();
                return;
            }
            case "theorem", "lemma" -> {
                declarations++;
                next = Next.DECLARATION;
                return;
            }
            case "sorry", "admit", "sorryAx", "?_" -> holes++;
            case "axiom", "axioms", "native_decide", "ofReduceBool" -> audit++;
            default -> {
                if (token.equals("?") && quotedNameFollows || token.startsWith("?") && token.length() > 1
                        && (Character.isUnicodeIdentifierStart(token.codePointAt(1)) || token.charAt(1) == '_')) {
                    token = "命名占位";
                } else if (!placeholder) return;
                holes++;
            }
        }
        if (locations.size() < 8) locations.add("第 " + line + " 行 " + token);
    }
}
