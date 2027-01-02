package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts.Profile;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexCapabilities;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexConversation.Binding;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexMcpServices;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexServiceActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatMaterials;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent.MeteredRound;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.laevateinn.StudioExecution.Feature.CHAT;

/** Each turn has a fresh approval. Search and attachments are authorized separately. */
final class StudioChatTransport {
    private StudioChatTransport() { }

    static final class Unavailable extends IOException {
        private static final long serialVersionUID = 1L;

        private Unavailable(String reason) { super(reason); }
    }

    /** Captured on the game thread before handing the request to a worker. */
    record Approval(Profile account, StudioExecution.Mode mode, boolean autoSearch, int thread,
                    List<ChatDocument> documents, StudioProviders.Manuscript manuscript,
                    Instant startedAt, CodexCapabilities capabilities) {
        Approval {
            documents = List.copyOf(documents);
            if (manuscript != null && (documents.isEmpty() || !account.id().equals(manuscript.owner())))
                throw new IllegalArgumentException("Missing paper or account");
        }
        Approval(Profile account, StudioExecution.Mode mode, boolean autoSearch, int thread,
                 List<ChatDocument> documents) {
            this(account, mode, autoSearch, thread, documents, null, Instant.EPOCH, CodexCapabilities.NONE);
        }
        Approval(Profile account, StudioExecution.Mode mode, boolean autoSearch, int thread) {
            this(account, mode, autoSearch, thread, List.of());
        }
        Approval(Profile account, StudioExecution.Mode mode, boolean autoSearch) {
            this(account, mode, autoSearch, 0);
        }
        boolean codex() { return mode == StudioExecution.Mode.CODEX; }

        boolean sameExtensions(ResearchSession room) {
            return !codex() || capabilities.equals(room.extensions.capabilities()) && capabilities.valid();
        }

        void verify(ResearchSession room, UUID owner, Advisor.Choice choice) throws IOException {
            if (!room.chat.authorized(this) || !account.id().equals(owner)
                    || room.execution.mode(CHAT) != mode || !room.execution.current() || !sameExtensions(room)
                    || room.advisor.refreshUsagePause() || room.advisor.selectedAccount().filter(owner::equals).isEmpty()
                    || !StudioAccountActions.sameProfile(account, StudioConsent.previewAccount(room.advisor.profiles()))
                    || !room.advisor.resolveChoice(choice).equals(choice)) {
                throw new Unavailable("账号、模型或推理设置已变，请重新核对后发送。");
            }
        }

        @Override public String toString() { return "Approval[chat]"; }
    }

    @FunctionalInterface
    interface Codex {
        ResearchAgent open(UUID owner, Path state, UUID request, Advisor.Choice choice, boolean search) throws IOException;
    }

    static MeteredRound send(ResearchSession room, UUID owner, List<Turn> history, String question,
                             Advisor.Choice choice, Consumer<String> delta) throws IOException, InterruptedException {
        return send(room, owner, history, question, choice, delta, room.chat.approved, room.chat.conversation);
    }

    /** A worker receives the exact grant and conversation captured at submission, even after a tab switch. */
    static MeteredRound send(ResearchSession room, UUID owner, List<Turn> history, String question,
                             Advisor.Choice choice, Consumer<String> delta, Approval approved,
                             Conversation conversation) throws IOException, InterruptedException {
        Codex bundled = (id, state, request, model, search) -> {
            Path exe;
            try {
                exe = room.codex.verified();
            } catch (IOException unavailable) {
                throw new Unavailable("请在「研究设置」点「检查 Codex」。若文件缺失或校验失败，请重新解压完整发行包。");
            }
            return room.advisor.codex(id, exe, state, request, model, search);
        };
        return send(room, owner, history, question, choice, delta, approved, conversation, bundled);
    }

    static MeteredRound send(ResearchSession room, UUID owner, List<Turn> history, String question,
                             Advisor.Choice choice, Consumer<String> delta, Codex codex) throws IOException, InterruptedException {
        return send(room, owner, history, question, choice, delta, room.chat.approved, room.chat.conversation, codex);
    }

