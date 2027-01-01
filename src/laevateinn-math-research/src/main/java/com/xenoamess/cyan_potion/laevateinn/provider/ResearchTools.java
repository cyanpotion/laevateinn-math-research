package com.xenoamess.cyan_potion.laevateinn.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** Per-delegation tool grant. The handler owns argument validation and the isolated workspace. */
public final class ResearchTools {
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_-]+");
    private final List<Definition> definitions;
    private final Handler handler;
    private final ChatMaterials materials;
    private final InstructionAttachments instructions;
    private final boolean proofInventory;
    private final boolean proofSubmission;
    private final ReviewEvidence review;
    private final BooleanSupplier citation;
    private final Set<String> seen;

    // Codex 0.180.0 forwards descriptions but drops numeric bounds from dynamic tools.
    // Direct Responses still uses the original constraints for strict argument generation.
    public static JsonNode nullableInteger(int minimum, Integer maximum) {
        var field = JsonNodeFactory.instance.objectNode().put("minimum", minimum);
        field.putArray("type").add("integer").add("null");
        if (maximum != null) field.put("maximum", maximum);
        String range = maximum == null ? "At least " + minimum : "From " + minimum + " to " + maximum + " inclusive";
        return field.put("description", range + ", or null for the default.");
    }

    public record Definition(String name, String description, JsonNode inputSchema) {
        public Definition {
            if (!NAME.matcher(name).matches() || description.isBlank() || !inputSchema.isObject()
                    || !"object".equals(inputSchema.path("type").textValue()))
                throw new IllegalArgumentException("Invalid research tool definition");
            inputSchema = inputSchema.deepCopy();
        }

        @Override public JsonNode inputSchema() { return inputSchema.deepCopy(); }
        @Override public String toString() { return "Research tool " + name; }
    }

    @FunctionalInterface
    public interface Handler {
        String invoke(String name, JsonNode arguments) throws IOException, InterruptedException;
    }

    /** Resolve a submitted group for the active manuscript and coordinator on every read. */
    @FunctionalInterface
    public interface InstructionSource {
        List<ChatDocument> load(UUID group) throws IOException;
    }

    public ResearchTools(List<Definition> definitions, Handler handler) {
        this(definitions, handler, false);
    }

    /** The local coordinator alone decides whether this turn may carry a manuscript-wide proof list. */
    public ResearchTools(List<Definition> definitions, Handler handler, boolean proofInventory) {
        this(definitions, handler, proofInventory, false);
    }

    /** Trial tools are available throughout the project. Only the proof writer submits source files. */
    public ResearchTools(List<Definition> definitions, Handler handler, boolean proofInventory, boolean proofSubmission) {
        this(definitions, handler, proofInventory, proofSubmission, new HashSet<>(), null);
    }

    private ResearchTools(List<Definition> definitions, Handler handler, boolean proofInventory, boolean proofSubmission,
                          Set<String> seen, InstructionAttachments instructions) {
        this.definitions = List.copyOf(definitions);
        this.handler = Objects.requireNonNull(handler);
        this.instructions = instructions;
        this.materials = null;
        this.proofInventory = proofInventory;
        this.proofSubmission = proofSubmission;
        this.seen = seen;
        this.review = null;
        this.citation = null;
        if (this.definitions.isEmpty() || this.definitions.stream().map(Definition::name).distinct().count()
                != this.definitions.size()) throw new IllegalArgumentException("Expected distinct research tools");
    }

    // Independent grants bind a specific reader. Neither accepts a caller-provided handler.
    private ResearchTools(ReviewEvidence review) {
        this.review = review;
        this.instructions = null;
        this.citation = null;
        this.materials = null;
        definitions = List.of(review.definition());
        handler = review::read;
        proofInventory = false;
        proofSubmission = false;
        seen = new HashSet<>();
    }

    private ResearchTools(PublicationUpdates updates, BooleanSupplier active) {
        this.review = null;
        this.instructions = null;
        this.citation = () -> updates.available(active);
        this.materials = null;
        definitions = List.of(PublicationUpdates.definition());
        handler = (_, args) -> updates.call(args, active);
        proofInventory = false;
        proofSubmission = false;
        seen = new HashSet<>();
    }

    // Only the selected document snapshots can confer a chat grant.
    ResearchTools(ChatMaterials materials) {
        this.materials = Objects.requireNonNull(materials);
        this.instructions = null;
        this.definitions = List.of(materials.definition());
        this.handler = null;
        this.proofInventory = false;
        this.proofSubmission = false;
        this.review = null;
        this.citation = null;
        this.seen = new HashSet<>();
    }

    public boolean chatAttachments() { return materials != null; }

    /** Only actual attachment readers may return inline images, regardless of tool names in other grants. */
    public boolean supportsImages(String name) {
        return materials != null && "read_attachment".equals(name)
                || instructions != null && InstructionAttachments.NAME.equals(name);
    }

    public record Output(String text, List<String> images) {
        public Output {
            Objects.requireNonNull(text);
            images = List.copyOf(images);
        }
        public Output(String text) { this(text, List.of()); }
        @Override public String toString() { return "Tool output"; }
    }

    /** The caller has verified and screened all documents for this review and revision. */
    public static ResearchTools reviewEvidence(Map<String, String> documents, BooleanSupplier active) {
        return new ResearchTools(new ReviewEvidence(documents, active));
    }

    /** A blind citation reviewer may look up public corrections without access to the workspace or peer evidence. */
    public static ResearchTools citationReview(PublicationUpdates updates, BooleanSupplier active) {
        return new ResearchTools(Objects.requireNonNull(updates), Objects.requireNonNull(active));
    }

    /** Grant provenance stays fixed when authorization expires. A name or schema cannot confer it. */
    public boolean readOnlyReview() { return review != null || citationReview(); }

    public boolean citationReview() { return citation != null; }

    /** Recheck the independent grant before sending or resuming a request. */
    public boolean reviewActive() {
        return citationReview() ? citation.getAsBoolean() : review != null && review.active();
    }

    /** Attach approved evidence to the current coordinator grant, preserving its call-ID history. */
    public ResearchTools withEvidence(Map<String, String> documents, BooleanSupplier active) {
        if (chatAttachments() || citationReview())
            throw new IllegalStateException("Cannot add review evidence to this grant");
        var evidence = new ReviewEvidence(documents, active);
        var tools = new ArrayList<>(definitions);
        tools.add(evidence.definition());
        return new ResearchTools(tools, (name, args) -> ReviewEvidence.NAME.equals(name)
                ? evidence.read(name, args) : handler.invoke(name, args), proofInventory, proofSubmission, seen, instructions);
    }

    public ResearchTools withPublicationUpdates(PublicationUpdates updates) {
        if (chatAttachments() || readOnlyReview())
            throw new IllegalStateException("Only coordinator tools can be extended");
        Objects.requireNonNull(updates);
        var tools = new ArrayList<>(definitions);
        tools.add(PublicationUpdates.definition());
        return new ResearchTools(tools, (name, args) -> PublicationUpdates.NAME.equals(name)
                ? updates.call(args) : handler.invoke(name, args), proofInventory, proofSubmission, seen, instructions);
    }

    /** This tool belongs only to the approved writer, including when a message arrives mid-turn. */
    public ResearchTools withPlayerReplies(Handler respond) {
        if (chatAttachments() || readOnlyReview() || instructions == null)
            throw new IllegalStateException("Only the coordinator may reply to the player");
        var schema = JsonNodeFactory.instance.objectNode().put("type", "object").put("additionalProperties", false);
        var fields = schema.putObject("properties");
        var required = schema.putArray("required");
        for (String field : List.of("message_id", "answer", "quote", "before", "after", "scope")) {
            fields.putObject(field).put("type", "string");
            required.add(field);
        }
        var tools = new ArrayList<>(definitions);
        tools.add(new Definition("reply_to_player", "Answer one pending player message by message_id. "
                + "For ordinary conversation leave quote, before, after and scope empty. Only to propose a "
                + "lasting research change supply the exact player quote, previous condition, new condition "
                + "and scope. Wait for explicit acceptance before adopting it.", schema));
        return new ResearchTools(tools, (name, args) -> name.equals("reply_to_player")
                ? respond.invoke(name, args) : handler.invoke(name, args), proofInventory, proofSubmission, seen, instructions);
    }

    public ResearchTools withInstructionFiles(InstructionSource files, BooleanSupplier active) {
        if (chatAttachments() || readOnlyReview())
            throw new IllegalStateException("Only coordinator tools can be extended");
        var reader = new InstructionAttachments(files, active);
        var tools = new ArrayList<>(definitions);
        tools.add(AttachmentPages.definition(true));
        return new ResearchTools(tools, handler, proofInventory, proofSubmission, seen, reader);
    }

    public List<Definition> definitions() { return definitions; }

    public boolean proofInventory() { return proofInventory; }
    public boolean proofSubmission() { return proofSubmission; }

    // Leave heap for both wire encodings, streamed fragments, decoded nodes and detached copies.
    public static final int REPLY_BUFFER = (int) Math.min(Integer.MAX_VALUE - 8L, Runtime.getRuntime().maxMemory() / 32);

    /** The outer frame contains the entire stage envelope as one escaped JSON string. */
    public static ObjectReader stageReader(ObjectMapper protocol) {
        var reader = protocol.copy();
        var factory = reader.getFactory();
        factory.setStreamReadConstraints(factory.streamReadConstraints().rebuild().maxStringLength(REPLY_BUFFER).build());
        return reader.reader();
    }

    public String call(String callId, String name, JsonNode arguments) throws IOException, InterruptedException {
        if (supportsImages(name)) throw new IOException("Attachment reads require a multimodal result");
        return invoke(callId, name, arguments).text();
    }

    public Output invoke(String callId, String name, JsonNode arguments) throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        if (callId == null || callId.isBlank() || definitions.stream().noneMatch(tool -> tool.name().equals(name))
                || arguments == null || !arguments.isObject())
            throw new IOException("Invalid research tool call");
        synchronized (seen) {
            if (!seen.add(callId)) throw new IOException("Research tool call already handled");
        }
        if (supportsImages(name)) {
            var output = materials != null ? materials.read(arguments.deepCopy()) : instructions.read(arguments.deepCopy());
            if (Thread.interrupted()) throw new InterruptedException();
            return output;
        }
        String result = handler.invoke(name, arguments.deepCopy());
        if (Thread.interrupted()) throw new InterruptedException();
        if (result == null) throw new IOException("Missing research tool result");
        return new Output(result);
    }

    @Override public String toString() { return "Research tools"; }
}
