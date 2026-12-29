package com.xenoamess.cyan_potion.laevateinn.bibdesk;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Parses literal metadata only. No resolution of files, strings, TeX commands or remote identifiers. */
final class BibText {
    private static final Set<String> FIELDS = Set.of("title", "author", "editor", "year", "date", "doi",
            "journal", "journaltitle", "publisher", "booktitle", "volume", "number", "pages", "edition",
            "series", "school", "institution", "eprint", "archiveprefix", "isbn", "issn");
    private static final Pattern UNSAFE = Pattern.compile(
            "(?i)(?:[a-z]:[/\\\\]|\\\\\\\\|(?:^|\\s)/(?:home|users|mnt|tmp|var|private)/|file:|://"
                    + "|bearer\\s+|sk-[a-z0-9_-]{12,}|(?:token|password|api[_-]?key)\\s*[:=]"
                    + "|\\\\(?:input|include|write|read|open|catcode|csname|def|special|usepackage))");
    private static final Pattern DOI_PREFIX = Pattern.compile("(?i)^(?:https?://(?:dx\\.)?doi\\.org/|doi:\\s*)");

    record Signature(String type, Map<String, String> fields) {}

    // Import positions are transient. They must not affect metadata equality or round-trip checks.
    record Located(Work work, int line, int doiLine) {
        Located(Work work, int line) {
            this(work, line, 0);
        }
    }

    record Work(String type, String key, Map<String, String> fields) {
        Signature identity() {
            String doi = fields.get("doi");
            return doi != null ? new Signature("doi", Map.of("doi", doi)) : new Signature(type, fields);
        }

        String bib() {
            var text = new StringBuilder("@").append(type).append('{').append(key);
            fields.forEach((name, value) -> text.append(",\n  ").append(name).append(" = {").append(value).append('}'));
            return text.append("\n}").toString();
        }
    }

