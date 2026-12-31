package com.xenoamess.cyan_potion.laevateinn.tracking;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Kind;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Query;
import com.xenoamess.cyan_potion.laevateinn.tracking.LiteratureWatch.Result;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/** Anonymous index lookups. Only the approved term and public search options leave the game. */
public final class PublicLiteratureService implements LiteratureWatch.Service {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final Transport HTTPS = new Transport(HttpClient::sendAsync, Duration.ofSeconds(15));
    private final ProxySelector proxy;
    private final Transport transport;
    private final Clock clock;
    // A service belongs to one grant. A blind reviewer must perform their own lookup.
    private final Map<String, Cached> records = new HashMap<>();
    private final Map<String, Cached> resolutions = new HashMap<>();
    private record Cached(Instant expires, String result, String registeredTarget) {
        @Override public String toString() { return "Publication update record"; }
    }

    /** Use the game's current network selector. The caller supplies a live permission check for each term. */
    public PublicLiteratureService(ProxySelector proxy) {
        this(proxy, HTTPS);
    }

    PublicLiteratureService(ProxySelector proxy, Transport transport) {
        this(proxy, transport, Clock.systemUTC());
    }

    PublicLiteratureService(ProxySelector proxy, Transport transport, Clock clock) {
        this.proxy = Objects.requireNonNull(proxy);
        this.transport = transport;
        this.clock = clock;
    }

    /** Accept a receipt only for an exact public lookup URL, including its encoded identifier. */
    public static boolean updatePage(String doi, String page) {
        return Crossref.work(doi).toASCIIString().equals(page) || DataCite.work(doi).toASCIIString().equals(page);
    }

    /** Coalesce repeat lookups within a grant. Never cache failures or follow links from index responses. */
    public synchronized String publicationUpdates(String doi, BooleanSupplier permitted)
            throws IOException, InterruptedException {
        try {
            String term = WatchTarget.publicationDoi(doi);
            Transport.requirePermission(permitted);
            var previous = records.get(term);
            if (previous != null && previous.expires().isAfter(clock.instant())) return previous.result();
            if (!term.startsWith("10.48550/arxiv.") && !term.startsWith("10.5281/zenodo.")) {
                try {
                    return lookup(term, true, permitted);
                } catch (IndexUnavailable unavailable) {
                    Transport.requirePermission(permitted);
                }
            }
            return lookup(term, false, permitted);
        } catch (RuntimeException invalid) {
            throw new IOException("无法核对公开 DOI 或网络设置。");
        }
    }

    /** Report the resolver's first hop separately from the registry record. Never visit the returned URL. */
    public synchronized String citationUpdates(String doi, BooleanSupplier permitted)
            throws IOException, InterruptedException {
        String term = WatchTarget.publicationDoi(doi);
        String metadata = publicationUpdates(term, permitted);
        var previous = resolutions.get(term);
        var result = (ObjectNode) JSON.readTree(metadata);
        if (previous != null && previous.expires().isAfter(clock.instant())) {
            result.set("doiRedirect", JSON.readTree(previous.result()));
        } else {
            var resolver = URI.create("https://doi.org/" + term);
            try {
                var reply = transport.head(proxy, resolver, permitted);
                var locations = reply.headers().allValues("Location");
                if (redirect(reply.statusCode()) && locations.size() == 1) {
                    ResponsesClient.exactPublicPage(locations.getFirst()).ifPresent(target -> {
                        var checked = clock.instant();
                        var evidence = result.putObject("doiRedirect").put("resolver", resolver.toASCIIString())
                                .put("status", reply.statusCode()).put("location", target)
                                .put("checkedAt", checked.toString()).put("destinationRead", false);
                        resolutions.put(term, new Cached(checked.plus(Duration.ofMinutes(5)), evidence.toString(), null));
                    });
                }
            } catch (IOException | IllegalArgumentException unavailable) {
                // Failure of this optional lookup must not erase a valid registry result.
            }
        }
        Transport.requirePermission(permitted);
        if (!result.has("doiRedirect")) result.putNull("doiRedirect");
        else {
            // Compare with the latest deposit even when the hop came from the short-lived cache.
            var hop = (ObjectNode) result.get("doiRedirect");
            var primary = records.get(term).registeredTarget();
            if (primary != null) hop.put("matchesRegisteredTarget", primary.equals(hop.path("location").textValue()));
        }
        return result.toString();
    }

