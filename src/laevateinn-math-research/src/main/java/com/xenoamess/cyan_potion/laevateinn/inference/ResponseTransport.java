package com.xenoamess.cyan_potion.laevateinn.inference;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.xenoamess.cyan_potion.laevateinn.accounts.UsageWindows;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Kind;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Progress;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.StreamCause;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.ProtocolIssue;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;

import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.channels.ClosedChannelException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** HTTP and SSE framing. Failures retain routing diagnostics without keeping payloads. */
final class ResponseTransport implements AutoCloseable {
    static final Duration MODELS_REFRESH_TIMEOUT = Duration.ofSeconds(5);
    static final Duration STREAM_IDLE_TIMEOUT = Duration.ofMillis(300_000);
    private static final int MAX_ERROR_BYTES = 64 * 1024;
    static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    static final ObjectReader EVENTS = ResearchTools.stageReader(JSON);
    private final ProxySelector proxy;
    private final HttpClient shared;
    private final Set<HttpClient> active = ConcurrentHashMap.newKeySet();
    private final URI base;
    private final Duration streamIdle, backoff, httpBackoff;
    private volatile boolean closed;

    ResponseTransport(URI base) {
        this(base, null);
    }

    ResponseTransport(URI base, ProxySelector proxy) {
        this(base, proxy, STREAM_IDLE_TIMEOUT);
    }

    ResponseTransport(URI base, ProxySelector proxy, Duration streamIdle) {
        this(base, proxy, streamIdle, Duration.ofMillis(250), Duration.ofMillis(200));
    }

    ResponseTransport(URI base, ProxySelector proxy, Duration streamIdle, Duration backoff) {
        this(base, proxy, streamIdle, backoff, backoff);
    }

    private ResponseTransport(URI base, ProxySelector proxy, Duration streamIdle, Duration backoff, Duration httpBackoff) {
        this.backoff = backoff;
        this.httpBackoff = httpBackoff;
        this.base = base;
        this.proxy = proxy;
        this.streamIdle = streamIdle;
        shared = proxy == null ? builder().build() : null;
    }

