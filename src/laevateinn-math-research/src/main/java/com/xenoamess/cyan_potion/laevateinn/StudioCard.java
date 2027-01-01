package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.text.AttributedString;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Paginated reading view. The provenance and research grade remain visible on every page. */
final class StudioCard {
    private static final Color INK = new Color(0x143E37);
    private static final Color GOLD = new Color(0x734711);
    private static final Color RULE = new Color(0xD9C7A3);
    private static final int ROWS = 14;
    private static final int TEXT_WIDTH = 842;

    private StudioCard() { }

    /** Paint a zero-based page and return the total page count. */
    static int paint(StudioCanvas c, Card card, int page, StudioCardSkin skin) {
        return paint(c, card, page, skin, false);
    }

    static int paint(StudioCanvas c, Card card, int page, StudioCardSkin skin, boolean discards) {
        return paint(c, card, page, skin, discards, StudioPool.Recheck.READY);
    }

    static int paint(StudioCanvas c, Card card, int page, StudioCardSkin skin, boolean discards,
                     StudioPool.Recheck recheck) {
        Graphics2D g = c.g;
        g.setColor(RULE);
        g.drawLine(339, 129, 339, 707);
        g.drawLine(372, 650, 1353, 650);
        c.title(c.tr("ui.card.topicSelectionRecord"), 121, 164, 36, INK);
        StudioPool.stack(c, skin, card, 193, 349, 1.0);
        var subject = StudioSubjectArt.subject(card);
        if (subject != null) {
            String name = StudioDrawCast.name(subject);
            int left = 193 - (c.width(name, 18) + 14 + c.width(subject.code(), 16)) / 2;
            c.text(name, left, 516, 18, INK);
            c.text(subject.code(), left + c.width(name, 18) + 14, 516, 16, GOLD);
        }
        boolean pending = card.pendingReview();
        String status = discards ? c.tr("caption.deck.notIncludedInThePool") : card.trashed() ? c.tr("caption.deck.trash") : card.started() ? c.tr("caption.deck.researchHasAlreadyStarted") : c.tr("caption.deck.stillHavenTStartedResearch");
        boolean rescued = !discards && "F".equals(card.grade());
        String origin = !card.manual() ? c.tr("ui.card.extract") : card.batchId().isBlank() ? c.tr("ui.card.manual") : c.tr("ui.card.handWrittenFeedbackComments");
        if (discards && !pending) origin = c.tr("ui.card.invalidCards");
        else if (rescued) origin = c.tr("ui.card.retrieveDiscardedCards");
        c.text(origin + "    ·    " + status, 103, 542, 20, INK);
        c.text(pending ? c.tr("ui.card.reviewStatusPendingReview") : c.tr("ui.card.researchRating") + c.caption(card.grade()), 103, 578, 20,
                pending ? StudioCardArt.PENDING_INK : GOLD);
        Font body = g.getFont();
        boolean canStart = !discards && !pending && !card.trashed() && !card.grade().equals("冻结");
        String hint = discards && !pending ? c.tr("ui.card.afterRetrievalTheFRisk") : guidance(card);
        if (pending && recheck != StudioPool.Recheck.READY) hint = recheck.hint;
        c.lines(c.caption(hint), 103, 618, 218, 17, 1, INK);
        c.button("card_close", discards ? c.tr("ui.card.returnToTheListOf") : c.tr("ui.card.hideDetails"), 102, 655, 182, 48, !canStart && !pending, false);

        var lines = layout(g, body, card, c.language);
        int pages = Math.ceilDiv(lines.size(), ROWS);
        page = Math.clamp(page, 0, pages - 1);
        int first = page * ROWS;
        for (int i = first; i < Math.min(lines.size(), first + ROWS); i++) {
            int y = 160 + 35 * (i - first);
            Line line = lines.get(i);
            if (i == first || line.first()) {
                if (i != first) {
                    g.setColor(RULE);
                    g.drawLine(373, y - 25, 1352, y - 25);
                }
                c.text(c.caption(line.label()) + (line.first() ? "" : c.tr("ui.card.continue")), 374, y, 19, GOLD);
            }
            g.setColor(INK);
            g.setFont(line.font());
            if (line.font().canDisplayUpTo(line.text()) < 0) {
                g.drawString(line.text(), 506, y);
            } else {
                g.drawString(styled(line.font(), line.text()).getIterator(), 506, y);
            }
        }
        if (page > 0) c.button("card_prev", c.tr("ui.accounts.prev"), 374, 665, 143, 43, false, false);
        c.text((page + 1) + "   /   " + pages, 826, 694, 19, INK);
        if (discards && !card.started() && !card.trashed()) {
            if (pending) recheck.button(c, 987, 665, 176, 43);
            else if ("F".equals(card.grade())) c.button("discard_rescue", c.tr("ui.card.bringBackToTheIdea"), 987, 665, 176, 43, false, false);
        } else if (canStart) {
            c.button("start", card.started() ? c.tr("ui.card.backToThePaper") : rescued ? c.tr("ui.card.manualStartOfResearch") : c.tr("ui.card.writePaper"), 987, 665, 176, 43, true, false);
        }
        if (page + 1 < pages) c.button("card_next", c.tr("ui.accounts.next"), 1207, 665, 144, 43, false, false);
        return pages;
    }

