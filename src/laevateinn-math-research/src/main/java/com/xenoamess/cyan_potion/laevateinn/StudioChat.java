package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexExchangeException;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRpcError;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseQuestions;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;

import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.function.Consumer;

import static org.lwjgl.glfw.GLFW.*;

/** One in-room conversation surface. Drafts, keystrokes and streaming previews remain in memory. */
final class StudioChat {
    static final List<String> EXAMPLES = List.of("一张三行四列的棋盘，有多少个长方形？", "陪我从一个小例子开始，练习怎么找反例。");
    StudioChatTransport.Conversation conversation = new StudioChatTransport.Conversation();
    final StudioDialogue dialogue = new StudioDialogue();
    final StudioChatHistoryKeys historyKeys = new StudioChatHistoryKeys();
    final StudioChatInput input;
    private final Clipboard clipboard;
    private enum Drag { NONE, DRAFT, REPLY }
    private Drag drag = Drag.NONE;
    private int pointerX, pointerY;
    final StudioChatTranscript transcript = new StudioChatTranscript();
    private ResearchSession.Screen origin;
    private int thread;
    private Object ticket;
    volatile StudioChatTransport.Approval approved;
    private long blink;
    private long sentAt;
    private Reading reading;
    private String lastStorageNotice = "";
    private boolean stopped;
    boolean history, confirm, searching, caret = true;
    final StudioChatSources sources = new StudioChatSources();
    final StudioChatActivity activity = new StudioChatActivity();

    String timing(StudioLanguage language) {
        Stream stream = streams.get(thread);
        return stream == null || stream.stopped ? "" : stream.clock.show(language, System.nanoTime());
    }

    String activitySummary(int index) {
        var log = dialogue.activity(index);
        return log == null ? "" : log.summary();
    }
    String question = "", hint = "";
    StringBuilder partial = new StringBuilder();

    private record Page(int document, int number) {}

    // Only pages returned on demand belong here. The initially attached preview is not a tool call.
    private static final class Reading {
        final HashSet<Page> pages = new HashSet<>();
        String last;
        boolean generating;
    }

    StudioChatTranscript.ReadingProgress readingProgress() {
        if (reading == null || reading.last == null || searching || !busy() || stopped) return null;
        long seconds = (System.nanoTime() - sentAt) / 1_000_000_000L;
        String wait = (seconds < 60 ? "" : seconds / 60 + " 分 ") + seconds % 60 + " 秒";
        return new StudioChatTranscript.ReadingProgress(reading.last,
                "累计按需提供 " + reading.pages.size() + " 页（已去重）  ·  已等待 " + wait
                        + (reading.generating ? "  ·  正在整理回复…" : ""));
    }

    StudioChat() { this(null); }

    StudioChat(Clipboard clipboard) {
        this.clipboard = clipboard;
        input = new StudioChatInput(clipboard);
    }

    StudioChatAttachments attachments() { return dialogue.attachments(); }
    List<String> examples(StudioLanguage language) {
        var files = attachments();
        if (files.count() == 0) return EXAMPLES.stream().map(language::caption).toList();
        var texts = language.texts();
        String prefix = files.count() > 1 ? texts.get("chat.example.first") : "";
        if (files.origin() == StudioChatAttachments.Origin.TOPIC) {
            return List.of(prefix + texts.get("chat.example.topic"),
                    prefix + texts.get("chat.example.case"), prefix + texts.get("chat.example.counter"));
        }
        var first = files.automatic() == null ? files.documents().getFirst() : files.automatic();
        boolean pdf = first.kind() == ChatDocument.Kind.PDF;
        boolean paper = files.origin() == StudioChatAttachments.Origin.MANUSCRIPT;
        String focus = pdf ? texts.format("chat.example.page", "number", first.page())
                : texts.get(paper ? "chat.example.claim" : "chat.example.material");
        if (pdf && files.passage() != null) {
            focus = texts.format("chat.example.passage", "page", first.page(), "part", files.passage().part());
        }
        return List.of(prefix + texts.format("chat.example.explain", "focus", focus),
                prefix + texts.format(paper ? "chat.example.prove" : "chat.example.derive", "focus", focus),
                prefix + texts.get(paper ? (pdf ? "chat.example.paperPages" : "chat.example.paperParagraphs")
                        : (pdf ? "chat.example.pages" : "chat.example.paragraphs")));
    }

    List<String> examples() {
        return examples(new StudioLanguage());
    }

    void open(ResearchSession s) {
        deselect();
        origin = s.screen;
        boolean explain = StudioCanvas.explainsPaper(s) && s.progress.isEmpty();
        s.screen = ResearchSession.Screen.CHAT;
        sync(s);
        history = confirm = false;
        attachments().close();
        if (explain) {
            // Only an unsent question on this paper follows page and edition changes.
            // A completed or streaming chat keeps its own transcript, grant and Codex thread.
            boolean otherDraft = (!blankDraft() || attachments().privateContent()) && !attachments().readingSamePaper(s);
            if (busy() || !dialogue.turns().isEmpty() || otherDraft) {
                dialogue.create();
                reset();
                bindChoice(s);
            }
            attachments().reading(s);
        }
        checkDraftFocus();
        wake();
    }

    void checkDraftFocus() {
        if (thread != dialogue.current() || !dialogue.changedFocus() || blankDraft()) return;
        if (dialogue.example() && input.text().equals(dialogue.draft())) {
            input.replace("");
            edited();
            hint = "材料已变更，请重新选择示例或输入问题。";
        } else {
            hint = "材料已变更，已保留草稿。发送前请核对。";
        }
    }

