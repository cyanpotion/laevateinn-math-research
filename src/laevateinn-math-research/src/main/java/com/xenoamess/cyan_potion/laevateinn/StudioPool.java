package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.font.TextLayout;
import java.awt.font.TextMeasurer;
import java.text.BreakIterator;
import java.util.Locale;

/** Single-card view of the local thought pool and its recoverable trash. */
final class StudioPool {
    private static final Color INK = new Color(0x143E37);
    private static final Color GOLD = new Color(0x865416);
    private static final Color MUTED = new Color(0x53665B);
    private static final double CARD_SCALE = 0.875;
    private static final String MANUAL_TOPIC = "手动指定选题";

    private StudioPool() { }

    enum Recheck {
        READY(""), DRAWING("抽卡中，回选题簿看进度"), CHECKING("核查中，回选题簿看进度"), UNREAD("请先回选题簿查看结果");

        final String hint;

        Recheck(String hint) { this.hint = hint; }

        static Recheck state(ResearchSession s) {
            if (s.drawing()) return s.drawWait.rechecking() ? CHECKING : DRAWING;
            return s.hasDrawResult() ? UNREAD : READY;
        }

        void button(StudioCanvas c, int x, int y, int w, int h) {
            if (this == READY) c.button("topic_recheck", "继续核查", x, y, w, h, true, true);
            else c.disabledButton("继续核查", x, y, w, h);
        }
    }