    static final class Invalid extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        Invalid(String message) {
            super(message);
        }
    }

    private final String input;
    private int i;
    private int counted;
    private int line = 1;

    BibText(String input) {
        this.input = input;
    }

    static boolean validKey(String key) {
        return key.matches("[A-Za-z0-9][A-Za-z0-9._:+-]{0,95}") && !UNSAFE.matcher(key).find();
    }

    static String checked(String field, String value) {
        if (field.equals("title") && value.codePoints().allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c))) {
            throw new Invalid("文献须提供非空 title 字段。");
        }
        if (field.equals("doi")) {
            value = DOI_PREFIX.matcher(value).replaceFirst("").toLowerCase(Locale.ROOT);
            if (!value.matches("(?U)10\\.[0-9]{4,9}/[^\\s?#{}]+")) throw new Invalid("请核对 DOI 字段格式。");
        }
        if (UNSAFE.matcher(value).find()) {
            throw new Invalid("字段疑似含本机路径、凭据或命令。请只保留公开书目信息。");
        }
        return value;
    }

    List<Work> parse() {
        return entries().stream().map(Located::work).toList();
    }

    List<Located> entries() {
        var works = new ArrayList<Located>();
        for (Located entry; (entry = next()) != null;) works.add(entry);
        return works;
    }

    // Library records have an exact boundary. Never parse an injected second entry as part of one.
    Work single() {
        var entry = next();
        if (entry == null || i != input.length()) throw syntax();
        return entry.work();
    }

    private Located next() {
        skip();
        while (i < input.length()) {
            // Each pasted BibTeX export can carry a BOM, including after the editor's help lines.
            if (current() == '\ufeff') i++;
            require('@');
            String type = word();
            if (!type.matches("[a-z][a-z0-9-]{0,39}") || Set.of("preamble", "string").contains(type)) {
                throw new Invalid("仅支持独立的 BibTeX 条目，请移除宏及前言。");
            }
            char close;
            if (take('{')) close = '}';
            else {
                require('(');
                close = ')';
            }
            if (type.equals("comment")) {
                comment(close);
                skip();
                continue;
            }
            skip();
            int keyLine = lineNumber();
            int start = i;
            while (i < input.length() && current() != ',' && current() != '%' && !Character.isWhitespace(current())) i++;
            String key = input.substring(start, i);
            if (!validKey(key)) throw new Invalid("第 " + keyLine + " 行，请使用不超过 96 位的英文数字键，可含点、下划线、冒号及加减号。");
            require(',');
            var fields = new TreeMap<String, String>();
            var fieldLines = new HashMap<String, Integer>();
            while (!take(close)) {
                int fieldLine = lineNumber();
                String field = word();
                boolean retained = FIELDS.contains(field);
                if (retained) {
                    Integer first = fieldLines.putIfAbsent(field, fieldLine);
                    if (first != null) throw new Invalid("第 " + fieldLine + " 行与第 " + first
                            + (field.equals("doi") ? " 行重复填写 DOI，请核实版本并只保留一个 DOI。" : " 行含重复字段，请先核对。"));
                }
                require('=');
                String value = value(retained);
                if (retained && !value.isEmpty()) {
                    try {
                        fields.put(field, checked(field, value));
                    } catch (Invalid error) {
                        throw new Invalid("第 " + fieldLine + " 行，" + error.getMessage());
                    }
                }
                if (!take(',')) {
                    require(close);
                    break;
                }
            }
            if (!fields.containsKey("title")) throw new Invalid("第 " + keyLine + " 行的文献须提供非空 title 字段。");
            return new Located(new Work(type, key, java.util.Collections.unmodifiableMap(fields)), keyLine,
                    fieldLines.getOrDefault("doi", 0));
        }
        return null;
    }

    private int lineNumber() {
        while (counted < i) {
            char c = input.charAt(counted++);
            if (c == '\r' || c == '\n' && (counted == 1 || input.charAt(counted - 2) != '\r')) line++;
        }
        return line;
    }

    private void comment(char close) {
        int start = lineNumber();
        int braces = 0;
        int parentheses = 0;
        while (i < input.length()) {
            char c = input.charAt(i++);
            if (c == '\\' && i < input.length()) i++;
            else if (c == '{') braces++;
            else if (c == '}' && braces > 0) braces--;
            else if (braces == 0 && c == '(' && close == ')') parentheses++;
            else if (braces == 0 && c == close) {
                if (parentheses == 0) return;
                parentheses--;
            }
        }
        throw new Invalid("第 " + start + " 行的多行注释未闭合。");
    }

    private String word() {
        skip();
        int start = i;
        while (Character.isLetterOrDigit(current()) || current() == '_' || current() == '-') i++;
        if (i == start) throw syntax();
        return input.substring(start, i).toLowerCase(Locale.ROOT);
    }

    private String value(boolean retained) {
        skip();
        char opening = current();
        if (opening != '{' && opening != '"') {
            String token = word();
            if (retained && !token.matches("[0-9]+")) throw new Invalid("请展开字符串宏，使用花括号或双引号包住字段。");
            return token;
        }
        int start = ++i;
        int depth = 0;
        while (i < input.length()) {
            char c = input.charAt(i++);
            if (c == '\\') {
                if (i == input.length()) throw syntax();
                i++;
            } else if (depth == 0 && c == (opening == '{' ? '}' : '"')) {
                String value = input.substring(start, i - 1).strip().replaceAll("\\s+", " ");
                // Stripping a final TeX control space would make the backslash escape the closing brace on disk.
                if (value.endsWith("\\")) value += " ";
                if (retained && value.codePoints().anyMatch(ch -> Character.isISOControl(ch)
                        || Character.getType(ch) == Character.FORMAT || Character.getType(ch) == Character.SURROGATE)) {
                    throw syntax();
                }
                return value;
            } else if (c == '{') depth++;
            else if (c == '}' && --depth < 0) throw syntax();
        }
        throw syntax();
    }

    private char current() {
        return i == input.length() ? 0 : input.charAt(i);
    }

    private void skip() {
        while (i < input.length()) {
            if (Character.isWhitespace(current())) i++;
            else if (current() == '%') {
                while (i < input.length() && current() != '\n' && current() != '\r') i++;
            } else return;
        }
    }

    private boolean take(char c) {
        skip();
        if (current() != c) return false;
        i++;
        return true;
    }

    private void require(char c) {
        if (!take(c)) throw syntax();
    }

    private Invalid syntax() {
        return new Invalid("第 " + lineNumber() + " 行附近的 BibTeX 格式无法识别。请检查括号、引号及字段分隔符。");
    }
}
