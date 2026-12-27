package com.xenoamess.cyan_potion.laevateinn.texcheck;

/** Scans literal source only. Unrecognized arguments remain visible to the outer command scanner. */
final class TexCursor {
    private final String source;
    private int offset;
    private int line = 1;
    private boolean atLetter;

    TexCursor(String source) {
        this.source = source.replace("\r\n", "\n").replace('\r', '\n');
    }

    int line() { return line; }

    boolean startsHan() {
        return peek() > 127 && Character.UnicodeScript.of(source.codePointAt(offset)) == Character.UnicodeScript.HAN;
    }

    boolean more() { return offset < source.length(); }
    private char peek() { return source.charAt(offset); }

    char next() {
        char c = source.charAt(offset++);
        if (c == '\n') line++;
        return c;
    }

    boolean take(char c) {
        if (!more() || peek() != c) return false;
        next();
        return true;
    }

    void comment() {
        while (more() && next() != '\n') { }
        // TeX drops the end of a commented line and the indentation on the next one.
        while (more() && (peek() == ' ' || peek() == '\t')) next();
    }

    void whitespace() {
        while (more()) {
            if (take('%')) comment();
            else if (Character.isWhitespace(peek())) next();
            else break;
        }
    }

    String command() {
        // In ordinary LaTeX text @ can delimit \verb, even though we also recognize internal command names.
        if (!atLetter && source.startsWith("verb@", offset)) {
            offset += "verb".length();
            return "verb";
        }
        int start = offset;
        while (more() && (peek() >= 'a' && peek() <= 'z' || peek() >= 'A' && peek() <= 'Z' || peek() == '@')) {
            next();
        }
        if (start == offset && more()) next();
        String name = source.substring(start, offset);
        if (name.equals("makeatletter")) atLetter = true;
        if (name.equals("makeatother")) atLetter = false;
        return name;
    }

    /** Return null when a braced value is missing, computed or too long to index. */
    String literal() {
        whitespace();
        if (!more() || peek() != '{') return null;
        int start = offset;
        int startLine = line;
        next();
        var value = new StringBuilder();
        while (more() && offset - start <= 1024) {
            if (take('}')) return value.toString().strip();
            if (peek() == '{' || peek() == '\\') break;
            if (take('%')) comment();
            else value.append(next());
        }
        offset = start;
        line = startLine;
        return null;
    }

    String input() {
        whitespace();
        if (!more() || peek() == '{') return literal();
        var path = new StringBuilder();
        while (more() && !Character.isWhitespace(peek()) && peek() != '{' && peek() != '}') {
            if (peek() == '\\') return null; // A filename prefix alone does not establish the target.
            if (take('%')) comment();
            else path.append(next());
        }
        return path.toString();
    }

    /** Recognize an explicit pipe even if the rest of its argument is computed. */
    boolean pipe() {
        whitespace();
        int start = offset;
        int startLine = line;
        if (take('{')) whitespace();
        if (take('"')) whitespace();
        boolean pipe = take('|');
        offset = start;
        line = startLine;
        return pipe;
    }

    /** Handle simple optional arguments, including graphics widths expressed in text units. */
    boolean options() {
        whitespace();
        if (!more() || peek() != '[') return true;
        int start = offset;
        int startLine = line;
        next();
        int braces = 0;
        while (more() && offset - start <= 1024) {
            if (braces == 0 && take(']')) return true;
            if (peek() == '#' || source.startsWith("^^", offset)) break;
            if (take('{')) braces++;
            else if (take('}')) {
                if (--braces < 0) break;
            } else if (take('%')) comment();
            else if (take('\\')) {
                switch (command()) {
                    case "textwidth", "linewidth", "columnwidth", "textheight",
                         "%", "$", "&", "#", "_", "{", "}" -> { }
                    default -> {
                        offset = start;
                        line = startLine;
                        return false;
                    }
                }
            } else next();
        }
        offset = start;
        line = startLine;
        return false;
    }

    /** Listing options may switch individual spans back to TeX. */
    boolean passiveListing() {
        int start = offset;
        while (more() && (peek() == ' ' || peek() == '\t')) next();
        if (!more() || peek() != '[') return true;
        if (!options()) return false;
        return passiveCodeKeys(source.substring(start, offset));
    }

    static boolean passiveCodeKeys(String keys) {
        return !keys.contains("%") && !keys.contains("escape") && !keys.contains("texcl")
                && !keys.contains("commandchars") && !keys.contains("codes") && !keys.contains("style");
    }

    boolean skipVerb() {
        take('*');
        if (!more() || peek() == '\n') return false;
        char delimiter = next();
        while (more() && peek() != '\n') {
            if (next() == delimiter) return true;
        }
        return false;
    }

    boolean skipBlock(String environment) {
        String end = "\\end{" + environment + "}";
        int pos = source.indexOf(end, offset);
        int target = pos < 0 ? source.length() : pos + end.length();
        while (offset < target) next();
        return pos >= 0;
    }
}