    static void paint(StudioCanvas c, ResearchSession s) {
        if (s.deckOpen()) {
            String progress = s.hasDrawResult() ? "查看结果" : s.drawing()
                    ? s.drawWait.rechecking() ? "查看进度" : "查看抽卡" : "";
            StudioDeckView.paint(c, s.deck, s.cardSkin, s.progress.isEmpty() && !s.drawing(), progress);
            return;
        }
        var queue = s.queue.view();
        if (queue != null) {
            StudioQueueView.paint(c, queue);
            return;
        }
        if (s.discards) {
            int pending = s.pendingReviewCount;
            int rejected = s.discardCount - pending;
            String title = s.discardCount == 0 ? "未入池题目" : pending == 0 ? "F 废牌"
                    : rejected == 0 ? "待核题目" : "待核题目与 F 废牌";
            c.title(title, 87, 143, 34, INK);
            c.button("deck_open", "牌库", 568, 110, 103, 40, true, false);
            c.button("discard_view", "回到思维池", 682, 110, 153, 40, false, false);
            String split = pending > 0 && rejected > 0 ? "   ·   待核 " + pending + " 张   ·   F 废牌 " + rejected + " 张" : "";
            c.text("共 " + s.cards.size() + " 张" + split, 89, 183, 18, MUTED);
            c.g.setColor(new Color(0xEDE4CD));
            c.g.fillRoundRect(87, 201, 748, 69, 14, 14);
            c.title("未入池", 108, 244, 22, GOLD);
            String tip = s.discardCount == 0 ? "抽卡时未自动收录的题目会保留在这里。"
                    : pending == 0 ? "捞回后可手动开题，原审核意见和风险提示会保留。"
                    : rejected == 0 ? "核查尚未完成，暂不评级。点卡片查看核查要求。"
                    : "待核题目暂不评级。F 废牌可捞回，原审核意见会保留。";
            c.text(tip, 223, 243, 17, INK);
        } else {
            toolbar(c, s);
        }
        Graphics2D g = c.g;
        g.setColor(new Color(0xCFBC94));
        g.drawLine(88, 621, 834, 621);
        if (s.cards.isEmpty()) {
            stack(c, s.cardSkin, null, 198, 448, CARD_SCALE);
            if (s.discards) {
                c.title("暂无未入池题目", 346, 376, 30, INK);
                c.lines("抽卡后，可在这里继续核查待核题目，或查看并捞回 F 废牌。",
                        347, 427, 454, 20, 3, MUTED);
                c.text("Esc   回到思维池", 89, 670, 17, MUTED);
                return;
            }
            if (s.topicFilter.active() && s.poolTotal > 0) {
                c.title("没有匹配的题卡", 346, 376, 30, INK);
                c.lines("调整条件，或点「清除筛选」查看全部题卡。", 347, 427, 454, 20, 2, MUTED);
            } else if (s.trash) {
                c.title("暂时没有丢弃的卡片", 346, 376, 30, INK);
                c.lines("在思维池点「移入垃圾桶」后，可以在这里找回题卡。已开题的卡片留在思维池。",
                        347, 427, 454, 20, 3, MUTED);
            } else {
                c.title("从你的第一个问题开始", 346, 376, 30, INK);
                c.lines("不用登录也能开题。点「" + MANUAL_TOPIC + "」，首行写题名，换行写下研究问题。",
                        347, 427, 454, 20, 3, MUTED);
                String tip;
                if (s.hasDrawResult()) tip = "点上方「查看结果」，核对本轮审核和收录情况。";
                else if (s.drawing() && s.drawWait.rechecking()) tip = "点上方「查看进度」，可以了解原题复核进展或阅读模型公开输出。";
                else if (s.drawing()) tip = "抽卡正在后台进行。点上方「查看抽卡」，可以回到等待画面或阅读灵感实录。";
                else if (!s.progress.isEmpty()) tip = "当前任务结束后，可以在上方选择目标张数。";
                else tip = "登录后选择张数，确认后一次抽取整批。\n"
                        + "实际张数可能比目标多或少，也可能为零。\n"
                        + "只有合格的选题会自动进入思维池。";
                c.lines(tip, 347, 534, 454, 18, 3, GOLD);
            }
            c.text(s.trash ? "Tab   回到思维池" : "Ctrl + V   " + MANUAL_TOPIC + "        Tab   查看垃圾桶", 89, 670, 17, MUTED);
            return;
        }

        Card card = s.cards.get(s.selected);
        boolean frozen = card.grade().equals("冻结");
        stack(c, s.cardSkin, card, 198, 448, CARD_SCALE);
        String state = s.discards ? "未入池" : status(card);
        g.setColor(card.pendingReview() ? StudioCardArt.PENDING_INK
                : card.started() ? INK : "F".equals(card.grade()) ? GOLD : frozen || s.trash ? MUTED : new Color(0x246B64));
        g.fillRoundRect(321, 291, 104, 35, 10, 10);
        c.text(state, 321 + (104 - 18 * state.length()) / 2, 315, 18, Color.WHITE);
        String origin = card.manual() ? "手录" : "选题审核";
        String grade = card.grade().length() == 1 ? "评级 " + card.grade() : card.grade();
        String label = card.pendingReview() ? "待核  ·  尚未评级" : "F".equals(card.grade()) ? "F 废牌" : origin + "  ·  " + grade;
        excerpt(g, label + (card.field().isBlank() ? "" : "  ·  " + preview(card.field())),
                438, 316, 222, 17, 1, GOLD, false);
        c.area("card_detail", 87, 282, 748, 330, false);
        boolean inspecting = "card_detail".equals(s.hovered);
        g.setColor(inspecting ? new Color(0x327064) : INK);
        g.fillRoundRect(681, 289, 154, 39, 14, 14);
        c.text("查看完整题目  ›", 698, 315, 18, Color.WHITE);
        excerpt(g, compact(card.title(), Integer.MAX_VALUE), 320, 357, 492, 25, 2, INK, true);
        c.text("问题", 321, 433, 18, GOLD);
        excerpt(g, preview(card.question()), 386, 433, 428, 19, 3, INK, false);
        if (card.pendingReview()) {
            c.text("待核原因", 321, 526, 17, GOLD);
            excerpt(g, card.reason().isBlank() ? "核查尚未完成。" : preview(card.reason()), 407, 526, 407, 17, 2, MUTED, false);
            c.text("核查要求", 321, 591, 17, GOLD);
            excerpt(g, preview(StudioCard.pendingRequirement(card)), 407, 591, 407, 17, 1, INK, false);
        } else if (frozen || card.grade().equals("D") || card.grade().equals("F")) {
            c.text("F".equals(card.grade()) ? "落选原因" : "暂缓原因", 321, 526, 17, GOLD);
            String reason = "F".equals(card.grade()) ? card.reason() : StudioCard.reviewReason(card);
            excerpt(g, reason.isBlank() ? "尚未登记" : preview(reason), 407, 526, 407, 17, 2, MUTED, false);
            c.text("复评条件", 321, 591, 17, GOLD);
            excerpt(g, card.condition().isBlank() ? "尚未登记" : preview(card.condition()), 407, 591, 407, 17, 1, INK, false);
        } else {
            c.text("依据", 321, 526, 18, GOLD);
            String details = card.evidence().isBlank() && card.reason().isBlank() ? "尚无审核记录。开题前请先核对前作和重合风险。"
                    : card.reason() + "  " + card.evidence();
            excerpt(g, preview(details), 386, 526, 428, 17, 2, MUTED, false);
            c.text("来源", 321, 591, 18, GOLD);
            excerpt(g, card.source().isBlank() ? origin : preview(card.source()), 386, 591, 428, 16, 1, MUTED, false);
        }

        if (s.selected > 0) c.button("previous", "上一张", 87, 642, 103, 44, false, false);
        String number = (s.selected + 1) + " / " + s.cards.size();
        int size = number.length() > 11 ? 13 : 17;
        c.text(number, 253 - g.getFontMetrics(g.getFont().deriveFont((float) size)).stringWidth(number) / 2, 671, size, INK);
        if (s.selected + 1 < s.cards.size()) c.button("next", "下一张", 315, 642, 103, 44, false, false);
        if (s.discards) {
            if (card.pendingReview()) {
                var recheck = Recheck.state(s);
                recheck.button(c, 682, 642, 153, 44);
                c.text(recheck == Recheck.READY
                        ? "点「继续核查」并授权后，模型才会检索前作。点卡片查看依据，历史揭牌不变。"
                        : recheck.hint + "。仍可翻看题卡和核查依据。", 89, 718, 17, MUTED);
                return;
            }
            c.button("discard_rescue", "捞回思维池", 682, 642, 153, 44, true, false);
            c.text("点卡片查看完整题目和依据。捞回仅移入思维池，不触发模型复核，历史揭牌不变。", 89, 718, 17, MUTED);
            return;
        }
        if (s.trash) {
            c.button("restore", "放回思维池", 682, 642, 153, 44, true, false);
        } else {
            if (!card.started()) c.button("trash", "移入垃圾桶", 526, 642, 144, 44, false, false);
            if (!frozen) c.button("start", card.started() ? "回到论文" : "F".equals(card.grade()) ? "手动开题" : "写论文", 682, 642, 153, 44, true, false);
            else c.text("冻结待复评", 711, 671, 17, GOLD);
        }
        c.lines(hint(card), 89, 718, 736, 17, 1, MUTED);
    }

