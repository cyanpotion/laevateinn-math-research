package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.StudioQuestions.Entry;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Question;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Status;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** A second view of the original inbox entry, never a second answer or authorization channel. */
final class StudioInlineQuestions {
    static final String PREFIX = "questions_inline_";
    private static final Color INK = new Color(0x153f38), GOLD = new Color(0x865218);
    private static final int ROWS = 5;

    private record Origin(UUID owner, StudioQuestionScope scope, int thread, PaperStore book, String paper, int edition) {
        static Origin of(Entry e) {
            return e.scope == StudioQuestionScope.CHAT ? chat(e.owner, e.chatThread)
                    : new Origin(e.owner, e.scope, -1, e.store, e.source, e.scope == StudioQuestionScope.RESEARCH ? 0 : e.edition);
        }

        private static Origin chat(UUID owner, int thread) {
            return new Origin(owner, StudioQuestionScope.CHAT, thread, null, "", 0);
        }

        static Origin of(ResearchSession room) {
            var owner = room.advisor.selectedAccount().orElse(null);
            if (owner == null || !room.canShowQuestions()) return null;
            if (room.chatInputScope() != 0) return chat(owner, room.chatInputScope());
            if (room.paper == null || room.notebook == null) return null;
            var scope = room.preprintOpen() ? StudioQuestionScope.PREPRINT
                    : room.submissionOpen() ? StudioQuestionScope.SUBMISSION
                    : room.screen == ResearchSession.Screen.REPLY ? StudioQuestionScope.DISCUSSION
                    : StudioConversationDesk.active(room) ? StudioQuestionScope.RESEARCH : null;
            return scope == null ? null : new Origin(owner, scope, -1, room.notebook.store(),
                    room.paper.id(), scope == StudioQuestionScope.RESEARCH ? 0 : room.edition);
        }
    }

    private record Receipt(String label, String body) {
        @Override public String toString() { return "Receipt"; }
    }
    private record Row(String text, int option) {}

    private final List<Entry> inbox;
    private final Map<Origin, List<Receipt>> history = new HashMap<>();
    private Origin origin;
    private Entry selected;
    private int past = -1, page;
    private Object content;
    private int width;
    private boolean wordWrap;
    private final List<Row> rows = new ArrayList<>();

    StudioInlineQuestions(List<Entry> inbox) { this.inbox = inbox; }

    static boolean supports(Entry entry) {
        var card = entry.card;
        return card.approval() == null && card.mcp() == null && !card.mcpNotice() && !card.plan()
                && card.questions().stream().noneMatch(Question::secret);
    }

    // A local reading aid for this session. Never retain the grant, callback, editor or an unconfirmed answer.
    void remember(Entry entry) {
        if (!supports(entry)) return;
        var card = entry.card;
        var text = new StringBuilder();
        boolean notice = card.questions().isEmpty();
        String label = notice ? "questions.update" : switch (card.status()) {
            case SENT -> "questions.sent";
            case DISMISSED -> "inline.skipped";
            case UNCERTAIN -> "questions.uncertain";
            default -> "questions.expired";
        };
        if (notice) text.append(card.notice());
        for (int i = 0; i < card.questions().size(); i++) {
            Question q = card.questions().get(i);
            if (!text.isEmpty()) text.append("\n\n");
            text.append(prompt(q));
            if (card.status() == Status.SENT) text.append('\n').append(entry.inputs.get(i).text());
        }
        if (selected == entry) {
            selected = null;
            content = null;
            rows.clear();
        }
        String body = text.toString();
        if (StudioQuestionRecord.safe(body))
            history.computeIfAbsent(Origin.of(entry), ignored -> new ArrayList<>()).add(new Receipt(label, body));
    }

    private static String prompt(Question question) {
        return (question.header().isBlank() ? "" : question.header() + "\n") + question.title();
    }

    void arrived(Entry entry) {
        if (selected != null && selected.inputs.isEmpty() && supports(entry) && entry.editable()
                && Origin.of(entry).equals(origin)) selected = entry;
    }

