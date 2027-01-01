package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.util.List;
import java.util.function.Consumer;

/** Read-only local authorization. The displayed page never changes the material being approved. */
final class StudioApprovalPanel {
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0x8A541B),
            MUTED = new Color(0x51645B), RULE = new Color(0xCCB487), ALERT = new Color(0x963F2A);
    private static final int LEFT = 78, WIDTH = 766, TEXT = 18, ROWS = 14;
    static final String PORTAL_ACTION = "期刊网站操作";
    static final String RESEARCH_REMINDER = "请核对账号和材料。复核和格式修正另计请求。";
    private static final String SEND_ATTACHMENTS = "确认发送附件";
    static final String USAGE_DATA = "聊天、抽卡、翻译和自动研究会把相关资料发送给 OpenAI，";
    static final String USAGE_COST = "可能消耗 ChatGPT 方案用量或额度。";
    static final String USAGE_REPEAT = "自动研究可能连续发起多次请求，你可以随时暂停。";

    private enum Kind { PREVIEW, REBIND, USAGE }
    private final String heading, title, payload;
    private final Kind kind;
    private final StudioPreviewLayout layout = new StudioPreviewLayout();
    private List<String> notes = List.of();
    private int page, pages = 1;
    private boolean presented;

    StudioApprovalPanel(String heading, String title, String payload, boolean rebind) {
        // Chat also requests an explicit review for ordinary attachments on the current account.
        this(heading, title, payload, rebind && !SEND_ATTACHMENTS.equals(heading) ? Kind.REBIND : Kind.PREVIEW);
    }

    static StudioApprovalPanel usage() {
        return new StudioApprovalPanel("使用 OpenAI 额度", "", "", Kind.USAGE);
    }

    private StudioApprovalPanel(String heading, String title, String payload, Kind kind) {
        this.heading = heading;
        this.title = title;
        this.payload = payload;
        this.kind = kind;
    }

    void turn(int delta) {
        page = Math.clamp((long) page + delta, 0, pages - 1);
    }

    private boolean continuingChat() {
        return kind == Kind.REBIND && (heading.equals("换号后续聊") || heading.equals("恢复后续聊"));
    }

    private boolean chatPreview() {
        return SEND_ATTACHMENTS.equals(heading) || continuingChat();
    }

    private List<String> titleRows(FontMetrics metrics) {
        var rows = layout.notes();
        // Preserve explicit breaks and titles that already continue into the paged body.
        if (!chatPreview() || rows.size() != 2 || !title.equals(rows.getFirst() + rows.getLast())) return rows;
        // Keep the route and usage warning together if possible, otherwise move just the warning.
        String separator = "  ·  ";
        int usage = title.lastIndexOf(separator);
        int route = title.lastIndexOf(separator, usage - 1);
        for (int cut : new int[]{route, usage}) {
            if (cut <= 0 || cut + separator.length() >= title.length()) continue;
            String split = title.substring(0, cut) + "\n" + title.substring(cut + separator.length());
            var fields = StudioTransferPanel.wrap(metrics, split);
            if (fields.size() == 2) return fields;
        }
        return rows;
    }

    private int firstRow(int index, int total) {
        if (index == pages) return total;
        if (!chatPreview()) return index * ROWS;
        // Share wrapped rows evenly so a question's last few characters don't get a page of their own.
        return index * (total / pages) + Math.min(index, total % pages);
    }

    boolean presented() { return presented; }

    void cancel() {
        layout.cancel();
        notes = List.of();
        presented = false;
    }

    void paint(StudioCanvas c) {
        paint(c, null);
    }

    void paint(StudioCanvas c, Consumer<Runnable> onGameThread) {
        c.controls.clear();
        if (kind == Kind.USAGE) {
            paintUsage(c);
            presented = true;
            return;
        }
        boolean rebind = kind == Kind.REBIND;
        var metrics = c.metrics(TEXT);
        layout.prepare(metrics, title, payload, onGameThread);
        if (!presented && layout.ready()) notes = titleRows(metrics);
        var rows = layout.rows();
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
        if (!layout.ready()) {
            c.text(layout.failed() ? c.tr("ui.approvalPanel.unableToDisplayTheMaterials") : c.tr("ui.approvalPanel.theFullPreviewIsCurrently"),
                    LEFT + 16, 221, TEXT, layout.failed() ? ALERT : INK);
        }
        for (int i = 0; i < notes.size(); i++) {
            c.text(notes.get(i), LEFT + 16, (notes.size() == 1 ? 221 : 208) + i * 25, TEXT, rebind ? ALERT : INK);
        }

        g.setColor(new Color(0xFFFCF2));
        g.fillRoundRect(LEFT, 264, WIDTH, 367, 14, 14);
        g.setColor(RULE);
        g.drawRoundRect(LEFT, 264, WIDTH, 367, 14, 14);
        int start = firstRow(page, rows.size());
        int end = firstRow(page + 1, rows.size());
        for (int i = start; i < end; i++) {
            c.text(rows.get(i), LEFT + 16, 291 + (i - start) * 25, TEXT, INK);
        }
        footer(c);
        presented = layout.ready();
    }

    private void paintUsage(StudioCanvas c) {
        var g = c.g;
        g.setColor(new Color(5, 23, 19, 58));
        g.fillRect(0, 0, c.frame.getWidth(), c.frame.getHeight());
        g.setColor(new Color(18, 10, 6, 104));
        g.fillRoundRect(105, 253, 720, 360, 25, 25);
        g.setPaint(new GradientPaint(101, 244, new Color(0xFFFBEC), 730, 604, new Color(0xF4E5C8)));
        g.fillRoundRect(101, 244, 720, 360, 25, 25);
        g.setColor(new Color(0xC39A62));
        g.drawRoundRect(108, 251, 706, 346, 20, 20);

        c.title(c.caption(heading), 145, 315, 36, INK);
        c.text(c.caption(USAGE_DATA), 145, 369, 22, INK);
        c.text(c.caption(USAGE_COST), 145, 405, 22, GOLD);
        c.text(c.caption(USAGE_REPEAT), 145, 459, 22, INK);
        g.setColor(RULE);
        g.drawLine(145, 493, 777, 493);
        c.text(c.tr("ui.approvalPanel.thisFileWillBeReminded"), 145, 549, 18, MUTED);
        c.button("approval_cancel", c.tr("ui.accountInput.cancel"), 481, 516, 136, 50, false, true);
        c.button("approval_confirm", c.tr("ui.approvalPanel.continue"), 633, 516, 144, 50, true, true);
    }

    private void header(StudioCanvas c) {
        c.title(c.caption(heading), LEFT, 155, 36, INK);
        int badge = LEFT + c.g.getFontMetrics().stringWidth(heading) + 18;
        c.text(kind == Kind.REBIND ? c.tr("ui.approvalPanel.reconfirmingOnceMore") : c.tr("ui.approvalPanel.localPreview"), badge, 151, 18, kind == Kind.REBIND ? ALERT : GOLD);

        if (page > 0) c.button("approval_back", c.tr("ui.accounts.prev"), 432, 121, 108, 44, false, true);
        if (page + 1 < pages) c.button("approval_next", c.tr("ui.accounts.next"), 736, 121, 108, 44, false, true);
        String position = layout.failed() ? "" : !layout.ready() ? c.tr("ui.approvalPanel.loadingPages") : (page + 1) + "  /  " + pages;
        int size = 18;
        while (size > 12 && c.width(position, size) > 176) size--;
        int width = c.width(position, size);
        c.text(position, pages == 1 ? LEFT + WIDTH - width : 638 - width / 2, 150, size, MUTED);
    }

    private void footer(StudioCanvas c) {
        // Keep the first approval clear of the desk and queue launch buttons. A repeated
        // click on either approval lands on the other panel's notice, never on an action.
        c.button("approval_cancel", c.tr("ui.accountInput.cancel"), LEFT, 659, 138, 50, false, true);
        boolean portal = PORTAL_ACTION.equals(heading);
        boolean rebind = kind == Kind.REBIND;
        String confirm, reminder;
        if (SEND_ATTACHMENTS.equals(heading)) {
            confirm = c.tr("ui.approvalPanel.confirmSending");
            reminder = c.tr("ui.approvalPanel.cancelToKeepTheDraft");
        } else if (continuingChat()) {
            confirm = c.tr("ui.approvalPanel.confirmToContinueTheConversation");
            reminder = c.tr("ui.approvalPanel.afterCancellationTheDraftAnd");
        } else {
            confirm = portal ? c.tr("ui.approvalPanel.confirmThatThisStepIs") : rebind ? c.tr("ui.approvalPanel.changeTheNumberAndContinue") : c.tr("ui.approvalPanel.confirmAuthorization");
            reminder = rebind ? c.tr("ui.approvalPanel.cancelingWillRetainTheOriginal") : switch (heading) {
                case "委托自动研究", "批量委托" -> RESEARCH_REMINDER;
                default -> c.tr("ui.approvalPanel.pleaseVerifyTheAccountAnd");
            };
        }
        if (!layout.ready()) c.disabledButton(confirm, rebind ? 644 : 236, 659, 200, 50);
        else c.button("approval_confirm", c.caption(confirm), rebind ? 644 : 236, 659, 200, 50, true, true);
        int notice = rebind ? 242 : 468;
        if (portal) {
            c.text(c.tr("ui.approvalPanel.pleaseCheckTheWebsiteContent"), notice, 677, 17, MUTED);
            c.text(c.tr("ui.approvalPanel.afterExecutionTheMaterialsCan"), notice, 703, 18, ALERT);
            return;
        }
        c.text(reminder, notice, 677, 17, MUTED);
        c.text(c.tr("ui.approvalPanel.afterAuthorizationTheUsageOf"), notice, 703, 18, rebind ? ALERT : GOLD);
    }
}
