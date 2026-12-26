package com.xenoamess.cyan_potion.laevateinn.texcheck;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Offline checks for a frozen manuscript. No filesystem lookup, macro expansion, BibTeX processing
 * or TeX execution. Findings assist the editor and cannot authorize a build or certify safety.
 */
public final class TexPreflight {
    private static final int MAX_CHARS = 4 * 1024 * 1024;
    private static final int MAX_ISSUES = 200;
    private static final int MAX_NESTING = 512;
    private static final List<String> GRAPHICS = List.of(".pdf", ".png", ".jpg", ".jpeg", ".eps");
    private static final Set<String> LISTINGS = Set.of("Verbatim", "Verbatim*", "lstlisting");
    private static final Set<String> EXTERNAL_BLOCKS = Set.of("minted", "luacode", "luacode*", "filecontents", "filecontents*");
    private static final String NOTICE = "仅检查已提供的源码与附件清单。未展开宏、运行 TeX 或核验书目，不能证明编译成功或执行安全。";

    /** Stable editor categories, including limits that left some source unchecked. */
    public enum Kind {
        /** Possible external execution or file access. */
        EXTERNAL_ACTION,
        /** A command needs macro expansion or manual review. */
        UNSUPPORTED,
        /** Path violates the manuscript's relative path convention. */
        INVALID_PATH,
        /** Source or figure is absent from the supplied snapshot. */
        MISSING_FILE,
        /** A chapter recursively includes itself. */
        INCLUDE_CYCLE,
        /** The bounded check did not visit all reachable input. */
        LIMIT,
        /** A label has already been declared. */
        DUPLICATE_LABEL,
        /** A reference has no matching declaration. */
        UNKNOWN_LABEL,
        /** Missing document boundary or unbalanced delimiters. */
        STRUCTURE
    }

    /**
     * A diagnostic positioned in the approved snapshot.
     * @param kind editor category
     * @param file relative source name
     * @param line one-based line number
     * @param message explanation in Chinese
     */
    public record Issue(Kind kind, String file, int line, String message) { }

    /**
     * Only reachable source files are reported. No part of this report is a compiler receipt.
     * @param inspected distinct input names in order of first encounter
     * @param issues findings, including any inspection limit
     */
    public record Report(List<String> inspected, List<Issue> issues) {
        /** Freeze both lists so the caller can retain the report. */
        public Report {
            inspected = List.copyOf(inspected);
            issues = List.copyOf(issues);
        }

        /**
         * Render all findings and the limits of the check.
         * @return Chinese editor diagnostics
         */
        public String summary() {
            var text = new StringBuilder(NOTICE);
            if (issues.isEmpty()) text.append("\n本次预检未发现上述范围内的问题。");
            for (Issue i : issues) {
                text.append('\n').append(i.file()).append(" 第 ").append(i.line()).append(" 行  ").append(i.message());
            }
            return text.toString();
        }
    }

    private record At(String file, int line) {}
    private record Open(String token, At at) {}

    private final Map<String, String> sources;
    private final Set<String> assets;
    private final String folder;
    private final List<Issue> issues = new ArrayList<>();
    private final Set<String> inspected = new LinkedHashSet<>();
    private final Set<String> active = new HashSet<>();
    private final Map<String, At> labels = new LinkedHashMap<>();
    private final Map<String, At> references = new LinkedHashMap<>();
    private final ArrayDeque<Open> groups = new ArrayDeque<>();
    private final ArrayDeque<Open> environments = new ArrayDeque<>();
    private Open math;
    private boolean hasClass, hasDocument, truncated;
    private int remaining = MAX_CHARS;
    private int visits;

    private TexPreflight(String main, Map<String, String> sources, Set<String> assets) {
        this.sources = Map.copyOf(sources);
        this.assets = Set.copyOf(assets);
        folder = main.substring(0, main.lastIndexOf('/') + 1);
    }

