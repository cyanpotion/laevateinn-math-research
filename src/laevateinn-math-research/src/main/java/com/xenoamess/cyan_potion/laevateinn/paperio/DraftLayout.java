package com.xenoamess.cyan_potion.laevateinn.paperio;

import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSInteger;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType3Font;

import java.awt.Color;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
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

    private final PDType0Font font;
    private final MathFont math;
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
            DraftLayout layout = new DraftLayout(PDType0Font.load(document, input),
                    symbols ? new MathFont(document) : null);
            layout.wrap(title.strip().replaceAll("\\R", " "), 23, 29);
            layout.y -= 11;
            var lines = text.stripTrailing().lines().iterator();
            while (lines.hasNext()) {
                layout.wrap(lines.next(), 12, 18);
            }
            layout.draw(document);
        }
    }

    private void wrap(String source, float size, float leading) throws IOException {
        if (source.isBlank()) {
            y -= leading;
            return;
        }
        String text = printable(source.stripTrailing());
        // Widths are in thousandths of a font unit. Break an oversized word only if it cannot fit.
        float limit = (RIGHT - MARGIN) * 1000 / size;
        int start = 0;
        while (start < text.length()) {
            int end = start;
            int wordBreak = start;
            float width = 0;
            while (end < text.length()) {
                int cp = text.codePointAt(end);
                int next = end + Character.charCount(cp);
                if (cp == '§') {
                    // Keep each code-point escape and each quoted section sign on a single line.
                    next = text.charAt(next) == '§' ? next + 1 : text.indexOf(']', next) + 1;
                }
                width += MathFont.supports(cp) ? MathFont.WIDTH : font.getStringWidth(text.substring(end, next));
                if (width > limit) {
                    break;
                }
                end = next;
                if (cp == ' ') {
                    wordBreak = end;
                }
            }
            if (end < text.length() && wordBreak > start) {
                end = wordBreak;
            }
            if (y < 78) {
                if (pages.size() == PaperPdf.MAX_PAGES) {
                    throw new IOException("PDF draft exceeds " + PaperPdf.MAX_PAGES + " pages.");
                }
                pages.add(new ArrayList<>());
                y = TOP;
            }
            pages.getLast().add(new Line(text.substring(start, end), size, y));
            y -= leading;
            start = end;
        }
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
                text.append("§[U+").append("0".repeat(Math.max(0, 4 - hex.length()))).append(hex);
                text.append(switch (cp) {
                    case 'ℕ' -> " \\mathbb{N}";
                    case 'ℤ' -> " \\mathbb{Z}";
                    case 'ℚ' -> " \\mathbb{Q}";
                    case 'ℝ' -> " \\mathbb{R}";
                    case 'ℂ' -> " \\mathbb{C}";
                    default -> "";
                }).append(']');
            }
        }
        return text.toString();
    }

    private void draw(PDDocument document) throws IOException {
        for (int index = 0; index < pages.size(); index++) {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            try (PDPageContentStream out = new PDPageContentStream(document, page)) {
                out.setNonStrokingColor(ACCENT);
                label(out, "RESEARCH NOTES    /    PLAIN-TEXT DRAFT", 9, TOP + 52);
                out.addRect(MARGIN, TOP + 38, RIGHT - MARGIN, 1);
                out.fill();
                out.setNonStrokingColor(INK);
                for (Line line : pages.get(index)) {
                    label(out, line.text(), line.size(), line.y());
                }
                out.setNonStrokingColor(ACCENT);
                if (pages.get(index).stream().anyMatch(line -> line.text().contains("§"))) {
                    label(out, "§[U+…] marks an unavailable or invisible character. §§ means a literal §.", 9, 58);
                }
                label(out, "Page " + (index + 1) + " of " + pages.size(), 9, 44);
            }
        }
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
        private static final String SIGNS = "∀∃∈∉∅⇒∇⊂⊆∪∩∧∨↦";
        private static final int FIRST = 33;
        private static final int WIDTH = 700;
        private static final String ELEMENT = "600 625 m 370 625 l 0 625 0 55 370 55 c 600 55 l 90 340 m 595 340 l";

        MathFont(PDDocument document) throws IOException {
            super(dictionary(document));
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

        private static COSDictionary dictionary(PDDocument document) throws IOException {
            COSDictionary dict = new COSDictionary();
            dict.setItem(COSName.TYPE, COSName.FONT);
            dict.setItem(COSName.SUBTYPE, COSName.TYPE3);
            dict.setItem(COSName.FONT_BBOX, COSArray.ofCOSIntegers(List.of(0, -100, WIDTH, 780)));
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
                widths.add(COSInteger.get(WIDTH));
                glyphs.setItem(name, stream(document, WIDTH + " 0 0 -100 700 780 d1 70 w 1 J 1 j " + path(sign) + " S"));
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

    private record Line(String text, float size, float y) {
    }
}