    // TopicReview puts status, disagreements and prior changes ahead of the actual decision.
    // Keep older free-form reasons intact, and leave the full record in the paginated reader.
    static String reviewReason(Card card) {
        String record = card.reason();
        if (!record.startsWith("本轮初评 · 待独立复核")) return record;
        String label = card.grade().equals("冻结") ? "冻结理由　" : "初评意见　";
        return record.lines().filter(line -> line.startsWith(label))
                .map(line -> line.substring(label.length()).strip())
                .filter(line -> !line.isEmpty()).findFirst().orElse(record);
    }

    static String guidance(Card card) {
        if (card.trashed()) return "收起详情可找回原卡";
        if (card.pendingReview()) return "尚未评级，请继续核查";
        if ("F".equals(card.grade())) return card.started() ? "原风险仍在，接续原稿" : "F 档有风险，仅手动开题";
        if (card.started()) return "接续原稿，不重复建库";
        return switch (card.grade()) {
            case "A" -> "优先审议，先核对前作";
            case "B" -> "先验证风险最高的一步";
            case "C" -> "先做有限预研";
            case "D" -> "建议暂缓，先看复评条件";
            case "冻结" -> "暂不可开题，请补证复评";
            default -> "先查前作与重合风险";
        };
    }

    static String pendingRequirement(Card card) {
        // Older withheld cards used the generic review placeholder even when the first check was inconclusive.
        return card.condition().isBlank() || card.condition().equals("未注明复评条件")
                ? "请核对本题与前作是否重合。" : card.condition();
    }

    static List<Line> layout(Graphics2D g, Font body, Card card) {
        return layout(g, body, card, new StudioLanguage());
    }

    private static List<Line> layout(Graphics2D g, Font body, Card card, StudioLanguage language) {
        List<Line> lines = new ArrayList<>();
        section(language, lines, g, body.deriveFont(Font.BOLD, 23f), "题名", card.title());
        section(language, lines, g, body, "主领域", card.field().isBlank() ? language.caption("未指定") : card.field());
        // A long question or citation must not bury a deferral or the evidence needed to lift it.
        boolean deferred = card.pendingReview() || card.grade().equals("D") || card.grade().equals("冻结") || card.grade().equals("F");
        if (deferred) {
            section(language, lines, g, body, card.pendingReview() ? "待核原因" : "取舍依据", card.reason());
            if (card.pendingReview()) section(language, lines, g, body, "核查要求", pendingRequirement(card));
            else section(language, lines, g, body, "复评条件", card.condition());
        }
        section(language, lines, g, body, "研究问题", card.question());
        section(language, lines, g, body, "来源", card.manual() && "手录".equals(card.source())
                ? language.texts().get("ui.card.manual") : card.source());
        if (!deferred) section(language, lines, g, body, "取舍依据", card.reason());
        section(language, lines, g, body, "证据", card.evidence());
        if (!deferred) section(language, lines, g, body, "复评条件", card.condition());
        if (!card.batchId().isBlank()) section(language, lines, g, body, "审核批次", card.batchId());
        if (card.started()) section(language, lines, g, body, "关联论文", card.paperId());
        return lines;
    }

    record Line(String label, String text, Font font, boolean first) { }

    // Use the same font runs for measuring and drawing. One unknown emoji must not disable
    // mathematical glyphs elsewhere in a paragraph or replace CJK characters missing from Dialog.
    static AttributedString styled(Font font, String text) {
        var source = new AttributedString(text);
        source.addAttribute(TextAttribute.FONT, font);
        int missing = font.canDisplayUpTo(text);
        if (missing < 0 || font.getName().equals(Font.DIALOG)) return source;
        var fallback = new Font(Font.DIALOG, font.getStyle(), font.getSize());
        int start = -1;
        for (int i = missing; i < text.length();) {
            int cp = text.codePointAt(i);
            if (!font.canDisplay(cp) && fallback.canDisplay(cp)) {
                if (start < 0) start = i;
            } else if (start >= 0) {
                source.addAttribute(TextAttribute.FONT, fallback, start, i);
                start = -1;
            }
            i += Character.charCount(cp);
        }
        if (start >= 0) source.addAttribute(TextAttribute.FONT, fallback, start, text.length());
        return source;
    }

    private static void section(StudioLanguage language, List<Line> lines, Graphics2D g, Font font, String label, String text) {
        boolean first = true;
        String value = text.isBlank() ? language.texts().get("card.empty") : text.replace("\t", "    ");
        for (String paragraph : value.split("\\R", -1)) {
            if (paragraph.isEmpty()) {
                lines.add(new Line(label, "", font, first));
                first = false;
                continue;
            }
            // A CJK physical font may lack mathematical alphabets available through the logical font.
            var face = font;
            if (font.canDisplayUpTo(paragraph) >= 0) {
                var fallback = new Font(Font.DIALOG, font.getStyle(), font.getSize());
                if (paragraph.codePoints().noneMatch(cp -> !fallback.canDisplay(cp) && font.canDisplay(cp))) {
                    face = fallback;
                }
            }
            var source = styled(face, paragraph);
            var characters = BreakIterator.getCharacterInstance(Locale.ROOT);
            characters.setText(paragraph);
            var measurer = new LineBreakMeasurer(source.getIterator(), g.getFontRenderContext());
            while (measurer.getPosition() < paragraph.length()) {
                int start = measurer.getPosition();
                int end = measurer.nextOffset(TEXT_WIDTH);
                // Long URLs and mathematical symbols can force a break inside a grapheme.
                if (!characters.isBoundary(end)) {
                    int boundary = characters.preceding(end);
                    end = boundary > start ? boundary : characters.following(start);
                }
                lines.add(new Line(label, paragraph.substring(start, end), face, first));
                measurer.setPosition(end);
                first = false;
            }
        }
    }
}