    Panel current(ResearchSession room) {
        if (inbox.isEmpty() && history.isEmpty()) return null;
        var key = Origin.of(room);
        if (key == null) return null;
        if (!key.equals(origin)) {
            if (origin != null && origin.scope == StudioQuestionScope.CHAT && !room.chat.dialogue.exists(origin.thread))
                history.remove(origin);
            if (origin != null && !key.owner.equals(origin.owner)) history.keySet().removeIf(k -> !key.owner.equals(k.owner));
            origin = key;
            selected = null;
            past = -1;
            content = null;
            rows.clear();
        }
        var messages = inbox.stream().filter(e -> supports(e) && key.equals(Origin.of(e))
                && StudioQuestions.matches(room, e)).toList();
        var receipts = history.getOrDefault(key, List.of());
        if (!messages.contains(selected)) {
            selected = messages.stream().filter(Entry::editable).findFirst()
                    .orElse(messages.isEmpty() ? null : messages.getFirst());
            if (selected != null) past = -1;
        }
        return selected == null && receipts.isEmpty() ? null : new Panel(messages, receipts);
    }

    static void discussion(StudioCanvas c, ResearchSession room) {
        var panel = room.questions.inline.current(room);
        if (panel != null) panel.paint(c, 863, 188, 510);
    }

    void press(ResearchSession room, String action) {
        var panel = current(room);
        if (panel == null) return;
        switch (action) {
            case "history" -> past = past >= 0 ? -1 : panel.receipts.size() - 1;
            case "more" -> {
                if (past >= 0) past = past == 0 ? panel.receipts.size() - 1 : past - 1;
                else if (selected != null)
                    selected = panel.messages.get((panel.messages.indexOf(selected) + 1) % panel.messages.size());
            }
            case "prev" -> page = Math.max(0, page - 1);
            case "next" -> page = Math.min(page + 1, (rows.size() - 1) / ROWS);
            default -> {
                if (past >= 0 || selected == null) return;
                if (action.equals("full") || action.equals("back") || action.equals("forward")
                        || action.equals("send") || action.equals("insert") || action.equals("cancel")
                        || action.equals("close") || action.matches("choice_[0-9]+"))
                    room.questions.inlineAction(room, selected, action);
            }
        }
    }

    final class Panel {
        private final List<Entry> messages;
        private final List<Receipt> receipts;

        private Panel(List<Entry> messages, List<Receipt> receipts) {
            this.messages = messages;
            this.receipts = receipts;
        }

        int height() { return selected == null && past < 0 ? 48 : 286; }

