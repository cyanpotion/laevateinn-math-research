package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.xenoamess.cyan_potion.laevateinn.ProjectConversation;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook.Draft;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Canonical article template. Only explicitly delimited, allow-listed math becomes TeX commands. */
public final class ArticleSource {
    private static final String LEGACY_START = """
            % Mathematical Days article v1
            \\documentclass[11pt]{article}
            \\usepackage{amsmath,amssymb}
            \\title{""";
    // Only the typewriter font uses the ASCII apostrophe mapping. Keep ordinary prose unchanged.
    private static final String WRAPPED_START = """
            % Mathematical Days article v2
            \\documentclass[11pt]{article}
            \\usepackage{amsmath,amssymb}
            \\pdfglyphtounicode{tfm:cmtt10/quoteright}{0027}
            \\emergencystretch=3em
            \\title{""";
    private enum Layout {
        LEGACY(LEGACY_START), WRAPPED(WRAPPED_START), NUMBERED(WRAPPED_START.replace("article v2", "article v3")),
        LONG_NUMBERS(WRAPPED_START.replace("article v2", "article v4")),
        CREDITED(WRAPPED_START.replace("article v2", "article v5"));

        final String prefix;

        Layout(String prefix) { this.prefix = prefix; }

        static Layout of(String source) {
            for (var layout : values()) if (source.startsWith(layout.prefix)) return layout;
            return null;
        }
    }