    private static void toolbar(StudioCanvas c, ResearchSession s) {
        boolean drawing = s.drawing();
        boolean result = s.hasDrawResult();
        c.title("思维池", 87, 143, 34, INK);
        if (!s.trash) {
            c.button("card_skins", "卡牌外观", 208, 110, 110, 40, false, false);
            if (drawing) {
                c.disabledButton("重播揭牌", 326, 110, 110, 40);
                c.disabledButton("领域配比", 444, 110, 110, 40);
            } else {
                if (s.progress.isEmpty()) c.button("reveal_replay", "重播揭牌", 326, 110, 110, 40, false, false);
                c.button("weights", "领域配比", 444, 110, 110, 40, false, true);
            }
            c.button("add", MANUAL_TOPIC, 562, 110, 149, 40, true, true);
        }
        c.button("trash_view", s.trash ? "回到思维池" : "垃圾桶", 719, 110, 116, 40, false, false);

        boolean filtered = s.topicFilter.active();
        String count = (filtered ? "匹配 " + s.cards.size() + " 张，共 " : "共 ") + s.poolTotal + " 张";
        if (filtered && s.poolTotal > 9) count = s.cards.size() + " / " + s.poolTotal + " 张";
        c.button("deck_open", "牌库", 87, 159, 86, 34, true, false);
        if (filtered) count = s.cards.size() + " / " + s.poolTotal + " 张";
        if (s.trash) count = "垃圾桶 · " + count;
        excerpt(c.g, count, 183, 183, s.trash ? 214 : 97, 16, 1, filtered ? GOLD : MUTED, false);
        if (!s.trash) {
            String label = discardLabel(s.discardCount, s.pendingReviewCount);
            c.button("discard_view", c.width(label, 12) > 93 ? "待核 / F 废牌" : label,
                    284, 159, 111, 34, false, false);
            if (!s.cards.isEmpty()) {
                var selected = s.cards.get(s.selected);
                if (StudioQueue.available(selected)) {
                    if (s.queue.contains(selected.id())) c.text("已入队", 418, 183, 17, GOLD);
                    else if (!s.queue.active()) c.button("queue_add", "入队", 405, 159, 76, 34, false, false);
                }
            }
            c.button("queue_open", "研究队列", 491, 159, 116, 34, false, false);
        }
        if (filtered) c.button("clear_topic_filter", "清除筛选", 618, 159, 118, 34, false, false);
        c.button("topic_filter", "筛选", 747, 159, 88, 34, filtered, true);

        Graphics2D g = c.g;
        g.setColor(new Color(0xEDE4CD));
        g.fillRoundRect(87, 201, 748, 69, 14, 14);
        if (s.trash) {
            c.title("暂存的题目", 108, 244, 21, INK);
            c.text("恢复后，原有题目和审核记录会一同回到思维池。", 289, 243, 17, MUTED);
        } else if (drawing || result) {
            boolean recheck = drawing && s.drawWait.rechecking();
            c.title(result ? "审核结果" : recheck ? "联网核查" : "联网抽卡", 108, 244, 22, INK);
            String status = s.drawStatus();
            if (drawing) status = status.replace(" · ", "\n"); // Keep the request ID together.
            boolean twoLines = status.contains("\n") || c.width(status, 17) > 448;
            c.lines(status, 223, twoLines ? 229 : 242, 454, 17, 2, INK);
            c.button("draw_view", result ? "查看结果" : recheck ? "查看进度" : "查看抽卡", 698, 214, 121, 43, true, true);
        } else {
            c.title("选题卡池", 108, 244, 22, INK);
            c.text("综合池与八个主题池", 221, 242, 17, MUTED);
            if (s.progress.isEmpty() && s.canReadDrawTranscript()) {
                c.button("draw_transcript", "回看实录", 506, 214, 124, 43, false, true);
            }
            c.button("deck_draw", "前往抽卡", 645, 214, 174, 43, true, false);
        }
    }

