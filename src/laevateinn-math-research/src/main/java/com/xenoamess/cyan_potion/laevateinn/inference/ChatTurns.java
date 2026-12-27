package com.xenoamess.cyan_potion.laevateinn.inference;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Kind;

import java.util.ArrayList;
import java.util.List;

/** Text-only chat history provided for one request. No transcript or response IDs are retained here. */
public final class ChatTurns {
    private ChatTurns() { }

    /**
     * A completed question and final answer explicitly selected for replay, never a streaming preview.
     * @param question original user message
     * @param answer assistant's final text
     */
    public record Turn(String question, String answer) {
        /** Refuse partial turns without including either message in diagnostics. */
        public Turn {
            if (question == null || question.isBlank() || answer == null || answer.isBlank()) {
                throw new IllegalArgumentException("Only complete chat turns can be sent");
            }
        }

        @Override public String toString() { return "Turn[redacted]"; }
    }

    // Even two empty messages cost this many bytes, including the separators before the next turn.
    private static final int PAIR_BYTES =
            "{\"role\":\"user\",\"content\":\"\"},{\"role\":\"assistant\",\"content\":\"\"},".length();

    static void append(ArrayNode input, List<Turn> history, String current, int instructionChars) throws Failure {
        if (history == null) throw new IllegalArgumentException("An explicit history list is required");
        // Bound the tree before allocating a node for every pair. ResponseBounds.encode still
        // enforces the exact UTF-8 byte budget after JSON escaping, tools and settings.
        long minimum = (long) instructionChars + current.length() + (long) history.size() * PAIR_BYTES;
        if (minimum > ResponseBounds.REQUEST_BYTES) throw new Failure(Kind.INCOMPLETE, "input_too_long");
        for (var turn : new ArrayList<>(history)) {
            if (turn == null) throw new IllegalArgumentException("Only complete chat turns can be sent");
            minimum += (long) turn.question().length() + turn.answer().length();
            if (minimum > ResponseBounds.REQUEST_BYTES) throw new Failure(Kind.INCOMPLETE, "input_too_long");
            input.addObject().put("role", "user").put("content", turn.question());
            input.addObject().put("role", "assistant").put("content", turn.answer());
        }
        input.addObject().put("role", "user").put("content", current);
    }
}
