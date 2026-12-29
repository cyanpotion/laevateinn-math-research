package com.xenoamess.cyan_potion.laevateinn.sources;

import java.util.ArrayList;
import java.util.List;

/** Local diagnostic only. Never returns a source excerpt, page number or proof of a match. */
final class SourceSpacing {
    /** One-based code point in the original quote. Insert a space after it or delete the next horizontal space. */
    record Edit(int after, boolean insert) { }

    private final Sequence symbols;
    private final int[] original, starts;
    private Sequence proposed;
    private List<Edit> edits = List.of();
    private boolean disabled;

    SourceSpacing(String quote) {
        if (quote == null || quote.isEmpty() || horizontal(quote.codePointAt(0))
                || horizontal(quote.codePointBefore(quote.length())) || quote.codePoints().anyMatch(SourceSpacing::invalid)
                || quote.codePoints().noneMatch(Character::isLetterOrDigit)
                || quote.codePoints().noneMatch(SourceSpacing::punctuation)) {
            disabled = true;
            symbols = null;
            original = starts = null;
            return;
        }
        int[] points = quote.codePoints().filter(c -> !horizontal(c)).toArray();
        symbols = new Sequence(points);
        original = widths(quote, 0, quote.length(), points.length);
        starts = new int[points.length];
    }

    /** Supply one authorized page at a time, before line breaks are folded. */
    void accept(String pageText) {
        if (disabled) return;
        if (pageText == null || Thread.currentThread().isInterrupted()) {
            disabled = true;
            return;
        }
        int seen = 0, aligned = 0, slot = 0, space = 0;
        for (int i = 0; i < pageText.length();) {
            if (Thread.currentThread().isInterrupted()) {
                disabled = true;
                return;
            }
            int start = i;
            int c = pageText.codePointAt(i);
            i += Character.charCount(c);
            if (horizontal(c)) {
                space++;
                continue;
            }
            // Newlines participate as nonmatching symbols. A fresh page always starts with empty state.
            seen = symbols.advance(seen, c);
            if (proposed != null) aligned = proposed.advance(aligned, space);
            space = 0;
            starts[slot] = start;
            if (++slot == starts.length) slot = 0;
            if (seen != starts.length || !bounded(pageText, starts[slot], i)) continue;

            if (proposed == null) {
                int[] candidate = widths(pageText, starts[slot], i, seen);
                edits = changes(candidate);
                if (edits.isEmpty()) {
                    disabled = true;
                    return;
                }
                // Compare later candidates by the exact spacing between successive symbols.
                // Keep the suffix of this first hit available for overlapping occurrences.
                proposed = new Sequence(candidate);
                aligned = candidate.length;
            } else if (aligned != original.length) {
                disabled = true;
                return;
            }
        }
    }

    List<Edit> suggestions() {
        return disabled ? List.of() : edits;
    }

    private List<Edit> changes(int[] candidate) {
        var result = new ArrayList<Edit>();
        boolean splitsLetters = false;
        boolean removesSpace = false;
        int after = 1;
        for (int i = 0; i < original.length; i++) {
            if (original[i] != candidate[i]) {
                if (original[i] > 1 || candidate[i] > 1) return List.of();
                if (!adjustable(i)) {
                    // A formula and the following word can run together during text extraction.
                    // Suggest only a split present on the page. Never join words or move a boundary.
                    if (original[i] != 0 || !Character.isLetter(symbols.values[i])
                            || !Character.isLetter(symbols.values[i + 1])) return List.of();
                    splitsLetters = true;
                }
                removesSpace |= original[i] != 0;
                if (splitsLetters && removesSpace) return List.of();
                result.add(new Edit(after, original[i] == 0));
            }
            after += 1 + original[i];
        }
        return List.copyOf(result);
    }

    private boolean adjustable(int left) {
        int[] points = symbols.values;
        int a = points[left], b = points[left + 1];
        // Displayed formulas may have a gap before the sentence stop in one PDF extractor only.
        // Never move a decimal point, or infer a space within a name or an abbreviation.
        if (b == '.' && left + 2 == points.length && Character.isLetter(a))
            return java.util.Arrays.stream(points).anyMatch(c -> Character.getType(c) == Character.MATH_SYMBOL);
        if (!punctuation(a) && !punctuation(b)) return false;
        int mark = punctuation(a) ? left : left + 1;
        if (points[mark] != ',' && points[mark] != '-' && points[mark] != '/') return true;
        // A bare comma may join parts of a decimal or thousands group. Also leave ordinary
        // punctuation between words alone rather than treating it as an operator.
        if (mark == 0 || mark + 1 == points.length) return false;
        if (points[mark] == ',' && Character.isDigit(points[mark - 1]) && Character.isDigit(points[mark + 1]))
            return false;
        return !(joinedLetters(mark - 2) && joinedLetters(mark + 1));
    }