    // Keep counts and their actions together when the notice fits on two complete lines.
    static String notice(String message, FontMetrics metrics, int width) {
        int total = metrics.stringWidth(message);
        if (total <= width || total > width * 2 || message.contains("\n")) return message;
        int cut = 0, best = total;
        for (int i = message.indexOf('。'); i >= 0; i = message.indexOf('。', i + 1)) {
            int left = metrics.stringWidth(message.substring(0, i + 1));
            int right = metrics.stringWidth(message.substring(i + 1));
            if (Math.max(left, right) <= width && Math.abs(left - right) < best) {
                best = Math.abs(left - right);
                cut = i + 1;
            }
        }
        return cut == 0 ? message : message.substring(0, cut) + "\n" + message.substring(cut);
    }

    static String discardLabel(int total, int pending) {
        if (total == 0) return "待核 / F 废牌";
        if (pending == 0) return "F 废牌 " + total;
        if (pending == total) return "待核 " + pending;
        return "待核 " + pending + " · F " + (total - pending);
    }

    static String status(Card card) {
        if (card.trashed()) return "已丢弃";
        if (card.started()) return "已开题";
        if (card.pendingReview()) return "待核";
        return switch (card.grade()) {
            case "冻结" -> "暂缓开题";
            case "D" -> "建议暂缓";
            case "F" -> "已捞回";
            default -> "可复用";
        };
    }

