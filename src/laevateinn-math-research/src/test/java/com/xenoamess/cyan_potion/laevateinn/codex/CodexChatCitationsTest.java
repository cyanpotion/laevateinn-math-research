package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class CodexChatCitationsTest {
    private static final String FIRST = "https://papers.example.test/first";
    private static final String SECOND = "https://papers.example.test/second";
    private final CodexChatCitations citations = new CodexChatCitations();

    private static ObjectNode message(String id) {
        var item = JsonNodeFactory.instance.objectNode().put("type", "message").put("id", id)
                .put("role", "assistant").put("status", "completed");
        item.putArray("content").addObject().put("type", "output_text").put("text", "answer")
                .putArray("annotations").addObject().put("type", "url_citation").put("url", FIRST);
        return item;
    }

    @Test void joinsTextExactlyAndKeepsOnlyOrderedDistinctPublicPages() {
        var item = message("a").put("phase", "final_answer");
        var annotations = item.withArray("/content/0/annotations");
        annotations.addObject().put("type", "url_citation").put("url", "HTTPS://Papers.Example.Test:443/first?q=x");
        item.withArray("/content").addObject().put("type", "output_text").put("text", "\n数学 🧮 ")
                .putArray("annotations").addObject().put("type", "url_citation").put("url", SECOND + "#abstract");
        citations.observe(item, 10);
        item.removeAll();
        String answer = "answer\n数学 🧮 ";
        var pages = citations.pages("a", answer, 9);
        assertEquals(List.of(FIRST, SECOND + "#abstract"), pages);
        assertThrows(UnsupportedOperationException.class, () -> pages.add("extra"));
        assertTrue(citations.pages("A", answer, 9).isEmpty());
        assertTrue(citations.pages("a", answer.strip(), 9).isEmpty());
        assertTrue(citations.pages("a", "answer", 9).isEmpty());
        assertTrue(citations.pages("a", answer, 10).isEmpty());
        assertTrue(citations.pages("a", answer, 11).isEmpty());
    }

    @Test void acceptsAnUnphasedAnswerButRejectsMalformedOrUnsuccessfulMessages() {
        citations.observe(message("a"), 2);
        citations.observe(message("b").putNull("phase"), 3);
        assertEquals(List.of(FIRST), citations.pages("a", "answer", 1));
        assertEquals(List.of(FIRST), citations.pages("b", "answer", 1));
        var missing = message("missing");
        missing.remove("status");
        for (var item : List.of(missing, message("unknown").put("type", "other"),
                message("role").put("role", "user"), message("phase").put("phase", "commentary"),
                message("badPhase").put("phase", false), message("status").put("status", "failed"),
                message("error").put("error", "failure"), message("partial").put("incomplete_details", "partial"),
                message(" "), message("null").putNull("id"), message("number").put("id", 4))) {
            citations.observe(item, 4);
            assertTrue(citations.pages(item.path("id").asText(), "answer", 1).isEmpty());
        }
    }

    @Test void longIdsMustMatchInFullAndOnlyRepeatedIdsLoseTheirCitations() {
        String prefix = "m".repeat(1024);
        citations.observe(message(prefix + "a"), 2);
        assertEquals(List.of(FIRST), citations.pages(prefix + "a", "answer", 1));
        assertTrue(citations.pages(prefix + "b", "answer", 1).isEmpty());
        citations.observe(message(prefix + "b"), 3);
        citations.observe(message(prefix + "a"), 4);
        assertTrue(citations.pages(prefix + "a", "answer", 1).isEmpty());
        assertEquals(List.of(FIRST), citations.pages(prefix + "b", "answer", 1));
    }

    @Test void everyPartMustBeValidEvenAfterManyCitations() {
        for (var extra : List.of(
                JsonNodeFactory.instance.objectNode().put("type", "refusal").put("text", ""),
                JsonNodeFactory.instance.objectNode().put("type", "output_text").put("text", 0),
                JsonNodeFactory.instance.objectNode().put("type", "output_text").put("text", "").put("status", "failed"))) {
            var item = manyPages();
            item.withArray("/content").add(extra);
            var attempt = new CodexChatCitations();
            attempt.observe(item, 2);
            assertTrue(attempt.pages("a", "answer", 1).isEmpty());
            assertTrue(attempt.pages("a", "answer0", 1).isEmpty());
        }
    }

    @Test void textTitlesAndUnrelatedOrPrivateMetadataCannotSupplyPages() {
        var item = message("a");
        item.putArray("annotations").addObject().put("type", "url_citation").put("url", FIRST);
        item.withObject("/content/0").put("text", FIRST);
        var entries = item.withArray("/content/0/annotations").removeAll();
        entries.addObject().put("type", "url").put("url", FIRST);
        entries.addObject().put("type", "url_citation").put("title", FIRST);
        entries.addObject().put("type", "url_citation").put("url", FIRST).put("error", "failed");
        entries.addObject().put("type", "url_citation").put("url", FIRST).put("status", "incomplete");
        for (String url : List.of("file:///C:/notes.txt", "https://papers.internal/a", FIRST + "?token=private",
                FIRST + "#session=private", "https://reader@papers.example.test/first", SECOND)) {
            entries.addObject().put("type", "url_citation").put("url", url);
        }
        citations.observe(item, 2);
        assertEquals(List.of(SECOND), citations.pages("a", FIRST, 1));
    }

    @Test void repeatedIdsArePermanentlyRejectedWithinThisAttemptOnly() {
        citations.observe(message("a"), 2);
        citations.observe(message("a"), 3);
        citations.observe(message("a"), 4);
        citations.observe(message("b").put("status", "failed"), 5);
        citations.observe(message("b"), 6);
        citations.observe(message("c"), 7);
        assertTrue(citations.pages("a", "answer", 1).isEmpty());
        assertTrue(citations.pages("b", "answer", 1).isEmpty());
        assertEquals(List.of(FIRST), citations.pages("c", "answer", 1));
        var next = new CodexChatCitations();
        next.observe(message("a"), 9);
        assertEquals(List.of(FIRST), next.pages("a", "answer", 8));
    }

    private static ObjectNode manyPages() {
        var item = message("a");
        var entries = item.withArray("/content/0/annotations");
        for (int i = 1; i <= 130; i++) {
            entries.addObject().put("type", "url_citation").put("url", FIRST + "/" + i);
        }
        return item;
    }

    @Test void keepsLateCitationsAndMessagesWithoutEvictingOrRevivingEarlierIds() {
        citations.observe(manyPages(), 2);
        for (int i = 1; i <= 512; i++) citations.observe(message("m" + i), 2 + i);
        var pages = citations.pages("a", "answer", 1);
        assertEquals(131, pages.size());
        assertEquals(FIRST + "/130", pages.getLast());
        assertEquals(List.of(FIRST), citations.pages("m512", "answer", 1));
        citations.observe(message("a"), 600);
        assertTrue(citations.pages("a", "answer", 1).isEmpty());
    }

    @Test void longMessagesStillNeedAnExactMatchAndCannotDisplaceEarlierCitations() {
        citations.observe(message("first"), 2);
        var item = message("large");
        String suffix = "x".repeat(4 << 20);
        item.withArray("/content").addObject().put("type", "output_text").put("text", suffix);
        citations.observe(item, 3);
        assertTrue(citations.pages("large", "answer", 1).isEmpty());
        assertEquals(List.of(FIRST), citations.pages("large", "answer" + suffix, 1));
        assertEquals(List.of(FIRST), citations.pages("first", "answer", 1));
    }
}
