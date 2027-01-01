package com.xenoamess.cyan_potion.laevateinn;

import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.font.TextMeasurer;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** Fixed local preview. Paging never changes the consent controls or the accounts being compared. */
final class StudioTransferPanel {
    private static final Color INK = new Color(0x143E37), GOLD = new Color(0x8A541B),
            MUTED = new Color(0x51645B), RULE = new Color(0xCCB487), ALERT = new Color(0x963F2A);
    private static final int LEFT = 78, WIDTH = 766, TEXT_WIDTH = WIDTH - 32, TEXT = 18, ROWS = 10;

    private final String title, from, to, summary, content, withProof;
    private final StudioPreviewLayout layout = new StudioPreviewLayout();
    private boolean includeProof, presented;
    private final boolean uncertain;
    private int page, pages = 1;

    StudioTransferPanel(String title, String from, String to, String summary, String content, boolean uncertain) {
        this(title, from, to, summary, content, uncertain, null);
    }

    StudioTransferPanel(String title, String from, String to, String summary, String content, boolean uncertain,
                        String withProof) {
        this.withProof = withProof;
        this.title = title;
        this.from = from;
        this.to = to;
        this.summary = summary;
        this.content = content;
        this.uncertain = uncertain;
    }

    void toggleProof() {
        if (withProof == null) throw new IllegalStateException();
        cancel();
        includeProof = !includeProof;
    }

    void cancel() {
        layout.cancel();
        presented = false;
        page = 0;
        pages = 1;
    }

    boolean presented() { return presented; }
    boolean includesProof() { return includeProof; }
    String material() { return includeProof ? withProof : content; }

    void turn(int delta) {
        page = Math.clamp((long) page + delta, 0, pages - 1);
    }

    void paint(StudioCanvas c) {
        paint(c, null);
    }

    void paint(StudioCanvas c, Consumer<Runnable> onGameThread) {
        c.controls.clear();
        layout.prepare(c.metrics(TEXT), summary, material(), onGameThread);
        var notes = layout.notes();
        var rows = layout.rows();
        pages = Math.max(1, Math.ceilDiv(rows.size(), ROWS));
        var g = c.g;
        g.setColor(new Color(18, 10, 6, 104));
        g.fillRoundRect(39, 100, 852, 652, 25, 25);
        g.setPaint(new GradientPaint(35, 90, new Color(0xFFFBEC), 585, 737, new Color(0xF4E5C8)));
        g.fillRoundRect(35, 91, 852, 652, 25, 25);
        g.setColor(new Color(0xC39A62));
        g.drawRoundRect(42, 98, 838, 638, 20, 20);
        c.title(title, LEFT, 155, 36, INK);
        c.text(c.tr("ui.approvalPanel.localPreview"), 768, 151, 19, GOLD);
        g.setColor(RULE);
        g.drawLine(LEFT + c.width(title, 36) + 22, 144, 746, 144);
        g.fillPolygon(new int[]{741, 746, 751, 746}, new int[]{144, 139, 144, 149}, 4);

        account(c, LEFT, c.tr("ui.transferPanel.originalAccount"), from, new Color(0xEEE5CF));
        account(c, 494, c.tr("ui.transferPanel.newAccount"), to, new Color(0xDDE8D9));
        g.setColor(GOLD);
        g.fillRect(440, 199, 36, 2);
        g.fillPolygon(new int[]{473, 483, 473}, new int[]{194, 200, 206}, 3);
        if (!layout.ready()) {
            c.text(layout.failed() ? c.tr("ui.approvalPanel.unableToDisplayTheMaterials") : c.tr("ui.approvalPanel.theFullPreviewIsCurrently"),
                    LEFT, 267, TEXT, layout.failed() ? ALERT : INK);
        }
        for (int i = 0; i < notes.size(); i++) {
            c.text(notes.get(i), LEFT, (notes.size() == 1 ? 267 : 254) + i * 26, TEXT, MUTED);
        }

        c.title(c.tr("ui.transferPanel.transferringMaterialsAndScopeOf"), LEFT, 318, 22, GOLD);
        g.setColor(RULE);
        g.drawLine(withProof == null ? 248 : 472, 310, withProof == null ? LEFT + WIDTH : 600, 310);
        if (withProof != null) {
            c.text(includeProof ? c.tr("ui.transferPanel.draftOfTheProofAttached") : c.tr("ui.transferPanel.proofOfTheOriginalAccount"), 266, 316, 18, INK);
            c.button("transfer_proof", includeProof ? c.tr("ui.transferPanel.proofDraftForRemovalCompleted") : c.tr("ui.transferPanel.attachedIsTheDraftOf"),
                    619, 290, 225, 36, includeProof, true);
        }
        g.setColor(new Color(0xFFFCF2));
        g.fillRoundRect(LEFT, 332, WIDTH, 267, 14, 14);
        g.setColor(RULE);
        g.drawRoundRect(LEFT, 332, WIDTH, 267, 14, 14);
        int start = page * ROWS;
        for (int i = 0; i < ROWS && start + i < rows.size(); i++) {
            c.text(rows.get(start + i), LEFT + 16, 359 + i * 25, TEXT, INK);
        }
        footer(c);
        presented = layout.ready();
    }

