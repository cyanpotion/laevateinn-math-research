package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpForm.Action;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Card;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Status;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseQuestions;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE;

/** An inbox on the game thread. Never switches papers or steals focus when a message arrives. */
final class StudioQuestions {
    private static final Color PAPER = new Color(0xFFF7E2), INK = new Color(0x143E37), GOLD = new Color(0x915514);
    private final List<Entry> inbox = new ArrayList<>();
    private Entry open;
    private int page, pages;

    private static final class Entry {
        final UUID owner;
        final String source;
        final PaperStore store;
        final boolean drafts;
        final int chatThread;
        final List<String> documents;
        final Card card;
        final List<StudioChatInput> inputs = new ArrayList<>();
        int question;
        Status seen;
        boolean invalid, unavailable, dispatching;

        Entry(UUID owner, String source, PaperStore store, Card card, boolean drafts, int thread, List<String> documents) {
            this.drafts = drafts;
            this.chatThread = thread;
            this.documents = documents;
            this.owner = owner;
            this.store = store;
            this.source = source;
            this.card = card;
            for (var ignored : card.questions()) inputs.add(new StudioChatInput());
            seen = card.status();
        }

        StudioChatInput input() { return inputs.get(question); }
        boolean late() { return drafts && card.async() && !inputs.isEmpty() && card.status() == Status.EXPIRED; }
        boolean waiting() { return !dispatching && (card.status() == Status.OPEN || late()); }
        boolean editable() { return waiting() && !inputs.isEmpty(); }

        boolean selected(String choice) {
            return card.mcp() != null && card.mcp().multiple(question)
                    ? input().text().lines().anyMatch(choice::equals) : input().text().equals(choice);
        }

        void choose(String choice) {
            if (card.mcp() != null && card.mcp().multiple(question)) {
                var values = new ArrayList<>(input().text().lines().toList());
                if (!values.remove(choice)) values.add(choice);
                input().replace(String.join("\n", values));
            } else if (card.mcp() != null && !card.mcp().required(question) && selected(choice)) {
                input().replace("");
            } else input().replace(choice);
            invalid = false;
        }
    }

    ResponseQuestions.Channel direct(ResearchSession room, UUID owner, Consumer<Card> display) {
        var route = room.network.setting();
        long grant;
        try {
            grant = room.advisor.selectedGrantRevision();
        } catch (Advisor.Notice noAccount) {
            // A closed or unconfigured roster cannot authorize an interactive tool.
            return null;
        }
        return new ResponseQuestions.Channel(display, StudioDialogue::safe, () -> {
            if (room.advisor.selectedGrantRevision() != grant || !room.execution.current()
                    || !room.execution.debugEnabled() || room.network.damaged() || !route.equals(room.network.setting())
                    || room.advisor.selectedAccount().filter(owner::equals).isEmpty())
                throw new java.util.concurrent.CancellationException();
        }, room.language.texts().get("questions.directUnsupported"));
    }

    Consumer<Card> receive(ResearchSession room, UUID owner, String source) {
        return receive(room, owner, source, room.notebook.store());
    }

    Consumer<Card> receive(ResearchSession room, UUID owner, String source, PaperStore store) {
        return card -> {
            restrict(card, false);
            room.questionUpdate(() -> inbox.add(new Entry(owner, source, store, card, store != null, -1, List.of())));
        };
    }

    // Submission exchanges have their own approval and never share the paper's research composer.
    Consumer<Card> submission(ResearchSession room, UUID owner, String source, PaperStore store) {
        return card -> {
            restrict(card, true);
            room.questionUpdate(() -> inbox.add(new Entry(owner, source, store, card, false, -1, List.of())));
        };
    }

    private static void restrict(Card card, boolean submission) {
        if (card.mcp() != null || submission) card.restrictInput(StudioSubmissionModel::safe);
        else if (!card.direct()) card.restrictInput(StudioDialogue::safe);
    }

    private static List<String> materials(List<ChatDocument> documents) {
        return documents.stream().map(doc -> doc.digest() + "/" + doc.page()).toList();
    }

    Consumer<Card> chat(ResearchSession room, StudioChatTransport.Approval grant, String source,
                        Consumer<String> confirmed) {
        return card -> {
            restrict(card, false);
            card.onConfirmation(confirmed);
            var store = grant.manuscript() == null ? null : grant.manuscript().store();
            var documents = materials(grant.documents());
            room.questionUpdate(() -> inbox.add(new Entry(grant.account().id(), source, store, card, true,
                    grant.thread(), documents)));
        };
    }

