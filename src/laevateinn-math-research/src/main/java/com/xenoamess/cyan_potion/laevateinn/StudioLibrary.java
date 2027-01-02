package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook.Kind;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.awt.geom.CubicCurve2D;
import java.awt.geom.Path2D;
import java.text.AttributedString;
import java.util.ArrayList;
import java.util.List;

/** A local shelf. Rendering uses only the session's catalog, never the files behind it. */
final class StudioLibrary {
    private static final Color INK = new Color(0x143E37);
    private static final Color GOLD = new Color(0xA76E27);
    private static final Color FOIL = new Color(0xECC686);
    private static final Color PAPER = new Color(0xFFF2D4);
    private static final int WIDTH = 174, HEIGHT = 182;
    private static final Font COVER_FONT = new Font(Font.SERIF, Font.BOLD, 17);

    private StudioLibrary() { }

    static void paint(StudioCanvas c, ResearchSession s) {
        if (s.bookshelf.active()) {
            s.bookshelf.paint(c);
            return;
        }
        StudioBookshelfView.invitation(c);
        int count = s.papers.size();
        c.title(c.tr("caption.keymap.bookshelf"), 90, 146, 27, INK);
        c.text(c.format(s.unavailable == 0 ? "library.count" : "library.visible", "count", count), 91, 171, 16, GOLD);
        if (StudioKnowledge.available(s)) c.button("shelf_knowledge", c.tr("ui.knowledgeFilters.knowledgeBase"), 211, 130, 158, 42, false, true);
        else c.disabledButton(c.tr("ui.knowledgeFilters.knowledgeBase"), 211, 130, 158, 42);
        if (s.papers.stream().anyMatch(book -> book.versions().stream().anyMatch(v -> v.pdf().isPresent()))) {
            c.button("last_page", c.tr("ui.room.continueReading"), 383, 130, 158, 42, false, false);
        } else if (count == 0 && s.progress.isEmpty()) {
            // A recipient with no readable papers cannot reach the desk's paper tools.
            c.button("verify_zip", c.tr("ui.library.rebuildZip"), 383, 130, 158, 42, false, true);
        }
        c.button("import", c.tr("ui.library.importPdf"), 555, 130, 132, 42, true, true);
        c.button("import_legacy", c.tr("ui.library.importDrafts"), 701, 130, 132, 42, false, true);

        Graphics2D g = (Graphics2D) c.g.create();
        try {
            cabinet(g, count == 0);
            if (count == 0) {
                invitation(c, g, s.unavailable);
            }
            String detail = "";
            String position = "";
            for (int slot = 0; slot < 6; slot++) {
                int index = s.shelf * 6 + slot;
                if (index >= count) break;
                int x = 134 + 240 * (slot % 3), y = 211 + 218 * (slot / 3);
                String id = "book_" + index;
                boolean hover = id.equals(s.hovered);
                var paper = s.papers.get(index);
                String title = s.displayTitle(paper);
                String code = shortId(s.papers, index);
                cover(c, g, x, hover ? y - 5 : y, s.kinds.get(index), paper, title, code, hover);
                String reading = position(s, paper);
                if (!reading.isEmpty()) {
                    position = c.tr("caption.library.desk") + code + "   " + reading;
                    int top = hover ? y - 5 : y;
                    g.setColor(new Color(0xD79835));
                    g.fillPolygon(new int[]{x + 137, x + 153, x + 153, x + 145, x + 137},
                            new int[]{top, top, top + 27, top + 21, top + 27}, 5);
                }
                if (hover) {
                    g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 16));
                    String hint = reading.isEmpty() ? hint(c.language, s.kinds.get(index), paper) : reading;
                    detail = caption(g.getFontMetrics(), hint.isEmpty() ? code : code + "   " + hint, title);
                }
                c.area(id, x, y - 5, WIDTH, HEIGHT + 5, false);
            }
            g.setColor(INK);
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 16));
            if (detail.isEmpty() && position.isEmpty()) position = offPagePosition(s, g.getFontMetrics());
            g.drawString(detail.isEmpty() ? position : detail, 92, 718);
            if (s.unavailable > 0 && count > 0) {
                c.text(c.tr("ui.library.unavailable") + s.unavailable + c.tr("caption.chat.entries"), 430, 677, 14, GOLD);
            }
            int x = 92;
            for (Kind kind : List.of(Kind.NOTES, Kind.IMPORTED, Kind.COMPLETED)) {
                g.setColor(leather(kind));
                g.fillRoundRect(x, 662, 12, 17, 3, 3);
                g.setColor(FOIL);
                g.drawLine(x + 2, 666, x + 9, 666);
                c.text(c.caption(label(kind)), x + 20, 677, 15, INK);
                x += 113;
            }
        } finally {
            g.dispose();
        }
        if (s.shelf > 0) c.button("previous", c.tr("ui.accounts.prev"), 552, 651, 92, 38, false, false);
        if (count > 6) c.text((s.shelf + 1) + " / " + ((count + 5) / 6), 671, 676, 16, INK);
        if ((s.shelf + 1) * 6 < count) c.button("next", c.tr("ui.accounts.next"), 742, 651, 92, 38, false, false);
    }

    // Resuming an older draft after a restart leaves the shelf on its first page.
    static String offPagePosition(ResearchSession s, FontMetrics metrics) {
        if (s.paper == null) return "";
        for (int i = 0; i < s.papers.size(); i++) {
            if (i / 6 == s.shelf) continue;
            String reading = position(s, s.papers.get(i));
            if (reading.isEmpty()) continue;
            String location = s.language.texts().format("library.shelf", "id", shortId(s.papers, i),
                    "page", i / 6 + 1);
            return caption(metrics, location, reading);
        }
        return "";
    }

    static String hint(Kind kind, Paper book) {
        return hint(new StudioLanguage(), kind, book);
    }

    private static String hint(StudioLanguage language, Kind kind, Paper book) {
        boolean noPdf = !book.versions().isEmpty() && book.versions().getLast().pdf().isEmpty();
        if (kind == Kind.IMPORTED && (noPdf || book.versions().isEmpty())) return language.caption("无 PDF，点开查看旧稿或检查论文库");
        String files = noPdf ? language.caption("无 PDF，点「打开目录」查看源文件") : "";
        if (kind != Kind.COMPLETED) return files;
        if (book.versions().isEmpty()) files = language.caption("仅有材料");
        return (files.isEmpty() ? "" : files + "   ·   ") + language.caption("跳过与核验情况见「研究历程」");
    }

    // Only the paper on the desk has a loaded workflow. Other covers must not imply verification.
    static String position(ResearchSession s, Paper book) {
        if (s.paper == null || !book.id().equals(s.paper.id()) || !book.directory().equals(s.paper.directory())
                || s.edition < 0 || s.edition > book.versions().size()) return "";
        int latest = book.versions().size();
        var texts = s.language.texts();
        String reading;
        if (s.edition == 0) {
            if (latest != 0 || s.kind == null) return "";
            reading = s.language.caption(progress(s.kind, 0));
        } else {
            var version = book.versions().get(s.edition - 1);
            if (version.number() != s.edition) return "";
            reading = texts.format("library.edition", "edition", s.edition);
            if (version.pdf().isEmpty()) {
                reading += s.language.caption(s.legacyText ? "可查看原稿"
                        : s.kind == Kind.IMPORTED ? "PDF 缺失，请检查论文库" : "无 PDF，请打开目录查看");
            } else {
                if (s.page < 0 || s.page >= s.pages) return "";
                reading += texts.format("library.page", "page", s.page + 1, "total", s.pages);
            }
            if (s.edition < latest) reading += texts.format("library.latest", "edition", latest);
        }
        if (s.run != null && s.run.id().equals(book.id())) {
            var steps = s.run.skipped().stream().sorted().map(String::valueOf).toList();
            if (!steps.isEmpty()) reading += texts.format("library.skipped", "steps",
                    String.join(texts.get("library.separator"), steps));
        }
        return reading;
    }

    private static Color leather(Kind kind) {
        return switch (kind) {
            case NOTES -> INK;
            case IMPORTED -> new Color(0x394760);
            case COMPLETED -> new Color(0x792F3B);
        };
    }

    private static String label(Kind kind) {
        return switch (kind) {
            case NOTES -> "研究笔记";
            case IMPORTED -> "导入只读";
            case COMPLETED -> "上架成果";
        };
    }

    private static void cabinet(Graphics2D g, boolean empty) {
        g.setColor(new Color(0x43301F, false));
        g.fillRoundRect(89, 188, 746, 445, 9, 9);
        for (int i = 0; i < 12; i++) {
            int x = 101 + i * 60;
            g.setPaint(new GradientPaint(x, 0, new Color(0x72432F), x + 59, 0, new Color(0x87573C)));
            g.fillRect(x, 195, 59, 417);
            g.setColor(new Color(255, 205, 130, 19));
            for (int j = 3; j < 59; j += 7) {
                int bend = (i * 11 + j * 5) % 16 - 8;
                g.draw(new CubicCurve2D.Double(x + j, 195, x + j - bend, 320, x + j + bend, 488, x + j, 612));
            }
        }
        for (int x : new int[]{90, 822}) {
            g.setPaint(new GradientPaint(x, 0, new Color(0xB47C4C), x + 11, 0, new Color(0x573122)));
            g.fillRect(x, 195, 11, 419);
        }
        for (int y : empty ? new int[]{188, 611} : new int[]{188, 393, 611}) {
            int h = y == 188 ? 9 : 19;
            g.setPaint(new GradientPaint(0, y, new Color(0xD19A60), 0, y + h, new Color(0x543021)));
            g.fillRoundRect(86, y, 750, h, 5, 5);
            g.setColor(new Color(0xE1B27B));
            g.drawLine(90, y + 1, 831, y + 1);
            g.setColor(new Color(0x794629));
            g.drawLine(89, y + h - 4, 833, y + h - 4);
            if (y != 611) {
                g.setPaint(new GradientPaint(0, y + h, new Color(37, 12, 7, 145), 0, y + h + 52, new Color(37, 12, 7, 0)));
                g.fillRect(101, y + h, 721, 52);
            }
            if (h == 19) {
                g.setColor(FOIL);
                for (int x : new int[]{95, 823}) g.fillOval(x, y + 6, 5, 5);
            }
        }
    }

    // Keep the permanent ID prefix recognizable even when collisions occur on another page.
    static String shortId(List<Paper> papers, int index) {
        String id = papers.get(index).id();
        String prefix = id.substring(0, Math.min(6, id.length()));
        int rank = 1;
        boolean collision = false;
        for (int i = 0; i < papers.size(); i++) {
            String other = papers.get(i).id();
            if (i == index || Math.min(6, other.length()) != prefix.length()
                    || !other.regionMatches(true, 0, prefix, 0, prefix.length())) continue;
            collision = true;
            if (other.compareTo(id) < 0 || other.equals(id) && i < index) rank++;
        }
        return "#" + prefix + (collision ? "·" + rank : "");
    }

    static String progress(Kind kind, int editions) {
        return progress(new StudioLanguage(), kind, editions);
    }

    private static String progress(StudioLanguage language, Kind kind, int editions) {
        return switch (kind) {
            case NOTES -> editions == 0 ? language.caption("开题 · 未存稿")
                    : language.texts().format("library.draft", "edition", editions);
            case IMPORTED -> language.caption(editions == 0 ? "导入文件缺失" : "导入 · 只读");
            case COMPLETED -> editions == 0 ? language.caption("已上架 · 仅材料")
                    : language.texts().format("library.completed", "edition", editions);
        };
    }

    private static void cover(StudioCanvas c, Graphics2D g, int x, int y, Kind kind, Paper paper,
                              String title, String code, boolean hover) {
        Color cloth = leather(kind);
        g.setColor(new Color(26, 9, 2, 70));
        for (int i = 2; i <= 8; i += 3) g.fillRoundRect(x + i, y + i / 2, WIDTH, HEIGHT, 7, 7);
        g.setColor(cloth.darker().darker());
        g.fillRoundRect(x, y, WIDTH, HEIGHT, 6, 6);
        g.setColor(new Color(0xDECAA1));
        g.fillRect(x + 12, y + 3, WIDTH - 14, HEIGHT - 7);
        g.setPaint(new GradientPaint(x, y, cloth.brighter(), x + WIDTH, y + HEIGHT, cloth.darker()));
        g.fillRoundRect(x, y, WIDTH - 5, HEIGHT - 3, 6, 6);
        g.setPaint(new GradientPaint(x, 0, cloth.darker(), x + 8, 0, cloth.brighter(), true));
        g.fillRoundRect(x, y, 16, HEIGHT, 5, 5);
        g.setColor(hover ? PAPER : FOIL);
        for (int offset : new int[]{18, 21, 156, 159}) g.drawLine(x + 1, y + offset, x + 14, y + offset);
        g.drawRect(x + 21, y + 7, 141, 164);
        g.drawRect(x + 24, y + 10, 135, 158);
        for (int dx : new int[]{24, 159}) {
            for (int dy : new int[]{10, 168}) diamond(g, x + dx, y + dy, 3);
        }
        c.title(c.caption(label(kind)), x + 61, y + 36, 15, FOIL);
        g.drawLine(x + 50, y + 47, x + 84, y + 47);
        g.drawLine(x + 100, y + 47, x + 134, y + 47);
        diamond(g, x + 92, y + 47, 4);
        g.setFont(COVER_FONT);
        g.setColor(PAPER);
        var lines = titleLines(g, title);
        int baseline = y + 95 - 9 * (lines.size() - 1);
        for (String line : lines) {
            g.drawString(line, x + 92 - g.getFontMetrics().stringWidth(line) / 2, baseline);
            baseline += 18;
        }
        g.setColor(FOIL);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 14));
        String progress = paper.versions().isEmpty() || paper.versions().getLast().pdf().isPresent()
                ? progress(c.language, kind, paper.versions().size())
                : c.format("library.noPdf", "edition", paper.versions().size());
        while (g.getFontMetrics().stringWidth(progress) > 126) {
            g.setFont(g.getFont().deriveFont(g.getFont().getSize2D() - 1));
        }
        g.drawString(progress, x + 92 - g.getFontMetrics().stringWidth(progress) / 2, y + 142);
        g.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        g.drawString(code, x + 92 - g.getFontMetrics().stringWidth(code) / 2, y + 159);
    }

    // Bound layout work for long imported titles, preserving the distinctive ending on hover.
    private static String sample(String title) {
        String value = title.strip();
        if (value.length() > 384) {
            value = value.substring(0, value.offsetByCodePoints(0, 144)) + "…"
                    + value.substring(value.offsetByCodePoints(value.length(), -48));
        }
        return value.replaceAll("(?U)\\s+", " ");
    }

    static String caption(FontMetrics metrics, String code, String title) {
        String value = code + "   " + sample(title);
        if (metrics.stringWidth(value) <= 740) return value;
        int end = value.offsetByCodePoints(value.length(), -Math.min(12, value.codePointCount(0, value.length())));
        String tail = "…" + value.substring(end);
        while (end > 0 && metrics.stringWidth(value.substring(0, end) + tail) > 740) {
            end = value.offsetByCodePoints(end, -1);
        }
        return value.substring(0, end) + tail;
    }

    static List<String> titleLines(Graphics2D g, String title) {
        String value = sample(title);
        if (value.isEmpty()) return List.of();
        var metrics = g.getFontMetrics(COVER_FONT);
        var text = new AttributedString(value);
        text.addAttribute(TextAttribute.FONT, COVER_FONT);
        var breaker = new LineBreakMeasurer(text.getIterator(), g.getFontRenderContext());
        var lines = new ArrayList<String>();
        while (breaker.getPosition() < value.length() && lines.size() < 4) {
            int start = breaker.getPosition();
            int next = breaker.nextOffset(122);
            if (next < value.length() && Character.isLowSurrogate(value.charAt(next))) next--;
            if (next <= start) next = value.offsetByCodePoints(start, 1);
            String line = value.substring(start, next).strip();
            if ((lines.size() == 3 && next < value.length()) || metrics.stringWidth(line) > 122) {
                while (!line.isEmpty() && metrics.stringWidth(line + "…") > 122) {
                    line = line.substring(0, line.offsetByCodePoints(line.length(), -1));
                }
                line += "…";
            }
            lines.add(line);
            breaker.setPosition(next);
        }
        return lines;
    }

    private static void diamond(Graphics2D g, int x, int y, int r) {
        g.fillPolygon(new int[]{x, x + r, x, x - r}, new int[]{y - r, y, y + r, y}, 4);
    }

    private static void invitation(StudioCanvas c, Graphics2D g, int unavailable) {
        g.setColor(new Color(30, 10, 5, 90));
        g.fillRoundRect(209, 272, 522, 293, 7, 7);
        g.setPaint(new GradientPaint(201, 261, new Color(0xFFF9E4), 721, 554, new Color(0xEBD8AC)));
        g.fillRoundRect(201, 261, 520, 293, 7, 7);
        g.setColor(GOLD);
        g.drawRect(211, 271, 500, 273);
        g.drawRect(215, 275, 492, 265);
        for (int x : new int[]{215, 707}) {
            for (int y : new int[]{275, 540}) diamond(g, x, y, 5);
        }
        g.setColor(new Color(0x792F3B));
        g.fillPolygon(new int[]{646, 670, 670, 658, 646}, new int[]{260, 260, 324, 314, 324}, 5);
        // The two halves share the central fold of a small open volume.
        for (int side : new int[]{-1, 1}) {
            Path2D page = new Path2D.Double();
            page.moveTo(461, 322);
            page.quadTo(461 + 24 * side, 307, 461 + 52 * side, 316);
            page.lineTo(461 + 52 * side, 369);
            page.quadTo(461 + 24 * side, 360, 461, 375);
            page.closePath();
            g.setColor(INK);
            g.draw(page);
            g.setColor(GOLD);
            for (int y = 331; y < 363; y += 9) {
                g.drawLine(461 + 9 * side, y, 461 + 41 * side, y - 5);
            }
        }
        if (unavailable > 0) {
            c.title(c.tr("ui.library.papersUnavailable"), 357, 423, 26, INK);
            c.text(c.tr("ui.library.hideForNow") + unavailable + c.tr("ui.library.thereAreNumberRecordsPlease"), 320, 469, 18, INK);
            c.text(c.tr("ui.library.pleaseCheckTheCurrentPaper"), 307, 501, 17, GOLD);
        } else {
            c.title(c.tr("ui.library.noPapersYet"), 357, 423, 26, INK);
            String start = c.tr("ui.library.startInTheIdeaPool");
            String legacy = c.tr("ui.library.importDraftsToKeepRead");
            c.text(start, 461 - c.width(start, 18) / 2, 469, 18, INK);
            c.text(legacy, 461 - c.width(legacy, 17) / 2, 501, 17, GOLD);
        }
    }
}
