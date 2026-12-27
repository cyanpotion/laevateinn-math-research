package com.xenoamess.cyan_potion.laevateinn.tracking;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Kind;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Query;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenCitationsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Query QUERY = new Query(Kind.PUBLISHED, "10.1234/target", "opencitations",
            Instant.parse("2025-11-03T00:00:00Z"), 50, false, new RuleLoader.Snapshot("private", "id", Map.of()));

    @Test
    void preservesNestedDoiPathsAndEscapesReservedCharacters() {
        var nested = new Query(Kind.PUBLISHED, "10.1234/a/b+c;2", "opencitations", null, 50, false, QUERY.rules());
        assertEquals("https://api.opencitations.net/index/v2/citations/doi:10.1234/a/b%2Bc%3B2",
                OpenCitations.uri(nested).toString());
    }

    @Test
    void readsIncomingCitationsByPublicDoiWithoutDroppingLateIndexedWorks() throws IOException {
        assertEquals("https://api.opencitations.net/index/v2/citations/doi:10.1234/target",
                OpenCitations.uri(QUERY).toString());
        var rows = JSON.readTree("""
                [
                  {"citing":"omid:br/0123 doi:10.2345/PAPER pmid:456 doi:10.2345/preprint",
                   "cited":"omid:br/0456 doi:10.1234/old doi:10.1234/TARGET","creation":"2019-01-01"},
                  {"citing":"doi:10.2345/preprint doi:10.2345/paper omid:br/0123",
                   "cited":"[index] => doi:10.1234/target; [other] => doi:10.1234/old"}
                ]
                """);
        var findings = OpenCitations.parse(QUERY, rows).findings();
        assertEquals(1, findings.size());
        var finding = findings.getFirst();
        assertEquals("doi:10.2345/paper", finding.work());
        assertEquals("https://doi.org/10.2345/paper", finding.url());
        assertTrue(finding.change().contains("待查原文"));
    }

    @Test
    void fallsBackToTheBibliographicOmidOnlyOnTheOfficialResolver() throws IOException {
        var rows = JSON.readTree("""
                [{"cited":"doi:10.1234/target","citing":"pmid:234 omid:br/000987","url":"https://invalid.example/"}]
                """);
        var finding = OpenCitations.parse(QUERY, rows).findings().getFirst();
        assertEquals("omid:br/000987", finding.work());
        assertEquals("https://w3id.org/oc/meta/br/000987", finding.url());
    }

    @Test
    void rejectsReversedReferencesPartialMatchesAndUnsafeIdentifiers() throws IOException {
        for (String row : new String[]{
                "{\"cited\":\"doi:10.9999/other\",\"citing\":\"doi:10.1234/target\"}",
                "{\"cited\":\"doi:10.1234/target-extra\",\"citing\":\"doi:10.9999/safe\"}",
                "{\"cited\":\"doi:10.1234/target\",\"citing\":\"doi:10.9999/a/../b\"}",
                "{\"cited\":\"doi:10.1234/target\",\"citing\":\"doi:10.9999/author_profile.md\"}",
                "{\"cited\":\"doi:10.1234/target\",\"citing\":\"omid:br/1?redirect=example\"}",
                "{\"cited\":\"doi:10.1234/target\",\"citing\":42}",
                "{\"citing\":\"doi:10.9999/safe\"}"}) {
            var rows = JSON.createArrayNode();
            rows.addObject().put("cited", "doi:10.1234/target").put("citing", "doi:10.9999/safe");
            rows.add(JSON.readTree(row));
            assertThrows(IOException.class, () -> OpenCitations.parse(QUERY, rows), row);
        }
    }

    @Test
    void distinguishesAnEmptyIndexFromFailureAndOverflowBeforeDeduplication() throws IOException {
        var rows = JSON.createArrayNode();
        assertTrue(OpenCitations.parse(QUERY, rows).findings().isEmpty());
        assertThrows(IOException.class, () -> OpenCitations.parse(QUERY, JSON.createObjectNode()));
        for (int i = 0; i <= QUERY.limit(); i++) {
            rows.addObject().put("cited", "doi:10.1234/target").put("citing", "doi:10.9999/safe");
        }
        assertThrows(IOException.class, () -> OpenCitations.parse(QUERY, rows));
    }
}
