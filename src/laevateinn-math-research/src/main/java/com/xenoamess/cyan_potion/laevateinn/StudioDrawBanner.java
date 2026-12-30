package com.xenoamess.cyan_potion.laevateinn;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.geom.RoundRectangle2D;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** The illustration can change independently from the draw preference. */
final class StudioDrawBanner {
    private StudioDrawBanner() {}
    private static final Color IVORY = new Color(0xfffaea), GOLD = new Color(0xffd690);
    private static final Color SHADE = new Color(0x04131c);
    private static final Map<StudioDrawPool, List<StudioDrawSubject>> HOUSES =
            Arrays.stream(StudioDrawPool.values()).collect(Collectors.toUnmodifiableMap(p -> p,
                    p -> Arrays.stream(StudioDrawSubject.values()).filter(s -> p == StudioDrawPool.MIXED || s.group == p).toList()));

    static List<StudioDrawSubject> members(StudioDrawPool pool) { return HOUSES.get(pool); }
    static StudioDrawSubject subject(ResearchSession s) { return members(s.drawPool).get(s.drawCharacter); }

    static String name(StudioDrawSubject subject) {
        return switch (subject) {
            case RA -> "绫环";
            case NT -> "星穗";
            case AP -> "澜音";
            case GT -> "弥环";
            case CO -> "枝绘";
            case PR -> "晴骰";
            case LO -> "言序";
            case NA -> "织衡";
            case AC -> "晶庭";
            case CT -> "映绮";
            case GR -> "旋玑";
            case KT -> "弦阶";
            case QA -> "络紫";
            case RT -> "璃影";
            case CA -> "汐微";
            case CV -> "镜洄";
            case DS -> "逐潮";
            case FA -> "远澈";
            case OA -> "珑澜";
            case SP -> "谱霁";
            case AG -> "蔷枝";
            case AT -> "缠青";
            case DG -> "曲翠";
            case GN -> "苔宁";
            case MG -> "寻径";
            case SG -> "双翎";
            case ST -> "琥珀";
            case GM -> "初萤";
            case HO -> "简遥";
            case IT -> "千讯";
            case MP -> "惟光";
            case OC -> "衡枢";
        };
    }

