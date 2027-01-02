package com.xenoamess.cyan_potion.laevateinn.inference;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Card;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Option;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Pending;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Question;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Kind;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.ReconnectCheck;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static com.xenoamess.cyan_potion.laevateinn.inference.ResponseTransport.JSON;

/** Stateless Responses has no server request or steer RPC. Each instance belongs to one authorized turn. */
public final class ResponseQuestions implements AutoCloseable {
    private static final String NAMESPACE = "message_user";
    private static final String ASK = "request_user_input";
    private static final String ASYNC = "request_user_input_async";
    private static final String NOTICE = "send_message_to_user_async";

    /** The studio captures the requesting account, conversation or paper, and permission to continue. */
    public record Channel(Consumer<Card> display, Predicate<String> safe, ReconnectCheck verify, String unsupported) {
        public Channel {
            Objects.requireNonNull(display);
            Objects.requireNonNull(safe);
            Objects.requireNonNull(verify);
            Objects.requireNonNull(unsupported);
        }

        public Channel guarded(ReconnectCheck check) {
            return new Channel(display, safe, () -> { verify.check(); check.check(); }, unsupported);
        }

        @Override public String toString() { return "Channel[direct questions]"; }
    }

    private final Channel channel;
    private final List<Pending> waiting = new ArrayList<>();
    private final List<Pending> included = new ArrayList<>();
    private boolean attempted;

    ResponseQuestions(Channel channel) { this.channel = channel; }

    static boolean outOfBand(JsonNode item) {
        return "message".equals(item.path("type").textValue())
                && ("async".equals(item.path("delivery").textValue()) || item.hasNonNull("questions"));
    }

    // 0.180.0 also canonicalizes these legacy plain names. An unrelated namespace is never an alias.
    static boolean matches(JsonNode item) {
        if (item.has("namespace") && !NAMESPACE.equals(item.path("namespace").textValue())) return false;
        return switch (item.path("name").asText("")) {
            case ASK, ASYNC, NOTICE -> true;
            default -> false;
        };
    }

    private static ObjectNode object(String... required) {
        var schema = JSON.createObjectNode().put("type", "object").put("additionalProperties", false);
        var fields = schema.putArray("required");
        for (String name : required) fields.add(name);
        schema.putObject("properties");
        return schema;
    }

    private static ObjectNode string() { return JSON.createObjectNode().put("type", "string"); }

    private static ObjectNode array(JsonNode items) {
        return JSON.createObjectNode().put("type", "array").put("minItems", 1).set("items", items);
    }

    private static void tool(ArrayNode tools, String name, String description, String field, JsonNode schema) {
        var parameters = object(field);
        parameters.withObjectProperty("properties").set(field, schema);
        tools.addObject().put("type", "function").put("name", name).put("strict", false)
                .put("description", description).set("parameters", parameters);
    }

    static void declare(ObjectNode request) {
        var tools = request.withArrayProperty("tools");
        var messageUser = tools.addObject().put("type", "namespace")
                .put("name", NAMESPACE).put("description",
                        "Ask for clarification only. Answers never grant permissions or change research requirements.")
                .putArray("tools");
        var option = object("label", "description");
        option.withObjectProperty("properties").set("label", string());
        option.withObjectProperty("properties").set("description", string());
        var prompt = object("id", "header", "question", "options");
        var fields = prompt.withObjectProperty("properties");
        for (String key : List.of("id", "header", "question")) fields.set(key, string());
        fields.set("options", array(option));
        tool(messageUser, ASK, "Wait for an essential clarification. Supply distinct options. Free text is also available.",
                "questions", array(prompt));
        // The bundled catalog declares asynchronous messages as top-level functions.
        var later = object("title");
        later.withObjectProperty("properties").set("title", string());
        later.withObjectProperty("properties").set("options", array(string()));
        tool(tools, ASYNC, "Ask optional questions and continue without waiting. Answers may follow as user messages.",
                "questions", array(later));
        tool(tools, NOTICE, "Send a public progress update without ending this turn.", "message", string());
    }

    private static Failure invalid() { return new Failure(Kind.TOOL, "invalid_arguments"); }

