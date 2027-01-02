package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Binding;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Entry;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Snapshot;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

/** Local desktop controls. Native receipts never select another conversation or send a turn. */
final class StudioThreadPanel {
    @FunctionalInterface interface Connect {
        StudioThreadOperations open(ResearchSession s, Binding binding, Runnable verify) throws IOException;
    }
    @FunctionalInterface private interface Action {
        Snapshot call(StudioThreadOperations backend) throws IOException, InterruptedException;
    }

    enum Page { HOME, LOCAL, NATIVE, QUEUE, REMOVE, REVERT, RESET }
    static final int ROWS = 5;

    private record Visit(int thread, StudioChatTransport.Conversation transport, List<Turn> turns,
                         StudioProviders.Manuscript paper) {
        boolean desk() { return transport == null; }

        boolean matches(ResearchSession s) {
            if (desk()) return paper != null && StudioConversationDesk.editable(s) && !s.automating()
                    && s.progress.isEmpty() && paper.store() == s.notebook.store() && paper.id().equals(s.paper.id())
                    && s.advisor.selectedAccount().filter(paper.owner()::equals).isPresent();
            return s.chatOpen() && thread == s.chat.dialogue.current() && transport == s.chat.conversation
                    && turns == s.chat.dialogue.turns() && !s.chat.busy();
        }

        @Override public String toString() { return "Visit[chat]"; }
    }

    private final Connect connect;
    private volatile Visit visit;
    private Thread worker;
    private boolean writing;
    private Page page;
    private Snapshot snapshot;
    private Binding checkpoint;
    private int first, selected;
    private String notice;

    StudioThreadPanel() { this(StudioThreadBackend::open); }
    StudioThreadPanel(Connect connect) { this.connect = connect; }

    boolean showing() { return visit != null; }
    boolean working() { return worker != null; }

    void close() {
        visit = null;
        if (worker != null) worker.interrupt();
        worker = null;
        writing = false;
        snapshot = null;
        checkpoint = null;
    }

    void escape() {
        if (!showing() || writing) return;
        if (page == Page.HOME || worker != null) close();
        else if (page == Page.REMOVE) page = Page.QUEUE;
        else if (page == Page.REVERT) page = snapshot == null ? Page.LOCAL : Page.NATIVE;
        else show(Page.HOME, null);
    }

    private void show(Page page, Snapshot snapshot) {
        this.page = page;
        this.snapshot = snapshot;
        first = 0;
        notice = "";
    }

    private boolean nativeAvailable(ResearchSession s) {
        if (visit.desk()) return visit.matches(s) && checkpoint != null && !s.accounts.saving();
        return visit.matches(s) && s.chat.viaCodex(s) && s.chat.dialogue.canRestore(s)
                && s.progress.isEmpty() && !s.accounts.saving() && StudioChat.sendBlock(s).isEmpty();
    }

    private Binding binding(ResearchSession s) {
        return visit.desk() ? checkpoint : s.chat.dialogue.binding();
    }

    private void openDesk(ResearchSession s) {
        if (!StudioConversationDesk.editable(s) || s.automating() || !s.progress.isEmpty()) return;
        StudioProviders.Manuscript paper = null;
        try {
            paper = CoordinatorCheckpoint.select(s);
            checkpoint = CoordinatorCheckpoint.read(paper);
        } catch (IOException | RuntimeException unavailable) {
            checkpoint = null;
        }
        visit = new Visit(0, null, List.of(), paper);
        show(Page.HOME, null);
    }

