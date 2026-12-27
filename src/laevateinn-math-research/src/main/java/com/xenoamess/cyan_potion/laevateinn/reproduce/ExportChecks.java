package com.xenoamess.cyan_potion.laevateinn.reproduce;

import com.xenoamess.cyan_potion.laevateinn.notebook.ArticleSource;
import com.xenoamess.cyan_potion.laevateinn.paperio.PdfDisclosure;
import com.xenoamess.cyan_potion.laevateinn.reproduce.ReproductionBundle.Material;
import com.xenoamess.cyan_potion.laevateinn.texcheck.TexPreflight;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdfparser.PDFParser;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Local preflight of the exact selection. Findings never quote document text. */
final class ExportChecks {
    private static final Pattern DEVICE = Pattern.compile(
            "(?i)con|prn|aux|nul|clock\\$|conin\\$|conout\\$|(?:com|lpt)[0-9¹²³]");
    private static final String SENSITIVE = "检测到疑似凭据，请移除后重新存档。";
    private static final Pattern CREDENTIAL = Pattern.compile(
            "-----BEGIN (?:(?:RSA|EC|DSA|OPENSSH|ENCRYPTED) )?PRIVATE KEY-----|\\bsk-(?:proj-|svcacct-)?[a-z0-9_-]{32,}"
                    + "|\\bAuthorization\\h*:\\h*Bearer\\h+[a-z0-9._~-]{12,}"
                    + "|\\b(?:(?:openai|zenodo)[_-]?)?(?:api[_-]?key|(?:access|refresh)[_-]?token)"
                    + "[\"']?\\h*[:=]\\h*[\"']?[a-z0-9._~-]{16,}", Pattern.CASE_INSENSITIVE);
    private static final Pattern LOCATION = Pattern.compile(
            "(?i)(?<![a-z])(?:[a-z]:[/\\\\]|file:/|/(?:users|home|root|tmp|mnt|var|private)/"
                    + "|~[/\\\\]|\\\\\\\\[a-z0-9_.-]{1,128}\\\\|%(?:userprofile|appdata)%[/\\\\])");
    // In TeX only, a complete function declaration can start like a drive path. A macro on
    // its own, an extension or an additional path component must still trigger review.
    private static final String MATH_SPACE = "\\\\(?:mathbb|mathcal|mathbf|mathrm|mathfrak)\\{[a-zA-Z]}(?:\\^[a-zA-Z0-9])?";
    private static final String MAPPING = "\\h*+[a-zA-Z]:" + MATH_SPACE + "\\h*+\\\\(?:to|rightarrow|longrightarrow)\\h*+"
            + "(?:" + MATH_SPACE + "|[a-zA-Z])\\h*+";
    private static final Pattern MAPPING_FORMULA = Pattern.compile("(?<!\\\\)(?:\\$" + MAPPING + "\\$|"
            + "\\\\\\(" + MAPPING + "\\\\\\)|\\\\\\[" + MAPPING + "\\\\])(?!(?:[/\\\\]|\\.\\w))");
    private static final Pattern IDENTITY = Pattern.compile(
            "(?i)\\\\(?:author|thanks|affil(?:iation)?|address|email|institute)\\b\\h*\\{\\s*[^}\\s]"
                    + "|\\b(?:orcid|pdfauthor|mailto)\\b|[a-z0-9._+-]@[a-z0-9.-]{1,128}\\.[a-z]{2,}");

    private ExportChecks() {}

