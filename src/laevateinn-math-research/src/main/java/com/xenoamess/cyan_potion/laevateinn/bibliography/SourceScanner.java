package com.xenoamess.cyan_potion.laevateinn.bibliography;

import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Citation;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Entry;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Issue;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Link;
import com.xenoamess.cyan_potion.laevateinn.bibliography.BibliographyIndex.Location;
import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** One forward-only scan. Treat commands and file names as text, never as executable input. */
final class SourceScanner {
    private static final Set<String> SINGLE = Set.of("cite", "citep", "citet", "citealt", "citealp", "citeauthor",
            "citeyear", "citeyearpar", "citenum", "citetitle", "citedate", "citeurl", "citefullauthor",
            "parencite", "textcite", "autocite", "footcite", "footcitetext", "smartcite", "supercite",
            "fullcite", "footfullcite", "notecite", "nocite", "onlinecite", "citeasnoun",
            "citetalias", "citepalias", "bibitem");
    private static final Set<String> MANY = Set.of("cites", "parencites", "textcites", "autocites",
            "footcites", "footcitetexts", "smartcites", "supercites");
    private static final Pattern VOLUME = Pattern.compile("(?:p|f|ft|s|t|a)?volcites?");
    private static final Set<String> DELIMITED = Set.of("verb", "lstinline", "url", "nolinkurl");
    private static final Set<String> LITERAL = Set.of("verbatim", "verbatim*", "Verbatim", "Verbatim*",
            "BVerbatim", "LVerbatim", "SaveVerbatim", "VerbatimOut", "filecontents", "filecontents*",
            "lstlisting", "minted", "comment");
    private static final Set<String> DYNAMIC = Set.of("def", "gdef", "xdef", "edef", "let", "newcommand",
            "renewcommand", "providecommand", "newenvironment", "newdocumentcommand", "declarecitecommand",
            "catcode", "csname", "includeonly", "import", "subimport", "scantokens", "directlua");
    private static final Pattern KEY = Pattern.compile("[\\p{L}\\p{M}\\p{N}_:.+/@!?-]+");
    private static final Pattern LITERAL_VALUE = Pattern.compile("\\{([^{}\\\\]*)}|\"([^\"{}\\\\]*)\"");
    private static final Pattern REFERENCES = Pattern.compile("(?im)^\\h*# References\\h*$");
    private static final Pattern ARTICLE_HEADER = Pattern.compile("% Mathematical Days article v[1-9][0-9]*+\\n");
    private static final Pattern NUMBER = Pattern.compile("\\[([1-9][0-9]*+)]");
    private static final Pattern NUMBERED_ROW = Pattern.compile(NUMBER.pattern() + "\\h+\\S");
    private static final Pattern UNCLEAR = Pattern.compile("\\[\\h*[0-9?]|\\?\\?");
    private final String file;
    private final String text;
    private final Set<String> files;
    private final List<Entry> entries;
    private final List<Citation> citations;
    private final List<Issue> issues;
    private final List<Link> links;
    private int pos, line = 1, first;

    SourceScanner(String file, String text, Set<String> files, List<Entry> entries,
                  List<Citation> citations, List<Issue> issues, List<Link> links) {
        this.file = file;
        this.text = text;
        this.files = files;
        this.entries = entries;
        this.citations = citations;
        this.issues = issues;
        this.links = links;
    }

