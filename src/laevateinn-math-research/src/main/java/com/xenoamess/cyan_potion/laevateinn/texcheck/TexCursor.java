package com.xenoamess.cyan_potion.laevateinn.texcheck;

/** Scans literal source only. Unrecognized arguments remain visible to the outer command scanner. */
final class TexCursor {
    private final String source;
    private int offset;
    private int line = 1;

    TexCursor(String source) {
        this.source = source.replace("\r\n", "\n").replace('\r', '\n');
    }

    int line() { return line; }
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
    }

    void whitespace() {
        while (more()) {
            if (take('%')) comment();
            else if (Character.isWhitespace(peek())) next();
            else break;
        }
    }

    String command() {
        int start = offset;
        while (more() && (peek() >= 'a' && peek() <= 'z' || peek() >= 'A' && peek() <= 'Z' || peek() == '@')) {
            next();
        }
        if (start == offset && more()) next();
        return source.substring(start, offset);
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
        int start = offset;
        while (more() && !Character.isWhitespace(peek()) && "\\%{}".indexOf(peek()) < 0) next();
        return offset == start ? null : source.substring(start, offset);
    }

    /** Handle simple optional arguments, including graphics widths expressed in text units. */
    boolean options() {
        whitespace();
        if (!more() || peek() != '[') return true;
        int start = offset;
        int startLine = line;
        next();
        while (more() && offset - start <= 1024) {
            if (take(']')) return true;
            if (take('%')) comment();
            else if (take('\\')) {
                switch (command()) {
                    case "textwidth", "linewidth", "columnwidth", "textheight" -> { }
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
