package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.workflow.ResearchRun;

import java.awt.Color;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextLayout;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Shared presentation of already public activity. The original messages remain in their logs. */
final class StudioActivityStyle {
    static final int PITCH = 28, GUTTER = 83, MODEL = 20, TOOL = 16;
    private static final Color INK = new Color(0x123f36), MUTED = new Color(0x52665c),
            LIGHT = new Color(0xfffbed), WARNING = new Color(0x8b3c27);

    private StudioActivityStyle() {}

    private static final Pattern PROOF = Pattern.compile("本机核验第 ([0-9]+) 版的 ([0-9]+) 项数学结论");
    private static final Pattern REUSED = Pattern.compile("沿用第 ([0-9]+) 版核验记录，正在独立复核全文和证明");
    private static final Pattern CARRIED = Pattern.compile("已沿用 ([0-9]+) 份本机资料登记，新稿引用将重新核对。");
    private static final Pattern REPAIR = Pattern.compile("正在修正交付格式 ([0-9]+) / ([0-9]+)");

    static String round(StudioCanvas c, ResearchRun run, String activity) {
        if (!c.language.english()) return activity;
        String detail = StudioResearch.currentActivity(run, activity);
        if (detail.isEmpty()) return c.caption(activity);
        return c.format("deskLog.round", "step", c.format("deskLog.step", "step", run.step()),
                "group", run.group(), "round", run.used() + 1) + " · " + progress(c.language, detail);
    }

    // These are local pilot messages. Keep the contents of model notes, tool arguments and searches verbatim.
    static String progress(StudioLanguage language, String text) {
        if (!language.english()) return text;
        var proof = PROOF.matcher(text);
        if (proof.matches()) return language.texts().format("deskLog.proof", "edition", proof.group(1), "count", proof.group(2));
        var reused = REUSED.matcher(text);
        if (reused.matches()) return language.texts().format("deskLog.reused", "edition", reused.group(1));
        var carried = CARRIED.matcher(text);
        if (carried.matches()) return language.texts().format("deskLog.carried", "count", carried.group(1));
        var repair = REPAIR.matcher(text);
        if (repair.matches()) return language.texts().format("deskLog.formatRepair", "attempt", repair.group(1), "limit", repair.group(2));
        return language.caption(text);
    }

    enum Tone {
        SERVICE("服务", 0xe6ecf0),
        SEARCH("检索工具", 0xd8ede6),
        QUERY("检索词", 0xdbedf2),
        PAGE("已打开", 0xe0e9fc),
        SOURCE("来源", 0xe2e8f2),
        NOTE("模型说明", 0x20594f),
        SUMMARY("模型摘要", 0x34675b),
        INFO("进展", 0xede7d7),
        BODY("正文", 0x143e37),
        INTERRUPTED("已中断", 0xf6e3d5),
        RETRY("重连", 0xfbddd3);

        final String label;
        private final Color tint;

        Tone(String label, int tint) {
            this.label = label;
            this.tint = new Color(tint);
        }

        boolean model() { return this == SUMMARY || this == NOTE || this == BODY; }
        int size() { return model() || this == INTERRUPTED ? MODEL : TOOL; }
        Color ink() { return model() ? INK : this == INTERRUPTED || this == RETRY ? WARNING : MUTED; }
    }

    private static Tone tone(String action) {
        return switch (action) {
            case "公开摘要", "模型摘要" -> Tone.SUMMARY;
            case "进度说明", "模型说明" -> Tone.NOTE;
            case "检索", "检索词", "页内查找" -> Tone.QUERY;
            case "打开网页", "已打开" -> Tone.PAGE;
            case "来源" -> Tone.SOURCE;
            case "网页工具", "检索工具", "独立复核" -> Tone.SEARCH;
            case "重新连接" -> Tone.RETRY;
            case "服务", "已发送", "完成", "Codex" -> Tone.SERVICE;
            case "工作区", "读取附件", "读取提示", "读取失败", "读取范围", "分批读取", "压缩上下文", "会话状态" -> Tone.SERVICE;
            default -> Tone.INFO;
        };
    }