    /**
     * Inspect a single main.tex, with no approved includes.
     * @param source approved manuscript text
     * @return static diagnostics
     */
    public static Report inspect(String source) {
        return inspect("main.tex", Map.of("main.tex", source), Set.of());
    }

    /**
     * Inspect only the named TeX sources reachable from main. Keys and asset names are relative to the
     * paper root with forward slashes. Literal includes resolve from the main document's folder.
     * Supply approved text snapshots in an in-memory map.
     * @param main relative path of the main TeX document
     * @param sources approved source text by relative path
     * @param assets names of approved figures
     * @return static diagnostics for the reachable manuscript
     */
    public static Report inspect(String main, Map<String, String> sources, Set<String> assets) {
        if (!validPath(main) || !main.endsWith(".tex")) {
            return new Report(List.of(), List.of(new Issue(Kind.INVALID_PATH, "主稿", 1, "请指定稿件内的相对 .tex 文件名。")));
        }
        TexPreflight check = new TexPreflight(main, sources, assets);
        At start = new At(main, 1);
        check.scan(main, start);
        if (check.inspected.contains(main) && !check.truncated) check.finish(start);
        return new Report(List.copyOf(check.inspected), check.issues);
    }

    private static boolean validPath(String path) {
        if (path == null || path.isBlank() || path.length() > 512 || path.startsWith("~")
                || path.codePoints().anyMatch(c -> Character.isISOControl(c) || "\\:|?*\"<>#{}$".indexOf(c) >= 0)) {
            return false;
        }
        for (String part : path.split("/", -1)) {
            if (part.isBlank() || part.endsWith(".") || !part.equals(part.strip()) || part.equalsIgnoreCase(".git")) {
                return false;
            }
        }
        return true;
    }

    private void issue(At at, Kind kind, String text) {
        if (truncated) return;
        if (issues.size() >= MAX_ISSUES || kind == Kind.LIMIT) {
            issues.add(new Issue(Kind.LIMIT, at.file(), at.line(), "已达到预检上限，后续内容尚未检查。"));
            truncated = true;
        } else issues.add(new Issue(kind, at.file(), at.line(), text));
    }

    private void scan(String file, At from) {
        String text = sources.get(file);
        if (text == null) {
            issue(from, Kind.MISSING_FILE, "所需源文件未列入本次稿件快照。");
            return;
        }
        if (active.contains(file)) {
            issue(from, Kind.INCLUDE_CYCLE, "出现循环包含，请核对主稿与分章的引用关系。");
            return;
        }
        if (++visits > 256 || active.size() >= 32 || text.length() > remaining) {
            issue(from, Kind.LIMIT, "");
            return;
        }
        remaining -= text.length();
        active.add(file);
        inspected.add(file);
        TexCursor cursor = new TexCursor(text);
        while (cursor.more() && !truncated) {
            char c = cursor.next();
            if ("%{}$^\\".indexOf(c) < 0) continue;
            At at = new At(file, cursor.line());
            switch (c) {
                case '%' -> cursor.comment();
                case '{' -> groups.push(new Open("{", at));
                case '}' -> {
                    if (groups.isEmpty()) issue(at, Kind.STRUCTURE, "缺少配对的左花括号。");
                    else groups.pop();
                }
                case '$' -> {
                    String token = cursor.take('$') ? "$$" : "$";
                    if (math == null) math = new Open(token, at);
                    else closeMath(at, token);
                }
                case '^' -> {
                    if (cursor.take('^')) issue(at, Kind.UNSUPPORTED, "发现可重新编码的字符，需人工核对。");
                }
                case '\\' -> command(cursor, at);
                default -> { }
            }
            if (groups.size() + environments.size() > MAX_NESTING || labels.size() + references.size() > 20000) {
                issue(at, Kind.LIMIT, "");
            }
        }
        active.remove(file);
    }