    boolean sync(ResearchSession s) {
        if (thread == 0 && !s.chatOpen()) return false;
        boolean loginChanged = dialogue.sync(s);
        if (thread != dialogue.current()) {
            reset();
            bindChoice(s);
            return true;
        }
        if (!streams.isEmpty() && (loginChanged || !dialogue.anyRunning())) {
            for (var stream : List.copyOf(streams.values())) {
                if (!dialogue.pending(stream.ticket)) {
                    finish(stream, "原请求已中断，草稿和历史已保留。");
                    if (stream.worker != null) stream.worker.interrupt();
                    loginChanged = true;
                }
            }
        }
        if (loginChanged) {
            conversation.discard();
            partial.setLength(0);
            question = "";
        }
        if (s.chatOpen() && !history) bindChoice(s);
        for (var active : streams.values()) if (receipts(active)) blink = 0;
        return loginChanged;
    }

    private void bindChoice(ResearchSession s) {
        if (dialogue.choice() != null || s.advisor.listModels().isEmpty()) return;
        try {
            dialogue.choice(s.advisor.resolveChoice(null));
        } catch (Advisor.Notice unavailable) {
            // Leave the picker available even when the account default is unsupported.
        }
    }

    String modelLabel(ResearchSession s) {
        return dialogue.choice() == null ? s.advisor.model() : dialogue.choice().slug();
    }

    String effortLabel(ResearchSession s) {
        return dialogue.choice() == null ? s.advisor.effort() : dialogue.choice().effort();
    }

    private void reset() {
        double offset = dialogue.switchReading(thread, transcript.reading());
        thread = dialogue.current();
        historyKeys.reset();
        cancelDrag();
        if (ticket == null) conversation.discard();
        sources.close();
        activity.close();
        history = confirm = false;
        var active = streams.get(thread);
        ticket = active == null ? null : active.ticket;
        approved = active == null || active.stopped ? null : active.grant;
        conversation = active == null ? new StudioChatTransport.Conversation() : active.transport;
        question = active == null ? "" : active.question;
        partial = active == null ? new StringBuilder() : active.partial;
        stopped = active != null && active.stopped;
        searching = active != null && active.searching;
        reading = active == null ? null : active.reading;
        sentAt = active == null ? 0 : active.sentAt;
        hint = stopped ? "正在停止回复…" : notices.getOrDefault(thread, "");
        notices.remove(thread);
        transcript.clear();
        transcript.restore(offset);
        input.replace(dialogue.draft());
        checkDraftFocus();
        wake();
    }

    void clear() {
        approved = null;
        grants.clear();
        notices.clear();
        for (var stream : streams.values()) {
            if (stream.worker != null) stream.worker.interrupt();
            stream.transport.discard();
        }
        streams.clear();
        conversation.close();
        dialogue.clear();
        reset();
    }

    void state(ObjectNode state) {
        state.put("chatQueued", queued()).put("chatTurns", dialogue.turns().size()).put("chatSessions", dialogue.threadCount())
                .put("chatContext", dialogue.includeHistory() ? dialogue.context().size() : 0).put("chatHistory", history)
                .put("chatTemporary", dialogue.temporary()).put("chatRunning", streams.size()).put("chatCurrentRunning", busy())
                .put("chatAutoSearch", dialogue.autoSearch()).put("chatSearching", searching);
    }

    String storageNotice() { return dialogue.storageNotice(); }

    boolean blink(boolean active) {
        if (active && !lastStorageNotice.equals(storageNotice())) {
            lastStorageNotice = storageNotice();
            return true;
        }
        if (!active || history || attachments().open() || sources.open() || activity.open() || System.nanoTime() < blink) return false;
        blink = System.nanoTime() + 550_000_000L;
        caret = !caret;
        return true;
    }

    private void wake() {
        caret = true;
        blink = System.nanoTime() + 550_000_000L;
    }

    void escape(ResearchSession s) {
        deselect();
        if (attachments().open()) attachments().close();
        else if (sources.open()) sources.close();
        else if (activity.open()) activity.close();
        else if (history) history = confirm = false;
        else s.returnFromOverlay(origin);
    }

    void scroll(double offset) {
        if (attachments().open()) { attachments().scroll(offset); return; }
        if (sources.open()) { sources.scroll(offset); return; }
        if (activity.open()) { activity.scroll(offset); return; }
        if (history) {
            if (Double.isFinite(offset) && offset != 0) moveHistory(offset > 0 ? GLFW_KEY_PAGE_UP : GLFW_KEY_PAGE_DOWN);
            return;
        }
        transcript.scroll(offset);
        if (drag == Drag.REPLY) transcript.drag(pointerX, pointerY);
    }

    void click(boolean draft, int x, int y) {
        if (history || sources.open() || activity.open() || attachments().open()) return;
        deselect();
        pointerX = x;
        pointerY = y;
        if (draft) {
            input.clickInComposer(x, y);
            drag = Drag.DRAFT;
            wake();
        } else if (transcript.beginSelection(x, y)) {
            drag = Drag.REPLY;
            hint = "";
        }
    }

    boolean drag(int x, int y) {
        if (drag == Drag.NONE || pointerX == x && pointerY == y) return false;
        pointerX = x;
        pointerY = y;
        if (drag == Drag.DRAFT) {
            input.drag(x, y);
            wake();
        } else transcript.drag(x, y);
        return true;
    }

    void cancelDrag() { drag = Drag.NONE; }

    void deselect() {
        cancelDrag();
        transcript.deselect();
        input.deselect();
    }

    void type(ResearchSession s, String committed) {
        if (!editingDraft()) return;
        input.type(committed);
        localEdit(s);
    }