    private static boolean matches(ResearchSession room, Entry entry) {
        return room.advisor.selectedAccount().filter(entry.owner::equals).isPresent()
                && (entry.store == null || room.notebook != null && room.notebook.store() == entry.store);
    }

    boolean showing() { return open != null; }
    int count() { return inbox.size(); }

    boolean tick(ResearchSession room) {
        if (inbox.isEmpty()) return false;
        boolean changed = inbox.removeIf(e -> !matches(room, e)
                || e.card.status() == Status.SENT || e.card.status() == Status.DISMISSED);
        if (!inbox.contains(open)) open = null;
        for (var entry : inbox) {
            if (entry.seen != entry.card.status()) {
                entry.seen = entry.card.status();
                changed = true;
            }
        }
        return changed;
    }

    void type(String text) {
        if (open.editable() && writable()) {
            open.input().type(text);
            open.invalid = false;
        }
    }

    private boolean writable() {
        var q = open.card.questions().get(open.question);
        return q.options().isEmpty() || q.other();
    }

    void key(int key, int mods) {
        if (key == GLFW_KEY_ESCAPE) open = null;
        else if (open.editable() && writable()) {
            var q = open.card.questions().get(open.question);
            if (q.secret() && (key == org.lwjgl.glfw.GLFW.GLFW_KEY_C || key == org.lwjgl.glfw.GLFW.GLFW_KEY_X)) return;
            if (open.input().key(key, mods)) open.invalid = false;
        }
    }

    void scroll(double offset) {
        page = Math.clamp(page + (offset > 0 ? -1 : 1), 0, Math.max(0, pages - 1));
    }

    void press(ResearchSession room, String id) {
        if ("questions_open".equals(id)) {
            tick(room);
            if (!inbox.isEmpty()) open = inbox.getFirst();
            page = 0;
            return;
        }
        if (open == null) return;
        var entry = open;
        if (!matches(room, entry)) { remove(entry); return; }
        var card = entry.card;
        switch (id) {
            case "questions_later" -> open = null;
            case "questions_more" -> {
                open = inbox.get((inbox.indexOf(entry) + 1) % inbox.size());
                page = 0;
            }
            case "questions_prev" -> scroll(1);
            case "questions_next" -> scroll(-1);
            case "questions_back", "questions_forward" -> {
                int next = entry.question + (id.endsWith("back") ? -1 : 1);
                if (next < 0 || next >= entry.inputs.size()) return;
                entry.question = next;
                page = 0;
                entry.invalid = false;
            }
            case "questions_plan", "questions_revise" -> {
                if (!card.plan() || !entry.drafts) return;
                String key = id.equals("questions_plan") ? "plan.acceptText" : "plan.reviseText";
                String draft = room.language.texts().get(key) + "\n\n> " + card.notice().replace("\n", "\n> ");
                insert(room, entry, draft);
            }
            case "questions_mcp_accept", "questions_mcp_decline", "questions_mcp_cancel" -> {
                if (card.mcp() == null || !entry.waiting()) return;
                Action decision = switch (id) {
                    case "questions_mcp_accept" -> Action.ACCEPT;
                    case "questions_mcp_decline" -> Action.DECLINE;
                    default -> Action.CANCEL;
                };
                var values = decision == Action.ACCEPT
                        ? entry.inputs.stream().map(StudioChatInput::text).toList() : List.<String>of();
                int invalid = decision == Action.ACCEPT ? card.invalidMcpField(values) : -1;
                if (invalid >= 0) {
                    entry.question = invalid;
                    entry.invalid = true;
                    page = 0;
                    return;
                }
                dispatch(room, entry, () -> card.respond(decision, values));
            }
            case "questions_send", "questions_insert", "questions_cancel" -> {
                if (card.mcp() != null || !entry.editable()) return;
                boolean insert = id.equals("questions_insert");
                if (!id.equals("questions_cancel") && insert != entry.late()) return;
                var answers = id.endsWith("cancel") ? List.<String>of()
                        : entry.inputs.stream().map(StudioChatInput::text).toList();
                for (int i = 0; i < answers.size(); i++) {
                    if (answers.get(i).isBlank() || !card.permitted(answers.get(i))) {
                        entry.question = i;
                        entry.invalid = true;
                        page = 0;
                        return;
                    }
                }
                if (entry.late()) {
                    if (answers.isEmpty()) { remove(entry); return; }
                    if (insert) insert(room, entry, card.followUp(answers));
                    return;
                }
                if (card.status() != Status.OPEN) return;
                dispatch(room, entry, () -> card.submit(answers));
            }
            case "questions_close" -> {
                // A stale dismissal cannot silently abandon a live server request.
                if (!entry.dispatching && card.status() != Status.SENDING && (card.status() != Status.OPEN
                        || entry.inputs.isEmpty() && card.mcp() == null)) remove(entry);
            }
            default -> {
                if (entry.editable() && id.startsWith("questions_choice_")) {
                    int index = Integer.parseInt(id.substring("questions_choice_".length()));
                    var options = card.questions().get(entry.question).options();
                    if (index >= 0 && index < options.size()) entry.choose(options.get(index).label());
                }
            }
        }
    }