    private void command(TexCursor cursor, At at) {
        String name = cursor.command();
        switch (name) {
            case "write", "openout", "openin", "read", "readline", "ShellEscape", "DelayedShellEscape",
                 "directlua", "latelua", "luaexec", "special", "pdfobj", "pdfextension", "pdfshellescape",
                 "immediatewrite", "inputminted" ->
                    issue(at, Kind.EXTERNAL_ACTION, "发现可能访问文件、调用外部程序或嵌入脚本的命令，需人工核对。");
            case "catcode", "csname", "scantokens", "includeonly", "graphicspath", "import", "subimport" ->
                    issue(at, Kind.UNSUPPORTED, "该命令可能改变解析规则或文件范围，预检无法确定其效果。");
            case "lstset", "fvset" -> {
                String settings = literal(cursor, at);
                if (settings != null && !TexCursor.passiveCodeKeys(settings)) {
                    issue(at, Kind.UNSUPPORTED, "全局代码环境设置可能启用 TeX 指令，请另行核对。");
                }
            }
            case "verb" -> {
                checkLiteralContext(at);
                if (!cursor.skipVerb()) issue(at, Kind.STRUCTURE, "行内原文缺少结束符。");
            }
            case "(", "[" -> {
                if (math != null) issue(at, Kind.STRUCTURE, "前一公式尚未结束。");
                else math = new Open(name, at);
            }
            case ")" -> closeMath(at, "(");
            case "]" -> closeMath(at, "[");
            case "documentclass" -> {
                if (hasClass || hasDocument) issue(at, Kind.STRUCTURE, "文档类应仅在正文前声明一次。");
                hasClass = true;
                if (!cursor.options()) issue(at, Kind.UNSUPPORTED, "无法静态读取文档类选项。");
                else literal(cursor, at);
            }
            case "begin", "end" -> environment(cursor, at, name.equals("begin"));
            case "input", "include", "includegraphics" -> include(cursor, at, name);
            case "label" -> {
                String key = literal(cursor, at);
                if (key == null) return;
                At previous = labels.putIfAbsent(key, at);
                if (previous != null) issue(at, Kind.DUPLICATE_LABEL, "标签重复，首次定义位于 "
                        + previous.file() + " 第 " + previous.line() + " 行。");
            }
            case "ref", "eqref", "pageref", "autoref", "nameref", "vref", "Vref", "cref", "Cref",
                 "crefrange", "Crefrange" -> {
                cursor.take('*');
                int count = name.endsWith("range") ? 2 : 1;
                for (int i = 0; i < count; i++) {
                    String keys = literal(cursor, at);
                    if (keys == null) return;
                    String[] entries = name.equals("cref") || name.equals("Cref") ? keys.split(",", -1) : new String[]{keys};
                    for (String entry : entries) references.putIfAbsent(entry.strip(), at);
                }
            }
            default -> { }
        }
    }

    private String literal(TexCursor cursor, At at) {
        String value = cursor.literal();
        if (value != null && !value.isBlank() && !computed(value)) return value;
        issue(at, Kind.UNSUPPORTED, "缺少明确的参数，或参数依赖宏展开。");
        return null;
    }

    private static boolean computed(String value) {
        return value.indexOf('#') >= 0 || value.contains("^^");
    }

    private void checkLiteralContext(At at) {
        if (!groups.isEmpty()) issue(at, Kind.UNSUPPORTED, "原文内容位于花括号组内，需确认是否作为宏参数读取。");
    }

    private void closeMath(At at, String opening) {
        if (math == null || !math.token.equals(opening)) {
            issue(at, Kind.STRUCTURE, "数学模式的起止符不匹配。");
        }
        math = null;
    }

