package com.xenoamess.cyan_potion.laevateinn.bibliography;

import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Citation;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Entry;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Issue;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Location;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** One forward-only scan. Treat commands and file names as text, never as executable input. */
final class SourceScanner {
    private static final Set<String> SINGLE = Set.of("cite", "citep", "citet", "citealt", "citealp", "citeauthor",
            "citeyear", "citeyearpar", "citenum", "citetitle", "citedate", "citeurl", "citefullauthor",
            "parencite", "textcite", "autocite", "footcite", "footcitetext", "smartcite", "supercite",
            "fullcite", "footfullcite", "notecite", "nocite", "onlinecite", "citeasnoun", "bibitem");
    private static final Set<String> MANY = Set.of("cites", "parencites", "textcites", "autocites",
            "footcites", "footcitetexts", "smartcites", "supercites");
    private static final Set<String> LITERAL = Set.of("verbatim", "verbatim*", "Verbatim", "Verbatim*",
            "lstlisting", "minted", "comment");
    private static final Set<String> DYNAMIC = Set.of("def", "gdef", "xdef", "edef", "let", "newcommand",
            "renewcommand", "providecommand", "newenvironment", "newdocumentcommand", "declarecitecommand",
            "catcode", "csname", "includeonly", "import", "subimport", "scantokens", "directlua");
    private static final Pattern KEY = Pattern.compile("[\\p{L}\\p{M}\\p{N}_:.+/@!?-]+");
    private final String file;
    private final String text;
    private final Set<String> files;
    private final List<Entry> entries;
    private final List<Citation> citations;
    private final List<Issue> issues;
    private int pos, line = 1, first, maximum;

    SourceScanner(String file, String text, Set<String> files, List<Entry> entries,
                  List<Citation> citations, List<Issue> issues) {
        this.file = file;
        this.text = text;
        this.files = files;
        this.entries = entries;
        this.citations = citations;
        this.issues = issues;
    }

    void scan(int maximum) throws IOException {
        this.maximum = maximum;
        if (file.toLowerCase(Locale.ROOT).endsWith(".bib")) bib();
        else tex();
    }

    private Location here() {
        return new Location(file, line, pos - first + 1);
    }

    private char current() {
        return pos < text.length() ? text.charAt(pos) : '\0';
    }

    private void advance() {
        if (current() == '\n') {
            line++;
            first = pos + 1;
        }
        if (pos < text.length()) pos++;
    }

    private boolean take(char c) {
        if (current() != c) return false;
        advance();
        return true;
    }

    private void comment() {
        while (pos < text.length() && current() != '\n') advance();
        take('\n');
        while (current() == ' ' || current() == '\t') advance();
    }

    private void spaces() {
        while (current() == '%' || Character.isWhitespace(current())) {
            if (current() == '%') comment();
            else advance();
        }
    }

    private void reserve() throws IOException {
        if (entries.size() + citations.size() + issues.size() >= maximum) {
            throw new IOException("索引项目过多，请按交付件分别清点");
        }
    }

    private void issue(Location at, String reason) throws IOException {
        reserve();
        issues.add(new Issue(at, reason));
    }

    private void tex() throws IOException {
        int depth = 0;
        while (pos < text.length()) {
            if (current() == '%') {
                comment();
                continue;
            }
            if (current() != '\\') {
                if (current() == '{') depth++;
                if (current() == '}' && --depth < 0) {
                    issue(here(), "未匹配的右花括号");
                    depth = 0;
                }
                advance();
                continue;
            }
            Location at = here();
            advance();
            int start = pos;
            while (Character.isLetter(current()) || current() == '@') advance();
            if (start == pos) {
                advance(); // An escaped %, backslash or other control symbol.
                continue;
            }
            String command = text.substring(start, pos);
            String name = command.toLowerCase(Locale.ROOT);
            if (name.equals("verb")) {
                take('*');
                char delimiter = current();
                if (delimiter == '\0' || delimiter == '\n') {
                    issue(at, "缺少 verb 定界符");
                    continue;
                }
                advance();
                while (current() != '\0' && current() != '\n' && current() != delimiter) advance();
                if (!take(delimiter)) issue(at, "verb 未闭合");
            } else if (name.equals("begin") || name.equals("end")) {
                spaces();
                String env = group('{', '}', at);
                if (name.equals("end") && env.equals("document")) break;
                if (name.equals("begin") && LITERAL.contains(env)) {
                    String end = "\\end{" + env + "}";
                    int i = text.indexOf(end, pos);
                    if (i < 0) {
                        issue(at, "原样文本环境未闭合");
                        return;
                    }
                    while (pos < i + end.length()) advance();
                }
            } else if (SINGLE.contains(name) || MANY.contains(name)) {
                spaces();
                if (take('*')) spaces();
                boolean many = MANY.contains(name);
                if (many) notes('(', ')', at);
                do {
                    notes('[', ']', at);
                    if (!take('{')) {
                        issue(at, "缺少引用键组");
                        break;
                    }
                    keys(name.equals("nocite") ? name : command, at);
                    spaces();
                } while (many && (current() == '{' || current() == '['));
            } else if (name.equals("bibliography") || name.equals("addbibresource")
                    || name.equals("input") || name.equals("include") || name.equals("subfile")) {
                spaces();
                notes('[', ']', at);
                String suffix = name.equals("bibliography") || name.equals("addbibresource") ? ".bib" : ".tex";
                String reference = group('{', '}', at);
                for (String part : reference.split(",", 257)) {
                    String path = part.strip();
                    if (!path.endsWith(suffix)) path += suffix;
                    if (path.startsWith("./")) path = path.substring(2);
                    if (!files.contains(path)) issue(at, "文件引用未在本轮清单中解析，未自动读取");
                }
            } else if (name.contains("cite") || name.startsWith("if") || DYNAMIC.contains(name)) {
                issue(at, "自定义引用、条件或宏展开需要人工确认");
            }
        }
        if (depth > 0) issue(here(), "花括号未闭合");
    }

