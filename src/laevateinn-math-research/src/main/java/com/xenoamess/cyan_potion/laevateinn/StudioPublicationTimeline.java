package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.xenoamess.cyan_potion.laevateinn.provider.workspace.SubmissionHistory.Log;

import java.awt.Color;
import java.awt.FontMetrics;
import java.io.IOException;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/** The private, paged conversation shared by the journal and preprint desks. */
final class StudioPublicationTimeline {
    private static final int WIDTH = 821;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd  HH:mm")
            .withZone(ZoneId.systemDefault());
    private static final Color INK = new Color(0x153f37), MUTED = new Color(0x556959),
            BRASS = new Color(0x92541b), PALE = new Color(0xfffbf0);
    private static final JsonFactory JSON = JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE).build()).build();
    private Log visible;
    private String history, lastPage, snapshot, tail;
    private StudioOpeningPages pages, live;
    private int shown;
    private boolean follow = true;
    private boolean inline;

    boolean hasInline() { return inline; }

    // Only the local picker receipt gets a short display label. Preserve full hashes on upload approvals.
    static String copySummary(String receipt) {
        String label = receipt.lines().findFirst().orElse("");
        String marker = " · SHA-256 ";
        int at = label.lastIndexOf(marker);
        if (at < 0 || label.length() != at + marker.length() + 64) return label;
        return label.substring(0, at).replace("投稿副本 submission.pdf", "投稿副本")
                + " · 编号 " + label.substring(at + marker.length(), at + marker.length() + 10);
    }

    static String transcript(Log log) {
        var out = new StringBuilder();
        for (var e : log.entries()) {
            String name = switch (e.kind()) {
                case "PLAYER" -> "你";
                case "STEERING" -> "你（插话）";
                case "STEERED" -> "插话已送达";
                case "STEER_FAILED" -> "插话未确认送达";
                case "CODEX" -> "莱雯婷";
                case "INTERRUPTED" -> "回复中断";
                case "PAGE" -> "网页";
                case "RECEIPT" -> "已核对回执";
                case "RECORDED" -> "本机登记";
                case "PROPOSED" -> "莱雯婷的建议";
                case "CHECKED" -> "作者核对";
                case "MANUAL" -> "手动进展";
                case "COPY_SELECTED" -> "选用投稿副本";
                case "COPY_CLEARED" -> "切回归档原稿";
                case "ACTION_APPROVED" -> "已授权";
                case "DRAFT" -> "本机草稿";
                case "APPROVED" -> "已授权发布";
                case "PUBLISH" -> "发布核对";
                case "RESULT" -> "核对结果";
                default -> "操作记录";
            };
            String text = switch (e.kind()) {
                case "COPY_SELECTED" -> copySummary(e.text());
                case "PAGE" -> "已核对投稿页面的可用控件，完整清单保存在本篇历史。";
                case "CODEX" -> {
                    String reply = StudioSubmissionThread.visible(e.text());
                    if (!StudioSubmissionModel.safe(reply) || (reply.equals(e.text()) && reply.stripLeading().startsWith("{")))
                        yield "无法显示本轮回复，请核对本篇历史。";
                    yield reply;
                }
                default -> e.text();
            };
            out.append(name).append("    ·    第 ").append(e.edition()).append(" 版    ·    ")
                    .append(TIME.format(e.time())).append('\n').append(text.strip()).append("\n\n");
        }
        return out.toString().stripTrailing();
    }

    // Close the current string for decoding only. A split escape must wait for the next snapshot.
    private static String closeString(String partial) {
        int slash = partial.lastIndexOf('\\');
        if (slash >= 0 && (slash == partial.length() - 1
                || partial.charAt(slash + 1) == 'u' && partial.length() - slash < 6)) {
            int first = slash;
            while (first > 0 && partial.charAt(first - 1) == '\\') first--;
            if ((slash - first) % 2 == 0) partial = partial.substring(0, slash);
        }
        return partial + '"';
    }

    /** Never render the envelope, nested fields or proposed edits, even while a token is incomplete. */
    static String streamingReply(String partial) {
        if (partial.isBlank()) return "";
        try (var parser = JSON.createParser(closeString(partial))) {
            if (parser.nextToken() != JsonToken.START_OBJECT) return "";
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                boolean reply = "reply".equals(parser.currentName());
                if (parser.nextToken() == JsonToken.VALUE_STRING && reply) {
                    String text = parser.getText();
                    if (!text.isEmpty() && Character.isHighSurrogate(text.charAt(text.length() - 1)))
                        text = text.substring(0, text.length() - 1);
                    return StudioSubmissionModel.safe(text) ? text : "";
                }
                parser.skipChildren();
            }
        } catch (IOException incomplete) {
            // The next snapshot may complete a field name or a preceding value.
        }
        return "";
    }

    private int count() {
        return pages.count() + (live == null ? 0 : live.count() - 1);
    }

    private int totalPages() { return count() + (inline ? 1 : 0); }

    private void update(Log log, String partial, int edition, FontMetrics metrics) {
        if (visible != log) {
            visible = log;
            history = transcript(log);
            pages = new StudioOpeningPages(history, WIDTH, metrics);
            lastPage = String.join("\n", pages.rows(history, pages.count() - 1, metrics));
        }
        // A retry replaces the entire preview. Only the last saved page needs to be reflowed.
        snapshot = partial;
        // The worker can commit the answer or interruption before the UI clears the last delta.
        boolean pending = log.size() == 0 || switch (log.entries().getLast().kind()) {
            case "PLAYER", "PAGE", "STEERING", "STEERED" -> true;
            default -> false;
        };
        String reply = pending ? streamingReply(partial) : "";
        tail = reply.isEmpty() ? "" : (lastPage.isEmpty() ? "" : lastPage + "\n\n")
                + "莱雯婷    ·    第 " + edition + " 版    ·    正在回复\n" + reply;
        live = tail.isEmpty() ? null : new StudioOpeningPages(tail, WIDTH, metrics);
    }

    private List<String> rows(int page, FontMetrics metrics) {
        int firstLive = pages.count() - 1;
        return live != null && page >= firstLive ? live.rows(tail, page - firstLive, metrics)
                : pages.rows(history, page, metrics);
    }

    // The final answer may just have crossed a page break. Keep its question in view.
    List<String> viewport(int page, FontMetrics metrics) {
        var latest = rows(page, metrics);
        if (page == 0 || page != count() - 1 || latest.size() >= StudioOpeningPages.ROWS) return latest;
        var previous = rows(page - 1, metrics);
        int start = Math.max(0, previous.size() + latest.size() - StudioOpeningPages.ROWS);
        // Prefer a speaker heading to the middle of a message when available.
        for (int i = start; i < previous.size(); i++) {
            if (previous.get(i).contains("    ·    第 ")) {
                start = i;
                break;
            }
        }
        var visible = new ArrayList<>(previous.subList(start, previous.size()));
        visible.addAll(latest);
        return visible;
    }

    void paint(StudioCanvas c, ResearchSession s, Log log, String partial, boolean preprint) {
        c.g.setColor(PALE);
        c.g.fillRoundRect(74, 188, 880, 445, 20, 20);
        var metrics = c.metrics(19);
        // Only navigation resumes following. A reconnect can temporarily shorten the transcript.
        if (visible != null && s.reportPage != shown) follow = s.reportPage >= totalPages() - 1;
        var panel = s.questions.inline.current(s);
        boolean changed = inline != (panel != null);
        inline = panel != null;
        if (visible != log || !partial.equals(snapshot) || changed) {
            update(log, partial, s.edition, metrics);
            if (follow) s.reportPage = totalPages() - 1;
        }
        int total = totalPages();
        int page = s.reportPage = Math.clamp(s.reportPage, 0, total - 1);
        shown = page;
        if (panel != null && page == total - 1) {
            // The extra page repeats the latest lines for context. All original pages remain readable.
            var rows = viewport(count() - 1, metrics);
            int end = 626 - panel.height();
            int start = Math.max(0, rows.size() - (end - 202) / 26);
            for (int i = start; i < rows.size(); i++) c.text(rows.get(i), 102, 220 + 26 * (i - start), 19, INK);
            panel.paint(c, 102, end, WIDTH);
        } else if (log.size() == 0 && live == null && preprint) {
            c.title(c.tr("ui.publicationTimeline.whatElseNeedsToBe"), 133, 295, 32, INK);
            c.text(c.tr("ui.publicationTimeline.weCanWorkTogetherTo"), 134, 355, 22, MUTED);
            c.text(c.tr("ui.publicationTimeline.iCanAlsoHelpYou"), 134, 397, 22, MUTED);
            c.text(c.tr("ui.publicationTimeline.bothSavingTheDraftAnd"), 134, 439, 22, MUTED);
            c.text(c.tr("ui.publicationTimeline.theConversationsAndRecordsRelated"), 134, 547, 19, BRASS);
        } else {
            var rows = viewport(page, metrics);
            for (int i = 0; i < rows.size(); i++) {
                String row = rows.get(i);
                c.text(row, 102, 220 + 26 * i, 19, row.contains("    ·    第 ") ? BRASS : INK);
            }
        }
        if (page > 0) c.button("report_prev", c.tr("ui.accounts.prev"), 76, 657, 130, 47, false, false);
        c.text((page + 1) + " / " + total, 224, 688, 18, MUTED);
        if (page + 1 < total) c.button("report_next", c.tr("ui.accounts.next"), 339, 657, 130, 47, false, false);
    }
}