    private static final String BODY = """
            }
            \\author{}
            \\date{}
            \\begin{document}
            \\maketitle
            """;
    // The acknowledgment belongs to the typeset edition. Keep it out of the editable
    // manuscript, reference list, model inputs and line numbers used by the proof inventory.
    private static final String CREDIT = "\n\\section*{Acknowledgments}\n"
            + "The author thanks Dr.~Lævateinn for insightful discussions and valuable assistance throughout this research.";
    private static final String MODEL_RECORD = "\n% Codex models: ";
    private static final String MULTIPLE_AUTHORS = CREDIT.replace("The author thanks", "The authors thank");
    private static final String END = "\n\\end{document}\n";
    // Keep the historical trailer spelling, including the first %! and the final newline.
    private static final Base64.Encoder TRAILER = Base64.getMimeEncoder(76, new byte[]{'\n', '%', '!'});
    private static final String MEMORY = "本机可用内存不足，无法完整处理排版源码。请释放内存后重试。";
    private static final String[] SECTIONS = {"", "\\section*{", "\\subsection*{", "\\subsubsection*{"};
    private static final Pattern REFERENCES = Pattern.compile("(?i)# References\\h*+(?=\\n|$)");
    private static final Pattern ENTRY = Pattern.compile("\\h*+\\[([1-9][0-9]*+)]\\h++\\S");
    private static final Pattern UNSAFE = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}&&[^\\n\\r\\t]]");
    private static final Pattern WEB = Pattern.compile("(?i)https?://[a-z0-9](?:[a-z0-9._~:/?#@!&'()*+,;=%-]|\\\\[%&#_])*+");
    // Keep the command groups in a stable order for the authoring instructions.
    private static final String MATH_NAMES = """
            alpha beta gamma delta epsilon varepsilon zeta eta theta vartheta iota kappa varkappa lambda mu
            nu xi pi varpi rho varrho sigma varsigma tau upsilon phi varphi chi psi omega
            Gamma Delta Theta Lambda Xi Pi Sigma Upsilon Phi Psi Omega
            infty partial nabla ell hbar imath jmath forall exists nexists neg lnot land lor wedge vee
            top bot implies impliedby iff therefore because emptyset varnothing in notin ni subset subseteq
            subsetneq supset supseteq supsetneq nsupseteq nsubseteq cup cap setminus smallsetminus
            bigcup bigcap bigsqcup sqcup sqcap times div cdot ast star circ bullet oplus otimes bigoplus
            bigotimes pm mp le leq ge geq ne neq ll gg lesssim gtrsim equiv simeq sim approx asymp cong
            propto perp parallel mid nmid models vdash prec preceq succ succeq to mapsto rightarrow
            leftarrow leftrightarrow Rightarrow Leftarrow Leftrightarrow longrightarrow longleftarrow
            Longrightarrow Longleftarrow Longleftrightarrow uparrow downarrow hookrightarrow
            colon longmapsto longleftrightarrow hookleftarrow gets xrightarrow xleftarrow
            uplus biguplus bigvee bigwedge odot ominus twoheadrightarrow rightsquigarrow triangleq nleq ngeq
            frac dfrac tfrac binom dbinom tbinom sqrt sum prod coprod int iint iiint oint limits nolimits
            min max inf sup lim limsup liminf exp log ln sin cos tan cot sec csc arcsin arccos arctan
            sinh cosh tanh det gcd ker dim deg hom arg Pr Re Im mod bmod pmod pod
            text textrm textnormal textit textbf mathrm mathit mathbf mathsf mathtt mathbb mathcal mathfrak
            mathop mathbin mathrel operatorname underline overline bar hat widehat tilde widetilde vec
            dot ddot prime overbrace underbrace overset underset stackrel
            left right middle big Big bigg Bigg bigl bigr Bigl Bigr biggl biggr Biggl Biggr
            langle rangle lfloor rfloor lceil rceil lvert rvert lVert rVert vert Vert backslash
            dots ldots cdots vdots ddots quad qquad displaystyle textstyle scriptstyle scriptscriptstyle
            """.strip();
    private static final Set<String> MATH = Set.of(MATH_NAMES.split("\\s+"));
    private static final String MATH_ESCAPES = "{}|,;:! %&#_$";
    private static final String MATH_RESERVED = "$%#&@";

    private ArticleSource() { }

    // Allow for a growing UTF-16 builder, the final string, and decoding or normalization buffers.
    private static int sourceCapacity() {
        Runtime vm = Runtime.getRuntime();
        long available = vm.maxMemory() - vm.totalMemory() + vm.freeMemory();
        return (int) Math.min((Integer.MAX_VALUE - 8L) / Character.BYTES, available / 8);
    }

    /** A position in the editable manuscript, counting the title as line one. No source or log text. */
    public static final class LineError extends IOException {
        private static final long serialVersionUID = 1L;
        private final int editorLine;

        private final int column;

        private LineError(int editorLine, int column, String reason) {
            super(reason);
            this.editorLine = editorLine;
            this.column = column;
        }

        /** One-based Unicode code point in the decoded line, or zero for line-only compiler diagnostics. */
        public int column() { return column; }

        public int editorLine() { return editorLine; }
    }

    private static LineError syntax(String text, int position, boolean body, String reason) {
        int line = body ? 2 : 1;
        for (int i = 0; i < position; i++) if (text.charAt(i) == '\n') line++;
        int start = text.lastIndexOf('\n', position - 1) + 1;
        return new LineError(line, text.codePointCount(start, position) + 1, reason);
    }

    /** All anonymous templates preserve exactly one source line per input line, including blank lines. */
    public static Optional<LineError> compilerError(String source, int texLine) {
        var layout = Layout.of(source);
        if (layout == null) return Optional.empty();
        String prefix = layout.prefix;
        int header = source.indexOf(BODY, prefix.length());
        int end = bodyEnd(source);
        // Signed copies have a different header. Never guess a position in them or the encoded trailer.
        if (header < 0 || end <= header + BODY.length()) return Optional.empty();
        int title = (int) prefix.lines().count();
        int firstBody = title + (int) BODY.lines().count();
        int editorLine;
        if (texLine == title || texLine == firstBody - 1) { // \maketitle expands the title here.
            editorLine = 1;
        } else {
            if (texLine < firstBody) return Optional.empty();
            int lastBody = firstBody;
            for (int i = header + BODY.length(); i < end; i++) if (source.charAt(i) == '\n') lastBody++;
            if (texLine > lastBody) return Optional.empty();
            editorLine = texLine - firstBody + 2;
        }
        return Optional.of(new LineError(editorLine, 0, "本机排版未通过，请检查报错行附近的公式和文字。"));
    }

    /** Compact formula syntax for authors, derived from the same names as the renderer. */
    public static String formulaSyntax() {
        return """
                公式花括号须配对。禁用 ^^ 和裸字符「%s」。反斜杠只能接下列命令名或「%s」中的单个字符（含空格）。
                字母命令仅限以下名称，区分大小写，表中省略前导反斜杠。
                %s
                """.formatted(MATH_RESERVED, MATH_ESCAPES, MATH_NAMES);
    }

    /**
     * Encode plain notes into a self-contained article. The comment trailer preserves original
     * line endings and formula spelling. It is accepted only if the entire source can be rebuilt.
     * @param title one-line manuscript title
     * @param body paragraphs, optional Markdown headings and delimited mathematical expressions
     * @return the exact UTF-8 TeX source to compile and archive
     * @throws IOException for unsafe or ambiguous material, or insufficient memory for the full source
     */
    public static String write(String title, String body) throws IOException {
        return write(title, body, List.of());
    }

    /** Freeze the Codex model choices that produced replies for this paper before typesetting. */
    public static String write(String title, String body, List<String> models) throws IOException {
        return write(title, body, Layout.CREDITED, models.stream().distinct().toList());
    }

    private static String disclosure(List<String> models) throws IOException {
        if (models.isEmpty()) return "";
        for (String model : models) {
            if (!ProjectConversation.usableModel(model)) throw new IOException("无法核对本篇使用的模型名称。");
        }
        String names = String.join(", ", models);
        // Only the actual model identifiers enter the edition, never a provider's free-form description.
        return "\n\\section*{AI Use}\nCodex was used in preparing this manuscript. "
                + (models.size() == 1 ? "Model used: " : "Models used: ") + names.replace("_", "\\_") + "."
                + MODEL_RECORD + names;
    }

    // The frozen identifiers must reconstruct both the printed paragraph and the record exactly.
    private static List<String> archivedModels(String source) {
        int end = source.lastIndexOf(END);
        int marker = source.lastIndexOf(MODEL_RECORD, end);
        if (marker < 0) return List.of();
        return List.of(source.substring(marker + MODEL_RECORD.length(), end).split(", ", -1));
    }

    /** Read only the frozen AI Use record of a previously validated edition, never the current settings. */
    public static List<String> disclosedModels(String canonicalArticle) {
        return canonicalArticle.startsWith(Layout.CREDITED.prefix) ? archivedModels(canonicalArticle) : List.of();
    }

    /** Offset just after the author-supplied body of a canonical article, before any generated credit. */
    public static int bodyEnd(String source) {
        int end = source.lastIndexOf(END);
        if (!source.startsWith(Layout.CREDITED.prefix)) return end;
        return source.lastIndexOf(CREDIT, end);
    }

    /** Adjust only the generated credit of a validated article when making a multi-author copy. */
    public static String forMultipleAuthors(String source) {
        if (!source.startsWith(Layout.CREDITED.prefix)) return source;
        int start = bodyEnd(source);
        if (start < 0) throw new IllegalArgumentException("此版致谢不完整");
        return source.substring(0, start) + MULTIPLE_AUTHORS + source.substring(start + CREDIT.length());
    }

    /** Regenerate an archived template from the manuscript, accepting only an exact match. */
    public static String regenerate(String title, String body, String archived) throws IOException {
        var layout = archived == null ? null : Layout.of(archived);
        String source = layout == null ? null : layout == Layout.CREDITED
                ? write(title, body, archivedModels(archived)) : write(title, body, layout, List.of());
        if (source == null || !source.equals(archived)) {
            throw new IOException("仅可编译本程序生成的独立英文稿，请核对排版版本和正文。");
        }
        return source;
    }

    private static String write(String title, String body, Layout layout, List<String> models) throws IOException {
        if (title == null || body == null || title.isBlank() || body.isBlank() || title.contains("\n") || title.contains("\r")
                || UNSAFE.matcher(title).find() || UNSAFE.matcher(body).find()) {
            throw new IOException("请提供单行标题和非空英文正文，移除不可见字符。");
        }
        int capacity = sourceCapacity();
        if ((long) title.length() + 1 + body.length() > capacity) throw new IOException(MEMORY);
        var out = new StringBuilder(LEGACY_START);
        render(out, title, false, Layout.LEGACY, capacity);
        out.append(BODY);
        // Older editions selected the earliest layout capable of reproducing their line breaks.
        // Preserve that check when reading v1–v4, including receipts formed before the credit existed.
        Layout used = render(out, body.replace("\r\n", "\n").replace('\r', '\n'), true, layout, capacity);
        if (layout == Layout.CREDITED) {
            used = Layout.CREDITED;
            out.append(CREDIT).append(disclosure(models));
        }
        out.replace(0, LEGACY_START.length(), used.prefix);
        out.append(END).append("%!");
        // Stream the original line endings into the trailer without allocating a second manuscript.
        var encoded = new OutputStream() {
            @Override public void write(int value) throws IOException {
                if (out.length() >= capacity - 1) throw new IOException(MEMORY);
                out.append((char) value);
            }
        };
        try (var raw = new BufferedWriter(new OutputStreamWriter(TRAILER.wrap(encoded), UTF_8))) {
            raw.write(title);
            raw.write('\n');
            raw.write(body);
        }
        return out.append('\n').toString();
    }

    /**
     * Accept only the complete canonical article, including its reversible manuscript trailer.
     * @param source candidate TeX text to check without executing it
     * @return the original title and body if a fresh encoding matches every character
     */
    public static Optional<Draft> read(String source) {
        if (source == null || Layout.of(source) == null || source.length() > sourceCapacity()) {
            return Optional.empty();
        }
        int end = source.lastIndexOf(END);
        if (end < 0) return Optional.empty();
        var encoded = new StringBuilder();
        for (int i = end + END.length(); i < source.length();) {
            int newline = source.indexOf('\n', i);
            if (newline < 0 || newline - i > 78 || !source.startsWith("%!", i)) return Optional.empty();
            encoded.append(source, i + 2, newline);
            i = newline + 1;
        }
        try {
            String raw = new String(Base64.getDecoder().decode(encoded.toString()), UTF_8);
            int split = raw.indexOf('\n');
            if (split <= 0) return Optional.empty();
            Draft draft = new Draft(raw.substring(0, split), raw.substring(split + 1));
            regenerate(draft.title(), draft.body(), source);
            return Optional.of(draft);
        } catch (IllegalArgumentException | IOException invalid) {
            return Optional.empty();
        }
    }

    private static Layout render(StringBuilder out, String text, boolean sections, Layout layout, int capacity)
            throws IOException {
        boolean heading = false;
        boolean wrap = layout != Layout.LEGACY;
        boolean wrapped = false;
        boolean references = false, entry = false, separated = false;
        boolean longEntry = false, separatedLongEntry = false;
        var web = WEB.matcher(text);
        var bibliography = REFERENCES.matcher(text);
        var numbered = ENTRY.matcher(text);
        for (int i = 0; i < text.length();) {
            if (out.length() >= capacity) throw new IOException(MEMORY);
            char c = text.charAt(i);
            if (sections && c == '#' && (i == 0 || text.charAt(i - 1) == '\n')) {
                int level = text.startsWith("### ", i) ? 3 : text.startsWith("## ", i) ? 2
                        : text.startsWith("# ", i) ? 1 : 0;
                if (level > 0) {
                    heading = true;
                    references = (layout == Layout.NUMBERED || layout == Layout.LONG_NUMBERS || layout == Layout.CREDITED)
                            && bibliography.region(i, text.length()).lookingAt();
                    entry = false;
                    out.append(SECTIONS[level]);
                    i += level + 1;
                    continue;
                }
            }
            if (c == '\n' && heading) {
                out.append('}');
                heading = false;
            }
            if (c == '\n' && references) {
                boolean next = numbered.region(i + 1, text.length()).lookingAt();
                // v3 recognized at most four digits. Replay its exact line breaks when reopening
                // an archive. New articles need v4 only where a longer number changes a break.
                boolean longNext = next && numbered.end(1) - numbered.start(1) > 4;
                if (longNext && layout == Layout.NUMBERED) next = false;
                if (entry && next) {
                    // Keep the next marker at column one for the bibliography scanner.
                    out.append("\\par\\noindent");
                    separated = true;
                    separatedLongEntry |= longEntry || longNext;
                }
                entry = next;
                longEntry = longNext;
            }
            if (c == '\\' && i + 1 < text.length() && "%&$_#{}".indexOf(text.charAt(i + 1)) >= 0) {
                out.append(c).append(text.charAt(i + 1));
                i += 2;
                continue;
            }
            if (c == '$' || text.startsWith("\\(", i) || text.startsWith("\\[", i)) {
                String closing = c == '$' ? text.startsWith("$$", i) ? "$$" : "$"
                        : text.charAt(i + 1) == '[' ? "\\]" : "\\)";
                boolean display = closing.equals("$$") || closing.equals("\\]");
                int start = i + closing.length();
                int end = text.indexOf(closing, start);
                // A literal dollar in a formula (for example \text{\$5}) is not a delimiter.
                // Advance one character so the two dollars following an escaped one can close $$.
                while (c == '$' && end > start && text.charAt(end - 1) == '\\') {
                    end = text.indexOf(closing, end + 1);
                }
                if (end < 0 || text.substring(start, end).isBlank() || display && (!sections || heading)
                        || (heading || !display) && text.indexOf('\n', start, end) >= 0) {
                    throw syntax(text, i, sections, "请检查数学公式起止符。标题和行内公式不能跨行或放置独立公式。");
                }
                out.append(display ? "\\[" : "\\(");
                wrapped |= formula(out, text, start, end, sections, wrap && !display && !heading, capacity);
                out.append(display ? "\\]" : "\\)");
                i = end + closing.length();
                continue;
            }
            if (c == '\\') throw syntax(text, i, sections, "请将数学命令放入公式，正文只允许普通文字和分节标题。");
            if (wrap && !heading && (c == 'h' || c == 'H') && web.region(i, text.length()).lookingAt()) {
                int end = web.end();
                while (".,;:!?".indexOf(text.charAt(end - 1)) >= 0) end--;
                url(out, text, i, end, capacity);
                wrapped = true;
                i = end;
                continue;
            }
            String symbol = symbol(c);
            if (symbol != null) out.append("\\ensuremath{").append(symbol).append('}');
            else if ("#$%&_{}^~".indexOf(c) >= 0) out.append(DraftSource.escape(String.valueOf(c)));
            else out.append(c);
            i++;
        }
        if (heading) out.append('}');
        if (separatedLongEntry) return Layout.LONG_NUMBERS;
        return separated ? Layout.NUMBERED : wrapped ? Layout.WRAPPED : Layout.LEGACY;
    }

    // OT1 typewriter has real ASCII tilde and underscore glyphs. Keep line breaks discretionary
    // so copying a wrapped path never picks up an extra hyphen or a substituted text accent.
    private static void url(StringBuilder out, String text, int start, int end, int capacity) throws IOException {
        out.append("\\texttt{");
        int last = start + (text.charAt(start + 4) == ':' ? 7 : 8);
        for (int i = start; i < end; i++) {
            if (out.length() >= capacity) throw new IOException(MEMORY);
            char c = text.charAt(i);
            if (c == '\\') c = text.charAt(++i); // WEB accepts only the existing escaped punctuation.
            switch (c) {
                case '~' -> out.append("\\char126{}");
                case '_' -> out.append("\\char95{}");
                case '#', '%', '&' -> out.append('\\').append(c);
                default -> out.append(c);
            }
            if (i >= last && i + 1 < end && ("/-_.?&=#".indexOf(c) >= 0 || i - last >= 11)) {
                // Cancel the stretch unless the line actually breaks here. Even a whole line
                // of monospaced glyphs then has room to end before the margin.
                out.append("\\hfil\\penalty0\\hfilneg{}");
                last = i + 1;
            }
        }
        out.append('}');
    }

    private static boolean formula(StringBuilder out, String text, int start, int end, boolean body, boolean wrap,
                                   int capacity) throws IOException {
        int depth = 0;
        boolean wrapped = false;
        for (int i = start; i < end;) {
            if (out.length() >= capacity) throw new IOException(MEMORY);
            char c = text.charAt(i++);
            if (c == '\\') {
                if (i < end && MATH_ESCAPES.indexOf(text.charAt(i)) >= 0) {
                    out.append(c).append(text.charAt(i++));
                    continue;
                }
                int word = i;
                while (i < end && (text.charAt(i) >= 'a' && text.charAt(i) <= 'z'
                        || text.charAt(i) >= 'A' && text.charAt(i) <= 'Z')) i++;
                if (!MATH.contains(text.substring(word, i))) {
                    throw syntax(text, word - 1, body, "公式含未支持的命令，请使用基础数学语法。");
                }
                out.append(text, word - 1, i);
                continue;
            }
            if (c == '{') depth++;
            if (c == '}' && --depth < 0) throw syntax(text, i - 1, body, "公式中的花括号不成对。");
            if (MATH_RESERVED.indexOf(c) >= 0 || c == '^' && i < end && text.charAt(i) == '^') {
                throw syntax(text, i - 1, body, "请检查公式中的特殊字符。");
            }
            String symbol = symbol(c);
            if (symbol != null) out.append('{').append(symbol).append('}');
            else out.append(c);
            if (wrap && depth == 0 && c == ',' && i - 2 >= start && text.charAt(i - 2) == ')') {
                out.append("\\allowbreak ");
                wrapped = true;
            }
        }
        if (depth != 0) throw syntax(text, start, body, "公式中的花括号不成对。");
        return wrapped;
    }

    private static String symbol(char c) {
        return switch (c) {
            case '−' -> "-";
            case 'ℕ' -> "\\mathbb{N}";
            case 'ℤ' -> "\\mathbb{Z}";
            case 'ℚ' -> "\\mathbb{Q}";
            case 'ℝ' -> "\\mathbb{R}";
            case 'ℂ' -> "\\mathbb{C}";
            default -> DraftSource.mathSymbol(c);
        };
    }
}