    void press(ResearchSession s, String id) {
        if (!showing()) {
            if (id.equals("desk_threads")) { openDesk(s); return; }
            if (!id.equals("chat_threads") || !s.chatOpen()) return;
            s.chat.deselect();
            visit = new Visit(s.chat.dialogue.current(), s.chat.conversation, s.chat.dialogue.turns(), null);
            show(Page.HOME, null);
            return;
        }
        if (id.equals("threads_back") || id.equals("threads_cancel")) { escape(); return; }
        if (worker != null) return;
        if (!visit.matches(s) || snapshot != null && (!nativeAvailable(s)
                || !snapshot.binding().equals(binding(s)))) {
            close();
            return;
        }
        var chat = s.chat;
        switch (id) {
            case "threads_local" -> show(Page.LOCAL, null);
            case "threads_reset" -> {
                if (visit.desk() && nativeAvailable(s)) show(Page.RESET, null);
            }
            case "threads_resume" -> inspect(s, null);
            case "threads_native" -> inspect(s, Page.NATIVE);
            case "threads_queue", "threads_refresh" -> inspect(s, Page.QUEUE);
            case "threads_prev" -> first = Math.max(0, first - ROWS);
            case "threads_next" -> { if (count() - first > ROWS) first += ROWS; }
            case "threads_add" -> edit(s, null);
            case "threads_confirm" -> {
                if (page == Page.RESET) {
                    var paper = visit.paper;
                    var previous = checkpoint;
                    run(s, true, ignored -> {
                        if (!paper.equals(CoordinatorCheckpoint.select(s))) throw new IOException();
                        CoordinatorCheckpoint.replace(paper, previous, null);
                        return new Snapshot(previous, List.of(), List.of());
                    }, ignored -> {
                        s.conversation.current(s).notice = s.language.texts().get("threads.resetDone");
                        close();
                    });
                } else if (page == Page.REVERT) {
                    if (snapshot == null) branch(s, null);
                    else {
                        var before = snapshot.turnIds().get(nativeIndex());
                        run(s, true, api -> api.revert(before), after -> branch(s, after.binding()));
                    }
                } else if (page == Page.REMOVE) {
                    var entry = snapshot.queue().get(selected);
                    run(s, true, api -> api.delete(entry), after -> queue(after, selected));
                }
            }
            default -> {
                int row = Integer.parseInt(id.substring(id.lastIndexOf('_') + 1));
                if (row < first || row >= count() || row - first >= ROWS) return;
                if (id.startsWith("threads_turn_") && (page == Page.LOCAL || page == Page.NATIVE)) {
                    selected = (visit.desk() ? count() : visit.turns.size()) - 1 - row;
                    page = Page.REVERT;
                    return;
                }
                if (page != Page.QUEUE) return;
                var entry = snapshot.queue().get(row);
                if (id.startsWith("threads_edit_")) edit(s, entry);
                else if (id.startsWith("threads_remove_")) { selected = row; page = Page.REMOVE; }
                else if (id.startsWith("threads_take_")) {
                    if (!draftEmpty(s)) { notice = "threads.draftBusy"; return; }
                    if (!StudioDialogue.safe(entry.text())) { notice = "threads.unsafe"; return; }
                    if (visit.desk()) {
                        // The desk has no durable draft. Keep its original queue entry until explicit removal.
                        run(s, false, StudioThreadOperations::inspect, after -> {
                            if (!after.queue().contains(entry) || !draftEmpty(s)) {
                                show(Page.QUEUE, after);
                                notice = "threads.changed";
                                return;
                            }
                            s.conversation.current(s).composer.input.replace(entry.text());
                            resume(s, after.binding(), "threads.taken");
                        });
                    } else if (chat.answerDraft(visit.thread, entry.text())) {
                        var archive = chat.dialogue.saveQueueDraft();
                        if (archive == null) { notice = "threads.copyOnly"; return; }
                        run(s, true, api -> {
                            if (!archive.saved()) throw new IOException();
                            return api.take(entry);
                        }, after -> resume(s, after.binding(), "threads.taken"));
                    }
                } else if (id.startsWith("threads_up_") || id.startsWith("threads_down_")) {
                    int to = row + (id.startsWith("threads_up_") ? -1 : 1);
                    if (to < 0 || to >= count()) return;
                    var ids = new ArrayList<>(snapshot.queue().stream().map(Entry::id).toList());
                    Collections.swap(ids, row, to);
                    run(s, true, api -> api.reorder(ids), after -> queue(after, to));
                }
            }
        }
    }

    private boolean draftEmpty(ResearchSession s) {
        if (!visit.desk()) return s.chat.blankDraft();
        var editor = s.conversation.current(s).composer;
        return !editor.hasContent() && !editor.hasCitation() && !editor.attachments.busy();
    }

    private void inspect(ResearchSession s, Page destination) {
        run(s, false, StudioThreadOperations::inspect, after -> {
            if (destination == null) resume(s, after.binding(), "threads.ready");
            else if (destination == Page.NATIVE && !after.queue().isEmpty()) {
                show(Page.QUEUE, after);
                notice = "threads.clearQueue";
            } else show(destination, after);
        });
    }

    private void resume(ResearchSession s, Binding binding, String key) {
        if (visit.desk()) {
            s.conversation.current(s).notice = s.language.texts().get(
                    key.equals("threads.taken") ? "threads.deskTaken" : "threads.deskReady");
            close();
            return;
        }
        var chat = s.chat;
        chat.conversation.restore(binding, chat.dialogue.current(), chat.dialogue.context());
        chat.hint = s.language.texts().get(key);
        close();
    }

