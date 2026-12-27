package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook.Draft;

import java.io.IOException;
import java.util.Base64;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Canonical article template. Only explicitly delimited, allow-listed math becomes TeX commands. */
public final class ArticleSource {
    private static final String START = """
            % Mathematical Days article v1
            \\documentclass[11pt]{article}
            \\usepackage{amsmath,amssymb}
            \\title{""";
    private static final String BODY = """
            }
            \\author{}
            \\date{}
            \\begin{document}
            \\maketitle
            """;
    private static final String END = "\n\\end{document}\n";
    private static final int MAX_SOURCE = 4 * 1024 * 1024;
    private static final String[] SECTIONS = {"", "\\section*{", "\\subsection*{", "\\subsubsection*{"};
    private static final Pattern UNSAFE = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}&&[^\\n\\r\\t]]");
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
    private static final int MAX_MATH_DEPTH = 64;

    private ArticleSource() { }

    /** Compact formula syntax for authors, derived from the same limits and names as the renderer. */
    public static String formulaSyntax() {
        return """
                公式花括号须配对，最多嵌套 %s 层。禁用 ^^ 和裸字符「%s」。反斜杠只能接下列命令名或「%s」中的单个字符（含空格）。
                字母命令仅限以下名称，区分大小写，表中省略前导反斜杠。
                %s
                """.formatted(MAX_MATH_DEPTH, MATH_RESERVED, MATH_ESCAPES, MATH_NAMES);
    }

    /**
     * Encode plain notes into a self-contained article. The comment trailer preserves original
     * line endings and formula spelling. It is accepted only if the entire source can be rebuilt.
     * @param title one-line manuscript title
     * @param body paragraphs, optional Markdown headings and delimited mathematical expressions
     * @return the exact UTF-8 TeX source to compile and archive
     * @throws IOException for unsafe, ambiguous or excessively large material
     */
    public static String write(String title, String body) throws IOException {
        if (title == null || body == null || title.isBlank() || body.isBlank() || title.length() > 1024
                || body.length() > 1_000_000 || title.contains("\n") || title.contains("\r")
                || UNSAFE.matcher(title).find() || UNSAFE.matcher(body).find()) {
            throw new IOException("请提供单行标题和非空英文正文，移除不可见字符并检查稿件长度。");
        }
        var out = new StringBuilder(START);
        render(out, title, false);
        out.append(BODY);
        render(out, body.replace("\r\n", "\n").replace('\r', '\n'), true);
        out.append(END);
        String raw = Base64.getEncoder().encodeToString((title + "\n" + body).getBytes(UTF_8));
        for (int i = 0; i < raw.length(); i += 76) {
            out.append("%!").append(raw, i, Math.min(i + 76, raw.length())).append('\n');
        }
        if (out.length() > MAX_SOURCE || out.toString().getBytes(UTF_8).length > MAX_SOURCE) {
            throw new IOException("排版后的源码超过 4 MiB，请缩短稿件。");
        }
        return out.toString();
    }

    /**
     * Accept only the complete canonical article, including its reversible manuscript trailer.
     * @param source candidate TeX text to check without executing it
     * @return the original title and body if a fresh encoding matches every character
     */
    public static Optional<Draft> read(String source) {
        if (!source.startsWith(START) || source.length() > MAX_SOURCE) return Optional.empty();
        int end = source.lastIndexOf(END);
        if (end < 0) return Optional.empty();
        var encoded = new StringBuilder();
        for (var lines = source.substring(end + END.length()).lines().iterator(); lines.hasNext();) {
            String line = lines.next();
            if (!line.startsWith("%!") || line.length() > 78) return Optional.empty();
            encoded.append(line, 2, line.length());
        }
        try {
            String raw = new String(Base64.getDecoder().decode(encoded.toString()), UTF_8);
            int split = raw.indexOf('\n');
            if (split <= 0) return Optional.empty();
            Draft draft = new Draft(raw.substring(0, split), raw.substring(split + 1));
            return source.equals(write(draft.title(), draft.body())) ? Optional.of(draft) : Optional.empty();
        } catch (IllegalArgumentException | IOException invalid) {
            return Optional.empty();
        }
    }

    private static void render(StringBuilder out, String text, boolean sections) throws IOException {
        boolean heading = false;
        for (int i = 0; i < text.length();) {
            if (out.length() > MAX_SOURCE) throw new IOException("排版后的源码过长。");
            char c = text.charAt(i);
            if (sections && c == '#' && (i == 0 || text.charAt(i - 1) == '\n')) {
                int level = text.startsWith("### ", i) ? 3 : text.startsWith("## ", i) ? 2
                        : text.startsWith("# ", i) ? 1 : 0;
                if (level > 0) {
                    heading = true;
                    out.append(SECTIONS[level]);
                    i += level + 1;
                    continue;
                }
            }
            if (c == '\n' && heading) {
                out.append('}');
                heading = false;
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
                    throw new IOException("请检查数学公式起止符。标题和行内公式不能跨行或放置独立公式。");
                }
                out.append(display ? "\\[" : "\\(");
                formula(out, text, start, end);
                out.append(display ? "\\]" : "\\)");
                i = end + closing.length();
                continue;
            }
            if (c == '\\') throw new IOException("请将数学命令放入公式，正文只允许普通文字和分节标题。");
            String symbol = symbol(c);
            if (symbol != null) out.append("\\ensuremath{").append(symbol).append('}');
            else if ("#$%&_{}^~".indexOf(c) >= 0) out.append(DraftSource.escape(String.valueOf(c)));
            else out.append(c);
            i++;
        }
        if (heading) out.append('}');
    }

    private static void formula(StringBuilder out, String text, int start, int end) throws IOException {
        int depth = 0;
        for (int i = start; i < end;) {
            char c = text.charAt(i++);
            if (c == '\\') {
                if (i < end && MATH_ESCAPES.indexOf(text.charAt(i)) >= 0) {
                    out.append(c).append(text.charAt(i++));
                    continue;
                }
                int word = i;
                while (i < end && (text.charAt(i) >= 'a' && text.charAt(i) <= 'z'
                        || text.charAt(i) >= 'A' && text.charAt(i) <= 'Z')) i++;
                if (!MATH.contains(text.substring(word, i))) throw new IOException("公式含未支持的命令，请使用基础数学语法。");
                out.append(text, word - 1, i);
                continue;
            }
            if (c == '{' && ++depth > MAX_MATH_DEPTH || c == '}' && --depth < 0 || MATH_RESERVED.indexOf(c) >= 0
                    || c == '^' && i < end && text.charAt(i) == '^') {
                throw new IOException("请检查公式分组、特殊字符或过深嵌套。");
            }
            String symbol = symbol(c);
            if (symbol != null) out.append('{').append(symbol).append('}');
            else out.append(c);
        }
        if (depth != 0) throw new IOException("公式中的花括号不成对。");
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
