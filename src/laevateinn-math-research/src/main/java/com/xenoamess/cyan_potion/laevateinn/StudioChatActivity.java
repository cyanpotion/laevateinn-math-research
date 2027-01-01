package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.font.FontRenderContext;
import java.awt.geom.RoundRectangle2D;
import java.time.Clock;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Local, read-only view of the public activity for one chat turn. */
final class StudioChatActivity {
    private static final Color INK = new Color(0x153f38), LIGHT = new Color(0xfff9e9),
            MUTE = new Color(0x546c61), GOLD = new Color(0xe4c183), RULE = new Color(0xd8c299),
            WARM = new Color(0x94602a);
    private static final int VISIBLE = 22, STRIDE = StudioActivityStyle.PITCH, LEFT = 170, WIDTH = 640;
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);

    private static final Set<String> PUBLIC = Set.of("已发送", "已读取", "读取附件", "读取范围", "分批读取",
            "读取提示", "读取失败", "检索", "打开网页", "页内查找", "公开摘要", "进度说明",
            "压缩上下文", "重新连接", "完成");
    private static final Pattern TIME = Pattern.compile("(?:[01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9]");
    private static final Pattern LINK = Pattern.compile("(?i)https?://\\S+");
    private static final Pattern PAGES = Pattern.compile(
            "附件 [1-9][0-9]*  ·  (?:缩略索引|提取文字|完整页图|自动读取)  ·  页码 \\[[0-9, ]++]");
    private static final Pattern READ = Pattern.compile(
            "本轮附件 [1-9][0-9]*  ·  第 [1-9][0-9]* 页 / 共 [1-9][0-9]* 页  ·  已提供(?:页图|文字)");

    record Event(String time, String action, String detail) {
        // New tool kinds remain live-only until their public display fields have been reviewed.
        boolean archivable() {
            if (!TIME.matcher(time).matches() || !PUBLIC.contains(action) || !StudioDialogue.safe(detail)) return false;
            if (action.equals("读取附件")) return PAGES.matcher(detail).matches();
            if (action.equals("已读取")) return READ.matcher(detail).matches();
            if (action.equals("打开网页")) return ResponsesClient.publicPage(detail).filter(detail::equals).isPresent();
            var links = LINK.matcher(detail);
            while (links.find()) {
                String address = links.group();
                if (ResponsesClient.publicPage(address).filter(address::equals).isEmpty()) return false;
            }
            return true;
        }

        @Override public String toString() { return "Event[local]"; }
    }

    static final class Log {
        private final Clock clock;
        private final List<Event> events = new ArrayList<>();
        private String summary = "";

        Log() { this(Clock.systemDefaultZone()); }
        Log(Clock clock) { this.clock = clock; }

        static Log restore(List<Event> saved) {
            var log = new Log();
            saved.forEach(log::append);
            return log;
        }

        synchronized List<Event> archive() {
            return events.stream().filter(Event::archivable).toList();
        }

        synchronized void add(String action, String detail) {
            action = Objects.requireNonNullElse(action, "");
            detail = Objects.requireNonNullElse(detail, "");
            if (action.isBlank() && detail.isBlank()) return;
            append(new Event(CLOCK.format(LocalTime.now(clock)), action, detail));
        }

        private void append(Event event) {
            events.add(event);
            String action = event.action(), detail = event.detail();
            summary = detail.isBlank() ? action : action.isBlank() ? detail : action + " · " + detail;
        }

        synchronized String summary() { return summary; }

        private synchronized List<Event> since(int count) {
            return count == events.size() ? List.of() : List.copyOf(events.subList(count, events.size()));
        }
    }

    private record Row(String time, StudioActivityStyle.Block block, int index) { }

    private final List<Row> rows = new ArrayList<>();
    private Log log;
    private FontRenderContext context;
    private int measured, first;
    private boolean follow;

    boolean open() { return log != null; }

    void show(Log log) {
        close();
        this.log = log;
        follow = true;
    }

    void close() {
        log = null;
        rows.clear();
        context = null;
        measured = first = 0;
    }

    void press(String id) {
        if (!open()) return;
        switch (id) {
            case "chat_activity_back" -> close();
            case "chat_activity_latest" -> end();
        }
    }

    private int maximum() { return Math.max(0, rows.size() - VISIBLE); }

    void home() {
        first = 0;
        follow = false;
    }

    void end() {
        first = maximum();
        follow = true;
    }

    void seek(double absolute) {
        if (!open() || !Double.isFinite(absolute)) return;
        first = Math.clamp(Math.round(absolute), 0, maximum());
        follow = first == maximum();
    }

    void scroll(double offset) {
        if (!open() || !Double.isFinite(offset) || offset == 0) return;
        int distance = (int) Math.ceil(Math.abs(offset) * 3);
        first = Math.clamp((long) first + (offset > 0 ? -distance : distance), 0, maximum());
        follow = offset < 0 && first == maximum();
    }

    private void layout(StudioCanvas c) {
        var current = c.g.getFontRenderContext();
        if (!current.equals(context)) {
            context = current;
            rows.clear();
            measured = 0;
        }
        // Past events do not change. Only measure newly arrived text on a live turn.
        for (var event : log.since(measured)) {
            var block = StudioActivityStyle.layout(c, event.action(), event.detail(), WIDTH);
            for (int i = 0; i < block.rows(); i++) rows.add(new Row(event.time(), block, i));
            measured++;
        }
        if (follow) first = maximum();
        else first = Math.min(first, maximum());
    }

    void paint(StudioCanvas c) {
        if (!open()) return;
        layout(c);
        sheet(c);
        var g = c.g;
        if (rows.isEmpty()) c.text(c.tr("ui.chatActivity.thereAreNoActivitiesRecorded"), 70, 181, 20, MUTE);
        int visible = Math.min(VISIBLE, rows.size() - first);
        for (int i = 0; i < visible; i++) {
            var row = rows.get(first + i);
            int top = 154 + i * STRIDE;
            boolean start = row.index() == 0 || i == 0;
            if (start) c.text(row.time(), 154 - c.width(row.time(), 17), top + 20, 17, WARM);
            row.block().paintLine(c, LEFT, top, row.index(), start);
        }
        if (maximum() > 0) {
            int height = VISIBLE * STRIDE;
            int thumb = Math.max(26, height * VISIBLE / rows.size());
            var owner = log;
            StudioScrollBar.paint(c, owner, 822, 151, height, thumb, first, maximum(), absolute -> {
                if (owner == log) seek(absolute);
            });
        }
        g.setColor(RULE);
        g.drawLine(65, 784, 823, 784);
        c.text(follow ? c.tr("ui.chatActivity.automaticallyFollowsTheLatestActivities") : c.tr("ui.chatActivity.stoppedFollowing"), 68, 831, 18, follow ? INK : WARM);
        c.text(c.tr("ui.chatActivity.scrollWithTheWheelUse"), 270, 831, 16, MUTE);
        if (!follow) c.button("chat_activity_latest", c.tr("ui.chatActivity.backToTheLatestVersion"), 688, 804, 136, 44, true, true);
    }

    private void sheet(StudioCanvas c) {
        var g = c.g;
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
        var stroke = g.getStroke();
        g.setStroke(new BasicStroke(2, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.drawOval(62, 56, 42, 42);
        g.drawLine(83, 64, 83, 77);
        g.drawLine(83, 77, 94, 83);
        g.setStroke(stroke);
        c.title(c.tr("ui.chatActivity.thisRoundOfActivities"), 123, 77, 29, LIGHT);
        c.text(c.tr("ui.chatActivity.localTime") + measured + c.tr("ui.chatActivity.oneRecord"), 124, 103, 16, GOLD);
        c.button("chat_activity_back", c.tr("ui.chatActivity.returnToTheConversation"), 688, 55, 136, 44, false, true);
    }
}