    private boolean joinedLetters(int first) {
        return first >= 0 && first < original.length && original[first] == 0
                && Character.isLetter(symbols.values[first]) && Character.isLetter(symbols.values[first + 1]);
    }

    private static boolean punctuation(int c) {
        return Character.getType(c) == Character.MATH_SYMBOL || "()[]{},-*/".indexOf(c) >= 0;
    }

    private static boolean horizontal(int c) {
        return c == '\t' || Character.getType(c) == Character.SPACE_SEPARATOR;
    }

    private static boolean invalid(int c) {
        return !horizontal(c) && (Character.isISOControl(c) || Character.isWhitespace(c)
                || Character.getType(c) == Character.SURROGATE || Character.getType(c) == Character.FORMAT);
    }

    private static int[] widths(String text, int start, int end, int length) {
        int[] widths = new int[length - 1];
        int symbol = -1;
        for (int i = start; i < end;) {
            int c = text.codePointAt(i);
            i += Character.charCount(c);
            if (horizontal(c)) widths[symbol]++;
            else symbol++;
        }
        return widths;
    }

    // Unicode identifier classes omit superscript and subscript digits and signs.
    private static boolean word(int c) {
        return Character.isUnicodeIdentifierPart(c) || Character.isAlphabetic(c)
                || Character.getType(c) == Character.ENCLOSING_MARK
                || "¹²³⁰⁴⁵⁶⁷⁸⁹⁺⁻⁼⁽⁾₀₁₂₃₄₅₆₇₈₉₊₋₌₍₎".indexOf(c) >= 0;
    }

    private static boolean bounded(String text, int start, int end) {
        int next = end == text.length() ? -1 : text.codePointAt(end);
        if (text.codePointBefore(end) == '.' && (next == '.' || word(next))) return false;
        return intact(text, start, end);
    }

    // Exact quotations and spacing advice must use the same word, sign and decimal boundaries.
    static boolean intact(String text, int start, int end) {
        int first = text.codePointAt(start), last = text.codePointBefore(end);
        int before = start == 0 ? -1 : text.codePointBefore(start);
        int next = end == text.length() ? -1 : text.codePointAt(end);
        if (word(first) && word(before) || word(last) && word(next)) return false;
        if (Character.isDigit(first)) {
            if (decimal(before) && start > 1 && Character.isDigit(text.codePointBefore(start - 1))) return false;
            if (precededByMinus(text, decimal(before) ? start - 1 : start)) return false;
        }
        if (Character.isDigit(last) && decimal(next) && end + 1 < text.length()
                && Character.isDigit(text.codePointAt(end + 1))) return false;
        if (decimal(first) && end > start + 1 && Character.isDigit(text.codePointAt(start + 1))
                && (Character.isDigit(before) || precededByMinus(text, start))) return false;
        return !(decimal(last) && Character.isDigit(next) && end > start + 1
                && Character.isDigit(text.codePointBefore(end - 1)));
    }

    private static boolean precededByMinus(String text, int start) {
        while (start > 0 && horizontal(text.codePointBefore(start))) start--;
        return start > 0 && (text.charAt(start - 1) == '−' || text.charAt(start - 1) == '-');
    }

    private static boolean decimal(int c) {
        return c == '.' || c == ',' || c == '\u066b' || c == '\u066c' || c == '\uff0e' || c == '\uff0c';
    }

    // KMP keeps scanning linear even for long, repeated formulas. Only the quotation and
    // gap widths are indexed. No page text or candidate substring is retained.
    private static final class Sequence {
        final int[] values, prefix;

        Sequence(int[] values) {
            this.values = values;
            prefix = new int[values.length];
            for (int i = 1; i < values.length; i++) prefix[i] = advance(prefix[i - 1], values[i]);
        }

        int advance(int n, int value) {
            if (n == values.length) n = prefix[n - 1];
            while (n > 0 && values[n] != value) n = prefix[n - 1];
            return values[n] == value ? n + 1 : n;
        }
    }
}