    static void paint(StudioCanvas c, ResearchSession s) {
        var pool = s.drawPool;
        var subject = subject(s);
        var group = members(pool);
        int index = pool.ordinal();
        boolean mixed = pool == StudioDrawPool.MIXED;
        var g = c.g;
        var oldClip = g.getClip();
        var frame = new RoundRectangle2D.Double(36, 102, 1368, 626, 23, 23);
        g.clip(frame);
        Color accent = switch (pool) {
            case MIXED -> GOLD;
            case ALGEBRA -> new Color(0xd1b4ff);
            case NUMBER -> new Color(0xffcd68);
            case ANALYSIS -> new Color(0x84effb);
            case GEOMETRY -> new Color(0xa1efbf);
            case DISCRETE -> new Color(0xffa280);
            case PROBABILITY -> new Color(0x81ebdf);
            case LOGIC -> new Color(0xffa7c4);
            case APPLIED -> new Color(0xffba56);
        };
        g.setColor(SHADE);
        g.fill(frame);
        var art = s.drawArtwork.image(subject);
        if (art != null) {
            int height = Math.max(626, 1368 * art.getHeight() / art.getWidth());
            g.drawImage(art, 36, 102, 1368, height, null);
        }
        g.setPaint(new GradientPaint(210, 0, new Color(0xe405101f, true), 858, 0, new Color(0x0005101f, true)));
        g.fill(frame);
        g.setPaint(new GradientPaint(0, 415, new Color(0x0004101d, true), 0, 650, SHADE));
        g.fill(frame);
        g.setColor(accent);
        g.fillRect(119, 221, 44, 4);
        c.text("选题卡池    /    0" + (index + 1) + "   ·   09", 179, 229, 19, accent);
        c.title(mixed ? "数学综合" : pool.label, 116, 317, 65, IVORY);
        c.title(mixed ? "全部方向开放" : "本方向选题概率提升", 121, 377, 29, accent);
        var labels = mixed ? Arrays.stream(StudioDrawPool.values()).filter(p -> p != StudioDrawPool.MIXED)
                .map(p -> p.label).toList() : group.stream().map(it -> it.label).toList();
        String line = "";
        int y = 427;
        for (String label : labels) {
            String joined = line.isEmpty() ? label : line + "、" + label;
            if (c.width(joined, 20) > 490) {
                c.text(line, 122, y, 20, IVORY);
                y += 29;
                line = label;
            } else line = joined;
        }
        c.text(line, 122, y, 20, IVORY);
        c.text(mixed ? "覆盖 32 个细分方向，不额外偏向某一组。" : "也可能抽到其他方向，不保证固定比例。",
                122, 530, 17, IVORY);
        c.button("draw_pool_back", "返回牌库", 62, 125, 131, 43, false, false);
        if (!s.drawing() && !s.hasDrawResult()) c.button("weights", "领域配比", 205, 125, 131, 43, false, true);
        if (s.canReadDrawTranscript() && !s.drawing() && s.progress.isEmpty()) {
            c.button("draw_transcript", "回看实录", 348, 125, 131, 43, false, true);
        }
        arrow(c, true, accent);
        arrow(c, false, accent);
        for (int i = 0; i < 9; i++) {
            g.setColor(i == index ? accent : new Color(0x89ffffff, true));
            g.fillRect(122 + i * 32, 569, 24, i == index ? 6 : 3);
        }
        c.text("左右滑动切换卡池", 433, 578, 17, IVORY);
        int col = 820;
        c.title(name(subject), col, 533, 42, IVORY);
        c.text(subject.code(), col + 107, 530, 20, accent);
        c.text(subject.label, col, 574, 22, IVORY);
        if (group.size() > 1) {
            c.button("draw_pool_character", "换角色  " + (s.drawCharacter + 1) + "/" + group.size(),
                    1144, 529, 187, 46, false, false);
        }
        g.setColor(accent);
        g.fillRect(63, 609, 1314, 1);
        c.title("联网抽取论文题目", 88, 656, 26, IVORY);
        c.text("确认后使用 ChatGPT 方案。自设领域配比优先。", 89, 691, 17, GOLD);
        if (s.drawing() || s.hasDrawResult()) {
            c.button("draw_view", s.hasDrawResult() ? "查看结果" : "查看进度", 1103, 635, 238, 63, true, true);
        } else if (s.progress.isEmpty()) {
            c.button("draw_1", "单抽", 562, 635, 180, 63, false, true);
            c.button("draw_10", "十连", 760, 635, 180, 63, true, true);
            c.button("draw_30", "三十连", 958, 635, 180, 63, false, true);
            c.button("draw_100", "一百连", 1156, 635, 180, 63, false, true);
        } else c.lines(s.progress, 583, 669, 730, 19, 1, IVORY);
        g.setClip(oldClip);
        g.setColor(accent);
        g.draw(frame);
    }

    private static void arrow(StudioCanvas c, boolean left, Color accent) {
        var g = c.g;
        int x = left ? 39 : 1345;
        String id = left ? "draw_pool_prev" : "draw_pool_next";
        c.area(id, x, 310, 56, 124, false);
        var stroke = g.getStroke();
        g.setStroke(new BasicStroke(5, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(new Color(0x6e03111c, true));
        g.fillRoundRect(x, 310, 56, 124, 12, 12);
        g.setColor(c.hovered(id) ? accent : IVORY);
        int a = x + (left ? 36 : 19), b = x + (left ? 17 : 38);
        g.drawPolyline(new int[]{a,b,a}, new int[]{348,372,396}, 3);
        g.setStroke(stroke);
    }
}