    // Win32 also treats device stems followed by spaces and an extension as reserved.
    static boolean portableName(String name) {
        if (name.length() > 255 || name.getBytes(UTF_8).length > 255 || !name.toLowerCase(Locale.ROOT).endsWith(".zip")
                || name.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                || Character.getType(c) == Character.SURROGATE || "<>:\"/\\|?*\u2028\u2029".indexOf(c) >= 0)) {
            return false;
        }
        String stem = name.substring(0, name.length() - 4);
        return !stem.isBlank() && !DEVICE.matcher(name.substring(0, name.indexOf('.')).stripTrailing()).matches();
    }

    private static String unescape(String text) {
        // Also recognize the plain-text draft editor's escaped punctuation.
        return text.replace("\\textbackslash{}", "\\").replace("\\_", "_")
                .replace("\\textasciitilde{}", "~").replace("\\%", "%");
    }

    // The raw scan also covers uncompressed metadata. Compressed page streams need a text-layer check.
    private static boolean checkCredentials(Map<Material, byte[]> selection, String source, List<String> findings)
            throws IOException {
        for (var item : selection.entrySet()) {
            String text = item.getKey() == Material.SOURCE ? unescape(source)
                    : new String(item.getValue(), ISO_8859_1);
            if (CREDENTIAL.matcher(text).find()) throw new IOException(SENSITIVE);
        }
        if (!selection.containsKey(Material.PDF)) return true;
        var pages = new TextCheck();
        try (var bytes = new RandomAccessReadBuffer(selection.get(Material.PDF));
             var document = new PDFParser(bytes).parse(false)) {
            int count = document.getNumberOfPages();
            if (document.isEncrypted() || count < 1 || count > 300) return false;
            pages.setEndPage(count);
            pages.setShouldSeparateByBeads(false);
            pages.writeText(document, pages.text);
            pages.complete &= pages.visited == count;
        } catch (IOException | RuntimeException incomplete) {
            // Preserve the old snapshot format and disclose unreadable text without repeating parser output.
            pages.complete = false;
        }
        if (Thread.currentThread().isInterrupted()) throw new IOException("复现包检查已中断。");
        if (pages.suspect) throw new IOException(SENSITIVE);
        if (pages.identityPage > 0) findings.add("PDF 第 " + pages.identityPage + " 页含疑似身份或联系信息");
        if (pages.locationPage > 0) findings.add("PDF 第 " + pages.locationPage + " 页含疑似本机路径");
        if (!pages.overflow.isEmpty()) {
            String numbers = pages.overflow.stream().limit(3).map(String::valueOf).collect(Collectors.joining("、"));
            findings.add("PDF 第 " + numbers + (pages.overflow.size() > 3 ? " 等页" : " 页")
                    + "文字可能超出纸面，请核对公式和网址");
        }
        return pages.complete;
    }

    // Bound both PDFBox's per-page layout buffer and the total work. No OCR, attachment or script execution.
    private static final class TextCheck extends PDFTextStripper {
        private final StringWriter text = new StringWriter();
        private final LinkedHashSet<Integer> overflow = new LinkedHashSet<>();
        private int pageSize, total, visited;
        private int identityPage, locationPage;
        private boolean complete = true;
        private boolean suspect;

        @Override protected void processTextPosition(TextPosition position) {
            String glyph = position.getUnicode();
            int length = glyph == null ? 1 : Math.max(1, glyph.length());
            if (length > 50_000 - pageSize || length > 1_100_000 - total || Thread.currentThread().isInterrupted()) {
                throw new IllegalArgumentException();
            }
            pageSize += length;
            total += length;
            if (glyph == null || glyph.isEmpty()) complete = false;
            else if (!glyph.isBlank() && outsidePage(position)) overflow.add(getCurrentPageNo());
            super.processTextPosition(position);
        }

        // PDFBox reports advances relative to the crop box. Allow one point of rounding
        // and only infer clipping for painted, horizontal text on an unrotated page.
        private boolean outsidePage(TextPosition position) {
            if (position.getRotation() != 0 || position.getDir() != 0) return false;
            float left = position.getXDirAdj();
            float right = left + position.getWidthDirAdj();
            float width = position.getPageWidth();
            if (!Float.isFinite(left) || !Float.isFinite(right) || !Float.isFinite(width)
                    || width <= 0 || right <= left || left >= -1 && right <= width + 1) return false;
            var matrix = position.getTextMatrix();
            var mode = getGraphicsState().getTextState().getRenderingMode();
            return matrix.getScaleX() > 0 && matrix.getScaleY() > 0
                    && matrix.getShearX() == 0 && matrix.getShearY() == 0
                    && !position.getFont().isVertical() && (mode.isFill() || mode.isStroke());
        }

        @Override protected void endPage(PDPage page) throws IOException {
            super.endPage(page);
            visited++;
            String content = text.toString();
            text.getBuffer().setLength(0);
            pageSize = 0;
            if (content.isBlank()) complete = false;
            if (identityPage == 0 && IDENTITY.matcher(content).find()) identityPage = getCurrentPageNo();
            if (locationPage == 0 && LOCATION.matcher(content).find()) locationPage = getCurrentPageNo();
            if (CREDENTIAL.matcher(content).find()) {
                suspect = true;
                setEndPage(getCurrentPageNo());
            }
        }
    }

    // Inspect the archived TeX as written, without expanding draft escapes or following file references.
    private static void checkInputs(byte[] bytes, List<String> findings) {
        var lines = new EnumMap<TexPreflight.Kind, LinkedHashSet<Integer>>(TexPreflight.Kind.class);
        for (var issue : TexPreflight.inspect(new String(bytes, UTF_8)).issues()) {
            lines.computeIfAbsent(issue.kind(), ignored -> new LinkedHashSet<>()).add(issue.line());
        }
        lines.forEach((kind, locations) -> {
            String detail = switch (kind) {
                case MISSING_FILE -> "引用了未随包提供的分章或插图";
                case INVALID_PATH -> "含需核对的依赖路径";
                case EXTERNAL_ACTION -> "可能触发外部操作，请勿直接运行";
                case UNSUPPORTED, LIMIT -> "需人工核对，静态预检未能完整判断";
                case INCLUDE_CYCLE -> "存在循环引用";
                default -> null;
            };
            if (detail == null) return;
            String first = locations.stream().limit(3).map(String::valueOf).collect(Collectors.joining("、"));
            findings.add("源码第 " + first + (locations.size() > 3 ? " 等行" : " 行") + detail);
        });
    }

    static String disclosure(Map<Material, byte[]> selection) throws IOException {
        var findings = new ArrayList<String>();
        // URL glyphs and discretionary breaks can split a sensitive string. Retain the raw scan
        // and also inspect the original prose only when the entire article can be regenerated.
        String source = "";
        if (selection.containsKey(Material.SOURCE)) {
            String tex = new String(selection.get(Material.SOURCE), UTF_8);
            source = ArticleSource.read(tex).map(draft -> tex + "\n" + draft.title() + "\n" + draft.body()).orElse(tex);
        }
        boolean complete = checkCredentials(selection, source, findings);
        if (selection.containsKey(Material.SOURCE)) {
            if (LOCATION.matcher(unescape(MAPPING_FORMULA.matcher(source).replaceAll(" "))).find()) {
                findings.add("源码含疑似本机路径");
            }
            if (IDENTITY.matcher(unescape(source)).find()) findings.add("源码含疑似身份或联系信息");
            checkInputs(selection.get(Material.SOURCE), findings);
        }
        if (selection.containsKey(Material.PDF)) {
            try {
                for (var risk : PdfDisclosure.inspect(selection.get(Material.PDF), List.of(), "", "", List.of())) {
                    findings.add("PDF " + risk);
                }
            } catch (IOException incomplete) {
                findings.add("PDF 属性、附件及历史记录未能核对");
            }
        }
        return ReproductionBundle.DISCLOSURE
                + (findings.isEmpty() ? "" : "\n请重点核对以下内容  " + String.join("、", findings))
                + (complete ? "" : "\nPDF 文本层未能完整核对，请逐页检查正文和图像中的凭据。");
    }
}