        void paint(StudioCanvas c, int x, int y, int w) {
            var g = c.g;
            int right = x + w - 12;
            boolean review = past >= 0;
            if (selected != null || review) {
                g.setColor(new Color(0xfffaed));
                g.fillRoundRect(x, y, w, height() - 9, 22, 22);
                g.setColor(new Color(0xcaaf77));
                g.drawRoundRect(x, y, w - 1, height() - 9, 22, 22);
            }
            if (!receipts.isEmpty()) {
                button(c, "history", c.tr(review ? "inline.return" : "inline.review") + " · " + receipts.size(),
                        right - 135, y + 5, 135, false);
                right -= 143;
            }
            if (selected == null && !review) return;
            var entry = review ? null : selected;
            var q = entry == null || entry.inputs.isEmpty() ? null : entry.card.questions().get(entry.question);
            int count = review ? receipts.size() : messages.size();
            if (count > 1) {
                int index = review ? past : messages.indexOf(entry);
                button(c, "more", c.tr(review ? "inline.earlier" : "questions.more") + " " + (index + 1) + "/" + count,
                        right - 143, y + 5, 143, false);
                right -= 151;
            }
            String title = review ? receipts.get(past).label : q == null ? "questions.update"
                    : !entry.waiting() || entry.late() ? "questions.requested"
                    : entry.card.async() ? "questions.continues"
                    : entry.card.blocking() ? "questions.waiting" : "questions.requested";
            var number = q != null && entry.inputs.size() > 1 ? (entry.question + 1) + "/" + entry.inputs.size() + "  " : "";
            c.boundedText(number + c.tr(title), x + 15, y + 29, 19, right - x - 19, INK);
            Object source = review ? receipts.get(past) : q != null ? q : entry.card.notice();
            if (content != source || width != w || wordWrap != c.language.texts().settings().wordWrap()) {
                page = 0;
                content = source;
                width = w;
                wordWrap = c.language.texts().settings().wordWrap();
                rows.clear();
                String text = review ? receipts.get(past).body : q == null ? entry.card.notice() : prompt(q);
                for (String line : c.wrap(text, w - 98, 18, Integer.MAX_VALUE)) rows.add(new Row(line, -1));
                if (q != null) for (int i = 0; i < q.options().size(); i++) {
                    var option = q.options().get(i);
                    String label = option.label() + (option.description().isBlank() ? "" : " — " + option.description());
                    for (String line : c.wrap(label, w - 132, 18, Integer.MAX_VALUE)) rows.add(new Row(line, i));
                }
            }
            int pages = Math.max(1, (rows.size() + ROWS - 1) / ROWS);
            if (page > 0) button(c, "prev", "‹", x + w - 55, y + 48, 40, false);
            if (pages > 1) c.boundedText((page + 1) + "/" + pages, x + w - 60, y + 128, 15, 55, GOLD);
            if (page + 1 < pages) button(c, "next", "›", x + w - 55, y + 162, 40, false);
            for (int i = page * ROWS; i < Math.min(rows.size(), (page + 1) * ROWS); i++) {
                var row = rows.get(i);
                int top = y + 46 + (i % ROWS) * 31;
                if (row.option < 0) {
                    c.text(row.text, x + 17, top + 22, 18, INK);
                    continue;
                }
                String id = PREFIX + "choice_" + row.option;
                boolean chosen = entry.selected(q.options().get(row.option).label());
                g.setColor(new Color(chosen ? 0xffdd95 : c.hovered(id) ? 0xd6e6d9 : 0xefe9d7));
                g.fillRoundRect(x + 12, top, w - 85, 29, 10, 10);
                if (entry.editable() && visible(c, x + 12, top, w - 85, 29)) c.area(id, x + 12, top, w - 85, 29, true);
                c.text((row.option + 1) + ".", x + 20, top + 22, 17, GOLD);
                c.text(row.text, x + 50, top + 22, 18, INK);
            }
            if (review) return;
            int at = y + 232;
            if (q != null) {
                c.boundedText(status(c, entry), x + 15, y + 221, 16, w - 30, GOLD);
                button(c, "full", c.tr(q.options().isEmpty() || q.other() ? "inline.write" : "inline.full"),
                        x + 12, at, 108, false);
                if (entry.question > 0) button(c, "back", c.tr("questions.previous"), x + 128, at, 78, false);
                if (entry.question + 1 < entry.inputs.size())
                    button(c, "forward", c.tr("questions.next"), x + 214, at, 78, false);
            }
            if (entry.editable()) {
                button(c, "cancel", c.tr("questions.skip"), x + w - 210, at, 70, false);
                if (entry.late()) button(c, "insert", c.tr("questions.insert"), x + w - 132, at, 120, true);
                else button(c, "send", c.tr("questions.submit"), x + w - 132, at, 120, true);
            } else if (!entry.dispatching && entry.card.status() != Status.SENDING)
                button(c, "close", c.tr("questions.dismiss"), x + w - 132, at, 120, true);
        }
    }

    private static String status(StudioCanvas c, Entry entry) {
        var card = entry.card;
        if (!entry.waiting()) return c.tr(switch (card.status()) {
            case SENDING, OPEN -> card.direct() ? "questions.directPending" : "questions.sending";
            case SENT -> "questions.sent";
            case UNCERTAIN -> "questions.uncertain";
            default -> "questions.expired";
        });
        if (entry.invalid || !entry.input().text().isBlank() && !card.permitted(entry.input().text()))
            return c.tr(entry.input().text().isBlank() ? "questions.required" : "questions.directPrivate");
        if (entry.late()) return c.tr(entry.unavailable ? "questions.unavailable" : "questions.ended");
        if (card.async()) return c.tr(card.direct() ? "questions.directAsync" : "questions.active");
        if (!entry.input().text().isBlank()) return entry.input().text().lines().findFirst().orElse("");
        var q = card.questions().get(entry.question);
        return c.tr(q.options().isEmpty() || q.other() ? "questions.optional" : "questions.choose");
    }

    private static boolean visible(StudioCanvas c, int x, int y, int w, int h) {
        var clip = c.g.getClipBounds();
        return clip == null || clip.contains(x, y, w, h);
    }

    private static void button(StudioCanvas c, String id, String label, int x, int y, int w, boolean gold) {
        if (visible(c, x, y, w, 34)) c.button(PREFIX + id, label, x, y, w, 34, gold, true);
    }
}