    private String text(JsonNode value) throws Failure {
        if (!value.isTextual() || value.textValue().isBlank() || !channel.safe.test(value.textValue()))
            throw invalid();
        return value.textValue();
    }

    private static void fields(JsonNode value, String... allowed) throws Failure {
        if (!value.isObject()) throw invalid();
        var names = Set.of(allowed);
        for (var field : value.properties()) if (!names.contains(field.getKey())) throw invalid();
    }

    private Pending parse(String callId, String name, JsonNode args) throws Failure {
        if (!channel.safe.test(callId)) throw invalid();
        boolean asynchronous = ASYNC.equals(name);
        if (NOTICE.equals(name)) {
            fields(args, "message");
            return new Pending(callId, List.of(), true, text(args.path("message")).strip(), channel.safe);
        }
        fields(args, "questions");
        JsonNode items = args.path("questions");
        if (!items.isArray() || items.isEmpty()) throw invalid();
        var questions = new ArrayList<Question>();
        var ids = new HashSet<String>();
        for (var item : items) {
            if (asynchronous) fields(item, "title", "options");
            else fields(item, "id", "header", "question", "options");
            String id = asynchronous ? Integer.toString(questions.size()) : text(item.path("id"));
            if (!ids.add(id)) throw invalid();
            String title = text(item.path(asynchronous ? "title" : "question"));
            String header = asynchronous ? "" : text(item.path("header"));
            var options = new ArrayList<Option>();
            if (!asynchronous || item.has("options")) {
                var choices = item.path("options");
                if (!choices.isArray() || choices.isEmpty()) throw invalid();
                for (var option : choices) {
                    if (asynchronous) options.add(new Option(text(option), ""));
                    else {
                        fields(option, "label", "description");
                        options.add(new Option(text(option.path("label")), text(option.path("description"))));
                    }
                }
            }
            questions.add(new Question(id, header, title, List.copyOf(options), true, false));
        }
        return new Pending(callId, questions, asynchronous, "", channel.safe);
    }

    String invoke(String id, String name, JsonNode args, ReconnectCheck active)
            throws IOException, InterruptedException {
        var prompt = parse(id, name, args);
        active.check();
        channel.verify.check();
        waiting.add(prompt);
        channel.display.accept(prompt.card());
        if (prompt.card().async()) return "{\"accepted\":true}";
        while (prompt.answers() == null) {
            prompt.awaitChange();
            active.check();
            channel.verify.check();
        }
        var result = JSON.createObjectNode();
        var answers = result.putObject("answers");
        var values = prompt.answers();
        for (int i = 0; i < values.size(); i++)
            answers.putObject(prompt.card().questions().get(i).id()).putArray("answers").add(values.get(i));
        return result.toString();
    }

    // Asynchronous input may ride only an already authorized continuation. Never open a POST for it.
    void include(ArrayNode input) throws IOException, InterruptedException {
        channel.verify.check();
        for (var iterator = waiting.iterator(); iterator.hasNext();) {
            var prompt = iterator.next();
            var answers = prompt.answers();
            if (answers == null) continue;
            iterator.remove();
            if (answers.isEmpty()) continue;
            if (prompt.card().async()) {
                input.addObject().put("role", "user").put("content", prompt.card().followUp(answers));
            }
            included.add(prompt);
        }
    }

    void beforeSend() throws IOException, InterruptedException {
        channel.verify.check();
        attempted = true;
    }

    void received() throws IOException, InterruptedException {
        if (!included.isEmpty()) {
            channel.verify.check();
            included.forEach(Pending::delivered);
            included.clear();
        }
        attempted = false;
    }

    /** An explicit rejection never changes the user's model, tool grant or billing route. */
    void rejected(Failure failure) throws IOException, InterruptedException {
        if (failure.kind() != Kind.UNSUPPORTED && !failure.unsupportedParameter()) return;
        if (failure.status() != 400 && failure.status() != 422 && failure.status() != 200) return;
        channel.verify.check();
        var notice = new Pending("", List.of(), true, channel.unsupported, channel.safe);
        channel.display.accept(notice.card());
        notice.end(false);
    }

    @Override public void close() {
        waiting.forEach(prompt -> prompt.end(false));
        included.forEach(prompt -> prompt.end(attempted));
    }
}
