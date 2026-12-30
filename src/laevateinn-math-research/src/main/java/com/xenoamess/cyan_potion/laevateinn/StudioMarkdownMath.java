package com.xenoamess.cyan_potion.laevateinn;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.regex.Pattern;

/** Protect TeX punctuation from CommonMark. Code, HTML and link targets always recover the literal. */
final class StudioMarkdownMath {
    private static final Pattern ESCAPED_PUNCTUATION = Pattern.compile("\\\\(\\p{Punct})");

    private record Formula(String raw, int delimiter) {
        String display() {
            if (delimiter == 0) return raw;
            String value = StudioChatMarkdown.math(raw.substring(delimiter, raw.length() - delimiter));
            return value == null ? raw : value;
        }
    }

    private final String source;
    private final String prefix;
    private final List<Formula> formulas;

    private StudioMarkdownMath(String source, String prefix, List<Formula> formulas) {
        this.source = source;
        this.prefix = prefix;
        this.formulas = formulas;
    }

    static StudioMarkdownMath protect(String text) {
        var out = new StringBuilder();
        var formulas = new ArrayList<Formula>();
        String prefix = null;
        int copied = 0;
        for (int i = 0; i < text.length();) {
            char c = text.charAt(i);
            String end;
            if (c == '$') {
                end = text.startsWith("$$", i) ? "$$" : "$";
            } else if (text.startsWith("\\(", i)) {
                end = "\\)";
            } else if (text.startsWith("\\[", i)) {
                end = "\\]";
            } else {
                // In particular, a pair of backslashes cannot start a formula.
                i += c == '\\' ? 2 : 1;
                continue;
            }
            int start = i + end.length();
            int close = closing(text, start, end);
            boolean complete = text.startsWith(end, close);
            int stop = complete ? close + end.length() : fragmentEnd(text, start, close, end);
            if (!complete && stop == start) {
                i = start;
                continue;
            }
            if (end.equals("$") && price(text, start, close, stop)) {
                // Reconsider the second dollar as a possible opener in "$20 and $x^2$".
                i = start;
                continue;
            }
            boolean joined = c == '$' && (i == copied && i > 0 && text.charAt(i - 1) == '$'
                    || stop < text.length() && text.charAt(stop) == '$');
            if (prefix == null) prefix = marker(text);
            out.append(text, copied, i).append(prefix).append(formulas.size()).append('\ue001');
            formulas.add(new Formula(text.substring(i, stop), complete && !joined ? end.length() : 0));
            copied = i = stop;
        }
        String source = prefix == null ? text : out.append(text, copied, text.length()).toString();
        return new StudioMarkdownMath(source, prefix, formulas);
    }

    private static boolean price(String text, int start, int close, int stop) {
        if (start == close || stop < text.length() && Character.isDigit(text.charAt(stop))) return true;
        char first = text.charAt(start), last = text.charAt(close - 1);
        if (stop == close) {
            return Character.isDigit(first) || Character.isWhitespace(first) || Character.isWhitespace(last);
        }
        // Do not merge compact price cells (|$5|$x^2$|), but protect pipes in $2|x|$.
        if (Character.isDigit(first) && last == '|' && text.indexOf('|', start, close) == close - 1) return true;
        return Character.isWhitespace(first) != Character.isWhitespace(last);
    }

    // An unpaired \( or \[ is also an ordinary Markdown escape. Protect only a plausible
    // streaming expression, on the opening line or one line below a display delimiter.
    private static int fragmentEnd(String text, int start, int close, String end) {
        if (end.equals("$")) return close; // Already line-local, with currency handled by price().
        int i = start;
        if (end.equals("$$") || end.equals("\\]")) {
            while (i < close && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) i++;
            if (i < close && text.charAt(i) == '\r') i++;
            if (i < close && text.charAt(i) == '\n') i++;
        }
        boolean math = end.charAt(0) == '$';
        while (i < close) {
            char c = text.charAt(i);
            if (c == '\r' || c == '\n' || c == '$') break;
            if (c == '\\' && (i + 1 == close || !Character.isLetter(text.charAt(i + 1)))) break;
            if (end.charAt(0) == '\\' && c == end.charAt(1)) return start;
            if (c == '\\' || c == '^' || c == '_' || c == '=') math = true;
            i++;
        }
        // Spaces before a line ending can be a CommonMark hard break.
        while (i > start && (text.charAt(i - 1) == ' ' || text.charAt(i - 1) == '\t')) i--;
        return math ? i : start;
    }

    // Never absorb an adjacent code span, a new paragraph or the closing fence of a code block.
    private static int closing(String text, int start, String end) {
        boolean block = end.equals("$$") || end.equals("\\]");
        int i = start;
        while (i < text.length() && !text.startsWith(end, i)) {
            char c = text.charAt(i);
            if (c == '`' || text.startsWith("~~~", i) || text.startsWith("\\`", i)) break;
            // A new opener starts its own candidate, even after a malformed or escaped label.
            if (end.equals("\\]") && text.startsWith("\\[", i)
                    || end.equals("\\)") && text.startsWith("\\(", i)) break;
            if (c == '\r' || c == '\n') {
                if (!block) break;
                int next = text.startsWith("\r\n", i) ? i + 2 : i + 1;
                while (next < text.length() && (text.charAt(next) == ' ' || text.charAt(next) == '\t')) next++;
                if (next == text.length() || text.charAt(next) == '\n' || text.charAt(next) == '\r'
                        || text.charAt(next) == '`' || text.startsWith("~~~", next)) break;
                i = next;
            } else if (c == '\\' && (text.startsWith("\\\\", i) || text.startsWith("\\$", i))) {
                i += 2;
            } else {
                i++;
            }
        }
        return i;
    }

    // An input can itself contain private-use characters or their HTML character references.
    private static String marker(String text) {
        String prefix;
        do {
            prefix = "\ue000" + Long.toHexString(ThreadLocalRandom.current().nextLong()) + "\ue002";
        } while (text.contains(prefix));
        return prefix;
    }

    String source() { return source; }

    String display(String text) { return expand(text, Formula::display); }

    String restore(String raw) { return expand(raw, Formula::raw); }

    // CommonMark has already unescaped everything except the protected fragments of a link target.
    String destination(String raw) {
        return expand(raw, formula -> ESCAPED_PUNCTUATION.matcher(formula.raw).replaceAll("$1"));
    }

    private String expand(String text, Function<Formula, String> replacement) {
        if (prefix == null) return text;
        int from = text.indexOf(prefix);
        if (from < 0) return text;
        var out = new StringBuilder();
        int copied = 0;
        while (from >= 0) {
            int start = from + prefix.length();
            // A partial marker must not consume the next intact one in the same text node.
            int end = start;
            long index = 0;
            while (end < text.length() && index < formulas.size()) {
                int digit = text.charAt(end) - '0';
                if (digit < 0 || digit > 9) break;
                index = index * 10 + digit;
                end++;
            }
            if (end > start && end < text.length() && text.charAt(end) == '\ue001' && index < formulas.size()) {
                Formula formula = formulas.get((int) index);
                out.append(text, copied, from).append(replacement.apply(formula));
                copied = end + 1;
            }
            from = text.indexOf(prefix, end);
        }
        return out.append(text, copied, text.length()).toString();
    }
}
