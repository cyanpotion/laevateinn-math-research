package com.xenoamess.cyan_potion.laevateinn.claims;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Textual landmarks only. No macro expansion, execution or inference about completeness. */
final class ClaimLocator {
    record Candidate(int line, String heading) {}

    private static final String KIND = "(?i:theorem|lemma|proposition|corollary|claim|fact|counterexample|construction|result)";
    private static final Pattern ENVIRONMENT = Pattern.compile(
            "\\\\begin\\h*\\{(?:" + KIND + "|thm|lem|prop|cor|mainthm)\\*?}");
    private static final String LABEL = "[*_]{0,3}(?i:main\\h++)?" + KIND;
    private static final Pattern MARKUP = Pattern.compile(
            "(?:#{1,6}\\h++(?:\\d++(?:\\.\\d++)*+\\.?\\h++)?|\\\\(?:textbf|paragraph|(?:sub){0,2}section)\\*?\\{\\h*)"
            + LABEL + "(?=$|[\\h.:\\[(}*_—–-])");
    private static final Pattern HEADING = Pattern.compile(LABEL
            + "(?:\\h++(?:[A-Z]|\\d++)(?:\\.\\d++)*+)?\\h*+(?=$|[.:\\[(}*_—–-])");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]");
    private static final Pattern FENCE = Pattern.compile("`{3,}|~{3,}");
    private static final Pattern LITERAL = Pattern.compile(
            "\\\\begin\\h*\\{([vV]erbatim\\*?|comment|lstlisting|minted)}");

    private ClaimLocator() {}

    /** The first line of the original body is line one. Keep matching rows in source order. */
    static List<Candidate> find(String body) {
        var results = new ArrayList<Candidate>();
        var lines = body.lines().iterator();
        String fence = null;
        String end = null;
        for (int number = 1; lines.hasNext(); number++) {
            String line = lines.next().strip();
            if (end != null) {
                if (line.contains(end)) end = null;
                continue;
            }
            var marker = FENCE.matcher(line);
            if (fence != null) {
                if (line.startsWith(fence) && marker.matches()) fence = null;
                continue;
            }
            if (marker.lookingAt()) {
                fence = marker.group();
                continue;
            }
            var literal = LITERAL.matcher(line);
            if (literal.lookingAt()) {
                String close = "\\end{" + literal.group(1) + "}";
                if (!line.contains(close)) end = close;
                continue;
            }
            if (line.startsWith("<!--")) {
                if (!line.contains("-->")) end = "-->";
                continue;
            }
            if (ENVIRONMENT.matcher(line).lookingAt() || MARKUP.matcher(line).lookingAt() || HEADING.matcher(line).lookingAt()) {
                if (line.codePointCount(0, line.length()) > 180) {
                    line = line.substring(0, line.offsetByCodePoints(0, 179)) + "…";
                }
                // An editor hint must not introduce extra form fields or invisible line breaks.
                String heading = CONTROL.matcher(line).replaceAll(" ").replace('｜', '|');
                results.add(new Candidate(number, heading));
            }
        }
        return List.copyOf(results);
    }
}
