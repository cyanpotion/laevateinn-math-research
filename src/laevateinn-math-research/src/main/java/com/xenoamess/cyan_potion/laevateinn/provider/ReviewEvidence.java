package com.xenoamess.cyan_potion.laevateinn.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Screened in-memory documents for a single delegation. File names are exact lookup keys. */
final class ReviewEvidence {
    static final String NAME = "read_evidence";
    private static final List<String> FILES = List.of("Challenge.lean", "Solution.lean", "claims.json", "execution.json",
            "article.txt", "pages.txt", "build.json");
    private static final Set<String> FIELDS = Set.of("path", "offset", "length");
    private static final int PAGE = 12 * 1024;
    private final Map<String, Document> documents;
    private final BooleanSupplier active;

    ReviewEvidence(Map<String, String> documents, BooleanSupplier active) {
        this.active = Objects.requireNonNull(active);
        var copy = new HashMap<String, Document>();
        for (var entry : documents.entrySet()) {
            String name = entry.getKey();
            String content = entry.getValue();
            if (name == null || !FILES.contains(name) || content == null || copy.containsKey(name))
                throw new IllegalArgumentException("Invalid review evidence");
            copy.put(name, new Document(content));
        }
        if (copy.isEmpty()) throw new IllegalArgumentException("Missing review evidence");
        this.documents = Map.copyOf(copy);
    }

    boolean active() {
        try {
            return active.getAsBoolean();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    ResearchTools.Definition definition() {
        var schema = JsonNodeFactory.instance.objectNode().put("type", "object").put("additionalProperties", false);
        schema.putArray("required").add("path").add("offset").add("length");
        var properties = schema.putObject("properties");
        var names = properties.putObject("path").put("type", "string").putArray("enum");
        for (String name : FILES) if (documents.containsKey(name)) names.add(name);
        properties.putObject("offset").put("minimum", 0).put("maximum", Integer.MAX_VALUE)
                .putArray("type").add("integer").add("null");
        properties.putObject("length").put("minimum", 1).putArray("type").add("integer").add("null");
        return new ResearchTools.Definition(NAME, "Read an approved, immutable evidence document. Use a zero-based "
                + "Unicode code point offset and a positive length. Pass null for defaults. Read up to " + PAGE + " code "
                + "points per page and follow [next offset=N] until complete. If the response is truncated, retry "
                + "from the same offset with a shorter length. An offset past the end returns a diagnostic only. "
                + "Use the indicated range to retry if needed. When parallel calls are available, "
                + "request independent documents or known page ranges together. Do not guess offsets.", schema);
    }

    String read(String name, JsonNode args) throws IOException, InterruptedException {
        if (!active() || !NAME.equals(name) || !args.path("path").isTextual()
                || args.properties().stream().anyMatch(field -> !FIELDS.contains(field.getKey()))) throw unavailable();
        Document document = documents.get(args.path("path").textValue());
        if (document == null) throw unavailable();
        long offset = number(args, "offset", 0);
        long length = number(args, "length", PAGE);
        if (Thread.interrupted()) throw new InterruptedException();
        String result = document.page(offset, length);
        if (!active()) throw unavailable();
        return result;
    }

    private static IOException unavailable() { return new IOException("Review evidence unavailable"); }

    private static long number(JsonNode args, String key, int fallback) throws IOException {
        if (!args.hasNonNull(key)) return fallback;
        var value = args.get(key);
        if (!value.isIntegralNumber() || !value.canConvertToLong()) throw unavailable();
        return value.longValue();
    }

    /** Sparse UTF-16 index keeps repeated and out-of-order reads independent of the document length. */
    private static final class Document {
        private final String text;
        private final int[] starts;
        private final int points;

        Document(String text) {
            this.text = text;
            starts = new int[text.length() / PAGE + 1];
            int count = 0;
            for (int i = 0; i < text.length();) {
                int c = text.codePointAt(i);
                if (c == 0 || c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE)
                    throw new IllegalArgumentException("Invalid evidence text");
                i += Character.charCount(c);
                if (++count % PAGE == 0) starts[count / PAGE] = i;
            }
            points = count;
        }

        String page(long offset, long length) throws IOException {
            if (offset < 0 || offset > Integer.MAX_VALUE || length <= 0) throw unavailable();
            if (offset > points) {
                if (points == 0) return "[Offset past end. The document is empty. No content read.]";
                return "[Offset past end (" + points + " Unicode code points). No content read. "
                        + "Retry with an offset from 0 to " + (points - 1) + ".]";
            }
            int start = (int) offset;
            int count = Math.min(points - start, (int) Math.min(length, PAGE));
            int from = text.offsetByCodePoints(starts[start / PAGE], start % PAGE);
            int to = text.offsetByCodePoints(from, count);
            String page = text.substring(from, to);
            return to == text.length() ? page : page + "\n[next offset=" + (start + count) + "]";
        }
    }
}
