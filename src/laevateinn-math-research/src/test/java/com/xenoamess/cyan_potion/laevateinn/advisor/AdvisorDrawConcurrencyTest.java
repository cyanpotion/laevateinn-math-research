package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.Choice;
import com.xenoamess.cyan_potion.laevateinn.inference.ChatTurns.Turn;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity.Phase;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(35)
class AdvisorDrawConcurrencyTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static final class Stream implements ResponseActivity {
        final List<String> text = new CopyOnWriteArrayList<>();
        final List<Phase> phases = new CopyOnWriteArrayList<>();
        final CountDownLatch preview = new CountDownLatch(1);
        volatile JsonNode request;
        volatile String auth;
        FutureTask<String> result;
        Thread worker;

        @Override public void activity(Phase phase) { phases.add(phase); }

        @Override public void accept(String delta) {
            text.add(delta);
            preview.countDown();
        }

        void start(Callable<String> send) throws Exception {
            result = new FutureTask<>(send);
            worker = Thread.startVirtualThread(result);
            if (!preview.await(6, TimeUnit.SECONDS)) {
                if (result.isDone()) result.get();
                fail("No preview before releasing the other streams");
            }
        }
    }

    private final ExecutorService handlers = Executors.newVirtualThreadPerTaskExecutor();
    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicInteger posts = new AtomicInteger();
    private final Stream draw = new Stream();
    private final Stream chat = new Stream();
    private final Stream paper = new Stream();
    private final Map<String, Stream> streams = Map.of("draw", draw, "chat", chat, "paper", paper);
    private HttpServer server;
    private Advisor advisor;

    @AfterEach void close() {
        release.countDown();
        if (advisor != null) advisor.close();
        if (server != null) server.stop(0);
        handlers.close();
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            posts.incrementAndGet();
            var request = JSON.readTree(exchange.getRequestBody());
            var input = request.path("input");
            var name = input.path(input.size() - 1).path("content").asText();
            var stream = streams.get(name);
            if (stream == null) return;
            stream.auth = exchange.getRequestHeaders().getFirst("Authorization");
            stream.request = request;
            exchange.sendResponseHeaders(200, 0);
            var out = exchange.getResponseBody();
            out.write(("data: {\"type\":\"response.output_text.delta\",\"delta\":\"" + name + "-answer\"}\n\n")
                    .getBytes(UTF_8));
            out.flush();
            if (!release.await(25, TimeUnit.SECONDS)) return;
            var done = JSON.createObjectNode().put("type", "response.completed");
            var output = done.putObject("response").put("status", "completed").putArray("output");
            if (stream == draw) {
                output.addObject().put("type", "web_search_call").put("status", "completed")
                        .putObject("action").put("type", "search").putArray("sources")
                        .addObject().put("type", "url").put("url", "https://example.test/topic");
            }
            output.addObject().put("type", "message").put("status", "completed").put("role", "assistant")
                    .putArray("content").addObject().put("type", "output_text").put("text", name + "-answer");
            out.write(("data: " + done + "\n\n").getBytes(UTF_8));
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "draw", "chat", "paper" })
    void oneCancellationLeavesBothOtherStreamsOnTheirApprovedLogin(String cancelled, @TempDir Path home)
            throws Exception {
        var rules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],"steps":{"0":["draw.md"]}}
                """);
        Files.writeString(rules.resolve("draw.md"), "Draw rules only.");
        var digest = new RuleLoader(rules).snapshot(0, RuleLoader.Role.COORDINATOR).digest();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(handlers);
        server.createContext("/v1/responses", this::respond);
        server.start();
        advisor = SyntheticAdvisor.open(home, home.resolve("profile"), server.getAddress().getPort());
        var owner = advisor.addAccount("A");
        var other = advisor.addAccount("B");
        advisor.login(owner);
        advisor.login(other);
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), streams.keySet().stream()
                .map(name -> new Model(name, name, List.of("high"))).toList());

        paper.start(() -> advisor.executeMeteredRound(owner, new Message("Only paper rules", "paper"), false,
                paper, new Choice("paper", "high"), Duration.ofSeconds(30)).text());
        draw.start(() -> advisor.draw(owner, "draw", draw, new Choice("draw", "high"), digest));
        chat.start(() -> advisor.chat(owner, List.of(new Turn("prior", "answer")), "chat",
                new Choice("chat", "high"), chat));
        streams.forEach((name, stream) -> {
            assertEquals("Bearer synthetic-" + owner, stream.auth);
            assertEquals(name, stream.request.path("model").asText());
            assertEquals(stream == chat ? 3 : 1, stream.request.path("input").size());
            assertEquals(stream == draw, stream.request.has("tools"));
            assertEquals(List.of(name + "-answer"), stream.text);
            assertTrue(stream.phases.containsAll(List.of(Phase.CONNECTING, Phase.CONNECTED, Phase.GENERATING)));
        });

        advisor.moveAccount(other, 0);
        var stopped = streams.get(cancelled);
        stopped.worker.interrupt();
        var cause = assertThrows(ExecutionException.class, () -> stopped.result.get(5, TimeUnit.SECONDS)).getCause();
        if (stopped == paper) {
            assertEquals(Advisor.Delivery.ACCEPTED, assertInstanceOf(Advisor.RoundFailure.class, cause).delivery());
        } else {
            assertInstanceOf(InterruptedException.class, cause);
        }
        assertFalse(advisor.followPriority());
        assertEquals(owner, advisor.selectedAccount().orElseThrow());
        assertThrows(Advisor.Notice.class, () -> advisor.chat(other, "chat", chat));
        release.countDown();
        for (var entry : streams.entrySet()) {
            var stream = entry.getValue();
            if (stream == stopped) continue;
            assertEquals(entry.getKey() + "-answer", stream.result.get(5, TimeUnit.SECONDS));
            assertTrue(stream.phases.contains(Phase.COMPLETED));
            assertEquals(stream == draw, stream.phases.contains(Phase.SEARCHED));
        }
        assertFalse(stopped.phases.contains(Phase.COMPLETED));
        streams.forEach((name, stream) -> assertEquals(List.of(name + "-answer"), stream.text));
        assertTrue(advisor.followPriority());
        assertEquals(other, advisor.selectedAccount().orElseThrow());
        assertEquals(3, posts.get());
    }
}