    private void environment(TexCursor cursor, At at, boolean opening) {
        String value = literal(cursor, at);
        if (value == null) return;
        boolean document = value.equals("document");
        if (opening) {
            if (document) {
                if (hasDocument || !environments.isEmpty()) issue(at, Kind.STRUCTURE, "正文起点重复或位于其他环境内。");
                hasDocument = true;
            }
            boolean external = EXTERNAL_BLOCKS.contains(value);
            boolean listing = LISTINGS.contains(value);
            if (external || listing || value.equals("verbatim") || value.equals("verbatim*") || value.equals("comment")) {
                if (external) issue(at, Kind.EXTERNAL_ACTION, "此环境可能写文件或运行外部代码。");
                checkLiteralContext(at);
                if (listing && !cursor.passiveListing()) {
                    issue(at, Kind.UNSUPPORTED, "代码环境的选项可能启用 TeX 指令，请另行核对。");
                }
                if (!cursor.skipBlock(value)) issue(at, Kind.STRUCTURE, "原文环境没有结束。");
                return;
            }
            environments.push(new Open(value, at));
        } else {
            if (environments.isEmpty() || !environments.peek().token.equals(value)) {
                issue(at, Kind.STRUCTURE, "环境结束标记与当前环境不匹配。");
            } else {
                environments.pop();
            }
        }
    }

    private void include(TexCursor cursor, At at, String command) {
        boolean graphic = command.equals("includegraphics");
        if (graphic) {
            cursor.take('*');
            if (!cursor.options()) {
                issue(at, Kind.UNSUPPORTED, "无法静态读取插图选项。");
                return;
            }
        }
        if (cursor.pipe()) {
            issue(at, Kind.EXTERNAL_ACTION, "发现外部命令管道。");
            return;
        }
        String path = command.equals("input") ? cursor.input() : cursor.literal();
        if (path == null || path.isBlank()) {
            issue(at, Kind.UNSUPPORTED, "无法确定文件名，未读取其他文件。");
            return;
        }
        if (path.length() > 512) {
            issue(at, Kind.INVALID_PATH, "文件名过长，无法在快照中定位。");
            return;
        }
        int start = 0;
        while (path.startsWith("./", start)) start += 2;
        path = path.substring(start);
        // Keep literal traversal diagnostics even if part of the name is a macro parameter.
        if (!validPath(path.replace('#', '_'))) {
            issue(at, Kind.INVALID_PATH, "请使用主稿目录内的相对路径，不能包含上级目录或特殊路径。");
            return;
        }
        if (computed(path)) {
            issue(at, Kind.UNSUPPORTED, "文件名含宏参数或字符重编码，未读取其他文件。");
            return;
        }
        String target = folder + path;
        boolean extension = path.lastIndexOf('.') > path.lastIndexOf('/');
        if (graphic) {
            if (!assets.contains(target) && (extension || GRAPHICS.stream().noneMatch(ext -> assets.contains(target + ext)))) {
                issue(at, Kind.MISSING_FILE, "未在本次稿件的附件清单中找到插图。");
            }
        } else if (extension && !target.endsWith(".tex")) {
            issue(at, Kind.UNSUPPORTED, "仅展开明确指定的 TeX 源文件。");
        } else scan(extension ? target : target + ".tex", at);
    }

    private void finish(At start) {
        if (!hasClass) issue(start, Kind.STRUCTURE, "未找到文档类声明。");
        if (!hasDocument) issue(start, Kind.STRUCTURE, "未找到正文起点。");
        if (math != null) issue(math.at, Kind.STRUCTURE, "公式没有结束。");
        for (Open group : groups) issue(group.at, Kind.STRUCTURE, "缺少配对的右花括号。");
        for (Open env : environments) {
            issue(env.at, Kind.STRUCTURE, env.token.equals("document") ? "未找到正文终点。" : "环境没有结束。");
        }
        references.forEach((key, at) -> {
            if (!labels.containsKey(key)) issue(at, Kind.UNKNOWN_LABEL, "此处引用的标签未在已检查的源码中定义。");
        });
    }
}
