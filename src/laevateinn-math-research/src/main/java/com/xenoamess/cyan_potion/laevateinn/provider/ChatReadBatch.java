package com.xenoamess.cyan_potion.laevateinn.provider;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexToolBudget;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Budget the serialized JSON, including escape sequences, before Codex can clip its middle. */
final class ChatReadBatch {
    // Each envelope fits one nine-page sheet (including failure numbers) or one continuation notice.
    private static final int ENVELOPE_BYTES = 512;
    private int remaining = CodexToolBudget.TEXT_BYTES - 2 - ENVELOPE_BYTES;
    private final ArrayNode entries = JsonNodeFactory.instance.arrayNode();

    boolean hasRoom() { return remaining >= ENVELOPE_BYTES + 4; }

    void add(ObjectNode entry) {
        remaining -= entry.toString().getBytes(UTF_8).length + 1;
        entries.add(entry);
    }

    /** Return the first UTF-16 index still to deliver, or zero if this page is complete. */
    int fitText(ObjectNode entry, String text, int offset) {
        int bytes = remaining - ENVELOPE_BYTES;
        int end = offset;
        while (end < text.length()) {
            int cp = text.codePointAt(end);
            int size = switch (cp) {
                case '"', '\\', '\n', '\r', '\t', '\f', '\b' -> 2;
                default -> cp < 32 ? 6 : cp < 128 ? 1 : cp < 2048 ? 2 : cp < 65536 ? 3 : 4;
            };
            if (size > bytes) break;
            bytes -= size;
            end += Character.charCount(cp);
        }
        entry.put("text", text.substring(offset, end));
        if (end < text.length()) entry.put("partial", true);
        return end == text.length() ? 0 : end;
    }

    String json() { return entries.toString(); }
}
