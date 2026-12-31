package com.xenoamess.cyan_potion.laevateinn;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

import static com.xenoamess.cyan_potion.laevateinn.StudioChatHistoryKeys.PAGE_SIZE;

/** The notebook sits clear of the portrait. Message scrolling never moves the composer. */
final class StudioChatPage {
    private static final Color INK = new Color(0x153f38), LIGHT = new Color(0xfff9e9),
            MUTE = new Color(0x546c61), GOLD = new Color(0xe4c183), RULE = new Color(0xd8c299),
            WARM = new Color(0x94602a), MINT = new Color(0xdce9df);
    private static final int HEADER_BUTTON_Y = 45;
    static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault());
    private final StudioCanvas c;
    private final Graphics2D g;
    private final StudioChat chat;
    private final String hover;

    private StudioChatPage(StudioCanvas c, StudioChat chat, String hover) {
        this.c = c;
        g = c.g;
        this.chat = chat;
        this.hover = hover;
    }

    static void paint(StudioCanvas c, ResearchSession s, StudioChat chat, String hover) {
        var page = new StudioChatPage(c, chat, hover);
        page.sheet();
        if (chat.attachments().open()) page.attachments();
        else if (chat.history) page.history();
        else {
            if (chat.dialogue.turns().isEmpty() && chat.question.isEmpty()) page.welcome();
            else chat.transcript.paint(c, chat.dialogue.turns(), chat.question, chat.partial.toString(),
                    chat.busy(), hover, new StudioChatTranscript.Details(chat.dialogue::sources, chat.dialogue::searched,
                            chat.dialogue::times, i -> !chat.activitySummary(i).isBlank(), chat.readingProgress()));
            page.composer(s);
        }
        if (chat.anyBusy() || s.advisor.signedIn() || chat.dialogue.hasPrivateContent()) {
            c.controls.replaceAll(button -> new StudioCanvas.Control(button.id(), button.x(), button.y(),
                    button.w(), button.h(), true));
        }
    }

    private void sheet() {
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
        g.drawOval(59, 53, 48, 48);
        star(83, 77, 16);
        star(97, 63, 5);
        c.title("莱雯婷", 123, 77, 29, LIGHT);
        g.setColor(GOLD);
        g.setFont(new Font("Serif", Font.ITALIC, 17));
        g.drawString("Lævateinn", 124, 102);
        var attachments = chat.attachments();
        if (attachments.open()) {
            g.drawLine(258, 53, 258, 102);
            c.title("聊天附件", 285, 88, 28, LIGHT);
            String status = (attachments.busy() ? "正在读取…  ·  " : "") + "已选 " + attachments.count() + " 项";
            c.text(status, 812 - c.width(status, 19), 85, 19, GOLD);
            return;
        }
        if (!chat.history) {
            String mode = chat.dialogue.temporary() ? "临时对话" : "本机保存";
            if (!chat.busy() && chat.dialogue.turns().isEmpty()) {
                chip("chat_temporary", mode, 256, HEADER_BUTTON_Y, 106, 44, true, true);
            } else c.text(mode, 309 - c.width(mode, 20) / 2, 74, 20, GOLD);
        }
        chip("chat_history", chat.history ? "回到对话" : "历史对话", 488, HEADER_BUTTON_Y, 106, 44, true, false);
        chip("chat_new", "＋ 新对话", 604, HEADER_BUTTON_Y, 119, 44, true, false);
        chip("chat_close", "收起", 733, HEADER_BUTTON_Y, 93, 44, true, false);
    }

    private void star(int x, int y, int r) {
        int m = Math.max(1, r / 4);
        g.fill(new Polygon(new int[]{x,x+m,x+r,x+m,x,x-m,x-r,x-m},
                new int[]{y-r,y-m,y,y+m,y+r,y+m,y,y-m}, 8));
    }

    private void chip(String id, String label, int x, int y, int w, int h, boolean dark, boolean local) {
        c.area(id, x, y, w, h, local);
        boolean hot = id.equals(hover);
        g.setColor(dark ? new Color(255, 255, 240, hot ? 50 : 13) : hot ? MINT : LIGHT);
        g.fillRoundRect(x, y, w, h, 20, 20);
        g.setColor(dark ? new Color(239, 221, 177, hot ? 245 : 135) : RULE);
        g.drawRoundRect(x, y, w, h, 20, 20);
        int size = h >= 42 ? 20 : 17;
        while (size > 12 && c.width(label, size) > w - 12) size--;
        c.text(label, x + (w - c.width(label, size)) / 2, y + h / 2 + size * 3 / 8,
                size, dark ? LIGHT : INK);
    }

    private void emblem(int y) {
        var mark = (Graphics2D) g.create();
        try {
            mark.translate(444, y);
            mark.setColor(new Color(0xefe4c9));
            mark.fillOval(-49, -49, 98, 98);
            mark.setStroke(new BasicStroke(1.5f));
            mark.setColor(new Color(0xb18546));
            for (int i = 0; i < 3; i++) {
                mark.rotate(Math.PI / 3);
                mark.draw(new Ellipse2D.Double(-73, -26, 146, 52));
            }
        } finally {
            mark.dispose();
        }
        g.setColor(INK);
        star(444, y, 23);
        g.setColor(WARM);
        star(520, y - 35, 9);
        star(359, y + 16, 6);
    }

    private void welcome() {
        var examples = chat.examples();
        boolean reading = examples.size() > 2;
        emblem(reading ? 214 : 252);
        String greeting = switch (chat.attachments().origin()) {
            case TOPIC -> "我们从题目的哪一步聊起？";
            case MANUSCRIPT -> "这版论文，想先看哪里？";
            case IMPORTED -> "想怎么读这份 PDF？";
            default -> reading ? "想从附件的哪一部分聊起？" : "今天，我们从哪里开始？";
        };
        c.title(greeting, 444 - greeting.length() * 17, reading ? 315 : 370, 34, INK);
        String sub = reading ? "点选后可修改问题，确认发送后才会交给模型。" : "写下一个猜想，或是刚才没想通的那一步。";
        c.text(sub, 444 - c.width(sub, 20) / 2, reading ? 354 : 413, 20, MUTE);
        for (int i = 0; i < examples.size(); i++) {
            int y = (reading ? 388 : 463) + i * 70;
            String id = "chat_example_" + i;
            c.area(id, 150, y, 588, 56, true);
            g.setColor(hover.equals(id) ? MINT : LIGHT);
            g.fillRoundRect(150, y, 588, 56, 23, 23);
            g.setColor(RULE);
            g.drawRoundRect(150, y, 588, 56, 23, 23);
            g.setColor(WARM);
            star(180, y + 28, 8);
            if (reading) {
                String mode = switch (i) {
                    case 0 -> "直观解释";
                    case 1 -> "逐步推导";
                    default -> "梳理要点";
                };
                c.text(mode, 202, y + 35, 20, WARM);
                g.setColor(RULE);
                g.drawLine(298, y + 16, 298, y + 40);
                StudioPool.excerpt(g, examples.get(i), 314, y + 35, 366, 18, 1, INK, true);
            } else StudioPool.excerpt(g, examples.get(i), 202, y + 36, 480, 20, 1, INK, true);
            c.text("↗", 693, y + 35, 23, MUTE);
        }
        String storage = chat.dialogue.temporary()
                ? "临时对话和草稿只保留到退出游戏。点「临时对话」可改为本机保存。"
                : "本机保存已完成的问答和公开活动，退出时清除草稿。点「本机保存」可改为临时对话。";
        c.text(storage, 444 - c.width(storage, 17) / 2, 624, 17, WARM);
    }

    private void attachments() {
        var files = chat.attachments();
        boolean shelf = files.shelf(), busy = files.busy();
        attachmentTab("chat_selected", "已选附件", 75, !shelf, busy);
        attachmentTab("chat_shelf", "论文书架", 227, shelf, busy);
        if (busy) c.disabledButton("正在读取…", 604, 153, 207, 48);
        else c.button("chat_files", "＋ 选择本机文件", 604, 153, 207, 48, true, true);
        c.text(shelf ? "勾选论文后点「完成」。翻页时会保留选择。"
                : "本机文件可多选，按添加顺序排列。同名文件可按短号核对，移除不会删除原件。", 80, 239, 18, MUTE);
        var rows = files.rows();
        if (rows.isEmpty()) {
            emblem(395);
            String title = busy ? "正在读取附件…" : shelf ? "书架里暂无论文" : "还没选择附件";
            c.title(title, 444 - title.length() * 15, 508, 30, INK);
            String hint = busy ? "读完就会显示在这里。" : shelf ? "也可以从本机选择文件。" : "从本机添加文件，或到论文书架勾选。";
            c.text(hint, 444 - c.width(hint, 19) / 2, 550, 19, MUTE);
        }
        for (int row = 0; row < rows.size(); row++) {
            attachmentRow(row, rows.get(row), shelf, shelf && files.checked(row), busy);
        }
        if (files.pages() > 1) {
            int page = files.page();
            if (!busy && page > 0) chip("chat_attach_prev", "上一页", 251, 673, 91, 38, false, true);
            String counter = (page + 1) + " / " + files.pages();
            c.text(counter, 444 - c.width(counter, 16) / 2, 698, 16, MUTE);
            if (!busy && page + 1 < files.pages()) chip("chat_attach_next", "下一页", 546, 673, 91, 38, false, true);
        }
        StudioPool.excerpt(g, files.notice(), 80, 731, 732, 16, 2, WARM, false);
        g.setColor(RULE);
        g.drawLine(77, 766, 811, 766);
        c.text("本机仅在本次运行期间保留附件，退出游戏后需重新选择。", 80, 802, 18, INK);
        c.text("发送后，模型可以读取所选附件的内容和页面。", 80, 836, 18, MUTE);
        // A second click on Done must miss both the send button and the attachment entry.
        c.button("chat_attach_done", "完成", 697, 790, 114, 52, false, true);
    }

    private void attachmentTab(String id, String label, int x, boolean active, boolean busy) {
        if (active) {
            g.setColor(INK);
            g.fillRoundRect(x, 153, 140, 48, 20, 20);
            c.text(label, x + (140 - c.width(label, 20)) / 2, 184, 20, LIGHT);
        } else if (busy) c.disabledButton(label, x, 153, 140, 48);
        else chip(id, label, x, 153, 140, 48, false, true);
    }

    private void attachmentRow(int row, String title, boolean shelf, boolean checked, boolean busy) {
        String id = "chat_attach_" + row;
        int y = 259 + row * 67;
        boolean hot = !busy && id.equals(hover);
        g.setColor(checked ? MINT : hot ? Color.WHITE : LIGHT);
        g.fillRoundRect(75, y, 736, 57, 18, 18);
        g.setColor(hot ? INK : checked ? MUTE : RULE);
        g.drawRoundRect(75, y, 736, 57, 18, 18);
        if (shelf) {
            if (!busy) c.area(id, 75, y, 736, 57, true);
            g.setColor(INK);
            if (checked) {
                g.fillRoundRect(95, y + 17, 23, 23, 7, 7);
                g.setColor(LIGHT);
                var stroke = g.getStroke();
                g.setStroke(new BasicStroke(2.5f));
                g.drawPolyline(new int[]{100, 105, 114}, new int[]{y + 28, y + 33, y + 23}, 3);
                g.setStroke(stroke);
            } else g.drawRoundRect(95, y + 17, 23, 23, 7, 7);
            String action = checked ? "已勾选" : "勾选";
            c.text(action, 777 - c.width(action, 17), y + 35, 17, checked ? INK : MUTE);
        } else {
            g.setColor(WARM);
            star(106, y + 29, 9);
            if (busy) c.disabledButton("移除", 715, y + 10, 80, 37);
            else chip(id, "移除", 715, y + 10, 80, 37, false, true);
        }
        StudioPool.excerpt(g, title, 137, y + 36, 559, 19, 1, INK, true);
    }

    private void history() {
        c.title("历史对话", 80, 194, 29, INK);
        String notice = chat.storageNotice();
        c.text(notice.isEmpty() ? "本机保存已完成的问答和公开活动。临时对话和草稿只保留到退出游戏。" : notice,
                80, 842, 18, WARM);
        var rows = chat.dialogue.threads();
        if (rows.isEmpty()) {
            emblem(350);
            String title = "还没有历史对话";
            c.title(title, 444 - title.length() * 15, 468, 30, INK);
            String hint = "写下草稿或聊过一轮后，对话会显示在这里。";
            c.text(hint, 444 - c.width(hint, 20) / 2, 515, 20, MUTE);
            String back = "点「回到对话」或按 Esc 开始聊天。";
            c.text(back, 444 - c.width(back, 18) / 2, 558, 18, WARM);
            return;
        }
        c.text("共 " + rows.size() + " 段  ·  本机时间", 223, 192, 17, MUTE);
        int current = chat.dialogue.current();
        int focus = chat.historyKeys.index(rows, current);
        int page = focus / PAGE_SIZE;
        int pages = Math.ceilDiv(rows.size(), PAGE_SIZE);
        if (pages > 1) {
            if (page > 0) chip("chat_history_prev", "上一页", 460, 162, 80, 38, false, true);
            String counter = (page + 1) + " / " + pages;
            c.text(counter, 635 - c.width(counter, 16) / 2, 188, 16, MUTE);
            if (page + 1 < pages) chip("chat_history_next", "下一页", 731, 162, 80, 38, false, true);
        }
        int start = page * PAGE_SIZE;
        int badge = Math.max(34, c.width(Integer.toString(rows.size()), 16) + 14);
        int x = 107 + badge;
        for (int i = start; i < rows.size() && i - start < PAGE_SIZE; i++) {
            var item = rows.get(i);
            String id = "chat_pick_" + item.id();
            int y = 226 + (i - start) * 61;
            boolean selected = item.id() == current;
            c.area(id, 73, y, 738, 54, false);
            g.setColor(selected ? MINT : hover.equals(id) ? Color.WHITE : LIGHT);
            g.fillRoundRect(73, y, 738, 54, 18, 18);
            if (i == focus) {
                var stroke = g.getStroke();
                g.setStroke(new BasicStroke(2));
                g.setColor(WARM);
                g.drawRoundRect(74, y + 1, 736, 52, 18, 18);
                g.setStroke(stroke);
            }
            g.setColor(selected ? INK : new Color(0xF3E8CE));
            String number = (i < 9 ? "0" : "") + (i + 1);
            g.fillRoundRect(88, y + 10, badge, 34, 34, 34);
            c.text(number, 88 + (badge - c.width(number, 16)) / 2, y + 33, 16, selected ? LIGHT : WARM);
            boolean running = chat.dialogue.running(item.id());
            boolean badgeVisible = running || chat.interrupted(item.id());
            StudioPool.excerpt(g, item.title(), x, y + 23, (badgeVisible ? 629 : 711) - x, 19, 1, INK, true);
            if (badgeVisible) {
                g.setColor(running ? INK : WARM);
                g.fillRoundRect(641, y + 5, 78, 23, 18, 18);
                g.setColor(GOLD);
                g.fillOval(651, y + 13, 7, 7);
                c.text(running ? "运行中" : "已中断", 664, y + 22, 15, LIGHT);
            }
            c.text("开始   " + CLOCK.format(item.startedAt()), x, y + 45, 15, MUTE);
            c.text("最近   " + CLOCK.format(item.updatedAt()), x + 244, y + 45, 15, MUTE);
            if (selected) c.text("当前", 756, y + 23, 17, INK);
            String mode = item.temporary() ? "临时对话" : item.draftOnly() ? "草稿仅本次" : "本机保存";
            c.text(mode, 790 - c.width(mode, 15), y + 45, 15, WARM);
        }
        if (chat.dialogue.running(rows.get(focus).id())) {
            c.text("这段对话正在运行，可以打开查看。回复结束后才能删除。", 80, 757, 19, MUTE);
        } else if (!chat.historyKeys.canDelete(chat.dialogue)) {
            c.text("选择一段对话即可继续。只有当前对话可以删除。", 80, 757, 19, MUTE);
        } else if (chat.confirm) {
            // Keep confirmation clear of both the initial click and the send button that reappears.
            chip("chat_delete", "确认删除", 80, 727, 193, 46, false, true);
            c.text("将删除第 " + (focus + 1) + " 段对话和其中的草稿。", 301, 757, 19, MUTE);
        } else {
            c.text("选择一段对话，接着上次的内容聊。", 80, 757, 19, MUTE);
            chip("chat_delete", "删除当前对话", 613, 727, 193, 46, false, true);
        }
        c.text("↑ ↓ 选择    滚轮或 PgUp / PgDn 翻页    Home / End 首尾    Enter 打开    Esc 返回", 80, 807, 18, MUTE);
    }

    private void searchMode(boolean enabled) {
        if (chat.busy()) {
            String status = chat.searching ? "正在搜索公开资料…" : enabled ? "本轮自动搜索" : "本轮关闭搜索";
            c.text(status, 244, 671, 17, chat.searching ? WARM : INK);
            return;
        }
        c.area("chat_search", 240, 647, 156, 36, true);
        boolean hot = hover.equals("chat_search");
        g.setColor(enabled ? MINT : LIGHT);
        g.fillRoundRect(240, 647, 156, 36, 20, 20);
        g.setColor(hot ? INK : enabled ? new Color(0x98ab96) : RULE);
        g.drawRoundRect(240, 647, 156, 36, 20, 20);
        c.text("自动搜索", 252, 671, 17, INK);
        g.setColor(enabled ? INK : MUTE);
        g.fillRoundRect(333, 654, 50, 22, 22, 22);
        g.setColor(LIGHT);
        g.fillOval(enabled ? 363 : 335, 656, 18, 18);
        c.text(enabled ? "开" : "关", enabled ? 341 : 361, 670, 14, LIGHT);
    }

    private void composerNotice(boolean autoSearch, int width) {
        var files = chat.attachments();
        String note = files.notice();
        if (files.busy() && note.isEmpty()) note = "正在读取附件，读完后即可发送";
        if (!note.isEmpty() && !chat.hint.isEmpty()) {
            StudioPool.excerpt(g, note, 409, 659, width, 16, 1, WARM, false);
            StudioPool.excerpt(g, chat.hint, 409, 683, width, 16, 1, WARM, false);
            return;
        }
        if (note.isEmpty()) note = chat.hint;
        Color color = note.isEmpty() ? MUTE : WARM;
        if (note.isEmpty()) {
            if (chat.transcript.hasSelection()) note = "按 Ctrl+C 复制所选回复";
            else if (hover.equals("chat_temporary")) note = "首轮问答完成后，这段对话的保存方式将固定";
            else if (!chat.busy() && hover.equals("chat_search")) {
                note = autoSearch ? "关闭搜索，仅影响本段对话" : "开启后按需搜索公开资料";
            } else if (files.count() > 0) {
                StudioPool.excerpt(g, files.summary(), 409, 671, width, 17, 1, INK, true);
                return;
            } else note = "不会自动附上论文，模型不能操作本机";
        }
        if (c.width(note, 17) <= width) c.text(note, 409, 671, 17, color);
        else StudioPool.excerpt(g, note, 409, 659, width, 16, 2, color, false);
    }

    private void composer(ResearchSession s) {
        int count = chat.dialogue.context().size();
        String label = chat.dialogue.includeHistory() && count > 0 ? "带上前文 · " + count + " 轮" : "仅发本条";
        if (count > 0 && !chat.busy()) chip("chat_context", label, 63, 647, 165, 36, false, true);
        else c.text(chat.busy() ? "可先写下一问" : label, 77, 672, 18, MUTE);
        boolean autoSearch = chat.dialogue.autoSearch();
        searchMode(autoSearch);
        boolean retry = !chat.busy() && !chat.question.isEmpty() && chat.blankDraft();
        // A long streamed answer can push its header entirely off screen. Keep live activity at the composer.
        int pending = chat.dialogue.turns().size();
        String activity = chat.busy() ? chat.activitySummary(pending) : "";
        if (!activity.isBlank()) {
            String excerpt = StudioPool.preview(activity);
            boolean single = c.width(excerpt, 16) <= 284 && chat.hint.isEmpty();
            StudioPool.excerpt(g, excerpt, 409, single ? 671 : 659, 288, 16,
                    single || !chat.hint.isEmpty() ? 1 : 2, INK, false);
            if (!chat.hint.isEmpty()) StudioPool.excerpt(g, chat.hint, 409, 683, 288, 16, 1, WARM, false);
            chip("chat_activity_" + pending, "本轮活动", 711, 647, 112, 36, false, true);
        } else composerNotice(autoSearch, retry ? 288 : 414);
        if (retry) {
            chip("chat_retry", "取回问题", 711, 647, 112, 36, false, true);
        }
        g.setColor(new Color(26, 41, 34, 22));
        g.fillRoundRect(61, 703, 766, 118, 36, 36);
        g.setColor(new Color(0xfffefa));
        g.fillRoundRect(61, 698, 766, 118, 36, 36);
        g.setColor(hover.equals("chat_input") ? INK : new Color(0x98ab96));
        g.drawRoundRect(61, 698, 766, 118, 36, 36);
        c.area("chat_input", 71, 706, 615, 99, false);
        if (chat.input.text().isEmpty()) {
            c.text(chat.busy() ? "可以先写下一个问题…" : "给莱雯婷发消息…", 91, 737, 20, MUTE);
        }
        chat.input.paint(c, 87, 714, 598, 91, true, chat.caret);
        var files = chat.attachments();
        String entry = files.count() > 0 ? "附件 · " + files.count() : files.busy() ? "读取中…" : "＋ 附件";
        if (chat.busy()) c.text(entry, 756 - c.width(entry, 16) / 2, 724, 16, MUTE);
        else chip("chat_attachments", entry, 704, 703, 104, 27, false, true);
        String block = StudioChat.sendBlock(s);
        boolean anyBusy = chat.anyBusy();
        if (chat.busy()) chip("chat_stop", "停止", 704, 735, 104, 46, false, true);
        else if (s.execution.damaged() || anyBusy && !block.isEmpty()) c.disabledButton("发送 ↑", 704, 735, 104, 46);
        else if (!block.isEmpty()) c.button("chat_login", "账号管理", 698, 735, 110, 46, true, true);
        else {
            boolean enabled = !files.busy() && !chat.blankDraft();
            if (enabled) c.area("chat_send", 704, 735, 104, 46, true);
            g.setColor(enabled ? hover.equals("chat_send") ? new Color(0x286458) : INK : MINT);
            g.fillRoundRect(704, 735, 104, 46, 28, 28);
            c.text("发送 ↑", 726, 765, 20, enabled ? LIGHT : MUTE);
        }
        if (anyBusy) {
            String status = chat.busy() ? "本轮运行中" : "后台运行中";
            c.text(status, 425 - c.width(status, 17) / 2, 73, 17, GOLD);
        } else if (block.isEmpty()) chip("chat_login", "切换账号", 372, HEADER_BUTTON_Y, 106, 44, true, true);
        else chip("chat_settings", "研究设置", 372, HEADER_BUTTON_Y, 106, 44, true, true);
        boolean viaPlan = block.isEmpty() || chat.busy();
        String route = !viaPlan ? "本机预览  ·  可编辑草稿，暂不能发送"
                : "ChatGPT 方案  ·  " + (chat.viaCodex(s) ? "原版 Codex" : "调试  ·  Responses 直连")
                + "  ·  " + (autoSearch ? "按需搜索公开资料" : "已关闭搜索");
        c.text(route, 564 - c.width(route, 16) / 2, 113, 16, GOLD);
        if (viaPlan) {
            choice("chat_model", "模型", chat.modelLabel(s), 62, 279);
            choice("chat_effort", "推理", chat.effortLabel(s), 352, 191);
        } else c.lines(block, 75, 850, 464, 17, 1, WARM);
        String notice = chat.storageNotice();
        if (!chat.busy() && !files.busy() && files.count() > 0 && !chat.dialogue.turns().isEmpty()) {
            // Keep both actions in place while the archive writer updates its status.
            if (!notice.isEmpty()) c.text(notice, 444 - c.width(notice, 14) / 2, 141, 14, WARM);
            chip("chat_example_0", "直观解释", 555, 823, 128, 40, false, true);
            chip("chat_example_1", "逐步推导", 695, 823, 128, 40, false, true);
            return;
        }
        if (!notice.isEmpty()) {
            int noticeWidth = c.width(notice, 16);
            if (noticeWidth <= 268) c.text(notice, 823 - noticeWidth, 849, 16, WARM);
            else StudioPool.excerpt(g, notice, 555, 837, 268, 16, 2, WARM, false);
            return;
        }
        String hint = chat.busy() ? "所选模型和推理强度用于下一条消息" : "Enter 发送   Shift+Enter 换行   Esc 收起";
        int size = 15;
        while (size > 12 && c.width(hint, size) > 268) size--;
        c.text(hint, 823 - c.width(hint, size), 849, size, MUTE);
    }

    private void choice(String id, String label, String value, int x, int width) {
        c.area(id, x, 823, width, 40, true);
        boolean hot = hover.equals(id);
        g.setColor(hot ? MINT : LIGHT);
        g.fillRoundRect(x, 823, width, 40, 18, 18);
        g.setColor(hot ? INK : RULE);
        g.drawRoundRect(x, 823, width, 40, 18, 18);
        g.drawLine(x + 55, 833, x + 55, 853);
        c.text(label, x + 12, 849, 16, WARM);
        StudioPool.excerpt(g, value, x + 66, 849, width - 96, 17, 1, INK, true);
        int arrow = x + width - 18;
        g.setColor(INK);
        g.fillPolygon(new int[]{arrow - 5, arrow, arrow + 5}, new int[]{841, 847, 841}, 3);
    }
}
