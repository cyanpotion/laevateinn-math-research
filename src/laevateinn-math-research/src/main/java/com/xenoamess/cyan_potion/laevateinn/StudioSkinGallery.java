package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Card;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RadialGradientPaint;
import java.util.List;

/** Local preview. No inventory lookups, model dispatches or changes to the player's topic records. */
final class StudioSkinGallery {
    private static final StudioCardSkin[] SKINS = StudioCardSkin.values();
    private static final List<String> VIEWS = List.of("a", "b", "c", "d", "f", "x", "back");
    private static final List<Card> EXAMPLES = List.of(
            sample("A", "集券的胜负次序", "能否指定任意胜负排序？", "概率论"),
            sample("B", "随机树的高度", "最长路径会如何增长？", "组合数学"),
            sample("C", "稀疏图的团覆盖", "最少需要多少个团？", "图论"),
            sample("D", "格点计数的余项", "误差能有多小？", "数论"),
            sample("F", "偶环的顶点着色", "最少需要几种颜色？", "图论"),
            sample("X", "潮汐中的对称性", "有限观测能否还原周期？", "调和分析"));
    private static final Color GOLD = new Color(0xffdb96);
    private static final Color LINE = new Color(0x9a8254);
    private static final Color PAPER = new Color(0xfff8e6);
    private static final Color MUTED = new Color(0xbad2c7);
    private StudioCardSkin choice = StudioCardSkin.CAMPUS;
    private int sample;
    private boolean failed;

    private static Card sample(String badge, String title, String question, String field) {
        boolean manual = badge.equals("X"), deferred = badge.equals("D");
        return new Card("preview", title, question, field, "", manual ? "待评" : badge,
                manual, false, "", "", deferred ? "缺少边界估计" : "", deferred ? "补齐上界" : "", "");
    }

    void open(StudioCardSkin applied) {
        choice = applied;
        sample = 0;
        failed = false;
    }

    StudioCardSkin choice() { return choice; }
    String view() { return VIEWS.get(sample); }
    void saveFailed() { failed = true; }

    void select(String id) {
        if (id.startsWith("skin_view_")) {
            int view = VIEWS.indexOf(id.substring("skin_view_".length()));
            if (view < 0) throw new IllegalArgumentException();
            sample = view;
            return;
        }
        for (var skin : SKINS) {
            if (id.equals("skin_pick_" + skin.key())) {
                choice = skin;
                failed = false;
                return;
            }
        }
        throw new IllegalArgumentException();
    }

    String shortcut(String key) {
        int pos = choice.ordinal();
        return switch (key) {
            case "LEFT" -> pick(pos - 1);
            case "RIGHT" -> pick(pos + 1);
            case "UP", "DOWN" -> pick(pos + 5);
            case "TAB", "SPACE" -> "skin_view_" + VIEWS.get((sample + 1) % VIEWS.size());
            case "ENTER" -> "skin_apply";
            case "ESCAPE" -> "skin_cancel";
            default -> "";
        };
    }

    private static String pick(int index) {
        return "skin_pick_" + SKINS[Math.floorMod(index, SKINS.length)].key();
    }

    void paint(StudioCanvas c, StudioCardSkin applied, String hover) {
        Graphics2D g = c.g;
        g.setPaint(new RadialGradientPaint(685, 320, 845, new float[]{0f, 1f},
                new Color[]{new Color(0x22594c), new Color(0x081e20)}));
        g.fillRect(0, 0, 1440, 900);
        g.setColor(LINE);
        g.drawRoundRect(21, 15, 1398, 870, 30, 30);
        g.drawLine(56, 89, 1384, 89);
        g.drawLine(56, 795, 1384, 795);
        c.title(c.tr("ui.deckView.cardArt"), 63, 66, 35, PAPER);
        c.text(c.tr("ui.skinGallery.previewOfTheSameQuestion"), 421, 61, 18, MUTED);
        for (int i = 0; i < VIEWS.size(); i++) {
            boolean back = i == EXAMPLES.size();
            String label = back ? c.tr("ui.skinGallery.backOfTheCard") : EXAMPLES.get(i).badge();
            c.button("skin_view_" + VIEWS.get(i), label, 515 + i * 63, 32, back ? 89 : 52, 43, i == sample, false);
        }
        c.text(c.tr("ui.skinGallery.currentlyInUse"), 1156, 61, 18, MUTED);
        c.title(c.caption(applied.label()), 1249, 64, 24, GOLD);
        for (var skin : SKINS) {
            int i = skin.ordinal();
            int x = 66 + i % 5 * 271, y = 146 + i / 5 * 345;
            String id = pick(i);
            boolean selected = choice == skin, over = hover.equals(id);
            c.area(id, x - 9, y - 44, 242, 332, false);
            g.setColor(selected ? GOLD : MUTED);
            g.setFont(new Font(Font.SERIF, Font.ITALIC, 22));
            g.drawString(i == 9 ? "10" : "0" + (i + 1), x + 1, y - 20);
            c.title(c.caption(skin.label()), x + 36, y - 19, 22, selected || over ? GOLD : PAPER);
            if (selected) {
                g.setColor(GOLD);
                g.fillOval(x + 198, y - 38, 23, 23);
                g.setColor(new Color(0x123933));
                g.setStroke(new BasicStroke(2.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.drawPolyline(new int[]{x + 204, x + 208, x + 215}, new int[]{y - 26, y - 22, y - 31}, 3);
                g.setStroke(new BasicStroke(1f));
            }
            StudioSkinAtlas.shadow(g, skin, x, y);
            if (selected || over) {
                g.setColor(selected ? GOLD : MUTED);
                g.setStroke(new BasicStroke(selected ? 3f : 1.5f));
                g.drawRoundRect(x - 6, y - 6, 236, 290, 21, 21);
                g.setStroke(new BasicStroke(1f));
            }
            if (sample == EXAMPLES.size()) StudioCardArt.back(c, skin, x, y);
            else {
                var example = EXAMPLES.get(sample);
                var card = sample(example.badge(), c.caption(example.title()), c.caption(example.question()),
                        c.caption(example.field()));
                StudioCardArt.face(c, skin, card, x, y);
            }
        }
        c.title(c.tr("ui.skinGallery.selected") + c.caption(choice.label()), 64, 846, 24, GOLD);
        if (failed) {
            c.text(c.tr("ui.skinGallery.failedToSaveTheAppearance"), 344, 845, 18, new Color(0xffc4ac));
        } else {
            c.text(c.tr("ui.skinGallery.directionalKeysForSelectingAppearance"), 344, 845, 18, MUTED);
        }
        c.button("skin_cancel", c.tr("ui.accountInput.cancel"), 1034, 814, 136, 49, false, false);
        c.button("skin_apply", c.tr("ui.skinGallery.applicationAppearance"), 1188, 814, 185, 49, true, false);
    }
}
