package com.xenoamess.cyan_potion.laevateinn.tracking;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.provider.PublicationUpdates;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Kind;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Query;
import com.xenoamess.cyan_potion.laevateinn.tracking.PublicLiteratureService.Sender;
import com.xenoamess.cyan_potion.laevateinn.tracking.PublicLiteratureService.Transport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.SSLSession;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class PublicLiteratureServiceTest {
    private static final RuleLoader.Snapshot RULES = new RuleLoader.Snapshot("private notes", "local", Map.of());
    private static final Query CITATIONS = new Query(Kind.PUBLISHED, "10.1234/work", "opencitations",
            Instant.EPOCH, 50, false, RULES);
    private static final String SEARCH = """
            {"status":"ok","message-type":"work-list","message":{"total-results":1,
             "items":[{"DOI":"10.1234/work","title":["A public title"]}]}}
            """;
    private static final String WORK = """
            {"status":"ok","message-type":"work","message":{"DOI":"10.1234/A+B","title":["Trees"],
             "URL":"https://private.invalid/","references":[{"DOI":"10.1234/private"}]}}
            """;
    private static final String PREPRINT = """
            {"data":{"id":"10.48550/arxiv.2101.00001","type":"dois","attributes":{
             "doi":"10.48550/arXiv.2101.00001","titles":[{"title":"Graphs"}],
             "url":"https://private.invalid","creators":[{"name":"private"}],
             "relatedIdentifiers":[
              {"relationType":"IsVersionOf","relatedIdentifierType":"DOI","relatedIdentifier":"10.1234/A+B"},
              {"relationType":"Cites","relatedIdentifierType":"DOI","relatedIdentifier":"10.1234/private"},
              {"relationType":"HasVersion","relatedIdentifierType":"URL","relatedIdentifier":"https://private.invalid"}]}}}
            """;

    private record Reply(HttpRequest request, int statusCode, byte[] body, HttpHeaders headers)
            implements HttpResponse<byte[]>, HttpResponse.ResponseInfo {
        Reply(HttpRequest request, int status, byte[] body) {
            this(request, status, body, HttpHeaders.of(Map.of(), (k, v) -> true));
        }
        public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
        public URI uri() { return request.uri(); }
        public Optional<SSLSession> sslSession() { return Optional.empty(); }
        public Optional<HttpResponse<byte[]>> previousResponse() { return Optional.empty(); }
    }

    // Feed synthetic bytes through the actual bounded subscriber. No sockets or external addresses are opened.
    private static Sender response(int status, String text) {
        return (client, request, handler) -> {
            var subscriber = handler.apply(new Reply(request, status, null));
            subscriber.onSubscribe(new Flow.Subscription() {
                public void request(long n) { }
                public void cancel() { }
            });
            subscriber.onNext(List.of(ByteBuffer.wrap(text.getBytes(UTF_8))));
            subscriber.onComplete();
            return subscriber.getBody().toCompletableFuture().thenApply(bytes -> new Reply(request, status, bytes));
        };
    }

    private static PublicLiteratureService service(ProxySelector proxy, Sender sender) {
        return new PublicLiteratureService(proxy, new Transport(sender, Duration.ofSeconds(3)));
    }

    private static PublicLiteratureService service(Sender sender) {
        return service(HttpClient.Builder.NO_PROXY, sender);
    }

    @Test void optionalUpdateCheckUsesTheSelectedAnonymousRouteAndReportsOnlyTheObservedUrl() throws Exception {
        var address = InetSocketAddress.createUnresolved("test.invalid", 8888);
        var expected = "https://api.crossref.org/v1/works/10.1234/a%2Bb";
        var sent = new AtomicInteger();
        var service = service(ProxySelector.of(address), (client, request, handler) -> {
            sent.incrementAndGet();
            assertEquals(expected, request.uri().toASCIIString());
            assertEquals(address, client.proxy().orElseThrow().select(request.uri()).getFirst().address());
            assertEquals(HttpClient.Redirect.NEVER, client.followRedirects());
            assertTrue(client.cookieHandler().isEmpty() && client.authenticator().isEmpty());
            assertTrue(request.timeout().isPresent() && client.connectTimeout().isPresent());
            assertEquals("GET", request.method());
            assertTrue(request.bodyPublisher().isEmpty());
            assertEquals(Set.of("Accept", "User-Agent"), request.headers().map().keySet());
            return response(200, WORK).send(client, request, handler);
        });
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var result = json.readTree(service.publicationUpdates("10.1234/A+B", () -> true));
        assertEquals(1, sent.get());
        assertEquals(expected, result.path("url").textValue());
        assertEquals("10.1234/a+b", result.path("DOI").textValue());
        assertEquals(json.readTree("[\"Trees\"]"), result.get("title"));
        assertEquals(json.createArrayNode(), result.get("updated-by"));
        assertEquals(json.createArrayNode(), result.get("update-to"));
        assertTrue(result.path("note").asText().contains("不能证明从未更正或撤稿"));
        assertDoesNotThrow(() -> Instant.parse(result.path("checkedAt").asText()));
        assertEquals(7, result.size());
        assertFalse(result.toString().contains("private"));
    }

    @Test void updateLookupRequiresABareApprovedDoiAndLivePermission() {
        var denied = service((client, request, handler) -> fail("must not send"));
        for (var term : List.of("", " 10.1234/a", "https://doi.org/10.1234/a", "10.1234/../a", "10.1234/a?secret",
                "10.1234/a#private", "10.1234/a%2Fb", "10.1234/sk-privatesynthetic", "10.48550/arxiv.123")) {
            assertThrows(IOException.class, () -> denied.publicationUpdates(term, () -> true));
        }
        assertThrows(IOException.class, () -> denied.publicationUpdates(null, () -> true));
        assertThrows(IOException.class, () -> denied.publicationUpdates("10.1234/a", () -> false));
        var checks = new AtomicInteger();
        assertThrows(IOException.class,
                () -> denied.publicationUpdates("10.1234/a", () -> checks.incrementAndGet() == 1));
        var active = new AtomicBoolean(true);
        var revoked = service((client, request, handler) -> {
            active.set(false);
            return response(200, WORK).send(client, request, handler);
        });
        assertThrows(IOException.class, () -> revoked.publicationUpdates("10.1234/a+b", active::get));
        assertFalse(active.get());
    }

    @Test void failedOrMismatchedLookupsNeverExposeDiagnosticsOrPartialUpdates() {
        for (var sender : List.of(response(307, WORK), response(500, "private"), response(200, SEARCH),
                response(200, WORK.replace("10.1234/A+B", "10.1234/private")),
                response(200, WORK.replace("\"DOI\":", "\"DOI\":\"private\",\"DOI\":")),
                response(200, WORK + "{}"), response(200, WORK + " ".repeat(1024 * 1024)),
                response(200, "private"), response(200, WORK.replace("\"ok\"", "\"private\"")))) {
            var error = assertThrows(IOException.class,
                    () -> service(sender).publicationUpdates("10.1234/a+b", () -> true));
            assertFalse(error.getMessage().contains("private"));
            assertNull(error.getCause());
        }
    }

    @Test void fallbackIsIndependentAndWatchStillOnlyUsesItsApprovedSource() {
        var sent = new ArrayList<String>();
        var service = service((client, request, handler) -> {
            sent.add(request.uri().getHost());
            return response(429, WORK).send(client, request, handler);
        });
        assertThrows(IOException.class, () -> service.publicationUpdates("10.1234/a+b", () -> true));
        assertThrows(IOException.class, () -> service.publicationUpdates("10.1234/b", () -> true));
        var search = new Query(Kind.ACTIVE, "trees", "crossref", Instant.EPOCH, 3, false, RULES);
        assertThrows(IOException.class, () -> service.check(search, () -> true));
        assertEquals(List.of("api.crossref.org", "api.datacite.org"), sent);
    }

    @Test void blindCitationLookupReportsTheFirstHopWithoutFetchingTheTargetOrCountingItAsRead() throws Exception {
        var sent = new ArrayList<String>();
        String target = "https://publisher.org/doi/full/10.1234/a+b";
        var service = service((client, request, handler) -> {
            assertEquals(HttpClient.Redirect.NEVER, client.followRedirects());
            assertTrue(client.cookieHandler().isEmpty());
            sent.add(request.method() + " " + request.uri());
            return switch (request.uri().getHost()) {
                case "api.crossref.org" -> response(200, WORK).send(client, request, handler);
                case "doi.org" -> redirect(request, 302, target);
                default -> fail("The resolver must never follow a destination");
            };
        });
        var updates = new PublicationUpdates(service, () -> true, true);
        var review = ResearchTools.citationReview(updates, () -> true);
        var json = new JsonMapper();
        var request = json.createObjectNode().put("doi", "10.1234/A+B");
        var first = json.readTree(review.call("one", "publication_updates", request));
        assertEquals(first, json.readTree(review.call("two", "publication_updates", request)));
        var hop = first.path("doiRedirect");
        assertEquals(target, hop.path("location").asText());
        assertEquals(302, hop.path("status").intValue());
        assertEquals("https://doi.org/10.1234/a+b", hop.path("resolver").textValue());
        assertFalse(hop.path("destinationRead").asBoolean(true));
        assertDoesNotThrow(() -> Instant.parse(hop.path("checkedAt").textValue()));
        String registry = "https://api.crossref.org/v1/works/10.1234/a%2Bb";
        assertEquals(List.of("GET " + registry, "HEAD https://doi.org/10.1234/a+b"), sent);
        assertEquals(List.of(registry), updates.includeIn(List.of()));
        assertThrows(IOException.class, () -> service.citationUpdates("10.1234/a+b", () -> false));
    }

    @Test void combinedIssueAndResolverMatchAreCheckableWithoutThePublisherSite() throws Exception {
        String target = "https://publisher.org/doi/full/10.1234/a+b";
        for (String registered : List.of(target, "https://publisher.org/other", "http://127.0.0.1/")) {
            String deposit = """
                    {"status":"ok","message-type":"work","message":{"DOI":"10.1234/A+B",
                     "volume":"5","issue":"4-5","page":"355-377","issued":{"date-parts":[[1999,1]]},
                     "article-number":{"ignored":1},"resource":{"primary":{"URL":"%s"}}}}
                    """.formatted(registered);
            var lookup = service((client, request, handler) -> switch (request.uri().getHost()) {
                case "api.crossref.org" -> response(200, deposit).send(client, request, handler);
                case "doi.org" -> redirect(request, 302, target);
                default -> fail("Unrequested page");
            });
            var result = new JsonMapper().readTree(lookup.citationUpdates("10.1234/A+B", () -> true));
            assertEquals(1999, result.path("issuedYear").intValue());
            assertEquals("5", result.path("volume").textValue());
            assertEquals("4-5", result.path("issue").textValue());
            assertEquals("355-377", result.path("page").textValue());
            assertFalse(result.has("article-number"));
            assertFalse(result.has("resource"));
            var match = result.at("/doiRedirect/matchesRegisteredTarget");
            if (registered.startsWith("http:")) assertTrue(match.isMissingNode());
            else assertEquals(target.equals(registered), match.booleanValue());
            if (!registered.equals(target)) assertFalse(result.toString().contains(registered));
        }
    }

    private static CompletableFuture<HttpResponse<byte[]>> redirect(HttpRequest request, int code, String... targets) {
        var headers = HttpHeaders.of(Map.of("Location", List.of(targets)), (k, v) -> true);
        return CompletableFuture.completedFuture(new Reply(request, code, new byte[0], headers));
    }

    @Test void anUnusableRedirectDoesNotDiscardMetadataOrPreventAnotherLookup() throws Exception {
        var lookups = new AtomicInteger();
        String target = "https://publisher.org/article";
        var service = service((client, request, handler) -> {
            if ("api.crossref.org".equals(request.uri().getHost())) return response(200, WORK).send(client, request, handler);
            assertEquals("doi.org", request.uri().getHost());
            return switch (lookups.incrementAndGet()) {
                case 1 -> redirect(request, 200, target);
                case 2 -> redirect(request, 302, target, "https://other.org/");
                case 3 -> redirect(request, 302, "http://127.0.0.1/");
                case 4 -> redirect(request, 302, target + "?access_token=invalid");
                default -> redirect(request, 303, target);
            };
        });
        var json = new JsonMapper();
        for (int i = 0; i < 4; i++) {
            var record = json.readTree(service.citationUpdates("10.1234/A+B", () -> true));
            assertEquals("10.1234/a+b", record.path("DOI").textValue());
            assertTrue(record.path("doiRedirect").isNull());
        }
        assertEquals(target, json.readTree(service.citationUpdates("10.1234/A+B", () -> true))
                .at("/doiRedirect/location").textValue());
    }

    @Test void syntheticReviewBatchKeepsNoticesAndVersionLeadsSeparate() throws Exception {
        var sent = new ArrayList<String>();
        var service = service((client, request, handler) -> {
            assertEquals(HttpClient.Redirect.NEVER, client.followRedirects());
            assertTrue(client.authenticator().isEmpty() && client.cookieHandler().isEmpty());
            assertEquals(Set.of("Accept", "User-Agent"), request.headers().map().keySet());
            sent.add(request.uri().toASCIIString());
            if ("api.datacite.org".equals(request.uri().getHost()))
                return response(200, PREPRINT).send(client, request, handler);
            return response(200, WORK.replace("\"URL\"", """
                    "updated-by":[{"DOI":"10.1234/notice","type":"retraction"}],"URL"
                    """)).send(client, request, handler);
        });
        var updates = new PublicationUpdates(service, () -> true);
        var review = ResearchTools.citationReview(updates, () -> true);
        var json = new JsonMapper();
        var answer = json.readTree(review.call("batch", "publication_updates", json.createObjectNode().put("doi", """
                [1] Graphs (2021). https://arxiv.org/abs/2101.00001v1
                [2] https://doi.org/10.1234/A%2BB
                doi:10.1234/a+b
                """)));
        assertEquals(List.of("https://api.datacite.org/dois/10.48550/arxiv.2101.00001",
                "https://api.crossref.org/v1/works/10.1234/a%2Bb"), sent);
        assertEquals(sent, updates.includeIn(List.of()));
        assertTrue(answer.path("gaps").isEmpty());
        assertEquals("10.1234/a+b", answer.at("/records/0/versions/0/DOI").textValue());
        assertEquals(1, answer.at("/records/0/versions").size());
        assertFalse(answer.at("/records/0").has("updated-by"));
        assertEquals("retraction", answer.at("/records/1/updated-by/0/type").textValue());
        assertFalse(answer.toString().contains("private"));
    }

    @Test void serviceFailureFallsBackToMatchedMetadataOnlyAndRechecksPermission() throws Exception {
        var sent = new ArrayList<String>();
        var service = service((client, request, handler) -> {
            sent.add(request.uri().getHost());
            boolean primary = "api.crossref.org".equals(request.uri().getHost());
            String work = PREPRINT.replace("10.48550/arxiv.2101.00001", "10.1234/a+b")
                    .replace("10.48550/arXiv.2101.00001", "10.1234/a+b");
            return response(primary ? 503 : 200, work).send(client, request, handler);
        });
        var result = service.publicationUpdates("10.1234/A+B", () -> true);
        assertTrue(result.contains("未取得 Crossref") && result.contains("api.datacite.org"));
        assertFalse(result.contains("private"));
        assertThrows(IOException.class, () -> service.publicationUpdates("10.1234/b", () -> true));
        assertEquals(List.of("api.crossref.org", "api.datacite.org", "api.datacite.org"), sent);
        var live = new AtomicBoolean(true);
        var cancelled = service((client, request, handler) -> {
            assertTrue(live.getAndSet(false));
            return response(429, WORK).send(client, request, handler);
        });
        assertThrows(IOException.class, () -> cancelled.publicationUpdates("10.1234/a+b", live::get));
    }

    @Test void malformedOrMismatchedVersionMetadataNeverYieldsEvidenceOrAPermanentMiss() throws Exception {
        String doi = "10.48550/arxiv.2101.00001";
        var sent = new AtomicInteger();
        var service = service((client, request, handler) -> {
            assertEquals("api.datacite.org", request.uri().getHost());
            return response(200, sent.incrementAndGet() == 1 ? PREPRINT.replace("10.48550/arXiv.2101.00001",
                    "10.1234/private") : PREPRINT).send(client, request, handler);
        });
        var updates = new PublicationUpdates(service, () -> true);
        var tools = ResearchTools.citationReview(updates, () -> true);
        var args = new JsonMapper().createObjectNode().put("doi", doi);
        String failed = tools.call("first", "publication_updates", args);
        assertTrue(failed.contains("未取得"));
        assertFalse(failed.contains("private"));
        assertTrue(updates.includeIn(List.of()).isEmpty());
        assertTrue(tools.call("again", "publication_updates", args).contains("IsVersionOf"));
        assertEquals(List.of(DataCite.work(doi).toASCIIString()), updates.includeIn(List.of()));
        assertEquals(2, sent.get());
    }

    @Test void cacheReusesOnlyFreshValidatedResultsWithinOneGrant() throws Exception {
        var sent = new AtomicInteger();
        var transport = new Transport((client, request, handler) -> {
            sent.incrementAndGet();
            return response(200, WORK).send(client, request, handler);
        }, Duration.ofSeconds(3));
        var clock = new Clock() {
            Instant now = Instant.EPOCH;
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { throw new UnsupportedOperationException(); }
            @Override public Instant instant() { return now; }
        };
        var service = new PublicLiteratureService(HttpClient.Builder.NO_PROXY, transport, clock);
        String first = service.publicationUpdates("10.1234/A+B", () -> true);
        clock.now = clock.now.plusSeconds(299);
        assertEquals(first, service.publicationUpdates("10.1234/a+b", () -> true));
        assertThrows(IOException.class, () -> service.publicationUpdates("10.1234/a+b", () -> false));
        assertEquals(1, sent.get());
        var independent = new PublicLiteratureService(HttpClient.Builder.NO_PROXY, transport, clock);
        assertNotEquals(first, independent.publicationUpdates("10.1234/a+b", () -> true));
        clock.now = clock.now.plusSeconds(1);
        assertNotEquals(first, service.publicationUpdates("10.1234/a+b", () -> true));
        assertEquals(3, sent.get());
    }

    @Test void anonymousGetsUseOnlyApprovedTermsOnTheSelectedRoute() throws Exception {
        var address = InetSocketAddress.createUnresolved("test.invalid", 8888);
        var sent = new ArrayList<URI>();
        var service = service(ProxySelector.of(address), (client, request, handler) -> {
            sent.add(request.uri());
            assertEquals(address, client.proxy().orElseThrow().select(request.uri()).getFirst().address());
            assertEquals(HttpClient.Redirect.NEVER, client.followRedirects());
            assertTrue(client.cookieHandler().isEmpty());
            assertTrue(client.authenticator().isEmpty());
            assertTrue(client.connectTimeout().isPresent());
            assertTrue(request.timeout().isPresent());
            assertEquals("GET", request.method());
            assertTrue(request.bodyPublisher().isEmpty());
            String accept = sent.size() == 1 ? "application/json" : "application/vnd.crossref-api-message+json, application/json";
            assertEquals(Map.of("Accept", List.of(accept), "User-Agent", List.of("LaevateinnMathResearch/1.0")),
                    request.headers().map());
            return response(200, sent.size() == 1 ? "[]" : SEARCH).send(client, request, handler);
        });
        assertTrue(service.check(CITATIONS, () -> true).findings().isEmpty());
        var active = new Query(Kind.ACTIVE, "trees & stars", "crossref", Instant.EPOCH, 3, false, RULES);
        assertEquals("A public title", service.check(active, () -> true).findings().getFirst().title());
        assertEquals(List.of(URI.create("https://api.opencitations.net/index/v2/citations/doi:10.1234/work"),
                URI.create("https://api.crossref.org/v1/works?query.bibliographic=trees+%26+stars"
                        + "&rows=3&sort=published&order=desc&select=DOI,title")), sent);
    }

    @Test void refusesUnsafeTermsUnknownSourcesAndWithdrawnPermissionBeforeDispatch() {
        var denied = service((client, request, handler) -> fail("must not send"));
        assertThrows(IOException.class, () -> denied.check(CITATIONS, () -> false));
        for (var invalid : List.of(
                new Query(Kind.ACTIVE, "file:///private", "crossref", null, 50, false, RULES),
                new Query(Kind.ACTIVE, "a@example.invalid", "crossref", null, 50, false, RULES),
                new Query(Kind.PUBLISHED, "10.1234/a?secret", "crossref", null, 50, false, RULES),
                new Query(Kind.PUBLISHED, "10.1234/../b", "opencitations", null, 50, false, RULES),
                new Query(Kind.ACTIVE, "x", "opencitations", null, 50, false, RULES),
                new Query(Kind.ACTIVE, "x", "https://invalid.example", null, 50, false, RULES),
                new Query(Kind.ACTIVE, "x", "crossref", null, 51, false, RULES),
                new Query(Kind.ACTIVE, "x", "crossref", null, 1, true, RULES))) {
            assertThrows(IOException.class, () -> denied.check(invalid, () -> true));
        }
        var allowed = new AtomicBoolean(true);
        var route = new ProxySelector() {
            public List<Proxy> select(URI uri) {
                allowed.set(false);
                return List.of(Proxy.NO_PROXY);
            }
            public void connectFailed(URI uri, SocketAddress address, IOException error) { fail(); }
        };
        var cancelled = service(route, (client, request, handler) -> fail("permission withdrawn while routing"));
        assertThrows(IOException.class, () -> cancelled.check(CITATIONS, allowed::get));
        assertFalse(allowed.get());
    }

    @Test void aBrokenRouteNeverFallsBackToDirectOrLeaksTheProxy() {
        var blocked = new ProxySelector() {
            public List<Proxy> select(URI uri) { throw new IllegalStateException("private proxy"); }
            public void connectFailed(URI uri, SocketAddress address, IOException error) { fail(); }
        };
        var service = service(blocked, (client, request, handler) -> fail("must not bypass proxy"));
        var error = assertThrows(IOException.class, () -> service.check(CITATIONS, () -> true));
        assertFalse(error.getMessage().contains("private"));
        assertNull(error.getCause());
    }

    @Test void unsupportedProxySelectionCannotBecomeADirectConnection() {
        var socks = new Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved("test.invalid", 1080));
        var unsupported = new ProxySelector() {
            public List<Proxy> select(URI uri) {
                assertNotEquals("api.datacite.org", uri.getHost(), "routing failures must not trigger fallback");
                return List.of(socks, Proxy.NO_PROXY);
            }
            public void connectFailed(URI uri, SocketAddress address, IOException error) { fail(); }
        };
        var service = service(unsupported, (client, request, handler) -> fail("must not bypass proxy"));
        assertThrows(IOException.class, () -> service.check(CITATIONS, () -> true));
        assertThrows(IOException.class, () -> service.publicationUpdates("10.1234/a+b", () -> true));
    }

    @Test void refusesRedirectsTruncationDuplicateKeysTrailingJsonAndOversizedBodies() {
        for (var sender : List.of(response(307, "[]"), response(206, "[]"), response(200, "[]{}"),
                response(200, "[{\"cited\":\"private\",\"cited\":\"doi:10.1234/work\",\"citing\":\"omid:br/1\"}]"),
                response(200, "[]" + " ".repeat(1024 * 1024)), response(200, "private"))) {
            var error = assertThrows(IOException.class, () -> service(sender).check(CITATIONS, () -> true));
            assertFalse(error.getMessage().contains("private"));
            assertNull(error.getCause());
        }
    }

    @Test void timesOutAndCancelsAStalledBody() {
        var pending = new CompletableFuture<HttpResponse<byte[]>>();
        var service = new PublicLiteratureService(HttpClient.Builder.NO_PROXY, new Transport(
                (client, request, handler) -> pending, Duration.ofMillis(20)));
        assertThrows(IOException.class, () -> service.check(CITATIONS, () -> true));
        assertTrue(pending.isCancelled());
    }

    @Test void interruptionPropagatesAndCancelsTheSingleInFlightRequest() {
        var pending = new CompletableFuture<HttpResponse<byte[]>>();
        var service = service((client, request, handler) -> {
            Thread.currentThread().interrupt();
            return pending;
        });
        try {
            assertThrows(InterruptedException.class, () -> service.check(CITATIONS, () -> true));
            assertTrue(pending.isCancelled());
        } finally {
            Thread.interrupted();
        }
    }

    @Test void stopsOnProviderRateLimitWithoutRetryingOrChangingSource() {
        var sent = new AtomicInteger();
        var service = service((client, request, handler) -> {
            sent.incrementAndGet();
            return response(429, "[]").send(client, request, handler);
        });
        assertThrows(IOException.class, () -> service.check(CITATIONS, () -> true));
        assertThrows(IOException.class, () -> service.check(CITATIONS, () -> true));
        assertEquals(1, sent.get());
    }

    @Test void watchKeepsTheBaselineAndRecordsAGapWhenTheNextIndexResponseIsIncomplete(@TempDir Path profile)
            throws Exception {
        var watch = new LiteratureWatch(profile, Path.of("."), Clock.fixed(Instant.ofEpochMilli(1000), ZoneOffset.UTC));
        var target = WatchTarget.active("local_article", "trees");
        watch.save(watch.settings(), new WatchSettings(WatchSettings.Scope.OFF, Set.of(), Set.of(),
                Map.of(target.paperId(), target.term()), WatchSettings.Cadence.WEEKLY, 7, Set.of("crossref"), 1, 0, 0));
        var active = List.of(target);
        assertEquals(new LiteratureWatch.Round(1, 1, 0, 0), watch.run(active, true, service(response(200, SEARCH))));
        assertEquals(new LiteratureWatch.Round(1, 0, 1, 0), watch.run(active, true, service(response(200, "{}"))));
        var state = watch.status().getFirst();
        assertEquals(1000, state.lastSuccess());
        assertEquals("doi:10.1234/work", state.history().getFirst().work());
        assertFalse(state.gap().isEmpty());
        assertTrue(state.pending().isEmpty());
    }
}
