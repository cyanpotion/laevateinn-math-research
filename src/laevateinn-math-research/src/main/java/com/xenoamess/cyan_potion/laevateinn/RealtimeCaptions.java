package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioRealtime.Caption;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;

/** Private to one call page. A final transcript replaces its draft at the same position. */
final class RealtimeCaptions {
    private static final int VISIBLE = 9;
    private static final Color INK = new Color(0x143e37), GOLD = new Color(0x89531e), MUTED = new Color(0x51645b);
    private record Row(String speaker, String text, boolean user, boolean complete, boolean first) {
        @Override public String toString() { return "Realtime caption line"; }
    }

    private final List<Row> rows = new ArrayList<>();
    private final List<Integer> starts = new ArrayList<>();
    private List<Caption> previous = List.of();
    private boolean english, follow = true;
    private int first;

    private int maximum() { return Math.max(0, rows.size() - VISIBLE); }

    void seek(int row) {
        first = Math.clamp(row, 0, maximum());
        follow = first == maximum();
    }

    void key(String key) {
        switch (key) {
            case "UP" -> seek(first - 1);
            case "DOWN" -> seek(first + 1);
            case "PAGE_UP" -> seek(first - VISIBLE);
            case "PAGE_DOWN" -> seek(first + VISIBLE);
            case "HOME" -> seek(0);
            case "END" -> seek(maximum());
        }
    }

    // Reuse the layout of unchanged turns as more audio arrives. No cap on the conversation.
    private void layout(StudioCanvas c, List<Caption> captions) {
        if (previous == captions && english == c.language.english()) return;
        int keep = 0;
        if (english == c.language.english()) {
            while (keep < previous.size() && keep < captions.size()
                    && previous.get(keep).equals(captions.get(keep))) keep++;
        }
        if (keep < starts.size()) {
            rows.subList(starts.get(keep), rows.size()).clear();
            starts.subList(keep, starts.size()).clear();
        }
        for (int i = keep; i < captions.size(); i++) {
            var caption = captions.get(i);
            starts.add(rows.size());
            String speaker = caption.user() ? c.tr("realtime.you") : "Codex";
            if (!caption.complete()) speaker += " · " + c.tr("realtime.partial");
            boolean firstLine = true;
            for (String line : StudioTransferPanel.wrap(c.metrics(20), caption.text(), 556)) {
                rows.add(new Row(speaker, line, caption.user(), caption.complete(), firstLine));
                firstLine = false;
            }
        }
        english = c.language.english();
        previous = captions;
        seek(follow ? maximum() : first);
    }

    void paint(StudioCanvas c, List<Caption> captions) {
        layout(c, captions);
        c.title(c.tr("realtime.captions"), 72, 418, 25, INK);
        if (!follow) c.button("realtime_latest", c.tr("realtime.latest"), 674, 388, 162, 40, false, true);
        c.g.setColor(new Color(0xfffdf5));
        c.g.fillRoundRect(70, 438, 768, 292, 18, 18);
        if (rows.isEmpty()) {
            c.lines(c.tr("realtime.empty"), 99, 490, 708, 20, 3, MUTED);
        }
        for (int i = first; i < Math.min(rows.size(), first + VISIBLE); i++) {
            Row row = rows.get(i);
            int y = 470 + (i - first) * 30;
            if (row.first() || i == first) c.boundedText(row.speaker(), 89, y, 17, 146, row.user() ? GOLD : INK);
            c.text(row.text(), 244, y, 20, row.complete() ? INK : MUTED);
        }
        StudioScrollBar.paint(c, this, 820, 450, 268, Math.max(20, 268 * VISIBLE / Math.max(1, rows.size())),
                first, maximum(), pos -> seek((int) Math.round(pos)));
        c.boundedText(c.tr("realtime.local"), 72, 758, 17, 766, MUTED);
    }
}
