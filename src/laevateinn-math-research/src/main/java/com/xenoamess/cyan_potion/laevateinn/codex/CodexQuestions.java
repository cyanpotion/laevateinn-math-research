package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** One turn's server requests and out-of-band messages. No model text in diagnostics. */
public final class CodexQuestions implements AutoCloseable {
    static final String REQUEST = "item/tool/requestUserInput";
    static final String LEGACY = "tool/requestUserInput";
    static final String RESOLVED = "serverRequest/resolved";
    public enum Status { OPEN, SENDING, SENT, DISMISSED, EXPIRED, UNCERTAIN }
    public record Option(String label, String description) {
        @Override public String toString() { return "Option"; }
    }
    public record Question(String id, String header, String title, List<Option> options, boolean other, boolean secret) {
        public Question { options = List.copyOf(options); }
        @Override public String toString() { return "Question"; }
    }
    @FunctionalInterface public interface Send { void run() throws IOException; }
    @FunctionalInterface public interface Guard { void checked(Send reply) throws IOException; }
    @FunctionalInterface interface Steer { void send(String text) throws IOException; }

    private enum Kind { NATIVE, PLAN, MCP, MCP_NOTICE, DIRECT, APPROVAL }

    public static final class Card {
        private final Kind kind;
        private final List<Question> questions;
        private final boolean async, blocking;
        private final String notice;
        private String itemId;
        private volatile Consumer<String> confirmed;
        private final AtomicReference<Status> status = new AtomicReference<>(Status.OPEN);
        private volatile Answer reply;
        private CodexMcpForm mcp;
        private CodexApprovals.Prompt approval;
        private Predicate<String> filter = value -> true;

        private Card(Kind kind, List<Question> questions, boolean async, boolean blocking, String notice, Answer reply) {
            this.kind = kind;
            this.questions = List.copyOf(questions);
            this.async = async;
            this.blocking = blocking;
            this.notice = notice;
            this.reply = reply;
        }

        // Keep native grants outside the answer/draft and MCP form paths. Only the
        // original pending request can authorize a reply, including after a turn ends.
        static Card approval(CodexApprovals.Prompt prompt) {
            var card = new Card(Kind.APPROVAL, List.of(), false, true, "", null);
            card.approval = java.util.Objects.requireNonNull(prompt);
            return card;
        }

        public CodexApprovals.Prompt approval() { return approval; }
        public String itemId() { return itemId; }

        /** A local draft has no transport, RPC id, grant or confirmation callback. */
        public static Card restored(String itemId, List<Question> questions, boolean async, boolean blocking) {
            if (itemId == null || itemId.isBlank() || questions.isEmpty() || questions.stream().anyMatch(Question::secret))
                throw new IllegalArgumentException();
            var card = new Card(Kind.NATIVE, questions, async, blocking, "", null);
            card.itemId = itemId;
            card.expire();
            return card;
        }
        public List<Question> questions() { return questions; }
        public boolean async() { return async; }
        public boolean blocking() { return blocking; }
        public String notice() { return notice; }
        // URL requests, empty forms and informational cards can also have zero fields.
        public boolean plan() { return kind == Kind.PLAN; }
        public boolean direct() { return kind == Kind.DIRECT; }
        public boolean permitted(String value) { return filter.test(value); }
        public Status status() { return approval == null ? status.get() : approval.status(); }
        public CodexMcpForm mcp() { return mcp; }
        public boolean mcpNotice() { return kind == Kind.MCP_NOTICE; }

        /** Apply the originating editor's privacy checks before making the card accessible to the player. */
        public void restrictInput(Predicate<String> safe) { filter = filter.and(safe); }

        public void onConfirmation(Consumer<String> listener) {
            if (mcp == null && !questions.isEmpty() && questions.stream().noneMatch(Question::secret))
                confirmed = listener;
        }

        /** Desktop question identifiers include both the original item and the question offset. */
        public String followUp(List<String> answers) {
            if (!async || itemId == null || answers.size() != questions.size() || answers.isEmpty()
                    || questions.stream().anyMatch(Question::secret) || answers.stream().anyMatch(value -> !permitted(value)))
                throw new IllegalStateException();
            var replies = JSON.createArrayNode();
            for (int index = 0; index < answers.size(); index++) {
                var key = JSON.createArrayNode().add("request_user_input_async").add(itemId).add(index);
                replies.addObject().put("questionItemId", key.toString())
                        .put("question", questions.get(index).title()).put("answer", answers.get(index));
            }
            return "<send_user_message_question_reply>\n" + replies + "\n</send_user_message_question_reply>";
        }