    private static String hint(Card card) {
        if (card.started()) return "已关联原稿。回到论文会打开原有记录，后续抽卡会排除此题。";
        if (card.grade().equals("冻结")) return "本题已冻结。请在「查看完整题目」中核对理由与复评条件。";
        if (card.trashed()) return "垃圾桶中的题卡不参与复用。放回思维池后，原有资料会保留。";
        if (card.grade().length() == 1) return StudioCard.guidance(card) + "。点卡片查看来源和完整审核记录。";
        return "未开题的旧题可在复评后复用。写作前仍须排查前作和本机论文是否重合。";
    }

    // Use the detailed reader's actual font runs. A symbol rendered through Dialog can be
    // much wider than the missing-glyph box measured by the primary CJK font.
    static void excerpt(Graphics2D g, String text, int x, int y, int width, int size, int lines,
                        Color color, boolean keepEnding) {
        if (text.isEmpty()) return;
        var font = g.getFont().deriveFont(Font.PLAIN, (float) size);
        var context = g.getFontRenderContext();
        var measure = new TextMeasurer(StudioCard.styled(font, text).getIterator(), context);
        var clusters = BreakIterator.getCharacterInstance(Locale.ROOT);
        clusters.setText(text);
        var breaks = lines > 1 && !keepEnding ? BreakIterator.getLineInstance(Locale.CHINESE) : null;
        if (breaks != null) breaks.setText(text);
        var area = (Graphics2D) g.create();
        try {
            area.clipRect(x, y - size - 3, width, (size + 8) * lines + 4);
            area.setColor(color);
            int start = 0;
            for (int row = 0; row < lines && start < text.length(); row++) {
                int end = fit(measure, clusters, start, width - 4);
                if (keepEnding && lines == 2 && row == 0 && end < text.length()) {
                    end = titleBreak(text, measure, clusters, end, width - 4);
                } else if (breaks != null && row + 1 < lines) {
                    end = wordEnd(text, breaks, clusters, start, end);
                }
                String visible = text.substring(start, end);
                if (row + 1 == lines && end < text.length()) {
                    float room = width - 4 - new TextLayout(StudioCard.styled(font, "…").getIterator(), context).getAdvance();
                    if (keepEnding) {
                        // Similar titles often differ only in a final case or parameter.
                        int head = lines == 1 ? fit(measure, clusters, start, room * .65f) : start;
                        if (head > start) room -= measure.getAdvanceBetween(start, head);
                        int tail = text.length();
                        while (tail > head) {
                            int prev = clusters.preceding(tail);
                            if (measure.getAdvanceBetween(prev, text.length()) > room) break;
                            tail = prev;
                        }
                        visible = text.substring(start, head).stripTrailing() + "…" + text.substring(tail).stripLeading();
                    } else {
                        int cut = fit(measure, clusters, start, room);
                        if (breaks != null) cut = wordEnd(text, breaks, clusters, start, cut);
                        visible = text.substring(start, cut).stripTrailing() + "…";
                    }
                }
                area.drawString(StudioCard.styled(font, visible).getIterator(), x, y + row * (size + 8));
                start = end;
            }
        } finally {
            area.dispose();
        }
    }

