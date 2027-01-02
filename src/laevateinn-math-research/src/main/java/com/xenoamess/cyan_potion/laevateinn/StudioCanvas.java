package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Shared logical coordinates for painting, desktop hit testing and automation. */
final class StudioCanvas {
    record Control(String id, int x, int y, int w, int h, boolean nativeOnly) {}
    StudioLanguage language = new StudioLanguage();

    String tr(String key) { return language.texts().get(key); }
    String format(String key, Object... args) { return language.texts().format(key, args); }
    String caption(String original) { return language.caption(original); }

    void languageButton(int x, int y, int w, int h) {
        button("language", tr("settings.switchLanguage"), x, y, w, h, false, false);
    }

    final List<Control> controls = new ArrayList<>();
    final BufferedImage frame = new BufferedImage(1440, 900, BufferedImage.TYPE_INT_ARGB);
    private final BufferedImage studio;
    private BufferedImage backdropSource;
    private java.awt.image.WritableRaster backdrop;
    private static final java.util.Map<StudioTouch.Expression, BufferedImage> expressions =
            new java.util.concurrent.ConcurrentHashMap<>();

    private BufferedImage portrait(StudioTouch.Expression expression) {
        if (expression == StudioTouch.Expression.LISTENING) return studio;
        return expressions.computeIfAbsent(expression, key -> {
            String file = key == StudioTouch.Expression.LAUGHING ? "studio-laugh.png" : "studio-puzzle.png";
            try (var stream = getClass().getResourceAsStream("/art/" + file)) {
                if (stream != null) return Objects.requireNonNullElse(ImageIO.read(stream), studio);
            } catch (IOException unavailable) {
                // A missing reaction must leave the base room usable.
            }
            return studio;
        });
    }
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0xffdd95),
            PAPER = new Color(0xfff7e2), HONEY = new Color(0x794a15);
    Graphics2D g;
    final StudioScrollBar scrollBar = new StudioScrollBar();
    boolean compactReader;
    boolean hovered(String id) { return id.equals(hover); }

    private String hover = "";
    private StudioOpeningPages readingPages;
    private ResearchSession.Screen readingScreen;
    private final Font serif = family("SimSun", "Noto Serif CJK SC", "Serif");
    private final Font latin = new Font(Font.SERIF, Font.BOLD, 20);
    private final Font sans = family("Microsoft YaHei", "Noto Sans CJK SC", "Dialog");

    StudioCanvas() throws IOException {
        try (var stream = getClass().getResourceAsStream("/art/studio.png")) {
            studio = ImageIO.read(Objects.requireNonNull(stream));
        }
    }

    // A reveal needs only the destination pixels. Keep its controls and graphics private,
    // and reuse the already scaled room when the same background is still visible.
    private StudioCanvas(BufferedImage studio) { this.studio = studio; }

    StudioCanvas revealBackground(ResearchSession s) {
        var destination = new StudioCanvas(studio);
        destination.language = language;
        if (backdropSource == portrait(s.expression())) {
            destination.backdropSource = backdropSource;
            destination.backdrop = backdrop;
        }
        destination.g = destination.frame.createGraphics();
        try {
            destination.renderingHints();
            destination.paintBackdrop(portrait(s.expression()));
            if (!s.drawPoolOpen()) destination.paper(s);
        } finally {
            destination.g.dispose();
        }
        return destination;
    }

    void finishRevealDestination(ResearchSession s) {
        g = frame.createGraphics();
        try {
            renderingHints();
            hover = s.hovered;
            if (s.drawPoolOpen()) StudioDrawBanner.paint(this, s);
            else StudioPool.paint(this, s);
            navigation(s);
            dialogue(s);
        } finally {
            g.dispose();
        }
    }

    private static Font family(String... names) {
        for (var name : names) {
            var font = new Font(name, Font.PLAIN, 20);
            if (font.canDisplay('博') && !font.getFamily().equals("Dialog")) return font;
        }
        return new Font("Dialog", Font.PLAIN, 20);
    }
    void area(String id, int x, int y, int w, int h, boolean nativeOnly) {
        controls.add(new Control(id, x, y, w, h, nativeOnly));
    }

    Control find(String id) {
        for (var c : controls) if (c.id.equals(id)) return c;
        return null;
    }

    String hit(int x, int y) {
        for (var c : controls.reversed()) {
            if (x >= c.x && x < c.x + c.w && y >= c.y && y < c.y + c.h) return c.id;
        }
        return "";
    }

    void text(String text, int x, int y, int size, Color color) {
        Font font = sans.deriveFont((float) size);
        // The four-leaf tree lesson uses ceiling brackets missing from some Chinese fonts.
        g.setFont(font);
        g.setColor(color);
        int missing = font.canDisplayUpTo(text);
        if (missing < 0) {
            g.drawString(text, x, y);
            return;
        }
        var fallback = new Font(Font.DIALOG, Font.PLAIN, size);
        var line = new java.text.AttributedString(text);
        line.addAttribute(java.awt.font.TextAttribute.FONT, font);
        for (int i = missing; i < text.length();) {
            int cp = text.codePointAt(i);
            int next = i + Character.charCount(cp);
            if (!font.canDisplay(cp) && fallback.canDisplay(cp)) {
                line.addAttribute(java.awt.font.TextAttribute.FONT, fallback, i, next);
            }
            i = next;
        }
        g.drawString(line.getIterator(), x, y);
    }

    int width(String text, int size) {
        return g.getFontMetrics(sans.deriveFont((float) size)).stringWidth(text);
    }

    FontMetrics metrics(int size) { return g.getFontMetrics(sans.deriveFont((float) size)); }

    void title(String text, int x, int y, int size, Color color) {
        g.setFont((language.english() ? latin : serif).deriveFont(Font.BOLD, (float) size));
        g.setColor(color);
        g.drawString(text, x, y);
    }

    /** Reserve space for neighboring controls even when an English title is unusually long. */
    void boundedTitle(String label, int x, int y, int size, int width, Color color) {
        Font font = (language.english() ? latin : serif).deriveFont(Font.BOLD, (float) size);
        while (size > 18 && g.getFontMetrics(font).stringWidth(label) > width)
            font = font.deriveFont((float) --size);
        title(fitLabel(label, g.getFontMetrics(font), width), x, y, size, color);
    }

    void boundedText(String label, int x, int baseline, int size, int width, Color color) {
        while (size > 14 && width(label, size) > width) size--;
        text(fitLabel(label, size, width), x, baseline, size, color);
    }

    void publicationButton(ResearchSession s, String id, String label, int x, int y, int w, int h, boolean gold) {
        if (s.progress.isEmpty()) button(id, label, x, y, w, h, gold, true);
        else disabledButton(label, x, y, w, h);
    }

    void button(String id, String label, int x, int y, int w, int h, boolean gold, boolean nativeOnly) {
        raisedButton(id, label, x, y, w, h, nativeOnly, gold ? ButtonTone.GOLD : ButtonTone.GREEN);
    }

    void dangerButton(String id, String label, int x, int y, int w, int h) {
        raisedButton(id, label, x, y, w, h, true, ButtonTone.RED);
    }

    private enum ButtonTone {
        GREEN(INK, 0x112e2a, new Color(0x327064), PAPER),
        GOLD(StudioCanvas.GOLD, 0xeab766, PAPER, INK),
        RED(new Color(0x893f34), 0x602922, new Color(0xa04a38), PAPER);

        final Color top, bottom, hover, text;

        ButtonTone(Color top, int bottom, Color hover, Color text) {
            this.top = top;
            this.bottom = new Color(bottom);
            this.hover = hover;
            this.text = text;
        }
    }

    private void raisedButton(String id, String label, int x, int y, int w, int h,
                              boolean nativeOnly, ButtonTone tone) {
        area(id, x, y, w, h, nativeOnly);
        boolean hot = hover.equals(id);
        g.setColor(new Color(26, 15, 6, 60));
        g.fillRoundRect(x, y + 3, w, h, 14, 14);
        g.setPaint(new GradientPaint(x, y, hot ? tone.hover : tone.top, x, y + h, tone.bottom));
        g.fillRoundRect(x, y, w, h, 14, 14);
        g.setColor(hot ? Color.WHITE : new Color(0xc79b54));
        g.drawRoundRect(x + 1, y + 1, w - 2, h - 2, 14, 14);
        int size = Math.min(22, h / 2);
        while (size > 12 && g.getFontMetrics(sans.deriveFont((float) size)).stringWidth(label) > w - 18) size--;
        label = fitLabel(label, size, w - 8);
        int dx = (w - g.getFontMetrics(sans.deriveFont((float) size)).stringWidth(label)) / 2;
        text(label, x + dx, y + h / 2 + size * 3 / 8, size, tone.text);
    }

    String fitLabel(String label, int size, int width) {
        return fitLabel(label, metrics(size), width);
    }

    private static String fitLabel(String label, FontMetrics metrics, int width) {
        if (metrics.stringWidth(label) <= width) return label;
        int used = metrics.stringWidth("…");
        if (width < used) return "";
        int i = 0;
        while (i < label.length()) {
            int cp = label.codePointAt(i);
            used += metrics.charWidth(cp);
            if (used > width) break;
            i += Character.charCount(cp);
        }
        // Whole-string metrics can differ from the sum of rounded character widths.
        while (i > 0 && metrics.stringWidth(label.substring(0, i) + "…") > width)
            i = label.offsetByCodePoints(i, -1);
        return label.substring(0, i) + "…";
    }

    /** Keeps the button footprint and label without a pointer target or automation action. */
    void disabledButton(String label, int x, int y, int w, int h) {
        g.setColor(new Color(0xDADAD2));
        g.fillRoundRect(x, y, w, h, 14, 14);
        g.setColor(new Color(0x9FA39A));
        g.drawRoundRect(x + 1, y + 1, w - 2, h - 2, 14, 14);
        int size = Math.min(22, h / 2);
        while (size > 12 && width(label, size) > w - 18) size--;
        label = fitLabel(label, size, w - 8);
        text(label, x + (w - width(label, size)) / 2, y + h / 2 + size * 3 / 8, size, new Color(0x515953));
    }

    List<String> wrap(String value, int width, int size, int count) {
        var fm = g.getFontMetrics(sans.deriveFont((float) size));
        var rows = new ArrayList<String>();
        StringBuilder row = new StringBuilder();
        int used = 0;
        for (int i = 0; i < value.length();) {
            int cp = value.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\r') continue;
            int w = fm.charWidth(cp);
            if (language.texts().settings().wordWrap() && cp == ' ' && !row.isEmpty()) {
                int end = i;
                while (end < value.length() && !Character.isWhitespace(value.charAt(end))
                        && end - i < width) end++;
                int word = fm.stringWidth(value.substring(i, end));
                if (used + w + word > width - 6 && word <= width - 6) cp = '\n';
            }
            if (cp == '\n' || used + w > width - 6) {
                if (rows.size() + 1 == count) {
                    rows.add(fitLabel(row.toString().stripTrailing() + "…", fm, width));
                    return rows;
                }
                rows.add(row.toString());
                row.setLength(0);
                used = 0;
                if (cp == '\n') continue;
            }
            row.appendCodePoint(cp);
            used += w;
        }
        rows.add(row.toString());
        return rows;
    }

    void lines(String value, int x, int y, int width, int size, int count, Color color) {
        for (String row : wrap(value, width, size, count)) {
            text(row, x, y, size, color);
            y += size + 8;
        }
    }

    // The room fills the entire logical frame. Reuse its scaled pixels when rendering the deck
    // under the reveal and again when control returns to the player. Keep only one expression.
    private void paintBackdrop(BufferedImage source) {
        if (backdropSource == source) {
            frame.getRaster().setDataElements(0, 0, backdrop);
            return;
        }
        g.drawImage(source, 0, 0, frame.getWidth(), frame.getHeight(), null);
        if (source.getTransparency() == Transparency.OPAQUE) {
            backdrop = frame.copyData(backdrop);
            backdropSource = source;
        }
    }

    void paint(ResearchSession s) {
        paint(s, LocalDateTime.now());
    }

    private void renderingHints() {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
    }

    void paint(ResearchSession s, LocalDateTime now) {
        language = s.language;
        if (s.screen != readingScreen) readingPages = null;
        g = frame.createGraphics();
        scrollBar.beginFrame();
        try {
            hover = s.hovered;
            controls.clear();
            renderingHints();
            long frameTime = System.nanoTime();
            var reveal = s.formOpen() ? null : s.reveal;
            // A stale or missing fade destination is drawn through the normal view path.
            if (reveal != null && reveal.paintBeforeView(this, frameTime, s.revision())) {
                if (s.picker.showing()) s.picker.paint(this);
                return;
            }
            paintBackdrop(portrait(s.expression()));
            if (s.deviceLogin.showing()) {
                s.deviceLogin.paint(this);
            } else if (s.questions.showing()) {
                s.questions.paint(this);
            } else if (s.executionOpen) {
                StudioExecutionPage.paint(this, s);
            } else if (s.drawVisible()) {
                s.drawWait.paint(this, s, System.nanoTime());
            } else if (s.zenodoCredentials.showing()) {
                s.zenodoCredentials.paint(this);
            } else if (s.knowledge.filters.showing()) {
                s.knowledge.filters.paint(this);
            } else if (s.form.showing()) {
                s.form.paint(this);
            } else if (s.approval.showing()) {
                s.approval.paint(this);
            } else if (s.handoff.showing()) {
                s.handoff.paint(this, s::accountUpdate);
            } else if (s.threads.showing()) {
                s.threads.paint(this, s);
            } else if (s.realtime.showing()) {
                s.realtime.paint(this);
            } else if (s.mcpSettings.showing()) {
                s.mcpSettings.paint(this);
            } else if (s.extensions.showing()) {
                s.extensions.paint(this, s);
            } else if (s.media.showing()) {
                s.media.paint(this, s);
            } else if (s.capabilitiesOpen()) {
                StudioCapabilitiesPage.paint(this, s);
            } else if (s.accounts.alias.active()) {
                s.accounts.alias.paint(this);
            } else if (s.accounts.deletion != null) {
                s.accounts.deletion.paint(this);
            } else if (s.accounts.login.active()) {
                s.accounts.login.paint(this, s.progress);
            } else if (s.accounts.test != null) {
                s.accounts.test.paint(this);
            } else if (StudioConversationDesk.editable(s) && s.conversation.current(s).composer.attachments.open()) {
                s.conversation.current(s).composer.attachments.paint(this, s);
            } else if (s.chatOpen()) {
                s.chat.paint(this, s, hover);
            } else if (s.screen == ResearchSession.Screen.CARD_SKINS) {
                s.gallery.paint(this, s.cardSkin, hover);
            } else if (s.screen == ResearchSession.Screen.PROLOGUE) {
                s.prologue.paint(this, s.inviteIdentity);
            } else if (s.screen == ResearchSession.Screen.STORY) {
                s.story.paint(this, s.paper != null);
            } else {
                if (s.screen == ResearchSession.Screen.ROOM) room(s, now);
                else if (s.drawPoolOpen()) StudioDrawBanner.paint(this, s);
                else interior(s);
                navigation(s);
                if (s.switchingCollection() || s.importingWorkspace() || !fullDesk(s)) dialogue(s);
                if (s.screen == ResearchSession.Screen.ACCOUNTS) s.accounts.paintDrag(this);
            }
            if (s.canShowQuestions()) s.questions.badge(this);
            if (reveal != null) reveal.paintOverView(this, frameTime, s.revision());
            if (s.picker.showing()) s.picker.paint(this);
        } finally {
            scrollBar.endFrame(s.picker.showing() || s.reveal != null);
            g.dispose();
        }
    }

    void accountPanel() {
        controls.clear();
        g.setColor(new Color(5, 23, 19, 58));
        g.fillRect(0, 0, 1440, 900);
        g.setColor(new Color(18, 10, 6, 104));
        g.fillRoundRect(39, 177, 852, 564, 25, 25);
        g.setPaint(new GradientPaint(35, 168, new Color(0xfffbec), 585, 737, new Color(0xf4e5c8)));
        g.fillRoundRect(35, 168, 852, 564, 25, 25);
        g.setColor(new Color(0xc39a62));
        g.drawRoundRect(42, 175, 838, 550, 20, 20);
    }

    private void room(ResearchSession s, LocalDateTime now) {
        var current = s.options.seasonFor(now.toLocalDate());
        StudioSeasons.paint(g, s.tour.view(current), now.toLocalTime(), s.windowFrame);
        s.career.decorate(g);
        if (s.options.lighting()) StudioLight.paint(g, now.getHour());
        title(tr("ui.room.mathematicalDays"), 88, 227, 30, GOLD);
        title(tr("ui.room.withDrLaevateinn"), 82, 306, language.english() ? 50 : 62, PAPER);
        g.setFont(new Font("Serif", Font.ITALIC, 25));
        g.drawString(tr("room.subtitle"), 88, 353);
        g.setColor(GOLD);
        g.drawLine(89, 384, 535, 384);
        g.fillPolygon(new int[]{548, 554, 560, 554}, new int[]{384, 378, 384, 390}, 4);
        button("last_page", tr("ui.room.continueReading"), 86, 420, 466, 50, true, false);
        if (s.inviteIdentity) button("identity", tr("ui.room.setUpProfile"), 86, 484, 224, 50, true, true);
        else button("post", tr("ui.room.inbox"), 86, 484, 224, 50, false, false);
        button("career", tr("caption.keymap.achievements"), 328, 484, 224, 50, false, false);
        button("story", tr("caption.story.drLaevateinnSNotes"), 86, 548, 224, 50, false, false);
        button("exit_game", tr("ui.room.quit"), 328, 548, 224, 50, false, true);
        area("books", 120, 699, 211, 60, false);
        area("notebook", 825, 713, 382, 47, false);
        if (s.options.touch()) {
            if (s.touches.available("face")) area("face", 886, 228, 237, 184, false);
            if (s.touches.available("clip")) area("clip", 1045, 130, 97, 62, false);
            area("greenbook", 164, 612, 182, 79, false);
            area("bookmark", 1214, 728, 73, 33, false);
            // The folded paper wraps the edge of the open notebook, above the dialogue strip.
            g.setColor(new Color(0x92332b));
            g.fillPolygon(new int[]{1223, 1278, 1275, 1248, 1225}, new int[]{733, 735, 760, 752, 759}, 5);
            g.setColor(GOLD);
            g.drawLine(1226, 737, 1275, 739);
            StudioTouchHints.paint(this, hover, s.touches.focus());
        }
        if (current != StudioRoomOptions.Season.OFF) {
            area("tower", 1371, 167, 68, 127, false);
            if (hover.equals("tower")) hint(tr("ui.room.seasons"), 1246, 192);
        }
        if (hover.equals("books")) hint(tr("caption.keymap.bookshelf"), 364, 711);
    }

    private void hint(String name, int x, int y) {
        g.setColor(INK);
        g.fillRoundRect(x, y, 122, 39, 12, 12);
        g.setColor(GOLD);
        g.drawRoundRect(x, y, 122, 39, 12, 12);
        text(name, x + 19, y + 27, 21, PAPER);
    }

    /** Stable positions even when the desk is closed or a reply arrives. */
    private void navigation(ResearchSession s) {
        button("room", tr("caption.keymap.study"), 36, 28, 144, 46, s.screen == ResearchSession.Screen.ROOM, false);
        button("pool", tr("caption.keymap.ideaPool"), 190, 28, 144, 46, s.screen == ResearchSession.Screen.POOL, false);
        button("library", tr("caption.keymap.bookshelf"), 344, 28, 144, 46, s.screen == ResearchSession.Screen.LIBRARY, false);
        button("settings", tr("caption.keymap.settings"), 498, 28, 144, 46, s.screen == ResearchSession.Screen.SETTINGS, false);
        if (s.paper != null)
            button("desk", tr("ui.room.desk"), 652, 28, 144, 46, s.screen == ResearchSession.Screen.DESK, false);
        if (!s.reply.isEmpty() && s.screen != ResearchSession.Screen.REPLY)
            button("reply", tr("ui.room.reply"), 809, 28, 93, 46, false, false);
        button("more", tr("caption.keymap.more"), 1256, 28, 144, 46, s.screen == ResearchSession.Screen.MORE, false);
        if (!s.projectExport.status().isBlank()) exportNotice(s.projectExport);
    }

    // Keep the outcome visible across pages. The selected path belongs in the local detail view only.
    private void exportNotice(StudioProjectExport export) {
        int x = find("reply") == null ? 809 : 915;
        int width = 1244 - x;
        g.setColor(new Color(0xffefd0));
        g.fillRoundRect(x, 12, width, 70, 16, 16);
        g.setColor(new Color(0xba873b));
        g.drawRoundRect(x, 12, width, 70, 16, 16);
        lines(export.status(), x + 12, 39, width - 119, 16, 2, new Color(0x143e37));
        button("project_status", tr("ui.room.details"), 1138, 28, 65, 39, false, true);
        button("project_dismiss", "×", 1208, 28, 30, 39, false, true);
    }

    private static boolean fullDesk(ResearchSession s) {
        return StudioConversationDesk.active(s) || StudioDeskPdf.active(s)
                || s.screen == ResearchSession.Screen.LIBRARY && s.bookshelf.active()
                || s.screen == ResearchSession.Screen.PAPER_TOOLS;
    }

    private void paper(ResearchSession s) {
        g.setColor(new Color(5, 23, 19, 49));
        g.fillRect(0, 0, 1440, 900);
        int w = switch (s.screen) {
            case LIBRARY -> s.bookshelf.active() ? 1370 : 852;
            case DESK, READER, PAPER_TOOLS, CARD, DIFF -> 1370;
            case REPORT -> s.knowledge.comparison() == null && !s.submissionOpen() && !s.preprintOpen() ? 852 : 1370;
            default -> 852;
        };
        g.setColor(new Color(18, 10, 6, 104));
        int height = fullDesk(s) ? 789 : 652;
        g.fillRoundRect(39, 100, w, height, 25, 25);
        g.setPaint(new GradientPaint(35, 90, new Color(0xfffbec), 585, 737, new Color(0xf4e5c8)));
        g.fillRoundRect(35, 91, w, height, 25, 25);
        g.setColor(new Color(0xc39a62));
        g.drawRoundRect(42, 98, w - 14, height - 14, 20, 20);
    }

    private void interior(ResearchSession s) {
        paper(s);
        switch (s.screen) {
            case POOL -> StudioPool.paint(this, s);
            case LIBRARY -> StudioLibrary.paint(this, s);
            case DESK -> StudioDesk.paint(this, s);
            case READER -> StudioReader.paint(this, s);
            case MORE -> StudioMenu.paint(this, s);
            case POST -> {
                StudioLetterReader.paint(this, s.letters, s.postPage);
                text(tr("ui.room.escMore"), 689, 148, 18, HONEY);
            }
            case GUIDE -> StudioMenu.guide(this);
            case RESOURCES -> StudioResources.paint(this, s);
            case ACCOUNTS -> StudioAccounts.paint(this, s.advisor.profiles(), s.accounts.page(),
                    s.advisor::remembered, s.accounts.refresh::status, s.drawing(), s.accounts.chatUsage);
            case CARD -> StudioCard.paint(this, s.cards.get(s.selected), s.detailPage, s.cardSkin, s.discards,
                    StudioPool.Recheck.state(s));
            case DIFF -> s.diff.paint(this, s.detailPage);
            case NETWORK -> s.connections.paint(this, s);
            case SETTINGS -> StudioSettingsPage.draw(this, s);
            case RULE_LIBRARY -> StudioRuleLibrary.paint(this, s);
            case LITERATURE_WATCH -> StudioWatchPage.paint(this, s);
            case CAREER -> s.career.paint(this);
            case PAPER_TOOLS -> StudioPaperTools.paint(this, s);
            case RESEARCH -> StudioResearch.paint(this, s);
            case ASSISTANTS -> StudioAssistants.paint(this, s, s.helperPage);
            case REPLY, REPORT -> reply(s);
            default -> throw new IllegalStateException();
        }
    }

    private void reply(ResearchSession s) {
        boolean report = s.screen == ResearchSession.Screen.REPORT;
        if (report && s.bookmark != null) {
            s.bookmark.paint(this);
            return;
        }
        if (s.calendarOpen()) {
            if (!s.calendar.summary()) {
                StudioCalendarView.paint(this, s.calendar);
                return;
            }
            button("calendar_back", tr("ui.room.calendar"), 508, 122, 154, 42, true, false);
        }
        if (s.preprintOpen()) {
            s.preprint.paint(this);
            return;
        }
        if (s.submissionOpen()) {
            s.submission.paint(this);
            return;
        }
        if (report && s.knowledge.comparison() != null) {
            s.knowledge.comparison().paint(this);
            return;
        }
        title(report ? language.reportLabel(s.reportTitle) : tr("ui.room.aLetterFromLaevateinn"), 78, 156, 32, INK);
        if (report) s.knowledge.paint(this, s);
        if (s.zoteroControls()) button("zotero_search", tr("ui.room.zoteroRetrieval"), 325, 122, 178, 42, false, true);
        if (s.preprintControls()) {
            boolean latest = s.edition == s.paper.versions().size();
            if (latest) button("preprint_edit", tr("caption.assistants.fillInTheInformation"), 289, 122, 112, 42, false, true);
            button("zenodo_credentials", tr("ui.room.configureTheToken"), 413, 122, 112, 42, false, true);
            button("zenodo_publish", latest ? tr("ui.room.releaseVerification") : tr("ui.room.readOnlyVerification"), 537, 122, 131, 42, true, true);
            if (s.hasHelper()) button("excerpt", tr("ui.room.excerpts"), 254, 659, 100, 45, false, true);
            if (latest) button("preprint_talk", tr("ui.room.discussedWithLaevateinn"), 467, 659, 171, 45, true, true);
        } else if (s.hasHelper()) button("excerpt", tr("ui.room.excerpts"), 518, 122, 148, 42, true, true);
        button(report ? "report_close" : "back", tr("ui.calendarView.close"), 680, 122, 137, 42, false, false);
        if (!report && s.canAdopt()) button("review_draft", tr("ui.room.verifyingTheEnglishDraft"), 477, 122, 189, 42, true, true);
        boolean transfer = !report && s.handoff.available(s) && s.handoff.discussion(s);
        if (transfer) button("transfer_open", tr("ui.room.discussionOnHandover"), 477, 122, 189, 42, true, true);
        String content = transfer ? tr("ui.room.theDiscussionHasBeenTerminated")
                : !report && s.handoff.discussion(s) && s.handoff.needsUsageCheck(s) ? StudioHandoff.CHECK_USAGE
                : report ? s.report : s.reply;
        if (content.isBlank()) content = report ? tr("ui.room.theTestResultsAreStill") : tr("ui.room.pleaseWaitAMomentI");
        int fontSize = report ? 19 : 20;
        // Reports and replies have different fixed widths and fonts. Only index a new text or layout once.
        var fm = metrics(fontSize);
        if (readingPages == null || !readingPages.matches(content)) {
            readingScreen = s.screen;
            readingPages = new StudioOpeningPages(content, (report ? 752 : 727) - 6, fm,
                    language.texts().settings().wordWrap());
        }
        int pages = readingPages.count();
        int page = Math.clamp(report ? s.reportPage : s.replyPage, 0, pages - 1);
        var rows = readingPages.rows(content, page, fm);
        if (report) {
            s.reportPage = page;
        } else {
            s.replyPages = pages;
            s.replyPage = page;
        }
        for (int i = 0; i < rows.size(); i++)
            text(rows.get(i), 80, 201 + i * 28, fontSize, INK);
        text((page + 1) + "  /  " + pages, 415, 691, 18, HONEY);
        if (page > 0) button(report ? "report_prev" : "previous", tr("ui.accounts.prev"), 80, 659, 155, 45, false, false);
        if (page + 1 < pages) button(report ? "report_next" : "next", tr("ui.accounts.next"), 661, 659, 155, 45, false, false);
        if (!report) StudioInlineQuestions.discussion(this, s);
    }

    static boolean explainsPaper(ResearchSession s) {
        if (s.screen == ResearchSession.Screen.READER) return true;
        if (s.screen != ResearchSession.Screen.DESK || s.paper == null) return false;
        return s.kind == Notebook.Kind.IMPORTED ? s.pages > 0 || s.legacyText
                : s.edition > 0 || !s.question.isBlank();
    }

    static String chatLabel(ResearchSession s) {
        if (!explainsPaper(s)) return "和莱雯婷聊聊";
        if (s.screen == ResearchSession.Screen.READER) return s.reading == null ? "讲解这一页" : "讲解这一段";
        if (s.kind == Notebook.Kind.IMPORTED) return s.pages > 0 ? "讲解这份 PDF" : "讲解这份原稿";
        return s.edition > 0 ? "讲解这版稿件" : "讲解这道题";
    }

    private void dialogueBar(ResearchSession s) {
        g.setColor(new Color(5, 26, 24, 224));
        g.fillRoundRect(38, 762, 1364, 115, 20, 20);
        g.setColor(new Color(0xd6b680));
        g.drawRoundRect(44, 768, 1352, 103, 18, 18);
        title(tr("caption.birthday.laevateinn"), 78, 813, language.english() ? 24 : 29, GOLD);
        g.setFont(new Font("Serif", Font.ITALIC, 17));
        g.drawString(tr("room.signature"), 78, 842);
        g.drawLine(213, 793, 213, 847);
        boolean idle = s.progress.isEmpty();
        boolean chatting = idle && s.chat.anyBusy() && !explainsPaper(s);
        int width = s.canQueueConversation() ? 650 : s.canSteer() ? 794 : 860;
        String message = s.displayMessage();
        if (idle && s.screen == ResearchSession.Screen.POOL) {
            message = StudioPool.notice(message, metrics(21), width - 6);
        }
        var rows = wrap(message, width, 21, 3);
        int y = 827 - (rows.size() - 1) * 14;
        for (String row : rows) {
            text(row, 241, y, 21, PAPER);
            y += 28;
        }
        if (s.canQueueConversation()) button("next_message", s.hasQueuedConversation() ? tr("ui.room.editTheQueue") : tr("caption.chat.queue"),
                925, 795, 125, 47, false, true);
        if (s.canSteer()) button("steer", tr("ui.room.steer"), 1068, 795, 118, 47, true, true);
        if (s.committingCollection()) disabledButton(tr("ui.room.saving"), 1207, 795, 144, 47);
        else if (!idle) button("cancel", tr("ui.accountInput.cancel"), 1207, 795, 144, 47, false, true);
        else if (chatting && s.chat.busy()) button("cancel", tr("ui.room.stopReply"), 1207, 795, 144, 47, false, true);
        else if (s.preprintOpen()) text(tr("ui.room.preprintDialogue"), 1210, 827, 20, GOLD);
        else if (s.submissionOpen()) text(tr("ui.room.submissionDialogue"), 1220, 827, 20, GOLD);
        else if (find("chat") == null) button("chat", chatting ? tr("ui.room.backToChat") : caption(chatLabel(s)), 1194, 795, 158, 47, true,
                s.screen != ResearchSession.Screen.ROOM || s.advisor.signedIn());
        if (chatting && s.chat.busy()) button("chat", tr("ui.room.backToChat"), 1044, 795, 146, 47, true, true);
    }

    private void dialogue(ResearchSession s) {
        if (s.switchingCollection() || s.importingWorkspace()) {
            controls.clear();
            g.setColor(new Color(5, 23, 19, 66));
            g.fillRect(0, 0, 1440, 900);
            dialogueBar(s);
            return;
        }
        if (s.screen == ResearchSession.Screen.READER && compactReader && (s.progress.isEmpty() || s.chat.busy()))
            StudioReaderCorner.paint(this, s, portrait(s.expression()));
        else dialogueBar(s);
    }
}