    // Reserve the first click on the game thread before scheduling the blocking transport.
    private void dispatch(ResearchSession room, Entry entry, Runnable reply) {
        entry.dispatching = true;
        Thread.startVirtualThread(() -> {
            try {
                reply.run();
            } finally {
                room.questionUpdate(() -> entry.dispatching = false);
            }
        });
    }

    // Local drafts still require the normal send action and its own authorization.
    private void insert(ResearchSession room, Entry entry, String text) {
        entry.unavailable = true;
        if (!matches(room, entry) || !StudioDialogue.safe(text)) return;
        if (entry.chatThread >= 0) {
            if (!room.chatOpen() || room.chatInputScope() != entry.chatThread) return;
            var attachments = room.chat.attachments();
            var paper = attachments.manuscript(room, entry.owner);
            if (entry.store == null ? paper != null
                    : paper == null || paper.store() != entry.store || !paper.id().equals(entry.source)) return;
            if (entry.documents.equals(materials(attachments.documents()))
                    && room.chat.answerDraft(entry.chatThread, text)) remove(entry);
        } else if (entry.store != null && StudioConversationDesk.editable(room) && room.paper.id().equals(entry.source)) {
            var composer = room.conversation.current(room).composer;
            if (composer.hasContent() || composer.hasCitation() || composer.attachments.privateContent()) return;
            composer.input.replace(text);
            remove(entry);
        }
    }

    private void remove(Entry entry) {
        inbox.remove(entry);
        if (open == entry) open = null;
    }

    void badge(StudioCanvas c) {
        if (inbox.isEmpty()) return;
        var label = c.tr("questions.inbox");
        c.button("questions_open", label + " · " + count(), 966, 26, 178, 46, true, true);
    }

    private record Row(String text, int option) {}