    private boolean composerActive() {
        return !history && !sources.open() && !activity.open() && thread == dialogue.current();
    }

    private boolean editingDraft() { return composerActive() && !attachments().open(); }

    private void localEdit(ResearchSession s) {
        cancelDrag();
        transcript.deselect();
        edited();
        // A catalog refresh may cancel the reply and restore its question into an empty draft.
        // Keep the local edit first, while it still belongs to the same conversation.
        sync(s);
    }

    /** Only the player's explicit late-answer action may switch back. Do not attach the currently visible page. */
    boolean reopenForAnswer(ResearchSession room, int expected) {
        if (!dialogue.exists(expected) || dialogue.running(expected)) return false;
        if (!room.chatOpen()) {
            origin = room.screen;
            room.screen = ResearchSession.Screen.CHAT;
        }
        deselect();
        select(expected);
        sync(room);
        sources.close();
        activity.close();
        attachments().close();
        wake();
        return room.chatInputScope() == expected;
    }

    boolean answerDraft(int expected, String text) {
        if (thread != expected || dialogue.current() != expected || busy() || !blankDraft()
                || !StudioDialogue.safe(text) || attachments().busy()) return false;
        input.replace(text);
        edited();
        return true;
    }

    void confirmedAnswer(StudioChatTransport.Approval grant, String text) {
        var stream = streams.get(grant.thread());
        if (stream == null || stream.grant != grant || !StudioDialogue.safe(text)) return;
        var message = new FollowUp(text);
        message.delivery = Delivery.CONFIRMED;
        stream.messages.add(message);
        receipts(stream);
    }

    private void edited() {
        dialogue.draft(input.text());
        hint = "";
        wake();
    }

    void key(ResearchSession s, int key, int mods) {
        if (key == GLFW_KEY_ESCAPE) { escape(s); return; }
        int modifiers = mods & (GLFW_MOD_CONTROL | GLFW_MOD_SHIFT | GLFW_MOD_ALT | GLFW_MOD_SUPER);
        if (key == GLFW_KEY_S && modifiers == GLFW_MOD_CONTROL && editingDraft() && !busy()) {
            hint = dialogue.saveDraft() ? "正在保存本机草稿。" : "仅可保存开启历史、无附件且不含隐私的普通草稿。";
            wake();
            return;
        }
        boolean copyReply = key == GLFW_KEY_C && modifiers == GLFW_MOD_CONTROL && transcript.hasSelection();
        boolean scrollReply = key == GLFW_KEY_PAGE_UP || key == GLFW_KEY_PAGE_DOWN;
        if (key == GLFW_KEY_V && modifiers == GLFW_MOD_CONTROL && composerActive()
                && attachments().paste(s, clipboard, busy())) {
            cancelDrag();
            transcript.deselect();
            wake();
            sync(s);
            return;
        }
        if (editingDraft() && !copyReply && !scrollReply && input.key(key, mods)) {
            localEdit(s);
            return;
        }
        if (sync(s)) return;
        if (attachments().open()) {
            if (key == GLFW_KEY_UP || key == GLFW_KEY_PAGE_UP) scroll(1);
            if (key == GLFW_KEY_DOWN || key == GLFW_KEY_PAGE_DOWN) scroll(-1);
            return;
        }
        if (activity.open()) {
            if (key == GLFW_KEY_UP || key == GLFW_KEY_PAGE_UP) activity.scroll(1);
            if (key == GLFW_KEY_DOWN || key == GLFW_KEY_PAGE_DOWN) activity.scroll(-1);
            if (key == GLFW_KEY_HOME) activity.home();
            if (key == GLFW_KEY_END) activity.end();
            return;
        }
        if (sources.open()) {
            if (key == GLFW_KEY_UP || key == GLFW_KEY_PAGE_UP) sources.scroll(1);
            if (key == GLFW_KEY_DOWN || key == GLFW_KEY_PAGE_DOWN) sources.scroll(-1);
            return;
        }
        if (history) {
            if (modifiers != 0) return;
            if (key == GLFW_KEY_ENTER || key == GLFW_KEY_KP_ENTER) {
                int id = historyKeys.focused(dialogue);
                if (id != 0) select(id);
            } else moveHistory(key);
            return;
        }
        cancelDrag();
        if (copyReply) {
            copy(transcript.selectedText(), "已复制所选回复。");
            return;
        }
        if (scrollReply) {
            scroll(key == GLFW_KEY_PAGE_UP ? 5 : -5);
        } else if ((key == GLFW_KEY_ENTER || key == GLFW_KEY_KP_ENTER)
                && (modifiers == 0 || modifiers == GLFW_MOD_CONTROL || modifiers == GLFW_MOD_ALT && busy())) {
            if (busy()) followUp(s, modifiers == GLFW_MOD_CONTROL, modifiers == GLFW_MOD_ALT);
            else send(s);
        }
    }

    private void moveHistory(int key) {
        if (historyKeys.move(dialogue, key)) confirm = false;
    }

    private void select(int id) {
        if (!dialogue.select(id)) throw new IllegalArgumentException();
        if (thread != id) reset();
        history = confirm = false;
    }

    boolean busy() { return dialogue.running(dialogue.current()); }
    boolean anyBusy() { return dialogue.anyRunning(); }

    Thread currentReader() {
        var active = streams.get(dialogue.current());
        return active == null ? null : active.worker;
    }