    private static boolean redirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private String lookup(String term, boolean crossref, BooleanSupplier permitted)
            throws IOException, InterruptedException {
        URI uri = crossref ? Crossref.work(term) : DataCite.work(term);
        byte[] body = transport.get(proxy, uri, Kind.PUBLISHED, permitted);
        Instant checked = clock.instant();
        String result;
        String primary = null;
        try {
            var data = JSON.readTree(body);
            var record = crossref ? Crossref.updates(term, data) : DataCite.versions(term, data);
            // The primary URL is local comparison data only. Never visit it or forward the field.
            if (crossref) {
                var value = data.at("/message/resource/primary/URL");
                if (value.isTextual()) primary = ResponsesClient.exactPublicPage(value.textValue()).orElse(null);
            }
            result = JSON.writeValueAsString(record.put("url", uri.toASCIIString()).put("checkedAt", checked.toString()));
        } catch (IOException | RuntimeException invalid) {
            throw new IndexUnavailable("公开索引记录不完整或与所查 DOI 不符。");
        }
        Transport.requirePermission(permitted);
        records.put(term, new Cached(checked.plus(Duration.ofMinutes(5)), result, primary));
        return result;
    }

    @Override public Result check(Query query, BooleanSupplier permitted) throws IOException, InterruptedException {
        try {
            if (query == null || query.allowModel() || query.limit() < 1 || query.limit() > 50
                    || !WatchTarget.validatedTerm(query.kind(), query.term()).equals(query.term())) {
                throw new IOException("请核对公开文献查询。");
            }
            boolean crossref = "crossref".equals(query.source());
            if (!crossref && !("opencitations".equals(query.source()) && query.kind() == Kind.PUBLISHED)) {
                throw new IOException("此文献来源不支持本次查询。");
            }
            URI uri = crossref ? Crossref.uri(query) : OpenCitations.uri(query);
            byte[] body = transport.get(proxy, uri, query.kind(), permitted);
            try {
                var data = JSON.readTree(body);
                return crossref ? Crossref.parse(query, data) : OpenCitations.parse(query, data);
            } catch (IOException | RuntimeException invalid) {
                // Never include server data or Jackson excerpts in an error or the local gap record.
                throw new IOException("公开书目响应不完整、超出上限或与查询不符。");
            }
        } catch (RuntimeException invalid) {
            throw new IOException("无法核对公开文献查询或网络设置。");
        }
    }

    @FunctionalInterface
    interface Sender {
        CompletableFuture<HttpResponse<byte[]>> send(HttpClient client, HttpRequest request,
                                                     HttpResponse.BodyHandler<byte[]> handler);
    }

    /** An unavailable index permits fallback. A routing or permission failure never does. */
    private static final class IndexUnavailable extends IOException {
        private static final long serialVersionUID = 1L;
        IndexUnavailable(String message) { super(message); }
    }

    /** Share provider limits across profiles, but never share proxy routes, cookies or TLS connections. */
    static final class Transport {
        // Anonymous pools: Crossref 5 lookups/s (1 search/s), OpenCitations 180/min,
        // DataCite 500/5 min (https://support.datacite.org/docs/rate-limit).
        private final Map<String, Gate> providers = Map.of("api.crossref.org", new Gate(200),
                "api.opencitations.net", new Gate(334), "api.datacite.org", new Gate(600), "doi.org", new Gate(250));
        private final Sender sender;
        private final Duration timeout;

        Transport(Sender sender, Duration timeout) {
            this.sender = sender;
            this.timeout = timeout;
        }

        private byte[] get(ProxySelector proxy, URI uri, Kind kind, BooleanSupplier permitted)
                throws IOException, InterruptedException {
            String accept = "api.crossref.org".equals(uri.getHost())
                    ? "application/vnd.crossref-api-message+json, application/json" : "application/json";
            var request = HttpRequest.newBuilder(uri).timeout(timeout).header("Accept", accept)
                    .header("User-Agent", "LaevateinnMathResearch/1.0").GET().build();
            var response = exchange(proxy, request, kind, permitted);
            if (response.statusCode() != 200) {
                throw new IndexUnavailable("公开书目查询失败，HTTP " + response.statusCode() + "。");
            }
            return response.body();
        }