    void scan() throws IOException {
        if (file.toLowerCase(Locale.ROOT).endsWith(".bib")) bib();
        else if (!numberedArticle()) tex();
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

    private void issue(Location at, String reason) {
        issues.add(new Issue(at, reason));
    }

    // Keep empty list members visible, including the last. A single-file command can have a
    // literal comma in the name. Process one part at a time without allocating a split array.
    private static void values(String input, boolean multiple, Consumer<String> visit) {
        int start = 0;
        if (multiple) {
            for (int comma; (comma = input.indexOf(',', start)) >= 0; start = comma + 1) {
                visit.accept(input.substring(start, comma).strip());
            }
        }
        visit.accept(input.substring(start).strip());
    }

    // ReferenceDesk supplies the original English body. StudioChecks supplies the compiled edition's
    // main.tex. Count the same markers, but retain positions in the actual text each caller displays.
    private boolean numberedArticle() throws IOException {
        var article = ArticleSource.read(text);
        if (article.isEmpty() && ARTICLE_HEADER.matcher(text).lookingAt()) {
            issue(here(), "未能完整还原本版排版稿，请核对源码和编号书目。");
            return false;
        }
        String body = article.isPresent() ? article.get().body().replace("\r\n", "\n").replace('\r', '\n') : text;
        var heading = REFERENCES.matcher(body);
        if (!heading.find()) return false;
        int end = text.length();
        if (article.isPresent()) {
            // Rendering keeps physical body lines, but escaping and formula notation can shift columns.
            String title = "\\maketitle\n";
            int start = text.indexOf(title);
            end = text.lastIndexOf("\n\\end{document}");
            if (start < 0 || end <= start) return false;
            while (pos < start + title.length()) advance();
        } else {
            // An example inside an arbitrary TeX document must never switch off the TeX scanner.
            try {
                ArticleSource.write("Index", text);
            } catch (ArticleSource.LineError unsupported) {
                return false;
            } catch (IOException unavailable) {
                issue(here(), "未能完整检查编号稿件，请核对正文和本机可用内存。");
                return false;
            }
        }
        int headingLine = line;
        for (int i = 0; i < heading.start(); i++) if (body.charAt(i) == '\n') headingLine++;
        numberedCitations(headingLine, end);
        numberedEntries(headingLine, end);
        return true;
    }

    private void numberedCitations(int headingLine, int end) throws IOException {
        var number = NUMBER.matcher(text);
        var unclear = UNCLEAR.matcher(text);
        while (line < headingLine && pos < end) {
            if (text.startsWith("\\$", pos)) {
                advance();
                advance();
                continue;
            }
            // ArticleSource accepts exactly these four delimiters. Numeric indices are not citations.
            String close = text.startsWith("$$", pos) ? "$$" : current() == '$' ? "$"
                    : text.startsWith("\\(", pos) ? "\\)" : text.startsWith("\\[", pos) ? "\\]" : null;
            if (close != null) {
                int start = pos + close.length();
                int stop = text.indexOf(close, start);
                // Keep the same formula boundaries as ArticleSource, including a literal \$.
                while (current() == '$' && stop > start && text.charAt(stop - 1) == '\\') {
                    stop = text.indexOf(close, stop + 1);
                }
                if (stop < 0 || stop >= end) {
                    issue(here(), "无法区分公式下标与引文");
                    return;
                }
                while (pos < stop + close.length()) advance();
            } else if (current() == '[' && number.region(pos, end).lookingAt()) {
                citations.add(new Citation(number.group(1), "numbered", here(), here()));
                while (pos < number.end()) advance();
            } else {
                if ((current() == '[' || current() == '?') && unclear.region(pos, end).lookingAt()) {
                    issue(here(), "无法识别引文编号，请逐条使用 [1][2] 形式");
                }
                advance();
            }
        }
    }

    private void numberedEntries(int headingLine, int end) throws IOException {
        var row = NUMBERED_ROW.matcher(text);
        int rows = 0;
        while (pos < end) {
            if (line > headingLine && Character.isWhitespace(current())) {
                advance();
                continue;
            }
            if (line > headingLine) {
                if (row.region(pos, end).lookingAt()) {
                    String key = row.group(1);
                    entries.add(new Entry(key, "numbered", here()));
                    if (!key.equals(Integer.toString(++rows))) issue(here(), "书目编号不连续或重复");
                } else {
                    issue(here(), "书目应每行一条，以 [1] 等编号开头");
                }
            }
            while (pos < end && current() != '\n') advance();
            take('\n');
        }
        if (rows == 0) issue(here(), "未见编号书目条目");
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
            while (Character.isLetter(current())) advance();
            // Preserve internal control words, but allow @ itself to delimit e.g. \verb@...@.
            if (current() == '@' && !DELIMITED.contains(text.substring(start, pos).toLowerCase(Locale.ROOT))) {
                while (Character.isLetter(current()) || current() == '@') advance();
            }
            if (start == pos) {
                advance(); // An escaped %, backslash or other control symbol.
                continue;
            }
            String command = text.substring(start, pos);
            String name = command.toLowerCase(Locale.ROOT);
            if (DELIMITED.contains(name) || name.equals("mintinline") || name.equals("href")) {
                inlineLiteral(name, at);
            } else if (name.equals("begin") || name.equals("end")) {
                spaces();
                String env = group('{', '}', at);
                if (name.equals("end") && env.equals("document")) break;
                if (name.equals("begin") && LITERAL.contains(env)) {
                    if (env.equals("lstlisting") || env.equals("minted") || env.contains("Verbatim")) {
                        codeOptions(at);
                    }
                    String end = "\\end{" + env + "}";
                    int i = literalEnd(end);
                    if (i < 0) {
                        issue(at, "原样文本环境未闭合");
                        return;
                    }
                    while (pos < i + end.length()) advance();
                }
            } else if (SINGLE.contains(name) || MANY.contains(name) || VOLUME.matcher(name).matches()) {
                spaces();
                if (take('*')) spaces();
                boolean volume = name.contains("volcite");
                boolean many = MANY.contains(name) || (volume && name.endsWith("s"));
                if (many) notes('(', ')', at);
                do {
                    // Each biblatex volume citation has [prenote]{volume}[pages]{key}.
                    if (volume) {
                        notes('[', ']', at);
                        if (group('{', '}', at).isBlank()) {
                            issue(at, "缺少引用卷号");
                            break;
                        }
                        spaces();
                    }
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
                String reference = name.equals("input") && current() != '{'
                        ? bareInput() : group('{', '}', at);
                values(reference, name.equals("bibliography"), path -> {
                    if (!path.toLowerCase(Locale.ROOT).endsWith(suffix)) path += suffix;
                    if (path.startsWith("./")) path = path.substring(2);
                    if (!files.contains(path)) issue(at, "文件引用未在本轮清单中解析，未自动读取");
                });
            } else if (name.equals("defcitealias")) {
                // Defining a natbib alias does not cite the work. Count each use below its own key.
                spaces();
                if (!KEY.matcher(group('{', '}', at).strip()).matches()) issue(at, "无法确认引用别名的键");
                spaces();
                group('{', '}', at);
            } else if (name.equals("citetext")) {
                // Natbib groups ordinary citation commands inside this wrapper.
                spaces();
                if (current() != '{') issue(at, "缺少合并引用组");
            } else if (name.contains("cite") || DYNAMIC.contains(name)
                    || (name.startsWith("if") && !command.equals("iff"))) {
                issue(at, "自定义引用、条件或宏展开需要人工确认");
            }
        }
        if (depth > 0) issue(here(), "花括号未闭合");
    }

    private void codeOptions(Location at) throws IOException {
        while (current() == ' ' || current() == '\t') advance();
        if (current() == '[') {
            var options = group('[', ']', at).toLowerCase(Locale.ROOT);
            if (options.contains("escape") || options.contains("texcl") || options.contains("commandchars")) {
                issue(at, "代码可能夹有可执行的排版命令，需要人工确认");
            }
            while (current() == ' ' || current() == '\t') advance();
        }
    }

    private void inlineLiteral(String name, Location at) throws IOException {
        boolean url = name.equals("url") || name.equals("nolinkurl") || name.equals("href");
        if (!url) take('*');
        boolean verb = name.equals("verb");
        if (url) {
            // A URL may contain a literal % escape. Do not discard the rest of the physical line.
            while (current() == ' ' || current() == '\t') advance();
            // Only the first argument of href is literal. Its visible label can contain a citation.
            if (name.equals("href")) {
                notes('[', ']', at);
                if (current() != '{') {
                    issue(at, "缺少链接目标");
                    return;
                }
            } else if (current() == '\\') {
                issue(at, "链接使用动态参数，需要人工确认");
                return;
            }
        } else if (!verb) {
            codeOptions(at);
            if (name.equals("mintinline")) {
                if (group('{', '}', at).isBlank()) {
                    issue(at, "缺少行内代码语言");
                    return;
                }
                while (current() == ' ' || current() == '\t') advance();
            }
        }
        char delimiter = current();
        if (delimiter == '\0' || delimiter == '\n') {
            issue(at, "缺少 " + name + " 定界符");
            return;
        }
        advance();
        // Inline code treats percent signs as data, including when used as a delimiter.
        boolean braced = !verb && delimiter == '{';
        int depth = 1;
        while (current() != '\0' && current() != '\n') {
            char c = current();
            advance();
            if (!braced) {
                if (c == delimiter) return;
            } else if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return;
        }
        issue(at, name + " 未闭合");
    }

    private int literalEnd(String end) {
        // A commented example of the end marker inside a literal block is not a closing line.
        boolean inline = true, permitted = true;
        for (int i = pos; i < text.length(); i++) {
            char c = text.charAt(i);
            if (permitted && c == '\\' && text.startsWith(end, i)) return i;
            if (c == '\n') {
                inline = false;
                permitted = true;
            } else if (c == '%' || (!inline && !Character.isWhitespace(c))) {
                permitted = false;
            }
        }
        return -1;
    }

    private String bareInput() {
        StringBuilder value = new StringBuilder();
        while (!Character.isWhitespace(current()) && current() != '\0'
                && current() != '\\' && current() != '}' && current() != '{') {
            if (current() == '%') comment();
            else {
                value.append(current());
                advance();
            }
        }
        return value.toString();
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
            String child = null;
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
                    entries.add(new Entry(key, type, keyAt));
                    child = key;
                }
            }
            bibBody(close, type.equals("comment"), child, at);
        }
    }

    private void relation(String child, String field, char close, Location at) throws IOException {
        spaces();
        if (take('=')) {
            spaces();
            var literal = LITERAL_VALUE.matcher(text).region(pos, text.length());
            if (literal.lookingAt()) {
                String value = literal.group(1) == null ? literal.group(2) : literal.group(1);
                while (pos < literal.end()) advance();
                spaces();
                if (current() == ',' || current() == close) {
                    if (field.equals("xdata") || value.indexOf(',') < 0) {
                        values(value, true, key -> {
                            if (KEY.matcher(key).matches()) {
                                links.add(new Link(child, key, field, at));
                            } else {
                                issue(at, "书目关联键无效");
                            }
                        });
                        return;
                    }
                }
            }
        }
        issue(at, "书目关联含动态或无效字段，需核对生成的文献表");
    }

    private void bibBody(char close, boolean commentEntry, String child, Location at) throws IOException {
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
                    Location fieldAt = here();
                    int start = pos;
                    while (Character.isLetterOrDigit(current()) || current() == '-' || current() == '_') advance();
                    String field = text.substring(start, pos).toLowerCase(Locale.ROOT);
                    if (child != null && (field.equals("crossref") || field.equals("xref") || field.equals("xdata"))) {
                        relation(child, field, close, fieldAt);
                    } else if (child != null && (field.equals("entryset") || field.equals("ids"))) {
                        issue(fieldAt, "书目含集合或别名字段，需核对生成的文献表");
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
