package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook.Draft;
import java.util.Optional;

/** The plain text round-trips in the very same edition as the PDF, without a second mutable file. */
final class DraftSource {
    private static final String START = """
            % Research notes. The accompanying PDF is a plain-text preview without TeX compilation.
            \\documentclass{article}
            \\usepackage[T1]{fontenc}
            \\title{""";
    private static final String BODY = """
            }
            \\author{}
            \\date{}
            \\begin{document}
            \\maketitle
            """;
    private static final String END = "\n\\end{document}\n";
    private static final String SPECIAL = "#$%&_{}";

    private DraftSource() {}

    static boolean plainText(String text) {
        return text.codePoints().noneMatch(c -> Character.getType(c) == Character.SURROGATE
                || Character.isISOControl(c) && c != '\r' && c != '\n' && c != '\t');
    }

    static String write(Draft draft) {
        return START + escape(draft.title()) + BODY + escape(draft.body()) + END;
    }

    static Optional<Draft> read(String source) {
        int split = source.indexOf(BODY, START.length());
        if (split < 0 || !source.startsWith(START) || !source.endsWith(END)
                || split + BODY.length() > source.length() - END.length()) {
            return Optional.empty();
        }
        var draft = new Draft(unescape(source.substring(START.length(), split)),
                unescape(source.substring(split + BODY.length(), source.length() - END.length())));
        return write(draft).equals(source) ? Optional.of(draft) : Optional.empty();
    }

    private static String escape(String text) {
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