    // A whole word can fit even when its following space does not. For an overlong
    // token keep the measured grapheme boundary so every row still makes progress.
    private static int wordEnd(String text, BreakIterator breaks, BreakIterator clusters, int start, int end) {
        if (end < text.length() && text.charAt(end) == ' ') {
            while (end < text.length() && text.charAt(end) == ' ' && clusters.isBoundary(end + 1)) end++;
            return end;
        }
        if (breaks.isBoundary(end)) return end;
        int previous = breaks.preceding(end);
        return previous > start && clusters.isBoundary(previous) ? previous : end;
    }

    // Prefer two balanced lines to a lone suffix. Keep the existing head/tail rendering for longer titles.
    static int titleBreak(String text, TextMeasurer measure, BreakIterator clusters, int end, float width) {
        if (fit(measure, clusters, end, width) < text.length()) return end;
        var breaks = BreakIterator.getLineInstance(Locale.CHINESE);
        breaks.setText(text);
        float middle = measure.getAdvanceBetween(0, text.length()) / 2;
        int half = fit(measure, clusters, 0, middle);
        for (int cut : new int[]{breaks.following(half), breaks.preceding(half + 1), half}) {
            if (cut > 0 && cut <= end && clusters.isBoundary(cut)
                    && measure.getAdvanceBetween(cut, text.length()) <= width
                    && measure.getAdvanceBetween(0, cut) >= middle * .7f) return cut;
        }
        return end;
    }

    private static int fit(TextMeasurer measure, BreakIterator clusters, int start, float width) {
        int end = measure.getLineBreakIndex(start, width);
        if (!clusters.isBoundary(end)) end = clusters.preceding(end);
        return end > start ? end : clusters.following(start);
    }

    // Keep the original paragraphs in the full card. A long blank paragraph must not bury the question.
    static String preview(String text) {
        return compact(text, 256);
    }

    static String compact(String text, int limit) {
        var result = new StringBuilder();
        boolean space = false;
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                space = !result.isEmpty();
                continue;
            }
            if (result.length() >= limit) return result.append('…').toString();
            if (space) result.append(' ');
            result.appendCodePoint(cp);
            space = false;
        }
        return result.toString();
    }

    static Color metal(String badge) {
        return switch (badge) {
            case "A" -> new Color(0xBD8228);
            case "B" -> new Color(0x748797);
            case "C" -> new Color(0x995B38);
            case "D" -> new Color(0x474B4F);
            case "X" -> new Color(0x3C8D8B);
            default -> INK;
        };
    }

    /** Both the compact pool and the full reader display the selected artwork and its matching backs. */
    static void stack(StudioCanvas c, StudioCardSkin skin, Card card, int cx, int cy, double scale) {
        layer(c, skin, null, cx, cy - 4, scale, -6.0);
        layer(c, skin, null, cx + 2, cy - 2, scale, 3.5);
        layer(c, skin, card, cx, cy, scale, 0);
    }

    private static void layer(StudioCanvas c, StudioCardSkin skin, Card card, int cx, int cy, double scale, double tilt) {
        int width = StudioSkinAtlas.WIDTH, height = StudioSkinAtlas.HEIGHT;
        Graphics2D parent = c.g;
        var layer = (Graphics2D) parent.create();
        try {
            c.g = layer;
            layer.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            layer.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            layer.translate(cx, cy);
            layer.rotate(Math.toRadians(tilt));
            layer.scale(scale, scale);
            layer.translate(-width / 2, -height / 2);
            StudioSkinAtlas.shadow(layer, skin, 0, 0);
            if (card == null) StudioCardArt.back(c, skin, 0, 0);
            else StudioCardArt.face(c, skin, card, 0, 0);
        } finally {
            c.g = parent;
            layer.dispose();
        }
    }
}