        private HttpResponse<byte[]> head(ProxySelector proxy, URI uri, BooleanSupplier permitted)
                throws IOException, InterruptedException {
            var request = HttpRequest.newBuilder(uri).timeout(timeout).header("Accept", "text/html")
                    .header("User-Agent", "LaevateinnMathResearch/1.0").HEAD().build();
            return exchange(proxy, request, Kind.PUBLISHED, permitted);
        }

        private HttpResponse<byte[]> exchange(ProxySelector proxy, HttpRequest request, Kind kind,
                                              BooleanSupplier permitted) throws IOException, InterruptedException {
            URI uri = request.uri();
            Gate gate = providers.get(uri.getHost());
            if (gate == null) throw new IOException("文献来源不可用。");
            synchronized (gate) {
                gate.await();
                requirePermission(permitted);
                var client = client(proxy, uri);
                try {
                    requirePermission(permitted);
                    gate.delay(kind == Kind.ACTIVE ? 1000 : gate.spacing);
                    HttpResponse<byte[]> response;
                    try {
                        response = send(client, request);
                    } catch (IndexUnavailable unavailable) {
                        gate.backoff(0);
                        throw unavailable;
                    }
                    gate.received(response.statusCode(), response.headers());
                    requirePermission(permitted);
                    return response;
                } finally {
                    client.shutdownNow();
                }
            }
        }

        private HttpResponse<byte[]> send(HttpClient client, HttpRequest request) throws IOException, InterruptedException {
            var pending = sender.send(client, request, HttpResponse.BodyHandlers.limiting(
                    HttpResponse.BodyHandlers.ofByteArray(), 1024 * 1024));
            try {
                return pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException | ExecutionException unavailable) {
                throw new IndexUnavailable("公开书目查询超时或响应读取失败。");
            } finally {
                if (!pending.isDone()) pending.cancel(true);
            }
        }

        private static HttpClient client(ProxySelector proxy, URI uri) throws IOException {
            // HttpClient silently bypasses unsupported proxy types. Pin one valid route for this request.
            var first = proxy.select(uri).getFirst();
            ProxySelector fixed;
            if (first == Proxy.NO_PROXY) fixed = HttpClient.Builder.NO_PROXY;
            else if (first.type() == Proxy.Type.HTTP && first.address() instanceof InetSocketAddress address
                    && address.getPort() > 0 && !address.getHostString().isBlank()) fixed = ProxySelector.of(address);
            else throw new IOException("公开书目查询的网络代理不可用。");
            try {
                var tls = SSLContext.getInstance("TLS");
                tls.init(new KeyManager[0], null, null);
                return HttpClient.newBuilder().proxy(fixed).sslContext(tls).followRedirects(HttpClient.Redirect.NEVER)
                        .connectTimeout(Duration.ofSeconds(5)).build();
            } catch (GeneralSecurityException unavailable) {
                throw new IOException("无法建立公开书目的安全连接。");
            }
        }

        private static void requirePermission(BooleanSupplier permitted) throws IOException, InterruptedException {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (!permitted.getAsBoolean()) throw new IOException("本次文献查询已取消。");
        }
    }

    private static final class Gate {
        final long spacing;
        private long next = System.nanoTime();
        private long retrySeconds = 1;

        Gate(long spacing) {
            this.spacing = spacing;
        }

        void delay(long millis) {
            next = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        }

        void received(int status, HttpHeaders headers) {
            if (status == 429 || status >= 500) {
                long fallback = status == 429 ? 60 : 2;
                String retry = headers.firstValue("Retry-After").orElse(Long.toString(fallback));
                try {
                    long seconds = retry.matches("[0-9]+") ? Long.parseLong(retry)
                            : Duration.between(Instant.now(), ZonedDateTime.parse(retry,
                                    DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()).toSeconds() + 1;
                    backoff(seconds);
                } catch (NumberFormatException | DateTimeException invalid) {
                    backoff(fallback);
                }
            } else {
                retrySeconds = 1;
            }
        }

        void backoff(long seconds) {
            delay(TimeUnit.SECONDS.toMillis(Math.max(retrySeconds, seconds)));
            retrySeconds = Math.min(60, retrySeconds * 2);
        }

        void await() throws IOException, InterruptedException {
            long remaining;
            while ((remaining = next - System.nanoTime()) > 0) {
                if (remaining > TimeUnit.SECONDS.toNanos(1))
                    throw new IndexUnavailable("公开书目来源限流，请稍后重试。");
                TimeUnit.NANOSECONDS.sleep(remaining);
            }
        }
    }
}