    private static void account(StudioCanvas c, int x, String label, String name, Color paper) {
        c.g.setColor(paper);
        c.g.fillRoundRect(x, 176, 350, 48, 12, 12);
        c.text(label, x + 14, 206, 17, MUTED);
        c.g.setColor(RULE);
        c.g.drawLine(x + 79, 188, x + 79, 212);
        int size = 20;
        while (size > 16 && StudioAccounts.aliasWidth(name, c.metrics(size)) > 242) size--;
        name = StudioAccounts.alias(name, c.metrics(size), 242);
        c.text(name.isBlank() ? c.tr("caption.accounts.aliasIsHidden") : name, x + 94, 207, size, INK);
    }

    private void footer(StudioCanvas c) {
        String usage = c.tr("ui.transferPanel.theTransferProcessWillConsume");
        String notice = uncertain ? c.tr("ui.transferPanel.theOriginalRequestMayHave") + usage : usage;
        c.text(notice, LEFT, 638, 18, uncertain ? ALERT : GOLD);

        c.button("transfer_cancel", c.tr("ui.accountInput.cancel"), LEFT, 664, 141, 46, false, true);
        if (page > 0) c.button("transfer_back", c.tr("ui.accounts.prev"), 253, 664, 106, 46, false, true);
        String position = layout.failed() ? "" : !layout.ready() ? c.tr("ui.approvalPanel.loadingPages") : (page + 1) + "  /  " + pages;
        int size = pages > 99999 ? 14 : 18;
        c.text(position, 440 - c.width(position, size) / 2, 694, size, MUTED);
        if (page + 1 < pages) c.button("transfer_next", c.tr("ui.accounts.next"), 521, 664, 106, 46, false, true);
        String confirm = uncertain ? c.tr("ui.transferPanel.verifiedHandedOver") : c.tr("ui.transferPanel.confirmTheHandover");
        if (layout.ready()) c.button("transfer_confirm", confirm, 663, 664, 181, 46, true, true);
        else c.disabledButton(confirm, 663, 664, 181, 46);
    }

    // The general canvas helper elides overflow. This preview must retain every paragraph and long token.
    static List<String> wrap(FontMetrics metrics, String text) {
        return wrap(metrics, text, TEXT_WIDTH);
    }

    static List<String> wrap(FontMetrics metrics, String text, int width) {
        var result = new ArrayList<String>();
        var clusters = BreakIterator.getCharacterInstance(Locale.ROOT);
        var words = BreakIterator.getLineInstance(Locale.CHINESE);
        for (String line : text.replace("\t", "    ").split("\\R", -1)) {
            if (line.isEmpty() || line.length() <= width / TEXT && metrics.getFont().canDisplayUpTo(line) < 0
                    && metrics.stringWidth(line) <= width) {
                result.add(line);
                continue;
            }
            clusters.setText(line);
            var source = StudioCard.styled(metrics.getFont(), line);
            var measure = new TextMeasurer(source.getIterator(), metrics.getFontRenderContext());
            // Walk word breaks once. A long unbroken formula must not be rescanned for every row.
            words.setText(line);
            int previous = 0, next = words.next();
            for (int start = 0; start < line.length();) {
                int end = measure.getLineBreakIndex(start, width);
                while (next != BreakIterator.DONE && next <= end) {
                    previous = next;
                    next = words.next();
                }
                if (previous > start && clusters.isBoundary(previous)) end = previous;
                if (!clusters.isBoundary(end)) end = clusters.preceding(end);
                if (end <= start) end = clusters.following(start);
                result.add(line.substring(start, end));
                start = end;
            }
        }
        // A terminating newline closes the last row without creating a blank continuation page.
        if (result.getLast().isEmpty()) result.removeLast();
        return result;
    }
}