        /** An expired synchronous request may only become a quoted, ordinary user message. */
        public String draft(List<String> answers) {
            if (status() != Status.EXPIRED || mcp != null || approval != null || questions.isEmpty()
                    || answers.size() != questions.size() || questions.stream().anyMatch(Question::secret)
                    || invalidAnswer(answers) >= 0)
                throw new IllegalStateException();
            return async ? followUp(answers) : quoted(answers);
        }

        /** Apply identical field and privacy rules to both fresh and recovered answers. */
        public int invalidAnswer(List<String> answers) {
            if (questions.size() != answers.size()) return 0;
            for (int i = 0; i < answers.size(); i++) {
                var question = questions.get(i);
                String value = answers.get(i);
                if (value.isBlank() || !permitted(value) || !question.other() && !question.options().isEmpty()
                        && question.options().stream().noneMatch(option -> option.label().equals(value))) return i;
            }
            return -1;
        }

        private String quoted(List<String> answers) {
            var text = new StringBuilder();
            for (int i = 0; i < questions.size(); i++) {
                if (i > 0) text.append("\n\n");
                text.append("> ").append(questions.get(i).title()).append("\n\n").append(answers.get(i));
            }
            return text.toString();
        }

        private void acknowledge(List<String> answers) {
            var listener = confirmed;
            confirmed = null;
            if (!answers.isEmpty() && listener != null) listener.accept(quoted(answers));
        }

        /** The caller supplies one explicit answer per question. An empty list dismisses the whole card. */
        public boolean submit(List<String> values) {
            if (mcp != null || questions.isEmpty()) return false;
            var answers = List.copyOf(values);
            if (!answers.isEmpty() && invalidAnswer(answers) >= 0) return false;
            return dispatch(answers, null);
        }

        public int invalidMcpField(List<String> values) {
            if (mcp == null) return 0;
            int invalid = mcp.invalidField(values);
            if (invalid >= 0) return invalid;
            for (int i = 0; i < values.size(); i++) {
                String value = values.get(i);
                if (!value.isBlank() && !permitted(value)) return i;
            }
            return -1;
        }

        /** Only a separate, explicit MCP decision can send form data. It never becomes a chat reply. */
        public boolean respond(CodexMcpForm.Action action, List<String> values) {
            if (mcp == null || action == null) return false;
            var answers = List.copyOf(values);
            if (action == CodexMcpForm.Action.ACCEPT ? invalidMcpField(answers) >= 0 : !answers.isEmpty())
                return false;
            return dispatch(answers, action);
        }

        private boolean dispatch(List<String> answers, CodexMcpForm.Action action) {
            var send = reply;
            if (send == null || !status.compareAndSet(Status.OPEN, Status.SENDING)) return false;
            try {
                send.accept(this, answers, action);
                if (!direct()) {
                    boolean accepted = action == null ? !answers.isEmpty() : action == CodexMcpForm.Action.ACCEPT;
                    status.set(accepted ? Status.SENT : Status.DISMISSED);
                }
                return true;
            } catch (IOException | RuntimeException failed) {
                status.set(Status.UNCERTAIN);
                return false;
            } finally {
                reply = null;
                if (mcp != null) mcp.expire();
                if (!direct() || answers.isEmpty()) confirmed = null;
            }
        }

        private void expire() {
            reply = null;
            if (mcp != null) mcp.expire();
            if (status.compareAndSet(Status.OPEN, Status.EXPIRED)) confirmed = null;
        }
    }

    @FunctionalInterface private interface Answer {
        void accept(Card card, List<String> answers, CodexMcpForm.Action action) throws IOException;
    }

    /** A Responses reply remains pending until its own continuation returns a receipt. */
    public static final class Pending {
        private final Card card;
        private final CompletableFuture<List<String>> values = new CompletableFuture<>();

        public Pending(String id, List<Question> questions, boolean async, String notice, Predicate<String> safe) {
            card = new Card(Kind.DIRECT, questions, async, !async, notice, (source, answers, ignored) -> {
                if (answers.isEmpty()) source.status.compareAndSet(Status.SENDING, Status.DISMISSED);
                values.complete(answers);
            });
            card.itemId = id;
            card.filter = java.util.Objects.requireNonNull(safe);
        }

