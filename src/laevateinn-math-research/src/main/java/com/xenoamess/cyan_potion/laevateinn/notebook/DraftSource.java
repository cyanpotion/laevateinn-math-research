package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook.Draft;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import static java.util.Map.entry;

/** The plain text round-trips in the very same edition as the PDF, without a second mutable file. */
final class DraftSource {
    private static final String START = """
            % Research notes. The accompanying PDF is a plain-text preview without TeX compilation.
            \\documentclass{article}
            \\usepackage[T1]{fontenc}
            """;
    private static final String TITLE = "\\title{";
    private static final String BODY = """
            }
            \\author{}
            \\date{}
            \\begin{document}
            \\maketitle
            """;
    private static final String END = "\n\\end{document}\n";
    private static final String SPECIAL = "#$%&_{}";
    private static final Pattern ABSTRACT = Pattern.compile(
            "(?i)^(?:#{1,6}\\h++)?(?:\\*\\*)?abstract(?:\\*\\*)?(?:\\h*+[:.：—–](?:\\*\\*)?\\h*+|$)");
    private static final Pattern END_ABSTRACT = Pattern.compile(
            "(?i)^(?:#{1,6}\\h|\\\\(?:section|subsection|begin)\\b|\\d+(?:\\.\\h+[A-Z]|\\h+(?-i:[A-Z]))"
                    + "|(?:\\*\\*)?(?:introduction|key\\h*words|MSC|mathematics subject classification|references"
                    + "|preliminaries|main results|acknowledg(?:e)?ments)\\b)");
    private static final Pattern RESULT_HEADING = Pattern.compile("(?i)^(?:\\*\\*)?(?:proof|theorem|lemma)\\b");
    private static final int ABSTRACT_LIMIT = 1024;

    // A closed list of standard LaTeX math symbols. No user text becomes a command.
    private static final Map<Character, String> MATH = Map.ofEntries(
            entry('α', "alpha"), entry('β', "beta"), entry('γ', "gamma"), entry('δ', "delta"),
            entry('ε', "varepsilon"), entry('ζ', "zeta"), entry('η', "eta"), entry('θ', "theta"),
            entry('ι', "iota"), entry('κ', "kappa"), entry('λ', "lambda"), entry('μ', "mu"),
            entry('ν', "nu"), entry('ξ', "xi"), entry('π', "pi"), entry('ρ', "rho"),
            entry('σ', "sigma"), entry('τ', "tau"), entry('υ', "upsilon"), entry('φ', "varphi"),
            entry('χ', "chi"), entry('ψ', "psi"), entry('ω', "omega"), entry('Γ', "Gamma"),
            entry('Δ', "Delta"), entry('Θ', "Theta"), entry('Λ', "Lambda"), entry('Ξ', "Xi"),
            entry('Π', "Pi"), entry('Σ', "Sigma"), entry('Υ', "Upsilon"), entry('Φ', "Phi"),
            entry('Ψ', "Psi"), entry('Ω', "Omega"), entry('≤', "leq"), entry('≥', "geq"),
            entry('≠', "neq"), entry('≈', "approx"), entry('≡', "equiv"), entry('±', "pm"),
            entry('×', "times"), entry('÷', "div"), entry('⋅', "cdot"), entry('∞', "infty"),
            entry('∑', "sum"), entry('∏', "prod"), entry('∫', "int"), entry('∂', "partial"),
            entry('∀', "forall"), entry('∃', "exists"), entry('∈', "in"), entry('∉', "notin"),
            entry('∅', "emptyset"), entry('∪', "cup"), entry('∩', "cap"), entry('⊆', "subseteq"),
            entry('∧', "wedge"), entry('∨', "vee"), entry('→', "to"), entry('↔', "leftrightarrow"),
            entry('⇒', "Rightarrow"), entry('⇔', "Leftrightarrow"));

    private DraftSource() {}

