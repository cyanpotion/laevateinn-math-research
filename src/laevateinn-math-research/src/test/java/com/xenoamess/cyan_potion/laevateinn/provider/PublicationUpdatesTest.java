package com.xenoamess.cyan_potion.laevateinn.provider;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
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

    @Test void blindReviewCanFollowAnIndexedCorrectionOnlyThroughTheDoiTool() throws Exception {
        String notice = DOI + "-correction";
        var updates = new PublicationUpdates((doi, permitted) -> {
            assertTrue(permitted.getAsBoolean());
            assertTrue(DOI.equals(doi) || notice.equals(doi));
            boolean original = DOI.equals(doi);
            var record = JSON.createObjectNode().put("DOI", doi).put("url", original ? URL : URL + "-correction");
            record.putArray(original ? "updated-by" : "update-to").addObject()
                    .put("type", "correction").put("DOI", original ? notice : DOI);
            return record.toString();
        }, () -> true);
        var tools = ResearchTools.citationReview(updates, () -> true);
        assertTrue(tools.citationReview());
        assertTrue(tools.readOnlyReview());
        assertTrue(tools.reviewActive());
        assertFalse(tools.proofInventory() || tools.chatAttachments());
        assertEquals(List.of(PublicationUpdates.definition()), tools.definitions());
        var args = JSON.createObjectNode().put("doi", DOI);
        var article = JSON.readTree(tools.call("article", TOOL, args));
        assertEquals("correction", article.at("/updated-by/0/type").textValue());
        assertEquals(notice, article.at("/updated-by/0/DOI").textValue());
        assertEquals(List.of(URL), updates.includeIn(List.of()));
        assertThrows(IOException.class, () -> tools.call("article", TOOL, args));
        var correction = JSON.readTree(tools.call("notice", TOOL, args.put("doi", notice)));
        assertEquals(DOI, correction.at("/update-to/0/DOI").textValue());
        assertEquals(List.of(URL, URL + "-correction"), updates.includeIn(List.of()));
    }

    @Test void blindReviewCannotAcquireOtherToolsOrBeForgedByCopyingTheDefinition() {
        var updates = new PublicationUpdates((_, _) -> fail(), () -> true);
        var tools = ResearchTools.citationReview(updates, () -> true);
        var docs = Map.of("article.txt", "private");
        assertThrows(IllegalStateException.class, () -> tools.withEvidence(docs, () -> true));
        assertThrows(IllegalStateException.class, () -> tools.withPublicationUpdates(updates));
        for (String name : List.of("read_evidence", "read_attachment", "run_shell", "read_file", "read_files",
                "search_files", "write_file", "apply_patch"))
            assertThrows(IOException.class, () -> tools.call(name, name, JSON.createObjectNode()));
        var forged = new ResearchTools(tools.definitions(), (_, _) -> fail());
        assertFalse(forged.citationReview() || forged.readOnlyReview() || forged.reviewActive());
        var extended = forged.withEvidence(docs, () -> true);
        assertFalse(extended.citationReview() || extended.readOnlyReview() || extended.reviewActive());
        assertFalse(ResearchTools.reviewEvidence(docs, () -> true).citationReview());
    }

    @Test void invalidBlindReviewArgumentsNeverReachTheLookup() throws Exception {
        var updates = new PublicationUpdates((_, _) -> fail(), () -> true);
        var tools = ResearchTools.citationReview(updates, () -> true);
        int id = 0;
        for (var args : List.of(JSON.createObjectNode(), JSON.createObjectNode().put("doi", 12),
                JSON.createObjectNode().putNull("doi"), JSON.createObjectNode().put("doi", DOI).put("url", URL),
                JSON.createObjectNode().put("doi", ""), JSON.createObjectNode().put("doi", "https://localhost/" + DOI),
                JSON.createObjectNode().put("doi", "10.1234/../private"),
                JSON.createObjectNode().put("doi", "file:///tmp/" + DOI),
                JSON.createObjectNode().put("doi", "https://example.org/path?doi=" + DOI),
                JSON.createObjectNode().put("doi", "https://example.org/path#" + DOI),
                JSON.createObjectNode().put("doi", "https://user@example.org/" + DOI),
                JSON.createObjectNode().put("doi", "https://example.org/" + DOI + "?token=private"),
                JSON.createObjectNode().put("doi", "10.48550/arXiv.2101.123"),
                JSON.createObjectNode().put("doi", "Bearer " + DOI))) {
            String feedback = tools.call("bad" + id++, TOOL, args);
            assertTrue(feedback.contains("仅填写"));
            assertFalse(feedback.contains("private"));
        }
        assertTrue(updates.includeIn(List.of()).isEmpty());
    }

    @Test void batchOnlySendsCanonicalIdentifiersAndRecordsMatchingUrlsInFirstUseOrder() throws Exception {
        var calls = new ArrayList<String>();
        var updates = new PublicationUpdates((doi, permitted) -> {
            assertTrue(permitted.getAsBoolean());
            calls.add(doi);
            if (doi.endsWith("missing")) throw new IOException("private error");
            String page = "https://api.crossref.org/v1/works/" + doi.replace("(", "%28").replace(")", "%29");
            if (doi.endsWith("mismatch")) page = URL;
            if (doi.endsWith("wrong")) doi = DOI;
            return JSON.createObjectNode().put("DOI", doi).put("url", page).toString();
        }, () -> true);
        var tools = ResearchTools.citationReview(updates, () -> true);
        var args = JSON.createObjectNode().put("doi", """
                [1] Article A. DOI:10.1234/EXAMPLE. https://dx.doi.org/10.1234/Example
                [2] No public identifier
                10.1234/missing, 10.1234/mismatch;10.1234/wrong
                private_key=private
                [3] (https://journal.org/article/10.1234/Vol(1)).
                """);
        var output = JSON.readTree(tools.call("all", TOOL, args));
        assertEquals(List.of(DOI, "10.1234/missing", "10.1234/mismatch", "10.1234/wrong", "10.1234/vol(1)"), calls);
        assertEquals(2, output.path("records").size());
        assertEquals(5, output.path("gaps").size());
        assertEquals(2, output.at("/gaps/0/line").asInt());
        assertEquals("10.1234/missing", output.at("/gaps/2/DOI").textValue());
        assertFalse(output.toString().contains("private"));
        assertEquals(List.of(URL, "https://api.crossref.org/v1/works/10.1234/vol%281%29"),
                updates.includeIn(List.of()));
    }

    @Test void bibliographiesCanMixDoiResolverUrlsAndVersionedArxivUrls() {
        var ids = PublicationIdentifiers.parse("""
                doi = {10.1234/EXAMPLE},
                https://doi.org/10.1234/a%2Bb?download=1
                arXiv:2101.00001v2 https://arxiv.org/pdf/2101.00001v3.pdf
                https://arxiv.org/abs/math/0601001
                DOI: 10.5281/zenodo.21
                """);
        assertEquals(List.of(DOI, "10.1234/a+b", "10.48550/arxiv.2101.00001", "10.48550/arxiv.math/0601001",
                "10.5281/zenodo.21"), ids.dois());
        assertTrue(ids.gaps().isEmpty());
    }

    @Test void revocationMidBatchDiscardsEvenTheFirstReceiptAndStopsLaterLookups() {
        var review = new AtomicBoolean(true);
        var calls = new AtomicInteger();
        var updates = new PublicationUpdates((doi, _) -> {
            if (calls.incrementAndGet() == 2) {
                review.set(false);
                throw new IOException();
            }
            return JSON.createObjectNode().put("DOI", doi).put("url", URL).toString();
        }, () -> true);
        var tools = ResearchTools.citationReview(updates, review::get);
        var args = JSON.createObjectNode().put("doi", DOI + "\n10.1234/b\n10.1234/c");
        assertThrows(IOException.class, () -> tools.call("all", TOOL, args));
        assertEquals(2, calls.get());
        assertTrue(updates.includeIn(List.of()).isEmpty());
    }

    @Test void bothPermissionsRemainLiveThroughLookupAndRevocationSuppressesTheReceipt() {
        var network = new AtomicBoolean(true);
        var review = new AtomicBoolean(true);
        var count = new AtomicInteger();
        var updates = new PublicationUpdates((_, permitted) -> {
            count.incrementAndGet();
            assertTrue(permitted.getAsBoolean());
            review.set(false);
            assertFalse(permitted.getAsBoolean());
            return JSON.createObjectNode().put("url", URL).put("DOI", DOI).toString();
        }, network::get);
        var args = JSON.createObjectNode().put("doi", DOI);
        var tools = ResearchTools.citationReview(updates, review::get);
        network.set(false);
        assertFalse(tools.reviewActive());
        assertThrows(IOException.class, () -> tools.call("offline", TOOL, args));
        network.set(true);
        assertTrue(tools.reviewActive());
        assertThrows(IOException.class, () -> tools.call("during", TOOL, args));
        assertTrue(tools.citationReview() && tools.readOnlyReview());
        assertFalse(tools.reviewActive());
        assertThrows(IOException.class, () -> tools.call("expired", TOOL, args));
        var unavailable = ResearchTools.citationReview(updates, () -> { throw new IllegalStateException("private"); });
        assertFalse(unavailable.reviewActive());
        var error = assertThrows(IOException.class, () -> unavailable.call("unknown", TOOL, args));
        assertFalse(error.getMessage().contains("private"));
        assertEquals(1, count.get());
        assertTrue(updates.includeIn(List.of()).isEmpty());
    }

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
        assertEquals("10.1234/other", JSON.readTree(updates.call(args.put("doi", "10.1234/other")))
                .at("/gaps/0/DOI").textValue());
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