    static MeteredRound send(ResearchSession room, UUID owner, List<Turn> history, String question,
                             Advisor.Choice choice, Consumer<String> delta, Approval approved,
                             Conversation conversation, Codex codex) throws IOException, InterruptedException {
        if (approved == null) throw new Unavailable("本次聊天授权已结束。");
        var turns = List.copyOf(history);
        if (!StudioDialogue.safe(question) || turns.stream().anyMatch(turn ->
                !StudioDialogue.safe(turn.question()) || !StudioDialogue.safe(turn.answer()))) {
            throw new Unavailable("请移除聊天中的私人信息、凭据或研究档案标记后再发送。");
        }
        approved.verify(room, owner, choice);
        Runnable verify = () -> {
            try {
                approved.verify(room, owner, choice);
            } catch (IOException changed) {
                throw new CancellationException();
            }
        };
        var materials = approved.documents().isEmpty() ? null : new ChatMaterials(approved.documents(), verify,
                delta instanceof ResponseActivity listener ? listener : null);
        String prompt = materials == null ? question : materials.prompt(question);
        if (!approved.codex()) {
            if (conversation.selected.getAndSet(null) != null)
                throw new Unavailable(room.language.texts().get("threads.changed"));
            conversation.close();
            return room.advisor.chat(owner, turns, prompt, choice, approved.autoSearch(), delta,
                    StudioDialogue::safe, verify, materials, room.language.english());
        }
        try {
            return conversation.execute(room, approved, choice, turns, prompt, delta, codex, verify, materials);
        } catch (ResearchAgent.RoundFailure failure) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (failure.diagnostic() instanceof ResearchAgent.FailureDiagnostic.Turn turn) {
                String notice = CodexServiceActivity.failureNotice(turn.kind(), turn.httpStatus());
                if (!notice.isEmpty()) throw new Unavailable(StudioActivityStyle.codexDetail(room.language, notice));
            }
            if (failure.usageLimited()) throw new Unavailable("用量已受限，请在账号管理中核对。");
            if (failure.rateLimited()) throw new Unavailable("Codex 请求频繁，请稍后再试。");
            if (failure.diagnostic() instanceof ResearchAgent.FailureDiagnostic.Exchange exchange) {
                if (!exchange.rpcError().notice().isEmpty()) throw new Unavailable(exchange.rpcError().notice());
                throw new Unavailable(switch (exchange.reason()) {
                    case PROCESS_EXITED -> "本机 Codex 已退出，未自动重发。";
                    case DEADLINE -> "等待 Codex 回执超时，未自动重发。";
                    case OVERFLOW -> "Codex 消息队列已满，未自动重发。";
                    case MISMATCH, MALFORMED -> "Codex 回执不完整或顺序异常，未自动重发。";
                    default -> "与本机 Codex 的通信中断，未自动重发。";
                });
            }
            throw new Unavailable("Codex 未完成回复，请核对账号、模型和网络。游戏未另起一轮。");
        }
    }

    /** Only an idle, previously approved thread may be borrowed. Never share it across conversations. */
    static final class Conversation {
        private final AtomicReference<Idle> idle = new AtomicReference<>();
        private record Restore(Binding binding, int thread, List<Turn> history) {
            @Override public String toString() { return "Restore[chat]"; }
        }
        private final AtomicReference<Restore> selected = new AtomicReference<>();

        void restore(Binding binding, int thread, List<Turn> history) {
            discard();
            selected.set(new Restore(binding, thread, List.copyOf(history)));
        }

        Binding binding(Approval grant) {
            var parked = idle.get();
            return parked != null && parked.grant == grant ? parked.binding : null;
        }

        private record Live(Approval grant, ResearchAgent agent, Runnable check, StringBuilder question) { }
        private volatile Live live;

        boolean steer(Approval expected, String text, Runnable acknowledged) throws IOException {
            var active = live;
            if (active == null || active.grant != expected || !StudioDialogue.safe(text)) return false;
            return active.agent.steerChat(active.check, text, () -> {
                active.question.append("\n\n").append(text);
                acknowledged.run();
            });
        }

        // Codex fixes these limits at thread/start. The catalog can change them without renaming the model.
        private record Window(long context, long autoCompact) { }

        private record Idle(ResearchAgent agent, Approval grant, Advisor.Choice choice, String route,
                            Window window, boolean english, List<Turn> history, Turn last, Binding binding) {
            boolean matches(Approval next, Advisor.Choice model, String network, Window limits, List<Turn> turns) {
                return grant.thread() == next.thread() && grant.startedAt().equals(next.startedAt())
                        && grant.autoSearch() == next.autoSearch()
                        && choice.equals(model) && route.equals(network) && window.equals(limits)
                        && StudioAccountActions.sameProfile(grant.account(), next.account())
                        && turns.size() == history.size() + 1 && last.equals(turns.getLast())
                        && history.equals(turns.subList(0, history.size())) && agent.canContinueChat();
            }

            @Override public String toString() { return "Idle[chat]"; }
        }

        void discard() {
            selected.set(null);
            Idle old = idle.getAndSet(null);
            if (old != null) Thread.startVirtualThread(old.agent()::close);
        }

        void close() {
            selected.set(null);
            Idle old = idle.getAndSet(null);
            if (old != null) old.agent().close();
        }

        MeteredRound execute(ResearchSession room, Approval grant, Advisor.Choice choice, List<Turn> turns,
                             String question, Consumer<String> delta, Codex codex, Runnable verify, ChatMaterials materials)
                throws IOException, InterruptedException {
            var owner = grant.account().id();
            var route = room.network.setting();
            var window = room.advisor.modelInfo(owner, choice.slug())
                    .map(model -> new Window(model.contextWindow(), model.autoCompactTokenLimit()))
                    .orElse(new Window(0, 0));
            var restore = selected.getAndSet(null);
            String settings = materials == null ? StudioThreadBackend.settings(room, grant.account(), choice,
                    grant.autoSearch(), grant.startedAt()) : null;
            if (restore != null && (materials != null || restore.thread != grant.thread()
                    || !restore.history.equals(turns) || !restore.binding.settings().equals(settings)))
                throw new Unavailable(room.language.texts().get("threads.changed"));
            var old = idle.getAndSet(null);
            boolean english = room.language.english();
            // Codex pins the instructions at thread creation. A language change needs a fresh
            // thread with the same approved history, never a replay of the preceding request.
            boolean resume = restore == null && materials == null && old != null && old.english() == english
                    && old.agent().accepts(grant.capabilities())
                    && old.matches(grant, choice, route, window, turns);
            if (old != null && !resume) old.agent().close();
            var archive = grant.manuscript();
            UUID request = UUID.randomUUID();
            var agent = resume ? old.agent() : codex.open(owner,
                    archive == null ? room.profile.resolve("chat") : archive.directory(),
                    request, choice, grant.autoSearch());
            boolean parked = false;
            try {
                if (!resume) {
                    agent.useNetwork(room.network);
                    agent.useMcp(new CodexMcpServices(room.profile, owner));
                    agent.capabilities(grant.capabilities());
                    var conversationAgent = agent;
                    agent.receiveQuestions(room.questions.approvals(card -> {
                        var turn = live;
                        if (turn == null || turn.agent != conversationAgent) return;
                        var approval = turn.grant;
                        String name = approval.manuscript() == null ? (english ? "Chat " : "聊天 ") + approval.thread()
                                : approval.manuscript().id();
                        room.questions.chat(room, approval, name, text -> {
                            if (!StudioDialogue.safe(text)) return;
                            turn.question.append("\n\n").append(text);
                            room.questionUpdate(() -> room.chat.confirmedAnswer(approval, text));
                        }).accept(card);
                    }));
                    agent.useChatContext(window.context(), window.autoCompact());
                    if (grant.autoSearch()) agent.enableChatCitations();
                    if (restore != null) {
                        verify.run();
                        try {
                            agent.resumeChat(restore.binding, settings);
                        } catch (IOException unavailable) {
                            throw new Unavailable(room.language.texts().get("threads.failed"));
                        }
                    }
                }
                var message = new ResearchInstructions.Message(Advisor.chatInstructions(grant.autoSearch(), materials != null, english),
                        question);
                var active = new Live(grant, agent, () -> {
                    verify.run();
                    if (!route.equals(room.network.setting()) || room.network.damaged()) throw new CancellationException();
                }, new StringBuilder(question));
                MeteredRound reply;
                live = active;
                try {
                    reply = agent.executeChatTurn(message, ResearchAgent.UNTIL_COMPLETION, delta, active.check,
                            resume || restore != null ? List.of() : turns, materials);
                } finally {
                    live = null;
                }
                if (materials == null && StudioDialogue.safe(reply.text()) && agent.canContinueChat()) {
                    Binding binding = null;
                    try {
                        if (settings != null) binding = agent.chatBinding(settings);
                    } catch (IOException unavailable) {
                        // An optional recovery receipt cannot invalidate a completed answer.
                    }
                    var next = new Idle(agent, grant, choice, route, window, english, turns,
                            new Turn(active.question.toString(), reply.text()), binding);
                    parked = idle.compareAndSet(null, next);
                    if (parked && !room.chat.authorized(grant) && idle.compareAndSet(next, null)) parked = false;
                }
                return reply;
            } finally {
                if (!parked) agent.close();
                if (archive != null) archive.archive(request);
            }
        }
    }
}