        public Card card() { return card; }
        public List<String> answers() { return values.getNow(null); }

        /** Wake periodically to recheck cancellation. A player can leave a card open indefinitely. */
        public void awaitChange() throws InterruptedException {
            try {
                values.get(500, TimeUnit.MILLISECONDS);
            } catch (TimeoutException keepWaiting) {
                // No deadline on the player's answer.
            } catch (java.util.concurrent.ExecutionException failed) {
                throw new IllegalStateException();
            }
        }

        public void delivered() {
            var submitted = answers();
            if (submitted != null && !submitted.isEmpty() && card.status.compareAndSet(Status.SENDING, Status.SENT))
                card.acknowledge(submitted);
        }

        public void end(boolean attempted) {
            card.expire();
            if (card.status.compareAndSet(Status.SENDING, attempted ? Status.UNCERTAIN : Status.EXPIRED))
                card.confirmed = null;
        }
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();
    private final CodexStdio rpc;
    private final Consumer<Card> display;
    private final Guard guard;
    private final Steer steer;
    private final Map<JsonNode, Card> requests = new LinkedHashMap<>();
    private final Set<JsonNode> mcpRequests = new HashSet<>();
    private final Set<JsonNode> approvalRequests = new HashSet<>();
    private final Map<String, Card> messages = new LinkedHashMap<>();
    private final Set<String> asynchronous = new HashSet<>();
    private volatile boolean closed;

    CodexQuestions(CodexStdio rpc, Consumer<Card> display, Guard guard, Steer steer) {
        this.rpc = rpc;
        this.display = display;
        this.guard = guard;
        this.steer = steer;
    }

    static boolean request(String method) { return REQUEST.equals(method) || LEGACY.equals(method); }

    static boolean asynchronous(JsonNode item) {
        return "agentMessage".equals(item.path("type").asText())
                && ("async".equals(item.path("delivery").textValue()) || item.hasNonNull("questions"));
    }

    boolean marked(String id) { return id != null && asynchronous.contains(id); }

    private static String required(JsonNode value) {
        if (!value.isTextual() || value.textValue().isBlank()) throw new IllegalArgumentException();
        return value.textValue();
    }

    private static List<Question> parse(JsonNode items, boolean async) {
        if (!items.isArray() || items.isEmpty()) throw new IllegalArgumentException();
        var result = new ArrayList<Question>();
        var ids = new HashSet<String>();
        for (var item : items) {
            String id = async ? Integer.toString(result.size()) : required(item.path("id"));
            if (!ids.add(id) || !CodexAppServer.visibleProgress(item)
                    || item.hasNonNull("isSecret") && (!item.get("isSecret").isBoolean()
                    || async && item.get("isSecret").booleanValue())) throw new IllegalArgumentException();
            var options = new ArrayList<Option>();
            if (item.hasNonNull("options")) {
                if (!item.get("options").isArray()) throw new IllegalArgumentException();
                for (var option : item.get("options")) {
                    options.add(async ? new Option(required(option), "") :
                            new Option(required(option.path("label")), option.path("description").asText("")));
                }
            }
            result.add(new Question(id, item.path("header").asText(""),
                    required(item.path(async ? "title" : "question")), options,
                    async || item.path("isOther").booleanValue(), !async && item.path("isSecret").booleanValue()));
        }
        return result;
    }

    void request(JsonNode id, JsonNode params, boolean active) throws IOException {
        if (!id.isTextual() && !id.isIntegralNumber()) throw new IOException("Invalid request id");
        if (requests.containsKey(id) || mcpRequests.contains(id) || approvalRequests.contains(id)) return;
        List<Question> questions;
        try {
            questions = parse(params.path("questions"), false);
            required(params.path("itemId"));
        } catch (IllegalArgumentException invalid) {
            rpc.send(Map.of("id", id, "error", Map.of("code", -32602, "message", "Invalid question")));
            return;
        }
        if (!active || !canAsk() || !CodexAppServer.visibleProgress(params)) {
            answer(id, Map.of());
            return;
        }
        boolean blocking = params.path("isBlocking").asBoolean(true);
        var card = new Card(Kind.NATIVE, questions, false, blocking, "", (source, values, ignored) -> {
            var response = new LinkedHashMap<String, Object>();
            for (int i = 0; i < values.size(); i++) {
                response.put(questions.get(i).id(), Map.of("answers", List.of(values.get(i))));
            }
            reply(id, () -> {
                live(source);
                answer(id, response);
                source.acknowledge(values);
            });
        });
        card.itemId = required(params.path("itemId"));
        requests.put(id, card);
        rpc.questionPending(id, true);
        display.accept(card);
    }

