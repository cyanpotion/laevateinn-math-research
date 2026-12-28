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
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.ProtocolIssue;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;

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
import java.util.BitSet;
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
    private static final int MAX_OUTPUT_ITEMS = 4096;
    private static final int MAX_ERROR_BYTES = 64 * 1024;
    static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final ObjectReader STANDARD = JSON.reader(), RESEARCH = ResearchTools.stageReader(JSON);
    private final ProxySelector proxy;
    private final HttpClient shared;
    private final Set<HttpClient> active = ConcurrentHashMap.newKeySet();
    private final URI base;
    private final Duration silence;
    private final Duration noProgress, backoff;
    private volatile boolean closed;

    ResponseTransport(URI base) {
        this(base, null);
    }

    ResponseTransport(URI base, ProxySelector proxy) {
        this(base, proxy, Duration.ofSeconds(150));
    }

    ResponseTransport(URI base, ProxySelector proxy, Duration silence) {
        this(base, proxy, silence, Duration.ofMinutes(10));
    }

    ResponseTransport(URI base, ProxySelector proxy, Duration silence, Duration noProgress) {
        this(base, proxy, silence, noProgress, Duration.ofMillis(250));
    }

    ResponseTransport(URI base, ProxySelector proxy, Duration silence, Duration noProgress, Duration backoff) {
        this.backoff = backoff;
        this.base = base;
        this.proxy = proxy;
        this.silence = silence;
        this.noProgress = noProgress;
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

    JsonNode models(String token) throws IOException, InterruptedException {
        return models(token, null);
    }

    JsonNode models(String token, Consumer<UsageWindows> windows) throws IOException, InterruptedException {
        return models(token, windows, Duration.ofSeconds(15));
    }

    JsonNode models(String token, Consumer<UsageWindows> windows, Duration timeout)
            throws IOException, InterruptedException {
        return models(token, windows, timeout, () -> { });
    }

    JsonNode models(String token, Consumer<UsageWindows> windows, Duration timeout,
                    ResponsesClient.ReconnectCheck reconnect) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        var builder = request(token, "models").header("Accept", "application/json").GET();
        for (int retries = 0; ; retries++) {
            checkActive();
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
                if (error instanceof Failure failure
                        && (failure.status() != 200 || failure.kind() != Kind.INTERRUPTED
                        || !failure.code().equals("body_interrupted"))) throw failure;
                if (error instanceof JsonProcessingException || error instanceof javax.net.ssl.SSLException
                        || retries >= ResponseContinuation.MAX_RECONNECTS) throw error;
                Duration delay = backoff.multipliedBy(1L << retries);
                if (deadline - System.nanoTime() <= delay.toNanos()) throw error;
                Thread.sleep(delay);
                checkActive();
                reconnect.check();
            }
        }
    }

    JsonNode respond(String token, JsonNode body, Stream stream,
                     Consumer<UsageWindows> windows) throws IOException, InterruptedException {
        var builder = request(token, "responses").timeout(Duration.ofMinutes(10))
                .header("Accept", "text/event-stream")
                .header("Content-Type", "application/json");
        // Do not reserve a continuation if the tool result cannot fit in the request.
        byte[] payload = stream.bounds.encode(body);
        checkActive();
        UUID id = stream.newRequest();
        // Each tool result starts a new exchange. No partial preview from the previous one
        // belongs to it. Reconnects below reuse the original request, including tool outputs.
        var continuation = new ResponseContinuation(stream.draw);
        stream.continuation = continuation;
        for (int reconnects = 0; ; reconnects++) {
            HttpRequest request = builder.setHeader("X-Client-Request-Id", id.toString())
                    .POST(singleUseBody(payload)).build();
            try {
                return exchange(request, stream, windows, (input, receipt) -> readStream(input, receipt, stream));
            } catch (Failure failure) {
                if (stream.end != StreamEnd.OPEN
                        || !ResponseContinuation.recoverable(failure, reconnects)) throw failure;
                checkActive();
                // Subscription continuations carry context in input. Each response has
                // its own server identifiers and ordering, even with the same client ID.
                payload = stream.bounds.encode(continuation.resume(body, stream.displayed.shown.toString()));
                stream.signal(Phase.RETRYING);
                checkActive();
                Thread.sleep(backoff.multipliedBy(1L << reconnects));
                checkActive();
                if (stream.listener != null) {
                    UUID next = stream.listener.beforeReconnect(id, stream.accepted);
                    if (next == null || !next.equals(id) && !stream.requestIds.add(next))
                        throw new Failure(Kind.BUDGET, "invalid_request_id");
                    id = next;
                    stream.trace = new ResponseActivity.Receipt(id, "", "", -1);
                }
                checkActive();
                stream.bounds.resetPreview();
                stream.available = ResponseBounds.TEXT_CHARS;
            }
        }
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

    // Bytes can keep a connection alive without the service making any progress.
    private static final class IdleBody extends FilterInputStream {
        private final long interval;
        private final long progressInterval;
        private volatile long byteDeadline;
        private volatile long progressDeadline;
        private volatile boolean awaitingEof;
        private volatile String stallShape;

        IdleBody(InputStream input, Duration silence, Duration noProgress) {
            super(input);
            interval = silence.toNanos();
            progressInterval = noProgress.toNanos();
            long now = System.nanoTime();
            byteDeadline = now + interval;
            progressDeadline = now + progressInterval;
        }

        void progress(boolean terminal) {
            // Nothing except a clean EOF can confirm a terminal frame. Trailing
            // comments must never keep a completed candidate open indefinitely.
            awaitingEof = terminal;
            progressDeadline = System.nanoTime() + (terminal ? Math.min(interval, progressInterval) : progressInterval);
        }

        void watch() {
            try {
                while (true) {
                    long now = System.nanoTime();
                    long bytes = byteDeadline - now;
                    long progress = progressDeadline - now;
                    if (bytes <= 0 || progress <= 0) {
                        stallShape = awaitingEof ? "stream_eof_timeout"
                                : bytes <= progress ? "stream_silence_timeout" : "stream_progress_timeout";
                        break;
                    }
                    TimeUnit.NANOSECONDS.sleep(Math.min(bytes, progress));
                }
                close();
            } catch (InterruptedException | IOException ignored) {
                // Only close this request. The caller reports the timeout on its own thread.
            }
        }

        @Override public int read(byte[] bytes, int offset, int count) throws IOException {
            int n = super.read(bytes, offset, count);
            if (n > 0) byteDeadline = System.nanoTime() + interval;
            return n;
        }

        @Override public int read() throws IOException {
            int b = super.read();
            if (b >= 0) byteDeadline = System.nanoTime() + interval;
            return b;
        }
    }

    private JsonNode exchange(HttpClient client, HttpRequest request, Stream stream,
                              Consumer<UsageWindows> windows, Decoder decoder)
            throws IOException, InterruptedException {
        long responseBytes = stream == null ? 64L << 20 : stream.bounds.responseBytes();
        var handler = HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofInputStream(), responseBytes);
        if (stream != null) {
            stream.sending();
            checkActive();
        }
        long start = System.nanoTime();
        HttpResponse<InputStream> response;
        try {
            response = client.send(request, handler);
        } catch (IOException ex) {
            if (stream == null || ex instanceof javax.net.ssl.SSLException) throw ex;
            checkActive();
            // The generation may have reached the server. Do not infer rejection or admit a retry.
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
                ? new IdleBody(response.body(), silence, noProgress) : null;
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
                throw receipt.serviceFailure(error, shape);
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
        final ObjectReader reader;
        private final boolean draw;
        private ResponseContinuation continuation;
        private boolean accepted;
        private final Consumer<Progress> progress;
        private final ResponseActivity listener;
        private final Set<UUID> requestIds = new HashSet<>();
        private ResponseActivity.Receipt trace;
        private final Map<Part, Preview> parts = new HashMap<>();
        private final BitSet withheld = new BitSet();
        private final Set<String> withheldIds = new HashSet<>();
        private Preview displayed;
        private int outputIndex;
        private int available = ResponseBounds.TEXT_CHARS;
        private Phase search;
        private StreamEnd end;

        Stream(Consumer<String> delta, Consumer<Progress> progress) {
            this(delta, progress, false, false);
        }

        Stream(Consumer<String> delta, Consumer<Progress> progress, boolean proofInventory, boolean draw) {
            this.draw = draw;
            this.progress = progress;
            listener = delta instanceof ResponseActivity observer ? observer : null;
            boolean research = proofInventory || listener != null && listener.stageReply();
            bounds = new ResponseBounds(listener == null ? delta : ignored -> { }, research);
            reader = research ? RESEARCH : STANDARD;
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

        private void sending() {
            accepted = false;
            end = StreamEnd.OPEN;
            search = null;
            parts.clear();
            withheld.clear();
            withheldIds.clear();
            outputIndex = 0;
            displayed = new Preview();
            progress.accept(Progress.SENDING);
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

        private void part(JsonNode event, int content, String value, boolean snapshot) {
            if (value == null || value.isEmpty()) return;
            int index = event.path("output_index").asInt(-1);
            // A part can refer to an earlier private item by id alone, even after a new public item starts.
            String id = event.path("item_id").textValue();
            if (withheldIds.size() >= MAX_OUTPUT_ITEMS || (id != null && withheldIds.contains(id))) return;
            if (index >= MAX_OUTPUT_ITEMS || withheld.get(index >= 0 ? index : outputIndex)) return;
            if (index >= 0) outputIndex = index;
            Part key = new Part(outputIndex, content);
            if (parts.size() >= MAX_OUTPUT_ITEMS && !parts.containsKey(key)) return;
            var shown = parts.computeIfAbsent(key, ignored -> new Preview());
            text(snapshot ? shown.suffix(value) : value, shown);
        }

        private void content(JsonNode event, int index, JsonNode part) {
            if ("output_text".equals(part.path("type").textValue())) {
                part(event, index, part.path("text").textValue(), true);
            }
        }

        private void item(JsonNode event, JsonNode item, boolean finished) {
            int index = event.path("output_index").asInt(-1);
            if (!"message".equals(item.path("type").textValue()) || !"assistant".equals(item.path("role").textValue())
                    || item.hasNonNull("phase") && !"final_answer".equals(item.path("phase").textValue())) {
                // An output_text label cannot make a known reasoning or tool item public.
                String id = item.path("id").textValue();
                if (id != null && !id.isBlank() && id.length() <= 512 && withheldIds.size() < MAX_OUTPUT_ITEMS) {
                    withheldIds.add(id);
                }
                if (index >= 0 && index < MAX_OUTPUT_ITEMS) {
                    withheld.set(index);
                    outputIndex = index;
                }
                return;
            }
            // Some deltas omit the index present on the enclosing message.
            if (index >= 0 && index < MAX_OUTPUT_ITEMS) outputIndex = index;
            if (!finished || !"completed".equals(item.path("status").textValue())) return;
            JsonNode content = item.path("content");
            if (content.isArray()) {
                for (int i = 0; i < content.size(); i++) content(event, i, content.get(i));
            }
        }
    }

    void finish(Stream stream, String answer, boolean searched) throws Failure, InterruptedException {
        checkActive();
        if (stream.listener == null) return;
        if (searched) stream.confirmSearch();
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
        for (String line; (line = lines.readLine()) != null; ) {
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
                    if (completed == null && body instanceof IdleBody watched) watched.progress(true);
                    continue;
                }
                JsonNode event = stream.reader.readTree(payload);
                // "message" is SSE's default envelope. It neither supplies a JSON
                // event type nor conflicts with the specific type inside the envelope.
                if ("message".equals(declared)) declared = "";
                String type = event.has("type") ? event.path("type").textValue() : declared;
                JsonNode response = event.path("response");
                if (response.hasNonNull("error") || event.hasNonNull("error")) {
                    throw receipt.serviceFailure(response.hasNonNull("error") ? response : event,
                            type == null ? "error" : type);
                }
                if ("error".equals(type) || "response.error".equals(type) || "response.failed".equals(type)) {
                    throw receipt.serviceFailure(event, type);
                }
                if (done || completed != null || !event.isObject() || type == null || type.isBlank()
                        || !declared.isEmpty() && !declared.equals(type)) {
                    throw receipt.protocol(ProtocolIssue.CONFLICTING_EVENT);
                }
                // A completed turn can authorize a document read or a manuscript draft. Reject
                // contradictory response IDs before displaying a delta or accepting any output.
                String bound = receipt.bind(responseId, event.path("response_id"));
                bound = receipt.bind(bound, response.path("id"));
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
                        stream.bounds.accept(delta);
                        stream.part(event, event.path("content_index").asInt(0), delta, false);
                    }
                    case "response.output_text.done" ->
                            stream.part(event, event.path("content_index").asInt(0), event.path("text").textValue(), true);
                    case "response.web_search_call.in_progress", "response.web_search_call.searching",
                            "response.web_search_call.completed" -> {
                        items.searchSignal(event);
                        if (recognized) {
                            stream.search(type.endsWith(".completed") ? Phase.SEARCHED : Phase.SEARCHING);
                        }
                    }
                    case "response.incomplete", "response.cancelled", "response.canceled" ->
                            throw receipt.failure(Kind.INCOMPLETE,
                                    response.path("incomplete_details").path("reason").asText("incomplete"));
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
                        items.observe(event, item, finished, payload.length());
                        if (finished && invalidItem(item)) {
                            throw receipt.failure(Kind.INCOMPLETE, item.path("incomplete_details")
                                    .path("reason").asText("incomplete_output_item"));
                        }
                        for (JsonNode part : item.path("content")) receipt.checkPart(part, finished);
                        stream.item(event, item, finished);
                        if ("function_call".equals(item.path("type").textValue())) {
                            calls.announce(item, finished, receipt);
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
                    boolean identified = recognized && (event.hasNonNull("response_id") || response.hasNonNull("id"));
                    stream.checkpoint(receipt.requestId, identified ? responseId : null, sequence);
                }
                // As in Codex, a validated terminal SSE frame finishes the response. Do not wait
                // for an unrelated HTTP close or lose the answer if the proxy drops the tail.
                if (completed != null) break;
                // Repeated searches and private deltas can be real work despite
                // showing only a generic heartbeat in the UI. Never expose their data.
                if (body instanceof IdleBody watched && (recognized || privateProgress(type, event))) {
                    watched.progress(completed != null);
                }
            }
        }
        if (completed == null || !data.isEmpty() || !eventType.isEmpty()) {
            // HTTP ended cleanly. Distinguish an absent completion from an unfinished
            // event without retaining the partial payload or advancing the receipt.
            String shape = completed != null ? "stream_trailing_event"
                    : data.isEmpty() && eventType.isEmpty() ? "stream_missing_completion" : "stream_truncated_event";
            throw receipt.interrupted("missing_completion", shape);
        }
        // Only a validated completion can supply a missing item list.
        // A nonempty terminal list always wins, even when it omits a streamed item.
        if (completed.path("output").isEmpty()) items.restore(completed);
        return completed;
    }

    /** Some plans finish a web search with output=[] after sending each full item separately. */
    private static final class StreamItems {
        private record Identity(String id, String type) {}
        private final Map<Integer, Identity> started = new HashMap<>();
        private final Map<Integer, JsonNode> finished = new HashMap<>();
        private final Map<String, Integer> searches = new HashMap<>();
        private final Set<String> ids = new HashSet<>();
        private boolean usable = true;
        private boolean searched;
        private int remaining;

        StreamItems(int eventChars) { remaining = eventChars; }

        private static boolean validIndex(JsonNode index) {
            return index.isIntegralNumber() && index.canConvertToInt()
                    && index.intValue() >= 0 && index.intValue() < MAX_OUTPUT_ITEMS;
        }

        // A search can emit progress without an output_item.added. Its own completed
        // item must still be present before other searches can supply a fallback.
        void searchSignal(JsonNode event) {
            if (!usable) return;
            String id = event.path("item_id").textValue();
            JsonNode index = event.path("output_index");
            if (id == null || id.isBlank() || id.length() > 512 || !index.isMissingNode() && !validIndex(index)) {
                usable = false;
                return;
            }
            int previous = searches.getOrDefault(id, -1);
            int current = index.isMissingNode() ? previous : index.intValue();
            searches.put(id, current);
            usable = searches.size() <= MAX_OUTPUT_ITEMS && (previous < 0 || previous == current);
        }

        void observe(JsonNode event, JsonNode item, boolean done, int length) {
            if (!usable) return;
            JsonNode index = event.path("output_index");
            String id = item.path("id").textValue();
            String type = item.path("type").asText("");
            if (!validIndex(index) || id == null || id.isBlank() || id.length() > 512
                    || !("web_search_call".equals(type) || "message".equals(type) || "reasoning".equals(type))) {
                usable = false;
                return;
            }
            int i = index.intValue();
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
            // Never keep private reasoning content in the fallback buffer.
            if ("web_search_call".equals(type)) searched = true;
            finished.put(i, "reasoning".equals(type) ? JSON.createObjectNode().put("type", type) : item);
        }

        void restore(JsonNode completed) {
            if (!usable || !searched || !started.isEmpty() || completed.path("id").asText("").isBlank()) return;
            var recovered = JSON.createArrayNode();
            for (int i = 0; i < finished.size(); i++) {
                var item = finished.get(i);
                if (item == null) return;
                if ("web_search_call".equals(item.path("type").textValue())) {
                    Integer expected = searches.remove(item.path("id").textValue());
                    if (expected != null && expected >= 0 && expected != i) return;
                }
                recovered.add(item);
            }
            if (!searches.isEmpty()) return;
            ((com.fasterxml.jackson.databind.node.ObjectNode) completed).set("output", recovered);
        }
    }

    private static boolean privateProgress(String type, JsonNode event) {
        return switch (type) {
            case "response.reasoning_text.delta", "response.reasoning_summary_text.delta",
                    "response.function_call_arguments.delta" -> event.path("delta").isTextual()
                    && !event.path("delta").textValue().isEmpty();
            case "response.reasoning_summary_part.added", "response.reasoning_summary_part.done" ->
                    event.path("part").isObject();
            case "response.function_call_arguments.done" -> event.path("arguments").isTextual();
            default -> false;
        };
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
        private int remaining;

        StreamCalls(int eventChars) { remaining = eventChars; }

        void arguments(JsonNode event, boolean finished, Receipt receipt) throws Failure {
            String id = event.path("item_id").textValue();
            String value = event.path(finished ? "arguments" : "delta").textValue();
            if (id == null || id.isBlank() || value == null || finishedArguments.contains(id)) {
                throw receipt.invalidCall("invalid_streamed_arguments");
            }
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

        void announce(JsonNode item, boolean finished, Receipt receipt) throws Failure {
            String id = item.path("call_id").textValue();
            Call call = new Call(item, finished);
            Call previous = calls.put(id, call);
            if (id == null || id.isBlank() || finished && call.arguments() == null
                    || previous != null && (!finished || !previous.equals(new Call(item, false)))) {
                throw receipt.invalidCall("invalid_streamed_call");
            }
        }

        void verify(JsonNode output, Receipt receipt) throws Failure {
            if (calls.isEmpty() && arguments.isEmpty()) return;
            for (JsonNode item : output) {
                if (!"function_call".equals(item.path("type").textValue())) continue;
                Call announced = calls.remove(item.path("call_id").textValue());
                StringBuilder expected = arguments.remove(item.path("id").textValue());
                String actual = item.path("arguments").textValue();
                if (announced != null && !announced.equals(new Call(item, announced.arguments() != null))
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
                case "subscription_sharing_usage_limit_exceeded" -> Kind.USAGE_LIMIT;
                case "subscription_sharing_usage_unavailable", "subscription_sharing_user_unavailable",
                        "server_error" -> Kind.TEMPORARY;
                case "subscription_sharing_unsupported_capability", "subscription_sharing_route_not_supported"
                        -> Kind.UNSUPPORTED;
                case "subscription_sharing_invalid_user", "chatpass_v2_invalid_authorization_context",
                        "chatpass_v2_scope_not_authorized" -> Kind.AUTHORIZATION;
                case "subscription_sharing_user_not_eligible" -> Kind.RESTRICTED;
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
