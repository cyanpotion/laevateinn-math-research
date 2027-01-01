package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.GradientPaint;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.geom.RoundRectangle2D;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Set;

/** A local snapshot of one reply's sources. Painting and paging never contact the listed sites. */
final class StudioChatSources {
    private static final Color INK = new Color(0x153f38), LIGHT = new Color(0xfff9e9),
            MUTE = new Color(0x546c61), GOLD = new Color(0xe4c183), RULE = new Color(0xd8c299),
            WARM = new Color(0x94602a), MINT = new Color(0xdce9df);
    private static final int ROWS = 6;
    private static final String COPY = "chat_sources_copy_", OPEN = "chat_sources_open_";

    @FunctionalInterface
    interface Action {
        void run(URI address) throws IOException;
    }

    private final Action copy, browse;
    private List<URI> links = List.of();
    private Set<String> opened = Set.of();
    private int page;
    private boolean painted;
    private String notice = "";

    StudioChatSources() {
        this(address -> Toolkit.getDefaultToolkit().getSystemClipboard()
                        .setContents(new StringSelection(address.toASCIIString()), null),
                address -> Desktop.getDesktop().browse(address));
    }

    StudioChatSources(Action copy, Action browse) {
        this.copy = copy;
        this.browse = browse;
    }

    boolean open() { return !links.isEmpty(); }

    void show(List<String> pages) {
        show(pages, Set.of());
    }

    void show(List<String> pages, Set<String> confirmed) {
        close();
        links = pages.stream().flatMap(raw -> ResponsesClient.publicPage(raw).stream())
                .distinct().map(URI::create).toList();
        opened = Set.copyOf(confirmed);
    }

    void close() {
        links = List.of();
        opened = Set.of();
        page = 0;
        painted = false;
        notice = "";
    }

    private int count() { return Math.ceilDiv(links.size(), ROWS); }

    void scroll(double offset) {
        if (!open() || !Double.isFinite(offset) || offset == 0) return;
        int next = Math.clamp(page + (offset > 0 ? -1 : 1), 0, count() - 1);
        if (next != page) {
            page = next;
            painted = false;
            notice = "";
        }
    }

    void press(String id) {
        if (!open()) return;
        switch (id) {
            case "chat_sources_back" -> close();
            case "chat_sources_prev" -> scroll(1);
            case "chat_sources_next" -> scroll(-1);
            default -> {
                // Never reinterpret a stale row button as another address after a page change.
                if (!painted) return;
                for (int i = page * ROWS; i < Math.min(links.size(), (page + 1) * ROWS); i++) {
                    if (id.equals(COPY + i) || id.equals(OPEN + i)) {
                        use(i, id.equals(COPY + i));
                        return;
                    }
                }
            }
        }
    }

    private void use(int index, boolean copying) {
        String address = links.get(index).toASCIIString();
        if (ResponsesClient.publicPage(address).filter(address::equals).isEmpty()) {
            notice = "无法核对这个网址。";
            return;
        }
        try {
            (copying ? copy : browse).run(links.get(index));
            notice = copying ? "已复制第 " + (index + 1) + " 条链接。" : "已请求浏览器打开第 " + (index + 1) + " 个网页。";
        } catch (IOException | RuntimeException unavailable) {
            notice = copying ? "剪贴板暂时不可用。" : "浏览器暂时不可用，可以复制链接。";
        }
    }

    void paint(StudioCanvas c) {
        if (!open()) return;
        sheet(c);
        c.text(notice.isEmpty() ? c.tr("ui.chatSources.openedMeansAToolVisited") : notice,
                72, 163, 18, notice.isEmpty() ? MUTE : WARM);
        for (int i = page * ROWS; i < Math.min(links.size(), (page + 1) * ROWS); i++) row(c, i);
        c.g.setColor(RULE);
        c.g.drawLine(65, 784, 823, 784);
        if (page > 0) button(c, "chat_sources_prev", c.tr("ui.accounts.prev"), 64, 805, 114, false);
        if (page + 1 < count()) button(c, "chat_sources_next", c.tr("ui.accounts.next"), 710, 805, 114, false);
        String position = (page + 1) + "  /  " + count();
        c.text(position, 444 - c.width(position, 18) / 2, 832, 18, MUTE);
        painted = true;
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
        g.setStroke(new BasicStroke(1.6f));
        g.drawOval(62, 56, 42, 42);
        g.drawOval(73, 56, 20, 42);
        g.drawLine(63, 77, 103, 77);
        g.drawLine(66, 65, 100, 65);
        g.drawLine(66, 89, 100, 89);
        g.setStroke(stroke);
        c.title(c.tr("ui.chatSources.sourceOfTheWebPage"), 123, 77, 29, LIGHT);
        c.text(c.tr("ui.chatSources.thisReplyBelongsToThis") + links.size() + c.tr("ui.chatSources.thatWebsiteAddress"), 124, 103, 16, GOLD);
        button(c, "chat_sources_back", c.tr("ui.chatActivity.returnToTheConversation"), 690, 56, 136, false);
    }

    private void row(StudioCanvas c, int index) {
        int y = 184 + index % ROWS * 98;
        URI link = links.get(index);
        var g = c.g;
        g.setColor(LIGHT);
        g.fillRoundRect(63, y, 762, 86, 20, 20);
        g.setColor(RULE);
        g.drawRoundRect(63, y, 762, 86, 20, 20);
        g.setColor(MINT);
        g.fillOval(77, y + 24, 38, 38);
        String number = Integer.toString(index + 1);
        c.text(number, 96 - c.width(number, 16) / 2, y + 49, 16, INK);
        String origin = link.getScheme() + "://" + link.getRawAuthority();
        String path = link.getRawPath();
        // Keep the host separate from the path, including any non-default port and the actual suffix.
        StudioPool.excerpt(g, origin, 130, y + 34, 452, 20, 1, link.getScheme().equals("https") ? INK : WARM, true);
        boolean visited = opened.contains(link.toASCIIString());
        g.setColor(visited ? MINT : new Color(0xf5e9d1));
        g.fillRoundRect(130, y + 44, 80, 26, 12, 12);
        String label = visited ? c.tr("ui.chatSources.opened") : c.tr("ui.chatSources.retrieveClues");
        c.text(label, 170 - c.width(label, 16) / 2, y + 63, 16, visited ? INK : WARM);
        StudioPool.excerpt(g, path.isEmpty() ? "/" : path, 220, y + 63, 362, 17, 1, MUTE, true);
        button(c, COPY + index, c.tr("ui.chatSources.copyLink"), 594, y + 22, 103, false);
        button(c, OPEN + index, c.tr("ui.chatSources.openTheWebPage"), 707, y + 22, 103, true);
    }

    private static void button(StudioCanvas c, String id, String label, int x, int y, int width, boolean primary) {
        c.area(id, x, y, width, 42, true);
        boolean hot = c.hovered(id);
        var g = c.g;
        g.setColor(primary ? hot ? new Color(0x286458) : INK : hot ? MINT : LIGHT);
        g.fillRoundRect(x, y, width, 42, 20, 20);
        g.setColor(primary || hot ? INK : RULE);
        g.drawRoundRect(x, y, width, 42, 20, 20);
        c.text(label, x + (width - c.width(label, 18)) / 2, y + 28, 18, primary ? LIGHT : INK);
    }
}