    private void reply(JsonNode id, Send send) throws IOException {
        try {
            guard.checked(send);
        } finally {
            // A revoked grant also ends deliberation, even if it blocked the write.
            if (!closed) rpc.questionPending(id, false);
        }
    }

    void offerPlan(String text) {
        if (text == null || text.isBlank() || !canAsk()) return;
        try {
            guard.checked(() -> display.accept(new Card(Kind.PLAN, List.of(), false, false, text, null)));
        } catch (IOException | RuntimeException unavailable) {
            // The optional inbox cannot invalidate the turn or its receipt.
        }
    }

    private void answer(JsonNode id, Map<String, ?> answers) throws IOException {
        rpc.send(Map.of("id", id, "result", Map.of("answers", answers)));
        rpc.questionPending(id, false);
    }

    boolean reserveMcp(JsonNode id) {
        return !requests.containsKey(id) && !approvalRequests.contains(id) && mcpRequests.add(id);
    }

    boolean reserveApproval(JsonNode id) {
        return !requests.containsKey(id) && !mcpRequests.contains(id) && approvalRequests.add(id);
    }
    boolean canAsk() { return !closed && display != null && guard != null; }
    void cancelMcp(JsonNode id) throws IOException { CodexMcp.cancel(rpc, id); }

    void mcpNotice(String text) {
        if (closed || display == null) return;
        display.accept(new Card(Kind.MCP_NOTICE, List.of(), false, false, text, null));
    }

    void mcp(JsonNode id, CodexMcpForm form, BooleanSupplier active) {
        var card = new Card(Kind.MCP, form.questions(), false, true, form.prompt(), (source, values, action) ->
                reply(id, () -> {
                    live(source);
                    if (!active.getAsBoolean()) throw new IOException("MCP request expired");
                    CodexMcp.reply(rpc, id, action, action == CodexMcpForm.Action.ACCEPT ? form.content(values) : null);
                }));
        card.mcp = form;
        if (form.url()) form.allowUrl(() -> {
            if (card.status() != Status.OPEN || !active.getAsBoolean()) return false;
            var approved = new java.util.concurrent.atomic.AtomicBoolean();
            try {
                guard.checked(() -> {
                    live(card);
                    approved.set(card.status() == Status.OPEN && active.getAsBoolean());
                });
            } catch (IOException | RuntimeException expired) {
                return false;
            }
            return approved.get();
        });
        requests.put(id, card);
        rpc.questionPending(id, true);
        display.accept(card);
    }

    void expireMcp() { mcpRequests.forEach(this::resolved); }

    void resolved(JsonNode id) {
        var card = requests.get(id);
        if (card != null) {
            card.expire();
            rpc.questionPending(id, false);
        }
    }

    private void live(Card source) throws IOException {
        if (closed || source.reply == null || !rpc.connected()) throw new IOException("Question expired");
    }

    /** An async message may appear in started, completed and the final summary with the same ID. */
    void message(JsonNode item, boolean complete) {
        String id = item.path("id").textValue();
        if (id == null || id.isBlank()) return;
        asynchronous.add(id);
        if (!complete || !canAsk() || messages.containsKey(id) || !CodexAppServer.visibleProgress(item)
                || item.hasNonNull("status") && !"completed".equals(item.path("status").textValue())) return;
        List<Question> questions;
        try {
            questions = item.hasNonNull("questions") ? parse(item.get("questions"), true) : List.of();
        } catch (IllegalArgumentException invalid) {
            return;
        }
        String notice = questions.isEmpty() ? item.path("text").asText("") : "";
        if (questions.isEmpty() && notice.isBlank()) return;
        var card = new Card(Kind.NATIVE, questions, true, false, notice, (source, values, ignored) -> {
            if (values.isEmpty()) return;
            guard.checked(() -> {
                live(source);
                steer.send(source.followUp(values));
                source.acknowledge(values);
            });
        });
        card.itemId = id;
        messages.put(id, card);
        display.accept(card);
    }

    @Override public void close() {
        closed = true;
        requests.forEach((id, card) -> {
            card.expire();
            rpc.questionPending(id, false);
        });
        messages.values().forEach(Card::expire);
    }
}
