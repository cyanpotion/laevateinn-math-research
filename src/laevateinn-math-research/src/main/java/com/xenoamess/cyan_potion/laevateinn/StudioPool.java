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
            if (this == READY) c.button("topic_recheck", c.tr("ui.pool.continueToVerify"), x, y, w, h, true, true);
            else c.disabledButton(c.tr("ui.pool.continueToVerify"), x, y, w, h);
        }
    }

    static void paint(StudioCanvas c, ResearchSession s) {
        if (s.deckOpen()) {
            String progress = s.hasDrawResult() ? c.tr("ui.drawBanner.viewResults") : s.drawing()
                    ? s.drawWait.rechecking() ? c.tr("ui.drawBanner.checkTheProgress") : c.tr("ui.pool.viewTheDrawnCards") : "";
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
            String title = s.discardCount == 0 ? c.tr("ui.pool.unsolvedQuestions") : pending == 0 ? c.tr("caption.deck.rejected")
                    : rejected == 0 ? c.tr("ui.pool.pendingReviewItems") : c.tr("ui.pool.pendingReviewItemsAndF");
            c.title(title, 87, 143, 34, INK);
            c.button("deck_open", c.tr("ui.pool.deck"), 568, 110, 103, 40, true, false);
            c.button("discard_view", c.tr("ui.pool.backToTheIdeaPool"), 682, 110, 153, 40, false, false);
            String split = pending > 0 && rejected > 0 ? c.tr("ui.pool.pendingReview") + pending + c.tr("ui.pool.gradeFCount") + rejected + c.tr("ui.pool.cards") : "";
            c.text(c.tr("caption.readTools.total") + s.cards.size() + c.tr("ui.pool.cards") + split, 89, 183, 18, MUTED);
            c.g.setColor(new Color(0xEDE4CD));
            c.g.fillRoundRect(87, 201, 748, 69, 14, 14);
            c.title(c.tr("caption.deck.notIncludedInThePool"), 108, 244, 22, GOLD);
            String tip = s.discardCount == 0 ? c.tr("ui.pool.theQuestionsThatAreNot")
                    : pending == 0 ? c.tr("ui.pool.afterRetrievalTheResearchCan")
                    : rejected == 0 ? c.tr("ui.pool.verificationIsNotYetComplete")
                    : c.tr("ui.pool.thePendingReviewItemsAre");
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
                c.title(c.tr("ui.pool.noQuestionsHaveBeenAdded"), 346, 376, 30, INK);
                c.lines(c.tr("ui.pool.whenThereAreFWasted"),
                        347, 427, 454, 20, 3, MUTED);
                c.text(c.tr("ui.pool.escReturnToIdeaPool"), 89, 670, 17, MUTED);
                return;
            }
            if (s.topicFilter.active() && s.poolTotal > 0) {
                c.title(c.tr("ui.deckView.noMatchingCards"), 346, 376, 30, INK);
                c.lines(c.tr("ui.pool.adjustTheConditionsOrClick"), 347, 427, 454, 20, 2, MUTED);
            } else if (s.trash) {
                c.title(c.tr("ui.pool.noCardsHaveBeenDiscarded"), 346, 376, 30, INK);
                c.lines(c.tr("ui.pool.afterMovingTheIdeaPool"),
                        347, 427, 454, 20, 3, MUTED);
            } else {
                c.title(c.tr("ui.pool.letSStartWithYour"), 346, 376, 30, INK);
                c.lines(c.tr("ui.pool.donTNeedToSign") + c.tr("ui.deckView.addTopic") + c.tr("ui.pool.theFirstLineShouldContain"),
                        347, 427, 454, 20, 3, MUTED);
                String tip;
                if (s.hasDrawResult()) tip = c.tr("ui.pool.clickViewResultsAboveTo");
                else if (s.drawing() && s.drawWait.rechecking()) tip = c.tr("ui.pool.clickOnViewProgressAbove");
                else if (s.drawing()) tip = c.tr("ui.pool.theDrawCardsProcessIs");
                else if (!s.progress.isEmpty()) tip = c.tr("ui.pool.afterTheCurrentTaskIs");
                else tip = c.tr("ui.pool.afterSigningInSelectThe");
                c.lines(tip, 347, 534, 454, 18, 3, GOLD);
            }
            c.text(s.trash ? c.tr("ui.pool.tabReturnToIdeaPool") : "Ctrl + V   " + c.tr("ui.deckView.addTopic") + c.tr("ui.pool.tabViewTrash"), 89, 670, 17, MUTED);
            return;
        }

        Card card = s.cards.get(s.selected);
        boolean frozen = card.grade().equals("冻结");
        stack(c, s.cardSkin, card, 198, 448, CARD_SCALE);
        String state = s.discards ? c.tr("caption.deck.notIncludedInThePool") : c.caption(status(card));
        g.setColor(card.pendingReview() ? StudioCardArt.PENDING_INK
                : card.started() ? INK : "F".equals(card.grade()) ? GOLD : frozen || s.trash ? MUTED : new Color(0x246B64));
        g.fillRoundRect(321, 291, 104, 35, 10, 10);
        c.text(state, 321 + (104 - c.width(state, 18)) / 2, 315, 18, Color.WHITE);
        String origin = card.manual() ? c.tr("ui.card.manual") : c.tr("ui.pool.selectionReview");
        String grade = card.grade().length() == 1 ? c.tr("ui.pool.rating") + card.grade() : c.caption(card.grade());
        String label = card.pendingReview() ? c.tr("ui.pool.pendingReviewNotYetRated") : "F".equals(card.grade()) ? c.tr("caption.deck.rejected") : origin + "  ·  " + grade;
        excerpt(g, label + (card.field().isBlank() ? "" : "  ·  " + preview(card.field())),
                438, 316, 222, 17, 1, GOLD, false);
        c.area("card_detail", 87, 282, 748, 330, false);
        boolean inspecting = "card_detail".equals(s.hovered);
        g.setColor(inspecting ? new Color(0x327064) : INK);
        g.fillRoundRect(681, 289, 154, 39, 14, 14);
        c.text(c.tr("ui.pool.viewTheFullQuestion"), 698, 315, 18, Color.WHITE);
        excerpt(g, compact(card.title(), Integer.MAX_VALUE), 320, 357, 492, 25, 2, INK, true);
        c.text(c.tr("ui.pool.question"), 321, 433, 18, GOLD);
        excerpt(g, preview(card.question()), 386, 433, 428, 19, 3, INK, false);
        if (card.pendingReview()) {
            c.text(c.tr("ui.pool.reasonsForPendingReview"), 321, 526, 17, GOLD);
            excerpt(g, card.reason().isBlank() ? c.tr("ui.pool.theVerificationProcessIsNot") : preview(card.reason()), 407, 526, 407, 17, 2, MUTED, false);
            c.text(c.tr("ui.pool.verificationRequirements"), 321, 591, 17, GOLD);
            excerpt(g, preview(StudioCard.pendingRequirement(card)), 407, 591, 407, 17, 1, INK, false);
        } else if (frozen || card.grade().equals("D") || card.grade().equals("F")) {
            c.text("F".equals(card.grade()) ? c.tr("ui.pool.reasonsForNotBeingSelected") : c.tr("ui.pool.reasonsForPostponement"), 321, 526, 17, GOLD);
            String reason = "F".equals(card.grade()) ? card.reason() : StudioCard.reviewReason(card);
            excerpt(g, reason.isBlank() ? c.tr("ui.pool.notYetRegistered") : preview(reason), 407, 526, 407, 17, 2, MUTED, false);
            c.text(c.tr("caption.deskEntries.reviewCriteria"), 321, 591, 17, GOLD);
            excerpt(g, card.condition().isBlank() ? c.tr("ui.pool.notYetRegistered") : preview(card.condition()), 407, 591, 407, 17, 1, INK, false);
        } else {
            c.text(c.tr("ui.pool.basedOn"), 321, 526, 18, GOLD);
            String details = card.evidence().isBlank() && card.reason().isBlank() ? c.tr("ui.pool.thereAreNoReviewRecords")
                    : card.reason() + "  " + card.evidence();
            excerpt(g, preview(details), 386, 526, 428, 17, 2, MUTED, false);
            c.text(c.tr("caption.deskEntries.source"), 321, 591, 18, GOLD);
            excerpt(g, card.source().isBlank() || card.manual() && "手录".equals(card.source()) ? origin : preview(card.source()), 386, 591, 428, 16, 1, MUTED, false);
        }

        if (s.selected > 0) c.button("previous", c.tr("ui.pool.thePreviousOne"), 87, 642, 103, 44, false, false);
        String number = (s.selected + 1) + " / " + s.cards.size();
        int size = number.length() > 11 ? 13 : 17;
        c.text(number, 253 - g.getFontMetrics(g.getFont().deriveFont((float) size)).stringWidth(number) / 2, 671, size, INK);
        if (s.selected + 1 < s.cards.size()) c.button("next", c.tr("ui.pool.theNextOne"), 315, 642, 103, 44, false, false);
        if (s.discards) {
            if (card.pendingReview()) {
                var recheck = Recheck.state(s);
                recheck.button(c, 682, 642, 153, 44);
                c.text(recheck == Recheck.READY
                        ? c.tr("ui.pool.afterClickingContinueVerificationAnd")
                        : recheck.hint + c.tr("ui.pool.youCanStillReviewThe"), 89, 718, 17, MUTED);
                return;
            }
            c.button("discard_rescue", c.tr("ui.card.bringBackToTheIdea"), 682, 642, 153, 44, true, false);
            c.text(c.tr("ui.pool.clickOnTheCardTo"), 89, 718, 17, MUTED);
            return;
        }
        if (s.trash) {
            c.button("restore", c.tr("ui.pool.putBackIntoTheIdea"), 682, 642, 153, 44, true, false);
        } else {
            if (!card.started()) c.button("trash", c.tr("ui.pool.moveToTheTrash"), 526, 642, 144, 44, false, false);
            if (!frozen) c.button("start", card.started() ? c.tr("ui.card.backToThePaper") : "F".equals(card.grade()) ? c.tr("ui.card.manualStartOfResearch") : c.tr("ui.card.writePaper"), 682, 642, 153, 44, true, false);
            else c.text(c.tr("ui.pool.freezeForFurtherEvaluation"), 711, 671, 17, GOLD);
        }
        c.lines(c.caption(hint(card)), 89, 718, 736, 17, 1, MUTED);
    }

    private static void toolbar(StudioCanvas c, ResearchSession s) {
        boolean drawing = s.drawing();
        boolean result = s.hasDrawResult();
        c.title(c.tr("caption.keymap.ideaPool"), 87, 143, c.language.english() ? 24 : 34, INK);
        if (!s.trash) {
            c.button("card_skins", c.tr("ui.deckView.cardArt"), 208, 110, 145, 40, false, false);
            if (drawing) {
                c.disabledButton(c.tr("ui.deckView.replay"), 368, 110, 145, 40);
            } else {
                if (s.progress.isEmpty()) c.button("reveal_replay", c.tr("ui.deckView.replay"), 368, 110, 145, 40, false, false);
            }
            c.button("add", c.tr("ui.deckView.addTopic"), 528, 110, 176, 40, true, true);
        }
        c.button("trash_view", s.trash ? c.tr("ui.pool.backToTheIdeaPool") : c.tr("caption.deck.trash"), 719, 110, 116, 40, false, false);

        boolean filtered = s.topicFilter.active();
        String count = (filtered ? c.tr("ui.pool.matching") + s.cards.size() + c.tr("ui.pool.cardsOf") : c.tr("caption.readTools.total")) + s.poolTotal + c.tr("ui.pool.cards");
        if (filtered && s.poolTotal > 9) count = s.cards.size() + " / " + s.poolTotal + c.tr("ui.pool.cards");
        c.button("deck_open", c.tr("ui.pool.deck"), 87, 159, 86, 34, true, false);
        if (filtered) count = s.cards.size() + " / " + s.poolTotal + c.tr("ui.pool.cards");
        if (!filtered) count = c.format("deck.count", "count", s.poolTotal);
        if (s.trash) count = c.tr("ui.pool.trash") + count;
        excerpt(c.g, count, 183, 183, s.trash ? 214 : 97, 16, 1, filtered ? GOLD : MUTED, false);
        if (!s.trash) {
            String label = c.caption(discardLabel(s.discardCount, s.pendingReviewCount));
            if (c.language.english() || c.width(label, 12) > 93) {
                label = s.pendingReviewCount == 0 ? c.tr("caption.deck.rejected")
                        : s.pendingReviewCount == s.discardCount ? c.tr("caption.deck.pending") : c.tr("ui.pool.pendingReviewFWasteCards");
            }
            c.button("discard_view", label, 284, 159, 111, 34, false, false);
            if (!s.cards.isEmpty()) {
                var selected = s.cards.get(s.selected);
                if (StudioQueue.available(selected)) {
                    if (s.queue.contains(selected.id())) c.text(c.tr("ui.pool.enteredTheQueue"), 418, 183, 17, GOLD);
                    else if (!s.queue.active()) c.button("queue_add", c.tr("ui.pool.enqueue"), 405, 159, 76, 34, false, false);
                }
            }
            c.button("queue_open", c.tr("ui.deckView.queue"), 491, 159, 116, 34, false, false);
        }
        if (filtered) c.button("clear_topic_filter", c.tr("ui.deckView.clear"), 618, 159, 118, 34, false, false);
        c.button("topic_filter", c.tr("ui.pool.filtering"), 747, 159, 88, 34, filtered, true);

        Graphics2D g = c.g;
        g.setColor(new Color(0xEDE4CD));
        g.fillRoundRect(87, 201, 748, 69, 14, 14);
        if (s.trash) {
            c.title(c.tr("ui.pool.temporaryTopicsToBeDiscussed"), 108, 244, 21, INK);
            c.text(c.tr("ui.pool.afterRestorationTheOriginalQuestions"), 289, 243, 17, MUTED);
        } else if (drawing || result) {
            boolean recheck = drawing && s.drawWait.rechecking();
            c.title(result ? c.tr("ui.pool.reviewResults") : recheck ? c.tr("ui.pool.onlineIdentityVerification") : c.tr("ui.pool.onlineDrawCards"), 108, 244, 22, INK);
            String status = s.drawStatus();
            if (drawing) status = status.replace(" · ", "\n"); // Keep the request ID together.
            boolean twoLines = status.contains("\n") || c.width(status, 17) > 448;
            c.lines(status, 223, twoLines ? 229 : 242, 454, 17, 2, INK);
            c.button("draw_view", result ? c.tr("ui.drawBanner.viewResults") : recheck ? c.tr("ui.drawBanner.checkTheProgress") : c.tr("ui.pool.viewTheDrawnCards"), 698, 214, 121, 43, true, true);
        } else {
            c.title(c.tr("ui.pool.topicCardPool"), 108, 244, 22, INK);
            c.text(c.tr("ui.pool.theComprehensivePoolConsistsOf"), 221, 242, 17, MUTED);
            if (s.progress.isEmpty() && s.canReadDrawTranscript()) {
                c.button("draw_transcript", c.tr("ui.drawBanner.lookingBackAtTheRecording"), 506, 214, 124, 43, false, true);
            }
            c.button("deck_draw", c.tr("ui.pool.goToDrawCards"), 645, 214, 174, 43, true, false);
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
        if (total == 0) return "F 废牌";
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
