package com.xenoamess.cyan_potion.laevateinn.claims;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

/** Textual landmarks only. No macro expansion, execution or inference about completeness. */
final class ClaimLocator {
    record Candidate(int line, String heading) {}

    private static final String KIND = "(?i:theorem|lemma|proposition|corollary|claim|fact|counterexample|"
            + "construction|observation|identity|(?:(?:computer[- ]assisted|computational)\\h+)?result)";
    private static final String NAME = "\\{([a-zA-Z][a-zA-Z0-9_-]{0,63}\\*?)}";
    private static final Pattern DECLARE = Pattern.compile(
            "\\\\newtheorem\\*?\\h*" + NAME + "\\h*(?:\\[[^]]{1,64}]\\h*)?"
            + "\\{\\h*(?i:main\\h+)?" + KIND + "\\h*}");
    private static final Pattern ENVIRONMENT = Pattern.compile("\\\\begin\\h*" + NAME);
    private static final Pattern BUILT_IN = Pattern.compile("(?:" + KIND + "|thm|lem|prop|cor|mainthm)\\*?");
    private static final String LABEL = "[*_]{0,3}(?i:main\\h++)?" + KIND;
    private static final Pattern MARKUP = Pattern.compile(
            "(?:#{1,6}\\h++(?:\\d++(?:\\.\\d++)*+\\.?\\h++)?|\\\\(?:textbf|paragraph|(?:sub){0,2}section)\\*?\\{\\h*)"
            + LABEL + "(?=$|[\\h.:\\[(}*_—–-])");
    private static final Pattern HEADING = Pattern.compile(LABEL
            + "(?:\\h++(?:[A-Z]|\\d++)(?:\\.\\d++)*+)?\\h*+(?=$|[.:\\[(}*_—–-])");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]");
    private static final Pattern FENCE = Pattern.compile("`{3,}|~{3,}");
    private static final Pattern LITERAL = Pattern.compile(
            "\\\\begin\\h*\\{([vV]erbatim\\*?|BVerbatim|LVerbatim|SaveVerbatim|VerbatimOut|filecontents\\*?"
                    + "|comment|lstlisting|minted)}");

    private ClaimLocator() {}

    /** The first line of the original body is line one. Keep matching rows in source order. */
    static List<Candidate> find(String body) {
        var results = new ArrayList<Candidate>();
        var lines = body.lines().iterator();
        var declared = new HashSet<String>();
        String fence = null;
        String end = null;
        String pending = null;
        int firstLine = 0;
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
            if (line.startsWith("%")) continue;
            // TeX arguments may start on later lines. Keep the command's original source position.
            int anchor = number;
            if (pending != null) {
                if (line.startsWith("{") || line.startsWith("[")) {
                    line = pending + " " + line;
                    anchor = firstLine;
                }
                pending = null;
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
            // Use explicit theorem captions in document order only, never arbitrary environment names.
            if (line.startsWith("\\newtheorem") || line.startsWith("\\begin")) {
                int comment = line.indexOf('%');
                String command = comment < 0 ? line : line.substring(0, comment).stripTrailing();
                var declaration = DECLARE.matcher(command);
                if (declaration.lookingAt()) {
                    declared.add(declaration.group(1));
                    continue;
                }
                if (command.equals("\\begin") || declaration.hitEnd()) {
                    pending = command;
                    firstLine = anchor;
                    continue;
                }
            }
            var opening = ENVIRONMENT.matcher(line);
            boolean result = opening.lookingAt() && (declared.contains(opening.group(1))
                    || BUILT_IN.matcher(opening.group(1)).matches());
            if (result || MARKUP.matcher(line).lookingAt() || HEADING.matcher(line).lookingAt()) {
                if (line.codePointCount(0, line.length()) > 180) {
                    line = line.substring(0, line.offsetByCodePoints(0, 179)) + "…";
                }
                // An editor hint must not introduce extra form fields or invisible line breaks.
                String heading = CONTROL.matcher(line).replaceAll(" ").replace('｜', '|');
                results.add(new Candidate(anchor, heading));
            }
        }
        return List.copyOf(results);
    }
}
