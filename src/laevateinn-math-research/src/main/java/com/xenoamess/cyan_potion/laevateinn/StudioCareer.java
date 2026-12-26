package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.career.Career;
import com.xenoamess.cyan_potion.laevateinn.career.Career.Achievement;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.Set;

/** Only an explicit refresh reads local evidence. Painting uses a single, redacted snapshot. */
final class StudioCareer {
    private static final Color INK = new Color(0x143E37);
    private static final Color GOLD = new Color(0x925C1B);
    private static final Color FOIL = new Color(0xFFDC90);
    private static final Color PAPER = new Color(0xFFF7E2);
    private static final Color RULE = new Color(0xCFBC94);
    private static final Color MUTED = new Color(0x58685D);
    private static final Achievement[] AWARDS = Achievement.values();

    private record View(String affection, int completed, long skipped, Set<Achievement> awards, int unreadable) {}

    private final Career career;
    private volatile View view;

    StudioCareer(Path profile) {
        career = new Career(profile);
    }

    void refresh(Notebook notebook) throws IOException {
        try {
            var summary = career.refresh(notebook);
            view = new View(BigDecimal.valueOf(summary.affection()).stripTrailingZeros().toPlainString(),
                    summary.completed(), summary.skipped(), summary.achievements(), summary.unreadable().size());
        } catch (IOException failed) {
            view = null;
            throw failed;
        }
    }

    void paint(StudioCanvas c) {
        View current = view;
        c.title("学术生涯", 86, 166, 36, INK);
        c.text("本机档案", 253, 163, 18, GOLD);
        c.button("career_refresh", "刷新档案", 687, 130, 147, 44, true, false);

        var g = c.g;
        g.setPaint(new GradientPaint(87, 193, new Color(0x265A4F), 834, 295, INK));
        g.fillRoundRect(87, 193, 747, 102, 16, 16);
        g.setColor(new Color(0xB69B62));
        g.drawRoundRect(92, 198, 737, 92, 12, 12);
        for (int i = 1; i <= 3; i++) g.drawLine(87 + i * 187, 215, 87 + i * 187, 273);
        metric(c, 117, "好感度", current == null ? "—" : current.affection);
        metric(c, 303, "首次上架", current == null ? "—" : current.completed + " 篇");
        metric(c, 490, "含人工跳过", current == null ? "—" : current.skipped + " 篇");
        metric(c, 677, "已解锁成就", current == null ? "—" : current.awards.size() + " / " + AWARDS.length);

        g.setColor(RULE);
        g.drawLine(460, 328, 460, 615);
        for (int y : new int[]{416, 523, 630}) g.drawLine(87, y, 834, y);
        for (int i = 0; i < AWARDS.length; i++) {
            var award = AWARDS[i];
            int x = i % 2 == 0 ? 88 : 481;
            int y = 363 + i / 2 * 107;
            boolean unlocked = current != null && current.awards.contains(award);
            emblem(g, x + 30, y, award, unlocked);
            c.title(award.label(), x + 74, y - 6, 23, INK);
            String status = current == null ? "待刷新" : unlocked ? "已解锁" : "未解锁";
            c.text(status, x + 287, y - 8, 16, unlocked ? GOLD : MUTED);
            c.lines(condition(award), x + 75, y + 24, 280, 17, 1, MUTED);
        }

        String note = current == null ? "刷新档案后，可查看本机上架记录与成就。"
                : current.unreadable > 0 ? "有 " + current.unreadable + " 篇论文暂时无法读取，请核对工作区后再刷新。"
                : "每篇论文首次上架增加 1 点好感。人工跳过仍计入，导入阅读不计。";
        c.lines(note, 88, 677, 745, 18, 1, current == null || current.unreadable > 0 ? GOLD : MUTED);
    }

    private static void metric(StudioCanvas c, int x, String label, String value) {
        c.text(label, x, 230, 17, FOIL);
        c.title(value, x, 270, value.length() > 7 ? 21 : 29, PAPER);
    }

    private static String condition(Achievement award) {
        return switch (award) {
            case FIRST_PAPER -> "第一篇论文完成流程并上架";
            case GOLD_CARD -> "抽到经审核的 A 级黄金卡";
            case LOCAL_PROOFS -> "全篇通过 Lean 与本机 Comparator";
            case ACCEPTED -> "核实期刊的正式录用决定";
            case ZONE_ONE -> "正式发表并核实当年一区依据";
            case HUNDRED_PAPERS -> "首次上架达到 100 篇";
        };
    }

    private static void emblem(Graphics2D parent, int x, int y, Achievement award, boolean unlocked) {
        Graphics2D g = (Graphics2D) parent.create();
        try {
            g.translate(x, y);
            g.setColor(unlocked ? INK : new Color(0xEBE1C8));
            g.fillOval(-29, -29, 58, 58);
            g.setColor(unlocked ? GOLD : RULE);
            g.drawOval(-30, -30, 60, 60);
            g.setColor(unlocked ? FOIL : new Color(0x7D745C));
            g.drawOval(-25, -25, 50, 50);
            g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            switch (award) {
                case FIRST_PAPER -> {
                    g.drawPolygon(new int[]{-14, 0, 14, 14, 0, -14}, new int[]{-10, -7, -10, 8, 11, 8}, 6);
                    g.drawLine(0, -7, 0, 11);
                }
                case GOLD_CARD -> {
                    g.drawRoundRect(-10, -14, 20, 28, 4, 4);
                    g.drawPolygon(new int[]{0, 5, 0, -5}, new int[]{-8, 0, 8, 0}, 4);
                }
                case LOCAL_PROOFS -> {
                    g.drawOval(-16, -10, 20, 20);
                    g.drawOval(-4, -10, 20, 20);
                }
                case ACCEPTED -> {
                    g.drawRoundRect(-14, -10, 28, 20, 4, 4);
                    g.drawPolyline(new int[]{-13, 0, 13}, new int[]{-8, 2, -8}, 3);
                }
                case ZONE_ONE -> {
                    g.drawOval(-10, -15, 20, 20);
                    g.drawPolyline(new int[]{-7, -8, 0, 8, 7}, new int[]{3, 14, 9, 14, 3}, 5);
                    g.drawLine(-3, -7, 0, -10);
                    g.drawLine(0, -10, 0, 0);
                }
                case HUNDRED_PAPERS -> {
                    for (int i = 0; i < 3; i++) {
                        g.drawRoundRect(-12 + i * 8, -12, 7, 24, 3, 3);
                        g.drawLine(-10 + i * 8, 6, -7 + i * 8, 6);
                    }
                }
            }
        } finally {
            g.dispose();
        }
    }
}
