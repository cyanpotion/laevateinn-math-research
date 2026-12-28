package com.xenoamess.cyan_potion.laevateinn.provider;

import com.fasterxml.jackson.databind.JsonNode;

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
        this.definitions = List.copyOf(definitions);
        this.handler = Objects.requireNonNull(handler);
        if (this.definitions.isEmpty() || this.definitions.stream().map(Definition::name).distinct().count()
                != this.definitions.size()) throw new IllegalArgumentException("Expected distinct research tools");
    }

    public List<Definition> definitions() { return definitions; }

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
