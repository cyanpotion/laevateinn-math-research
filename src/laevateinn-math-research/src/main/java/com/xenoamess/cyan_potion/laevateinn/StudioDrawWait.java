package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;

import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.util.Arrays;
import java.util.StringJoiner;

/** One draw's window-only public output. The game thread owns both the stream and its viewport. */
final class StudioDrawWait {
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0x86501C),
            MUTED = new Color(0x51645B), RULE = new Color(0xC8AB70);
    private static final int TEXT = 19, WIDTH = 708, VISIBLE = 10;
    private static final int BUFFER = 65_536, MAX_ROW = 256;
    private static final long SECOND = 1_000_000_000L;

    private final String target;
    private final long start;
    private long second = -1;
    private String timing;
    String progress = "正在准备抽卡请求";
    private Phase phase, lastSearch;
    private Long acceptedAt, heartbeatAt, searchAt, generatingAt, textAt;
    private long lastEvent;
    private boolean received, discardedText, direct, reconnecting;
    private boolean observing, cancelling;
    private final StringBuilder pending = new StringBuilder();
    private final String[] rows = new String[1024];
    private int first, size, width;
    private String tail = "";
    private boolean clipped, carriage;
    private double reading = -1; // Follow the current bottom until the player scrolls up.

    StudioDrawWait(int count, long startNanos) {
        target = "目标 " + count + " 张  ·  按实际收录揭牌";
        start = startNanos;
    }

    boolean observing() { return observing; }

    void progress(String text) {
        // The status label belongs to this request. Only transport events reset its clocks.
        progress = text;
    }

    String status() {
        if (cancelling) return progress;
        // Only report public milestones in the background tray. A heartbeat has no payload or stage.
        Phase visible = phase == Phase.GENERATING && textAt == null ? lastSearch : phase;
        String milestone = switch (visible) {
            case RETRYING -> retryStatus();
            case CONNECTING, CONNECTED -> reconnecting ? stage() : null;
            case SEARCHING -> "正在检索网页";
            case SEARCHED -> "已完成一次网页检索";
            case GENERATING -> "正在接收公开正文";
            case COMPLETED -> "已收到回复，等待审核结果";
            case STALLED -> "等待服务进展超时";
            case null, default -> acceptedAt == null ? null : "服务已受理，等待检索进度";
        };
        if (milestone == null) return progress;
        int request = progress.lastIndexOf(" · 请求");
        return request < 0 ? milestone : milestone + progress.substring(request);
    }

    private void resetActivity() {
        acceptedAt = heartbeatAt = searchAt = generatingAt = textAt = null;
        lastSearch = null;
        received = discardedText = false;
    }

    private void restartPreview() {
        // Both routes replay the answer from the start. Drop the failed attempt even when the player
        // was reading an older row or had never opened the transcript. Keep this turn's clocks.
        discardedText |= textAt != null;
        pending.setLength(0);
        Arrays.fill(rows, null);
        first = size = width = 0;
        tail = "";
        clipped = carriage = false;
        reading = -1;
        heartbeatAt = searchAt = generatingAt = textAt = null;
        lastSearch = null;
    }

    void retry(boolean direct, long nowNanos) {
        this.direct = direct;
        activity(Phase.RETRYING, nowNanos);
    }

    private String retryStatus() {
        return direct ? "直连中断，正在重连，同一轮继续，不补抽" : "Codex 正在重连，同一轮继续，不另开一批";
    }

    void activity(Phase next, long nowNanos) {
        // Establishing the transport and a local timeout are not progress events.
        if (next == Phase.CONNECTING || next == Phase.CONNECTED) {
            if (!reconnecting) resetActivity();
        } else if (next == Phase.RETRYING) {
            reconnecting = true;
            restartPreview();
        } else if (next != Phase.STALLED) {
            if (next != Phase.HEARTBEAT) reconnecting = false;
            switch (next) {
                case ACCEPTED -> {
                    if (acceptedAt == null) acceptedAt = nowNanos;
                }
                case HEARTBEAT -> heartbeatAt = nowNanos;
                case SEARCHING, SEARCHED -> {
                    lastSearch = next;
                    searchAt = nowNanos;
                }
                case GENERATING -> generatingAt = nowNanos;
                default -> { }
            }
            lastEvent = nowNanos;
            received = true;
        }
        if (next != Phase.HEARTBEAT || phase == null || phase == Phase.CONNECTING || phase == Phase.CONNECTED) {
            phase = next;
        }
    }

    String stage() {
        if (cancelling) return "正在结束请求";
        return switch (phase) {
            case null -> "正在准备请求";
            case CONNECTING -> reconnecting ? "正在重新连接，接续本轮请求" : "正在连接服务";
            case CONNECTED -> reconnecting ? "已重新连接，等待本轮回复" : "已连接，等待首个事件";
            case RETRYING -> retryStatus();
            case ACCEPTED -> onlyHeartbeats() ? "已受理 · 保活信号只表示服务有回应" : "请求已启动";
            case SEARCHING -> "网页检索工具正在工作";
            case SEARCHED -> "网页检索工具已完成一次操作";
            case GENERATING -> textAt == null ? "等待公开正文" : "已收到公开正文";
            case COMPLETED -> "响应已结束";
            case HEARTBEAT -> "收到保活信号，等待受理";
            case STALLED -> "等待服务进展超时";
        };
    }

    String eventAge(long now) {
        if (!received) return "尚未收到服务事件";
        return "最近一次服务事件 · " + age(now, lastEvent);
    }

    private static String age(long now, long then) {
        return Math.max(0, now - then) / SECOND + " 秒前";
    }

    private boolean onlyHeartbeats() {
        return acceptedAt != null && heartbeatAt != null && heartbeatAt >= acceptedAt
                && searchAt == null && textAt == null;
    }

    // Heartbeats may include private activity. They never prove that a search ran or text arrived.
    String activityDetail(long now) {
        if (cancelling || phase == Phase.COMPLETED || phase == Phase.STALLED) return "";
        if (phase == Phase.RETRYING) {
            return discardedText ? "已清除重连前的临时文字，恢复后从头显示本轮回复。"
                    : "等待连接恢复后接收本轮公开正文。";
        }
        if (searchAt == null && textAt == null) {
            if (acceptedAt == null) return "";
            return "受理后已等待 " + clock(Math.max(0, now - acceptedAt) / SECOND) + "  ·  尚无检索进度或公开正文";
        }
        var detail = new StringJoiner("  ·  ");
        if (searchAt != null) {
            detail.add((lastSearch == Phase.SEARCHED ? "检索完成于 " : "检索开始于 ") + age(now, searchAt));
        }
        detail.add(textAt == null ? "等待公开正文" : "上次公开正文 " + age(now, textAt));
        if (heartbeatAt != null && (textAt == null || heartbeatAt > textAt)
                && (searchAt == null || heartbeatAt > searchAt)) detail.add("上次保活 " + age(now, heartbeatAt));
        return detail.toString();
    }

    String backgroundHint(long now) {
        if (cancelling || phase == Phase.COMPLETED || phase == Phase.STALLED) return "";
        return onlyHeartbeats() && now - acceptedAt >= 60 * SECOND
                ? "等候较久，可点「后台抽卡」，稍后回思维池查看。"
                : "点「后台抽卡」可先去聊天或读论文。";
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
        Long arrived = generatingAt;
        generatingAt = null;
        // Output may prefix a whitespace-only first delta with the local progress label.
        if (textAt == null && delta.startsWith("\n── ")) {
            String label = "\n── " + progress + " ──\n";
            if (delta.startsWith(label) && delta.substring(label.length()).isBlank()) return;
        }
        if (!delta.isBlank()) {
            // A later stage may have replaced GENERATING before the game thread drained the text.
            textAt = arrived == null ? System.nanoTime() : arrived;
        } else if (size == 0 && tail.isEmpty() && pending.isEmpty()) return;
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
        c.title(cancelling ? "正在取消抽卡" : stalled ? "接收超时" : "正在抽卡，请稍候", 74, 150, 36, INK);
        if (elapsed / SECOND != second) {
            second = elapsed / SECOND;
            timing = target + "    ·    已用时 " + clock(second);
        }
        c.text(timing, 844 - c.width(timing, 20), 148, 20, GOLD);
        c.lines(progress, 76, 187, 768, 19, 1, MUTED);
        if (observing) transcript(c, now);
        else StudioDrawAnimation.paint(c, s.cardSkin, elapsed, s.options.reduceRevealMotion());
        boolean retrying = phase == Phase.RETRYING && !cancelling;
        Color status = stalled ? new Color(0x923E29) : retrying ? GOLD : INK;
        if (retrying && !s.options.reduceRevealMotion()) {
            // A quiet pulse marks the interrupted connection without restarting the card animation.
            int radius = 8 + (int) Math.round(2 * Math.cos(Math.PI * (elapsed % (2 * SECOND)) / SECOND));
            g.setColor(new Color(134, 80, 28, 50));
            g.fillOval(82 - radius, 586 - radius, 2 * radius, 2 * radius);
        }
        g.setColor(status);
        g.fillOval(77, 581, 10, 10);
        c.text(stage(), 98, 593, 19, status);
        String age = eventAge(now);
        c.text(age, 842 - c.width(age, 17), 592, 17, MUTED);
        footer(c, now);
    }

    private static String clock(long seconds) {
        String minutes = twoDigits(seconds / 60 % 60) + ":" + twoDigits(seconds % 60);
        return seconds < 3600 ? minutes : seconds / 3600 + ":" + minutes;
    }

    private static String twoDigits(long value) {
        return value < 10 ? "0" + value : Long.toString(value);
    }

    private boolean waitingForText() {
        return size == 0 && tail.isEmpty() && !cancelling && phase != Phase.COMPLETED && phase != Phase.STALLED;
    }

    String transcriptHeader(long now) {
        if (waitingForText() && acceptedAt != null) {
            return "受理后已等待 " + clock(Math.max(0, now - acceptedAt) / SECOND);
        }
        return clipped ? "仅保留最近的文字" : "模型公开输出";
    }

    String emptyHint() {
        if (cancelling) return "已审核的题卡会保留。";
        return switch (phase) {
            case null -> "请求受理后，这里会显示等待时间。";
            case CONNECTING, CONNECTED -> reconnecting ? "等待接续本轮的公开正文，题卡以本机审核为准。"
                    : "等待服务确认受理后开始计时。";
            case RETRYING -> discardedText ? "已清除重连前的临时文字，题卡以本机审核为准。"
                    : "正在重连，恢复后会在这里显示本轮公开文字。";
            case HEARTBEAT -> "收到服务保活信号，仍在等待受理确认。";
            case ACCEPTED -> onlyHeartbeats() ? "受理后只收到保活信号，尚未收到网页检索进度。"
                    : "正在等待网页检索进度或公开正文。";
            case SEARCHING -> "网页检索工具已启动，正在等待检索结果。";
            case SEARCHED -> "已收到一次检索操作的完成信号，正在等待公开正文。";
            case GENERATING -> "模型公开的回复会在这里逐段显示。";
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
            centered(c, discardedText && waiting ? "等待重新接收本轮正文" : "暂未收到公开文字",
                    waiting ? 350 : 383, 23, INK);
            centered(c, emptyHint(), waiting ? 395 : 426, 18, MUTED);
            if (waiting) centered(c, backgroundHint(now), 451, 18, GOLD);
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

    private void footer(StudioCanvas c, long now) {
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
        boolean empty = observing && size == 0 && tail.isEmpty();
        if (empty && searchAt == null) {
            centered(c, "按 Esc 返回动画。取消无法撤回已发出的请求。", 699, 17, GOLD);
            return;
        }
        String detail = activityDetail(now);
        if (detail.isEmpty()) detail = observing ? "题卡以本机审核结果为准。"
                : "动画中的牌背仅作示意。打开「灵感实录」可查看公开文字。";
        centered(c, detail, 687, 17, MUTED);
        String help = observing ? (empty ? "" : "用滚轮回看，滚到底部恢复跟随。") + "按 Esc 返回动画。" : backgroundHint(now);
        centered(c, help + "取消无法撤回已发出的请求。", 716, 17, GOLD);
    }

    private static void centered(StudioCanvas c, String text, int y, int size, Color color) {
        c.text(text, 459 - c.width(text, size) / 2, y, size, color);
    }
}
