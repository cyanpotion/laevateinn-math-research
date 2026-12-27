package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;

import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.util.Arrays;
import java.util.Locale;

/** One draw's window-only public output. The game thread owns both the stream and its viewport. */
final class StudioDrawWait {
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0x86501C),
            MUTED = new Color(0x51645B), RULE = new Color(0xC8AB70);
    private static final int TEXT = 19, WIDTH = 708, VISIBLE = 10;
    private static final int BUFFER = 65_536, MAX_ROW = 256;

    private final String target;
    private final long start;
    private long second = -1;
    private String timing;
    String progress = "正在准备抽卡请求";
    private Phase phase;
    private Long acceptedAt;
    private long lastEvent;
    private boolean received;
    private boolean observing, cancelling;
    private final StringBuilder pending = new StringBuilder();
    private final String[] rows = new String[1024];
    private int first, size, width;
    private String tail = "";
    private boolean clipped, carriage;
    private double reading = -1; // Follow the current bottom until the player scrolls up.

    StudioDrawWait(int count, long startNanos) {
        target = "目标 " + count + " 张";
        start = startNanos;
    }

    boolean observing() { return observing; }

    void progress(String text) {
        progress = text;
        if (cancelling) return;
        // A deficit search starts a fresh stream. Keep the earlier transcript for review.
        phase = null;
        acceptedAt = null;
        received = false;
    }

    void activity(Phase next, long nowNanos) {
        // HTTP response headers and the local timeout are not events from the stream.
        if (next == Phase.CONNECTING || next == Phase.CONNECTED) {
            acceptedAt = null;
            received = false;
        } else if (next != Phase.STALLED) {
            if (next == Phase.ACCEPTED && acceptedAt == null) acceptedAt = nowNanos;
            lastEvent = nowNanos;
            received = true;
        }
        if (next != Phase.HEARTBEAT || phase == null || phase == Phase.CONNECTING || phase == Phase.CONNECTED) {
            phase = next;
        }
    }

    private String stage() {
        if (cancelling) return "正在结束本轮请求";
        return switch (phase) {
            case null -> "正在准备本轮请求";
            case CONNECTING -> "正在连接服务";
            case CONNECTED -> "已连接，等待首个事件";
            case ACCEPTED -> "服务已受理本轮请求";
            case SEARCHING -> "正在检索相关资料";
            case SEARCHED -> "本次检索已完成";
            case GENERATING -> "模型正在生成回复";
            case COMPLETED -> "本轮响应已结束";
            case HEARTBEAT -> "正在等待模型回复";
            case STALLED -> "等待服务进展超时";
        };
    }

    String eventAge(long now) {
        if (!received) return "尚未收到服务事件";
        return "最近一次服务事件 · " + Math.max(0, now - lastEvent) / 1_000_000_000L + " 秒前";
    }

    /** The worker can spend several frames closing the stream and recording its checkpoint. */
    boolean requestCancel() {
        if (cancelling) return false;
        cancelling = true;
        return true;
    }

    void press(String id) {
        switch (id) {
            case "draw_live" -> observing = true;
            case "draw_animation" -> observing = false;
            case "draw_latest" -> reading = -1;
            default -> throw new IllegalArgumentException();
        }
    }

    void scroll(double offset) {
        if (!observing || !Double.isFinite(offset) || offset == 0) return;
        int bottom = Math.max(0, size + (tail.isEmpty() ? 0 : 1) - VISIBLE);
        reading = Math.clamp((reading < 0 ? bottom : reading) - offset * 3, 0, bottom);
        if (reading == bottom) reading = -1;
    }

    void append(String delta) {
        if (delta.isEmpty()) return;
        if (size == 0 && tail.isEmpty() && pending.isEmpty() && delta.isBlank()) return;
        // The player can leave the animation running without ever asking for a text layout.
        // Keep a bounded suffix, trimming in chunks rather than shifting on every token.
        if (delta.length() > BUFFER - pending.length()) {
            if (delta.length() >= BUFFER) pending.setLength(0);
            else pending.delete(0, Math.max(BUFFER / 4, pending.length() + delta.length() - BUFFER));
            // A gap in the unlaid text must not join two unrelated fragments.
            Arrays.fill(rows, null);
            first = size = width = 0;
            if (reading >= 0) reading = 0;
            tail = "";
            carriage = false;
            clipped = true;
        }
        pending.append(delta, Math.max(0, delta.length() - BUFFER), delta.length());
        if (Character.isLowSurrogate(pending.charAt(0))) pending.deleteCharAt(0);
    }

    private void finish(StringBuilder line) {
        if (size == rows.length) {
            first = (first + 1) % rows.length;
            size--;
            clipped = true;
            if (reading >= 0) reading = Math.max(0, reading - 1);
        }
        rows[(first + size++) % rows.length] = line.toString();
        line.setLength(0);
        width = 0;
    }

    // Consume only newly arrived characters. A split CRLF or surrogate pair can straddle frames.
    private void layout(FontMetrics metrics) {
        var line = new StringBuilder(tail);
        int i = 0;
        while (i < pending.length()) {
            int cp = pending.codePointAt(i);
            if (i + 1 == pending.length() && Character.isHighSurrogate(pending.charAt(i))) break;
            i += Character.charCount(cp);
            boolean crlf = carriage && cp == '\n';
            carriage = cp == '\r';
            if (crlf) continue;
            if (carriage || cp == '\n' || cp == 0x2028 || cp == 0x2029) {
                finish(line);
                continue;
            }
            if (cp != '\t' && Character.isISOControl(cp)) continue;
            int advance = cp == '\t' ? metrics.charWidth(' ') * 4 : metrics.charWidth(cp);
            // Also bound a line made entirely of zero-width marks.
            if (width + advance > WIDTH || line.length() >= MAX_ROW) finish(line);
            if (cp == '\t') line.append("    ");
            else line.appendCodePoint(cp);
            width += advance;
        }
        pending.delete(0, i);
        tail = line.toString();
    }

    void paint(StudioCanvas c, ResearchSession s, long now) {
        c.controls.clear();
        long elapsed = Math.max(0, now - start);
        var g = c.g;
        g.setColor(new Color(18, 10, 6, 104));
        g.fillRoundRect(39, 100, 852, 652, 25, 25);
        g.setPaint(new GradientPaint(35, 90, new Color(0xFFFBEC), 585, 737, new Color(0xF4E5C8)));
        g.fillRoundRect(35, 91, 852, 652, 25, 25);
        g.setColor(RULE);
        g.drawRoundRect(42, 98, 838, 638, 20, 20);
        boolean stalled = phase == Phase.STALLED && !cancelling;
        c.title(cancelling ? "正在取消抽卡" : stalled ? "本轮接收超时" : "正在抽卡，请稍候", 74, 150, 36, INK);
        if (elapsed / 1_000_000_000L != second) {
            second = elapsed / 1_000_000_000L;
            timing = target + "    ·    已用时 " + clock(second);
        }
        c.text(timing, 844 - c.width(timing, 20), 148, 20, GOLD);
        c.lines(progress, 76, 187, 768, 19, 1, MUTED);
        if (observing) transcript(c, now);
        else StudioDrawAnimation.paint(c, s.cardSkin, elapsed, s.options.reduceRevealMotion());
        Color status = stalled ? new Color(0x923E29) : INK;
        g.setColor(status);
        g.fillOval(77, 581, 10, 10);
        c.text(stage(), 98, 593, 19, status);
        String age = eventAge(now);
        c.text(age, 842 - c.width(age, 17), 592, 17, MUTED);
        footer(c);
    }

    private static String clock(long seconds) {
        String minutes = String.format(Locale.ROOT, "%02d:%02d", seconds / 60 % 60, seconds % 60);
        return seconds < 3600 ? minutes : seconds / 3600 + ":" + minutes;
    }

    private boolean waitingForText() {
        return size == 0 && tail.isEmpty() && !cancelling && phase != Phase.COMPLETED && phase != Phase.STALLED;
    }

    String transcriptHeader(long now) {
        if (waitingForText() && acceptedAt != null) {
            return "本轮受理后已等待 " + clock(Math.max(0, now - acceptedAt) / 1_000_000_000L);
        }
        return clipped ? "仅保留最近的文字" : "模型公开输出";
    }

    String emptyHint() {
        if (cancelling) return "已审核的题卡会保留。";
        return switch (phase) {
            case null -> "本轮请求受理后，这里会显示等待时间。";
            case CONNECTING, CONNECTED -> "等待服务确认受理后开始计时。";
            case HEARTBEAT -> "收到了服务心跳，仍在等待受理确认。";
            case ACCEPTED -> "心跳会更新下方的服务事件时间，等待时间仍从首次受理算起。";
            case SEARCHING, SEARCHED, GENERATING -> "模型公开的回复会在这里逐段显示。";
            case COMPLETED -> "请以审核后收录的题目为准。";
            case STALLED -> "正在关闭连接，已收录的题目会保留。";
        };
    }

    private void transcript(StudioCanvas c, long now) {
        if (!pending.isEmpty()) layout(c.metrics(TEXT));
        var g = c.g;
        g.setColor(new Color(0xFFFCF2));
        g.fillRoundRect(74, 211, 770, 349, 16, 16);
        g.setColor(RULE);
        g.drawRoundRect(74, 211, 770, 349, 16, 16);
        g.drawLine(96, 255, 821, 255);
        c.title("灵感实录", 96, 243, 23, INK);
        String scope = transcriptHeader(now);
        c.text(scope, 821 - c.width(scope, 17), 242, 17, MUTED);
        int count = size + (tail.isEmpty() ? 0 : 1);
        if (count == 0) {
            boolean waiting = waitingForText();
            centered(c, "暂未收到公开文字", waiting ? 350 : 383, 23, INK);
            centered(c, emptyHint(), waiting ? 395 : 426, 18, MUTED);
            if (waiting) centered(c, "点「后台抽卡」可先去聊天或读论文，稍后回到思维池查看。", 451, 18, GOLD);
            return;
        }
        if (reading >= 0) c.button("draw_latest", "回到底部", 210, 218, 139, 32, false, true);
        else c.text("跟随最新", 212, 242, 17, GOLD);
        int top = reading < 0 ? Math.max(0, count - VISIBLE) : (int) reading;
        var clip = g.getClip();
        try {
            g.clipRect(98, 261, WIDTH, 286);
            for (int i = 0; i < VISIBLE && i + top < count; i++) {
                int index = i + top;
                String row = index == size ? tail : rows[(first + index) % rows.length];
                c.text(row, 98, 281 + i * 29, TEXT, INK);
            }
        } finally {
            g.setClip(clip);
        }
        if (count > VISIBLE) {
            int thumb = Math.max(22, 270 * VISIBLE / count);
            g.setColor(new Color(0xE6D9B9));
            g.fillRoundRect(820, 269, 5, 270, 5, 5);
            g.setColor(new Color(0x618577));
            g.fillRoundRect(820, 269 + top * (270 - thumb) / (count - VISIBLE), 5, thumb, 5, 5);
        }
    }

    private void footer(StudioCanvas c) {
        // Both actions that can return to the pool must miss its card and button hitboxes.
        c.g.setColor(RULE);
        c.g.drawLine(74, 636, 178, 636);
        c.g.drawLine(722, 636, 844, 636);
        if (cancelling) {
            c.disabledButton("后台抽卡", 200, 615, 110, 42);
            c.disabledButton("取消中…", 420, 615, 104, 42);
        } else {
            c.button("draw_background", "后台抽卡", 200, 615, 110, 42, false, true);
            c.button("cancel", "取消抽卡", 420, 615, 104, 42, false, true);
        }
        c.button(observing ? "draw_animation" : "draw_live", observing ? "返回动画" : "灵感实录",
                590, 615, 110, 42, true, true);
        if (observing && size == 0 && tail.isEmpty()) {
            centered(c, "按 Esc 返回动画。取消无法撤回已发出的请求。", 699, 17, GOLD);
            return;
        }
        centered(c, observing ? "用滚轮回看，滚到底部恢复跟随。按 Esc 返回动画。"
                : "打开「灵感实录」可查看模型正在输出的文字，题卡以审核结果为准。", 687, 18, MUTED);
        centered(c, (cancelling ? "" : "切到后台后，可以继续聊天或读论文。") + "取消无法撤回已发出的请求。", 716, 17, GOLD);
    }

    private static void centered(StudioCanvas c, String text, int y, int size, Color color) {
        c.text(text, 459 - c.width(text, size) / 2, y, size, color);
    }
}