    private void branch(ResearchSession s, Binding binding) {
        if (visit.desk()) {
            s.conversation.current(s).notice = s.language.texts().get("threads.deskRollback");
            close();
            return;
        }
        var chat = s.chat;
        Instant startedAt = Instant.now();
        if (binding != null) {
            try {
                var account = StudioConsent.previewAccount(s.advisor.profiles());
                String settings = StudioThreadBackend.settings(s, account, s.advisor.resolveChoice(chat.dialogue.choice()),
                        chat.dialogue.autoSearch(), startedAt);
                binding = new Binding(binding.request(), binding.thread(), binding.digest(), settings);
            } catch (IOException | RuntimeException changed) {
                show(Page.HOME, null);
                notice = "threads.changed";
                return;
            }
        }
        chat.dialogue.branch(selected, startedAt, binding);
        chat.sync(s);
        if (binding != null) resume(s, binding, "threads.rolledBack");
        else {
            chat.hint = s.language.texts().get("threads.branched");
            close();
        }
    }

    private void queue(Snapshot after, int row) {
        show(Page.QUEUE, after);
        first = Math.max(0, Math.min(row, after.queue().size() - 1)) / ROWS * ROWS;
        notice = "threads.updated";
    }

    private void edit(ResearchSession s, Entry entry) {
        edit(s, entry, entry == null ? "" : entry.text(), "threads.form");
    }

    private void edit(ResearchSession s, Entry entry, String initial, String instruction) {
        var origin = visit;
        var label = s.language.texts();
        s.form.request(label.get(entry == null ? "threads.add" : "threads.edit") + "  ·  "
                + label.get(instruction), initial, text -> {
            if (origin != visit) return;
            if (!nativeAvailable(s) || !snapshot.binding().equals(binding(s))) {
                show(Page.HOME, null);
                notice = "threads.changed";
                return;
            }
            if (!StudioDialogue.safe(text)) {
                edit(s, entry, text, "threads.unsafe");
                return;
            }
            int row = entry == null ? count() : snapshot.queue().indexOf(entry);
            run(s, true, api -> entry == null ? api.add(text) : api.update(entry, text),
                    after -> queue(after, row));
        });
    }

    private void run(ResearchSession s, boolean mutate, Action action, Consumer<Snapshot> apply) {
        if (!nativeAvailable(s) || worker != null) { notice = "threads.changed"; return; }
        var origin = visit;
        var binding = binding(s);
        StudioThreadOperations api;
        try {
            Runnable verify = () -> {
                if (visit != origin || Thread.currentThread().isInterrupted()) throw new CancellationException();
            };
            api = page == Page.RESET ? null : origin.desk() ? StudioThreadBackend.open(s, origin.paper, binding, verify)
                    : connect.open(s, binding, verify);
        } catch (IOException | RuntimeException unavailable) {
            notice = "threads.changed";
            return;
        }
        writing = mutate;
        worker = Thread.ofVirtual().name("chat-thread-control").start(() -> {
            try {
                Snapshot after = action.call(api);
                s.accountUpdate(() -> {
                    if (visit != origin) return;
                    worker = null;
                    writing = false;
                    if (!nativeAvailable(s) || !binding.equals(binding(s)) || !matches(binding, after)) {
                        show(Page.HOME, null);
                        notice = "threads.changed";
                        return;
                    }
                    if (origin.desk()) checkpoint = after.binding();
                    apply.accept(after);
                });
            } catch (IOException | RuntimeException | InterruptedException failed) {
                s.accountUpdate(() -> {
                    if (visit != origin) return;
                    worker = null;
                    writing = false;
                    show(Page.HOME, null);
                    notice = "threads.failed";
                });
            }
        });
    }

    private int nativeIndex() {
        return visit.desk() ? selected : snapshot.turnIds().size() - (visit.turns.size() - selected);
    }

    private boolean matches(Binding expected, Snapshot after) {
        if (after == null || after.binding() == null
                || !visit.desk() && after.turnIds().size() > visit.turns.size()) return false;
        if (page != Page.REVERT) return expected.equals(after.binding());
        var next = after.binding();
        return expected.request().equals(next.request()) && expected.thread().equals(next.thread())
                && expected.settings().equals(next.settings()) && after.queue().isEmpty()
                && snapshot.turnIds().subList(0, nativeIndex()).equals(after.turnIds());
    }

    private int count() {
        return switch (page) {
            case NATIVE -> snapshot.turnIds().size();
            case LOCAL -> visit.turns.size();
            case QUEUE -> snapshot.queue().size();
            default -> 0;
        };
    }

    void paint(StudioCanvas c, ResearchSession s) {
        if (!showing()) return;
        boolean valid = visit.matches(s);
        boolean nativeReady = valid && nativeAvailable(s);
        boolean stale = !valid || snapshot != null && (!nativeReady
                || !snapshot.binding().equals(binding(s)));
        String hint = visit.desk() && checkpoint == null ? "threads.noWriter"
                : !visit.desk() && s.chat.busy() ? "threads.busy" : stale ? "threads.changed" : notice;
        StudioThreadView.paint(c, page, visit.turns, snapshot, first, selected, count(), nativeReady,
                working(), writing, stale, hint, visit.desk());
    }
}
