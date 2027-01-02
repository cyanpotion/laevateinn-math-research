package com.xenoamess.cyan_potion.laevateinn;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

import static com.xenoamess.cyan_potion.laevateinn.StudioChatHistoryKeys.PAGE_SIZE;

/** The notebook sits clear of the portrait. Message scrolling never moves the composer. */
final class StudioChatPage {
    private static final Color INK = new Color(0x153f38), LIGHT = new Color(0xfff9e9),
            MUTE = new Color(0x546c61), GOLD = new Color(0xe4c183), RULE = new Color(0xd8c299),
            WARM = new Color(0x94602a), MINT = new Color(0xdce9df);
    private static final int HEADER_BUTTON_Y = 45;
    private static final String CODEX_STORAGE = "Codex 原生会话均保存在本机。";
    static final String HISTORY_SCOPE = "仅管理游戏历史。" + CODEX_STORAGE + "登录密钥不写入会话目录。";
    static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault());
    private final StudioCanvas c;
    private final Graphics2D g;
    private final StudioChat chat;
    private final String hover;

    private StudioChatPage(StudioCanvas c, StudioChat chat, String hover) {
        this.c = c;
        g = c.g;
        this.chat = chat;
        this.hover = hover;
    }

    static void paint(StudioCanvas c, ResearchSession s, StudioChat chat, String hover) {
        var page = new StudioChatPage(c, chat, hover);
        page.sheet();
        if (chat.attachments().open()) page.attachments(chat.viaCodex(s));
        else if (chat.history) page.history();
        else {
            var inline = s.questions.inline.current(s);
            if (chat.dialogue.turns().isEmpty() && chat.question.isEmpty() && inline == null) page.welcome(chat.viaCodex(s));
            else chat.transcript.paint(c, chat.dialogue.turns(), chat.displayQuestion(), chat.partial.toString(),
                    chat.busy(), hover, new StudioChatTranscript.Details(chat.dialogue::sources, chat.dialogue::searched,
                            chat.dialogue::times, i -> !chat.activitySummary(i).isBlank(), chat.readingProgress()), inline);
            page.composer(s);
        }
        if (chat.anyBusy() || s.advisor.signedIn() || chat.dialogue.hasPrivateContent()) {
            c.controls.replaceAll(button -> new StudioCanvas.Control(button.id(), button.x(), button.y(),
                    button.w(), button.h(), true));
        }
    }

    private void sheet() {
        var shape = new RoundRectangle2D.Double(32, 28, 824, 844, 38, 38);
        g.setColor(new Color(4, 22, 16, 110));
        g.fillRoundRect(38, 38, 829, 843, 41, 41);
        g.setPaint(new GradientPaint(45, 150, new Color(0xfffcf3), 840, 864, new Color(0xf5e9d1)));
        g.fill(shape);
        var clip = g.getClip();
        g.clip(shape);
        g.setPaint(new GradientPaint(64, 30, new Color(0x103631), 850, 138, new Color(0x27534a)));
        g.fillRect(32, 28, 824, 99);
        g.setColor(GOLD);
        g.drawLine(32, 126, 855, 126);
        g.setClip(clip);
        g.draw(shape);
        StudioMood.chat(chat).paint(g, 54, 48, 58);
        c.title(c.tr("caption.birthday.laevateinn"), 123, 77, c.language.english() ? 23 : 29, LIGHT);
        g.setColor(GOLD);
        g.setFont(new Font("Serif", Font.ITALIC, 17));
        g.drawString(c.tr("room.signature"), 124, 102);
        var attachments = chat.attachments();
        if (attachments.open()) {
            g.drawLine(258, 53, 258, 102);
            c.title(c.tr("ui.chatPage.attachments"), 285, 88, 28, LIGHT);
            String status = (attachments.busy() ? c.tr("ui.chatPage.reading") : "") + c.format("chat.filesSelected", "count", attachments.count());
            c.text(status, 812 - c.width(status, 19), 85, 19, GOLD);
            return;
        }
        if (!chat.history) {
            String mode = c.caption(historyMode(chat.dialogue.temporary()));
            if (!chat.busy() && chat.dialogue.turns().isEmpty()) {
                chip("chat_temporary", mode, 256, HEADER_BUTTON_Y, 106, 44, true, true);
            } else c.text(mode, 309 - c.width(mode, 20) / 2, 74, 20, GOLD);
        }
        if (chat.history) {
            chip("chat_history", c.tr("ui.room.backToChat"), 488, HEADER_BUTTON_Y, 106, 44, true, false);
            chip("chat_new", c.tr("ui.chatPage.new"), 604, HEADER_BUTTON_Y, 119, 44, true, false);
            chip("chat_close", c.tr("ui.calendarView.close"), 733, HEADER_BUTTON_Y, 93, 44, true, false);
            return;
        }
        chip("realtime", c.tr("threads.voice"), 484, HEADER_BUTTON_Y, 64, 44, true, true);
        chip("chat_threads", c.tr("threads.open"), 554, HEADER_BUTTON_Y, 69, 44, true, true);
        chip("chat_history", c.tr("threads.history"), 629, HEADER_BUTTON_Y, 68, 44, true, false);
        chip("chat_new", c.tr("threads.new"), 703, HEADER_BUTTON_Y, 62, 44, true, false);
        chip("chat_close", c.tr("ui.calendarView.close"), 771, HEADER_BUTTON_Y, 60, 44, true, false);
    }

    private void star(int x, int y, int r) {
        int m = Math.max(1, r / 4);
        g.fill(new Polygon(new int[]{x,x+m,x+r,x+m,x,x-m,x-r,x-m},
                new int[]{y-r,y-m,y,y+m,y+r,y+m,y,y-m}, 8));
    }

    private void chip(String id, String label, int x, int y, int w, int h, boolean dark, boolean local) {
        StudioMessageComposer.chip(c, id, label, x, y, w, h, dark, local);
    }

    private void emblem(int y) {
        var mark = (Graphics2D) g.create();
        try {
            mark.translate(444, y);
            mark.setColor(new Color(0xefe4c9));
            mark.fillOval(-49, -49, 98, 98);
            mark.setStroke(new BasicStroke(1.5f));
            mark.setColor(new Color(0xb18546));
            for (int i = 0; i < 3; i++) {
                mark.rotate(Math.PI / 3);
                mark.draw(new Ellipse2D.Double(-73, -26, 146, 52));
            }
        } finally {
            mark.dispose();
        }
        g.setColor(INK);
        StudioMood.LISTENING.paint(g, 398, y - 46, 92);
        g.setColor(WARM);
        star(520, y - 35, 9);
        star(359, y + 16, 6);
    }

    private static String historyMode(boolean temporary) {
        return temporary ? "历史关闭" : "历史开启";
    }

    static String historyHint(boolean temporary, boolean codex) {
        String scope = temporary ? "重开游戏后，历史列表不再显示本段对话。"
                : "游戏历史保留问答、活动及恢复草稿。Ctrl+S 存草稿。";
        return codex ? scope + CODEX_STORAGE : scope;
    }

    private void welcome(boolean codex) {
        var examples = chat.examples(c.language);
        boolean reading = examples.size() > 2;
        emblem(reading ? 214 : 252);
        String greeting = switch (chat.attachments().origin()) {
            case TOPIC -> c.tr("ui.chatPage.whereAreYouStuck");
            case MANUSCRIPT -> c.tr("ui.chatPage.whereShallWeStartIn");
            case IMPORTED -> c.tr("ui.chatPage.howShallWeReadThis");
            default -> reading ? c.tr("ui.chatPage.whichPartShallWeDiscuss") : c.tr("ui.chatPage.whereShallWeStartToday");
        };
        var face = new Font(Font.SERIF, Font.BOLD, 34);
        c.title(greeting, 444 - g.getFontMetrics(face).stringWidth(greeting) / 2, reading ? 315 : 370, 34, INK);
        String sub = reading ? c.tr("ui.chatPage.editAQuestionBeforeSending") : c.tr("ui.chatPage.tellMeAConjectureOr");
        c.text(sub, 444 - c.width(sub, 20) / 2, reading ? 354 : 413, 20, MUTE);
        for (int i = 0; i < examples.size(); i++) {
            int y = (reading ? 388 : 463) + i * 70;
            String id = "chat_example_" + i;
            c.area(id, 150, y, 588, 56, true);
            g.setColor(hover.equals(id) ? MINT : LIGHT);
            g.fillRoundRect(150, y, 588, 56, 23, 23);
            g.setColor(RULE);
            g.drawRoundRect(150, y, 588, 56, 23, 23);
            g.setColor(WARM);
            star(180, y + 28, 8);
            if (reading) {
                String mode = switch (i) {
                    case 0 -> c.tr("ui.chatPage.intuition");
                    case 1 -> c.tr("ui.chatPage.steps");
                    default -> c.tr("ui.chatPage.outline");
                };
                c.text(mode, 202, y + 35, 20, WARM);
                g.setColor(RULE);
                g.drawLine(298, y + 16, 298, y + 40);
                StudioPool.excerpt(g, examples.get(i), 314, y + 35, 366, 18, 1, INK, true);
            } else StudioPool.excerpt(g, examples.get(i), 202, y + 36, 480, 20, 1, INK, true);
            c.text("↗", 693, y + 35, 23, MUTE);
        }
        String storage = c.caption(historyHint(chat.dialogue.temporary(), false)) + (codex ? c.caption(CODEX_STORAGE) : "");
        c.text(storage, 444 - c.width(storage, 17) / 2, 624, 17, WARM);
    }

    private void attachments(boolean codex) {
        var files = chat.attachments();
        boolean shelf = files.shelf(), busy = files.busy();
        attachmentTab("chat_selected", c.tr("ui.chatPage.selectedAttachments"), 75, !shelf, busy);
        attachmentTab("chat_shelf", c.tr("caption.keymap.bookshelf"), 227, shelf, busy);
        if (busy) c.disabledButton(c.tr("ui.chatPage.reading2"), 604, 153, 207, 48);
        else c.button("chat_files", c.tr("ui.chatPage.selectLocalFiles"), 604, 153, 207, 48, true, true);
        c.text(shelf ? c.tr("ui.chatPage.selectThePaperAndThen")
                : c.tr("ui.chatPage.theLocalFilesCanBe"), 80, 239, 18, MUTE);
        var rows = files.rows();
        if (rows.isEmpty()) {
            emblem(395);
            String title = busy ? c.tr("ui.chatPage.readingTheAttachment") : shelf ? c.tr("ui.chatPage.thePaperIsTemporarilyPlaced") : c.tr("ui.chatPage.havenTChosenTheAttachments");
            c.title(title, 444 - title.length() * 15, 508, 30, INK);
            String hint = busy ? c.tr("ui.chatPage.onceItIsReadThe") : shelf ? c.tr("ui.chatPage.youCanAlsoSelectThe") : c.tr("ui.chatPage.addFilesFromThisMachine");
            c.text(hint, 444 - c.width(hint, 19) / 2, 550, 19, MUTE);
        }
        for (int row = 0; row < rows.size(); row++) {
            attachmentRow(row, rows.get(row), shelf, shelf && files.checked(row), busy);
        }
        if (files.pages() > 1) {
            int page = files.page();
            if (!busy && page > 0) chip("chat_attach_prev", c.tr("ui.accounts.prev"), 251, 673, 91, 38, false, true);
            String counter = (page + 1) + " / " + files.pages();
            c.text(counter, 444 - c.width(counter, 16) / 2, 698, 16, MUTE);
            if (!busy && page + 1 < files.pages()) chip("chat_attach_next", c.tr("ui.accounts.next"), 546, 673, 91, 38, false, true);
        }
        StudioPool.excerpt(g, c.caption(files.notice()), 80, 731, 732, 16, 2, WARM, false);
        g.setColor(RULE);
        g.drawLine(77, 766, 811, 766);
        c.text(c.tr("ui.chatPage.afterResumingTheGameIt") + (codex ? c.tr("ui.chatPage.theSentContentMayBe") : ""), 80, 802, 18, INK);
        c.text(c.tr("ui.chatPage.sendingLetsTheModelRead"), 80, 836, 18, MUTE);
        // A second click on Done must miss both the send button and the attachment entry.
        c.button("chat_attach_done", c.tr("caption.dialogue.done"), 697, 790, 114, 52, false, true);
    }

    private void attachmentTab(String id, String label, int x, boolean active, boolean busy) {
        if (active) {
            g.setColor(INK);
            g.fillRoundRect(x, 153, 140, 48, 20, 20);
            c.text(label, x + (140 - c.width(label, 20)) / 2, 184, 20, LIGHT);
        } else if (busy) c.disabledButton(label, x, 153, 140, 48);
        else chip(id, label, x, 153, 140, 48, false, true);
    }

    private void attachmentRow(int row, String title, boolean shelf, boolean checked, boolean busy) {
        String id = "chat_attach_" + row;
        int y = 259 + row * 67;
        boolean hot = !busy && id.equals(hover);
        g.setColor(checked ? MINT : hot ? Color.WHITE : LIGHT);
        g.fillRoundRect(75, y, 736, 57, 18, 18);
        g.setColor(hot ? INK : checked ? MUTE : RULE);
        g.drawRoundRect(75, y, 736, 57, 18, 18);
        if (shelf) {
            if (!busy) c.area(id, 75, y, 736, 57, true);
            g.setColor(INK);
            if (checked) {
                g.fillRoundRect(95, y + 17, 23, 23, 7, 7);
                g.setColor(LIGHT);
                var stroke = g.getStroke();
                g.setStroke(new BasicStroke(2.5f));
                g.drawPolyline(new int[]{100, 105, 114}, new int[]{y + 28, y + 33, y + 23}, 3);
                g.setStroke(stroke);
            } else g.drawRoundRect(95, y + 17, 23, 23, 7, 7);
            String action = checked ? c.tr("ui.chatPage.selected2") : c.tr("ui.chatPage.select");
            c.text(action, 777 - c.width(action, 17), y + 35, 17, checked ? INK : MUTE);
        } else {
            g.setColor(WARM);
            star(106, y + 29, 9);
            if (busy) c.disabledButton(c.tr("ui.chatPage.remove"), 715, y + 10, 80, 37);
            else chip(id, c.tr("ui.chatPage.remove"), 715, y + 10, 80, 37, false, true);
        }
        StudioPool.excerpt(g, title, 137, y + 36, 559, 19, 1, INK, true);
    }

    private void history() {
        c.text(c.caption(HISTORY_SCOPE), 826 - c.width(c.caption(HISTORY_SCOPE), 16), 113, 16, GOLD);
        c.title(c.tr("ui.chatPage.history"), 80, 194, 29, INK);
        String notice = c.caption(chat.storageNotice());
        c.text(notice.isEmpty() ? c.tr("ui.chatPage.draftsAndTemporaryChatsDisappear") : notice,
                80, 842, 18, WARM);
        var rows = chat.dialogue.threads();
        if (rows.isEmpty()) {
            emblem(350);
            String title = c.tr("ui.chatPage.noConversationsYet");
            c.title(title, 444 - title.length() * 15, 468, 30, INK);
            String hint = c.tr("ui.chatPage.draftsAndConversationsWillAppear");
            c.text(hint, 444 - c.width(hint, 20) / 2, 515, 20, MUTE);
            String back = c.tr("ui.chatPage.selectBackToChatOr");
            c.text(back, 444 - c.width(back, 18) / 2, 558, 18, WARM);
            return;
        }
        c.text(c.tr("caption.readTools.total") + rows.size() + c.tr("ui.chatPage.segmentLocalTime"), 223, 192, 17, MUTE);
        int current = chat.dialogue.current();
        int focus = chat.historyKeys.index(rows, current);
        int page = focus / PAGE_SIZE;
        int pages = Math.ceilDiv(rows.size(), PAGE_SIZE);
        if (pages > 1) {
            if (page > 0) chip("chat_history_prev", c.tr("ui.accounts.prev"), 460, 162, 80, 38, false, true);
            String counter = (page + 1) + " / " + pages;
            c.text(counter, 635 - c.width(counter, 16) / 2, 188, 16, MUTE);
            if (page + 1 < pages) chip("chat_history_next", c.tr("ui.accounts.next"), 731, 162, 80, 38, false, true);
        }
        int start = page * PAGE_SIZE;
        int badge = Math.max(34, c.width(Integer.toString(rows.size()), 16) + 14);
        int x = 107 + badge;
        for (int i = start; i < rows.size() && i - start < PAGE_SIZE; i++) {
            var item = rows.get(i);
            String id = "chat_pick_" + item.id();
            int y = 226 + (i - start) * 61;
            boolean selected = item.id() == current;
            c.area(id, 73, y, 738, 54, false);
            g.setColor(selected ? MINT : hover.equals(id) ? Color.WHITE : LIGHT);
            g.fillRoundRect(73, y, 738, 54, 18, 18);
            if (i == focus) {
                var stroke = g.getStroke();
                g.setStroke(new BasicStroke(2));
                g.setColor(WARM);
                g.drawRoundRect(74, y + 1, 736, 52, 18, 18);
                g.setStroke(stroke);
            }
            g.setColor(selected ? INK : new Color(0xF3E8CE));
            String number = (i < 9 ? "0" : "") + (i + 1);
            g.fillRoundRect(88, y + 10, badge, 34, 34, 34);
            c.text(number, 88 + (badge - c.width(number, 16)) / 2, y + 33, 16, selected ? LIGHT : WARM);
            boolean running = chat.dialogue.running(item.id());
            boolean badgeVisible = running || chat.interrupted(item.id());
            StudioPool.excerpt(g, item.draftOnly() ? c.caption(item.title()) : item.title(), x, y + 23, (badgeVisible ? 629 : 711) - x, 19, 1, INK, true);
            if (badgeVisible) {
                g.setColor(running ? INK : WARM);
                g.fillRoundRect(641, y + 5, 78, 23, 18, 18);
                g.setColor(GOLD);
                g.fillOval(651, y + 13, 7, 7);
                c.text(running ? c.tr("caption.budget.inOperation") : c.tr("ui.chatPage.interrupted"), 664, y + 22, 15, LIGHT);
            }
            c.text(c.tr("ui.chatPage.start") + CLOCK.format(item.startedAt()), x, y + 45, 15, MUTE);
            c.text(c.tr("ui.chatPage.latest") + CLOCK.format(item.updatedAt()), x + 244, y + 45, 15, MUTE);
            if (selected) c.text(c.tr("ui.chatPage.current"), 756, y + 23, 17, INK);
            String mode = chat.dialogue.hasSavedDraft(item.id()) && !chat.dialogue.running(item.id())
                    ? c.tr("chat.savedDraft") : item.draftOnly() && !item.temporary() ? c.tr("ui.chatPage.theDraftIsOnlyFor") : c.caption(historyMode(item.temporary()));
            c.text(mode, 790 - c.width(mode, 15), y + 45, 15, WARM);
        }
        if (chat.dialogue.running(rows.get(focus).id())) {
            c.text(c.tr("ui.chatPage.thisConversationIsCurrentlyIn"), 80, 757, 19, MUTE);
        } else if (!chat.historyKeys.canDelete(chat.dialogue)) {
            c.text(c.tr("ui.chatPage.selectAChatToContinue"), 80, 757, 19, MUTE);
        } else if (chat.confirm) {
            // Keep confirmation clear of both the initial click and the send button that reappears.
            chip("chat_delete", c.tr("ui.chatPage.confirmDeletion"), 80, 727, 193, 46, false, true);
            c.text(c.tr("ui.chatPage.deleteTheItemNumber") + (focus + 1) + c.tr("ui.chatPage.keepTheDraftsAndOriginal"), 301, 757, 18, MUTE);
        } else {
            c.text(c.tr("ui.chatPage.chooseAConversationToContinue"), 80, 757, 19, MUTE);
            chip("chat_delete", c.tr("ui.chatPage.deleteFromHistory"), 613, 727, 193, 46, false, true);
        }
        c.text(c.tr("ui.chatPage.selectPgupPgdnPageHome"), 80, 807, 18, MUTE);
    }

    private void searchMode(boolean enabled) {
        if (chat.busy()) {
            String status = chat.searching ? c.tr("ui.chatPage.searchingForPublicInformation") : enabled ? c.tr("ui.chatPage.thisRoundOfAutomaticSearch") : c.tr("ui.chatPage.closeTheSearchForThis");
            c.text(status, 244, 671, 17, chat.searching ? WARM : INK);
            return;
        }
        c.area("chat_search", 240, 647, 156, 36, true);
        boolean hot = hover.equals("chat_search");
        g.setColor(enabled ? MINT : LIGHT);
        g.fillRoundRect(240, 647, 156, 36, 20, 20);
        g.setColor(hot ? INK : enabled ? new Color(0x98ab96) : RULE);
        g.drawRoundRect(240, 647, 156, 36, 20, 20);
        c.text(c.tr("ui.chatPage.search"), 252, 671, 17, INK);
        g.setColor(enabled ? INK : MUTE);
        g.fillRoundRect(333, 654, 50, 22, 22, 22);
        g.setColor(LIGHT);
        g.fillOval(enabled ? 363 : 335, 656, 18, 18);
        c.text(enabled ? c.tr("caption.roomOptions.on") : c.tr("caption.roomOptions.off"), enabled ? 341 : 361, 670, 14, LIGHT);
    }

    private void composerNotice(boolean autoSearch, int width) {
        var files = chat.attachments();
        String note = c.caption(files.notice());
        if (files.busy() && note.isEmpty()) note = c.tr("ui.chatPage.readingTheAttachmentOnceIt");
        if (!note.isEmpty() && !chat.hint.isEmpty()) {
            StudioPool.excerpt(g, note, 409, 659, width, 16, 1, WARM, false);
            StudioPool.excerpt(g, c.caption(chat.hint), 409, 683, width, 16, 1, WARM, false);
            return;
        }
        if (note.isEmpty()) note = c.caption(chat.hint);
        Color color = note.isEmpty() ? MUTE : WARM;
        if (note.isEmpty()) {
            if (chat.transcript.hasSelection()) note = c.tr("ui.chatPage.pressCtrlCToCopy");
            else if (hover.equals("chat_temporary")) note = c.tr("ui.chatPage.itOnlyAffectsTheGame");
            else if (!chat.busy() && hover.equals("chat_search")) {
                note = autoSearch ? c.tr("ui.chatPage.closeTheSearchThisOnly") : c.tr("ui.chatPage.afterOpeningSearchForPublic");
            } else if (files.count() > 0) {
                StudioPool.excerpt(g, files.summary(), 409, 671, width, 17, 1, INK, true);
                return;
            } else note = c.tr("ui.chatPage.noPapersAttachedByDefault");
        }
        if (c.width(note, 17) <= width) c.text(note, 409, 671, 17, color);
        else StudioPool.excerpt(g, note, 409, 659, width, 16, 2, color, false);
    }

    private void composer(ResearchSession s) {
        int count = chat.dialogue.context().size();
        String label = chat.dialogue.includeHistory() && count > 0 ? c.tr("ui.chatPage.bringAlongThePreviousText") + count + c.tr("caption.deskEntries.turns") : c.tr("ui.chatPage.thisTurnOnly");
        if (count > 0 && !chat.busy()) chip("chat_context", label, 63, 647, 165, 36, false, true);
        else if (chat.busy() && chat.queued() > 0)
            chip("chat_recall", c.tr("ui.chatPage.recallTheQueue") + chat.queued(), 63, 647, 165, 36, false, true);
        else c.text(chat.busy() ? c.tr("ui.chatPage.youCanContinueSendingMessages") : label, 77, 672, 18, MUTE);
        boolean autoSearch = chat.dialogue.autoSearch();
        searchMode(autoSearch);
        boolean retry = !chat.busy() && !chat.question.isEmpty() && chat.blankDraft();
        // A long streamed answer can push its header entirely off screen. Keep live activity at the composer.
        int pending = chat.dialogue.turns().size();
        String activity = chat.busy() ? chat.activitySummary(pending) : "";
        if (!activity.isBlank()) {
            if (activity.startsWith("Codex · "))
                activity = "Codex · " + StudioActivityStyle.codexDetail(c.language, activity.substring("Codex · ".length()));
            String excerpt = StudioPool.preview(activity);
            boolean single = c.width(excerpt, 16) <= 284 && chat.hint.isEmpty();
            StudioPool.excerpt(g, excerpt, 409, single ? 671 : 659, 288, 16,
                    single || !chat.hint.isEmpty() ? 1 : 2, INK, false);
            if (!chat.hint.isEmpty()) StudioPool.excerpt(g, c.caption(chat.hint), 409, 683, 288, 16, 1, WARM, false);
            chip("chat_activity_" + pending, c.tr("ui.chatActivity.thisRoundOfActivities"), 711, 647, 112, 36, false, true);
        } else composerNotice(autoSearch, retry ? 288 : 414);
        if (retry) {
            chip("chat_retry", c.tr("ui.chatPage.retrieveTheIssue"), 711, 647, 112, 36, false, true);
        }
        var composer = new StudioMessageComposer(c, 61, 698, 766);
        composer.editor("chat_input", chat.input, false, true, chat.caret,
                chat.busy() ? c.tr("ui.chatPage.weCanStartByWriting") : c.tr("ui.chatPage.messageLaevateinn"), "");
        var files = chat.attachments();
        if (!chat.busy() || chat.blankDraft())
            composer.attachments("chat_attachments", files.count(), files.busy(), !chat.busy());
        String block = StudioChat.sendBlock(s);
        boolean anyBusy = chat.anyBusy();
        int x = composer.actionX(), y = composer.actionY();
        if (chat.busy()) {
            chip("chat_stop", c.tr("caption.chat.stop"), x, y, 104, 46, false, true);
            if (!chat.blankDraft()) chip("chat_send", chat.approved != null && chat.approved.codex()
                    ? c.tr("ui.chatPage.steer") : c.tr("ui.chatPage.queue"), x, y - 36, 104, 32, false, true);
        }
        else if (s.execution.damaged() || anyBusy && !block.isEmpty()) c.disabledButton(c.tr("ui.chatPage.send"), x, y, 104, 46);
        else if (!block.isEmpty()) c.button("chat_login", c.tr("ui.chatPage.accounts"), x - 6, y, 110, 46, true, true);
        else composer.send("chat_send", !files.busy() && !chat.blankDraft());
        if (anyBusy) {
            String status = chat.busy() ? c.tr("ui.chatPage.duringThisRoundOfOperations") : c.tr("ui.chatPage.runningInTheBackground");
            c.text(status, 425 - c.width(status, 17) / 2, 73, 17, GOLD);
        } else if (block.isEmpty()) chip("chat_login", c.tr("ui.chatPage.switchAccount"), 372, HEADER_BUTTON_Y, 106, 44, true, true);
        else chip("chat_settings", c.tr("caption.keymap.settings"), 372, HEADER_BUTTON_Y, 106, 44, true, true);
        boolean viaPlan = block.isEmpty() || chat.busy();
        String route = !viaPlan ? c.tr("ui.chatPage.offlinePreviewYouCanDraft")
                : c.tr("ui.chatPage.chatgptPlan") + (chat.viaCodex(s) ? c.tr("ui.chatPage.codexLocalSessions") : c.tr("caption.chat.responsesDirectConnection"))
                + "  ·  " + (autoSearch ? c.tr("ui.chatPage.searchForPublicInformationAs") : c.tr("ui.chatPage.searchHasBeenClosed"));
        String timing = chat.timing(c.language);
        if (!timing.isEmpty()) route = timing;
        int routeWidth = Math.min(550, c.width(route, 16));
        c.boundedText(route, 564 - routeWidth / 2, 113, 16, 550, GOLD);
        if (viaPlan) {
            choice("chat_model", c.tr("ui.chatPage.model"), chat.modelLabel(s), 62, 279);
            choice("chat_effort", c.tr("ui.chatPage.effort"), chat.effortLabel(s), 352, 191);
        } else c.lines(c.caption(block), 75, 850, 464, 17, 1, WARM);
        String notice = c.caption(chat.storageNotice());
        if (!chat.busy() && !files.busy() && files.count() > 0 && !chat.dialogue.turns().isEmpty()) {
            // Keep both actions in place while the archive writer updates its status.
            if (!notice.isEmpty()) c.text(notice, 444 - c.width(notice, 14) / 2, 141, 14, WARM);
            chip("chat_example_0", c.tr("ui.chatPage.intuition"), 555, 823, 128, 40, false, true);
            chip("chat_example_1", c.tr("ui.chatPage.steps"), 695, 823, 128, 40, false, true);
            return;
        }
        if (!notice.isEmpty()) {
            int noticeWidth = c.width(notice, 16);
            if (noticeWidth <= 268) c.text(notice, 823 - noticeWidth, 849, 16, WARM);
            else StudioPool.excerpt(g, notice, 555, 837, 268, 16, 2, WARM, false);
            return;
        }
        String hint = !chat.busy() ? c.tr("ui.chatPage.enterSendShiftEnterNew")
                : chat.viaCodex(s) ? c.tr("ui.chatPage.ctrlEnterQueueUpAlt") : c.tr("ui.chatPage.queueDirect");
        int size = 15;
        while (size > 12 && c.width(hint, size) > 268) size--;
        c.text(hint, 823 - c.width(hint, size), 849, size, MUTE);
    }

    private void choice(String id, String label, String value, int x, int width) {
        c.area(id, x, 823, width, 40, true);
        boolean hot = hover.equals(id);
        g.setColor(hot ? MINT : LIGHT);
        g.fillRoundRect(x, 823, width, 40, 18, 18);
        g.setColor(hot ? INK : RULE);
        g.drawRoundRect(x, 823, width, 40, 18, 18);
        g.drawLine(x + 55, 833, x + 55, 853);
        c.text(label, x + 12, 849, 16, WARM);
        StudioPool.excerpt(g, value, x + 66, 849, width - 96, 17, 1, INK, true);
        int arrow = x + width - 18;
        g.setColor(INK);
        g.fillPolygon(new int[]{arrow - 5, arrow, arrow + 5}, new int[]{841, 847, 841}, 3);
    }
}