    private void notes(char open, char close, Location at) throws IOException {
        for (int n = 0; n < 2 && current() == open; n++) {
            group(open, close, at);
            spaces();
        }
    }

    private String group(char open, char close, Location at) throws IOException {
        if (!take(open)) {
            issue(at, "缺少命令参数");
            return "";
        }
        int depth = 0;
        var value = new StringBuilder();
        while (pos < text.length()) {
            char c = current();
            if (c == '%') {
                comment();
                continue;
            }
            advance();
            if (depth == 0 && c == close) return value.toString();
            value.append(c);
            if (c == '\\') {
                if (Character.isLetter(current())) {
                    int start = pos;
                    while (Character.isLetter(current())) advance();
                    String nested = text.substring(start, pos);
                    if (nested.toLowerCase(Locale.ROOT).contains("cite")) issue(at, "参数中有嵌套引用");
                    value.append(nested);
                } else {
                    value.append(current());
                    advance();
                }
            } else if (c == '{') depth++;
            else if (c == '}' && depth > 0) depth--;
        }
        issue(at, "命令参数未闭合");
        return "";
    }

    private void keys(String command, Location at) throws IOException {
        boolean item = command.equalsIgnoreCase("bibitem");
        do {
            spaces();
            Location keyAt = here();
            var value = new StringBuilder();
            boolean dynamic = false;
            while (current() != ',' && current() != '}' && current() != '\0') {
                if (current() == '%') {
                    comment();
                } else if (current() == '{') {
                    dynamic = true;
                    group('{', '}', keyAt);
                } else if (take('\\')) {
                    dynamic = true;
                    advance();
                } else {
                    value.append(current());
                    advance();
                }
            }
            String key = value.toString().stripTrailing();
            if (current() == '\0' || (item && current() == ',')) {
                issue(at, "未闭合的引用或无效的 bibitem 键");
                return;
            }
            reserve();
            if (dynamic) {
                issue(keyAt, "动态或嵌套引用键");
            } else if (!KEY.matcher(key).matches() && !(command.equals("nocite") && key.equals("*"))) {
                issue(keyAt, "空引用键或不支持的键语法");
            } else if (item) {
                entries.add(new Entry(key, "bibitem", keyAt));
            } else {
                citations.add(new Citation(key, command, at, keyAt));
            }
        } while (take(','));
        take('}');
    }

    private void bib() throws IOException {
        while (pos < text.length()) {
            if (current() == '%') {
                comment();
                continue;
            }
            if (current() != '@') {
                advance();
                continue;
            }
            Location at = here();
            advance();
            spaces();
            int start = pos;
            while (Character.isLetterOrDigit(current()) || current() == '-') advance();
            String type = text.substring(start, pos).toLowerCase(Locale.ROOT);
            spaces();
            char opener = current();
            if (type.isEmpty() || (opener != '{' && opener != '(')) {
                issue(at, "无法识别的 BibTeX 记录头");
                continue;
            }
            char close = opener == '{' ? '}' : ')';
            advance();
            spaces();
            if (!type.equals("string") && !type.equals("comment") && !type.equals("preamble")) {
                Location keyAt = here();
                int keyStart = pos;
                while (current() != '\0' && current() != ',' && current() != close
                        && current() != '{' && !Character.isWhitespace(current())) advance();
                String key = text.substring(keyStart, pos);
                spaces();
                if (!KEY.matcher(key).matches() || (current() != ',' && current() != close)) {
                    issue(keyAt, "无法确认 BibTeX 键");
                } else {
                    reserve();
                    entries.add(new Entry(key, type, keyAt));
                }
            }
            bibBody(close, type.equals("comment"), at);
        }
    }

    private void bibBody(char close, boolean commentEntry, Location at) throws IOException {
        int braces = 0;
        boolean quoted = false;
        while (pos < text.length()) {
            char c = current();
            if (braces == 0 && !quoted && c == close) {
                advance();
                return;
            }
            if (c == '\\') {
                advance();
                advance();
                continue;
            }
            if (!commentEntry && braces == 0 && !quoted) {
                if (c == '%') {
                    comment();
                    continue;
                }
                if (c == ',') {
                    advance();
                    spaces();
                    int start = pos;
                    while (Character.isLetter(current())) advance();
                    String field = text.substring(start, pos).toLowerCase(Locale.ROOT);
                    if (field.equals("crossref") || field.equals("xref") || field.equals("xdata")
                            || field.equals("entryset") || field.equals("ids")) {
                        issue(at, "书目含继承、关联或别名字段，需核对生成的文献表");
                    }
                    continue;
                }
            }
            if (c == '{') braces++;
            else if (c == '}' && braces > 0) braces--;
            else if (c == '"' && braces == 0 && !commentEntry) quoted = !quoted;
            advance();
        }
        issue(at, "BibTeX 记录未闭合");
    }
}
