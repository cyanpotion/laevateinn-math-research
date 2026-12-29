package com.xenoamess.cyan_potion.laevateinn.paperio;

import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSInteger;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType3Font;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode;

import java.awt.Color;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class DraftLayout {
    private static final String FONT = "/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf";
    private static final Color INK = new Color(34, 45, 56);
    private static final Color ACCENT = new Color(38, 105, 102);
    private static final float MARGIN = 64;
    private static final float RIGHT = PDRectangle.A4.getWidth() - MARGIN;
    private static final float TOP = PDRectangle.A4.getHeight() - 112;
    private static final Pattern ACCENTED_LETTER = Pattern.compile("\\p{L}\\p{M}+");
    private static final Pattern HEADING = Pattern.compile("(#{1,3})\\h+(.+)|\\\\((?:sub){0,2})section\\*?\\{([^{}]+)}");

    private final PDType0Font font;
    private final MathFont math;
    // Allow for the PDFBox page stream buffer, dictionaries and queued lines until the full save.
    private final long pageBudget = PaperPdf.availableHeap() / (8 * 1024);
    private final List<List<Line>> pages = new ArrayList<>();
    private float y = TOP;

    private DraftLayout(PDType0Font font, MathFont math) {
        this.font = font;
        this.math = math;
        pages.add(new ArrayList<>());
    }

    static void write(PDDocument document, String title, String text) throws IOException {
        // Embed all fonts needed for this draft. Never depend on fonts installed by the reader.
        try (InputStream input = PDDocument.class.getResourceAsStream(FONT)) {
            if (input == null) {
                throw new IOException("Missing PDF draft font.");
            }
            boolean symbols = title.codePoints().anyMatch(MathFont::supports)
                    || text.codePoints().anyMatch(MathFont::supports);
            var font = PDType0Font.load(document, input);
            DraftLayout layout = new DraftLayout(font, symbols ? new MathFont(document, font) : null);
            layout.wrap(title.strip().replaceAll("\\R", " "), 23, 29, null);
            layout.y -= 11;
            var lines = text.stripTrailing().lines().iterator();
            String fence = null;
            while (lines.hasNext()) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                String line = lines.next();
                String stripped = line.strip();
                if (fence != null && stripped.equals(fence)) fence = null;
                else if (fence == null && (stripped.startsWith("```") || stripped.startsWith("~~~"))) {
                    fence = stripped.substring(0, 3);
                }
                Heading heading = fence == null ? heading(line) : null;
                if (heading == null) layout.wrap(line, 12, 18, null);
                else layout.wrap(line, 16 - heading.level(), 23, heading);
            }
            layout.draw(document);
        }
    }

    // Recognize only stand-alone heading lines. The draft still shows all original markup verbatim.
    private static Heading heading(String line) {
        if (line.length() > 256 || line.startsWith("    ") || line.startsWith("\t")) return null;
        Matcher match = HEADING.matcher(line.strip());
        if (!match.matches()) return null;
        String caption = (match.group(1) == null ? match.group(4) : match.group(2)).strip();
        int level = match.group(1) == null ? 1 + match.group(3).length() / 3 : match.group(1).length();
        if (caption.isBlank() || caption.codePoints().anyMatch(cp -> Character.isISOControl(cp)
                || Character.getType(cp) == Character.FORMAT)) return null;
        return new Heading(level, caption);
    }

    private void wrap(String source, float size, float leading, Heading heading) throws IOException {
        if (source.isBlank()) {
            y -= leading;
            return;
        }
        String text = printable(source.stripTrailing());
        // Widths are in thousandths of a font unit. Break an oversized word only if it cannot fit.
        float limit = (RIGHT - MARGIN) * 1000 / size;
        int start = 0;
        while (start < text.length()) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            int end = start;
            int wordBreak = start;
            int base = start;
            float width = 0;
            while (end < text.length()) {
                int cp = text.codePointAt(end);
                int next = end + Character.charCount(cp);
                if (cp == '§') {
                    // Keep each code-point escape and each quoted section sign on a single line.
                    next = text.charAt(next) == '§' ? next + 1 : text.indexOf(']', next) + 1;
                }
                width += MathFont.supports(cp) ? MathFont.width(cp) : font.getStringWidth(text.substring(end, next));
                if (width > limit) {
                    // Move the base with its indices unless the cluster itself is wider than a line.
                    if (isIndex(cp) && base > start) end = base;
                    break;
                }
                if (!isIndex(cp)) base = end;
                end = next;
                if (" +=≤≥≠⇒⇐⇔∧∨".indexOf(cp) >= 0) {
                    wordBreak = end;
                }
            }
            if (end < text.length() && wordBreak > start && wordBreak <= end) {
                end = wordBreak;
            }
            String line = text.substring(start, end).stripTrailing();
            start = end;
            // Wrapped spacing is a separator, not an extra line of indentation.
            while (start < text.length() && text.charAt(start) == ' ') start++;
            if (line.isEmpty()) continue;
            // Reserve room for a following paragraph, including one blank line.
            if (y < 78 + (heading == null ? 0 : leading + 18)) {
                if (pages.size() >= pageBudget) {
                    throw new IOException("可用内存不足以排版整篇草稿，请释放内存后重试。");
                }
                pages.add(new ArrayList<>());
                y = TOP;
            }
            pages.getLast().add(new Line(line, size, y, heading));
            heading = null;
            y -= leading;
        }
    }

    private static boolean isIndex(int cp) {
        // Letter indices also occur in the phonetic extensions (e.g. transpose ᵀ and subscript ᵦ).
        return cp >= 0x2070 && cp <= 0x209f || Character.getType(cp) == Character.MODIFIER_LETTER
                || "¹²³†‡⁎※".indexOf(cp) >= 0;
    }

    private String printable(String source) {
        // Compose accent sequences without normalizing distinct symbols such as ohm and omega.
        source = ACCENTED_LETTER.matcher(source).replaceAll(match ->
                Matcher.quoteReplacement(Normalizer.normalize(match.group(), Normalizer.Form.NFC)));
        StringBuilder text = new StringBuilder(source.length());
        for (int i = 0; i < source.length(); ) {
            int cp = source.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\t') {
                text.append("    ");
            } else if (cp == '§') {
                text.append("§§");
            } else if (MathFont.supports(cp) || (font.getCmapLookup().getGlyphId(cp) != 0
                    && !Character.isISOControl(cp) && Character.getType(cp) != Character.FORMAT)) {
                text.appendCodePoint(cp);
            } else {
                String hex = Integer.toHexString(cp).toUpperCase(Locale.ROOT);
                text.append("§[U+").append("0".repeat(Math.max(0, 4 - hex.length()))).append(hex).append(']');
            }
        }
        return text.toString();
    }

    private void draw(PDDocument document) throws IOException {
        var outline = new PDDocumentOutline();
        PDOutlineNode[] parents = {outline, null, null, null};
        for (int index = 0; index < pages.size(); index++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            // Release each page's layout once drawn. The footer still needs the full count.
            List<Line> lines = pages.set(index, List.of());
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            try (PDPageContentStream out = new PDPageContentStream(document, page)) {
                out.setNonStrokingColor(ACCENT);
                label(out, "RESEARCH NOTES    /    PLAIN-TEXT DRAFT", 9, TOP + 52);
                out.addRect(MARGIN, TOP + 38, RIGHT - MARGIN, 1);
                out.fill();
                out.setNonStrokingColor(INK);
                for (Line line : lines) {
                    if (line.heading() != null) {
                        Heading heading = line.heading();
                        var item = new PDOutlineItem();
                        item.setTitle(heading.caption());
                        var location = new PDPageXYZDestination();
                        location.setPage(page);
                        location.setTop(Math.round(line.y() + line.size() + 12));
                        item.setDestination(location);
                        int parent = heading.level() - 1;
                        while (parents[parent] == null) parent--;
                        parents[parent].addLast(item);
                        parents[heading.level()] = item;
                        for (int i = heading.level() + 1; i < parents.length; i++) parents[i] = null;
                    }
                    label(out, line.text(), line.size(), line.y());
                }
                out.setNonStrokingColor(ACCENT);
                if (lines.stream().anyMatch(line -> line.text().contains("§"))) {
                    label(out, "§[U+…] marks an unavailable or invisible character. §§ means a literal §.", 9, 58);
                }
                label(out, "Page " + (index + 1) + " of " + pages.size(), 9, 44);
            }
        }
        if (outline.hasChildren()) document.getDocumentCatalog().setDocumentOutline(outline);
    }

    private void label(PDPageContentStream out, String text, float size, float baseline) throws IOException {
        out.beginText();
        out.newLineAtOffset(MARGIN, baseline);
        for (int start = 0; start < text.length(); ) {
            boolean symbol = MathFont.supports(text.charAt(start));
            int end = start + 1;
            while (end < text.length() && MathFont.supports(text.charAt(end)) == symbol) {
                end++;
            }
            out.setFont(symbol ? math : font, size);
            out.showText(text.substring(start, end));
            start = end;
        }
        out.endText();
    }

    /** Small vector supplement for signs missing from the bundled font, with explicit search mappings. */
    private static final class MathFont extends PDType3Font {
        private static final String SCRIPTS = "⁰⁺⁻⁼⁽⁾ⁱ₊₋₌₍₎ₕₖₗₘₙₚₛₜⱼⱽ";
        private static final String NUMBER_SETS = "ℕℤℚℝℂ";
        private static final String SIGNS = "∀∃∈∉∅⇒∇⊂⊆∪∩∧∨↦⇐⇔⊕⊗⋅∘∣∤∥∓∎⁎※" + NUMBER_SETS + SCRIPTS;
        private static final int FIRST = 33;
        private static final int WIDTH = 700;
        private static final String ELEMENT = "600 625 m 370 625 l 0 625 0 55 370 55 c 600 55 l 90 340 m 595 340 l";

        private static final String RING = "350 640 m 750 640 750 40 350 40 c -50 40 -50 640 350 640 c h";

        MathFont(PDDocument document, PDType0Font baseFont) throws IOException {
            super(dictionary(document, baseFont));
        }

        static int width(int cp) {
            return switch (cp) {
                case 'ₘ' -> 540;
                case 'ⱽ' -> 450;
                case '⋅', '∣' -> 350;
                case 'ⁱ', 'ₗ', 'ⱼ' -> 220;
                default -> SCRIPTS.indexOf(cp) >= 0 ? 390 : WIDTH;
            };
        }

        static boolean supports(int cp) {
            return SIGNS.indexOf(cp) >= 0;
        }

        @Override
        protected byte[] encode(int cp) {
            int offset = SIGNS.indexOf(cp);
            if (offset < 0) {
                throw new IllegalArgumentException("Unsupported math sign.");
            }
            return new byte[]{(byte) (FIRST + offset)};
        }

        private static COSDictionary dictionary(PDDocument document, PDType0Font baseFont) throws IOException {
            COSDictionary dict = new COSDictionary();
            dict.setItem(COSName.TYPE, COSName.FONT);
            dict.setItem(COSName.SUBTYPE, COSName.TYPE3);
            dict.setItem(COSName.FONT_BBOX, COSArray.ofCOSIntegers(List.of(-40, -320, WIDTH, 900)));
            PDResources resources = new PDResources();
            resources.put(COSName.F, baseFont);
            dict.setItem(COSName.RESOURCES, resources);
            COSArray matrix = new COSArray();
            matrix.setFloatArray(new float[]{.001f, 0, 0, .001f, 0, 0});
            dict.setItem(COSName.FONT_MATRIX, matrix);
            dict.setInt(COSName.FIRST_CHAR, FIRST);
            dict.setInt(COSName.LAST_CHAR, FIRST + SIGNS.length() - 1);
            COSArray widths = new COSArray();
            COSArray differences = new COSArray();
            differences.add(COSInteger.get(FIRST));
            COSDictionary glyphs = new COSDictionary();
            StringBuilder cmap = new StringBuilder("""
                    /CIDInit /ProcSet findresource begin 12 dict begin begincmap
                    /CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def
                    /CMapName /DraftMath def /CMapType 2 def
                    1 begincodespacerange <00> <FF> endcodespacerange
                    """).append(SIGNS.length()).append(" beginbfchar\n");
            for (int i = 0; i < SIGNS.length(); i++) {
                char sign = SIGNS.charAt(i);
                String hex = Integer.toHexString(sign);
                COSName name = COSName.getPDFName("uni" + hex);
                differences.add(name);
                widths.add(COSInteger.get(width(sign)));
                glyphs.setItem(name, stream(document, glyph(sign, baseFont)));
                cmap.append('<').append(Integer.toHexString(FIRST + i)).append("> <").append(hex).append(">\n");
            }
            cmap.append("endbfchar endcmap CMapName currentdict /CMap defineresource pop end end");
            COSDictionary encoding = new COSDictionary();
            encoding.setItem(COSName.DIFFERENCES, differences);
            dict.setItem(COSName.ENCODING, encoding);
            dict.setItem(COSName.WIDTHS, widths);
            dict.setItem(COSName.CHAR_PROCS, glyphs);
            dict.setItem(COSName.TO_UNICODE, stream(document, cmap.toString()));
            return dict;
        }

        private static String glyph(char sign, PDType0Font baseFont) throws IOException {
            if (SCRIPTS.indexOf(sign) < 0) {
                int stroke = NUMBER_SETS.indexOf(sign) >= 0 ? 46 : 70;
                return width(sign) + " 0 0 -100 700 780 d1 " + stroke + " w 1 J 1 j " + path(sign) + " S";
            }
            // Scale only the drawn glyph. The ToUnicode mapping preserves the actual index character.
            String base = Normalizer.normalize(String.valueOf(sign), Normalizer.Form.NFKC);
            baseFont.addToSubset(base.codePointAt(0));
            int rise = sign < 0x2080 || sign == 'ⱽ' ? 390 : -150;
            return width(sign) + " 0 -40 -320 540 900 d1 BT /F 600 Tf 20 " + rise + " Td <"
                    + HexFormat.of().formatHex(baseFont.encode(base)) + "> Tj ET";
        }

        private static PDStream stream(PDDocument document, String content) throws IOException {
            return new PDStream(document, new ByteArrayInputStream(content.getBytes(StandardCharsets.US_ASCII)));
        }

        private static String path(char sign) {
            return switch (sign) {
                case '∀' -> "65 680 m 350 0 l 635 680 l 160 445 m 540 445 l";
                case '∃' -> "110 680 m 590 680 l 590 0 l 110 0 l 130 340 m 590 340 l";
                case '∈' -> ELEMENT;
                case '∉' -> ELEMENT + " 170 -25 m 505 705 l";
                case '∅' -> "350 625 m 725 625 725 55 350 55 c -25 55 -25 625 350 625 c 110 0 m 590 680 l";
                case '⇒' -> "75 435 m 430 435 l 375 570 l 635 340 l 375 110 l 430 245 l 75 245 l";
                case '⇐' -> "625 435 m 270 435 l 325 570 l 65 340 l 325 110 l 270 245 l 625 245 l";
                case '⇔' -> "60 340 m 245 550 l 205 425 l 495 425 l 455 550 l 640 340 l "
                        + "455 130 l 495 255 l 205 255 l 245 130 l h";
                case 'ℕ' -> "82 0 m 82 680 l 207 680 l 618 0 l 493 0 l 82 680 l 618 0 m 618 680 l";
                case 'ℤ' -> "92 550 m 92 680 l 612 680 l 213 0 l 608 0 l 608 130 l "
                        + "213 0 m 88 0 l 487 680 l";
                case 'ℚ' -> "350 680 m 725 680 725 0 350 0 c -25 0 -25 680 350 680 c "
                        + "350 680 m 118 650 118 30 350 0 c 360 175 m 610 -70 l";
                case 'ℝ' -> "50 0 m 280 0 l 108 0 m 108 680 l 216 680 m 216 0 l "
                        + "50 680 m 366 680 l 650 680 650 340 366 340 c 216 340 l 366 340 m 618 0 l";
                case 'ℂ' -> "604 548 m 415 818 72 651 72 340 c 72 26 415 -138 604 132 c "
                        + "390 672 m 115 624 115 56 390 8 c";
                case '⊕' -> RING + " 350 640 m 350 40 l 50 340 m 650 340 l";
                case '⊗' -> RING + " 138 552 m 562 128 l 138 128 m 562 552 l";
                case '⋅' -> "135 w 174 340 m 176 340 l";
                case '∘' -> "350 510 m 577 510 577 170 350 170 c 123 170 123 510 350 510 c h";
                case '∣' -> "175 680 m 175 0 l";
                case '∤' -> "350 680 m 350 0 l 110 80 m 590 600 l";
                case '∥' -> "235 680 m 235 0 l 465 680 m 465 0 l";
                case '∓' -> "65 615 m 635 615 l 65 230 m 635 230 l 350 445 m 350 15 l";
                case '∎' -> "65 35 570 570 re f";
                case '⁎' -> "350 40 m 350 490 l 155 152 m 545 378 l 155 378 m 545 152 l";
                case '※' -> "55 w 65 625 m 635 55 l 65 55 m 635 625 l S 110 w "
                        + "349 595 m 351 595 l 349 85 m 351 85 l 94 340 m 96 340 l 604 340 m 606 340 l";
                case '∇' -> "65 680 m 350 0 l 635 680 l h";
                case '⊂' -> "600 625 m 370 625 l 0 625 0 55 370 55 c 600 55 l";
                case '⊆' -> "600 650 m 350 650 l 0 650 0 190 350 190 c 600 190 l 80 0 m 600 0 l";
                case '∪' -> "90 640 m 90 320 l 90 -45 610 -45 610 320 c 610 640 l";
                case '∩' -> "90 40 m 90 360 l 90 725 610 725 610 360 c 610 40 l";
                case '∧' -> "70 40 m 350 640 l 630 40 l";
                case '∨' -> "70 640 m 350 40 l 630 640 l";
                case '↦' -> "85 500 m 85 180 l 85 340 m 620 340 l 430 510 m 620 340 l 430 170 l";
                default -> throw new IllegalArgumentException("Unknown math sign.");
            };
        }
    }

    private record Heading(int level, String caption) {}

    private record Line(String text, float size, float y, Heading heading) {
    }
}
