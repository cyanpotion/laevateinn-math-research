package com.xenoamess.cyan_potion.laevateinn.researchagent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.xenoamess.cyan_potion.laevateinn.accounts.UsageWindows;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.rules.RuleLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.xenoamess.cyan_potion.laevateinn.codex.CodexRoundProbeTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Two concurrent papers on one synthetic profile, each talking to a separate native app-server. */
@EnabledIfSystemProperty(named = "laevateinn.codex.executable", matches = ".+")
class ResearchPaperIsolationProbeTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Duration LIMIT = Duration.ofSeconds(45);
    @TempDir Path profile;

    @Test void simultaneousInstructionsAndCancellationStayWithTheirPaper() throws Exception {
        var a = new Paper("alpha", "优先审查归纳步骤", "第一篇的整数递推式", "补充初始项。");
        var b = new Paper("beta", "只检查必要性", "第二篇的连续性条件", "请核对边界点。");
        runLocal(a.root, a.requests::add, first -> runLocal(b.root, b.requests::add, second -> {
            try (var pool = Executors.newVirtualThreadPerTaskExecutor();
                 var left = a.bind(first); var right = b.bind(second)) {
                var cancelled = pool.submit(() -> left.executeMeteredRound(a.message, LIMIT, a.preview::add));
                var continuing = pool.submit(() -> right.executeMeteredRound(b.message, LIMIT, b.preview::add));
                try (var initialA = a.open(false, b); var initialB = b.open(false, a)) {
                    var together = new CyclicBarrier(2);
                    var steerA = pool.submit(() -> {
                        together.await(5, TimeUnit.SECONDS);
                        left.steer(a.correction);
                        return null;
                    });
                    together.await(5, TimeUnit.SECONDS);
                    right.steer(b.correction);
                    steerA.get(10, TimeUnit.SECONDS);
                    // Keep all streams open and handle the replacement requests in reverse order.
                    try (var revisedB = b.open(true, a); var revisedA = a.open(true, b)) {
                        left.cancel();
                        var stopped = assertThrows(ExecutionException.class, () -> cancelled.get(10, TimeUnit.SECONDS));
                        var failure = assertInstanceOf(ResearchAgent.RoundFailure.class, stopped.getCause());
                        assertEquals(ResearchAgent.Delivery.ACCEPTED, failure.delivery());
                        assertFalse(failure.usageLimited());
                        assertEquals(1, a.releases.get());
                        assertEquals(0, b.releases.get());
                        assertTrue(right.running());
                        b.finish(revisedB);
                        var answer = continuing.get(10, TimeUnit.SECONDS);
                        assertEquals(new ResearchAgent.MeteredRound("beta-revised", 17, 5), answer);
                        var meter = b.meters.poll();
                        assertNotNull(meter);
                        assertEquals("Codex 5小时余约0%", meter.summary(meter.observedAt()).orElseThrow());
                        assertTrue(a.meters.isEmpty() && b.meters.isEmpty());
                        assertEquals(1, b.releases.get());
                        assertTrue(a.preview.isEmpty() && b.preview.isEmpty());
                        assertTrue(a.requests.isEmpty() && b.requests.isEmpty());
                    }
                }
            }
        }));
    }

    private final class Paper {
        final String id;
        final Path root;
        final Message message;
        final String correction;
        final LinkedBlockingQueue<HttpExchange> requests = new LinkedBlockingQueue<>();
        final LinkedBlockingQueue<String> preview = new LinkedBlockingQueue<>();
        final LinkedBlockingQueue<UsageWindows> meters = new LinkedBlockingQueue<>();
        final AtomicInteger releases = new AtomicInteger();

        Paper(String id, String instructions, String input, String correction) throws IOException {
            this.id = id;
            this.message = new Message(instructions, input);
            this.correction = correction;
            root = Files.createDirectory(profile.resolve(id));
            Files.writeString(root.resolve("AGENTS.md"), "UNAPPROVED_PROJECT_" + id);
        }

        ResearchAgent bind(CodexAppServer server) {
            var request = UUID.randomUUID();
            var state = root.resolve("same-registration");
            var agent = new ResearchAgent(state, request, new RuleLoader(profile), "gpt-5.4", "high", directory -> {
                assertEquals(state.resolve(request.toString()), directory);
                return new ResearchSession.Native(server, () -> fail("Unexpected usage limit"), () -> true);
            }, ignored -> releases.incrementAndGet());
            agent.observeWindows(meters::add);
            return agent;
        }

        HttpExchange open(boolean revised, Paper other) throws IOException, InterruptedException {
            var exchange = requests.poll(10, TimeUnit.SECONDS);
            assertNotNull(exchange, id);
            var body = JSON.readTree(exchange.getRequestBody());
            String wire = body.toString();
            assertFalse(wire.contains("UNAPPROVED_PROJECT_"));
            assertFalse(wire.contains(other.message.instructions()));
            assertFalse(wire.contains(other.message.input()));
            assertFalse(wire.contains(other.correction));
            if (revised) checkRequest(profile, body, message.instructions(), message.input(), correction);
            else checkRequest(profile, body, message.instructions(), message.input());
            String text = id + (revised ? "-revised" : "-first");
            // Empty initial notifications must not create a meter. Even 100% on the replacement
            // request is display-only, and a successful proposal must still reach its own caller.
            int used = id.equals("alpha") ? 37 : 100;
            if (revised) {
                exchange.getResponseHeaders().set("x-codex-primary-used-percent", Integer.toString(used));
                exchange.getResponseHeaders().set("x-codex-primary-window-minutes", "300");
            }
            // Identical upstream item IDs across papers must not merge their independent previews.
            String item = revised ? "revised" : "first";
            stream(exchange, """
                    data: {"type":"response.created","response":{"id":"resp_%1$s","status":"in_progress"}}

                    data: {"type":"response.output_item.added","output_index":0,"item":{"type":"message","id":"msg_%1$s","role":"assistant","phase":"final_answer","content":[]}}

                    data: {"type":"response.output_text.delta","item_id":"msg_%1$s","output_index":0,"content_index":0,"delta":"%2$s"}

                    """.formatted(item, text));
            assertEquals(text, preview.poll(10, TimeUnit.SECONDS));
            return exchange;
        }

        void finish(HttpExchange exchange) throws IOException {
            String terminal = """
                    data: {"type":"response.output_item.done","output_index":0,"item":{"type":"message","id":"msg_revised","role":"assistant","phase":"final_answer","content":[{"type":"output_text","text":"%s-revised"}]}}

                    data: {"type":"response.completed","response":{"id":"resp_revised","status":"completed","output":[],"usage":{"input_tokens":17,"output_tokens":5,"total_tokens":22}}}

                    """.formatted(id);
            exchange.getResponseBody().write(terminal.getBytes(StandardCharsets.UTF_8));
            exchange.getResponseBody().flush();
        }
    }
}
