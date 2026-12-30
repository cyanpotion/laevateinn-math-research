package com.xenoamess.cyan_potion.laevateinn.sources;

import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class DmtcsArticleTest {
    static final String SHORT = "https://dmtcs.episciences.org/3543";
    static final String DOI = "10.46298/dmtcs.3543";
    static final String ARTICLE = "https://dmtcs.episciences.org/en/articles/3543";
    static final String PDF = ARTICLE + "/download";
    static final String JSON = ARTICLE + "/json";
    static final String VERSION = "dmtcs.3543/hal-00452702v2";
    private static final DmtcsArticle TARGET = DmtcsArticle.parse(DOI).orElseThrow();

    // Reduced public /json schema with synthetic text. No request, PDF or author data.
    static byte[] metadata(String title) {
        return """
                {
                  "journal":{
                    "journal_metadata":{"issn":{"value":"1365-8050"}},
                    "journal_article":{
                      "titles":{"title":%s}, "@publication_type":"full_text",
                      "publisher_item":{"item_number":{"value":"3543","@item_number_type":"article_number"}},
                      "program":[{"@name":"AccessIndicators"},{"related_item":{"intra_work_relation":{
                        "@relationship-type":"isSameAs","value":"https://hal.science/hal-00452702v2"}}}],
                      "doi_data":{"doi":"10.46298/dmtcs.3543","resource":"http://dmtcs.episciences.org/3543",
                        "collection":[
                          {"item":{"resource":"https://hal.science/hal-00452702v2/document"}},
                          {"item":{"resource":{"value":"https://hal.science/hal-00452702v2/document",
                                                "@mime_type":"application/pdf"}}}]}
                    }
                  },
                  "database":{"current":{
                    "url":"http://dmtcs.episciences.org/3543","type":{"title":"article"},
                    "files":{"link":"http://dmtcs.episciences.org/3543/pdf"},"isTmp":false,
                    "journal":{"code":"dmtcs","url":"http://dmtcs.episciences.org"},
                    "status":{"id":16,"label":{"en":"published"}},
                    "version":2,"mainPdfUrl":"https://hal.science/hal-00452702v2/document",
                    "repository":{"name":"HAL","identifier":"oai:HAL:hal-00452702v2",
                      "doc_url":"https://hal.science/hal-00452702v2",
                      "paper_url":"https://hal.science/hal-00452702v2/document"},
                    "identifiers":{"document_item_number":3543,"permanent_item_number":3543,
                      "repository_identifier":"hal-00452702"},
                    "cited_by":{"1":{"doi":"10.46298/dmtcs.9999"}}
                  }}
                }
                """.formatted(new TextNode(title)).getBytes(UTF_8);
    }

    @Test void articleAndDoiAliasesUseOnlyTheEnglishJournalEndpoints() {
        for (var origin : List.of(ARTICLE, PDF, SHORT, SHORT + "/pdf", ARTICLE.replace("/en/", "/fr/"),
                PDF.replace("/en/", "/fr/"), ARTICLE.replace("/en/", "/"), PDF.replace("/en/", "/"),
                DOI, "https://doi.org/" + DOI, "https://DOI.ORG/10.46298/DMTCS.3543")) {
            var article = DmtcsArticle.parse(origin).orElseThrow();
            assertEquals("3543", article.id());
            assertEquals(JSON, article.metadataUri().toString());
            assertEquals(PDF, article.pdfUri().toString());
        }
    }

    @Test void rejectsAmbiguousOriginsBeforeAnyTransport() {
        assertEquals(Optional.empty(), DmtcsArticle.parse(null));
        for (var origin : List.of("", " " + ARTICLE, ARTICLE + "\n", ARTICLE + "/", PDF + "#page=3",
                ARTICLE + "?language=en", ARTICLE + "/../1", ARTICLE.replace("/en/", "/de/"),
                ARTICLE.replace("https:", "http:"), ARTICLE.replace("3543", "03543"),
                ARTICLE.replace("3543", "0"), ARTICLE.replace("3543", "３５４３"), JSON,
                ARTICLE.replace("3543", "%33"), ARTICLE.replace("org/", "org:443/"),
                ARTICLE.replace("org/", "org.invalid/"), ARTICLE.replace("org/", "org@example.com/"),
                ARTICLE.replace("articles/", "articles%2F"), SHORT + "/download", SHORT + "/pdf?x",
                SHORT + "/pdf#page=2", SHORT + "/", SHORT.replace("3543", "03543"),
                SHORT.replace("3543", "en/3543"), SHORT.replace("org/", "org.example/"),
                DOI + "/download", DOI + "v2", DOI.replace("3543", "-1"), DOI.replace("46298", "46299"),
                "https://doi.org/" + DOI + "?x", "https://example.org/" + DOI, "http://doi.org/" + DOI))
            assertTrue(DmtcsArticle.parse(origin).isEmpty(), origin);
    }

    @Test void bindsTheArticleAndHalRevisionWithoutUsingCitations() throws Exception {
        String title = "Comptage de mots « α »";
        var record = TARGET.read(metadata(title));
        assertEquals(title, record.title());
        assertEquals(VERSION, record.version());
        assertTrue(TARGET.acceptsVersion(record.version()));
        assertFalse(TARGET.acceptsVersion(null));
        for (var pin : List.of(DOI, "hal-00452702v2", "dmtcs.3543/hal-00452702", VERSION + "/document",
                VERSION.replace("v2", "v0"), VERSION.replace("v2", "v02"),
                VERSION.replace("00452702", "00000000"), VERSION.replace("3543", "35430")))
            assertFalse(TARGET.acceptsVersion(pin), pin);
        var different = DmtcsArticle.parse("10.46298/dmtcs.81").orElseThrow();
        assertFalse(different.acceptsVersion(record.version()));
        assertThrows(IOException.class, () -> different.read(metadata(title)));
        String changed = new String(metadata(title), UTF_8).replace("3543", "81")
                .replace("00452702", "01234567").replace("v2", "v11").replace("\"version\":2", "\"version\":11");
        assertEquals("dmtcs.81/hal-01234567v11", different.read(changed.getBytes(UTF_8)).version());
    }

    private static void rejected(String field, String replacement) {
        String original = new String(metadata("Counting"), UTF_8);
        String altered = original.replace(field, replacement);
        assertNotEquals(original, altered);
        assertThrows(IOException.class, () -> TARGET.read(altered.getBytes(UTF_8)), field);
    }

    @Test void rejectsWithdrawalsWrongJournalAndConflictingArticleIdentifiers() {
        rejected("1365-8050", "1234-5678");
        rejected("\"code\":\"dmtcs\"", "\"code\":\"other\"");
        rejected("dmtcs.episciences.org", "dmtcs.episciences.org.invalid");
        rejected("3543/pdf", "3542/pdf");
        rejected("\"isTmp\":false", "\"isTmp\":true");
        rejected("\"id\":16", "\"id\":17");
        rejected("published", "withdrawn");
        rejected("full_text", "abstract_only");
        rejected("\"title\":\"article\"", "\"title\":\"erratum\"");
        rejected("\"value\":\"3543\"", "\"value\":\"3544\"");
        rejected("\"document_item_number\":3543", "\"document_item_number\":\"3543\"");
        rejected("\"permanent_item_number\":3543", "\"permanent_item_number\":3544");
        rejected(DOI, "10.46298/dmtcs.3544");
        rejected("\"doi\":\"" + DOI + "\"", "\"doi\":[\"" + DOI + "\"]");
        rejected("\"doi\":\"" + DOI + "\"", "\"doi\":\"wrong\",\"doi\":\"" + DOI + "\"");
    }

    @Test void refusesPartialOrConflictingRepositoryEvidence() {
        rejected("\"name\":\"HAL\"", "\"name\":\"other\"");
        rejected("oai:HAL:hal-00452702v2", "oai:HAL:hal-00452702v1");
        rejected("isSameAs", "isVersionOf");
        rejected("hal.science", "example.org");
        rejected("\"repository_identifier\":\"hal-00452702\"", "\"repository_identifier\":\"hal-00452703\"");
        rejected("\"mainPdfUrl\":\"https:", "\"mainPdfUrl\":\"http:");
        rejected("\"paper_url\":\"https:", "\"paper_url\":\"http:");
        rejected("\"resource\":\"https:", "\"resource\":\"http:");
        rejected("\"version\":2", "\"version\":1");
        rejected("\"version\":2", "\"version\":2.0");
        rejected("\"version\":2", "\"version\":\"2\"");
        rejected("\"version\":2", "\"version\":1,\"version\":2");
    }

    @Test void comparesThePrimaryTitleOnlyInItsOwnLanguage() throws Exception {
        String document = new String(metadata("Counting"), UTF_8).replace("\"titles\":",
                "\"@language\":\"en\",\"title_translations\":{\"en\":[\"Counting\"],\"fr\":[\"Dénombrement\"]},\"titles\":");
        assertEquals("Counting", TARGET.read(document.getBytes(UTF_8)).title());
        for (String replacement : List.of("[\"Another\"]", "[\"Counting\",\"Another\"]", "null")) {
            var altered = document.replace("[\"Counting\"]", replacement);
            assertThrows(IOException.class, () -> TARGET.read(altered.getBytes(UTF_8)));
        }
    }

    @Test void malformedInputNeverEchoesTheRemoteDocument() {
        assertThrows(IOException.class, () -> TARGET.read(null));
        for (byte[] input : List.of(new byte[0], new byte[]{(byte) 0xff}, metadata(" "), metadata("one\ntwo"),
                "null".getBytes(UTF_8), "{}".getBytes(UTF_8), "<html>private</html>".getBytes(UTF_8),
                (new String(metadata("private"), UTF_8) + "{}").getBytes(UTF_8))) {
            var invalid = assertThrows(IOException.class, () -> TARGET.read(input));
            assertFalse(invalid.getMessage().contains("private"));
            assertNull(invalid.getCause());
        }
    }
}