    private static HttpClient.Builder builder() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20))
                .followRedirects(HttpClient.Redirect.NEVER);
    }

    // Pin the live selector's decision before marking a turn as sent. A new exchange must
    // never inherit an earlier connection or fall back to direct access after a route error.
    private HttpClient routedClient(URI destination) throws Failure {
        try {
            var routes = proxy.select(destination);
            if (routes != null && !routes.isEmpty()) {
                Proxy first = routes.getFirst();
                if (first == Proxy.NO_PROXY) return builder().proxy(HttpClient.Builder.NO_PROXY).build();
                if (first != null && first.type() == Proxy.Type.HTTP
                        && first.address() instanceof InetSocketAddress address) {
                    return builder().proxy(ProxySelector.of(address)).build();
                }
            }
        } catch (IllegalArgumentException | IllegalStateException | SecurityException unavailable) {
            // A selector diagnostic may include private configuration.
        }
        throw new Failure(Kind.TEMPORARY, "proxy_unavailable");
    }

    private Duration httpDelay(Failure failure, int retries) {
        Duration advised = retryDelay(failure.retryAfter());
        return advised != null ? advised : httpBackoff.multipliedBy(1L << retries);
    }

    private static Duration retryDelay(String header) {
        String hint = header.strip();
        if (!hint.isEmpty()) {
            try {
                if (hint.chars().allMatch(c -> c >= '0' && c <= '9')) return Duration.ofSeconds(Long.parseLong(hint));
                Instant retry = ZonedDateTime.parse(hint, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                Duration delay = Duration.between(Instant.now(), retry);
                return delay.isNegative() ? Duration.ZERO : delay;
            } catch (NumberFormatException | DateTimeParseException invalid) {
                // Ignore malformed advice. Never pass server text to the UI.
            }
        }
        return null;
    }

    private static Duration retryDelay(JsonNode headers) {
        if (!headers.isObject()) return null;
        for (var field : headers.properties()) {
            if (!field.getKey().equalsIgnoreCase("Retry-After")) continue;
            var value = field.getValue();
            if (!value.isTextual() && !value.isIntegralNumber()) return null;
            String header = value.asText();
            if (header.chars().anyMatch(ch -> ch != '\t' && (ch < 32 || ch > 126))) return null;
            return retryDelay(header);
        }
        return null;
    }

    // Codex 0.180.0 accepts a server-directed delay for exactly these capacity errors.
    // Only an error notification can supply fallback headers on the event itself.
    private static boolean directedCapacity(Failure failure) {
        return "server_is_overloaded".equals(failure.code()) || "policy_capacity_unavailable".equals(failure.code());
    }

    private static void capacityAdvice(Failure failure, JsonNode error, JsonNode event) {
        if (failure.stopReason != StreamCause.BUSY || failure.kind() != Kind.FAILED || !directedCapacity(failure))
            return;
        failure.capacityDelay = retryDelay(error.path("headers"));
        if (failure.capacityDelay == null && event != null) failure.capacityDelay = retryDelay(event.path("headers"));
    }

    JsonNode models(String token) throws IOException, InterruptedException {
        return models(token, null);
    }

    JsonNode models(String token, Consumer<UsageWindows> windows) throws IOException, InterruptedException {
        return models(token, windows, MODELS_REFRESH_TIMEOUT);
    }

    JsonNode models(String token, Consumer<UsageWindows> windows, Duration timeout)
            throws IOException, InterruptedException {
        return models(token, windows, timeout, () -> { });
    }

    JsonNode models(String token, Consumer<UsageWindows> windows, Duration timeout,
                    ResponsesClient.ReconnectCheck reconnect) throws IOException, InterruptedException {
        return models(() -> token, windows, timeout, reconnect);
    }

    JsonNode models(ResponsesClient.AccessToken token, Consumer<UsageWindows> windows, Duration timeout,
                    ResponsesClient.ReconnectCheck reconnect) throws IOException, InterruptedException {
        // Initial sign-in renewal precedes the catalog deadline, just as on the first login.
        checkActive();
        String current = token.current();
        long deadline = System.nanoTime() + timeout.toNanos();
        for (int retries = 0, httpRetries = 0; ; ) {
            checkActive();
            var builder = request(current, "models").header("Accept", "application/json").GET();
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw new HttpTimeoutException("Model catalog deadline exceeded");
            HttpRequest request = builder.timeout(Duration.ofNanos(remaining)).build();
            try {
                return exchange(request, null, windows, (body, receipt) -> {
                    JsonNode catalog = JSON.readTree(body);
                    if (catalog.hasNonNull("error")) throw receipt.serviceFailure(catalog, "error");
                    return catalog;
                });
            } catch (IOException error) {
                checkActive();
                Duration delay;
                if (error instanceof Failure failure && ResponseContinuation.temporaryHttp(failure)) {
                    if (httpRetries >= ResponseContinuation.MAX_HTTP_RETRIES) throw error;
                    delay = httpDelay(failure, httpRetries++);
                } else {
                    if (error instanceof Failure failure
                            && (failure.status() != 200 || failure.kind() != Kind.INTERRUPTED
                            || !failure.code().equals("body_interrupted"))) throw failure;
                    if (error instanceof JsonProcessingException
                            || (error instanceof SSLException tls && !handshakeEof(tls))
                            || retries >= ResponseContinuation.MAX_RECONNECTS) throw error;
                    delay = backoff.multipliedBy(1L << retries++);
                }
                if (delay.compareTo(Duration.ofNanos(deadline - System.nanoTime())) >= 0) throw error;
                Thread.sleep(delay);
                checkActive();
                reconnect.check();
                checkActive();
                current = token.current();
            }
        }
    }

    JsonNode respond(String token, JsonNode body, Stream stream,
                     Consumer<UsageWindows> windows) throws IOException, InterruptedException {
        return respond(() -> token, body, stream, windows);
    }

    JsonNode respond(ResponsesClient.AccessToken token, JsonNode body, Stream stream,
                     Consumer<UsageWindows> windows) throws IOException, InterruptedException {
        // Do not reserve a continuation if the tool result cannot fit in the request.
        byte[] payload = stream.bounds.encode(body);
        UUID id = null;
        // Each tool result starts a new exchange. No partial preview from the previous one
        // belongs to it. Reconnects below reuse the original request, including tool outputs.
        var continuation = new ResponseContinuation(stream.draw);
        stream.continuation = continuation;
        for (int reconnects = 0, httpRetries = 0; ; ) {
            // A tool or reconnect delay can outlive the login. Resolve only after that wait,
            // outside the HTTP retry block and before reserving the next POST in the ledger.
            checkActive();
            var builder = request(token.current(), "responses").timeout(streamIdle)
                    .header("Accept", "text/event-stream")
                    .header("Content-Type", "application/json");
            checkActive();
            if (id == null) {
                id = stream.newRequest();
            } else {
                if (stream.listener != null) {
                    UUID next = stream.listener.beforeReconnect(id, stream.accepted);
                    if (next == null || !next.equals(id) && !stream.requestIds.add(next))
                        throw new Failure(Kind.BUDGET, "invalid_request_id");
                    id = next;
                    stream.trace = new ResponseActivity.Receipt(id, "", "", -1);
                }
                checkActive();
                stream.bounds.resetPreview();
                stream.available = stream.bounds.textChars;
            }
            HttpRequest request = builder.header("X-Client-Request-Id", id.toString())
                    .POST(singleUseBody(payload)).build();
            try {
                return exchange(request, stream, windows, (input, receipt) -> readStream(input, receipt, stream));
            } catch (Failure failure) {
                boolean http = ResponseContinuation.temporaryHttp(failure);
                boolean retryHttp = http && httpRetries < ResponseContinuation.MAX_HTTP_RETRIES;
                boolean reconnect = stream.end == StreamEnd.OPEN
                        && (retryHttp || ResponseContinuation.recoverable(failure, reconnects));
                // Report the same local reason to the player and the per-POST ledger.
                if (!reconnect && failure.retryableFailedResponse)
                    failure.stopReason = ResponsesClient.StreamCause.RETRIES_EXHAUSTED;
                if (stream.listener instanceof ResponsesClient.StreamObserver observer) {
                    var cause = failure.streamCause().orElseGet(() -> transportCause(failure, http));
                    if (cause != null) observer.stopped(new ResponsesClient.StreamStop(id, cause, reconnect));
                }
                if (!reconnect) throw failure;
                checkActive();
                Duration delay;
                if (retryHttp) {
                    // Repeat exactly this payload, including a previous stream's continuation or tool results.
                    delay = httpDelay(failure, httpRetries++);
                    if (delay.compareTo(streamIdle) >= 0) throw failure;
                } else {
                    httpRetries = 0;
                    delay = failure.capacityDelay != null ? failure.capacityDelay : backoff.multipliedBy(1L << reconnects);
                    reconnects++;
                    // A directed 503 starts the next HTTP retry sequence for the exact payload.
                    // Only a stream failure can add new provisional text or pages.
                    if (!http) payload = stream.bounds.encode(continuation.resume(body, stream.displayed.shown.toString()));
                }
                stream.signal(Phase.RETRYING);
                checkActive();
                Thread.sleep(delay);
            } catch (SSLException tls) {
                if (stream.listener instanceof ResponsesClient.StreamObserver observer)
                    observer.stopped(new ResponsesClient.StreamStop(id, StreamCause.TLS_FAILED, false));
                throw tls;
            }
        }
    }

    // This is a diagnostic for the local ledger only. It must never change admission,
    // decide whether to retry or reinterpret provider text as a trusted protocol error.
    static StreamCause transportCause(Failure failure, boolean temporaryHttp) {
        if (temporaryHttp) return StreamCause.SERVICE_UNAVAILABLE;
        if (failure.protocolIssue() != ProtocolIssue.UNKNOWN) return StreamCause.PROTOCOL_INVALID;
        if (failure.status() != 0 && failure.status() != 200) {
            return switch (failure.status()) {
                case 400 -> StreamCause.HTTP_400;
                case 401 -> StreamCause.HTTP_401;
                case 402 -> StreamCause.HTTP_402;
                case 403 -> StreamCause.HTTP_403;
                case 404 -> StreamCause.HTTP_404;
                case 405 -> StreamCause.HTTP_405;
                case 413 -> StreamCause.HTTP_413;
                case 415 -> StreamCause.HTTP_415;
                case 422 -> StreamCause.HTTP_422;
                case 429 -> StreamCause.LIMIT_REPORTED;
                default -> StreamCause.HTTP_UNEXPECTED;
            };
        }
        if (failure.kind() != Kind.INTERRUPTED) return null;
        return switch (failure.code()) {
            case "headers_interrupted" -> failure.status() == 0 && failure.shape().equals("headers_tls_eof")
                    ? StreamCause.TLS_INTERRUPTED : StreamCause.NETWORK_INTERRUPTED;
            case "body_interrupted", "stream_stalled" -> StreamCause.NETWORK_INTERRUPTED;
            default -> null;
        };
    }

    // A client request ID is for tracing, not deduplication. Even if HttpClient internally
    // retries an exchange, a second subscription cannot send the generation payload again.
    static HttpRequest.BodyPublisher singleUseBody(byte[] bytes) {
        var source = new AtomicReference<>(new ByteArrayInputStream(bytes));
        var once = HttpRequest.BodyPublishers.ofInputStream(() -> source.getAndSet(null));
        return HttpRequest.BodyPublishers.fromPublisher(once, bytes.length);
    }

    private HttpRequest.Builder request(String token, String resource) throws Failure {
        if (token == null || token.isEmpty() || !token.chars().allMatch(c -> c > 32 && c < 127)) {
            throw new Failure(Kind.AUTHORIZATION, "invalid_token");
        }
        return HttpRequest.newBuilder(base.resolve(resource)).header("Authorization", "Bearer " + token);
    }

    @FunctionalInterface
    private interface Decoder {
        JsonNode read(InputStream stream, Receipt receipt) throws IOException, InterruptedException;
    }

    void checkActive() throws InterruptedException, Failure {
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
        if (closed) {
            throw new Failure(Kind.INTERRUPTED, "client_closed");
        }
    }

    private JsonNode exchange(HttpRequest request, Stream stream, Consumer<UsageWindows> windows,
                              Decoder decoder) throws IOException, InterruptedException {
        checkActive();
        if (shared != null) return exchange(shared, request, stream, windows, decoder);
        var client = routedClient(request.uri());
        active.add(client);
        try {
            checkActive();
            return exchange(client, request, stream, windows, decoder);
        } finally {
            client.shutdownNow();
            active.remove(client);
        }
    }

    // ofInputStream returns at the headers. Keep the original GET deadline while reading
    // either a catalog or an error body, without interrupting the caller or other requests.
    private static Thread closeAtDeadline(InputStream body, long deadline) {
        return Thread.startVirtualThread(() -> {
            try {
                TimeUnit.NANOSECONDS.sleep(deadline - System.nanoTime());
                body.close();
            } catch (InterruptedException | IOException ignored) {
                // The caller finished or closed the stream.
            }
        });
    }

    // Codex times each poll for the next SSE event. Neither a partial line nor
    // a comment is an event. Decoding and delivering an event is local work.
    private static final class IdleBody extends FilterInputStream {
        private final long interval;
        private long deadline;
        private boolean waiting = true;
        private boolean awaitingEof;
        private volatile boolean bytesSeen;
        private long remainingBytes;
        private volatile String stallShape;

        IdleBody(InputStream input, long start, Duration streamIdle, long remainingBytes) {
            super(input);
            this.remainingBytes = remainingBytes;
            interval = streamIdle.toNanos();
            deadline = start + interval;
        }

        synchronized void awaitEvent(boolean done) {
            if (waiting) return;
            waiting = true;
            awaitingEof = done;
            bytesSeen = false;
            deadline = System.nanoTime() + interval;
        }

        synchronized void received() {
            waiting = false;
        }

        private synchronized long remaining() {
            // When paused, even an immediate new wait gets a full interval.
            if (!waiting) return interval;
            long left = deadline - System.nanoTime();
            if (left <= 0) {
                stallShape = awaitingEof ? "stream_eof_timeout"
                        : bytesSeen ? "stream_progress_timeout" : "stream_silence_timeout";
            }
            return left;
        }

        void watch() {
            try {
                for (long left; (left = remaining()) > 0; ) TimeUnit.NANOSECONDS.sleep(left);
                close();
            } catch (InterruptedException | IOException ignored) {
                // Only close this request. The caller reports the timeout on its own thread.
            }
        }

        @Override public int read(byte[] bytes, int offset, int count) throws IOException {
            int n = super.read(bytes, offset, count);
            if (n > 0) receivedBytes(n);
            return n;
        }

        @Override public int read() throws IOException {
            int b = super.read();
            if (b >= 0) receivedBytes(1);
            return b;
        }

        // A local buffer failure must not be classified as a broken connection and incur more requests.
        private void receivedBytes(int count) throws Failure {
            bytesSeen = true;
            remainingBytes -= count;
            if (remainingBytes < 0) throw new Failure(Kind.INCOMPLETE, "output_too_long");
        }
    }

    private JsonNode exchange(HttpClient client, HttpRequest request, Stream stream,
                              Consumer<UsageWindows> windows, Decoder decoder)
            throws IOException, InterruptedException {
        long responseBytes = stream == null ? ResponseBounds.Capacity.HEAP.responseBytes() : stream.bounds.responseBytes;
        var handler = HttpResponse.BodyHandlers.ofInputStream();
        if (stream == null) handler = HttpResponse.BodyHandlers.limiting(handler, responseBytes);
        if (stream != null) {
            stream.connecting();
            checkActive();
            // Connection callbacks can cancel a newly reserved POST. Only the final
            // dispatch callback may move its budget ticket to delivery unknown.
            if (stream.questions != null) stream.questions.beforeSend();
            stream.progress.accept(Progress.SENDING);
            checkActive();
        }
        long start = System.nanoTime();
        HttpResponse<InputStream> response;
        try {
            response = client.send(request, handler);
        } catch (IOException ex) {
            if (stream == null || (ex instanceof SSLException tls && !handshakeEof(tls))) throw ex;
            checkActive();
            // The generation may have reached the server. Do not infer rejection or admit a retry.
            if (ex instanceof SSLException)
                throw new Failure(Kind.INTERRUPTED, "headers_interrupted", "", 0, "", "headers_tls_eof", "");
            throw headersFailure(ex);
        }
        var receipt = new Receipt(response.statusCode(), response.headers().firstValue("x-request-id").orElse(""),
                response.headers().firstValue("retry-after").orElse(""));
        // Only statuses already treated as explicit rejections by Advisor.RoundState.
        boolean rejectedPost = "POST".equals(request.method()) && switch (receipt.status) {
            case 400, 401, 402, 403, 404, 405, 413, 415, 422, 429 -> true;
            default -> false;
        };
        IdleBody watched = stream != null
                ? new IdleBody(response.body(), start, streamIdle, responseBytes) : null;
        Thread timer = null;
        if (watched != null) timer = Thread.startVirtualThread(watched::watch);
        else if ("GET".equals(request.method())) {
            timer = closeAtDeadline(response.body(), start + request.timeout().orElseThrow().toNanos());
        }
        boolean readingStream = false;
        try (InputStream body = watched != null ? watched : response.body()) {
            if (stream != null) {
                stream.checkpoint(receipt.requestId, null, -1);
                stream.signal(Phase.CONNECTED);
            }
            if (windows != null && (receipt.status == 200 || receipt.status == 429)) {
                try {
                    UsageWindows.fromHeaders(response.headers(), Instant.now()).ifPresent(windows);
                } catch (RuntimeException ignored) {
                    // Optional meter data must not change admission, error handling or streaming.
                }
            }
            if (receipt.status != 200) {
                JsonNode error;
                try {
                    // A valid JSON prefix alone cannot establish a subscription usage stop.
                    byte[] bytes = body.readNBytes(rejectedPost ? MAX_ERROR_BYTES + 1 : MAX_ERROR_BYTES);
                    if (bytes.length > MAX_ERROR_BYTES) throw receipt.serviceFailure(JSON.missingNode(), "partial");
                    error = JSON.readTree(bytes);
                } catch (JsonProcessingException ignored) {
                    error = JSON.missingNode();
                }
                String shape = error.has("detail") ? "detail" : error.has("error") ? "error" : "other";
                var failure = receipt.serviceFailure(error, shape);
                if (receipt.status == 503 && error.path("error").isObject() && directedCapacity(failure)) {
                    failure.capacityDelay = retryDelay(failure.retryAfter());
                }
                throw failure;
            }
            readingStream = stream != null;
            JsonNode result = decoder.read(body, receipt);
            readingStream = false;
            checkActive();
            if (watched != null && watched.stallShape != null) {
                throw receipt.interrupted("stream_stalled", watched.stallShape);
            }
            return result;
        } catch (IOException ex) {
            String stall = watched == null ? null : watched.stallShape;
            // A lost error body cannot undo an explicit refusal. Keep only the response headers.
            if (rejectedPost && !closed && !Thread.currentThread().isInterrupted()
                    && (stall != null || !(ex instanceof Failure))) {
                throw receipt.serviceFailure(JSON.missingNode(), "partial");
            }
            if (stall != null) {
                stream.signal(Phase.STALLED);
                throw receipt.interrupted("stream_stalled", stall);
            }
            if (ex instanceof Failure failure) throw failure;
            if (ex instanceof JsonProcessingException) throw receipt.protocol(ProtocolIssue.MALFORMED_JSON);
            if (Thread.interrupted()) {
                throw new InterruptedException();
            }
            if (readingStream && !closed) {
                throw receipt.interrupted("body_interrupted", stream.end.readShape(ex));
            }
            throw receipt.failure(Kind.INTERRUPTED, "body_interrupted");
        } finally {
            if (timer != null) timer.interrupt();
        }
    }

    // Temurin 25 HttpClient wraps the peer's handshake EOF in two identical
    // SSLHandshakeExceptions without an EOFException. Keep every other TLS error terminal.
    static boolean handshakeEof(SSLException error) {
        if (error.getClass() != SSLHandshakeException.class
                || !"Remote host terminated the handshake".equals(error.getMessage())) return false;
        Throwable cause = error.getCause();
        return cause != null && cause.getClass() == SSLHandshakeException.class
                && error.getMessage().equals(cause.getMessage()) && cause.getCause() == null;
    }

    static Failure headersFailure(IOException error) {
        String shape = "stream_read_timeout".equals(readShape(error)) ? "headers_timeout" : "headers_io";
        return new Failure(Kind.INTERRUPTED, "headers_interrupted", "", 0, "", shape, "");
    }

    // HttpClient may wrap a failed read several times. Bound the walk even for cyclic causes.
    static String readShape(IOException error) {
        Throwable cause = error;
        boolean socket = false;
        for (int depth = 0; cause != null && depth < 16; depth++, cause = cause.getCause()) {
            if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException) {
                return "stream_read_timeout";
            }
            if (cause instanceof EOFException) return "stream_read_eof";
            if (cause instanceof ClosedChannelException) return "stream_read_closed";
            if (cause instanceof SocketException) {
                socket = true;
                // JDK 25 SocketChannelImpl translates a reset to a plain SocketException.
                // Match only complete, fixed socket diagnostics. Never forward exception text.
                if (cause.getClass() != SocketException.class) continue;
                String detail = cause.getMessage();
                if ("Connection reset".equals(detail) || "Connection reset by peer".equals(detail)) {
                    return "stream_read_reset";
                }
                if ("Socket closed".equals(detail) || "Socket is closed".equals(detail)) {
                    return "stream_read_closed";
                }
            }
        }
        return socket ? "stream_read_socket" : "stream_read_io";
    }

    // Optional status fields vary by output type. Explicit failure markers always take precedence.
    static boolean invalidItem(JsonNode item) {
        return item.hasNonNull("error") || item.hasNonNull("incomplete_details")
                || item.has("status") && !"completed".equals(item.path("status").textValue());
    }

    /** Whole SSE frames observed on this POST. None establishes clean HTTP termination. */
    enum StreamEnd {
        OPEN(""), COMPLETED("_after_completed"), COMPLETED_DONE("_after_completed_done"), DONE_ONLY("_after_done_only");

        private final String suffix;

        StreamEnd(String suffix) { this.suffix = suffix; }

        String readShape(IOException error) { return ResponseTransport.readShape(error) + suffix; }
    }

    /** One turn shares the preview budget across local tool continuations. */
    static final class Stream {
        private record Part(int output, int content) { }

        // An append-only display can fill a matching prefix but cannot replace
        // contradictory text. Some providers trim the opening whitespace on completion.
        private static final class Preview {
            private final StringBuilder shown = new StringBuilder();
            private boolean blank = true;

            void append(String value) {
                shown.append(value);
                if (!value.isBlank()) blank = false;
            }

            String suffix(String value) {
                if (shown.isEmpty()) return value;
                if (shown.length() <= value.length() && value.startsWith(shown.toString())) {
                    return value.substring(shown.length());
                }
                return blank ? value.stripLeading() : "";
            }
        }

        final ResponseBounds bounds;
        private final boolean draw;
        private ResponseProgress preview;
        private ResponseContinuation continuation;
        ResponseQuestions questions;
        private boolean accepted;
        // Unlike admission to one POST, evidence of generation survives transport reconnects.
        boolean outputStarted;
        private final Consumer<Progress> progress;
        private final ResponseActivity listener;
        private final Set<UUID> requestIds = new HashSet<>();
        private ResponseActivity.Receipt trace;
        private final Map<Part, Preview> parts = new HashMap<>();
        // The peer controls output_index. Store only observed indices, even for private items.
        private final Set<Integer> withheld = new HashSet<>();
        private final Map<String, Integer> messageIndices = new HashMap<>();
        private Preview displayed;
        private int outputIndex;
        private boolean itemOpen;
        private int available;
        private Phase search;
        private StreamEnd end;

        Stream(Consumer<String> delta, Consumer<Progress> progress) {
            this(delta, progress, false, false, ResponseBounds.Capacity.HEAP);
        }

        Stream(Consumer<String> delta, Consumer<Progress> progress, boolean proofInventory, boolean draw,
               ResponseBounds.Capacity capacity) {
            this.draw = draw;
            this.progress = progress;
            listener = delta instanceof ResponseActivity observer ? observer : null;
            boolean research = proofInventory || listener != null && listener.stageReply();
            bounds = new ResponseBounds(listener == null ? delta : ignored -> { }, research, capacity);
            available = bounds.textChars;
        }

        private UUID newRequest() throws IOException, InterruptedException {
            UUID id;
            if (!requestIds.isEmpty() && progress instanceof ResponsesClient.RoundProgress observer) {
                id = observer.beginRequest();
            } else {
                id = listener != null && requestIds.isEmpty() ? listener.clientRequestId() : null;
                if (id == null) id = UUID.randomUUID();
            }
            if (id == null || !requestIds.add(id)) throw new Failure(Kind.BUDGET, "invalid_request_id");
            if (listener != null) trace = new ResponseActivity.Receipt(id, "", "", -1);
            return id;
        }

        private void checkpoint(String requestId, String responseId, long sequence) {
            if (listener == null) return;
            if (responseId == null) responseId = trace.responseId();
            var next = new ResponseActivity.Receipt(trace.clientRequestId(), requestId, responseId, sequence);
            if (!next.equals(trace)) {
                trace = next;
                listener.receipt(trace);
            }
        }

        private void connecting() {
            accepted = false;
            end = StreamEnd.OPEN;
            search = null;
            parts.clear();
            withheld.clear();
            messageIndices.clear();
            outputIndex = 0;
            itemOpen = false;
            displayed = new Preview();
            if (listener != null) preview = new ResponseProgress(listener, draw);
            if (listener != null) listener.receipt(trace);
            signal(Phase.CONNECTING);
        }

        private void signal(Phase phase) {
            if (listener != null) listener.activity(phase);
        }

        private void search(Phase phase) {
            signal(search == phase ? Phase.HEARTBEAT : phase);
            search = phase;
        }

        void confirmSearch() {
            if (search != Phase.SEARCHED) search(Phase.SEARCHED);
        }

        private void text(String value, Preview part) {
            if (value.isEmpty() || value.length() > available) return;
            available -= value.length();
            if (part != null) part.append(value);
            displayed.append(value);
            signal(Phase.GENERATING);
            if (listener != null) listener.accept(value);
        }

        // Late snapshots can name an earlier message without repeating its index.
        private int previewIndex(JsonNode event, String id) {
            if (!event.has("output_index")) return messageIndices.getOrDefault(id, outputIndex);
            int index = itemIndex(event);
            if (index >= 0 && id != null && !id.isBlank()) {
                Integer known = messageIndices.putIfAbsent(id, index);
                if (known != null && known != index) return -1;
            }
            return index;
        }

        private void part(JsonNode event, int content, String value, boolean snapshot) throws Failure {
            if (value == null || value.isEmpty()) return;
            String id = event.path("item_id").textValue();
            if (id == null) id = event.path("item").path("id").textValue();
            int index = previewIndex(event, id);
            if (index < 0 || withheld.contains(index)) return;
            if (!itemOpen && event.has("output_index")) outputIndex = index;
            // Plain delta consumers must pass the same visibility check as activity listeners.
            if (!snapshot) bounds.accept(value);
            Part key = new Part(index, content);
            var shown = parts.computeIfAbsent(key, ignored -> new Preview());
            text(snapshot ? shown.suffix(value) : value, shown);
        }

        private void content(JsonNode event, int index, JsonNode part) throws Failure {
            if (ResponseProgress.visible(part) && "output_text".equals(part.path("type").textValue())) {
                part(event, index, part.path("text").textValue(), true);
            }
        }

        private void item(JsonNode event, JsonNode item, boolean finished) throws Failure {
            if (preview != null) preview.item(itemIndex(event), item, finished, false);
            String id = item.path("id").textValue();
            boolean visible = ResponseProgress.visible(item) && !ResponseQuestions.outOfBand(item)
                    && "message".equals(item.path("type").textValue())
                    && "assistant".equals(item.path("role").textValue())
                    && (!item.hasNonNull("phase") || "final_answer".equals(item.path("phase").textValue()));
            int index = visible ? previewIndex(event, id) : itemIndex(event);
            // A delayed snapshot belongs to its own item. It cannot take over the
            // unlabelled deltas of a newer, still open message (including commentary).
            if (!finished || !itemOpen || index == outputIndex) {
                outputIndex = index;
                itemOpen = !finished;
            }
            if (!visible) {
                // An output_text label cannot make a known reasoning or tool item public.
                if (id != null && !id.isBlank()) messageIndices.put(id, -1);
                if (index >= 0) withheld.add(index);
                return;
            }
            if (!finished || !"completed".equals(item.path("status").textValue())) return;
            JsonNode content = item.path("content");
            if (content.isArray()) {
                for (int i = 0; i < content.size(); i++) content(event, i, content.get(i));
            }
        }
    }

    // An intermediate tool response may contain completed messages only in its terminal snapshot.
    void preview(Stream stream, JsonNode output, boolean toolRound) throws Failure, InterruptedException {
        if (stream.preview == null) return;
        // A later local tool call proves an unphased legacy message was intermediate.
        // A trailing unphased message might itself be a private stage proposal.
        int lastTool = -1;
        if (toolRound) {
            for (int i = output.size() - 1; i >= 0; i--) {
                if ("function_call".equals(output.get(i).path("type").textValue())) {
                    lastTool = i;
                    break;
                }
            }
        }
        for (int i = 0; i < output.size(); i++) {
            checkActive();
            stream.preview.item(i, output.get(i), true, i < lastTool);
        }
        checkActive();
    }

    void finish(Stream stream, String answer, boolean searched, JsonNode output) throws Failure, InterruptedException {
        checkActive();
        if (stream.listener == null) return;
        if (searched) stream.confirmSearch();
        preview(stream, output, false);
        stream.text(stream.displayed.suffix(answer), null);
        // A listener may cancel from the terminal preview, just as it may from a delta.
        checkActive();
        stream.signal(Phase.COMPLETED);
        checkActive();
    }

    private JsonNode readStream(InputStream body, Receipt receipt, Stream stream)
            throws IOException, InterruptedException {
        BufferedReader lines = stream.bounds.lines(body);
        StringBuilder data = new StringBuilder();
        String eventType = "";
        // Deltas are previews. Local tool calls require a validated terminal frame.
        JsonNode completed = null;
        var calls = new StreamCalls(stream.bounds.eventChars);
        var items = new StreamItems(stream.bounds.eventChars);
        boolean done = false;
        boolean firstLine = true;
        long sequence = -1;
        String responseId = null;
        while (true) {
            if (body instanceof IdleBody watched) watched.awaitEvent(done);
            String line = lines.readLine();
            if (line == null) break;
            checkActive();
            // SSE permits one leading UTF-8 BOM, even on an admission or error frame.
            if (firstLine && line.startsWith("\uFEFF")) line = line.substring(1);
            firstLine = false;
            if (line.equals("data")) line = "data:"; // A bare field has an empty value.
            if (line.startsWith(":")) {
                stream.signal(Phase.HEARTBEAT);
            } else if (line.startsWith("event:")) {
                String next = line.substring(6).strip();
                if (!eventType.isEmpty() && !next.equals(eventType)) {
                    throw receipt.protocol(ProtocolIssue.CONFLICTING_EVENT);
                }
                eventType = next;
            } else if (line.startsWith("data:")) {
                if (line.length() - 5 + 1 > stream.bounds.eventChars - data.length()) {
                    throw receipt.failure(Kind.INCOMPLETE, "output_too_long");
                }
                data.append(line, 5, line.length()).append('\n');
            } else if (line.isEmpty()) {
                if (!data.isEmpty() && body instanceof IdleBody watched) watched.received();
                String declared = eventType;
                eventType = "";
                // Only an explicitly empty transport heartbeat is a no-op. Never
                // discard data or a named business event with a missing payload.
                if (!done && completed == null && ("ping".equals(declared) || "keepalive".equals(declared))
                        && (data.isEmpty() || "\n".contentEquals(data) || " \n".contentEquals(data))) {
                    data.setLength(0);
                    stream.signal(Phase.HEARTBEAT);
                    continue;
                }
                if (data.isEmpty()) {
                    if (!declared.isEmpty()) {
                        throw receipt.protocol(ProtocolIssue.MISSING_EVENT_DATA);
                    }
                    continue;
                }
                String payload = data.toString();
                data.setLength(0);
                if ("[DONE]".equals(payload.strip())) {
                    // A missing frame separator must not turn a named failure into a clean end.
                    if (done || !declared.isEmpty() && !"done".equals(declared) && !"message".equals(declared)) {
                        throw receipt.protocol(ProtocolIssue.CONFLICTING_EVENT);
                    }
                    done = true;
                    stream.end = completed == null ? StreamEnd.DONE_ONLY : StreamEnd.COMPLETED_DONE;
                    continue;
                }
                JsonNode event = EVENTS.readTree(payload);
                // "message" is SSE's default envelope. It neither supplies a JSON
                // event type nor conflicts with the specific type inside the envelope.
                if ("message".equals(declared)) declared = "";
                String type = event.has("type") ? event.path("type").textValue() : declared;
                JsonNode response = event.path("response");
                // A bare error envelope may still revoke a grant. It is never a response.failed event.
                if (!event.has("type") && declared.isEmpty() && (event.hasNonNull("error") || response.hasNonNull("error"))) {
                    type = "error";
                }
                if (!stream.outputStarted) stream.outputStarted = generated(type, response);
                if (done || completed != null || !event.isObject() || type == null || type.isBlank()
                        || !declared.isEmpty() && !declared.equals(type)) {
                    throw receipt.protocol(ProtocolIssue.CONFLICTING_EVENT);
                }
                // A completed turn can authorize a document read or a manuscript draft. Reject
                // contradictory response IDs before displaying a delta or accepting any output.
                String bound = receipt.bind(responseId, event.path("response_id"));
                bound = receipt.bind(bound, response.path("id"));
                if ("response.failed".equals(type) && response.hasNonNull("error")) {
                    // A failure must belong to this POST. Never advance the last successful
                    // checkpoint to it or use the failure itself to infer admission.
                    receipt.nextSequence(sequence, event.path("sequence_number"));
                    if (event.hasNonNull("error") || response.hasNonNull("incomplete_details")
                            || response.has("status") && !"failed".equals(response.get("status").textValue())) {
                        throw receipt.protocol(ProtocolIssue.CONFLICTING_EVENT);
                    }
                    Failure failure = receipt.serviceFailure(response, type);
                    failure.stopReason = ResponseContinuation.stopReason(failure, response.get("error"));
                    capacityAdvice(failure, response.get("error"), null);
                    failure.retryableFailedResponse = failure.stopReason == null;
                    throw failure;
                }
                if (response.hasNonNull("error") || event.hasNonNull("error")
                        || "error".equals(type) || "response.error".equals(type) || "response.failed".equals(type)) {
                    Failure failure = receipt.serviceFailure(response.hasNonNull("error") ? response : event, type);
                    // Like Codex, a statusless error notification can precede valid output on
                    // the same stream. It does not establish admission or authorize a new POST.
                    if ("error".equals(event.path("type").textValue()) && event.path("error").isObject()
                            && !event.hasNonNull("status") && !event.hasNonNull("response")
                            && !event.hasNonNull("code")) {
                        failure.stopReason = ResponseContinuation.stopReason(failure, event.get("error"));
                        capacityAdvice(failure, event.get("error"), event);
                        if (failure.stopReason == null) {
                            responseId = bound;
                            if (event.hasNonNull("sequence_number"))
                                sequence = receipt.nextSequence(sequence, event.get("sequence_number"));
                            continue;
                        }
                    }
                    if (failure.stopReason == null && failure.kind() == Kind.FAILED
                            && !type.startsWith("response.web_search_call.")) {
                        failure.stopReason = "response.failed".equals(type)
                                ? ResponsesClient.StreamCause.INVALID_FAILURE : ResponsesClient.StreamCause.ERROR_EVENT;
                    }
                    throw failure;
                }
                // A keepalive's sequence counts connection traffic, not response events.
                if ("keepalive".equals(type) || "ping".equals(type) && event.size() == 1 && event.has("type")) {
                    stream.signal(Phase.HEARTBEAT);
                    continue;
                }
                responseId = bound;
                sequence = receipt.nextSequence(sequence, event.path("sequence_number"));
                // Only a recognized response event establishes admission. Keep empty streams,
                // proxy errors and unrecognized events unresolved until explicitly reconciled.
                boolean recognized = acknowledged(type, event);
                String identified = recognized && (event.hasNonNull("response_id") || response.hasNonNull("id"))
                        ? responseId : null;
                boolean admission = !stream.accepted && recognized;
                if (admission) {
                    stream.accepted = true;
                    stream.progress.accept(Progress.ACCEPTED);
                    stream.signal(Phase.ACCEPTED);
                }
                switch (type) {
                    case "response.output_text.delta" -> {
                        if (!event.path("delta").isTextual()) throw receipt.protocol(ProtocolIssue.INVALID_DELTA);
                        String delta = event.path("delta").textValue();
                        stream.part(event, event.path("content_index").asInt(0), delta, false);
                    }
                    case "response.output_text.done" ->
                            stream.part(event, event.path("content_index").asInt(0), event.path("text").textValue(), true);
                    case "response.reasoning_summary_part.added", "response.reasoning_summary_part.done",
                            "response.reasoning_summary_text.delta", "response.reasoning_summary_text.done" -> {
                        // Never route summary text through part(), which also supplies the reconnect draft.
                        if (stream.preview != null) stream.preview.summary(type, itemIndex(event), event);
                        stream.signal(Phase.HEARTBEAT);
                    }
                    case "response.web_search_call.in_progress", "response.web_search_call.searching",
                            "response.web_search_call.completed" -> {
                        items.searchSignal(event);
                        if (recognized) {
                            stream.search(type.endsWith(".completed") ? Phase.SEARCHED : Phase.SEARCHING);
                        }
                    }
                    case "response.incomplete", "response.cancelled", "response.canceled" -> {
                        // A verified stop is a diagnostic position, even without a usable answer.
                        if (recognized && (!response.hasNonNull("status")
                                || type.equals("response." + response.path("status").textValue()))) {
                            stream.checkpoint(receipt.requestId, identified, sequence);
                        }
                        throw receipt.failure(Kind.INCOMPLETE,
                                response.path("incomplete_details").path("reason").asText("incomplete"));
                    }
                    case "response.web_search_call.failed", "response.web_search_call.incomplete",
                            "response.web_search_call.cancelled", "response.web_search_call.canceled" ->
                            throw receipt.failure(Kind.INCOMPLETE, "web_search_unverified");
                    case "response.refusal.delta", "response.refusal.done" ->
                            throw receipt.failure(Kind.RESTRICTED, "refusal");
                    case "response.content_part.added", "response.content_part.done" -> {
                        boolean finished = type.endsWith(".done");
                        receipt.checkPart(event.path("part"), finished);
                        if (finished) stream.content(event, event.path("content_index").asInt(0), event.path("part"));
                        if (!admission) stream.signal(Phase.HEARTBEAT);
                    }
                    case "response.function_call_arguments.delta", "response.function_call_arguments.done" -> {
                        calls.arguments(event, type.endsWith(".done"), receipt);
                        stream.signal(Phase.HEARTBEAT);
                    }
                    case "response.output_item.added", "response.output_item.done" -> {
                        JsonNode item = event.path("item");
                        boolean finished = type.endsWith(".done");
                        if ("refusal".equals(item.path("type").textValue()))
                            throw receipt.failure(Kind.RESTRICTED, "refusal");
                        items.observe(event, item, finished, payload.length());
                        if (finished && invalidItem(item)) {
                            throw receipt.failure(Kind.INCOMPLETE, item.path("incomplete_details")
                                    .path("reason").asText("incomplete_output_item"));
                        }
                        for (JsonNode part : item.path("content")) receipt.checkPart(part, finished);
                        stream.item(event, item, finished);
                        if ("function_call".equals(item.path("type").textValue())) {
                            calls.announce(event, item, finished, receipt);
                        }
                        if ("web_search_call".equals(item.path("type").textValue())) {
                            if (finished && "completed".equals(item.path("status").textValue())) {
                                stream.continuation.observeSearch(item);
                                stream.search(Phase.SEARCHED);
                            } else if (!finished && "in_progress".equals(item.path("status").textValue())) {
                                stream.search(Phase.SEARCHING);
                            }
                        } else if (!admission) {
                            stream.signal(Phase.HEARTBEAT);
                        }
                    }
                    case "response.completed" -> {
                        if (!"completed".equals(response.path("status").textValue())
                                || response.hasNonNull("incomplete_details") || !response.path("output").isArray()) {
                            String reason = response.path("incomplete_details").path("reason").asText(null);
                            if (reason != null) throw receipt.failure(Kind.INCOMPLETE, reason);
                            throw receipt.protocol(ProtocolIssue.INVALID_COMPLETION);
                        }
                        // Check identity and arguments against the final item list, including
                        // completed SSE items. Never patch a nonempty list that omits a call.
                        if (response.path("output").isEmpty()) items.restore(response);
                        calls.verify(response.path("output"), receipt);
                        completed = response;
                        stream.end = StreamEnd.COMPLETED;
                    }
                    default -> {
                        // Unknown payloads and private reasoning may show liveness only.
                        if (!admission) stream.signal(Phase.HEARTBEAT);
                    }
                }
                // ChatGPT plan HTTP streams use store=false and do not support background
                // retrieval. Keep the last verified position for diagnostics only.
                if (stream.accepted && type.startsWith("response.")) {
                    stream.checkpoint(receipt.requestId, identified, sequence);
                }
                // As in Codex, a validated terminal SSE frame finishes the response. Do not wait
                // for an unrelated HTTP close or lose the answer if the proxy drops the tail.
                if (completed != null) break;
            }
        }
        if (completed == null || !data.isEmpty() || !eventType.isEmpty()) {
            // HTTP ended cleanly. Distinguish an absent completion from an unfinished
            // event without retaining the partial payload or advancing the receipt.
            String shape = completed != null ? "stream_trailing_event"
                    : data.isEmpty() && eventType.isEmpty() ? "stream_missing_completion" : "stream_truncated_event";
            throw receipt.interrupted("missing_completion", shape);
        }
        return completed;
    }

    // Never coerce malformed or overflowing indices into an existing item's position.
    private static int itemIndex(JsonNode event) {
        return nonnegativeIndex(event.path("output_index"));
    }

    static int nonnegativeIndex(JsonNode index) {
        return index.isIntegralNumber() && index.canConvertToInt() && index.intValue() >= 0 ? index.intValue() : -1;
    }

    // Private reasoning and clear summaries are never needed to continue a stateless request.
    static JsonNode opaque(JsonNode item) {
        var continuation = JSON.createObjectNode().put("type", "reasoning");
        if (item.path("id").isTextual()) continuation.set("id", item.get("id"));
        continuation.putArray("summary");
        if (item.path("encrypted_content").isTextual())
            continuation.set("encrypted_content", item.get("encrypted_content"));
        return continuation;
    }

    /** Some plans finish with output=[] after sending each full item separately. */
    private static final class StreamItems {
        private record Identity(String id, String type) {}
        private final Map<Integer, Identity> started = new HashMap<>();
        private final Map<Integer, JsonNode> finished = new HashMap<>();
        private final Map<String, Integer> searches = new HashMap<>();
        private final Set<String> completedSearches = new HashSet<>();
        private final Set<String> ids = new HashSet<>();
        private boolean usable = true;
        private int remaining;

        StreamItems(int eventChars) { remaining = eventChars; }

        // A search can emit progress without an output_item.added. Its own completed
        // item must still be present before other searches can supply a fallback.
        void searchSignal(JsonNode event) {
            if (!usable) return;
            String id = event.path("item_id").textValue();
            int index = itemIndex(event);
            if (id == null || id.isBlank() || event.has("output_index") && index < 0) {
                usable = false;
                return;
            }
            int previous = searches.getOrDefault(id, -1);
            int current = index < 0 ? previous : index;
            searches.put(id, current);
            if ("response.web_search_call.completed".equals(event.path("type").textValue())
                    && !invalidItem(event)) completedSearches.add(id);
            usable = previous < 0 || previous == current;
        }

        void observe(JsonNode event, JsonNode item, boolean done, int length) {
            if (!usable) return;
            int i = itemIndex(event);
            String id = item.path("id").textValue();
            String type = item.path("type").asText("");
            if (i < 0 || id == null || id.isBlank()
                    || !("web_search_call".equals(type) || "message".equals(type) || "reasoning".equals(type)
                    || "function_call".equals(type))) {
                usable = false;
                return;
            }
            var identity = new Identity(id, type);
            if (!done) {
                usable = !finished.containsKey(i) && started.putIfAbsent(i, identity) == null;
                return;
            }
            Identity prior = started.remove(i);
            if (prior != null && !identity.equals(prior) || !ids.add(id) || finished.containsKey(i)
                    || (remaining -= length) < 0) {
                usable = false;
                return;
            }
            // The decoder still validates message roles, phases, text, tool status and sources.
            // The separate document reader still requires explicit terminal authorization.
            if ("function_call".equals(type) && (!"completed".equals(item.path("status").textValue())
                    || !ResponsesClient.RESEARCH_NAMESPACE.equals(item.path("namespace").textValue())
                    && !ResponseQuestions.matches(item))) {
                usable = false;
                return;
            }
            if ("reasoning".equals(type)) item = opaque(item);
            finished.put(i, item);
        }

        void restore(JsonNode completed) {
            if (!usable || finished.isEmpty() || !started.isEmpty() || !completed.path("id").isTextual()
                    || completed.path("id").textValue().isBlank()) return;
            var recovered = JSON.createArrayNode();
            for (int i = 0; i < finished.size(); i++) {
                var item = finished.get(i);
                if (item == null) return;
                if ("web_search_call".equals(item.path("type").textValue())) {
                    Integer expected = searches.remove(item.path("id").textValue());
                    if (expected != null && expected >= 0 && expected != i) return;
                    // A sparse terminal response may give the status only in the matching
                    // SSE event. The item itself still supplies the action and all sources.
                    if (!item.has("status") && completedSearches.contains(item.path("id").textValue())) {
                        item = ((com.fasterxml.jackson.databind.node.ObjectNode) item).deepCopy()
                                .put("status", "completed");
                    }
                }
                recovered.add(item);
            }
            if (!searches.isEmpty()) return;
            ((com.fasterxml.jackson.databind.node.ObjectNode) completed).set("output", recovered);
        }
    }

    // A context rejection can follow response.created without any generation. A failed
    // terminal event can also carry the only evidence of work already done.
    private static boolean generated(String type, JsonNode response) {
        if (response.path("usage").path("output_tokens").asLong() > 0 || !response.path("output").isEmpty()) return true;
        return type != null && (type.startsWith("response.output_") || type.startsWith("response.content_part.")
                || type.startsWith("response.reasoning") || type.startsWith("response.web_search_call.")
                || type.startsWith("response.function_call_"));
    }

    private static boolean acknowledged(String type, JsonNode event) {
        return switch (type) {
            case "response.created", "response.queued", "response.in_progress", "response.completed",
                    "response.incomplete", "response.cancelled", "response.canceled" -> event.path("response").isObject();
            case "response.output_text.delta", "response.refusal.delta" -> event.path("delta").isTextual();
            case "response.output_text.done" -> event.path("text").isTextual();
            case "response.refusal.done" -> event.path("refusal").isTextual();
            case "response.output_item.added", "response.output_item.done" -> event.path("item").isObject();
            case "response.content_part.added", "response.content_part.done" -> event.path("part").isObject();
            case "response.web_search_call.in_progress", "response.web_search_call.searching",
                    "response.web_search_call.completed", "response.web_search_call.failed",
                    "response.web_search_call.incomplete", "response.web_search_call.cancelled",
                    "response.web_search_call.canceled" -> !event.path("item_id").asText("").isBlank();
            default -> false;
        };
    }

    // A service may send only the terminal output. If it also streamed a local tool call,
    // the same call and its finished arguments must survive into that output.
    private static final class StreamCalls {
        private record Call(String itemId, String namespace, String name, String arguments) {
            Call(JsonNode item, boolean finished) {
                this(item.path("id").textValue(), item.path("namespace").textValue(),
                        item.path("name").textValue(), finished ? item.path("arguments").textValue() : null);
            }
        }

        private final Map<String, Call> calls = new HashMap<>();
        private final Map<String, StringBuilder> arguments = new HashMap<>();
        private final Set<String> finishedArguments = new HashSet<>();
        private final Map<String, Integer> callPositions = new HashMap<>();
        private final Map<String, Integer> argumentPositions = new HashMap<>();
        private int remaining;

        StreamCalls(int eventChars) { remaining = eventChars; }

        // Parallel calls can finish out of order. An explicit position must agree with
        // every later event for that identity and with the terminal output array.
        private static void bindPosition(Map<String, Integer> positions, String id, JsonNode event, Receipt receipt)
                throws Failure {
            if (!event.has("output_index")) return;
            int index = itemIndex(event);
            Integer previous = positions.putIfAbsent(id, index);
            if (index < 0 || previous != null && previous != index) {
                throw receipt.invalidCall("conflicting_streamed_call");
            }
        }

        void arguments(JsonNode event, boolean finished, Receipt receipt) throws Failure {
            String id = event.path("item_id").textValue();
            String value = event.path(finished ? "arguments" : "delta").textValue();
            if (id == null || id.isBlank() || value == null || finishedArguments.contains(id)) {
                throw receipt.invalidCall("invalid_streamed_arguments");
            }
            bindPosition(argumentPositions, id, event, receipt);
            if (finished) {
                finishedArguments.add(id);
                StringBuilder fragments = arguments.get(id);
                if (fragments != null) {
                    if (!value.contentEquals(fragments)) throw receipt.invalidCall("truncated_arguments");
                    return;
                }
            }
            // All arguments must fit together inside one final response.completed frame.
            if (value.length() > remaining) throw receipt.failure(Kind.INCOMPLETE, "output_too_long");
            remaining -= value.length();
            arguments.computeIfAbsent(id, ignored -> new StringBuilder()).append(value);
        }

        void announce(JsonNode event, JsonNode item, boolean finished, Receipt receipt) throws Failure {
            String id = item.path("call_id").textValue();
            Call call = new Call(item, finished);
            Call previous = calls.put(id, call);
            if (id == null || id.isBlank() || finished && call.arguments() == null
                    || previous != null && (!finished || !previous.equals(new Call(item, false)))) {
                throw receipt.invalidCall("invalid_streamed_call");
            }
            bindPosition(callPositions, id, event, receipt);
        }

        void verify(JsonNode output, Receipt receipt) throws Failure {
            if (calls.isEmpty() && arguments.isEmpty()) return;
            for (int i = 0; i < output.size(); i++) {
                JsonNode item = output.get(i);
                if (!"function_call".equals(item.path("type").textValue())) continue;
                String callId = item.path("call_id").textValue();
                String itemId = item.path("id").textValue();
                Call announced = calls.remove(callId);
                StringBuilder expected = arguments.remove(itemId);
                String actual = item.path("arguments").textValue();
                if (callPositions.getOrDefault(callId, i) != i || argumentPositions.getOrDefault(itemId, i) != i
                        || announced != null && !announced.equals(new Call(item, announced.arguments() != null))
                        || expected != null && (actual == null || !actual.contentEquals(expected))) {
                    throw receipt.invalidCall("conflicting_streamed_call");
                }
            }
            if (!calls.isEmpty() || !arguments.isEmpty()) {
                throw receipt.invalidCall("missing_streamed_call");
            }
        }
    }

    private record Receipt(int status, String requestId, String retryAfter) {
        @Override public String toString() { return "Receipt[HTTP " + status + "]"; }

        void checkPart(JsonNode part, boolean finished) throws Failure {
            if ("refusal".equals(part.path("type").textValue())) throw failure(Kind.RESTRICTED, "refusal");
            if (finished && invalidItem(part)) throw protocol(ProtocolIssue.INVALID_TEXT_PART);
        }

        String bind(String expected, JsonNode id) throws Failure {
            if (id.isMissingNode() || id.isNull()) return expected;
            String actual = id.textValue();
            if (actual == null || actual.isBlank() || expected != null && !expected.equals(actual)) {
                throw protocol(ProtocolIssue.CONFLICTING_RESPONSE);
            }
            return actual;
        }

        long nextSequence(long previous, JsonNode number) throws Failure {
            if (number.isMissingNode()) {
                if (previous < 0) return previous;
                throw protocol(ProtocolIssue.SEQUENCE_MISSING);
            }
            if (!number.isIntegralNumber() || !number.canConvertToLong() || number.longValue() < 0) {
                throw protocol(ProtocolIssue.SEQUENCE_INVALID);
            }
            long next = number.longValue();
            if (previous < 0) return next;
            if (next == previous) throw protocol(ProtocolIssue.SEQUENCE_REPEATED);
            if (next < previous) throw protocol(ProtocolIssue.SEQUENCE_REVERSED);
            // A Responses cursor orders the events we receive. A forward jump alone
            // cannot prove that the connection dropped. Still require the terminal
            // response and complete items before using any output.
            return next;
        }

        // Preserve the existing recovery codes. Never infer a local check from
        // error.code or incomplete_details.reason supplied by the service.
        Failure protocol(ProtocolIssue issue) {
            Kind kind = switch (issue) {
                case INVALID_DELTA, INVALID_TEXT_PART, INVALID_COMPLETION -> Kind.INCOMPLETE;
                default -> Kind.INTERRUPTED;
            };
            String code = switch (issue) {
                case SEQUENCE_MISSING, SEQUENCE_INVALID, SEQUENCE_REPEATED, SEQUENCE_REVERSED,
                        SEQUENCE_GAP -> "sequence_gap";
                default -> issue.name().toLowerCase(Locale.ROOT);
            };
            return new Failure(kind, code, "", status, requestId, "stream", retryAfter, issue);
        }

        Failure invalidCall(String code) {
            return new Failure(Kind.INCOMPLETE, code, "", status, requestId, "stream", retryAfter,
                    ProtocolIssue.INVALID_TOOL_CALL);
        }

        Failure failure(Kind kind, String code) {
            return new Failure(kind, code, "", status, requestId, "stream", retryAfter);
        }

        Failure interrupted(String code, String shape) {
            return new Failure(Kind.INTERRUPTED, code, "", status, requestId, shape, retryAfter);
        }

        Failure serviceFailure(JsonNode envelope, String shape) {
            JsonNode error = envelope.hasNonNull("error") ? envelope.path("error") : envelope;
            String code = error.path("code").asText("");
            if (status == 413) return failure(Kind.INCOMPLETE, "input_too_long");
            Kind kind = switch (code) {
                case "subscription_sharing_usage_limit_exceeded", "usage_limit_exceeded" -> Kind.USAGE_LIMIT;
                // A project or session stop cannot revoke the selected account's entire subscription.
                case "session_budget_exceeded", "api_key_spend_limit_exceeded", "project_spend_limit_exceeded",
                        "organization_spend_limit_exceeded", "gateway_spend_limit_exceeded" -> Kind.FAILED;
                case "subscription_sharing_usage_unavailable", "subscription_sharing_user_unavailable",
                        "server_error" -> Kind.TEMPORARY;
                case "subscription_sharing_unsupported_capability", "subscription_sharing_route_not_supported"
                        -> Kind.UNSUPPORTED;
                case "subscription_sharing_invalid_user", "chatpass_v2_invalid_authorization_context",
                        "chatpass_v2_scope_not_authorized" -> Kind.AUTHORIZATION;
                case "subscription_sharing_user_not_eligible", "refusal", "content_filter",
                        "content_policy_violation", "inference_hook_denied", "misalignment_policy_violation",
                        "cyber_policy", "bio_policy" -> Kind.RESTRICTED;
                case "invalid_api_key", "invalid_token", "authentication_error", "unauthorized" -> Kind.AUTHORIZATION;
                case "rate_limit_exceeded" -> Kind.RATE_LIMIT;
                case "context_length_exceeded", "max_output_tokens" -> Kind.INCOMPLETE;
                case "model_not_found" -> Kind.MODEL;
                default -> switch (status) {
                    case 401 -> Kind.AUTHORIZATION;
                    case 403 -> Kind.RESTRICTED;
                    case 429 -> Kind.RATE_LIMIT;
                    default -> status >= 500 ? Kind.TEMPORARY : Kind.FAILED;
                };
            };
            String param = error.path("param").asText("");
            // An explicit rejection of this choice must pause it in Advisor. Unrelated request
            // errors, account limits and unsupported tools must leave the model choice intact.
            if (kind == Kind.FAILED && (status == 200 || status == 400 || status == 422)
                    && ("model".equals(param) || "reasoning.effort".equals(param))
                    && ("unsupported_value".equals(code) || "invalid_value".equals(code)
                    || "unsupported_parameter".equals(code))) {
                kind = Kind.MODEL;
            } else if (kind == Kind.FAILED && (status == 200 || status == 400 || status == 422)
                    && "unsupported_parameter".equals(code)) {
                kind = Kind.UNSUPPORTED;
            }
            return new Failure(kind, code, param, status, requestId, shape, retryAfter);
        }
    }

    @Override
    public void close() {
        closed = true;
        if (shared != null) shared.shutdownNow();
        active.forEach(HttpClient::shutdownNow);
    }
}
