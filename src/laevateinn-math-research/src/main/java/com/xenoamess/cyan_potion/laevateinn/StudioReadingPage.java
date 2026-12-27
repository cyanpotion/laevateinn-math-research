package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioReadingArchive.Entry;
import com.xenoamess.cyan_potion.laevateinn.sources.ReadingPassages.Passage;

import java.awt.Color;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Paper view of the selected passage. No text leaves the local reader. */
final class StudioReadingPage {
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0x8A541B),
            MUTED = new Color(0x51645B), RULE = new Color(0xCCB487), ALERT = new Color(0x963F2A),
            PAPER = new Color(0xFFFCF2);
    private static final int LEFT = 64, TOP = 176, WIDTH = 1312, HEIGHT = 398, GAP = 16;
    private static final String EMPTY = "本段尚无译文。可以先在本机修订，或点「翻译本段」预览原文。";

    private record Pane(String title, List<String> lines) {}
    private Passage passage;
    private Entry entry;
    private String mode;
    private boolean compact;
    private Pane first, second;
    private List<String> automaticWarnings, revisionWarnings;
    private String warning, moreWarnings;
    private int screen, screens = 1;

    void reset() { screen = 0; }

    void turn(int delta) {
        screen = Math.clamp((long) screen + delta, 0, screens - 1);
    }

    void paint(StudioCanvas c, Passage p, Entry value, String view, int index, int count, int completed,
               List<Integer> unreadable, boolean idle) {
        boolean changed = !p.equals(passage) || !Objects.equals(value, entry);
        if (changed) {
            passage = p;
            entry = value;
            automaticWarnings = warnings(value == null ? "" : value.translation());
            revisionWarnings = warnings(value == null ? "" : value.revision());
        }
        if (changed || !view.equals(mode) || c.compactReader != compact) {
            mode = view;
            compact = c.compactReader;
            layout(c);
            reset();
        }
        c.title("中文伴读", LEFT, 145, 32, INK);
        c.text("PDF 第 " + p.page() + " 页  ·  第 " + p.part() + " 段", 216, 143, 18, GOLD);
        c.text("全文 " + (index + 1) + " / " + count + " 段", 487, 143, 18, INK);
        c.text("已译 " + completed + " / " + count + " 段", 693, 143, 18, INK);
        button(c, "source", "原文", 900, 115, 110, idle);
        button(c, "chinese", "中文", 1022, 115, 110, idle);
        button(c, "parallel", "对照", 1144, 115, 110, idle);
        button(c, "notes", "批注", 1266, 115, 110, idle);

        int height = stacked() ? (HEIGHT - GAP) / 2 : HEIGHT;
        draw(c, first, LEFT, TOP, height);
        if (second != null) {
            if (compact) draw(c, second, LEFT, TOP + height + GAP, height);
            else draw(c, second, LEFT + width() + GAP, TOP, height);
        }
        notices(c, unreadable);
        button(c, "prev", "上一段", LEFT, 672, 108, idle && index > 0);
        button(c, "next", "下一段", 184, 672, 108, idle && index + 1 < count);
        button(c, "jump", "跳页", 304, 672, 90, idle);
        button(c, "up", "上屏", 446, 672, 90, idle && screen > 0);
        String position = (screen + 1) + " / " + screens;
        c.text(position, 601 - c.width(position, 18) / 2, 700, 18, MUTED);
        button(c, "down", "下屏", 666, 672, 90, idle && screen + 1 < screens);
        button(c, "edit", "修订译文", 808, 672, 125, idle);
        button(c, "translate", "翻译本段", 945, 672, 133, idle);
        button(c, "all", "翻译全文", 1090, 672, 133, idle);
        button(c, "pdf", "返回原页", 1235, 672, 141, idle);
    }

    private void button(StudioCanvas c, String id, String label, int x, int y, int width, boolean enabled) {
        if (enabled) c.button("reading_" + id, label, x, y, width, 44, mode.equals(id), true);
        else c.disabledButton(label, x, y, width, 44);
    }

    private List<String> warnings(String text) {
        return text.isBlank() ? List.of() : StudioTranslation.warnings(passage.text(), text);
    }

    private boolean stacked() { return compact && second != null; }
    private int width() { return compact || second == null ? WIDTH : (WIDTH - GAP) / 2; }
    private int rows() { return stacked() ? 4 : 11; }
    private int font() { return compact ? 23 : 21; }

    private void layout(StudioCanvas c) {
        String auto = entry == null ? "" : entry.translation();
        String mine = entry == null ? "" : entry.revision();
        String note = entry == null ? "" : entry.note();
        boolean revised = !mine.isBlank(), both = revised && !auto.isBlank();
        String title = revised ? "我的译文" : auto.isBlank() ? "中文译文" : "自动译文";
        String text = revised ? mine : auto.isBlank() ? EMPTY : auto;
        boolean pair = mode.equals("parallel") || mode.equals("chinese") && both;
        int extent = (pair && !compact ? (WIDTH - GAP) / 2 : WIDTH) - 48;
        var metrics = c.metrics(font());
        second = null;
        switch (mode) {
            case "source" -> first = new Pane("原文", StudioTransferPanel.wrap(metrics, passage.text(), extent));
            case "notes" -> first = new Pane("莱雯婷的批注", StudioTransferPanel.wrap(metrics,
                    note.isBlank() ? "本段还没有批注。翻译本段时，莱雯婷会同时写下讲解。" : note, extent));
            case "parallel" -> {
                first = new Pane("原文", StudioTransferPanel.wrap(metrics, passage.text(), extent));
                if (both) title += "  ·  点「中文」可对照自动译文";
                second = new Pane(title, StudioTransferPanel.wrap(metrics, text, extent));
            }
            case "chinese" -> {
                first = new Pane(title, StudioTransferPanel.wrap(metrics, text, extent));
                if (both) second = new Pane("自动译文", StudioTransferPanel.wrap(metrics, auto, extent));
            }
            default -> throw new IllegalArgumentException("未知伴读模式");
        }
        screens = Math.max(pages(first), second == null ? 1 : pages(second));
        var hints = revised ? revisionWarnings : automaticWarnings;
        if (mode.equals("chinese") && both) {
            hints = Stream.concat(hints.stream(), automaticWarnings.stream()).distinct().toList();
        }
        // The seven possible checks fit in two lines without breaking a sentence.
        warning = String.join(" ", hints.subList(0, Math.min(4, hints.size())));
        moreWarnings = hints.size() > 4 ? String.join(" ", hints.subList(4, hints.size())) : "";
    }

    private int pages(Pane pane) { return Math.max(1, Math.ceilDiv(pane.lines.size(), rows())); }

    private void draw(StudioCanvas c, Pane pane, int x, int y, int height) {
        // Keep the shorter column's final screen visible when paging through the longer one.
        int page = Math.min(screen, pages(pane) - 1);
        int width = width();
        var g = c.g;
        g.setColor(PAPER);
        g.fillRoundRect(x, y, width, height, 16, 16);
        g.setColor(RULE);
        g.drawRoundRect(x, y, width, height, 16, 16);
        g.drawLine(x + 20, y + 44, x + width - 20, y + 44);
        c.text(pane.title, x + 21, y + 31, 20, GOLD);
        if (second != null && screens > 1) {
            String position = (page + 1) + " / " + pages(pane);
            c.text(position, x + width - 20 - c.width(position, 17), y + 31, 17, MUTED);
        }
        var clip = g.getClip();
        try {
            g.clipRect(x + 6, y + 46, width - 12, height - 50);
            int start = page * rows();
            for (int i = 0; i < rows() && start + i < pane.lines.size(); i++) {
                c.text(pane.lines.get(start + i), x + 21, y + 74 + i * 30, font(), INK);
            }
        } finally {
            g.setClip(clip);
        }
    }

    private void notices(StudioCanvas c, List<Integer> unreadable) {
        String hint = warning.isEmpty() ? "译注仅供参考。请对照 PDF 原页核对公式、符号与数学含义。" : warning;
        c.text(hint, LEFT, 605, 18, warning.isEmpty() ? MUTED : ALERT);
        if (!moreWarnings.isEmpty()) c.text(moreWarnings, LEFT, 636, 18, ALERT);
        if (unreadable.isEmpty() && moreWarnings.isEmpty()) {
            c.text("左右键换段，上下键翻屏。修订保存在本机，翻译前可预览要发送的原文。", LEFT, 636, 18, MUTED);
        } else if (!unreadable.isEmpty()) {
            int limit = moreWarnings.isEmpty() ? 6 : 2;
            String numbers = unreadable.stream().limit(limit).map(Object::toString).collect(Collectors.joining("、"));
            String pages = "第 " + numbers + " 页" + (unreadable.size() > limit ? "等 " + unreadable.size() + " 页" : "");
            if (moreWarnings.isEmpty()) {
                c.text(pages + "未提取到文字，可能是空白页或图片页。请查看原页。", LEFT, 636, 18, GOLD);
            } else {
                String notice = "空白或图片页待查  ·  " + pages;
                c.text(notice, LEFT + WIDTH - c.width(notice, 16), 636, 16, GOLD);
            }
        }
        c.g.setColor(RULE);
        c.g.drawLine(LEFT, 653, LEFT + WIDTH, 653);
    }
}
