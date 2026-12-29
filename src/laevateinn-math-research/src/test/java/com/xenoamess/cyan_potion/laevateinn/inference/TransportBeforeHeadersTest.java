package com.xenoamess.cyan_potion.laevateinn.inference;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Receipt;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Progress;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.StreamCause;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.StreamStop;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static com.xenoamess.cyan_potion.laevateinn.inference.ResponseTransport.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
final class TransportBeforeHeadersTest {
    private static final String TOOL = """
            data: {"type":"response.completed","response":{"id":"resp_tool","status":"completed",
            data: "usage":{"input_tokens":11,"output_tokens":5},"output":[
            data: {"type":"function_call","namespace":"research_tools","name":"check","id":"fc_1",
            data: "call_id":"call_1","status":"completed","arguments":"{}"}]}}

            """;
    private static final String ANSWER = """
            data: {"type":"response.completed","response":{"id":"resp_final","status":"completed",
            data: "usage":{"input_tokens":17,"output_tokens":3},"output":[
            data: {"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"ok"}]}]}}

            """;
    private record Post(UUID id, byte[] body) { }
    private enum Drop { BEFORE_HEADERS, HEADERS, ACCEPTED_WITHOUT_ID, CURSOR }

    @ParameterizedTest
    @CsvSource({"BEFORE_HEADERS,true", "BEFORE_HEADERS,false", "HEADERS,true",
            "ACCEPTED_WITHOUT_ID,true", "CURSOR,true"})
    void aLostToolResultPostRequiresPermissionEvenWhenTheServerReadIt(Drop drop, boolean allowed) throws Exception {
        boolean admitted = drop == Drop.CURSOR || drop == Drop.ACCEPTED_WITHOUT_ID;
        var first = UUID.randomUUID();
        var followup = UUID.randomUUID();
        var retry = UUID.randomUUID();
        var denied = new IOException("revoked");
        var posts = new CopyOnWriteArrayList<Post>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                var id = UUID.fromString(exchange.getRequestHeaders().getFirst("X-Client-Request-Id"));
                posts.add(new Post(id, exchange.getRequestBody().readAllBytes()));
                if (posts.size() == 2) {
                    if (drop == Drop.BEFORE_HEADERS) return;
                    // An incomplete HTTP body is distinct from a complete body lacking a terminal SSE event.
                    String response = drop == Drop.CURSOR ? "{\"id\":\"resp_second\"}" : "{}";
                    byte[] prefix = (admitted ? """
                            data: {"type":"response.created","sequence_number":3,"response":%s}

                            """.formatted(response) : "").getBytes(UTF_8);
                    exchange.getResponseHeaders().set("Connection", "close");
                    exchange.getResponseHeaders().set("x-request-id", "req_second");
                    exchange.sendResponseHeaders(200, prefix.length + 1);
                    exchange.getResponseBody().write(prefix);
                    exchange.getResponseBody().flush();
                    return;
                }
                var bytes = (posts.size() == 1 ? TOOL : ANSWER).getBytes(UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        var calls = new AtomicInteger();
        var schema = JSON.createObjectNode().put("type", "object").put("additionalProperties", false);
        schema.putObject("properties");
        var tools = new ResearchTools(List.of(new ResearchTools.Definition("check", "Check", schema)),
                (name, arguments) -> "result-" + calls.incrementAndGet());
        var events = new ArrayList<String>();
        var progress = new ResponsesClient.RoundProgress() {
            @Override public void accept(Progress event) { events.add(event.name()); }
            @Override public void usage(long in, long out) { events.add(in + "/" + out); }
            @Override public void beforeTool() { events.add("settled"); }
            @Override public UUID beginRequest() { events.add("reserve"); return followup; }
        };
        var stops = new ArrayList<StreamStop>();
        var receipts = new ArrayList<Receipt>();
        var observer = new ResponsesClient.StreamObserver() {
            @Override public UUID clientRequestId() { return first; }
            @Override public void activity(Phase phase) { }
            @Override public void accept(String text) { }
            @Override public void receipt(Receipt receipt) { receipts.add(receipt); }
            @Override public void stopped(StreamStop stop) { stops.add(stop); }
            @Override public UUID beforeReconnect(UUID current, boolean accepted) throws IOException {
                assertEquals(followup, current);
                assertEquals(admitted, accepted);
                assertEquals(List.of(new StreamStop(followup, StreamCause.NETWORK_INTERRUPTED, true)), stops);
                assertEquals(2, posts.size());
                events.add("recheck");
                if (!allowed) throw denied;
                return retry;
            }
        };
        var base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/");
        server.start();
        try (var client = new ResponsesClient(base, HttpClient.Builder.NO_PROXY)) {
            if (allowed) {
                var result = client.respondWithTools("fixture", "model", "high", "check", "question",
                        tools, 2, observer, progress, null);
                assertEquals("ok", result.text());
                assertEquals(2, result.requests());
            } else {
                assertSame(denied, assertThrows(IOException.class, () -> client.respondWithTools(
                        "fixture", "model", "high", "check", "question", tools, 2, observer, progress, null)));
            }
        } finally {
            server.stop(0);
        }
        assertEquals(1, calls.get());
        assertEquals(allowed ? List.of(first, followup, retry) : List.of(first, followup),
                posts.stream().map(Post::id).toList());
        assertEquals("result-1", JSON.readTree(posts.get(1).body()).at("/input/2/output").textValue());
        if (allowed) assertArrayEquals(posts.get(1).body(), posts.get(2).body());
        var expected = new ArrayList<>(List.of("SENDING", "ACCEPTED", "11/5", "settled", "reserve", "SENDING"));
        if (admitted) expected.add("ACCEPTED");
        expected.add("recheck");
        if (allowed) expected.addAll(List.of("SENDING", "ACCEPTED", "17/3"));
        assertEquals(expected, events);
        var last = receipts.stream().filter(r -> r.clientRequestId().equals(followup)).toList().getLast();
        assertEquals(drop == Drop.BEFORE_HEADERS ? "" : "req_second", last.requestId());
        assertEquals(drop == Drop.CURSOR ? "resp_second" : "", last.responseId());
        assertEquals(admitted ? 3 : -1, last.sequenceNumber());
    }
}