    // Callbacks run on the game thread. Only the grant identity crosses to a transport worker.
    private final java.util.Map<Integer, String> notices = new java.util.HashMap<>();
    boolean interrupted(int id) { return notices.containsKey(id); }
    private final java.util.Map<Integer, Stream> streams = new java.util.HashMap<>();
    private final java.util.Set<StudioChatTransport.Approval> grants =
            java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));

    boolean authorized(StudioChatTransport.Approval grant) {
        return grant != null && (approved == grant || grants.contains(grant));
    }

    private enum Delivery { QUEUED, SENDING, CONFIRMED, REJECTED, UNCERTAIN }

    private static final class FollowUp {
        final String text;
        volatile Delivery delivery = Delivery.QUEUED;
        CodexRpcError error = CodexRpcError.NONE;
        boolean recorded;
        FollowUp(String text) { this.text = text; }

        void failed(CodexRpcError cause) {
            error = cause;
            delivery = cause.refused() ? Delivery.REJECTED : Delivery.UNCERTAIN;
        }
    }

    private static final class Stream {
        final int thread;
        final Object ticket;
        final StudioChatTransport.Approval grant;
        final StudioChatTransport.Conversation transport;
        String question;
        final java.util.List<FollowUp> messages = new java.util.ArrayList<>();
        java.util.concurrent.CompletableFuture<Void> serial = java.util.concurrent.CompletableFuture.completedFuture(null);
        Advisor.Choice model;
        ResponseQuestions.Channel questions;
        String route;
        boolean replacing;
        String historyWarning;
        volatile java.util.function.BooleanSupplier nativeQueueClear = () -> true;
        final long sentAt;
        final StudioTaskClock clock = new StudioTaskClock();
        final StringBuilder partial;
        boolean searching, stopped;
        Reading reading;
        Thread worker;

        Stream(StudioChat chat) {
            thread = chat.thread;
            ticket = chat.ticket;
            grant = chat.approved;
            transport = chat.conversation;
            question = chat.question;
            sentAt = chat.sentAt;
            clock.start(sentAt);
            partial = chat.partial;
        }
    }
    boolean blankDraft() { return StudioDialogue.blankDraft(input.text()); }

    void press(ResearchSession s, String id) {
        if (sync(s)) return;
        deselect();
        if (sources.open()) { sources.press(id); return; }
        if (activity.open()) { activity.press(id); return; }
        if (attachments().open() || id.equals("chat_attachments")) {
            if (!busy() && !history) {
                attachments().press(s, id);
                checkDraftFocus();
            }
            return;
        }
        switch (id) {
            case "chat_input" -> wake();
            case "chat_bottom" -> transcript.bottom();
            case "chat_close" -> s.returnFromOverlay(origin);
            case "chat_history" -> { historyKeys.reset(); history = !history; confirm = false; }
            case "chat_history_prev" -> moveHistory(GLFW_KEY_PAGE_UP);
            case "chat_history_next" -> moveHistory(GLFW_KEY_PAGE_DOWN);
            case "chat_context" -> { dialogue.toggleHistory(); conversation.discard(); }
            case "chat_search" -> {
                // The next send checks search, model, effort and the approved history together.
                // Keep an idle thread available if the player switches back before sending.
                if (!busy() && !history) dialogue.toggleSearch();
            }
            case "chat_temporary" -> { if (!busy() && !history) dialogue.toggleTemporary(); }
            case "chat_send" -> send(s);
            case "chat_recall" -> recall();
            case "chat_new" -> { dialogue.create(); reset(); }
            case "chat_delete" -> {
                if (!history || thread != dialogue.current() || !historyKeys.canDelete(dialogue)) return;
                if (confirm) { dialogue.remove(); reset(); }
                else confirm = true;
            }
            case "chat_retry" -> replace(question);
            default -> {
                int index = Integer.parseInt(id.substring(id.lastIndexOf('_') + 1));
                if (id.startsWith("chat_pick_")) select(index);
                else if (id.startsWith("chat_example_")) {
                    if (attachments().busy()) return;
                    if (!blankDraft() && !dialogue.example()) {
                        hint = "输入框里还有草稿，请先处理草稿。";
                        return;
                    }
                    input.replace(examples(s.language).get(index));
                    edited();
                    dialogue.markExample();
                }
                else if (id.startsWith("chat_edit_")) replace(dialogue.turns().get(index).question());
                else if (id.startsWith("chat_activity_")) {
                    var log = dialogue.activity(index);
                    if (log != null) activity.show(log);
                }
                else if (id.startsWith("chat_sources_")) sources.show(dialogue.sources(index), dialogue.openedPages(index));
                else if (id.startsWith("chat_copy_")) copy(dialogue.turns().get(index).answer(), "已复制这条回复。");
                else throw new IllegalArgumentException();
            }
        }
    }

    private void replace(String value) {
        if (!blankDraft() && !input.text().equals(value)) {
            hint = "输入框里还有草稿，请先处理草稿。";
            return;
        }
        input.replace(value);
        edited();
    }

    private void copy(String answer, String success) {
        try {
            var target = clipboard != null ? clipboard : Toolkit.getDefaultToolkit().getSystemClipboard();
            target.setContents(new StringSelection(answer), null);
            hint = success;
        } catch (RuntimeException failure) {
            hint = "剪贴板暂时不可用。";
        }
    }

    boolean viaCodex(ResearchSession s) {
        return approved == null ? s.execution.codex(StudioExecution.Feature.CHAT) : approved.codex();
    }

    // A delegation can keep the old registration selected after the preferred one changes.
    // Keep its conversation local until the switch. Every send, including retry, is a new task.
    static String sendBlock(ResearchSession s) {
        if (s.execution.damaged()) return "推理设置损坏，请检查设置后重新打开游戏";
        var rows = s.advisor.profiles();
        int preferred = StudioAccounts.chatPosition(rows);
        if (preferred == 0) return s.advisor.usageLimited() ? "用量受限，已暂停" : "请登录并启用已授权的账号";
        var first = rows.get(preferred - 1);
        return first.selected() && s.advisor.selectedAccount().filter(first.id()::equals).isPresent()
                ? "" : "正在切换首选账号，对话和草稿已保留";
    }

    String displayQuestion() {
        var stream = streams.get(thread);
        if (stream == null || stream.messages.isEmpty()) return question;
        var prompt = new StringBuilder(question);
        for (var message : stream.messages) {
            if (message.delivery == Delivery.CONFIRMED && message.recorded) continue;
            String state = switch (message.delivery) {
                case QUEUED -> "排队";
                case SENDING -> "发送中";
                case CONFIRMED -> "已送达";
                case REJECTED -> "未发送";
                case UNCERTAIN -> "送达待核对";
            };
            prompt.append("\n\n【").append(state).append("】").append(message.text);
        }
        return prompt.toString();
    }

    int queued() {
        var stream = streams.get(thread);
        return stream == null ? 0 : (int) stream.messages.stream().filter(m -> m.delivery == Delivery.QUEUED).count();
    }

    private void recall() {
        var stream = streams.get(thread);
        if (stream == null || stream.stopped) return;
        for (var message : stream.messages.reversed()) {
            if (message.delivery != Delivery.QUEUED) continue;
            stream.messages.remove(message);
            checkpoint(stream);
            input.replace(message.text + (blankDraft() ? "" : "\n\n" + input.text()));
            edited();
            hint = "已撤回到草稿。";
            return;
        }
    }

    private void followUp(ResearchSession s, boolean queue, boolean replace) {
        if (!queue) s.voice.stop();
        var stream = streams.get(thread);
        if (!accepts(stream) || stream.grant == null || blankDraft() || attachments().busy()) return;
        String text = input.text();
        if (!StudioDialogue.safe(text)) {
            hint = "请移除私人信息、凭据或研究档案标记。";
            return;
        }
        try {
            stream.grant.verify(s, stream.grant.account().id(), stream.model);
            if (!sameScope(s, stream)) throw new IllegalStateException();
        } catch (IOException | RuntimeException changed) {
            hint = "账号、模型、材料或通道已改变，请核对后再发。";
            return;
        }
        var follow = new FollowUp(text);
        if (replace) stream.messages.addFirst(follow);
        else stream.messages.add(follow);
        checkpoint(stream);
        input.replace("");
        edited();
        if (replace) {
            stream.replacing = true;
            stop();
            hint = "停止后发送新消息…";
        } else if (queue || !stream.grant.codex()) {
            hint = "已排到下一轮 · " + queued() + " 条";
        } else {
            hint = "正在送往本轮…";
            follow.delivery = Delivery.SENDING;
            stream.serial = stream.serial.thenRunAsync(() -> {
                try {
                    if (!stream.transport.steer(stream.grant, text, () -> follow.delivery = Delivery.CONFIRMED))
                        follow.failed(CodexRpcError.NO_ACTIVE_TURN);
                } catch (CodexExchangeException failed) {
                    follow.failed(failed.rpcError());
                } catch (IOException | RuntimeException unknown) {
                    follow.delivery = Delivery.UNCERTAIN;
                }
            }, Thread::startVirtualThread);
        }
    }

    private void checkpoint(Stream stream) {
        String rest = remaining(stream);
        String text = stream.question + (rest.isEmpty() ? "" : "\n\n" + rest);
        dialogue.checkpoint(stream.ticket, stream.grant.documents().isEmpty() ? text : "");
    }

    private boolean sameScope(ResearchSession s, Stream stream) throws IOException {
        var grant = stream.grant;
        return thread == grant.thread() && thread == dialogue.current() && !s.accounts.saving()
                && grant.startedAt().equals(dialogue.startedAt()) && grant.sameExtensions(s)
                && !s.network.damaged() && s.network.setting().equals(stream.route)
                && grant.mode() == s.execution.mode(StudioExecution.Feature.CHAT) && s.execution.current()
                && grant.autoSearch() == dialogue.autoSearch() && sendBlock(s).isEmpty()
                && StudioAccountActions.sameProfile(grant.account(), StudioConsent.previewAccount(s.advisor.profiles()))
                && stream.model.equals(s.advisor.resolveChoice(dialogue.choice()))
                && grant.documents().equals(attachments().documents())
                && java.util.Objects.equals(grant.manuscript(), attachments().manuscript(s, grant.account().id()));
    }

    // Run only on the game thread. A terminal reply can beat the next render tick.
    private boolean receipts(Stream stream) {
        boolean changed = false;
        for (var message : stream.messages) {
            if (message.recorded || message.delivery == Delivery.SENDING) continue;
            message.recorded = true;
            String status = switch (message.delivery) {
                case CONFIRMED -> {
                    dialogue.appendQuestion(stream.ticket, message.text);
                    stream.question += "\n\n" + message.text;
                    if (stream.ticket == ticket) question = stream.question;
                    yield "本轮已送达 · 等待回复";
                }
                case QUEUED -> "已排队 · " + queued() + " 条";
                default -> message.error == CodexRpcError.NONE ? "送达待核对，不自动重发" : message.error.notice();
            };
            if (ticket == stream.ticket && !stream.stopped) hint = status;
            changed = true;
        }
        return changed;
    }

    private void send(ResearchSession s) {
        s.voice.stop();
        if (busy()) { followUp(s, false, false); return; }
        if (attachments().busy() || !s.progress.isEmpty() || blankDraft()) return;
        if (s.accounts.saving()) {
            hint = "正在保存账号设置，请稍候。";
            return;
        }
        // Check another window's saved disable or usage stop only on explicit send.
        String block = StudioAccounts.approvalBlock(s.advisor, "用量暂停，请在账号管理中核对后恢复。");
        if (block.isEmpty()) block = sendBlock(s);
        if (!block.isEmpty() || !dialogue.available(s) || thread != dialogue.current()) {
            sync(s);
            hint = block.isEmpty() ? "账号或任务已改变，请核对后再发送。" : block;
            return;
        }
        if (!s.execution.current()) {
            hint = "推理设置已变，请重新打开游戏后核对。";
            return;
        }
        if (!StudioDialogue.safe(input.text())) {
            hint = "请移除消息中的私人信息、凭据或研究档案标记后再发送。";
            return;
        }
        try {
            String text = input.text();
            var model = s.advisor.resolveChoice(dialogue.choice());
            dialogue.choice(model);
            var account = StudioConsent.previewAccount(s.advisor.profiles());
            var approval = new StudioChatTransport.Approval(account, s.execution.mode(StudioExecution.Feature.CHAT),
                    dialogue.autoSearch(), dialogue.current(), attachments().documents(),
                    attachments().manuscript(s, account.id()), dialogue.startedAt(), s.extensions.capabilities());
            boolean confirmHistory = dialogue.needsConsent(s);
            boolean include = dialogue.includeHistory(), temporary = dialogue.temporary();
            var history = include ? dialogue.context() : List.<Turn>of();
            String route = s.network.setting();
            Runnable send = () -> {
                try {
                    if (!s.chatOpen() || thread != approval.thread() || thread != dialogue.current()
                            || !approval.startedAt().equals(dialogue.startedAt()) || !approval.sameExtensions(s)
                            || !text.equals(input.text()) || approval.autoSearch() != dialogue.autoSearch()
                            || include != dialogue.includeHistory() || include && !history.equals(dialogue.context())
                            || temporary != dialogue.temporary() || !route.equals(s.network.setting())
                            || attachments().busy() || !approval.documents().equals(attachments().documents())
                            || !java.util.Objects.equals(approval.manuscript(), attachments().manuscript(s, account.id()))
                            || approval.mode() != s.execution.mode(StudioExecution.Feature.CHAT) || !s.execution.current()
                            || !StudioAccountActions.sameProfile(account, StudioConsent.previewAccount(s.advisor.profiles()))
                            || !model.equals(s.advisor.resolveChoice(dialogue.choice())) || s.accounts.saving()
                            || !StudioAccounts.approvalBlock(s.advisor, false).isEmpty()
                            || !sendBlock(s).isEmpty() || confirmHistory != dialogue.needsConsent(s)) {
                        hint = "账号、模型、通道或聊天内容已变，请重新核对。";
                        return;
                    }
                    submit(s, text, approval, model, history);
                } catch (IOException | IllegalStateException invalid) {
                    hint = "账号或任务已改变，请核对后再发送。";
                }
            };
            if (!confirmHistory) {
                s.approval.usage(send);
                return;
            }
            var preview = new StringBuilder("将把以下 ").append(history.size())
                    .append(" 轮聊天和新消息发给当前账号。")
                    .append(approval.autoSearch() ? "本段允许按需搜索公开资料。" : "本段已关闭搜索。")
                    .append("\n如只想发新消息，请取消并关闭「带上前文」。\n");
            if (!approval.documents().isEmpty()) {
                preview.append("本轮附件 · ").append(approval.documents().size()).append(" 份\n");
                for (var label : attachments().labels()) preview.append(label).append('\n');
                preview.append("将发送文字、图片和 PDF 当前页，莱雯婷可按页查阅整份 PDF。不会发送本机路径或短号。\n")
                        .append("如需移除材料，请取消并打开「附件」。\n");
            }
            for (var turn : history) {
                preview.append("\n你\n").append(turn.question()).append("\n莱雯婷\n").append(turn.answer()).append('\n');
            }
            preview.append("\n本条消息\n").append(text);
            s.approval.review(dialogue.restored() ? "恢复后续聊" : "换号后续聊",
                    "账号「" + account.alias() + "」  ·  " + model.slug() + "  ·  "
                            + model.effort() + "  ·  " + (approval.codex() ? "原版 Codex" : "Responses 直连"),
                    preview.toString(), true, ignored -> send.run());
        } catch (IOException unavailable) {
            hint = "请核对当前账号，在本段对话中重新选择可用的模型和推理强度。";
        }
    }

    private void submit(ResearchSession s, String text, StudioChatTransport.Approval approval,
                        Advisor.Choice model, List<Turn> history) {
        if (busy() || !s.progress.isEmpty()) return;
        try {
            ticket = dialogue.begin(s, text);
            approved = approval;
            sentAt = System.nanoTime();
            reading = null;
            question = text;
            partial = new StringBuilder();
            stopped = searching = false;
            var stream = new Stream(this);
            stream.model = model;
            stream.route = s.network.setting();
            if (!approval.codex()) {
                var owner = approval.account().id();
                String source = approval.manuscript() == null
                        ? (s.language.english() ? "Chat " : "聊天 ") + approval.thread() : approval.manuscript().id();
                var display = s.questions.chat(s, approval, source,
                        answer -> s.questionUpdate(() -> confirmedAnswer(approval, answer)));
                stream.questions = s.questions.direct(s, owner, display);
            }
            streams.put(thread, stream);
            checkpoint(stream);
            grants.add(approval);
            stream.worker = s.sendChat(ticket, history, text, model);
            dialogue.activity(ticket, "已发送", model.slug() + "  ·  " + model.effort());
            deselect();
            input.replace("");
            edited();
            transcript.bottom();
        } catch (IllegalStateException | java.util.NoSuchElementException unavailable) {
            streams.remove(thread);
            grants.remove(approval);
            dialogue.cancel();
            ticket = null;
            approved = null;
            sync(s);
            hint = "账号或任务已改变，请核对后再发送。";
        }
    }

    private Stream stream(Object expected) {
        if (expected == null) return null;
        for (var candidate : streams.values()) if (candidate.ticket == expected) return candidate;
        // Callers may supply a locally initiated ticket before a reader is attached.
        if (ticket != expected || !dialogue.pending(expected)) return null;
        return streams.computeIfAbsent(thread, _ -> new Stream(this));
    }

    private boolean accepts(Stream stream) {
        return stream != null && !stream.stopped && dialogue.pending(stream.ticket);
    }

    /** Bind each callback to its originating turn before handing it to the transport. */
    ResponseActivity preview(Object expected, Consumer<Runnable> post, Runnable refresh) {
        var stream = stream(expected);
        Runnable repaint = () -> {
            stream.clock.event(System.nanoTime());
            if (ticket != expected) return;
            reading = stream.reading;
            searching = stream.searching;
            refresh.run();
        };
        return new ResponseActivity() {
            @Override public ResponseQuestions.Channel questions() {
                return stream == null ? null : stream.questions;
            }
            @Override public void accept(String text) {
                post.accept(() -> {
                    if (!accepts(stream)) return;
                    if (!text.isBlank()) {
                        dialogue.firstReply(expected);
                        if (stream.reading != null) stream.reading.last = null;
                    }
                    stream.partial.append(text);
                    repaint.run();
                });
            }

            @Override public void chatOpenedPages(List<String> pages) {
                var snapshot = List.copyOf(pages);
                post.accept(() -> {
                    if (accepts(stream) && stream.grant != null && stream.grant.autoSearch())
                        dialogue.openedPages(expected, snapshot);
                });
            }

            @Override public void nativeQueue(java.util.function.BooleanSupplier clear) {
                stream.nativeQueueClear = clear;
            }

            @Override public void chatActivity(String action, String detail) {
                post.accept(() -> {
                    if (!accepts(stream) || stream.grant == null) return;
                    if (com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer.historyWarning(action, detail))
                        stream.historyWarning = detail;
                    dialogue.activity(expected, action, detail);
                    repaint.run();
                });
            }

            @Override public void attachmentPage(int document, int page, int total, boolean image) {
                post.accept(() -> {
                    if (!accepts(stream) || stream.grant == null || document < 1
                            || document > stream.grant.documents().size() || page < 1 || page > total
                            || stream.grant.documents().get(document - 1).pages() != total) return;
                    if (stream.reading == null) stream.reading = new Reading();
                    stream.reading.pages.add(new Page(document, page));
                    stream.reading.last = "本轮附件 " + document + "  ·  第 " + page + " 页 / 共 " + total
                            + " 页  ·  " + (image ? "已提供页图" : "已提供文字");
                    stream.reading.generating = false;
                    dialogue.activity(expected, "已读取", stream.reading.last);
                    repaint.run();
                });
            }

            @Override public void activity(Phase phase) {
                if (phase != Phase.RETRYING && phase != Phase.SEARCHING && phase != Phase.SEARCHED
                        && phase != Phase.GENERATING && phase != Phase.COMPLETED) return;
                post.accept(() -> {
                    if (!accepts(stream)) return;
                    boolean allowed = stream.grant != null && stream.grant.autoSearch();
                    // A retry can arrive after a search with no preview text to clear.
                    if (phase == Phase.RETRYING || phase == Phase.SEARCHED)
                        dialogue.searchCompleted(expected, phase == Phase.SEARCHED && allowed);
                    boolean active = phase == Phase.SEARCHING && allowed;
                    boolean clear = phase == Phase.RETRYING && !stream.partial.isEmpty();
                    if (clear) stream.partial.setLength(0);
                    if (phase == Phase.RETRYING) dialogue.activity(expected, "重新连接", "正在恢复本轮回复");
                    if (active && !stream.searching) dialogue.activity(expected, "检索", "正在搜索公开资料");
                    if (phase == Phase.SEARCHED && allowed) dialogue.activity(expected, "检索", "本次搜索结束");
                    boolean progressChanged = false;
                    if (stream.reading != null) {
                        boolean generating = phase == Phase.GENERATING;
                        progressChanged = phase == Phase.RETRYING || stream.reading.generating != generating;
                        if (phase == Phase.RETRYING) stream.reading = null;
                        else stream.reading.generating = generating;
                    }
                    if (!clear && !progressChanged && active == stream.searching && phase != Phase.RETRYING && phase != Phase.SEARCHED) return;
                    stream.searching = active;
                    repaint.run();
                });
            }
        };
    }

    /** A final delta may already be queued. Revoke this grant before interrupting the reader. */
    void stop() {
        var stream = stream(ticket);
        if (stream == null || stream.stopped) return;
        dialogue.activity(ticket, "停止", "正在停止回复");
        stream.stopped = stopped = true;
        approved = null;
        grants.remove(stream.grant);
        reading = null;
        searching = false;
        hint = "正在停止回复…";
        Thread reader = currentReader();
        if (reader != null) reader.interrupt();
    }

    boolean complete(ResearchSession s, Object expected, String answer, List<String> pages) {
        var stream = stream(expected);
        if (!accepts(stream)) return false;
        var visible = stream.grant != null && stream.grant.autoSearch()
                ? pages.stream().flatMap(page -> ResponsesClient.publicPage(page).stream()).distinct().toList()
                : List.<String>of();
        receipts(stream);
        // Store the answer and remove its pending question in the same archive snapshot.
        String rest = remaining(stream);
        if (!dialogue.completed(s, expected, answer, visible, true,
                stream.grant != null && stream.grant.documents().isEmpty() ? rest : "",
                stream.transport.binding(stream.grant))) {
            finish(stream, "没有收到完整回复。");
            return false;
        }
        if (s.chatOpen() && stream.thread == s.chatInputScope())
            s.voice.say(s, new Object(), answer, false, false);
        finish(stream, null);
        advance(s, stream);
        return true;
    }

    void failed(String message) { failed(ticket, message); }

    void failed(Object expected, String message) {
        var stream = stream(expected);
        if (stream != null) finish(stream, message);
    }

    void failed(ResearchSession s, Object expected, String message) {
        var stream = stream(expected);
        if (stream == null) return;
        finish(stream, message);
        if (stream.replacing) advance(s, stream);
    }

    private static String remaining(Stream stream) {
        return stream.messages.stream().filter(message -> message.delivery != Delivery.CONFIRMED)
                .map(message -> message.text).collect(java.util.stream.Collectors.joining("\n\n"));
    }

    private void advance(ResearchSession s, Stream stream) {
        String rest = remaining(stream);
        if (rest.isEmpty()) return;
        if (thread == stream.thread && stream.ticket != ticket && !busy() && s.chatOpen()
                && !s.approval.showing() && s.approval.usageKnown() && !dialogue.needsConsent(s)
                && s.progress.isEmpty() && stream.messages.stream().allMatch(message ->
                message.delivery == Delivery.CONFIRMED || message.delivery == Delivery.QUEUED)) {
            try {
                if (stream.nativeQueueClear.getAsBoolean() && sameScope(s, stream)
                        && StudioAccounts.approvalBlock(s.advisor, false).isEmpty()) {
                    var queue = stream.messages.stream().filter(m -> m.delivery == Delivery.QUEUED).toList();
                    String draft = input.text();
                    var old = stream.grant;
                    var grant = new StudioChatTransport.Approval(old.account(), old.mode(), old.autoSearch(),
                            old.thread(), old.documents(), old.manuscript(), old.startedAt(), old.capabilities());
                    submit(s, queue.getFirst().text, grant, stream.model,
                            dialogue.includeHistory() ? dialogue.context() : List.of());
                    input.replace(draft);
                    edited();
                    if (busy()) {
                        streams.get(thread).messages.addAll(queue.subList(1, queue.size()));
                        checkpoint(streams.get(thread));
                        hint = "已发送排队消息";
                        return;
                    }
                }
            } catch (IOException | RuntimeException changed) { /* Preserve unsubmitted text below. */ }
        }
        String notice = followUpNotice(stream, "后续消息已放回草稿，请核对送达情况。");
        dialogue.returnToDraft(stream.thread, rest);
        if (thread == stream.thread) {
            input.replace(dialogue.draft());
            hint = notice;
        } else notices.put(stream.thread, notice);
    }

    private static String followUpNotice(Stream stream, String fallback) {
        return stream.messages.stream()
                .filter(m -> m.delivery == Delivery.REJECTED || m.delivery == Delivery.UNCERTAIN)
                .map(m -> m.error).filter(cause -> cause != CodexRpcError.NONE)
                .map(CodexRpcError::notice).findFirst().orElse(fallback);
    }

    private void finish(Stream stream, String error) {
        receipts(stream);
        if (error != null) {
            error = followUpNotice(stream, error);
            if (stream.historyWarning != null) error = stream.historyWarning;
            dialogue.activity(stream.ticket, stream.stopped ? "已停止" : "中断", "未收到完整回复");
            if (!stream.replacing) {
                String unsent = remaining(stream);
                if (stream.historyWarning != null && dialogue.pending(stream.ticket))
                    unsent = stream.question + (unsent.isEmpty() ? "" : "\n\n" + unsent);
                if (!unsent.isEmpty()) {
                    if (dialogue.pending(stream.ticket)) dialogue.returnToDraft(stream.ticket, unsent);
                    else dialogue.returnToDraft(stream.thread, unsent);
                }
                else dialogue.restoreDraft(stream.ticket, stream.question);
            }
            dialogue.cancel(stream.ticket);
        }
        streams.remove(stream.thread, stream);
        grants.remove(stream.grant);
        if (ticket != stream.ticket) {
            if (error != null) notices.put(stream.thread, stream.stopped ? "已停止回复。" : error);
            stream.transport.discard();
            return;
        }
        searching = false;
        reading = null;
        ticket = null;
        approved = null;
        if (error == null) {
            partial.setLength(0);
            question = "";
            hint = dialogue.context().isEmpty() ? "这条回复仅供回看，下一次提问不会附上它。" : "";
        } else {
            conversation.discard();
            hint = stream.stopped ? "已停止。这段回复不会带入后续提问。" : error;
            if (blankDraft() || stream.historyWarning != null || !remaining(stream).isEmpty()) input.replace(dialogue.draft());
        }
    }

    void paint(StudioCanvas c, ResearchSession s, String hover) {
        if (activity.open()) activity.paint(c);
        else if (sources.open()) sources.paint(c);
        else StudioChatPage.paint(c, s, this, hover);
    }
}