    void paint(StudioCanvas c) {
        var entry = open;
        var card = entry.card;
        boolean notice = entry.inputs.isEmpty();
        boolean waiting = entry.waiting();
        var q = notice ? null : card.questions().get(entry.question);
        c.g.setColor(PAPER);
        c.g.fillRoundRect(122, 52, 1196, 796, 28, 28);
        var form = card.mcp();
        String heading = card.plan() ? c.tr("plan.heading")
                : form != null ? c.tr(form.url() ? "mcp.url" : "mcp.form")
                : notice ? c.tr("questions.update")
                : card.async() ? c.tr("questions.continues")
                : card.blocking() ? c.tr("questions.waiting")
                : c.tr("questions.requested");
        c.title(heading, 174, 114, 29, INK);
        c.text(c.fitLabel(entry.source, 18, 420), 618, 111, 18, GOLD);
        if (inbox.size() > 1) c.button("questions_more", c.tr("questions.more") + " · " + count(),
                1058, 79, 204, 48, false, true);
        var rows = new ArrayList<Row>();
        String prompt = notice ? card.notice() : (q.header().isBlank() ? "" : q.header() + "\n") + q.title();
        if (form != null && !notice) prompt = card.notice() + "\n" + prompt;
        if (card.mcpNotice()) prompt = c.caption(prompt);
        for (var line : c.wrap(prompt, 998, 22, Integer.MAX_VALUE)) rows.add(new Row(line, -1));
        if (!notice) for (int i = 0; i < q.options().size(); i++) {
            var option = q.options().get(i);
            String description = option.description().isBlank() ? "" : " — " + option.description();
            for (var line : c.wrap(option.label() + description, 992, 21, Integer.MAX_VALUE)) rows.add(new Row(line, i));
        }
        pages = Math.max(1, (rows.size() + 8) / 9);
        page = Math.min(page, pages - 1);
        int previous = -1;
        for (int i = page * 9; i < Math.min(rows.size(), page * 9 + 9); i++) {
            var row = rows.get(i);
            int y = 148 + (i % 9) * 41;
            boolean selected = row.option >= 0 && !q.secret() && entry.selected(q.options().get(row.option).label());
            if (row.option >= 0) {
                c.g.setColor(new Color(selected ? 0xFFDD95 : 0xF0E8D4));
                c.g.fillRoundRect(169, y, 1096, 39, 9, 9);
                if (previous != row.option) c.text((row.option + 1) + ".", 182, y + 28, 19, GOLD);
                if (waiting) c.area("questions_choice_" + row.option, 169, y, 1096, 39, true);
            }
            c.text(row.text, 240, y + 28, row.option >= 0 ? 21 : 22, INK);
            previous = row.option;
        }
        if (page > 0) c.button("questions_prev", "‹", 1064, 526, 48, 39, false, true);
        if (pages > 1) c.text((page + 1) + " / " + pages, 1120, 552, 17, INK);
        if (page + 1 < pages) c.button("questions_next", "›", 1210, 526, 48, 39, false, true);
        if (!notice) {
            String hint = entry.invalid ? c.tr(!entry.input().text().isBlank()
                    ? "questions.directPrivate" : "questions.required")
                    : q.secret() ? c.tr("questions.private")
                    : writable() ? c.tr("questions.optional")
                    : c.tr("questions.choose");
            if (form != null) {
                hint = entry.invalid ? c.tr("mcp.invalid") : c.tr(form.required(entry.question)
                        ? "mcp.required" : "mcp.optional");
                if (form.multiple(entry.question)) hint += " · " + c.tr("mcp.multiple");
            }
            c.text((entry.question + 1) + " / " + entry.inputs.size() + "    " + hint, 176, 553, 20, GOLD);
            c.g.setColor(Color.WHITE);
            c.g.fillRoundRect(169, 576, 1096, 92, 12, 12);
            if (q.secret()) {
                c.text(entry.input().text().isEmpty() ? "" : "••••••", 192, 626, 22, INK);
            } else entry.input().paint(c, 187, 586, 1052, 73, writable() && waiting, true);
        }
        if (card.plan() && entry.drafts) {
            c.text(c.tr("plan.hint"), 176, 606, 20, INK);
            c.text(c.tr("plan.scope"), 176, 645, 20, INK);
            if (entry.unavailable) c.text(c.tr("plan.unavailable"), 176, 701, 19, GOLD);
        } else if (!waiting) {
            String status = switch (card.status()) {
                case OPEN, SENDING -> c.tr(card.direct() ? "questions.directPending" : "questions.sending");
                case SENT -> c.tr("questions.sent");
                case UNCERTAIN -> c.tr("questions.uncertain");
                default -> c.tr("questions.expired");
            };
            if (!notice || form != null) c.text(status, 176, 719, 20, GOLD);
        } else if (form != null) {
            c.text(c.tr(form.url() ? "mcp.urlHint" : "mcp.formHint"), 176, 719, 20, GOLD);
        } else if (entry.late()) {
            String note = entry.unavailable
                    ? c.tr("questions.unavailable")
                    : c.tr("questions.ended");
            c.text(note, 176, 719, 20, GOLD);
        } else if (card.async() && !notice) {
            c.text(c.tr(card.direct() ? "questions.directAsync" : "questions.active"), 176, 719, 20, GOLD);
        }
        c.button("questions_later", c.tr("questions.later"), 172, 759, 144, 52, false, true);
        if (entry.question > 0) c.button("questions_back", c.tr("questions.previous"), 335, 759, 146, 52, false, true);
        if (entry.question + 1 < entry.inputs.size())
            c.button("questions_forward", c.tr("questions.next"), 497, 759, 146, 52, false, true);
        if (card.plan() && entry.drafts) {
            c.button("questions_close", c.tr("plan.skip"), 598, 759, 170, 52, false, true);
            c.button("questions_revise", c.tr("plan.revise"), 791, 759, 212, 52, false, true);
            c.button("questions_plan", c.tr("plan.accept"), 1026, 759, 236, 52, true, true);
        } else if (waiting && form != null) {
            c.button("questions_mcp_cancel", c.tr("mcp.cancel"), 707, 759, 156, 52, false, true);
            c.button("questions_mcp_decline", c.tr("mcp.decline"), 885, 759, 156, 52, false, true);
            c.button("questions_mcp_accept", c.tr("mcp.accept"), 1060, 759, 202, 52, true, true);
        } else if (waiting && !notice) {
            c.button("questions_cancel", c.tr("questions.skip"), 885, 759, 156, 52, false, true);
            c.button(entry.late() ? "questions_insert" : "questions_send", entry.late() ? c.tr("questions.insert")
                    : c.tr("questions.submit"), 1060, 759, 202, 52, true, true);
        } else if (!entry.dispatching && card.status() != Status.SENDING) {
            c.button("questions_close", c.tr("questions.dismiss"), 1060, 759, 202, 52, true, true);
        }
    }
}
