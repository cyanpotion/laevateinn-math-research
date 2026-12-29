package com.xenoamess.cyan_potion.laevateinn.provider;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PublicationUpdatesTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String DOI = "10.1234/example";
    private static final String URL = "https://api.crossref.org/v1/works/" + DOI;
    private static final String TOOL = "publication_updates";

    @Test void recordsOnlyTheCurrentCoordinatorsVerifiedPagesAndRetainsAuthorization() throws Exception {
        var updates = new PublicationUpdates((doi, active) -> {
            assertEquals(DOI, doi);
            assertTrue(active.getAsBoolean());
            return JSON.createObjectNode().put("url", URL).put("DOI", DOI).toString();
        }, () -> true);
        var docs = Map.of("article.txt", "a");
        var reader = ResearchTools.reviewEvidence(docs, () -> true);
        assertThrows(IllegalStateException.class, () -> reader.withPublicationUpdates(updates));
        var definition = new ResearchTools.Definition("read_file", "Read scratch.",
                JSON.createObjectNode().put("type", "object"));
        var writer = new ResearchTools(List.of(definition), (n, a) -> "scratch", true);
        var args = JSON.createObjectNode().put("doi", DOI);
        assertEquals("scratch", writer.call("first", "read_file", JSON.createObjectNode()));
        var tools = writer.withEvidence(docs, () -> true).withPublicationUpdates(updates);
        assertTrue(tools.proofInventory());
        assertFalse(tools.readOnlyReview());
        assertThrows(IOException.class, () -> reader.call("read", TOOL, args));
        assertThrows(IOException.class, () -> tools.call("first", TOOL, args));
        assertTrue(updates.includeIn(List.of()).isEmpty());
        assertEquals("a", tools.call("second", "read_evidence", JSON.createObjectNode().put("path", "article.txt")));
        assertEquals(URL, JSON.readTree(tools.call("third", TOOL, args)).get("url").asText());
        assertEquals(List.of("https://example.org/a", URL), updates.includeIn(List.of("https://example.org/a")));
        assertEquals(List.of(URL), updates.includeIn(List.of(URL)));
        var other = new PublicationUpdates((doi, active) -> fail(), () -> true);
        assertEquals(List.of(), other.includeIn(List.of()));
    }

    @Test void missingOrInaccessibleRecordsAreToolFeedbackAndNeverCountAsSources() throws Exception {
        var count = new AtomicInteger();
        var updates = new PublicationUpdates((doi, active) -> {
            count.incrementAndGet();
            if (doi.equals(DOI)) throw new IOException("private exception");
            return JSON.createObjectNode().put("url", "https://example.org/forged").toString();
        }, () -> true);
        var args = JSON.createObjectNode().put("doi", DOI);
        assertTrue(updates.call(args.deepCopy().put("url", URL)).contains("仅填写"));
        assertTrue(updates.call(JSON.createObjectNode()).contains("仅填写"));
        assertEquals(0, count.get());
        String error = updates.call(args);
        assertTrue(error.contains("未取得"));
        assertFalse(error.contains("private"));
        assertEquals(error, updates.call(args.put("doi", "10.1234/other")));
        assertEquals(2, count.get());
        assertEquals(List.of(), updates.includeIn(List.of()));
    }

    @Test void revocationDuringLookupSuppressesBothRecordAndReceipt() {
        var live = new AtomicBoolean(true);
        var updates = new PublicationUpdates((doi, active) -> {
            assertTrue(live.getAndSet(false));
            return JSON.createObjectNode().put("url", URL).toString();
        }, live::get);
        var args = JSON.createObjectNode().put("doi", DOI);
        assertThrows(IOException.class, () -> updates.call(args));
        assertThrows(IOException.class, () -> updates.call(args));
        assertTrue(updates.includeIn(List.of()).isEmpty());
    }
}
