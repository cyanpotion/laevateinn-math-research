package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.advisor.SyntheticAdvisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.topics.TopicPool.Batch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static com.xenoamess.cyan_potion.mcp.AutomationBridge.JSON;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_A;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL;

/** Each confirmed ten-card search receives a single independent review on the local desktop. */
@Timeout(60)
final class StudioOneRoundJourneyTest {
    private static final String FOCUS = "路径上的独立集";
    private static final String SOURCE = "https://example.invalid/paths";
    private static final StudioSchedule SCHEDULE = new StudioSchedule(1, 5);
    @TempDir Path home;
    private record Request(String clientId, JsonNode body) {}
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final CompletableFuture<Boolean> completeStream = new CompletableFuture<>();
    private volatile String interruptedSuffix;
    private volatile int dropThrough = 1;
    private HttpServer server;
    private ResearchSession room;
    private UUID owner;

    @BeforeEach void open() throws Exception {
        var rules = home.resolve("math_research_public");
        Files.createDirectories(rules.resolve("analysis"));
        String scorer = "analysis/review_topics.py";
        Files.copy(Path.of("math_research_public", scorer), rules.resolve(scorer));
        Files.writeString(rules.resolve("draw.md"), "Check the path problems.");
        Files.writeString(rules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":[],
                 "steps":{"0":["draw.md","analysis/review_topics.py"]}}
                """);
        var profile = home.resolve("player");
        StudioSchedule.INITIAL.save(profile, SCHEDULE.template());
        new StudioExecution(profile).save(StudioExecution.Feature.DRAW, StudioExecution.Mode.DIRECT);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Thread::startVirtualThread);
        server.createContext("/v1/responses", this::respond);
        server.start();
        openPool();
    }

    private void openPool() throws Exception {
        var profile = home.resolve("player");
        var advisor = SyntheticAdvisor.open(home, profile, server.getAddress().getPort());
        room = new ResearchSession(home, profile, false, advisor);
        room.accounts.refresh.close();
        room.nativeEditor();
        if (owner == null) owner = advisor.addAccount("合成账号");
        advisor.login(owner);
        assertTrue(advisor.followPriority());
        advisor.seedModels(advisor.profiles().getFirst(), List.of(new Model("gpt-6-astra", "Test", List.of("xhigh"))));
        click("pool");
        click("deck_draw");
        assertFalse(room.drawing());
        assertEquals(SCHEDULE, room.schedule);
    }

    @AfterEach void close() {
        completeStream.complete(false);
        if (room != null) room.close();
        if (server != null) server.stop(0);
    }

    private static String candidates(int first, int last) {
        var reply = JSON.createObjectNode().put("cutoff", "2026-01-01");
        var rows = reply.putArray("candidates");
        for (int n = first; n <= last; n++) {
            var row = rows.addObject().put("title", "Independent sets on path " + n)
                    .put("question", "How many independent sets occur on a path of length " + n + "?")
                    .put("field", "图论").put("source", SOURCE).put("overlap", "clear")
                    .put("evidence", "第 1 页只给出路径的定义。").put("confidence", "中")
                    .put("localDecision", true).put("reason", "需复核").put("condition", "核对推广");
            for (int i = 0; i < 8; i++) row.withArray("points").add(4);
        }
        return reply.toString();
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            requests.add(new Request(exchange.getRequestHeaders().getFirst("X-Client-Request-Id"),
                    JSON.readTree(exchange.getRequestBody())));
            int call = requests.size();
            String responseId = "resp_draw_" + call;
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.getResponseHeaders().set("x-request-id", "req_draw_" + call);
            exchange.getResponseHeaders().set("Connection", "close");
            String text = call == 1 ? candidates(1, 8) : candidates(9, 20);
            var start = JSON.createObjectNode().put("type", "response.created").put("sequence_number", 0);
            start.putObject("response").put("id", responseId);
            var delta = JSON.createObjectNode().put("type", "response.output_text.delta")
                    .put("sequence_number", 1).put("delta", text);
            var done = JSON.createObjectNode().put("type", "response.completed").put("sequence_number", 2);
            var output = done.putObject("response").put("id", responseId).put("status", "completed").putArray("output");
            output.addObject().put("type", "web_search_call").put("status", "completed")
                    .putObject("action").put("type", "search").putArray("sources")
                    .addObject().put("type", "url").put("url", SOURCE);
            output.addObject().put("type", "web_search_call").put("status", "completed")
                    .putObject("action").put("type", "open_page").put("url", SOURCE);
            output.addObject().put("type", "message").put("role", "assistant").put("status", "completed")
                    .putArray("content").addObject().put("type", "output_text").put("text", text);
            byte[] prefix = ("data: " + start + "\n\ndata: " + delta + "\n\n").getBytes(UTF_8);
            if (interruptedSuffix != null) {
                // Keep the HTTP body open after sending a valid completion. A proxy may
                // truncate the very last byte or never forward the transport terminator.
                done.put("sequence_number", 130);
                byte[] terminal = ("data: " + done + "\n\n" + interruptedSuffix).getBytes(UTF_8);
                exchange.sendResponseHeaders(200, prefix.length + terminal.length + 1);
                var stream = exchange.getResponseBody();
                stream.write(prefix);
                stream.write(terminal);
                stream.flush();
                completeStream.orTimeout(30, TimeUnit.SECONDS).join();
                return;
            }
            byte[] end = ("data: " + done + "\n\n").getBytes(UTF_8);
            exchange.sendResponseHeaders(200, prefix.length + end.length);
            var body = exchange.getResponseBody();
            body.write(prefix);
            body.flush();
            // The game sees event 1 before the proxy drops the connection in event 2.
            boolean complete = call > dropThrough || completeStream.orTimeout(30, TimeUnit.SECONDS).join();
            body.write(end, 0, complete ? end.length : end.length / 2);
            body.flush();
        }
    }

    private void click(String id) {
        var button = room.state().path("controls").valueStream().filter(c -> id.equals(c.path("id").asText()))
                .findFirst().orElseThrow(() -> new AssertionError(id + " " + room.screen + " " + room.message));
        var point = JSON.createObjectNode().put("x", button.path("x").asInt()).put("y", button.path("y").asInt());
        assertTrue(room.input("ui_click", point).path("ok").asBoolean(), () -> id + " " + room.message);
    }

    private void await(BooleanSupplier done) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        do {
            room.tick();
            if (done.getAsBoolean()) return;
            Thread.sleep(10);
        } while (System.nanoTime() < end);
        fail("Requests " + requests.size() + " " + room.drawStatus() + " " + room.message);
    }

    private void enterFocus(int count) {
        click("draw_" + count);
        assertTrue(room.formOpen());
        room.chatKey(GLFW_KEY_A, GLFW_MOD_CONTROL);
        room.chatText(FOCUS);
    }

    private void cancelFocus(int sent, int count) {
        enterFocus(count);
        click("form_cancel");
        assertTrue(room.formOpen()); // Discard the edited focus before it can start a new draw.
        click("form_cancel");
        assertFalse(room.formOpen());
        assertFalse(room.approval.showing());
        assertFalse(room.drawing());
        assertEquals(sent, requests.size());
    }

    private void startDraw(int sent, int count) throws InterruptedException {
        assertEquals(sent, requests.size());
        assertEquals(sent > 0, StudioUsageNotice.known(room.profile));
        enterFocus(count);
        click("form_confirm");
        assertFalse(room.formOpen());
        if (sent == 0) {
            awaitApproval();
            click("approval_confirm");
            assertTrue(StudioUsageNotice.known(room.profile));
        }
        assertFalse(room.approval.showing());
        assertTrue(room.drawing(), () -> room.message);
    }

    private void awaitApproval() throws InterruptedException {
        await(() -> {
            assertTrue(room.approval.showing(), () -> room.message);
            assertFalse(room.drawing());
            assertTrue(requests.isEmpty());
            var controls = room.state().path("controls");
            assertTrue(controls.valueStream().anyMatch(c -> "approval_cancel".equals(c.path("id").asText())));
            return controls.valueStream().anyMatch(c -> "approval_confirm".equals(c.path("id").asText()));
        });
    }

    @Test void longReviewCanBeCancelledAndOpenedAgainWithoutApprovingIt() throws Exception {
        for (int attempt = 0; attempt < 2; attempt++) {
            room.approval.review("改用新账号", "核对材料", "检查这段已选原文。\n".repeat(600), true,
                    ignored -> fail("Preview must not send"));
            awaitApproval();
            click("approval_next");
            click("approval_cancel");
            assertFalse(room.approval.showing());
            assertFalse(StudioUsageNotice.known(room.profile));
            assertTrue(requests.isEmpty());
        }
    }

    private String checkReceipt(int call, int lastEvent) throws IOException {
        var request = requests.get(call - 1);
        assertEquals("required", request.body().path("tool_choice").asText());
        var prompt = request.body().at("/input/0/content").asText();
        var context = JSON.readTree(prompt.lines().toList().getLast());
        assertEquals(FOCUS, context.path("focus").asText());
        assertEquals(10, context.path("count").asInt());
        String id = context.required("requestId").textValue();
        assertEquals(UUID.fromString(id).toString(), id);
        assertEquals(id, request.clientId());
        var stored = ProfileFiles.read(room.profile, "draw-requests", id, 4096).orElseThrow();
        assertEquals(String.join("\t", id, "DIRECT", "10", "req_draw_" + call, "resp_draw_" + call,
                Integer.toString(lastEvent), "", ""), new String(stored, UTF_8));
        var pool = JSON.readTree(Files.readAllBytes(room.profile.resolve("topics/pool.json")));
        var entries = pool.required("draws").valueStream().filter(node -> id.equals(node.path("id").asText())).toList();
        assertEquals(1, entries.size());
        var turns = entries.getFirst().required("turns");
        assertEquals(1, turns.size());
        assertEquals(lastEvent == 1 ? "" : id, turns.at("/0/batch").textValue());
        return id;
    }

    private Batch draw(int sent, int count) throws Exception {
        startDraw(sent, 10);
        await(() -> !room.drawing());
        assertEquals(sent + 1, requests.size(), () -> room.message);
        assertTrue(room.message.contains("收录 " + count + " 张"), () -> room.message);
        assertTrue(room.state().path("revealing").asBoolean(), () -> room.message);
        var batch = room.notebook.topics().latestReveal().orElseThrow();
        assertEquals(batch.id(), checkReceipt(sent + 1, 2));
        assertEquals(FOCUS, batch.focus());
        assertEquals(10, batch.target());
        assertEquals(count, batch.registered());
        assertEquals(count, batch.cards().size());
        assertEquals(Math.max(0, 10 - count), batch.deficit());
        assertEquals(SCHEDULE, room.schedule);
        assertEquals(SCHEDULE, StudioSchedule.load(room.profile));
        click("reveal_skip");
        return batch;
    }

    @Test void sameFocusStartsFreshAndKeepsBothShortAndSurplusResults() throws Exception {
        completeStream.complete(true);
        var first = draw(0, 8);
        room.close();
        openPool();
        assertEquals(first, room.notebook.topics().latestReveal().orElseThrow());
        cancelFocus(1, 10);
        var second = draw(1, 12);
        assertNotEquals(first.id(), second.id());
        room.close();
        openPool();
        assertEquals(second, room.notebook.topics().latestReveal().orElseThrow());
        var batches = room.notebook.topics().batches();
        assertEquals(first.id(), checkReceipt(1, 2));
        assertEquals(second.id(), checkReceipt(2, 2));
        assertEquals(List.of(10, 10), batches.stream().map(Batch::target).toList());
        assertEquals(List.of(8, 12), batches.stream().map(batch -> batch.cards().size()).toList());
        assertEquals(20, room.notebook.topics().cards().size());
        assertEquals(2, requests.size());
    }

    @Test void cancellingAnInFlightSearchNeverResendsOnReopen() throws Exception {
        startDraw(0, 10);
        await(() -> !requests.isEmpty());
        click("cancel");
        await(() -> !room.drawing());
        completeStream.complete(false);
        room.close();
        openPool();
        cancelFocus(1, 10);
        assertTrue(room.notebook.topics().cards().isEmpty());
        assertTrue(room.notebook.topics().batches().isEmpty());
    }

    @Test void brokenConnectionResumesTheSameDrawAndSettlesOnlyTheCompletedAnswer() throws Exception {
        startDraw(0, 10);
        await(() -> room.drawWait != null && room.drawWait.stage().equals("已收到公开正文"));
        completeStream.complete(false);
        await(() -> !room.drawing());
        assertEquals(2, requests.size(), () -> room.message);
        var first = requests.getFirst();
        var next = requests.getLast();
        assertEquals(first.clientId(), next.clientId());
        assertEquals(first.body().at("/input/0"), next.body().at("/input/0"));
        assertEquals("assistant", next.body().at("/input/1/role").asText());
        assertEquals(candidates(1, 8), next.body().at("/input/1/content").asText());
        assertEquals("user", next.body().at("/input/2/role").asText());
        assertEquals(first.clientId(), checkReceipt(2, 2));
        var batch = room.notebook.topics().latestReveal().orElseThrow();
        assertEquals(12, batch.registered());
        assertEquals(12, batch.cards().size());
        assertEquals(12, room.notebook.topics().cards().size());
        assertEquals(1, room.notebook.topics().batches().size());
        room.close();
        openPool();
        assertEquals(batch, room.notebook.topics().latestReveal().orElseThrow());
        assertEquals(2, requests.size());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aValidatedCompletionSettlesWithoutWaitingForHttpShutdown(boolean done) throws Exception {
        interruptedSuffix = done ? "data: [DONE]\n\n" : "";
        startDraw(0, 10);
        await(() -> !room.drawing());
        assertFalse(completeStream.isDone());
        completeStream.complete(false);
        assertEquals(1, requests.size());
        String id = checkReceipt(1, 130);
        assertFalse(Files.exists(room.profile.resolve("draw-stops").resolve(id)));
        assertEquals(8, room.notebook.topics().cards().size());
        assertEquals(1, room.notebook.topics().batches().size());
        room.close();
        openPool();
        assertEquals(8, room.notebook.topics().latestReveal().orElseThrow().cards().size());
        assertEquals(1, requests.size());
    }

    @Test void aSingleDrawCanReopenItsStopLocallyWithoutResendingThePreviousTrace() throws Exception {
        dropThrough = 6;
        startDraw(0, 1);
        await(() -> room.drawWait != null && room.drawWait.stage().equals("已收到公开正文"));
        completeStream.complete(false);
        await(() -> !room.drawing());
        assertEquals(6, requests.size(), () -> room.message);
        String id = requests.getFirst().clientId();
        String row = Files.readString(room.profile.resolve("draw-requests").resolve(id));
        assertEquals(id + "\tDIRECT\t1\treq_draw_6\tresp_draw_6\t1\t\t", row);
        String record = Files.readString(room.profile.resolve("draw-stops").resolve(id));
        assertTrue(record.matches("v1\t" + id + "\tACCEPTED:GENERATING:SEARCH:[A-Z_]+:RETRIES_5\t[0-9a-f]{64}"), record);
        var summary = StudioDrawRequest.previous(room.profile, UUID.fromString(id), 1);
        assertTrue(summary.contains("服务已受理") && summary.contains("接收正文") && summary.contains("中断"), summary);
        assertTrue(room.message.contains("已尝试自动接续 5 次"), () -> room.message);
        assertEquals(1, requests.stream().map(Request::clientId).distinct().count());
        assertTrue(room.notebook.topics().cards().isEmpty());
        room.close();
        openPool();
        assertFalse(StudioDraw.prepare(room, room.profile, 1, FOCUS + "变更", 1).description().contains(summary));
        assertFalse(StudioDraw.prepare(room, room.profile, 10, FOCUS, 1).description().contains(summary));

        var captions = new java.util.ArrayList<String>();
        room.editor = new ResearchSession.Prompt() {
            @Override public void request(String title, String text, Consumer<String> accept) {
                room.approval.request(title, text, accept);
            }
            @Override public void review(String heading, String title, String text, boolean rebind, Consumer<String> accept) {
                captions.add(title);
                assertFalse(text.contains(summary));
                room.approval.review(heading, title, text, rebind, accept);
            }
        };
        cancelFocus(6, 1);
        assertTrue(captions.isEmpty());
        assertTrue(room.notebook.topics().batches().isEmpty());
        startDraw(6, 1);
        assertEquals(1, captions.size());
        String caption = captions.getFirst();
        assertTrue(caption.contains("上次同条件抽题未完成。" + summary + "。确认后会发起新请求。"), caption);
        var canvas = new StudioCanvas();
        canvas.g = canvas.frame.createGraphics();
        try {
            var lines = StudioTransferPanel.wrap(canvas.metrics(18), caption);
            assertEquals(caption.replace("\n", ""), String.join("", lines));
            assertTrue(lines.size() <= 16); // Two pinned rows and fourteen on the first page.
        } finally {
            canvas.g.dispose();
        }
        await(() -> !room.drawing());
        assertEquals(7, requests.size());
        var next = requests.getLast();
        assertNotEquals(id, next.clientId());
        for (String local : List.of(id, "resp_draw_6", "req_draw_6", "服务已受理", "接收正文", summary, record)) {
            assertFalse(next.body().toString().contains(local));
        }
        assertEquals(row, Files.readString(room.profile.resolve("draw-requests").resolve(id)));
        assertEquals(record, Files.readString(room.profile.resolve("draw-stops").resolve(id)));
    }
}
