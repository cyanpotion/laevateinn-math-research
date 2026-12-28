package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Read-only local authorization. The displayed page never changes the material being approved. */
final class StudioApprovalPanel {
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0x8A541B),
            MUTED = new Color(0x51645B), RULE = new Color(0xCCB487), ALERT = new Color(0x963F2A);
    private static final int LEFT = 78, WIDTH = 766, TEXT = 18, ROWS = 14;
    private static final int BATCH = 4_096;
    static final String RESEARCH_REMINDER = "请核对账号和材料。复核和格式修正另计请求。";
    private static final Pattern BREAK = Pattern.compile("\\R");

    private record Layout(List<String> notes, List<String> rows) {}

    private final String heading, title, payload;
    private final boolean rebind;
    private final boolean continueChat;
    private Layout content;
    private int page, pages = 1;
    private Thread worker;
    private boolean failed, presented;

    StudioApprovalPanel(String heading, String title, String payload, boolean rebind) {
        this.heading = heading;
        this.title = title;
        this.payload = payload;
        this.rebind = rebind;
        continueChat = rebind && (heading.equals("换号后续聊") || heading.equals("恢复后续聊"));
    }

    void turn(int delta) {
        page = Math.clamp((long) page + delta, 0, pages - 1);
    }

    boolean presented() { return presented; }

    void cancel() {
        if (worker != null) worker.interrupt();
        worker = null;
        presented = false;
    }

    // Only split at complete hard breaks. A chunk ending in a newline has exactly the
    // same rows as it would inside wrap(), including intentional blank paragraphs.
    private static List<String> wrap(FontMetrics metrics, String text) {
        if (text.length() <= BATCH) return StudioTransferPanel.wrap(metrics, text);
        var rows = new ArrayList<String>();
        var breaks = BREAK.matcher(text);
        for (int start = 0; start < text.length();) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            int end = text.length() - start > BATCH && breaks.find(start + BATCH) ? breaks.end() : text.length();
            rows.addAll(StudioTransferPanel.wrap(metrics, text.substring(start, end)));
            start = end;
        }
        return rows;
    }

    private Layout layout(FontMetrics metrics) {
        var titleRows = wrap(metrics, title);
        var body = wrap(metrics, payload);
        int pinned = Math.min(2, titleRows.size());
        if (pinned < titleRows.size()) body.addAll(0, titleRows.subList(pinned, titleRows.size()));
        return new Layout(List.copyOf(titleRows.subList(0, pinned)), body);
    }

    private void prepare(FontMetrics metrics, Consumer<Runnable> onGameThread) {
        if (onGameThread == null || (long) title.length() + payload.length() <= BATCH) {
            content = layout(metrics);
        } else {
            // Only the immutable text and font metrics cross threads. Never draw on the worker.
            worker = Thread.ofVirtual().name("approval-layout").unstarted(() -> {
                try {
                    Layout result = layout(metrics);
                    if (!Thread.currentThread().isInterrupted()) onGameThread.accept(() -> publish(result));
                } catch (CancellationException cancelled) {
                    // Closing the panel already revoked this job's right to publish.
                } catch (RuntimeException failure) {
                    onGameThread.accept(() -> publish(null));
                }
            });
            worker.start();
        }
    }

    private void publish(Layout result) {
        if (worker == null) return; // Cancelled, possibly followed by a new request.
        worker = null;
        content = result;
        failed = result == null;
    }

    void paint(StudioCanvas c) {
        paint(c, null);
    }

    void paint(StudioCanvas c, Consumer<Runnable> onGameThread) {
        c.controls.clear();
        if (content == null && worker == null && !failed) prepare(c.metrics(TEXT), onGameThread);
        List<String> notes = content == null ? List.of() : content.notes();
        List<String> rows = content == null ? List.of() : content.rows();
        pages = Math.max(1, Math.ceilDiv(rows.size(), ROWS));
        var g = c.g;
        g.setColor(new Color(18, 10, 6, 104));
        g.fillRoundRect(39, 100, 852, 652, 25, 25);
        g.setPaint(new GradientPaint(35, 90, new Color(0xFFFBEC), 585, 737, new Color(0xF4E5C8)));
        g.fillRoundRect(35, 91, 852, 652, 25, 25);
        g.setColor(new Color(0xC39A62));
        g.drawRoundRect(42, 98, 838, 638, 20, 20);
        header(c);

        g.setColor(rebind ? new Color(0xF5DDC4) : new Color(0xE1EADB));
        g.fillRoundRect(LEFT, 181, WIDTH, 66, 14, 14);
        if (content == null) {
            c.text(failed ? "无法完整显示材料，请取消后重试。" : "正在本机整理完整预览，尚未发送。按 Esc 可取消。",
                    LEFT + 16, 221, TEXT, failed ? ALERT : INK);
        }
        for (int i = 0; i < notes.size(); i++) {
            c.text(notes.get(i), LEFT + 16, (notes.size() == 1 ? 221 : 208) + i * 25, TEXT, rebind ? ALERT : INK);
        }

        g.setColor(new Color(0xFFFCF2));
        g.fillRoundRect(LEFT, 264, WIDTH, 367, 14, 14);
        g.setColor(RULE);
        g.drawRoundRect(LEFT, 264, WIDTH, 367, 14, 14);
        int start = page * ROWS;
        for (int i = 0; i < ROWS && start + i < rows.size(); i++) {
            c.text(rows.get(start + i), LEFT + 16, 291 + i * 25, TEXT, INK);
        }
        footer(c);
        presented = content != null;
    }

    private void header(StudioCanvas c) {
        c.title(heading, LEFT, 155, 36, INK);
        int badge = LEFT + c.g.getFontMetrics().stringWidth(heading) + 18;
        c.text(rebind ? "再次确认" : "本机预览", badge, 151, 18, rebind ? ALERT : GOLD);

        if (page > 0) c.button("approval_back", "上一页", 432, 121, 108, 44, false, true);
        if (page + 1 < pages) c.button("approval_next", "下一页", 736, 121, 108, 44, false, true);
        String position = failed ? "" : worker != null ? "正在分页…" : (page + 1) + "  /  " + pages;
        int size = 18;
        while (size > 12 && c.width(position, size) > 176) size--;
        int width = c.width(position, size);
        c.text(position, pages == 1 ? LEFT + WIDTH - width : 638 - width / 2, 150, size, MUTED);
    }

    private void footer(StudioCanvas c) {
        // Keep the first approval clear of the desk and queue launch buttons. A repeated
        // click on either approval lands on the other panel's notice, never on an action.
        c.button("approval_cancel", "取消", LEFT, 659, 138, 50, false, true);
        String confirm = continueChat ? "确认续聊" : rebind ? "确认换号并授权" : "确认授权";
        if (content == null) c.disabledButton(confirm, rebind ? 644 : 236, 659, 200, 50);
        else c.button("approval_confirm", confirm, rebind ? 644 : 236, 659, 200, 50, true, true);
        int notice = rebind ? 242 : 468;
        String reminder = continueChat ? "取消后保留草稿和历史，不发送消息。" : rebind ? "取消将保留原账号关联。"
                : switch (heading) {
                    case "委托自动研究", "批量委托" -> RESEARCH_REMINDER;
                    default -> "请核对账号和全部材料。";
                };
        c.text(reminder, notice, 677, 17, MUTED);
        c.text("授权后可能消耗 ChatGPT 方案用量。", notice, 703, 18, rebind ? ALERT : GOLD);
    }
}
