package com.xenoamess.cyan_potion.laevateinn.sources;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpHeaders;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.xenoamess.cyan_potion.laevateinn.sources.DmtcsArticleTest.*;
import static com.xenoamess.cyan_potion.laevateinn.sources.DmtcsPdfTest.article;
import static com.xenoamess.cyan_potion.laevateinn.sources.DmtcsSourceTest.TITLE;
import static com.xenoamess.cyan_potion.laevateinn.sources.DmtcsSourceTest.response;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class DmtcsDownloadTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(2);
    private static final String RECORD = "application/json";
    private static final String DOCUMENT = "application/pdf";

    @Test void fetchesOnlyTheOfficialRecordThenTheDocumentAndBindsBothToTheReceipt() throws Exception {
        var json = metadata(TITLE);
        var pdf = article(TITLE);
        for (String origin : List.of("https://doi.org/" + DOI, PDF.replace("/en/", "/fr/"), SHORT, SHORT + "/pdf")) {
            var calls = new ArrayList<String>();
            var result = PublicPreprint.fetch(origin, () -> true, (request, handler) -> {
                calls.add(request.uri().toString());
                assertEquals("GET", request.method());
                assertTrue(request.bodyPublisher().isEmpty());
                assertEquals(TIMEOUT, request.timeout().orElseThrow());
                var headers = request.headers();
                if (calls.size() == 1) {
                    assertEquals(JSON, request.uri().toString());
                    assertEquals(Set.of("Accept", "Accept-Encoding", "User-Agent"), headers.map().keySet());
                    assertEquals(List.of("identity"), headers.allValues("Accept-Encoding"));
                    assertEquals(List.of(RECORD), headers.allValues("Accept"));
                    return response(request, "application/json; charset=UTF-8", json);
                }
                assertEquals(2, calls.size());
                assertEquals(PDF, request.uri().toString());
                assertEquals(Set.of("Accept", "User-Agent"), headers.map().keySet());
                assertEquals(List.of(DOCUMENT), headers.allValues("Accept"));
                return response(request, DOCUMENT, pdf);
            }, TIMEOUT).orElseThrow();
            assertEquals(List.of(JSON, PDF), calls);
            assertEquals(VERSION, result.version());
            assertEquals(TITLE, result.receipt().title());
            assertEquals(SourceDesk.hash(json), result.receipt().abstractSha256());
            assertEquals(SourceDesk.hash(pdf), result.receipt().pdfSha256());
            assertArrayEquals(pdf, result.pdf());
            assertTrue(result.matches(ARTICLE));
            assertTrue(result.matches(SHORT));
            assertTrue(result.matches(SHORT + "/pdf"));
            assertFalse(result.matches(SHORT + "1"));
            assertFalse(result.matches(ARTICLE.replace("3543", "3544")));
            assertThrows(IOException.class, () -> PublicPreprint.verify(origin, result.pdf()));
        }
    }

    // A rejected record must end the lookup before a PDF request, even when the body names another URL.
    private static void rejected(String target, String actual, int status, Map<String, List<String>> headers, byte[] body) {
        var calls = new ArrayList<String>();
        var failure = assertThrows(IOException.class, () -> PublicPreprint.fetch(ARTICLE, () -> true, (request, handler) -> {
            calls.add(request.uri().toString());
            if (PDF.equals(target) && calls.size() == 1) return response(request, RECORD, metadata(TITLE));
            assertEquals(target, request.uri().toString());
            return response(request, URI.create(actual), status, HttpHeaders.of(headers, (_, _) -> true), body);
        }, TIMEOUT));
        assertEquals(JSON.equals(target) ? List.of(JSON) : List.of(JSON, PDF), calls);
        assertFalse(failure.getMessage().contains(TITLE));
        assertNull(failure.getCause());
    }

    @Test void wrongPaperWithdrawalsAndConflictingRepositoryRecordsStopBeforeDownload() {
        var valid = new String(metadata(TITLE), UTF_8);
        for (String invalid : List.of(valid.replace("3543", "3544"), valid.replace("published", "withdrawn"),
                valid.replace("oai:HAL:hal-00452702v2", "oai:HAL:hal-00452702v1"),
                valid.replace("https://hal.science/", "https://example.invalid/"))) {
            assertNotEquals(valid, invalid);
            rejected(JSON, JSON, 200, Map.of("Content-Type", List.of(RECORD)), invalid.getBytes(UTF_8));
        }
    }

    @Test void aDifferentVisibleTitleCannotUseTheMetadataOfThisArticle() throws Exception {
        rejected(PDF, PDF, 200, Map.of("Content-Type", List.of(DOCUMENT)), article("Another synthetic article"));
    }

    @ParameterizedTest
    @ValueSource(strings = {JSON, PDF})
    void rejectsUnexpectedOrConflictingHeadersAndRedirectsOnEitherRequest(String target) throws Exception {
        String type = target.equals(JSON) ? RECORD : DOCUMENT;
        byte[] body = target.equals(JSON) ? metadata(TITLE) : article(TITLE);
        String other = target.replace("3543", "3544");
        var normal = Map.of("Content-Type", List.of(type));
        var redirect = Map.of("Content-Type", List.of(type), "Location", List.of(other));
        rejected(target, target, 200, Map.of("Content-Type", List.of("text/html")), body);
        rejected(target, target, 200, Map.of("Content-Type", List.of(type, "text/html")), body);
        rejected(target, target, 200, Map.of("Content-Type", List.of(type), "Content-Encoding", List.of("gzip")), body);
        rejected(target, target, 302, redirect, body);
        rejected(target, target, 200, redirect, body);
        rejected(target, other, 200, normal, body);
    }

    @Test void revokedAuthorizationAfterMetadataCannotStartTheDownload() {
        var active = new AtomicBoolean(true);
        assertThrows(InterruptedException.class, () -> PublicPreprint.fetch(ARTICLE, active::get, (request, handler) -> {
            assertEquals(JSON, request.uri().toString());
            active.set(false);
            return response(request, RECORD, metadata(TITLE));
        }, TIMEOUT));
        assertFalse(active.get());
    }
}
