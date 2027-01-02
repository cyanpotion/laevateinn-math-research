package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexApprovals;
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
    private final StudioMcpSettings.Browser browser;

    StudioQuestions() { this(StudioMcpSettings.Browser.SYSTEM); }
    StudioQuestions(StudioMcpSettings.Browser browser) { this.browser = browser; }

    private static final Color PAPER = new Color(0xFFF7E2), INK = new Color(0x143E37), GOLD = new Color(0x915514);
    private final List<Entry> inbox = new ArrayList<>();
    private final StudioQuestionHistory history = new StudioQuestionHistory();
    final StudioInlineQuestions inline = new StudioInlineQuestions(inbox);
    private final StudioApprovalAccess tools = new StudioApprovalAccess();
    private Entry open;
    private int page, pages;

    static final class Entry {
        final UUID owner;
        final StudioQuestionScope scope;
        final int edition;
        boolean embedded;
        final boolean knownChat;
        StudioQuestionRecord saved;
        final String source;
        final String sourceTitle;
        final PaperStore store;
        final boolean drafts;
        final int chatThread;
        final List<String> documents;
        final Card card;
        final StudioToolApproval approval;
        final List<StudioChatInput> inputs = new ArrayList<>();
        int question;
        Status seen;
        boolean invalid, unavailable, dispatching;
        boolean openingUrl;

        Entry(ResearchSession room, UUID owner, String source, PaperStore store, Card card, StudioQuestionScope scope,
              int edition, int thread, List<String> documents) {
            this.scope = scope;
            this.edition = edition;
            this.knownChat = thread >= 0 && room.chat.dialogue.exists(thread);
            this.drafts = scope == StudioQuestionScope.CHAT || store != null && (!scope.publication() || edition > 0);
            this.chatThread = thread;
            this.documents = documents;
            this.owner = owner;
            this.store = store;
            this.source = source;
            this.sourceTitle = StudioQuestionSource.title(room, store, source, thread);
            this.card = card;
            approval = card.approval() == null ? null : new StudioToolApproval(card.approval(), room::questionUpdate);
            for (var ignored : card.questions()) inputs.add(new StudioChatInput());
            seen = card.status();
        }

        StudioChatInput input() { return inputs.get(question); }
        boolean late() {
            return drafts && card.status() == Status.EXPIRED && card.itemId() != null && !inputs.isEmpty()
                    && approval == null && card.mcp() == null && card.questions().stream().noneMatch(q -> q.secret());
        }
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
                    || room.network.damaged() || !route.equals(room.network.setting())
                    || room.advisor.selectedAccount().filter(owner::equals).isEmpty())
                throw new java.util.concurrent.CancellationException();
        }, room.language.texts().get("questions.directUnsupported"));
    }

    boolean approvalsEnabled() { return tools.enabled(); }

    void setApprovals(ResearchSession room, boolean enabled) {
        if (enabled == tools.enabled() || enabled && room.researchInProgress()) return;
        tools.set(enabled);
        room.chat.conversation.discard();
    }

    CodexApprovals.Display approvals(Consumer<Card> display) { return tools.display(display); }

    Consumer<Card> receive(ResearchSession room, UUID owner, String source) {
        return receive(room, owner, source, room.notebook.store());
    }

    Consumer<Card> receive(ResearchSession room, UUID owner, String source, PaperStore store) {
        return approvals(paper(room, owner, source, store, StudioQuestionScope.RESEARCH, 0, false));
    }

    Consumer<Card> discussion(ResearchSession room, UUID owner, String source, PaperStore store, int edition, boolean embedded) {
        return approvals(paper(room, owner, source, store, StudioQuestionScope.DISCUSSION, edition, embedded));
    }

    // Submission exchanges have their own approval and never share the paper's research composer.
    Consumer<Card> submission(ResearchSession room, UUID owner, String source, PaperStore store) {
        return submission(room, owner, source, store, StudioQuestionScope.SUBMISSION, 0);
    }

    Consumer<Card> submission(ResearchSession room, UUID owner, String source, PaperStore store,
                              StudioQuestionScope scope, int edition) {
        if (!scope.publication()) throw new IllegalArgumentException();
        return paper(room, owner, source, store, scope, edition, false);
    }

    private Consumer<Card> paper(ResearchSession room, UUID owner, String source, PaperStore store,
                                 StudioQuestionScope scope, int edition, boolean embedded) {
        return card -> {
            restrict(card, scope.publication());
            if (scope == StudioQuestionScope.PREPRINT) card.restrictInput(StudioPreprintThread::allowed);
            room.questionUpdate(() -> {
                var entry = new Entry(room, owner, source, store, card, scope, edition, -1, List.of());
                entry.embedded = embedded;
                add(room, entry);
            });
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
            room.questionUpdate(() -> add(room, new Entry(room, grant.account().id(), source, store, card,
                    StudioQuestionScope.CHAT, 0, grant.thread(), documents)));
        };
    }

    static boolean matches(ResearchSession room, Entry entry) {
        return room.advisor.selectedAccount().filter(entry.owner::equals).isPresent()
                && (!entry.knownChat || room.chat.dialogue.exists(entry.chatThread))
                && (entry.store == null || room.notebook != null && room.notebook.store() == entry.store);
    }

    private void add(ResearchSession room, Entry entry) {
        if (!matches(room, entry)) return;
        history.sync(room, inbox);
        for (int i = 0; i < inbox.size(); i++) {
            var old = inbox.get(i);
            if (old.card == entry.card) return;
            if (entry.card.itemId() == null || entry.card.itemId().isBlank()
                    || !entry.card.itemId().equals(old.card.itemId()) || entry.card.async() != old.card.async()
                    || old.scope != entry.scope || !old.owner.equals(entry.owner) || old.store != entry.store
                    || old.chatThread != entry.chatThread || old.edition != entry.edition || old.embedded != entry.embedded
                    || !old.documents.equals(entry.documents) || old.store != null && !old.source.equals(entry.source))
                continue;
            // A reconnected live request takes precedence over its local copy. Never answer it implicitly.
            if (!old.late() || entry.card.status() != Status.OPEN) return;
            if (old.card.questions().equals(entry.card.questions())) {
                entry.question = old.question;
                for (int j = 0; j < old.inputs.size(); j++) entry.inputs.get(j).replace(old.inputs.get(j).text());
            }
            entry.saved = old.saved;
            inbox.set(i, entry);
            if (open == old) open = entry;
            checkpoint(entry);
            return;
        }
        inbox.add(entry);
        inline.arrived(entry);
        checkpoint(entry);
    }

    void checkpoint(Entry entry) { history.checkpoint(entry, false); }

    void close(ResearchSession room) {
        tools.set(false);
        for (var entry : inbox) {
            if (entry.approval != null) entry.approval.clearPreview();
            else checkpoint(entry);
        }
        history.close();
    }

    boolean showing() { return open != null; }
    int count() { return inbox.size(); }

    boolean tick(ResearchSession room) {
        boolean changed = history.sync(room, inbox);
        changed |= inbox.removeIf(e -> {
            if (!matches(room, e)) return true;
            if (e.approval != null || e.card.status() != Status.SENT && e.card.status() != Status.DISMISSED)
                return false;
            history.checkpoint(e, true);
            inline.remember(e);
            return true;
        });
        if (!inbox.contains(open)) open = null;
        for (var entry : inbox) {
            if (entry.seen != entry.card.status()) {
                entry.seen = entry.card.status();
                checkpoint(entry);
                if (entry.approval != null && entry.seen != Status.OPEN) entry.approval.clearPreview();
                changed = true;
            }
        }
        return changed;
    }

    void type(String text) {
        if (open.editable() && writable()) {
            open.input().type(text);
            open.invalid = false;
            checkpoint(open);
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
            if (open.input().key(key, mods)) {
                open.invalid = false;
                checkpoint(open);
            }
        }
    }

    void scroll(double offset) {
        page = Math.clamp(page + (offset > 0 ? -1 : 1), 0, Math.max(0, pages - 1));
    }

    void press(ResearchSession room, String id) {
        if (id.startsWith(StudioInlineQuestions.PREFIX)) {
            if (open == null) inline.press(room, id.substring(StudioInlineQuestions.PREFIX.length()));
            return;
        }
        if ("questions_open".equals(id)) {
            tick(room);
            if (!inbox.isEmpty()) open = inbox.stream().filter(e -> e.approval != null && e.waiting())
                    .findFirst().orElse(inbox.getFirst());
            page = 0;
            return;
        }
        if (open == null) return;
        act(room, open, id);
    }

    void inlineAction(ResearchSession room, Entry entry, String action) {
        if (open != null || !inbox.contains(entry) || !StudioInlineQuestions.supports(entry)
                || !matches(room, entry)) return;
        if (action.equals("full")) {
            open = entry;
            page = 0;
        } else act(room, entry, "questions_" + action);
    }

    private void act(ResearchSession room, Entry entry, String id) {
        if (!matches(room, entry)) { tick(room); return; }
        var card = entry.card;
        switch (id) {
            case "questions_later" -> open = null;
            case "questions_more" -> {
                open = inbox.get((inbox.indexOf(entry) + 1) % inbox.size());
                page = 0;
            }
            case "questions_prev" -> scroll(1);
            case "questions_next" -> scroll(-1);
            case "questions_tool_allow", "questions_tool_decline", "questions_tool_cancel" -> {
                if (entry.approval == null || !entry.waiting() || !approvalsEnabled()) return;
                var reply = entry.approval.choose(id, page);
                if (reply != null) dispatch(room, entry, reply);
            }
            case "questions_back", "questions_forward" -> {
                int next = entry.question + (id.endsWith("back") ? -1 : 1);
                if (next < 0 || next >= entry.inputs.size()) return;
                entry.question = next;
                checkpoint(entry);
                page = 0;
                entry.invalid = false;
            }
            case "questions_plan", "questions_revise" -> {
                if (!card.plan() || !entry.drafts) return;
                String key = id.equals("questions_plan") ? "plan.acceptText" : "plan.reviseText";
                String draft = room.language.texts().get(key) + "\n\n> " + card.notice().replace("\n", "\n> ");
                insert(room, entry, draft);
            }
            case "questions_mcp_open" -> {
                if (card.mcp() == null || !card.mcp().url() || !entry.waiting() || entry.openingUrl) return;
                entry.openingUrl = true;
                Thread.startVirtualThread(() -> {
                    boolean opened = false;
                    try {
                        var uri = card.mcp().authorizationUrl();
                        if (uri != null && card.status() == Status.OPEN
                                && room.advisor.selectedAccount().filter(entry.owner::equals).isPresent()) {
                            browser.open(uri);
                            opened = true;
                        }
                    } catch (java.io.IOException | RuntimeException ignored) {
                        // Browser errors can contain the entire authorization URL.
                    } finally {
                        boolean failed = !opened;
                        room.questionUpdate(() -> {
                            entry.openingUrl = false;
                            entry.unavailable = failed;
                        });
                    }
                });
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
                int invalid = answers.isEmpty() ? -1 : card.invalidAnswer(answers);
                if (invalid >= 0) {
                    entry.question = invalid;
                    checkpoint(entry);
                    entry.invalid = true;
                    page = 0;
                    return;
                }
                if (entry.late()) {
                    if (answers.isEmpty()) { remove(entry); return; }
                    if (insert) insert(room, entry, card.draft(answers));
                    return;
                }
                if (card.status() != Status.OPEN) return;
                dispatch(room, entry, () -> card.submit(answers));
            }
            case "questions_close" -> {
                // A stale dismissal cannot silently abandon a live server request.
                if (!entry.dispatching && card.status() != Status.SENDING && (card.status() != Status.OPEN
                        || entry.inputs.isEmpty() && card.mcp() == null && entry.approval == null)) remove(entry);
            }
            default -> {
                if (entry.editable() && id.startsWith("questions_choice_")) {
                    int index = Integer.parseInt(id.substring("questions_choice_".length()));
                    var options = card.questions().get(entry.question).options();
                    if (index >= 0 && index < options.size()) {
                        entry.choose(options.get(index).label());
                        checkpoint(entry);
                    }
                }
            }
        }
    }

    // Reserve the first click on the game thread before scheduling the blocking transport.
    private void dispatch(ResearchSession room, Entry entry, Runnable reply) {
        entry.dispatching = true;
        history.checkpoint(entry, true);
        Thread.startVirtualThread(() -> {
            try {
                reply.run();
            } finally {
                room.questionUpdate(() -> {
                    entry.dispatching = false;
                    if (inbox.contains(entry) && matches(room, entry)) checkpoint(entry);
                });
            }
        });
    }

    // Local drafts still require the normal send action and its own authorization.
    private void insert(ResearchSession room, Entry entry, String text) {
        entry.unavailable = true;
        if (!matches(room, entry) || !StudioDialogue.safe(text)) return;
        if (entry.chatThread >= 0) {
            if (!room.chatOpen() || room.chatInputScope() != entry.chatThread) {
                if (!entry.late() || !room.chat.reopenForAnswer(room, entry.chatThread)) return;
            }
            var attachments = room.chat.attachments();
            var paper = attachments.manuscript(room, entry.owner);
            if (entry.store == null ? paper != null
                    : paper == null || paper.store() != entry.store || !paper.id().equals(entry.source)) return;
            if (entry.documents.equals(materials(attachments.documents()))
                    && room.chat.answerDraft(entry.chatThread, text)) {
                if (entry.late() && entry.documents.isEmpty()) room.chat.dialogue.saveDraft();
                remove(entry);
            }
        } else if (entry.store != null && room.progress.isEmpty()) {
            try {
                if (entry.scope.publication() && !entry.late()) return;
                boolean sameDesk = room.paper != null && entry.source.equals(room.paper.id())
                        && (entry.scope == StudioQuestionScope.SUBMISSION && room.submissionOpen()
                        || entry.scope == StudioQuestionScope.PREPRINT && room.preprintOpen());
                if (entry.late() && !sameDesk)
                    room.openQuestionPaper(entry.source, entry.scope.publication());
                if (room.paper == null || !room.paper.id().equals(entry.source) || !room.progress.isEmpty()
                        || entry.scope != StudioQuestionScope.RESEARCH && room.edition != entry.edition) return;
                if (entry.scope.publication()) {
                    if (room.screen == ResearchSession.Screen.RESEARCH) {
                        var requested = open;
                        var answers = entry.inputs.stream().map(StudioChatInput::text).toList();
                        Runnable ready = () -> {
                            if (requested == open && inbox.contains(entry) && matches(room, entry)
                                    && answers.equals(entry.inputs.stream().map(StudioChatInput::text).toList()))
                                publicationDraft(room, entry, text);
                        };
                        if (entry.scope == StudioQuestionScope.SUBMISSION) StudioSubmissionDesk.open(room, ready);
                        else StudioPreprintEntry.open(room, ready);
                    } else publicationDraft(room, entry, text);
                } else if (entry.scope == StudioQuestionScope.DISCUSSION) {
                    room.previewDiscussion(entry.embedded, "\n\n" + text);
                    if (room.formOpen()) remove(entry);
                } else if (StudioConversationDesk.editable(room)) {
                    var composer = room.conversation.current(room).composer;
                    if (composer.hasContent() || composer.hasCitation() || composer.attachments.privateContent()) return;
                    composer.input.replace(text);
                    remove(entry);
                }
            } catch (java.io.IOException | IllegalStateException unavailable) {
                // Leave the card intact when the original paper, editor or approval cannot be reopened.
            }
        }
    }

    private void publicationDraft(ResearchSession room, Entry entry, String text) {
        if (room.paper == null || !entry.source.equals(room.paper.id()) || entry.edition != room.edition
                || !room.progress.isEmpty() || room.formOpen()) return;
        if (entry.scope == StudioQuestionScope.SUBMISSION && room.submissionOpen() && room.submission.answerDraft(text)
                || entry.scope == StudioQuestionScope.PREPRINT && room.preprintOpen() && room.preprint.answerDraft(text))
            remove(entry);
    }

    private void remove(Entry entry) {
        history.checkpoint(entry, true);
        inline.remember(entry);
        inbox.remove(entry);
        if (open == entry) open = null;
    }

    void badge(StudioCanvas c) {
        if (inbox.isEmpty()) return;
        var label = c.tr(inbox.stream().anyMatch(e -> e.approval != null && e.waiting())
                ? "nativeApproval.inbox" : "questions.inbox");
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
        String heading = entry.approval != null ? c.tr("nativeApproval.title")
                : card.plan() ? c.tr("plan.heading")
                : form != null ? c.tr(form.url() ? "mcp.url" : "mcp.form")
                : notice ? c.tr("questions.update")
                : card.async() ? c.tr("questions.continues")
                : card.blocking() ? c.tr("questions.waiting")
                : c.tr("questions.requested");
        c.title(heading, 174, 114, 29, INK);
        String source = StudioQuestionSource.label(c.language, entry.scope, entry.edition, entry.sourceTitle);
        c.boundedText(source, 618, 111, 18, 420, GOLD);
        if (inbox.size() > 1) c.button("questions_more", c.tr("questions.more") + " · " + count(),
                1058, 79, 204, 48, false, true);
        if (entry.approval != null) {
            pages = entry.approval.paint(c, page, approvalsEnabled(), entry.dispatching);
            page = Math.min(page, pages - 1);
            return;
        }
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
            if (form.url()) {
                if (!entry.openingUrl) c.button("questions_mcp_open", c.tr("ui.mcp.openBrowser"),
                        176, 590, 267, 52, true, true);
                c.text(c.tr(entry.unavailable ? "ui.mcp.browserFailed" : "ui.mcp.webHint"), 176, 719, 20, GOLD);
            } else c.text(c.tr("mcp.formHint"), 176, 719, 20, GOLD);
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