    /** A research callback joins the action and its public detail with the first separator. */
    static Block layout(StudioCanvas c, String text, int width) {
        int split = text.indexOf(" · ");
        if (split > 0 && split <= 5) {
            String action = text.substring(0, split);
            if (tone(action) != Tone.INFO) return layout(c, action, text.substring(split + 3), width);
        }
        return layout(c, "", progress(c.language, text), width);
    }

    /** Translate only the local label. Never look up the text or model ID following the separator. */
    static String codexDetail(StudioLanguage language, String detail) {
        int split = detail.indexOf(" · ");
        return split < 0 ? language.caption(detail)
                : language.caption(detail.substring(0, split)) + detail.substring(split);
    }

    static Block layout(StudioCanvas c, String action, String detail, int width) {
        if ("Codex".equals(action)) detail = codexDetail(c.language, detail);
        Tone tone = tone(action);
        if ("压缩上下文".equals(action) && c.language.english()) {
            action = "Codex";
            if ("开始".equals(detail)) detail = c.tr("codex.history.compact.start");
            else if ("结束".equals(detail)) detail = c.tr("codex.history.compact.finish");
        }
        String label = tone.model() ? tone.label : action;
        if (action.isBlank() || action.length() > 5 || action.contains("\n") || c.width(action, 13) > 68) {
            label = tone.label;
            if (!action.isBlank()) detail = detail.isEmpty() ? action : action + " · " + detail;
        }
        if ("会话状态".equals(action)) {
            label = c.caption(label);
            detail = c.caption(detail);
        }
        return new Block(c, tone, label, detail, Math.max(1, width - GUTTER));
    }

    static final class Block {
        private final Tone tone;
        private final String label;
        private final List<TextLayout> lines = new ArrayList<>();

        private Block(StudioCanvas c, Tone tone, String label, String text, int width) {
            this.tone = tone;
            this.label = label;
            var font = c.metrics(tone.size()).getFont();
            var context = c.g.getFontRenderContext();
            for (String line : text.replace("\t", "    ").split("\\R", -1)) {
                if (line.isEmpty()) {
                    lines.add(null);
                    continue;
                }
                var chars = StudioCard.styled(font, line).getIterator();
                var measure = new LineBreakMeasurer(chars, BreakIterator.getLineInstance(Locale.CHINESE), context);
                while (measure.getPosition() < chars.getEndIndex()) {
                    lines.add(StudioMessageView.questionLine(line, measure, width));
                }
            }
        }

        boolean model() { return tone.model(); }
        int rows() { return lines.size(); }
        int height() { return rows() * PITCH; }

        void paint(StudioCanvas c, int x, int y) {
            var clip = c.g.getClipBounds();
            int first = clip == null ? 0 : Math.max(0, (clip.y - y) / PITCH);
            for (int i = first; i < rows(); i++) {
                int top = y + i * PITCH;
                if (clip != null && top >= clip.y + clip.height) break;
                paintLine(c, x, top, i, i == first);
            }
        }

        void paintLine(StudioCanvas c, int x, int top, int index, boolean first) {
            if (first) badge(c, x, top, tone, label);
            var line = lines.get(index);
            if (line != null) {
                c.g.setColor(tone.ink());
                line.draw(c.g, x + GUTTER, top + 20);
            }
        }
    }

    /** The draw transcript already has incremental line breaks shared with its filtered views. */
    static void paintStream(StudioCanvas c, int x, int top, Tone tone, boolean first, String line) {
        if (first) badge(c, x, top, tone, tone.label);
        c.text(line, x + GUTTER, top + 20, tone.size(), tone.ink());
    }

    private static void badge(StudioCanvas c, int x, int top, Tone tone, String label) {
        int size = tone.model() ? 15 : 13;
        if (tone != Tone.INFO || label.equals(Tone.INFO.label)) label = c.caption(label);
        if (c.width(label, size) > 69) {
            size = 12;
            label = c.fitLabel(label, size, 69);
        }
        c.g.setColor(tone.tint);
        c.g.fillRoundRect(x, top + 2, 73, 23, 9, 9);
        c.text(label, x + (73 - c.width(label, size)) / 2, top + 19, size, tone.model() ? LIGHT : tone.ink());
    }
}
