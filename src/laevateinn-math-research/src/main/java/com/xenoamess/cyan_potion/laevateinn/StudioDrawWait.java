package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioActivityStyle.Tone;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;

import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.StringJoiner;

/** One draw's window-only public output. The game thread owns both the stream and its viewport. */
final class StudioDrawWait {
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0x86501C),
            MUTED = new Color(0x51645B), RULE = new Color(0xC8AB70);
    private static final int LEFT = 108, WIDTH = 810 - LEFT - StudioActivityStyle.GUTTER,
            VISIBLE = 10, PITCH = StudioActivityStyle.PITCH;
    private static final int MAX_ROW = 256;
    private static final long SECOND = 1_000_000_000L;

    private final String target;
    private final boolean recheck;
    private final long start;
    private long second = -1;
    private String timing;
    String progress;
    private Phase phase, lastSearch;
    private Long acceptedAt, heartbeatAt, searchAt, generatingAt, textAt;
    private long lastEvent;
    private boolean received, interruptedText, direct, reconnecting;
    private boolean observing, cancelling, hasDetails;
    private int summaries, notes;
    private View view = View.ALL;
    private long detailRevision;
    private FontMetrics textMetrics, toolMetrics;
    private Transcript timeline = new Transcript();
    private Transcript model = new Transcript();
    private Transcript transcript = new Transcript();

    private enum View { ALL, MODEL, ANSWER }

    StudioDrawWait(int count, long startNanos) {
        this(count, startNanos, false);
    }

    StudioDrawWait(int count, long startNanos, boolean recheck) {
        this.recheck = recheck;
        target = recheck ? "核对本题与前作的关系" : "目标 " + count + " 张  ·  按实际收录揭牌";
        progress = recheck ? "正在准备复核原题" : "正在准备抽卡请求";
        start = startNanos;
    }

    boolean rechecking() { return recheck; }

    boolean observing() { return observing; }

    // The frame clock can repaint new search terms immediately, even within one transport phase.
    long detailRevision() { return detailRevision; }

    /** A single public entry selected by the transport. Never pass raw frames or private reasoning. */
    void detail(String text) {
        if (cancelling || text == null || text.isBlank()) return;
        Tone tone = text.startsWith("检索词") ? Tone.QUERY : text.startsWith("已打开") ? Tone.PAGE
                : text.startsWith("来源") ? Tone.SOURCE : text.startsWith("模型说明  ·  ") ? Tone.NOTE
                : text.startsWith("模型摘要  ·  ") ? Tone.SUMMARY : Tone.INFO;
        String label = tone.label + "  ·  ";
        String payload = text.startsWith(label) ? text.substring(label.length()) : text;
        boolean prose = tone == Tone.SUMMARY || tone == Tone.NOTE;
        // These are complete, sanitized entries. Leave tool arguments, streamed JSON and replay untouched.
        if (prose && (payload.contains("**") || payload.contains("__"))) {
            payload = StudioChatMarkdown.inline(payload).text();
        }
        if (payload.isBlank()) return;
        hasDetails = true;
        if (tone == Tone.SUMMARY) summaries++;
        if (tone == Tone.NOTE) notes++;
        timeline.append(tone, payload, prose ? model : null);
        detailRevision++;
    }

    private void milestone(long instant, Tone tone, String label) {
        timeline.append(tone, clock(Math.max(0, instant - start) / SECOND) + "    " + label, null);
        detailRevision++;
    }

    private Transcript current() {
        return switch (view) {
            case ALL -> timeline;
            case MODEL -> model;
            case ANSWER -> transcript;
        };
    }

    private void resetViews() {
        view = View.ALL;
        model = new Transcript();
        transcript = new Transcript();
        summaries = notes = 0;
        hasDetails = false;
    }

    private void clearPreview() {
        if (!timeline.empty()) detailRevision++;
        resetViews();
        timeline = new Transcript();
    }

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
            case null, default -> hasDetails ? "已收到公开进展"
                    : acceptedAt == null ? null : "服务已受理，等待检索进度";
        };
        if (milestone == null) return progress;
        if (recheck) milestone = "复核原题，" + milestone;
        int request = progress.lastIndexOf(" · 请求");
        return request < 0 ? milestone : milestone + progress.substring(request);
    }

    private void resetActivity() {
        acceptedAt = heartbeatAt = searchAt = generatingAt = textAt = null;
        lastSearch = null;
        received = interruptedText = false;
    }

    private void restartPreview() {
        // Keep interrupted rows and the reading position in the timeline. Both filters start fresh.
        interruptedText |= textAt != null;
        timeline.interrupt(current());
        resetViews();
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
        if (cancelling) return;
        boolean firstPulse = heartbeatAt == null && searchAt == null && textAt == null && !hasDetails;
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
        Phase previous = phase;
        if (next != Phase.HEARTBEAT || phase == null || phase == Phase.CONNECTING || phase == Phase.CONNECTED) {
            phase = next;
        }
        // Repeated heartbeats are liveness only. GENERATING can precede a whitespace-only delta.
        if (next == Phase.HEARTBEAT) {
            if (firstPulse) milestone(nowNanos, Tone.SERVICE, "收到保活信号，服务仍有回应");
        } else if (next == Phase.RETRYING) {
            milestone(nowNanos, Tone.RETRY, "此前接收已中断，片段仅供回看。以下接续本轮请求。");
        } else if (next != Phase.GENERATING && previous != next) {
            Tone tone = next == Phase.SEARCHING || next == Phase.SEARCHED ? Tone.SEARCH : Tone.SERVICE;
            milestone(nowNanos, tone, next == Phase.ACCEPTED ? "服务已受理请求" : stage());
        }
    }

    private String receivedProgress() {
        if (model.empty()) return "已收到公开进展";
        if (summaries == 0) return "已收到模型说明";
        return notes == 0 ? "已收到模型摘要" : "已收到模型摘要和说明";
    }

    String stage() {
        if (cancelling) return "正在结束请求";
        if (hasDetails && textAt == null && (phase == null || phase == Phase.ACCEPTED
                || phase == Phase.HEARTBEAT || phase == Phase.GENERATING)) return receivedProgress();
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
                && searchAt == null && textAt == null && !hasDetails;
    }

    // Heartbeats may include private activity. They never prove that a search ran or text arrived.
    String activityDetail(long now) {
        if (cancelling || phase == Phase.COMPLETED || phase == Phase.STALLED) return "";
        if (phase == Phase.RETRYING) {
            return interruptedText ? "中断片段留在完整实录中，恢复后从头显示本轮正文。"
                    : "等待连接恢复后接收本轮公开正文。";
        }
        if (searchAt == null && textAt == null) {
            if (hasDetails) return receivedProgress();
            if (acceptedAt == null) return "";
            return "受理后已等待 " + clock(Math.max(0, now - acceptedAt) / SECOND) + "  ·  尚无检索进度或公开正文";
        }
        var detail = new StringJoiner("  ·  ");
        if (searchAt != null) {
            detail.add((lastSearch == Phase.SEARCHED ? "检索完成于 " : "检索开始于 ") + age(now, searchAt));
        }
        if (textAt != null) detail.add("上次公开正文 " + age(now, textAt));
        else detail.add(hasDetails ? receivedProgress() : "等待公开正文");
        if (heartbeatAt != null && (textAt == null || heartbeatAt > textAt)
                && (searchAt == null || heartbeatAt > searchAt)) detail.add("上次保活 " + age(now, heartbeatAt));
        return detail.toString();
    }

    private String backgroundAction() { return recheck ? "后台核查" : "后台抽卡"; }

    String backgroundHint(long now) {
        if (cancelling || phase == Phase.COMPLETED || phase == Phase.STALLED) return "";
        String action = backgroundAction();
        return onlyHeartbeats() && now - acceptedAt >= 60 * SECOND
                ? "等候较久，可点「" + action + "」，稍后回思维池查看。"
                : "点「" + action + "」可先去聊天或读论文。";
    }

    /** The worker can spend several frames closing the stream and recording its checkpoint. */
    boolean requestCancel() {
        if (cancelling) return false;
        cancelling = true;
        clearPreview();
        return true;
    }

    void press(String id) {
        switch (id) {
            case "draw_live" -> observing = true;
            case "draw_animation" -> observing = false;
            case "draw_latest" -> current().follow();
            case "draw_events" -> view = View.ALL;
            case "draw_progress" -> view = model.empty() ? View.ALL : View.MODEL;
            case "draw_text" -> view = textAt != null && !transcript.empty() ? View.ANSWER : View.ALL;
            default -> throw new IllegalArgumentException();
        }
    }

    void scroll(double offset) {
        if (!observing || !Double.isFinite(offset) || offset == 0) return;
        current().scroll(offset);
    }

    void seek(double absolute) {
        if (!observing || !Double.isFinite(absolute)) return;
        current().seek(absolute);
    }

    void append(String delta) {
        if (cancelling || delta.isEmpty()) return;
        Long arrived = generatingAt;
        generatingAt = null;
        if (!delta.isBlank()) {
            // A later stage may have replaced GENERATING before the game thread drained the text.
            textAt = arrived == null ? System.nanoTime() : arrived;
        }
        timeline.append(Tone.BODY, delta, transcript);
    }

    /** Breaks are indexed on demand. Opening a hidden log only measures its last screenful of blocks. */
    private static final class Block {
        private final Tone tone;
        private final int timelineIndex;
        private final boolean entry;
        private final StringBuilder text = new StringBuilder();
        private int[] starts = new int[4];
        private int rows, measured, width;

        Block(Tone tone, int timelineIndex, boolean entry) {
            this.tone = tone;
            this.timelineIndex = timelineIndex;
            this.entry = entry;
        }

        boolean full(int next) {
            int length = text.length();
            // Prefer a hard line break. A long unbroken paragraph can also wrap at the block edge.
            return length >= 2048 && (text.charAt(length - 1) == '\n' || length >= 4096 && next != '\n');
        }

        private void add(int start) {
            if (rows == starts.length) starts = Arrays.copyOf(starts, rows * 2);
            starts[rows++] = start;
        }

        Block layout(FontMetrics metrics) {
            for (int i = measured; i < text.length();) {
                int cp = text.codePointAt(i);
                if (i == 0 || text.charAt(i - 1) == '\n') {
                    add(i);
                    width = 0;
                }
                if (cp != '\n') {
                    int advance = metrics.charWidth(cp);
                    if (i > starts[rows - 1] && (width + advance > WIDTH || i - starts[rows - 1] >= MAX_ROW)) {
                        add(i);
                        width = 0;
                    }
                    width += advance;
                }
                i += Character.charCount(cp);
            }
            measured = text.length();
            return this;
        }

        String row(int index) {
            int end = index + 1 == rows ? text.length() : starts[index + 1];
            if (text.charAt(end - 1) == '\n') end--;
            return text.substring(starts[index], end);
        }
    }

    private record Row(int block, int index) {}
    private record Span(long offset, Block block) {}

    private final class Transcript {
        private final ArrayList<Span> blocks = new ArrayList<>();
        private int interruptedBefore;
        private long length;
        private boolean carriage;
        private char high;
        private Row reading; // null follows the latest row
        private double fraction;

        boolean empty() { return blocks.isEmpty(); }

        void interrupt(Transcript active) {
            interruptedBefore = blocks.size();
            if (active != this && active.reading != null) {
                var row = active.reading;
                reading = new Row(active.blocks.get(row.block).block.timelineIndex, row.index);
                fraction = active.fraction;
            }
        }

        // The filtered views share the same text and line breaks, with independent scroll state.
        // Only answer deltas continue the preceding paragraph, even mid-glyph.
        void append(Tone tone, String delta, Transcript filtered) {
            boolean entry = tone != Tone.BODY || empty() || blocks.getLast().block.tone != Tone.BODY;
            Transcript decoder = tone == Tone.BODY ? filtered : this;
            if (tone != Tone.BODY) {
                carriage = false;
                high = 0;
            }
            for (int i = 0; i < delta.length(); i++) {
                char unit = delta.charAt(i);
                if (Character.isHighSurrogate(unit)) {
                    decoder.high = unit;
                    continue;
                }
                int cp = unit;
                if (Character.isLowSurrogate(unit)) {
                    if (decoder.high == 0) continue;
                    cp = Character.toCodePoint(decoder.high, unit);
                }
                decoder.high = 0;
                boolean crlf = decoder.carriage && cp == '\n';
                decoder.carriage = cp == '\r';
                if (crlf) continue;
                if (decoder.carriage || cp == 0x2028 || cp == 0x2029) cp = '\n';
                if (cp != '\t' && cp != '\n' && Character.isISOControl(cp)) continue;
                if (entry || blocks.getLast().block.full(cp)) {
                    Block block = new Block(tone, blocks.size(), entry);
                    blocks.add(new Span(length, block));
                    if (filtered != null) filtered.blocks.add(new Span(filtered.length, block));
                    entry = false;
                }
                Block block = blocks.getLast().block;
                if (cp == '\t') block.text.append("    ");
                else block.text.appendCodePoint(cp);
                length = blocks.getLast().offset + block.text.length();
                if (filtered != null) filtered.length = filtered.blocks.getLast().offset + block.text.length();
            }
        }

        private Block block(int index) {
            Block block = blocks.get(index).block;
            return block.layout(block.tone.model() ? textMetrics : toolMetrics);
        }

        private Row move(Row from, int delta) {
            if (delta <= -length) return new Row(0, 0);
            int page = from.block;
            long row = (long) from.index + delta;
            while (row < 0 && page > 0) row += block(--page).rows;
            while (row >= block(page).rows && page + 1 < blocks.size()) row -= block(page++).rows;
            return new Row(page, Math.clamp(row, 0, block(page).rows - 1));
        }

        private Row bottom() {
            int last = blocks.size() - 1;
            return move(new Row(last, block(last).rows - 1), 1 - VISIBLE);
        }

        private long position(Row row) {
            return blocks.get(row.block).offset + block(row.block).starts[row.index];
        }

        void follow() {
            reading = null;
            fraction = 0;
        }

        void seek(double absolute) {
            if (empty() || textMetrics == null) return;
            long offset = Math.max(0, (long) absolute);
            if (offset >= position(bottom())) {
                follow();
                return;
            }
            // Offsets belong to this filtered view. Skip entire spans without laying them out.
            int low = 0, high = blocks.size();
            while (low + 1 < high) {
                int mid = (low + high) >>> 1;
                if (blocks.get(mid).offset <= offset) low = mid;
                else high = mid;
            }
            Block target = block(low);
            int local = (int) (offset - blocks.get(low).offset);
            int row = Arrays.binarySearch(target.starts, 0, target.rows, local);
            reading = new Row(low, row >= 0 ? row : -row - 2);
            fraction = 0;
        }

        void scroll(double offset) {
            if (empty() || textMetrics == null) return;
            double shift = fraction - offset * 3;
            if (shift >= length) {
                follow();
                return;
            }
            Row bottom = bottom();
            Row target = move(reading == null ? bottom : reading, (int) Math.floor(shift));
            if (position(target) >= position(bottom)) follow();
            else {
                fraction = shift <= -length ? 0 : shift - Math.floor(shift);
                reading = target;
            }
        }

        void paint(StudioCanvas c) {
            int y = 267;
            Row bottom = bottom();
            Row top = reading == null ? bottom : reading;
            if (reading != null) c.button("draw_latest", c.tr("ui.drawWait.scrollBackToTheBottom"), 198, 218, 83, 32, false, true);
            else c.text(c.tr("ui.drawWait.followTheLatestTrends"), 206, 242, 17, GOLD);
            var g = c.g;
            var clip = g.getClip();
            try {
                g.clipRect(86, y - 2, 730, VISIBLE * PITCH + 4);
                int page = top.block, index = top.index;
                for (int i = 0; i < VISIBLE && page < blocks.size(); i++) {
                    Block current = block(page);
                    Tone tone = page < interruptedBefore && current.tone == Tone.BODY
                            ? Tone.INTERRUPTED : current.tone;
                    int line = y + i * PITCH;
                    boolean first = i == 0 || index == 0 && current.entry;
                    StudioActivityStyle.paintStream(c, LEFT, line, tone, first, current.row(index));
                    if (++index == current.rows) {
                        index = 0;
                        page++;
                    }
                }
            } finally {
                g.setClip(clip);
            }
            long end = position(bottom);
            if (end > 0) {
                int track = VISIBLE * PITCH - 20;
                int thumb = Math.max(22, (int) (track * (length - end) / length));
                StudioScrollBar.paint(c, this, 820, y + 8, track, thumb, position(top), end, absolute -> {
                    if (current() != this || !observing) return;
                    // Output can arrive between painting the track and releasing the thumb.
                    if (absolute >= end) follow();
                    else StudioDrawWait.this.seek(absolute);
                });
            }
        }
    }

    void paint(StudioCanvas c, ResearchSession s, long now) {
        c.controls.clear();
        // A wheel event can follow a view switch before the next paint.
        if (textMetrics == null) {
            textMetrics = c.metrics(StudioActivityStyle.MODEL);
            toolMetrics = c.metrics(StudioActivityStyle.TOOL);
        }
        long elapsed = Math.max(0, now - start);
        var g = c.g;
        g.setColor(new Color(18, 10, 6, 104));
        g.fillRoundRect(39, 100, 852, 652, 25, 25);
        g.setPaint(new GradientPaint(35, 90, new Color(0xFFFBEC), 585, 737, new Color(0xF4E5C8)));
        g.fillRoundRect(35, 91, 852, 652, 25, 25);
        g.setColor(RULE);
        g.drawRoundRect(42, 98, 838, 638, 20, 20);
        boolean stalled = phase == Phase.STALLED && !cancelling;
        String heading = recheck ? c.tr("ui.drawWait.originalQuestionReview") : c.tr("ui.drawWait.currentlyDrawingCardsPleaseWait");
        if (cancelling) heading = recheck ? c.tr("ui.drawWait.cancelingTheVerificationProcess") : c.tr("ui.drawWait.theDrawCardsProcessIs");
        else if (stalled) heading = c.tr("ui.drawWait.receivingTimeout");
        c.title(heading, 74, 150, 36, INK);
        if (elapsed / SECOND != second) {
            second = elapsed / SECOND;
            timing = target + c.tr("ui.drawWait.usedUp") + clock(second);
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
        return textAt == null && !cancelling && phase != Phase.COMPLETED && phase != Phase.STALLED;
    }

    String transcriptHeader(long now) {
        if (!model.empty()) {
            var count = new StringJoiner("  ·  ");
            if (summaries > 0) count.add("模型摘要 " + summaries + " 条");
            if (notes > 0) count.add("模型说明 " + notes + " 条");
            return count.toString();
        }
        if (waitingForText() && acceptedAt != null) {
            return "受理后已等待 " + clock(Math.max(0, now - acceptedAt) / SECOND);
        }
        return "模型公开输出";
    }

    String emptyHint() {
        if (cancelling) return "已审核的题卡会保留。";
        return switch (phase) {
            case null -> "请求受理后，这里会显示等待时间。";
            case CONNECTING, CONNECTED -> reconnecting ? "等待接续本轮的公开正文，题卡以本机审核为准。"
                    : "等待服务确认受理后开始计时。";
            case RETRYING -> interruptedText ? "中断片段仅供回看，题卡以本机审核为准。"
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
        var g = c.g;
        g.setColor(new Color(0xFFFCF2));
        g.fillRoundRect(74, 211, 770, 349, 16, 16);
        g.setColor(RULE);
        g.drawRoundRect(74, 211, 770, 349, 16, 16);
        g.drawLine(96, 255, 821, 255);
        c.title(c.tr("ui.drawWait.inspiredRealities"), 96, 243, 23, INK);
        String scope = c.tr("ui.drawWait.fullTranscriptArrangedInThe");
        if (view == View.ANSWER) scope = c.tr("ui.drawWait.thisTextSection");
        else if (!model.empty() || waitingForText() && acceptedAt != null) scope = transcriptHeader(now);
        c.text(scope, 821 - c.width(scope, 17), 242, 17, MUTED);
        if (!model.empty()) {
            boolean active = view == View.MODEL;
            c.button(active ? "draw_events" : "draw_progress", active ? c.tr("ui.drawWait.viewAll") : c.tr("ui.drawWait.modelProgress"),
                    287, 218, 84, 32, active, true);
        }
        if (textAt != null && !transcript.empty()) {
            boolean active = view == View.ANSWER;
            c.button(active ? "draw_events" : "draw_text", active ? c.tr("ui.drawWait.viewAll") : c.tr("ui.drawWait.onlyTheMainText"),
                    377, 218, 70, 32, active, true);
        }
        if (!current().empty()) {
            current().paint(c);
        } else if (cancelling) {
            centered(c, emptyHint(), 408, 20, MUTED);
        } else {
            centered(c, stage(), 362, 21, INK);
            centered(c, emptyHint(), 401, 19, MUTED);
            centered(c, backgroundHint(now), 449, 18, GOLD);
        }
    }

    private void footer(StudioCanvas c, long now) {
        // Both actions that can return to the pool must miss its card and button hitboxes.
        c.g.setColor(RULE);
        c.g.drawLine(74, 636, 178, 636);
        c.g.drawLine(722, 636, 844, 636);
        if (cancelling) {
            c.disabledButton(backgroundAction(), 200, 615, 110, 42);
            c.disabledButton(c.tr("ui.drawWait.canceling"), 420, 615, 104, 42);
        } else {
            c.button("draw_background", backgroundAction(), 200, 615, 110, 42, false, true);
            c.button("cancel", recheck ? c.tr("ui.drawWait.cancelTheVerificationProcess") : c.tr("ui.drawWait.cancelTheDrawCards"), 420, 615, 104, 42, false, true);
        }
        c.button(observing ? "draw_animation" : "draw_live", observing ? c.tr("ui.drawWait.returnTheAnimation") : c.tr("ui.drawWait.inspiredRealities"),
                590, 615, 110, 42, true, true);
        boolean empty = observing && current().empty();
        if (empty) {
            centered(c, c.tr("ui.drawWait.pressEscToReturnTo"), 699, 17, GOLD);
            return;
        }
        String detail = activityDetail(now);
        if (detail.isEmpty()) detail = observing ? c.tr("ui.drawWait.theTopicCardIsBased")
                : c.tr("ui.drawWait.theCardBacksInThe");
        centered(c, detail, 687, 17, MUTED);
        String help = observing ? c.tr("ui.drawWait.useTheScrollWheelTo") : backgroundHint(now);
        centered(c, help + c.tr("ui.drawWait.theRequestThatHasBeen"), 716, 17, GOLD);
    }

    private static void centered(StudioCanvas c, String text, int y, int size, Color color) {
        c.text(text, 459 - c.width(text, size) / 2, y, size, color);
    }
}
