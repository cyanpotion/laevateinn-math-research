package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexQuestions.Question;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;

/** Only the visible questions and local answers. No RPC handle, grant, transport or attachment content. */
record StudioQuestionRecord(String owner, StudioQuestionScope scope, String shelf, String paper, int edition, boolean embedded,
                            List<String> documents, String item, boolean async, boolean blocking,
                            List<Question> questions, int cursor, List<String> answers) {
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE).build()).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES);

    StudioQuestionRecord {
        questions = List.copyOf(questions);
        answers = List.copyOf(answers);
        documents = List.copyOf(documents);
        if (!owner.matches("[0-9a-f]{64}") || scope == null || edition < 0
                || embedded && scope != StudioQuestionScope.DISCUSSION
                || !shelf.isEmpty() && !shelf.matches("[0-9a-f]{64}")
                || paper.isEmpty() != shelf.isEmpty() || !paper.isEmpty() && !paper.matches("[a-zA-Z0-9_-]+")
                || scope != StudioQuestionScope.CHAT && (paper.isEmpty() || !documents.isEmpty())
                || scope == StudioQuestionScope.CHAT && (!paper.isEmpty() && documents.isEmpty() || edition != 0)
                || documents.stream().anyMatch(d -> !d.matches("[0-9a-f]{64}/[0-9]+"))
                || !identifier(item) || questions.isEmpty() || cursor < 0 || cursor >= questions.size()
                || answers.size() != questions.size() || answers.stream().anyMatch(value -> !optional(value)))
            throw new IllegalArgumentException();
        var ids = new HashSet<String>();
        for (var q : questions) {
            if (q.secret() || !ids.add(q.id()) || !identifier(q.id()) || !safe(q.title()) || !optional(q.header())
                    || q.options().stream().anyMatch(o -> !safe(o.label()) || !optional(o.description())))
                throw new IllegalArgumentException();
        }
    }

    // Protocol item IDs can be long opaque strings. Text fields additionally reject pasted preprint tokens.
    private static boolean identifier(String text) { return StudioDialogue.safe(text) && StudioSubmissionModel.safe(text); }
    static boolean safe(String text) { return StudioDialogue.safe(text) && StudioPreprintThread.allowed(text); }
    private static boolean optional(String text) { return text.isEmpty() || safe(text); }

    static String encode(List<StudioQuestionRecord> records) throws IOException {
        return JSON.writeValueAsString(records);
    }

    static List<StudioQuestionRecord> decode(String text, boolean chat) throws IOException {
        try {
            List<StudioQuestionRecord> records = JSON.readValue(text, new TypeReference<>() {});
            var keys = new HashSet<List<?>>();
            for (var record : records) {
                if ((record.scope == StudioQuestionScope.CHAT) != chat || !keys.add(record.key()))
                    throw new IllegalArgumentException();
            }
            return List.copyOf(records);
        } catch (IOException | RuntimeException invalid) {
            throw new IOException("Invalid pending questions");
        }
    }

    List<?> key() { return List.of(owner, scope, shelf, paper, edition, embedded, documents, item, async); }
    @Override public String toString() { return "StudioQuestionRecord[private]"; }
}
