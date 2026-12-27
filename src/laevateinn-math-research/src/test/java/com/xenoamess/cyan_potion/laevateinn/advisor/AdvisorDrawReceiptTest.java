package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Receipt;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class AdvisorDrawReceiptTest {
    private static final String CREATED = """
            data: {"type":"response.created","sequence_number":0,"response":{"id":"resp_one"}}

            """;
    private static final String COMPLETED = """
            data: {"type":"response.completed","sequence_number":1,"response":{"id":"resp_one","status":"completed","output":[{"type":"web_search_call","status":"completed"},{"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"one answer"}]}]}}

            """;

    @TempDir Path home;
    private final UUID id = UUID.randomUUID();
    private final List<Receipt> receipts = new ArrayList<>();
    private final List<Phase> phases = new ArrayList<>();
    private final StringBuilder preview = new StringBuilder();
    private final ResponseActivity listener = new ResponseActivity() {
        @Override public UUID clientRequestId() { return id; }
        @Override public void receipt(Receipt value) { receipts.add(value); }
        @Override public void activity(Phase phase) { phases.add(phase); }
        @Override public void accept(String text) { preview.append(text); }
    };

    private String draw(int status, String reply) throws Exception {
        return draw(status, reply, listener);
    }

    private String draw(int status, String reply, ResponseActivity output) throws Exception {
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"0":["draw.md"]}}
                """);
        Files.writeString(rules.resolve("draw.md"), "One synthetic topic only.");
        var digest = new RuleLoader(rules).snapshot(0, RuleLoader.Role.COORDINATOR).digest();
        var attempts = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                attempts.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " "
                        + exchange.getRequestHeaders().getFirst("X-Client-Request-Id"));
                exchange.getRequestBody().readAllBytes();
                if (status == 0) return; // Lost connection after receiving the POST.
                var headers = exchange.getResponseHeaders();
                headers.set("X-Request-Id", "req_one");
                if (status == 307) headers.set("Location", "/redirected");
                if (status == 401) headers.set("WWW-Authenticate", "Bearer");
                if (status == 429 || status == 503) headers.set("Retry-After", "0");
                headers.set("Content-Type", status == 200 ? "text/event-stream" : "application/json");
                var bytes = reply.getBytes(UTF_8);
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try (var advisor = SyntheticAdvisor.open(home, home.resolve("profile"), server.getAddress().getPort())) {
            var owner = advisor.addAccount("Fixture");
            advisor.login(owner);
            assertTrue(advisor.followPriority());
            advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("draw", "Draw", List.of("high"))));
            return advisor.draw(owner, "one topic", output, new Advisor.Choice("draw", "high"), digest);
        } finally {
            server.stop(0);
            assertEquals(List.of("POST /v1/responses " + id), attempts);
        }
    }

    @Test void verifiedPagesAreSeparateFromTheCandidatesAndOrdinarySearchHits() throws Exception {
        class Trace implements ResponseActivity, DrawSources {
            final List<List<String>> pages = new ArrayList<>();
            @Override public UUID clientRequestId() { return id; }
            @Override public void accept(String text) { preview.append(text); }
            @Override public void activity(Phase phase) { phases.add(phase); }
            @Override public void drawSources(List<String> opened, List<String> references) {
                pages.add(opened);
                pages.add(references);
            }
        }
        var trace = new Trace();
        String tools = """
                {"type":"web_search_call","status":"completed","action":{"type":"search","sources":[
                  {"type":"url","url":"https://example.org/hit?q=x"},{"type":"url","url":"https://example.org/page"}]}},
                {"type":"web_search_call","status":"completed","action":{"type":"find_in_page","url":"https://example.org/page#part"}}
                """.replace("\n", "");
        String response = COMPLETED.replace("{\"type\":\"web_search_call\",\"status\":\"completed\"}", tools)
                .replace("one answer", "https://example.org/claimed");
        assertEquals("https://example.org/claimed", draw(200, CREATED + response, trace));
        assertEquals(List.of(List.of("https://example.org/page"), List.of("https://example.org/hit")), trace.pages);
        assertEquals("https://example.org/claimed", preview.toString());
        assertTrue(phases.contains(Phase.COMPLETED));
    }

    @Test void forwardsTheSameIdAndReceiptsWithoutAddingThemToTheAnswer() throws Exception {
        assertEquals("one answer", draw(200, CREATED + COMPLETED));
        assertEquals("one answer", preview.toString());
        assertEquals(List.of(new Receipt(id, "", "", -1), new Receipt(id, "req_one", "", -1),
                new Receipt(id, "req_one", "resp_one", 0), new Receipt(id, "req_one", "resp_one", 1)), receipts);
        assertTrue(phases.contains(Phase.COMPLETED));
    }

    @Test void acceptedWithoutCompletionPreservesOnlyEvidenceAndDoesNotReplay() {
        assertThrows(Advisor.Notice.class, () -> draw(200, CREATED));
        assertEquals(new Receipt(id, "req_one", "resp_one", 0), receipts.getLast());
        assertTrue(phases.contains(Phase.ACCEPTED));
        assertFalse(phases.contains(Phase.COMPLETED));
        assertTrue(preview.isEmpty());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 307, 401, 403, 429, 500, 503})
    void httpErrorsAndDisconnectNeverResubmitTheGeneration(int status) {
        var notice = assertThrows(Advisor.Notice.class,
                () -> draw(status, "{\"error\":{\"message\":\"private error\"}}"));
        if (status == 401) assertEquals("方案授权无效，请重新登录并授权。", notice.getMessage());
        assertFalse(notice.getMessage().contains("private error"));
        assertEquals(new Receipt(id, status == 0 ? "" : "req_one", "", -1), receipts.getLast());
        assertFalse(phases.contains(Phase.ACCEPTED));
        assertFalse(phases.contains(Phase.COMPLETED));
        assertTrue(preview.isEmpty());
    }
}
