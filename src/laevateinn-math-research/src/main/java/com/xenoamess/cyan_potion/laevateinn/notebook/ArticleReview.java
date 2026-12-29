package com.xenoamess.cyan_potion.laevateinn.notebook;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.paperio.PdfDisclosure;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdfparser.PDFParser;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.apache.pdfbox.util.Matrix;
import org.apache.pdfbox.util.Vector;

import java.io.IOException;
import java.io.StringWriter;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Anonymous text views of a single checked local build. Never expose the raw TeX trailer or PDF metadata. */
final class ArticleReview {
    private ArticleReview() {}

    static Map<String, String> documents(Notebook.Draft draft, byte[] pdf, ArticleBuild build) throws IOException {
        if (!PdfDisclosure.inspect(pdf, List.of(), draft.title(), "", List.of()).isEmpty()) throw new IOException();
        var fields = ArticleBuild.fields(build.log());
        int count = Integer.parseInt(fields.get("pages"));
        String article = draft.title() + "\n" + draft.body();
        String pages = new Pages().extract(pdf, count);
        var summary = JsonNodeFactory.instance.objectNode()
                .put("edition", build.edition())
                .put("engine", fields.get("engine"))
                .put("shellEscape", fields.get("shellEscape"))
                .put("passes", Integer.parseInt(fields.get("passes")))
                .put("exitCode", Integer.parseInt(fields.get("exitCode")))
                .put("pages", count)
                .put("sourceSha256", build.sourceSha256())
                .put("pdfSha256", build.pdfSha256())
                .put("articleSha256", ArticleBuild.digest(article.getBytes(UTF_8)))
                .put("pagesTextSha256", ArticleBuild.digest(pages.getBytes(UTF_8)));
        return Map.of("article.txt", article, "pages.txt", pages, "build.json", summary.toString());
    }

    /** PDFBox skips pages without content streams. Keep their physical page numbers in the transcript. */
    private static final class Pages extends PDFTextStripper {
        private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}&&[^\\t\\r\\n]]");
        private final StringWriter text = new StringWriter();
        private final StringBuilder result = new StringBuilder("""
                本版 PDF 文字层按物理页提取，页码从 1 起。公式、字形和阅读顺序可能有误或缺失，不可显示的控制字符以替换字符标记。
                此文字层不能核定图像、版面或公式排版。请对照 article.txt 的原文，注明实际核对范围。
                """);
        private int written;
        private PDRectangle crop;
        private boolean mapped, missing;

        String extract(byte[] pdf, int count) throws IOException {
            setLineSeparator("\n");
            setPageEnd("");
            try (var source = new RandomAccessReadBuffer(pdf); var document = new PDFParser(source).parse(false)) {
                if (document.isEncrypted() || document.getNumberOfPages() != count) throw new IOException();
                writeText(document, text);
            }
            fillSkipped(count);
            return result.toString();
        }

        @Override protected void startPage(PDPage page) throws IOException {
            super.startPage(page);
            crop = page.getCropBox();
            missing = false;
        }

        @Override public void beginMarkedContentSequence(COSName tag, COSDictionary properties) {
            // ActualText can substitute hidden names or paths for an otherwise visible formula.
            super.beginMarkedContentSequence(tag, null);
        }

        @Override protected void showGlyph(Matrix matrix, PDFont font, int code, Vector displacement) throws IOException {
            if (!crop.contains(matrix.getTranslateX(), matrix.getTranslateY())) return;
            var state = getGraphicsState();
            var mode = state.getTextState().getRenderingMode();
            if (!(mode.isFill() && state.getNonStrokeAlphaConstant() > 0)
                    && !(mode.isStroke() && state.getAlphaConstant() > 0)) return;
            // PDFBox can drop an unmapped operator without emitting a replacement character.
            mapped = false;
            super.showGlyph(matrix, font, code, displacement);
            if (!mapped) missing = true;
        }

        @Override protected void processTextPosition(TextPosition position) {
            if (position.getUnicode() == null || position.getUnicode().isEmpty()) return;
            mapped = true;
            super.processTextPosition(position);
        }

        @Override protected void endPage(PDPage page) throws IOException {
            super.endPage(page);
            fillSkipped(getCurrentPageNo() - 1);
            String content = CONTROL.matcher(text.getBuffer()).replaceAll("\ufffd");
            append(content);
            if (missing || content.indexOf('\ufffd') >= 0) {
                result.append("[本页文字层可能缺字，请对照 article.txt 的公式原文。正文 L1 从题名下一行起，空行也计入。]\n");
            }
            text.getBuffer().setLength(0);
        }

        private void fillSkipped(int through) throws IOException {
            if (through < written || Thread.currentThread().isInterrupted()) throw new IOException();
            while (written < through) append("");
        }

        private void append(String content) {
            result.append("\n[PDF page ").append(++written).append("]\n")
                    .append(content.isBlank() ? "[未提取到文字]" : content).append('\n');
        }
    }
}
