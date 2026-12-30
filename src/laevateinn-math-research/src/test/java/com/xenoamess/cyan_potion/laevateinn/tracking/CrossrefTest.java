package com.xenoamess.cyan_potion.laevateinn.tracking;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Kind;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Query;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CrossrefTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final RuleLoader.Snapshot RULES = new RuleLoader.Snapshot("local only", "local", Map.of());
    private static final Query ACTIVE = new Query(Kind.ACTIVE, "图 + trees&rows=99", "crossref",
            Instant.EPOCH, 2, false, RULES);
    private static final Query PUBLISHED = new Query(Kind.PUBLISHED, "10.1234/a+b", "crossref",
            null, 50, false, RULES);

    @Test void onlyAuthorizedSearchTextOrDoiGoesToTheFixedEndpoint() {
        assertEquals("https://api.crossref.org/v1/works?query.bibliographic=%E5%9B%BE+%2B+trees%26rows%3D99"
                + "&rows=2&sort=published&order=desc&select=DOI,title", Crossref.uri(ACTIVE).toASCIIString());
        assertEquals("https://api.crossref.org/v1/works/10.1234/a%2Bb", Crossref.uri(PUBLISHED).toASCIIString());
    }

    @Test void journalHintsSupportNoticeSearchWithoutForwardingUncheckedMetadata() throws IOException {
        var input = JSON.readTree("""
                {"status":"ok","message-type":"work","message":{
                  "DOI":"10.1234/A+B","title":["A source"],"container-title":["Example Journal",
                    {"private":"author"},"Author: Example Person","hidden\\ncommand"],
                  "ISSN":["1234-567X","1234-5679","invalid",null],"author":[{"name":"private"}],
                  "resource":{"primary":{"URL":"https://example.org/private"}},
                  "updated-by":[{"type":"erratum","DOI":"10.5678/fix"}]}}
                """);
        var result = Crossref.updates(PUBLISHED.term(), input);
        assertEquals(JSON.readTree("[\"Example Journal\"]"), result.path("container-title"));
        assertEquals(JSON.readTree("[\"1234-567X\",\"1234-5679\"]"), result.path("ISSN"));
        assertFalse(result.toString().contains("private"));
        assertEquals("10.5678/fix", result.at("/updated-by/0/DOI").textValue());
    }

    @Test void updateLinksKeepTheirDirectionAndOnlyPublicFieldsEvenInsideDates() throws IOException {
        var input = JSON.readTree("""
                {"status":"ok","message-type":"work","message":{
                  "DOI":"10.1234/A+B","title":["Trees"],"author":[{"name":"private"}],
                  "updated-by":[{"source":"publisher","type":"erratum","DOI":"10.5678/fix","label":"Erratum",
                    "extra":"private","updated":{"date-parts":[[2012,7,1]],"date-time":"2012-07-01T00:00:00Z",
                        "timestamp":1341100800000,"extra":"private"}}],
                  "update-to":[{"type":"correction","DOI":"10.5678/original"}],
                  "update-policy":"https://doi.org/10.1234/policy"}}
                """);
        var result = Crossref.updates(PUBLISHED.term(), input);
        assertFalse(result.toString().contains("private"));
        assertEquals(JSON.readTree("""
                [{"source":"publisher","type":"erratum","DOI":"10.5678/fix","label":"Erratum",
                  "updated":{"date-parts":[[2012,7,1]],"date-time":"2012-07-01T00:00:00Z",
                  "timestamp":1341100800000}}]
                """), result.get("updated-by"));
        assertEquals(input.at("/message/update-to"), result.get("update-to"));
        assertEquals("https://doi.org/10.1234/policy", result.path("update-policy").textValue());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"title\":null", "\"title\":\"Trees\"", "\"title\":[\"Trees\",{}]",
            "\"title\":[\"private\\nnext\"]", "\"update-policy\":[]", "\"updated-by\":{}",
            "\"update-to\":null", "\"updated-by\":[null]", "\"updated-by\":[{\"type\":\"erratum\"}]",
            "\"updated-by\":[{\"DOI\":\"10.1234/../other\",\"type\":\"erratum\"}]",
            "\"update-to\":[{\"DOI\":\"10.1234/ok\",\"type\":false}]"
    })
    void rejectsMalformedMetadata(String field) throws IOException {
        var input = JSON.readTree("""
                {"status":"ok","message-type":"work","message":{"DOI":"10.1234/a+b",%s}}
                """.formatted(field));
        assertThrows(IOException.class, () -> Crossref.updates(PUBLISHED.term(), input));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"label\":null", "\"source\":[]", "\"source\":\"Bearer private_token\"",
            "\"updated\":123", "\"updated\":{\"date-time\":[]}", "\"updated\":{\"timestamp\":1.5}",
            "\"updated\":{\"date-parts\":[2012]}", "\"updated\":{\"date-parts\":[[2012,\"x\"]]}",
            "\"updated\":{\"date-parts\":[[2012,7,1,0]]}", "\"updated\":{\"other\":\"private\"}"
    })
    void malformedSecondUpdateCannotTurnIntoAValidPartialResponse(String field) throws IOException {
        var input = JSON.readTree("""
                {"status":"ok","message-type":"work","message":{"DOI":"10.1234/a+b",
                  "updated-by":[{"type":"correction","DOI":"10.1234/first"},
                                {"type":"retraction","DOI":"10.1234/last",%s}]}}
                """.formatted(field));
        assertThrows(IOException.class, () -> Crossref.updates(PUBLISHED.term(), input));
    }

    @Test void readsLatestWindowInOrderAndRebuildsLinksFromValidatedDois() throws IOException {
        var body = JSON.readTree("""
                {"status":"ok","message-type":"work-list","message":{"total-results":50,"items":[
                  {"DOI":"10.1234/NEW","title":["Trees"],"URL":"https://example.invalid/tracker"},
                  {"DOI":"10.5678/old","title":[]}]}}
                """);
        var findings = Crossref.parse(ACTIVE, body).findings();
        assertEquals(2, findings.size());
        assertEquals("doi:10.1234/new", findings.getFirst().work());
        assertEquals("https://doi.org/10.1234/new", findings.getFirst().url());
        assertEquals("Trees", findings.getFirst().title());
        assertTrue(findings.getFirst().change().contains("待查原文"));
        assertEquals("10.5678/old", findings.getLast().title());
    }

    @Test void emptyListRequiresAnExplicitZeroAndCompleteEnvelope() throws IOException {
        var body = JSON.readTree("""
                {"status":"ok","message-type":"work-list","message":{"total-results":0,"items":[]}}
                """);
        assertTrue(Crossref.parse(ACTIVE, body).findings().isEmpty());
        assertThrows(IOException.class, () -> Crossref.parse(PUBLISHED, body));
        assertThrows(IOException.class, () -> Crossref.parse(ACTIVE, JSON.readTree("{\"status\":\"failed\"}")));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"items\":[]}", "{\"total-results\":1,\"items\":[]}",
            "{\"total-results\":3,\"items\":[{\"DOI\":\"10.1234/a\"},{\"DOI\":\"10.1234/b\"},{\"DOI\":\"10.1234/c\"}]}",
            "{\"total-results\":2,\"items\":[{\"DOI\":\"10.1234/a\"},{\"DOI\":\"10.1234/../other\"}]}",
            "{\"total-results\":1,\"items\":[{\"DOI\":\"10.1234/a\",\"title\":[\"private\\nnext\"]}]}",
            "{\"total-results\":1,\"items\":[{\"DOI\":\"10.1234/a\",\"title\":\"malformed\"}]}"
    })
    void rejectsTruncatedOversizedAndUnsafeListsWithoutReturningPartialResults(String message) throws IOException {
        var body = JSON.createObjectNode().put("status", "ok").put("message-type", "work-list");
        body.set("message", JSON.readTree(message));
        assertThrows(IOException.class, () -> Crossref.parse(ACTIVE, body));
    }

    @Test void distinguishesReportedZeroFromMissingCountAndTracksCountChangesForTheRightWork() throws IOException {
        var body = JSON.createObjectNode().put("status", "ok").put("message-type", "work");
        var work = body.putObject("message").put("DOI", "10.1234/A+B").put("reference-count", 15);
        assertThrows(IOException.class, () -> Crossref.parse(PUBLISHED, body));
        work.put("is-referenced-by-count", 0);
        var baseline = Crossref.parse(PUBLISHED, body).findings().getFirst();
        assertEquals("10.1234/a+b", baseline.title());
        assertTrue(baseline.change().contains("0"));
        assertTrue(baseline.change().contains("待查原文"));
        work.put("is-referenced-by-count", 8);
        assertNotEquals(baseline.identity(), Crossref.parse(PUBLISHED, body).findings().getFirst().identity());
        work.put("DOI", "10.1234/a+b-extra");
        assertThrows(IOException.class, () -> Crossref.parse(PUBLISHED, body));
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "0.5", "\"4\"", "9223372036854775808", "null"})
    void refusesUnusableCitationCounts(String count) throws IOException {
        var body = JSON.readTree("""
                {"status":"ok","message-type":"work","message":{"DOI":"10.1234/a+b","is-referenced-by-count":%s}}
                """.formatted(count));
        assertThrows(IOException.class, () -> Crossref.parse(PUBLISHED, body));
    }
}
