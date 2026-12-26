package com.xenoamess.cyan_potion.laevateinn.paperio;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;

import java.awt.Color;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class DraftLayout {
    private static final String FONT = "/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf";
    private static final Color INK = new Color(34, 45, 56);
    private static final Color ACCENT = new Color(38, 105, 102);
    private static final float MARGIN = 64;
    private static final float RIGHT = PDRectangle.A4.getWidth() - MARGIN;
    private static final float TOP = PDRectangle.A4.getHeight() - 112;

    private final PDType0Font font;
    private final List<List<Line>> pages = new ArrayList<>();
    private float y = TOP;

    private DraftLayout(PDType0Font font) {
        this.font = font;
        pages.add(new ArrayList<>());
    }

    static void write(PDDocument document, String title, String text) throws IOException {
        // Use the same embedded font for measuring, printing and copying formulas across platforms.
        try (InputStream input = PDDocument.class.getResourceAsStream(FONT)) {
            if (input == null) {
                throw new IOException("Missing PDF draft font.");
            }
            DraftLayout layout = new DraftLayout(PDType0Font.load(document, input));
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
                width += font.getStringWidth(Character.toString(cp));
                if (width > limit) {
                    break;
                }
                end += Character.charCount(cp);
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
        StringBuilder text = new StringBuilder(source.length());
        for (int i = 0; i < source.length(); ) {
            int cp = source.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\t') {
                text.append("    ");
            } else if (font.getCmapLookup().getGlyphId(cp) != 0 && !Character.isISOControl(cp)) {
                text.appendCodePoint(cp);
            } else {
                text.append(switch (cp) {
                    case '∀' -> "\\forall ";
                    case '∃' -> "\\exists ";
                    case '∈' -> "\\in ";
                    case '∅' -> "\\emptyset ";
                    case '⇒' -> "\\Rightarrow ";
                    case 'ℕ' -> "\\mathbb{N}";
                    case 'ℤ' -> "\\mathbb{Z}";
                    case 'ℚ' -> "\\mathbb{Q}";
                    case 'ℝ' -> "\\mathbb{R}";
                    case 'ℂ' -> "\\mathbb{C}";
                    default -> "[U+" + Integer.toHexString(cp).toUpperCase(Locale.ROOT) + "]";
                });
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
                label(out, "Page " + (index + 1) + " of " + pages.size(), 9, 44);
            }
        }
    }

    private void label(PDPageContentStream out, String text, float size, float baseline) throws IOException {
        out.beginText();
        out.setFont(font, size);
        out.newLineAtOffset(MARGIN, baseline);
        out.showText(text);
        out.endText();
    }

    private record Line(String text, float size, float y) {
    }
}
