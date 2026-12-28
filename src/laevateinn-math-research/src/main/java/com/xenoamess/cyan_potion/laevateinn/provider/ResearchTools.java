package com.xenoamess.cyan_potion.laevateinn.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Per-delegation tool grant. The handler owns argument validation and the isolated workspace. */
public final class ResearchTools {
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_-]+");
    private final List<Definition> definitions;
    private final Handler handler;
    private final boolean proofInventory;
    private final Set<String> seen = new HashSet<>();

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

    public ResearchTools(List<Definition> definitions, Handler handler) {
        this(definitions, handler, false);
    }

    /** The local coordinator alone decides whether this turn may carry a manuscript-wide proof list. */
    public ResearchTools(List<Definition> definitions, Handler handler, boolean proofInventory) {
        this.definitions = List.copyOf(definitions);
        this.handler = Objects.requireNonNull(handler);
        this.proofInventory = proofInventory;
        if (this.definitions.isEmpty() || this.definitions.stream().map(Definition::name).distinct().count()
                != this.definitions.size()) throw new IllegalArgumentException("Expected distinct research tools");
    }

    public List<Definition> definitions() { return definitions; }

    public boolean proofInventory() { return proofInventory; }

    // Leave heap for both wire encodings, streamed fragments, decoded nodes and detached copies.
    public static final int PROOF_BUFFER = (int) Math.min(Integer.MAX_VALUE - 8L, Runtime.getRuntime().maxMemory() / 32);

    /** The outer frame contains the entire proof envelope as one escaped JSON string. */
    public static ObjectReader proofReader(ObjectMapper protocol) {
        var reader = protocol.copy();
        var factory = reader.getFactory();
        factory.setStreamReadConstraints(factory.streamReadConstraints().rebuild().maxStringLength(PROOF_BUFFER).build());
        return reader.reader();
    }

    public String call(String callId, String name, JsonNode arguments) throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        if (callId == null || callId.isBlank() || definitions.stream().noneMatch(tool -> tool.name().equals(name))
                || arguments == null || !arguments.isObject())
            throw new IOException("Invalid research tool call");
        synchronized (seen) {
            if (!seen.add(callId)) throw new IOException("Research tool call already handled");
        }
        String result = handler.invoke(name, arguments.deepCopy());
        if (Thread.interrupted()) throw new InterruptedException();
        if (result == null) throw new IOException("Missing research tool result");
        return result;
    }

    @Override public String toString() { return "Research tools"; }
}
