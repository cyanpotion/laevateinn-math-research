package com.xenoamess.cyan_potion.laevateinn.texcheck;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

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
    private static final int MAX_NESTING = 512;
    private static final List<String> GRAPHICS = List.of(".pdf", ".png", ".jpg", ".jpeg", ".eps");
    private static final Set<String> MATH_ENVIRONMENTS = Set.of("math", "displaymath", "equation", "equation*",
            "eqnarray", "eqnarray*", "align", "align*", "alignat", "alignat*", "flalign", "flalign*",
            "gather", "gather*", "multline", "multline*");
    private static final Set<String> INNER_MATH = Set.of("aligned", "alignedat", "gathered", "split",
            "cases", "matrix", "pmatrix", "bmatrix", "Bmatrix", "vmatrix", "Vmatrix", "smallmatrix", "array");
    private static final Set<String> LISTINGS = Set.of("Verbatim", "Verbatim*", "lstlisting");
    private static final Set<String> EXTERNAL_BLOCKS = Set.of("minted", "luacode", "luacode*", "filecontents",
            "filecontents*", "VerbatimOut");
    private static final String NOTICE = "仅检查已提供的源码与附件清单。未展开宏、运行 TeX 或核验书目，不能证明编译成功或执行安全。";

    /** Stable editor categories, including limits that left some source unchecked. */
    public enum Kind {
        /** Possible external execution or file access. */
        EXTERNAL_ACTION,
        /** A command needs macro expansion or manual review. */
        UNSUPPORTED,
        /** Path violates the manuscript's relative path convention. */
        INVALID_PATH,
        /** A source, figure or bibliography is absent from the supplied snapshot. */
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
            var text = new StringBuilder(reportText(NOTICE));
            if (issues.isEmpty()) text.append(reportText("\n本次预检未发现上述范围内的问题。"));
            for (Issue i : issues) {
                text.append('\n').append(i.file()).append(reportText(" 第 ")).append(i.line()).append(reportText(" 行  ")).append(i.message());
            }
            return text.toString();
        }
    }

    private record At(String file, int line) {}
    private record Reference(String key, At at) {}
    private record Open(String token, At at) {}
    private record Delimiter(At at, int formulaDepth, int groupDepth, int environmentDepth) {}
    private record Formula(String token, At at, int groupDepth, int environmentDepth) {
        boolean environment() { return MATH_ENVIRONMENTS.contains(token); }
    }

    private final Map<String, String> sources;
    private final Set<String> assets;
    private final String folder;
    private final boolean checkBibliographies;
    private Set<String> includedChapters;
    private boolean omissionReported;
    private final List<Issue> issues = new ArrayList<>();
    private final Set<String> inspected = new LinkedHashSet<>();
    private final Set<String> active = new HashSet<>();
    private final Map<String, At> labels = new LinkedHashMap<>();
    private final Set<Reference> references = new LinkedHashSet<>();
    private final ArrayDeque<Open> groups = new ArrayDeque<>();
    private final ArrayDeque<Open> environments = new ArrayDeque<>();
    private final ArrayDeque<Formula> formulas = new ArrayDeque<>();
    private final ArrayDeque<Delimiter> delimiters = new ArrayDeque<>();
    private At documentEnd;
    private boolean reviewEnglish;
    private At firstHan;
    private boolean hasClass, hasDocument, trailingReported, truncated;
    private int repeatedIncludes;

    private TexPreflight(String main, Map<String, String> sources, Set<String> assets, boolean checkBibliographies) {
        this.checkBibliographies = checkBibliographies;
        this.sources = Map.copyOf(sources);
        this.assets = Set.copyOf(assets);
        folder = main.substring(0, main.lastIndexOf('/') + 1);
    }

    /**
     * Inspect a single main.tex, with no approved includes. Bibliography names are checked for
     * unsafe paths only, as the editor does not provide a bibliography inventory.
     * @param source approved manuscript text
     * @return static diagnostics
     */
    public static Report inspect(String source) {
        return new TexPreflight("main.tex", Map.of("main.tex", source), Set.of(), false).run("main.tex");
    }

    /**
     * Also flag the first Han character in plain body text of a handwritten English manuscript.
     * This is an editing hint only. Macro arguments and math are deliberately left out.
     * @param source handwritten manuscript text
     * @return static diagnostics for the editor
     */
    public static Report inspectEnglish(String source) {
        var scanner = new TexPreflight("main.tex", Map.of("main.tex", source), Set.of(), false);
        scanner.reviewEnglish = true;
        return scanner.run("main.tex");
    }

    /**
     * Inspect only the named TeX sources reachable from main. Keys and asset names are relative to the
     * paper root with forward slashes. Literal includes resolve from the main document's folder.
     * Supply approved text snapshots in an in-memory map.
     * @param main relative path of the main TeX document
     * @param sources approved source text by relative path
     * @param assets names of approved figures and bibliography files, without file contents
     * @return static diagnostics for the reachable manuscript
     */
    public static Report inspect(String main, Map<String, String> sources, Set<String> assets) {
        if (!validPath(main) || !texSource(main)) {
            return new Report(List.of(), List.of(new Issue(Kind.INVALID_PATH, reportText("主稿"), 1, reportText("请指定稿件内的相对 .tex 文件名。"))));
        }
        return new TexPreflight(main, sources, assets, true).run(main);
    }

    private Report run(String main) {
        try {
            At start = new At(main, 1);
            scan(main, start);
            if (inspected.contains(main) && !truncated) finish(start);
            if (firstHan != null) issue(firstHan, Kind.UNSUPPORTED, reportText("正文中发现汉字，请核对是否需要改为英文。"));
            return new Report(List.copyOf(inspected), issues);
        } catch (OutOfMemoryError unavailable) {
            return new Report(List.of(), List.of(new Issue(Kind.LIMIT, main, 1, reportText("本机内存不足，未能完成预检。"))));
        }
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
        issues.add(new Issue(kind, at.file(), at.line(), text));
        if (kind == Kind.LIMIT) truncated = true;
    }

    private void scan(String file, At from) {
        String text = sources.get(file);
        if (text == null) {
            issue(from, Kind.MISSING_FILE, reportText("所需源文件未列入本次稿件快照。"));
            return;
        }
        if (active.contains(file)) {
            issue(from, Kind.INCLUDE_CYCLE, reportText("出现循环包含，请核对主稿与分章的引用关系。"));
            return;
        }
        // Guard recursion and exponential re-expansion. Only repeat visits count as extra work.
        if (active.size() >= 32 || inspected.contains(file) && ++repeatedIncludes > 256) {
            issue(from, Kind.LIMIT, reportText("分章嵌套过深或重复展开过多，后续内容尚未检查。"));
            return;
        }
        active.add(file);
        inspected.add(file);
        TexCursor cursor = new TexCursor(text);
        while (cursor.more() && !truncated) {
            if (reviewEnglish && firstHan == null && hasDocument && documentEnd == null && cursor.startsHan()
                    && groups.isEmpty() && formulas.isEmpty() && !environments.peek().token.equals("thebibliography")) {
                firstHan = new At(file, cursor.line());
            }
            char c = cursor.next();
            if (documentEnd != null && !trailingReported && c != '%' && !Character.isWhitespace(c)) {
                // Still inspect the entire saved text for file operations and other unsafe commands.
                issue(new At(file, cursor.line()), Kind.STRUCTURE, reportText("正文终点后仍有内容，可能不会排入 PDF。终点位于 ")
                        + documentEnd.file() + reportText(" 第 ") + documentEnd.line() + reportText(" 行。"));
                trailingReported = true;
            }
            if ("%{}$^\\".indexOf(c) < 0) continue;
            At at = new At(file, cursor.line());
            switch (c) {
                case '%' -> cursor.comment();
                case '{' -> groups.push(new Open("{", at));
                case '}' -> {
                    if (groups.isEmpty()) issue(at, Kind.STRUCTURE, reportText("缺少配对的左花括号。"));
                    else {
                        groups.pop();
                        finishFormulasOutsideScope();
                    }
                }
                case '$' -> {
                    Formula current = currentFormula();
                    // In $a$$b$ the middle dollars close and reopen inline math.
                    if (current != null && current.token.equals("$")) closeMath(at, "$");
                    else {
                        String token = cursor.take('$') ? "$$" : "$";
                        if (current == null || current.environment()) openMath(at, token);
                        else closeMath(at, token);
                    }
                }
                case '^' -> {
                    if (cursor.take('^')) issue(at, Kind.UNSUPPORTED, reportText("发现可重新编码的字符，需人工核对。"));
                }
                case '\\' -> command(cursor, at);
                default -> { }
            }
            if (groups.size() + environments.size() + formulas.size() + delimiters.size() > MAX_NESTING) {
                issue(at, Kind.LIMIT, reportText("分组、环境或公式嵌套过深，后续内容尚未检查。"));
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
                    issue(at, Kind.EXTERNAL_ACTION, reportText("发现可能访问文件、调用外部程序或嵌入脚本的命令，需人工核对。"));
            case "includeonly" -> includeOnly(cursor, at);
            case "catcode", "csname", "scantokens", "graphicspath", "import", "subimport", "subfile",
                 "subfileinclude", "inputfrom", "subinputfrom", "includefrom", "subincludefrom", "endinput",
                 "InputIfFileExists", "IfFileExists" ->
                    issue(at, Kind.UNSUPPORTED, reportText("该命令可能改变解析规则或文件范围，预检无法确定其效果。"));
            case "lstset", "fvset" -> {
                String settings = literal(cursor, at);
                if (settings != null && !TexCursor.passiveCodeKeys(settings)) {
                    issue(at, Kind.UNSUPPORTED, reportText("全局代码环境设置可能启用 TeX 指令，请另行核对。"));
                }
            }
            case "verb" -> {
                checkLiteralContext(at);
                if (!cursor.skipVerb()) issue(at, Kind.STRUCTURE, reportText("行内原文缺少结束符。"));
            }
            case "(", "[" -> openMath(at, name);
            case ")" -> closeMath(at, "(");
            case "]" -> closeMath(at, "[");
            case "left", "right", "middle" -> delimiter(at, name);
            case "documentclass" -> {
                if (hasClass || hasDocument) issue(at, Kind.STRUCTURE, reportText("文档类应仅在正文前声明一次。"));
                hasClass = true;
                dependency(cursor, at, false, false);
            }
            case "usepackage", "RequirePackage" -> dependency(cursor, at, true, false);
            case "LoadClass", "bibliographystyle" -> dependency(cursor, at, false, false);
            case "bibliography" -> dependency(cursor, at, true, true);
            case "nobibliography" -> {
                if (!cursor.take('*')) dependency(cursor, at, true, true);
            }
            case "addbibresource", "addglobalbib", "addsectionbib" -> dependency(cursor, at, false, true);
            case "begin", "end" -> environment(cursor, at, name.equals("begin"));
            case "input", "include", "includegraphics" -> include(cursor, at, name);
            case "label" -> {
                // cleveref accepts a type override before the key. Rescan any computed type normally.
                if (!cursor.options()) {
                    issue(at, Kind.UNSUPPORTED, reportText("无法静态读取标签类型。"));
                    return;
                }
                String key = literal(cursor, at);
                if (key == null || documentEnd != null) return;
                At previous = labels.putIfAbsent(key, at);
                if (previous != null) issue(at, Kind.DUPLICATE_LABEL, reportText("标签重复，首次定义位于 ")
                        + previous.file() + reportText(" 第 ") + previous.line() + reportText(" 行。"));
            }
            case "ref", "eqref", "pageref", "autoref", "autopageref", "nameref", "vref", "Vref", "cref", "Cref",
                 "cpageref", "Cpageref", "labelcref", "labelcpageref",
                 "crefrange", "Crefrange", "cpagerefrange", "Cpagerefrange" -> {
                cursor.whitespace();
                cursor.take('*');
                int count = name.endsWith("range") ? 2 : 1;
                boolean list = switch (name) {
                    case "cref", "Cref", "cpageref", "Cpageref", "labelcref", "labelcpageref" -> true;
                    default -> false;
                };
                for (int i = 0; i < count; i++) {
                    String keys = literal(cursor, at);
                    if (keys == null || documentEnd != null) return;
                    String[] entries = list ? keys.split(",", -1) : new String[]{keys};
                    for (String entry : entries) references.add(new Reference(entry.strip(), at));
                }
            }
            default -> { }
        }
    }

    private String literal(TexCursor cursor, At at) {
        String value = cursor.literal();
        if (value != null && !value.isBlank() && !computed(value)) return value;
        issue(at, Kind.UNSUPPORTED, reportText("缺少明确的参数，或参数依赖宏展开。"));
        return null;
    }

    private static boolean computed(String value) {
        return value.indexOf('#') >= 0 || value.contains("^^");
    }

    private void checkLiteralContext(At at) {
        if (!groups.isEmpty()) issue(at, Kind.UNSUPPORTED, reportText("原文内容位于花括号组内，需确认是否作为宏参数读取。"));
    }

    private static String origin(At at) {
        return reportText("起点位于 ") + at.file() + reportText(" 第 ") + at.line() + reportText(" 行。");
    }

    private Formula currentFormula() {
        // Braced arguments such as \text{...} may legitimately start their own inline math.
        Formula current = formulas.peek();
        return current != null && current.groupDepth == groups.size() ? current : null;
    }

    private void openMath(At at, String token) {
        Formula current = currentFormula();
        if (current != null) issue(at, Kind.STRUCTURE, reportText("前一公式尚未结束，") + origin(current.at));
        formulas.push(new Formula(token, at, groups.size(), environments.size()));
    }

    private void closeMath(At at, String opening) {
        Formula current = currentFormula();
        if (current == null) {
            issue(at, Kind.STRUCTURE, reportText("数学模式缺少配对的起始符。"));
            return;
        }
        if (!current.token.equals(opening) || current.environmentDepth != environments.size()) {
            issue(at, Kind.STRUCTURE, reportText("数学模式的起止符不匹配，") + origin(current.at));
        }
        if (!current.environment()) {
            formulas.pop();
            finishDelimitersOutsideScope();
        }
    }

    // \left( ... \right] and invisible delimiters are valid. Only the command pairs must balance.
    private void delimiter(At at, String name) {
        if (formulas.isEmpty()) return;
        if (name.equals("left")) {
            delimiters.push(new Delimiter(at, formulas.size(), groups.size(), environments.size()));
            return;
        }
        Delimiter left = delimiters.peek();
        if (left == null || left.formulaDepth != formulas.size() || left.groupDepth != groups.size()
                || left.environmentDepth != environments.size()) {
            issue(at, Kind.STRUCTURE, reportText("公式中的 \\") + name + reportText(" 在同一分组内缺少配对的 \\left。"));
        } else if (name.equals("right")) delimiters.pop();
    }

    private void finishDelimitersOutsideScope() {
        while (!delimiters.isEmpty()) {
            Delimiter left = delimiters.peek();
            if (left.formulaDepth <= formulas.size() && left.groupDepth <= groups.size()
                    && left.environmentDepth <= environments.size()) break;
            issue(delimiters.pop().at, Kind.STRUCTURE, reportText("公式中的 \\left 在同一分组内缺少配对的 \\right。"));
        }
    }

    private void finishFormulasOutsideScope() {
        while (!formulas.isEmpty()) {
            Formula formula = formulas.peek();
            if (formula.groupDepth <= groups.size() && formula.environmentDepth <= environments.size()) break;
            formulas.pop();
            if (formula.environment() && formula.groupDepth == groups.size()) continue;
            issue(formula.at, Kind.STRUCTURE, reportText("分组或环境结束时公式尚未闭合。"));
        }
        finishDelimitersOutsideScope();
    }

    private void environment(TexCursor cursor, At at, boolean opening) {
        String value = literal(cursor, at);
        if (value == null) return;
        boolean document = value.equals("document");
        if (opening) {
            if (document) {
                if (hasDocument || !environments.isEmpty()) issue(at, Kind.STRUCTURE, reportText("正文起点重复或位于其他环境内。"));
                hasDocument = true;
            }
            boolean external = EXTERNAL_BLOCKS.contains(value);
            boolean listing = LISTINGS.contains(value);
            if (external || listing || value.equals("verbatim") || value.equals("verbatim*") || value.equals("comment")) {
                if (external) issue(at, Kind.EXTERNAL_ACTION, reportText("此环境可能写文件或运行外部代码。"));
                checkLiteralContext(at);
                if (listing && !cursor.passiveListing()) {
                    issue(at, Kind.UNSUPPORTED, reportText("代码环境的选项可能启用 TeX 指令，请另行核对。"));
                }
                if (!cursor.skipBlock(value)) issue(at, Kind.STRUCTURE, reportText("原文环境没有结束。"));
                return;
            }
            environments.push(new Open(value, at));
            if (MATH_ENVIRONMENTS.contains(value)) openMath(at, value);
            else if (INNER_MATH.contains(value) && formulas.isEmpty() && groups.isEmpty()) {
                // A surrounding macro such as \ensuremath can supply math mode to its argument.
                issue(at, Kind.STRUCTURE, reportText("此环境需要放在公式内，请核对外层数学模式。"));
            }
        } else {
            if (environments.isEmpty()) {
                issue(at, Kind.STRUCTURE, reportText("环境缺少配对的起点。"));
            } else if (!environments.peek().token.equals(value)) {
                issue(at, Kind.STRUCTURE, reportText("环境结束标记与当前环境不匹配，") + origin(environments.peek().at));
            } else {
                environments.pop();
                if (document && documentEnd == null) documentEnd = at;
                finishFormulasOutsideScope();
            }
        }
    }

    /** Check literal dependency paths without trying to resolve installed packages or read databases. */
    private void dependency(TexCursor cursor, At at, boolean commaSeparated, boolean bibliography) {
        if (!cursor.options()) {
            issue(at, Kind.UNSUPPORTED, reportText("无法静态读取依赖选项。"));
            return;
        }
        String value = cursor.literal();
        if (value == null || value.isBlank()) {
            issue(at, Kind.UNSUPPORTED, reportText("无法静态确定依赖名称。"));
            return;
        }
        for (String name : commaSeparated ? value.split(",", -1) : new String[]{value}) {
            if (name.isBlank()) {
                issue(at, Kind.UNSUPPORTED, reportText("依赖清单中有空项，请核对名称和分隔符。"));
                continue;
            }
            String path = checkedPath(name.strip(), at);
            if (bibliography && checkBibliographies && path != null) {
                String target = folder + path;
                if (commaSeparated && !path.regionMatches(true, path.length() - 4, ".bib", 0, 4)) target += ".bib";
                if (!assets.contains(target)) {
                    issue(at, Kind.MISSING_FILE, reportText("本次附件清单中缺少声明的书目文件，未读取外部书目。"));
                }
            }
        }
    }

    // A literal preamble filter applies only to include, never to input. Do not rely on stale .aux files.
    private void includeOnly(TexCursor cursor, At at) {
        String value = cursor.literal();
        if (value == null || hasDocument || !groups.isEmpty()) {
            includedChapters = null;
            issue(at, Kind.UNSUPPORTED, reportText("无法确定选编章节，后续将检查所有可定位的分章。"));
            return;
        }
        var selected = new HashSet<String>();
        if (!value.isBlank()) {
            for (String entry : value.split(",", -1)) {
                String path = checkedPath(entry.strip(), at);
                if (path == null) {
                    includedChapters = null;
                    return;
                }
                selected.add(texName(path));
            }
        }
        includedChapters = selected;
    }

    private static boolean texSource(String path) {
        return path.regionMatches(true, path.length() - 4, ".tex", 0, 4);
    }

    private static String texName(String path) {
        return texSource(path) ? path : path + ".tex";
    }

    private void include(TexCursor cursor, At at, String command) {
        boolean graphic = command.equals("includegraphics");
        if (graphic) {
            cursor.take('*');
            if (!cursor.options()) {
                issue(at, Kind.UNSUPPORTED, reportText("无法静态读取插图选项。"));
                return;
            }
        }
        if (cursor.pipe()) {
            issue(at, Kind.EXTERNAL_ACTION, reportText("发现外部命令管道。"));
            return;
        }
        String path = command.equals("input") ? cursor.input() : cursor.literal();
        if (path == null || path.isBlank()) {
            issue(at, Kind.UNSUPPORTED, reportText("无法确定文件名，未读取其他文件。"));
            return;
        }
        path = checkedPath(path, at);
        if (path == null) return;
        String target = folder + path;
        boolean extension = path.lastIndexOf('.') > path.lastIndexOf('/');
        if (graphic) {
            if (!assets.contains(target) && (extension || GRAPHICS.stream().noneMatch(ext -> assets.contains(target + ext)))) {
                issue(at, Kind.MISSING_FILE, reportText("未在本次稿件的附件清单中找到插图。"));
            }
        } else if (command.equals("include") && includedChapters != null && !includedChapters.contains(texName(path))) {
            if (!omissionReported) {
                issue(at, Kind.UNSUPPORTED, reportText("本次仅检查选编章节，已跳过未选的分章，未读取旧辅助文件。"));
                omissionReported = true;
            }
        } else if (extension && !texSource(target) && !sources.containsKey(texName(target))) {
            issue(at, Kind.UNSUPPORTED, reportText("仅展开明确指定的 TeX 源文件。"));
        } else scan(texName(target), at);
    }

    private String checkedPath(String path, At at) {
        if (path.length() > 512) {
            issue(at, Kind.INVALID_PATH, reportText("文件名过长，无法在快照中定位。"));
            return null;
        }
        int start = 0;
        while (path.startsWith("./", start)) start += 2;
        path = path.substring(start);
        // Keep literal traversal diagnostics even if part of the name is a macro parameter.
        if (!validPath(path.replace('#', '_'))) {
            issue(at, Kind.INVALID_PATH, reportText("请使用主稿目录内的相对路径，不能包含上级目录或特殊路径。"));
            return null;
        }
        if (computed(path)) {
            issue(at, Kind.UNSUPPORTED, reportText("文件名含宏参数或字符重编码，未读取其他文件。"));
            return null;
        }
        return path;
    }

    private void finish(At start) {
        if (!hasClass) issue(start, Kind.STRUCTURE, reportText("未找到文档类声明。"));
        if (!hasDocument) issue(start, Kind.STRUCTURE, reportText("未找到正文起点。"));
        for (Formula formula : formulas) {
            if (!formula.environment()) issue(formula.at, Kind.STRUCTURE, reportText("公式没有结束。"));
        }
        for (Open group : groups) issue(group.at, Kind.STRUCTURE, reportText("缺少配对的右花括号。"));
        for (Open env : environments) {
            issue(env.at, Kind.STRUCTURE, env.token.equals("document") ? reportText("未找到正文终点。") : reportText("环境没有结束。"));
        }
        for (Reference reference : references) {
            if (!labels.containsKey(reference.key)) {
                issue(reference.at, Kind.UNKNOWN_LABEL, reportText("此处引用的标签未在正文结束前的已检查源码中定义。"));
            }
        }
    }
}