    /** Only the explicitly headed opening paragraph of a note is eligible for local overlap search. */
    static String abstractText(String body) {
        var lines = body.stripLeading().lines().iterator();
        if (!lines.hasNext()) return "";
        String line = lines.next().strip();
        String begin = "\\begin{abstract}";
        boolean tex = line.startsWith(begin);
        if (tex) line = line.substring(begin.length()).strip();
        else {
            var heading = ABSTRACT.matcher(line);
            if (!heading.find()) return "";
            line = line.substring(heading.end()).strip();
        }
        var excerpt = new StringBuilder();
        int remaining = ABSTRACT_LIMIT;
        boolean openingLine = true;
        while (true) {
            int end = tex ? line.indexOf("\\end{abstract}") : -1;
            if (end >= 0) line = line.substring(0, end).strip();
            if (line.startsWith("~~~") || line.startsWith("```") || ABSTRACT.matcher(line).find()) return "";
            // "Abstract: Proof techniques ..." is prose, not a new heading on a separate line.
            if (END_ABSTRACT.matcher(line).find() || !openingLine && RESULT_HEADING.matcher(line).find()) break;
            openingLine = false;
            if (line.isEmpty() && !tex && !excerpt.isEmpty()) break;
            if (!line.isEmpty() && remaining > 0) {
                if (!excerpt.isEmpty()) {
                    excerpt.append(' ');
                    remaining--;
                }
                int count = Math.min(remaining, line.codePointCount(0, line.length()));
                excerpt.append(line, 0, line.offsetByCodePoints(0, count));
                remaining -= count;
            }
            if (end >= 0) return excerpt.toString().stripTrailing();
            if (!lines.hasNext() || remaining == 0 && !tex) break;
            line = lines.next().strip();
        }
        return tex ? "" : excerpt.toString().stripTrailing();
    }

    static boolean plainText(String text) {
        return text.codePoints().noneMatch(c -> Character.getType(c) == Character.SURROGATE
                || Character.isISOControl(c) && c != '\r' && c != '\n' && c != '\t');
    }

    static String write(Draft draft) {
        return START + declarations(draft) + TITLE + escape(draft.title()) + BODY + escape(draft.body()) + END;
    }

    /** Keep the original glyphs searchable and provide their math forms for UTF-8 pdfLaTeX. */
    private static String declarations(Draft draft) {
        var output = new StringBuilder();
        IntStream.concat(draft.title().chars(), draft.body().chars())
                .filter(c -> c > 127 && MATH.containsKey((char) c))
                .distinct().sorted().forEach(c -> output.append(String.format(Locale.ROOT,
                        "\\DeclareUnicodeCharacter{%04X}{\\ensuremath{\\%s}}\n", c, MATH.get((char) c))));
        return output.isEmpty() ? "" : "\\ifdefined\\DeclareUnicodeCharacter\n" + output + "\\fi\n";
    }

    static Optional<Draft> read(String source) {
        if (source.startsWith("% Mathematical Days article ")) return ArticleSource.read(source);
        // An editor may have saved the envelope with a BOM and Windows line endings.
        // Preserve every newline in the manuscript itself, including mixed line endings.
        if (source.startsWith("\uFEFF")) source = source.substring(1);
        String newline = source.startsWith(START) ? "\n" : "\r\n";
        String start = START.replace("\n", newline);
        String body = BODY.replace("\n", newline);
        String end = END.replace("\n", newline);
        if (!source.startsWith(start) || !source.endsWith(end)) return Optional.empty();
        int title = source.indexOf(TITLE, start.length());
        int split = source.indexOf(body, title + TITLE.length());
        if (title < 0 || split < 0 || split + body.length() > source.length() - end.length()) {
            return Optional.empty();
        }
        String rawTitle = source.substring(title + TITLE.length(), split);
        String rawBody = source.substring(split + body.length(), source.length() - end.length());
        var draft = new Draft(unescape(rawTitle), unescape(rawBody));
        // Legacy drafts have no declarations. Accept no other preamble, even for editable notes.
        if (title != start.length() && !source.substring(start.length(), title)
                .equals(declarations(draft).replace("\n", newline))) return Optional.empty();
        return escape(draft.title()).equals(rawTitle) && escape(draft.body()).equals(rawBody)
                ? Optional.of(draft) : Optional.empty();
    }

    static String mathSymbol(char c) {
        String command = MATH.get(c);
        return command == null ? null : "\\" + command;
    }

    static String escape(String text) {
        var output = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '\\' -> output.append("\\textbackslash{}");
                case '^' -> output.append("\\textasciicircum{}");
                case '~' -> output.append("\\textasciitilde{}");
                default -> {
                    if (SPECIAL.indexOf(c) >= 0) {
                        output.append('\\');
                    }
                    output.append(c);
                }
            }
        }
        return output.toString();
    }

    private static String unescape(String text) {
        for (int i = 0; i < SPECIAL.length(); i++) {
            String c = String.valueOf(SPECIAL.charAt(i));
            text = text.replace("\\" + c, c);
        }
        return text.replace("\\textasciicircum{}", "^").replace("\\textasciitilde{}", "~")
                .replace("\\textbackslash{}", "\\");
    }
}
