package com.xenoamess.cyan_potion.laevateinn.tracking;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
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
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.time.Duration;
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

    /** Use the game's current network selector. The caller supplies a live permission check for each term. */
    public PublicLiteratureService(ProxySelector proxy) {
        this(proxy, HTTPS);
    }

    PublicLiteratureService(ProxySelector proxy, Transport transport) {
        this.proxy = Objects.requireNonNull(proxy);
        this.transport = transport;
    }

    /** Read one public Crossref work without registering a watch or following any links in the record. */
    public String publicationUpdates(String doi, BooleanSupplier permitted) throws IOException, InterruptedException {
        try {
            String term = WatchTarget.validatedTerm(Kind.PUBLISHED, doi);
            URI uri = Crossref.work(term);
            byte[] body = transport.get(proxy, uri, true, Kind.PUBLISHED, permitted);
            String result;
            try {
                var updates = Crossref.updates(term, JSON.readTree(body));
                result = JSON.writeValueAsString(updates.put("url", uri.toASCIIString()));
            } catch (IOException | RuntimeException invalid) {
                throw new IOException("Crossref 更新记录不完整或与所查 DOI 不符。");
            }
            Transport.requirePermission(permitted);
            return result;
        } catch (RuntimeException invalid) {
            throw new IOException("无法核对期刊 DOI 或网络设置。");
        }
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
            byte[] body = transport.get(proxy, uri, crossref, query.kind(), permitted);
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

    /** Share provider limits across profiles, but never share proxy routes, cookies or TLS connections. */
    static final class Transport {
        private final Gate crossref = new Gate();
        private final Gate citations = new Gate();
        private final Sender sender;
        private final Duration timeout;

        Transport(Sender sender, Duration timeout) {
            this.sender = sender;
            this.timeout = timeout;
        }

        private byte[] get(ProxySelector proxy, URI uri, boolean useCrossref, Kind kind, BooleanSupplier permitted)
                throws IOException, InterruptedException {
            String accept = useCrossref ? "application/vnd.crossref-api-message+json, application/json" : "application/json";
            var request = HttpRequest.newBuilder(uri).timeout(timeout).header("Accept", accept)
                    .header("User-Agent", "LaevateinnMathResearch/1.0").GET().build();
            Gate gate = useCrossref ? crossref : citations;
            synchronized (gate) {
                gate.await();
                requirePermission(permitted);
                var client = client(proxy, uri);
                try {
                    requirePermission(permitted);
                    // Crossref public pool: 1 search/s or 5 lookups/s. OpenCitations: 180/min.
                    gate.delay(useCrossref ? (kind == Kind.ACTIVE ? 1000 : 200) : 334);
                    var response = send(client, request);
                    if (response.statusCode() == 429) gate.delay(60_000);
                    if (response.statusCode() != 200) {
                        throw new IOException("公开书目查询失败，HTTP " + response.statusCode() + "。");
                    }
                    return response.body();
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
                throw new IOException("公开书目查询超时或响应读取失败。");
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
        private long next = System.nanoTime();

        void delay(long millis) {
            next = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        }

        void await() throws IOException, InterruptedException {
            long remaining;
            while ((remaining = next - System.nanoTime()) > 0) {
                if (remaining > TimeUnit.SECONDS.toNanos(1)) throw new IOException("公开书目来源限流，请稍后重试。");
                TimeUnit.NANOSECONDS.sleep(remaining);
            }
        }
    }
}
